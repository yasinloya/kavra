#!/usr/bin/env python3
"""Print the live Kaggle log tail without waiting for the run to finish.

The CLI only returns logs once a session is over; the streaming endpoint used
by the web UI works while the kernel runs. This script reads for a few seconds
and exits.

Usage: python3 training/kaggle/watch.py [owner/kernel] [seconds]
"""
import sys
import time

from kaggle.api.kaggle_api_extended import KaggleApi


def main() -> None:
    kernel = sys.argv[1] if len(sys.argv) > 1 else "yasintakhirov/kavra-code-650m"
    seconds = float(sys.argv[2]) if len(sys.argv) > 2 else 20.0

    api = KaggleApi()
    api.authenticate()
    start = time.time()
    tail = []
    for event in api.kernels_logs_stream(kernel):
        data = event.get("data", "")
        if data:
            tail.append(data)
            # Keep memory bounded; we only print the recent window.
            if len(tail) > 4000:
                tail = tail[-2000:]
        if time.time() - start > seconds:
            break
    sys.stdout.write("".join(tail[-1200:]))
    if not tail:
        print("(no log events yet)")


if __name__ == "__main__":
    main()
