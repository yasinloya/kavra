#!/usr/bin/env python3
"""Pretrain Kavra / Repus from scratch.

Designed for a single Kaggle T4 (16 GB, fp16 only):
  * fp16 autocast + GradScaler
  * 8-bit AdamW when bitsandbytes is available
  * gradient checkpointing
  * resume from the last checkpoint
  * graceful stop on STOP file or session time limit
  * metrics.json for the Android training panel

The weights are initialised randomly (no pretrained model is ever loaded).
"""
import argparse
import csv
import json
import math
import os
import random
import signal
import sys
import time
from datetime import datetime, timezone

import numpy as np
import torch
from torch.utils.data import DataLoader, Dataset


class TokenShard(Dataset):
    def __init__(self, path: str, seq_len: int):
        self.data = np.memmap(path, dtype=np.uint16, mode="r")
        self.seq_len = seq_len
        if len(self.data) < seq_len + 1:
            raise SystemExit(f"{path} is too small ({len(self.data)} tokens)")

    def __len__(self) -> int:
        return max(1, len(self.data) - self.seq_len - 1)

    def __getitem__(self, idx: int):
        i = int(idx) % (len(self.data) - self.seq_len - 1)
        chunk = self.data[i:i + self.seq_len + 1].astype(np.int64)
        return torch.from_numpy(chunk[:-1]), torch.from_numpy(chunk[1:])


def lr_at(step: int, total_steps: int, base_lr: float, warmup: int, min_ratio: float) -> float:
    if step < warmup:
        return base_lr * (step + 1) / max(1, warmup)
    p = (step - warmup) / max(1, total_steps - warmup)
    p = min(1.0, p)
    cosine = 0.5 * (1.0 + math.cos(math.pi * p))
    return base_lr * (min_ratio + (1.0 - min_ratio) * cosine)


def write_json(path: str, obj: dict) -> None:
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(obj, f, indent=2)
    os.replace(tmp, path)


