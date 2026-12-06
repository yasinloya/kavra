#!/usr/bin/env python3
"""GGUF doğrulayıcı / validator (Kavra).

Kullanım:
    python3 tools/gguf_check.py /sdcard/Download/Kavra/model.gguf
    python3 tools/gguf_check.py model.gguf --expect-layers 24 --expect-vocab 16384

Dosyayı belleğe almaz: yalnızca başlık + tensör tablosu okunur, ardından
tensör veri aralıkları dosya boyutuna göre denetlenir. Çıkış kodu 0 = geçerli,
1 = geçersiz. Açık model indirmez; yalnızca yerel dosyayı inceler.
"""
import argparse
import json
import os
import struct
import sys

MAGIC = b"GGUF"

# metadata value types
SCALAR = {
    0: ("B", 1),   # uint8
    1: ("b", 1),   # int8
    2: ("H", 2),   # uint16
    3: ("h", 2),   # int16
    4: ("I", 4),   # uint32
    5: ("i", 4),   # int32
    6: ("f", 4),   # float32
    7: ("?", 1),   # bool
    10: ("Q", 8),  # uint64
    11: ("q", 8),  # int64
    12: ("d", 8),  # float64
}
TYPE_STRING = 8
TYPE_ARRAY = 9

GGML_TYPES = {
    0: "F32", 1: "F16", 2: "Q4_0", 3: "Q4_1", 6: "Q5_0", 7: "Q5_1",
    8: "Q8_0", 9: "Q8_1", 10: "Q2_K", 11: "Q3_K", 12: "Q4_K", 13: "Q5_K",
    14: "Q6_K", 15: "Q8_K", 16: "IQ2_XXS", 17: "IQ2_XS", 18: "IQ3_XXS",
    19: "IQ1_S", 20: "IQ4_NL", 21: "IQ3_S", 22: "IQ2_S", 23: "IQ4_XS",
    24: "I8", 25: "I16", 26: "I32", 27: "I64", 28: "F64", 29: "IQ1_M",
    30: "BF16", 34: "TQ1_0", 35: "TQ2_0", 39: "MXFP4",
}

# Values mirror enum llama_ftype in llama.h (not the ggml tensor types).
FILE_TYPES = {
    0: "F32", 1: "F16", 2: "Q4_0", 3: "Q4_1", 7: "Q8_0", 8: "Q5_0",
    9: "Q5_1", 10: "Q2_K", 11: "Q3_K_S", 12: "Q3_K_M", 13: "Q3_K_L",
    14: "Q4_K_S", 15: "Q4_K_M", 16: "Q5_K_S", 17: "Q5_K_M", 18: "Q6_K",
    19: "IQ2_XXS", 20: "IQ2_XS", 21: "Q2_K_S", 22: "IQ3_XS", 23: "IQ3_XXS",
    24: "IQ1_S", 25: "IQ4_NL", 26: "IQ3_S", 27: "IQ3_M", 28: "IQ2_S",
    29: "IQ2_M", 30: "IQ4_XS", 31: "IQ1_M", 32: "BF16", 36: "TQ1_0",
    37: "TQ2_0", 38: "MXFP4_MOE", 39: "NVFP4", 40: "Q1_0", 41: "Q2_0",
    42: "F8_E4M3",
}


class Reader:
    def __init__(self, f, size):
        self.f = f
        self.size = size
        self.pos = 0

    def read(self, n):
        if n < 0 or self.pos + n > self.size:
            raise EOFError("dosya sonu aşıldı")
        b = self.f.read(n)
        if len(b) != n:
            raise EOFError("eksik okuma")
        self.pos += n
        return b

    def u32(self):
        return struct.unpack("<I", self.read(4))[0]

    def u64(self):
        return struct.unpack("<Q", self.read(8))[0]

    def string(self, limit=1 << 20):
        n = self.u64()
        if n > limit:
            raise ValueError(f"dize çok uzun ({n})")
        return self.read(n).decode("utf-8", "replace")


