#!/usr/bin/env python3
"""Instruction / agent tuning (SFT) for Kavra / Repus.

Input: JSONL, one sample per line. Two accepted shapes:

  {"messages": [{"role": "user", "content": "..."}, {"role": "assistant", "content": "..."}]}
  {"prompt": "...", "response": "..."}

Loss is masked to the assistant spans; prompt tokens are ignored. This is where
the model learns answers and the <tool_call>{...}</tool_call> format.
"""
import argparse
import json
import math
import os
import random
import time

import torch
from torch.utils.data import DataLoader, Dataset


def read_samples(path):
    out = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            obj = json.loads(line)
            if "messages" in obj:
                msgs = obj["messages"]
            elif "prompt" in obj and "response" in obj:
                msgs = [
                    {"role": "user", "content": obj["prompt"]},
                    {"role": "assistant", "content": obj["response"]},
                ]
            else:
                continue
            if len(msgs) >= 2 and msgs[-1].get("role") == "assistant":
                out.append(msgs)
    return out


class SftDataset(Dataset):
    def __init__(self, samples, tokenizer, seq_len):
        self.items = []
        self.seq_len = seq_len
        for msgs in samples:
            try:
                full = tokenizer.apply_chat_template(
                    msgs, tokenize=True, add_generation_prompt=False
                )
                prefix = tokenizer.apply_chat_template(
                    msgs[:-1], tokenize=True, add_generation_prompt=True
                )
            except Exception:
                continue
            if len(full) > seq_len:
                full = full[:seq_len]
            prefix_len = min(len(prefix), len(full))
            labels = [-100] * prefix_len + full[prefix_len:]
            if all(l == -100 for l in labels):
                continue
            self.items.append((full, labels))
        if not self.items:
            raise SystemExit("no usable SFT samples")

    def __len__(self):
        return len(self.items)

    def __getitem__(self, i):
        return self.items[i]


def collate(batch, pad_id):
    maxlen = max(len(x) for x, _ in batch)
    xs, ys, mask = [], [], []
    for x, y in batch:
        pad = maxlen - len(x)
        xs.append(x + [pad_id] * pad)
        ys.append(y + [-100] * pad)
        mask.append([1] * len(x) + [0] * pad)
    return (
        torch.tensor(xs, dtype=torch.long),
        torch.tensor(ys, dtype=torch.long),
        torch.tensor(mask, dtype=torch.long),
    )


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--model-dir", required=True,
                    help="pretraining run folder containing ckpt_last.pt + config")
    ap.add_argument("--tokenizer", default="tokenizer")
    ap.add_argument("--data", nargs="+", required=True)
    ap.add_argument("--out", default="runs/kavra-sft")
    ap.add_argument("--seq-len", type=int, default=4096)
    ap.add_argument("--micro-batch", type=int, default=1)
    ap.add_argument("--grad-accum", type=int, default=16)
    ap.add_argument("--epochs", type=int, default=2)
    ap.add_argument("--lr", type=float, default=1e-5)
    ap.add_argument("--seed", type=int, default=1337)
    args = ap.parse_args()

    random.seed(args.seed)
    torch.manual_seed(args.seed)

    from transformers import AutoTokenizer, LlamaConfig, LlamaForCausalLM

    tok = AutoTokenizer.from_pretrained(args.tokenizer, trust_remote_code=False)
    pad_id = tok.pad_token_id if tok.pad_token_id is not None else 0

    with open(os.path.join(args.model_dir, "config.json"), encoding="utf-8") as f:
        cfg = LlamaConfig(**json.load(f))
    cfg.use_cache = False

    model = LlamaForCausalLM(cfg)
    ckpt = os.path.join(args.model_dir, "ckpt_last.pt")
    state = torch.load(ckpt, map_location="cpu", weights_only=False)
    model.load_state_dict(state["model"])

    device = "cuda" if torch.cuda.is_available() else "cpu"
    use_amp = device == "cuda"
    model.to(device)
    model.train()
    model.gradient_checkpointing_enable()

    samples = []
    for p in args.data:
        samples.extend(read_samples(p))
    random.shuffle(samples)
    ds = SftDataset(samples, tok, args.seq_len)
    loader = DataLoader(
        ds, batch_size=args.micro_batch, shuffle=True, drop_last=False,
        collate_fn=lambda b: collate(b, pad_id),
    )

    opt = torch.optim.AdamW(model.parameters(), lr=args.lr, betas=(0.9, 0.95),
                            weight_decay=0.01)
    scaler = torch.cuda.amp.GradScaler(enabled=use_amp)
    steps_per_epoch = max(1, math.ceil(len(loader) / args.grad_accum))
    total_steps = steps_per_epoch * args.epochs

    os.makedirs(args.out, exist_ok=True)
    global_step = 0
    start = time.time()
    running = 0.0
    count = 0

    for epoch in range(args.epochs):
        opt.zero_grad(set_to_none=True)
        for i, (x, y, mask) in enumerate(loader):
            x, y, mask = x.to(device), y.to(device), mask.to(device)
            with torch.cuda.amp.autocast(dtype=torch.float16, enabled=use_amp):
                out = model(input_ids=x, attention_mask=mask, labels=y)
                loss = out.loss
            scaler.scale(loss / args.grad_accum).backward()

            if (i + 1) % args.grad_accum == 0:
                for g in opt.param_groups:
                    g["lr"] = args.lr * 0.5 * (
                        1 + math.cos(math.pi * min(1.0, global_step / total_steps))
                    )
                scaler.unscale_(opt)
                torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
                scaler.step(opt)
                scaler.update()
                opt.zero_grad(set_to_none=True)
                global_step += 1

            running += float(loss.detach().item())
            count += 1
            if (i + 1) % 20 == 0:
                print(f"epoch={epoch+1} step={i+1}/{len(loader)} "
                      f"loss={running/max(1,count):.4f} "
                      f"tok/s={int(count*x.numel()/(time.time()-start))}",
                      flush=True)
                running = 0.0
                count = 0

    final = os.path.join(args.out, "ckpt_last.pt")
    torch.save({"model": model.state_dict(), "step": global_step, "config": vars(cfg)}, final)
    with open(os.path.join(args.out, "metrics.json"), "w", encoding="utf-8") as f:
        json.dump({
            "state": "done",
            "stage": "sft",
            "epochs": args.epochs,
            "samples": len(ds),
            "steps": global_step,
            "elapsed_sec": round(time.time() - start, 1),
        }, f, indent=2)
    print(f"SFT done: {final}", flush=True)


if __name__ == "__main__":
    main()