def append_csv(path: str, row: dict) -> None:
    new = not os.path.exists(path)
    with open(path, "a", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=list(row.keys()))
        if new:
            w.writeheader()
        w.writerow(row)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--config", default="configs/kavra-650m.json")
    ap.add_argument("--data-dir", default="data")
    ap.add_argument("--out", default="runs/kavra-stage1")
    ap.add_argument("--seq-len", type=int, default=2048)
    ap.add_argument("--micro-batch", type=int, default=4)
    ap.add_argument("--grad-accum", type=int, default=16)
    ap.add_argument("--lr", type=float, default=3e-4)
    ap.add_argument("--min-lr-ratio", type=float, default=0.1)
    ap.add_argument("--warmup", type=int, default=2000)
    ap.add_argument("--weight-decay", type=float, default=0.1)
    ap.add_argument("--max-tokens", type=int, default=300_000_000)
    ap.add_argument("--log-every", type=int, default=10)
    ap.add_argument("--save-every", type=int, default=500)
    ap.add_argument("--eval-every", type=int, default=500)
    ap.add_argument("--eval-batches", type=int, default=8)
    ap.add_argument("--session-hours", type=float, default=11.5,
                    help="stop cleanly before Kaggle kills the session")
    ap.add_argument("--stop-file", default=None)
    ap.add_argument("--resume", default="auto", choices=["auto", "never"])
    ap.add_argument("--seed", type=int, default=1337)
    args = ap.parse_args()

    random.seed(args.seed)
    np.random.seed(args.seed)
    torch.manual_seed(args.seed)
    torch.cuda.manual_seed_all(args.seed)

    os.makedirs(args.out, exist_ok=True)
    metrics_path = os.path.join(args.out, "metrics.json")
    csv_path = os.path.join(args.out, "metrics.csv")
    stop_file = args.stop_file or os.path.join(args.out, "STOP")

    device = "cuda" if torch.cuda.is_available() else "cpu"
    use_amp = device == "cuda"

    from transformers import LlamaConfig, LlamaForCausalLM

    with open(args.config, encoding="utf-8") as f:
        cfg = LlamaConfig(**json.load(f))
    cfg.use_cache = False
    with open(os.path.join(args.out, "config.json"), "w", encoding="utf-8") as f:
        json.dump(cfg.to_dict(), f, indent=2)

    model = LlamaForCausalLM(cfg)
    if hasattr(model, "gradient_checkpointing_enable"):
        model.gradient_checkpointing_enable()
    model.to(device)
    model.train()

    params = [p for p in model.parameters() if p.requires_grad]
    try:
        import bitsandbytes as bnb
        optimizer = bnb.optim.AdamW8bit(
            params, lr=args.lr, betas=(0.9, 0.95), weight_decay=args.weight_decay
        )
        opt_name = "adamw8bit"
    except Exception:
        optimizer = torch.optim.AdamW(
            params, lr=args.lr, betas=(0.9, 0.95), weight_decay=args.weight_decay
        )
        opt_name = "adamw"

    scaler = torch.cuda.amp.GradScaler(enabled=use_amp)

    train_ds = TokenShard(os.path.join(args.data_dir, "train.bin"), args.seq_len)
    val_path = os.path.join(args.data_dir, "val.bin")
    val_ds = TokenShard(val_path, args.seq_len) if os.path.exists(val_path) else None
    train_tokens_total = 0
    meta_path = os.path.join(args.data_dir, "meta.json")
    if os.path.exists(meta_path):
        try:
            with open(meta_path, encoding="utf-8") as f:
                train_tokens_total = int(json.load(f).get("train_tokens", 0))
        except Exception:
            train_tokens_total = 0

    loader = DataLoader(
        train_ds, batch_size=args.micro_batch, shuffle=True, drop_last=True,
        num_workers=2, pin_memory=True, persistent_workers=False,
    )

    # `step` counts micro-batches; the optimizer runs every grad_accum micro-batches.
    tokens_per_step = args.micro_batch * args.seq_len
    total_steps = max(1, math.ceil(args.max_tokens / tokens_per_step))

    step = 0
    tokens_done = 0
    best_val = float("inf")

    if args.resume == "auto":
        ckpt = os.path.join(args.out, "ckpt_last.pt")
        if os.path.exists(ckpt):
            state = torch.load(ckpt, map_location=device, weights_only=False)
            model.load_state_dict(state["model"])
            optimizer.load_state_dict(state["optimizer"])
            try:
                scaler.load_state_dict(state["scaler"])
            except Exception:
                pass
            step = int(state.get("step", 0))
            tokens_done = int(state.get("tokens", 0))
            best_val = float(state.get("best_val", best_val))
            print(f"resumed step={step} tokens={tokens_done}", flush=True)

    start = time.time()
    last_log = 0.0
    last_save = time.time()
    running_loss = 0.0
    running_count = 0
    last_loss = 0.0
    state = "running"
    stop_reason = ""

    def save_checkpoint(tag: str, promote: bool = True) -> None:
        path = os.path.join(args.out, f"ckpt_{tag}.pt")
        torch.save({
            "model": model.state_dict(),
            "optimizer": optimizer.state_dict(),
            "scaler": scaler.state_dict(),
            "step": step,
            "tokens": tokens_done,
            "best_val": best_val,
            "config": vars(cfg),
            "args": vars(args),
            "saved_at": datetime.now(timezone.utc).isoformat(),
        }, path)
        if tag != "last" and promote:
            os.replace(path, os.path.join(args.out, "ckpt_last.pt"))
        # Keep the best-validation checkpoint plus the two most recent step
        # checkpoints. ckpt_best.pt is never pruned.
        ckpts = sorted(
            [
                p for p in os.listdir(args.out)
                if p.startswith("ckpt_") and p not in ("ckpt_last.pt", "ckpt_best.pt")
            ],
            key=lambda p: os.path.getmtime(os.path.join(args.out, p)),
        )
        for old in ckpts[:-2]:
            try:
                os.remove(os.path.join(args.out, old))
            except OSError:
                pass

    def on_sigterm(_signum, _frame):
        nonlocal state, stop_reason
        state = "stopped"
        stop_reason = "signal"
        raise SystemExit(0)

    signal.signal(signal.SIGTERM, on_sigterm)

    def log(loss: float, val_loss=None) -> None:
        elapsed = time.time() - start
        tps = (tokens_done) / elapsed if elapsed > 0 else 0.0
        remaining = max(0, args.max_tokens - tokens_done)
        eta = remaining / tps if tps > 0 else 0.0
        session_elapsed = elapsed
        session_remaining = max(0.0, args.session_hours * 3600 - elapsed)
        epoch = (tokens_done / train_tokens_total) if train_tokens_total > 0 else None
        obj = {
            "state": state,
            "step": step,
            "total_steps": total_steps,
            "tokens": tokens_done,
            "max_tokens": args.max_tokens,
            "loss": round(loss, 5),
            "val_loss": None if val_loss is None else round(val_loss, 5),
            "best_val": None if best_val == float("inf") else round(best_val, 5),
            "epoch": None if epoch is None else round(epoch, 4),
            "train_tokens": train_tokens_total,
            "lr": optimizer.param_groups[0]["lr"],
            "tokens_per_sec": round(tps, 1),
            "elapsed_sec": round(elapsed, 1),
            "eta_sec": round(eta, 1),
            "session_elapsed_sec": round(session_elapsed, 1),
            "session_remaining_sec": round(session_remaining, 1),
            "optimizer": opt_name,
            "device": device,
            "updated_at": datetime.now(timezone.utc).isoformat(),
        }
        write_json(metrics_path, obj)
        append_csv(csv_path, obj)

    print(
        f"device={device} params={sum(p.numel() for p in params)/1e6:.1f}M "
        f"tokens_per_step={tokens_per_step} total_steps={total_steps}",
        flush=True,
    )

    try:
        while tokens_done < args.max_tokens:
            for x, y in loader:
                if tokens_done >= args.max_tokens:
                    state = "done"
                    break
                if os.path.exists(stop_file):
                    state = "stopped"
                    stop_reason = "stop-file"
                    break
                if time.time() - start > (args.session_hours * 3600 - 120):
                    state = "session_limit"
                    stop_reason = "session-time"
                    break

                lr = lr_at(step, total_steps, args.lr, args.warmup, args.min_lr_ratio)
                for g in optimizer.param_groups:
                    g["lr"] = lr

                x = x.to(device, non_blocking=True)
                y = y.to(device, non_blocking=True)

                with torch.cuda.amp.autocast(dtype=torch.float16, enabled=use_amp):
                    out = model(input_ids=x, labels=y)
                    loss = out.loss

                scaler.scale(loss / args.grad_accum).backward()

                if (step + 1) % args.grad_accum == 0:
                    scaler.unscale_(optimizer)
                    torch.nn.utils.clip_grad_norm_(params, 1.0)
                    scaler.step(optimizer)
                    scaler.update()
                    optimizer.zero_grad(set_to_none=True)

                tokens_done += x.numel()
                step += 1
                running_loss += float(loss.detach().item())
                running_count += 1

                if step % args.log_every == 0:
                    avg = running_loss / max(1, running_count)
                    last_loss = avg
                    running_loss = 0.0
                    running_count = 0
                    log(avg)
                    print(
                        f"step={step}/{total_steps} tokens={tokens_done/1e6:.1f}M "
                        f"loss={avg:.4f} lr={lr:.2e} "
                        f"tps={(tokens_done)/(time.time()-start):.0f}",
                        flush=True,
                    )

                if step % args.eval_every == 0 and val_ds is not None:
                    model.eval()
                    vals = []
                    with torch.no_grad():
                        for k in range(args.eval_batches):
                            vx, vy = val_ds[(k * 7919) % len(val_ds)]
                            vx = vx.unsqueeze(0).to(device)
                            vy = vy.unsqueeze(0).to(device)
                            with torch.cuda.amp.autocast(dtype=torch.float16, enabled=use_amp):
                                vout = model(input_ids=vx, labels=vy)
                            vals.append(float(vout.loss.detach().item()))
                    val_avg = sum(vals) / len(vals)
                    improved = val_avg < best_val
                    best_val = min(best_val, val_avg)
                    if improved:
                        save_checkpoint("best", promote=False)
                    model.train()
                    train_avg = running_loss / max(1, running_count) if running_count else float(loss.detach().item())
                    last_loss = train_avg
                    log(train_avg, val_loss=val_avg)
                    epoch_now = tokens_done / train_tokens_total if train_tokens_total else 0.0
                    print(
                        f"step={step}/{total_steps} tokens={tokens_done/1e6:.1f}M "
                        f"loss={train_avg:.4f} val_loss={val_avg:.4f} "
                        f"best_val={best_val:.4f} epoch={epoch_now:.3f} "
                        f"lr={lr:.2e} tps={(tokens_done)/(time.time()-start):.0f}",
                        flush=True,
                    )

                if step % args.save_every == 0 or time.time() - last_save > 1800:
                    save_checkpoint(str(step))
                    last_save = time.time()
                    print("checkpoint saved", flush=True)

            if state in ("stopped", "session_limit", "done"):
                break
    except KeyboardInterrupt:
        state = "stopped"
        stop_reason = "interrupt"
    finally:
        try:
            save_checkpoint("last")
        except Exception as exc:  # noqa: BLE001
            print(f"checkpoint failed: {exc}", flush=True)

    elapsed = time.time() - start
    log(last_loss)
    print(f"finished state={state} reason={stop_reason} "
          f"tokens={tokens_done} elapsed={elapsed/3600:.2f}h", flush=True)


if __name__ == "__main__":
    main()
