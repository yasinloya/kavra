#!/usr/bin/env python3
"""Train the 16K BPE tokenizer used by Kavra / Repus.

The vocabulary must include code (Python first, C/C++ second) and Turkish text.
Special tokens are fixed; the Android app and GGUF conversion rely on these ids.
"""
import argparse
import json
import os

from tokenizers import Tokenizer, decoders, models, pre_tokenizers, trainers

SPECIAL_TOKENS = [
    "<pad>",        # 0
    "<s>",          # 1
    "</s>",         # 2
    "<|im_start|>", # 3
    "<|im_end|>",   # 4
    "<tool_call>",  # 5
    "</tool_call>", # 6
]

CHAT_TEMPLATE = (
    "{% for message in messages %}"
    "{{ '<|im_start|>' + message['role'] + '\\n' + message['content'] + '<|im_end|>' + '\\n' }}"
    "{% endfor %}"
    "{% if add_generation_prompt %}{{ '<|im_start|>assistant\\n' }}{% endif %}"
)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--input", nargs="+", required=True,
                    help="text/code files or directories used to learn the vocabulary")
    ap.add_argument("--out", default="tokenizer")
    ap.add_argument("--vocab-size", type=int, default=16384)
    args = ap.parse_args()

    files = []
    for path in args.input:
        if os.path.isdir(path):
            for root, _, names in os.walk(path):
                for n in names:
                    if n.endswith((".txt", ".md", ".py", ".c", ".h", ".cpp", ".hpp",
                                   ".js", ".ts", ".java", ".kt", ".sql", ".sh", ".jsonl")):
                        files.append(os.path.join(root, n))
        else:
            files.append(path)
    if not files:
        raise SystemExit("no input files found")

    tok = Tokenizer(models.BPE(unk_token=None))
    tok.pre_tokenizer = pre_tokenizers.ByteLevel(add_prefix_space=False)
    tok.decoder = decoders.ByteLevel()
    trainer = trainers.BpeTrainer(
        vocab_size=args.vocab_size,
        min_frequency=2,
        special_tokens=SPECIAL_TOKENS,
        initial_alphabet=pre_tokenizers.ByteLevel.alphabet(),
        show_progress=True,
    )
    tok.train(files, trainer=trainer)

    os.makedirs(args.out, exist_ok=True)
    tok.save(os.path.join(args.out, "tokenizer.json"))

    # HuggingFace wrapper config: same identifiers, ChatML template.
    cfg = {
        "tokenizer_class": "PreTrainedTokenizerFast",
        "bos_token": "<s>",
        "eos_token": "</s>",
        "unk_token": None,
        "pad_token": "<pad>",
        "add_bos_token": True,
        "add_eos_token": False,
        "clean_up_tokenization_spaces": False,
        "chat_template": CHAT_TEMPLATE,
    }
    with open(os.path.join(args.out, "tokenizer_config.json"), "w", encoding="utf-8") as f:
        json.dump(cfg, f, ensure_ascii=False, indent=2)

    with open(os.path.join(args.out, "special_tokens_map.json"), "w", encoding="utf-8") as f:
        json.dump({
            "bos_token": "<s>",
            "eos_token": "</s>",
            "pad_token": "<pad>",
        }, f, ensure_ascii=False, indent=2)

    print(f"vocab={tok.get_vocab_size()} files={len(files)} out={args.out}")


if __name__ == "__main__":
    main()