def read_value(r, vtype):
    if vtype in SCALAR:
        fmt, n = SCALAR[vtype]
        return struct.unpack("<" + fmt, r.read(n))[0]
    if vtype == TYPE_STRING:
        return r.string()
    if vtype == TYPE_ARRAY:
        etype = r.u32()
        count = r.u64()
        if count > 50_000_000:
            raise ValueError(f"dizi çok büyük ({count})")
        if etype in SCALAR and count:
            # Hızlı yol: sayısal diziyi tek okumada atla.
            fmt, n = SCALAR[etype]
            total = count * n
            if total > 512 * 1024 * 1024:
                raise ValueError("dizi 512 MB'tan büyük")
            r.read(total)
            return f"<{count} x tip {etype}>"
        if etype == TYPE_STRING:
            for _ in range(count):
                r.string()
            return f"<{count} dize>"
        for _ in range(count):
            read_value(r, etype)
        return f"<{count} x tip {etype}>"
    raise ValueError(f"bilinmeyen metadata tipi {vtype}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("path")
    ap.add_argument("--expect-layers", type=int, default=0)
    ap.add_argument("--expect-vocab", type=int, default=0)
    ap.add_argument("--expect-arch", default="")
    ap.add_argument("--json", action="store_true")
    args = ap.parse_args()

    path = os.path.abspath(args.path)
    size = os.path.getsize(path)
    problems = []
    meta = {}
    tensors = []

    with open(path, "rb") as f:
        r = Reader(f, size)
        magic = r.read(4)
        if magic != MAGIC:
            print(f"GEÇERSİZ: sihirli bayt {magic!r} (GGUF değil)")
            return 1
        version = r.u32()
        if version not in (2, 3):
            problems.append(f"desteklenmeyen GGUF sürümü {version}")
        n_tensors = r.u64()
        n_kv = r.u64()
        if not (0 < n_tensors <= 100_000):
            problems.append(f"tensör sayısı anormal: {n_tensors}")
        if not (0 < n_kv <= 4096):
            problems.append(f"metadata sayısı anormal: {n_kv}")

        alignment = 32
        for _ in range(n_kv):
            key = r.string(4096)
            vtype = r.u32()
            val = read_value(r, vtype)
            meta[key] = val
            if key == "general.alignment" and isinstance(val, int):
                if 8 <= val <= 4096:
                    alignment = val

        for _ in range(n_tensors):
            name = r.string(512)
            n_dims = r.u32()
            if n_dims > 8:
                raise ValueError(f"{name}: boyut sayısı {n_dims}")
            dims = [r.u64() for _ in range(n_dims)]
            ttype = r.u32()
            offset = r.u64()
            tensors.append((name, dims, ttype, offset))

        header_end = r.pos
        data_start = (header_end + alignment - 1) // alignment * alignment
        if data_start > size:
            problems.append("hizalama sonrası veri başlangıcı dosya dışında")

    arch = str(meta.get("general.architecture", ""))
    block_count = meta.get(f"{arch}.block_count", 0) if arch else 0
    ctx_len = meta.get(f"{arch}.context_length", 0) if arch else 0
    embd = meta.get(f"{arch}.embedding_length", 0) if arch else 0
    heads = meta.get(f"{arch}.attention.head_count", 0) if arch else 0
    kv_heads = meta.get(f"{arch}.attention.head_count_kv", 0) if arch else 0
    vocab = meta.get("tokenizer.ggml.tokens", "")
    if isinstance(vocab, str) and vocab.startswith("<"):
        try:
            vocab_n = int(vocab.split()[0][1:])
        except Exception:
            vocab_n = 0
    else:
        vocab_n = 0
    file_type = meta.get("general.file_type", -1)
    quant = FILE_TYPES.get(file_type, f"tip {file_type}") if isinstance(file_type, int) else "?"

    offsets = [t[3] for t in tensors]
    if offsets != sorted(offsets):
        problems.append("tensör veri ofsetleri artan sırada değil")
    max_end = data_start + (max(offsets) if offsets else 0)
    if max_end > size:
        problems.append(f"tensör verisi dosya dışında ({max_end} > {size})")

    if args.expect_arch and arch != args.expect_arch:
        problems.append(f"mimari {arch!r}, beklenen {args.expect_arch!r}")
    if args.expect_layers and block_count != args.expect_layers:
        problems.append(f"katman {block_count}, beklenen {args.expect_layers}")
    if args.expect_vocab and vocab_n != args.expect_vocab:
        problems.append(f"vocab {vocab_n}, beklenen {args.expect_vocab}")

    ttypes = {}
    for _, _, tt, _ in tensors:
        ttypes[GGML_TYPES.get(tt, f"tip {tt}")] = ttypes.get(GGML_TYPES.get(tt, f"tip {tt}"), 0) + 1

    info = {
        "path": path,
        "size_bytes": size,
        "version": version,
        "tensors": n_tensors,
        "metadata": n_kv,
        "arch": arch,
        "name": meta.get("general.name", ""),
        "block_count": block_count,
        "context_length": ctx_len,
        "embedding_length": embd,
        "heads": heads,
        "kv_heads": kv_heads,
        "vocab": vocab_n,
        "quant": quant,
        "file_type": file_type,
        "split_count": meta.get("split.count", 1),
        "chat_template": bool(meta.get("tokenizer.chat_template")),
        "tensor_types": ttypes,
        "data_start": data_start,
        "ok": not problems,
        "problems": problems,
    }

    if args.json:
        print(json.dumps(info, ensure_ascii=False, indent=2))
    else:
        print(f"Dosya      : {path}")
        print(f"Boyut      : {size / (1024 * 1024):.1f} MB")
        print(f"GGUF       : v{version} · {n_tensors} tensör · {n_kv} metadata")
        print(f"Model      : {info['name']} · {arch} · {quant}")
        print(f"Yapı       : {block_count} katman · {embd} gizli · "
              f"{heads} kafa / {kv_heads} KV · bağlam {ctx_len}")
        print(f"Sözlük     : {vocab_n} token · chat template: "
              f"{'var' if info['chat_template'] else 'YOK'}")
        print(f"Tensörler  : " + ", ".join(f"{k}×{v}" for k, v in sorted(ttypes.items())))
        if problems:
            print("SONUÇ      : GEÇERSİZ")
            for p in problems:
                print("  - " + p)
        else:
            print("SONUÇ      : GEÇERLİ")

    return 0 if not problems else 1


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (EOFError, ValueError, OSError) as e:
        print(f"GEÇERSİZ: {e}")
        sys.exit(1)
