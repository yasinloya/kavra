#!/usr/bin/env python3
"""Download a starter corpus from permissively licensed GitHub repositories.

Only repositories whose LICENSE file is detected as MIT / Apache-2.0 / BSD / ISC /
Unlicense / CC0 are kept; everything else is rejected by build_corpus.py.

This is a bootstrap corpus so the training pipeline can be tested end to end.
For a serious model, replace it with The Stack v2 (permissive subset) or your
own repositories and increase --total-mb.

Usage:
    python3 fetch_starter_repos.py --out ../data --total-mb 250
"""
import argparse
import io
import json
import os
import shutil
import subprocess
import sys
import tarfile
import urllib.error
import urllib.request

# owner/repo -> expected license (documentation only; build_corpus verifies)
REPOS = [
    # Python
    "pallets/flask", "psf/requests", "pytest-dev/pytest", "tiangolo/fastapi",
    "encode/httpx", "sqlalchemy/sqlalchemy", "Textualize/rich", "pallets/jinja",
    # C
    "jqlang/jq",
    # C++
    "nlohmann/json", "fmtlib/fmt", "google/googletest", "simdjson/simdjson",
    # JavaScript / TypeScript
    "axios/axios", "expressjs/express", "microsoft/TypeScript", "vuejs/core",
    # Java / Kotlin
    "square/retrofit", "square/okhttp",
]


ALLOWED = {"MIT", "Apache-2.0", "BSD-3-Clause", "BSD-2-Clause", "ISC",
           "Unlicense", "0BSD", "CC0-1.0"}


def repo_license(repo: str) -> str:
    """Ask GitHub for the SPDX id; empty string when unknown."""
    try:
        out = subprocess.check_output(
            ["gh", "api", f"repos/{repo}", "--jq", ".license.spdx_id // \"\""],
            text=True, stderr=subprocess.DEVNULL,
        ).strip()
        return out
    except Exception:
        return ""


def gh_token() -> str:
    try:
        return subprocess.check_output(["gh", "auth", "token"], text=True).strip()
    except Exception:
        return ""


def download(repo: str, dest: str, token: str) -> bool:
    headers = {"User-Agent": "kavra-corpus-builder"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    for branch in ("main", "master"):
        url = f"https://codeload.github.com/{repo}/tar.gz/refs/heads/{branch}"
        req = urllib.request.Request(url, headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=120) as resp:
                data = resp.read()
        except urllib.error.HTTPError as e:
            if e.code == 404:
                continue
            print(f"  ! {repo} {branch}: HTTP {e.code}", flush=True)
            return False
        except Exception as e:
            print(f"  ! {repo} {branch}: {e}", flush=True)
            return False
        try:
            with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as tar:
                root = os.path.commonpath([m.name.split("/")[0] for m in tar.getmembers()])
                tar.extractall(dest, filter="data")
            src = os.path.join(dest, root)
            target = os.path.join(dest, repo.replace("/", "__"))
            os.rename(src, target)
            print(f"  + {repo} ({len(data)//1024} KB)", flush=True)
            return True
        except Exception as e:
            print(f"  ! {repo} extract: {e}", flush=True)
            return False
    print(f"  ! {repo}: no main/master branch", flush=True)
    return False


def main() -> None:
    here = os.path.dirname(os.path.abspath(__file__))
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=os.path.join(here, "data"))
    ap.add_argument("--total-mb", type=float, default=250.0)
    ap.add_argument("--max-per-repo-mb", type=float, default=10.0)
    ap.add_argument("--repos", nargs="*", default=REPOS)
    args = ap.parse_args()

    work = os.path.join(args.out, "repos")
    os.makedirs(work, exist_ok=True)
    token = gh_token()

    got = []
    for repo in args.repos:
        print(f"-> {repo}", flush=True)
        spdx = repo_license(repo)
        if spdx in ALLOWED:
            print(f"  license: {spdx}", flush=True)
        elif spdx in ("NOASSERTION", ""):
            print("  license: not detected by GitHub, will inspect files", flush=True)
        else:
            print(f"  skip: license {spdx}", flush=True)
            continue
        if not download(repo, work, token):
            continue
        target = os.path.join(work, repo.replace("/", "__"))
        if spdx in ALLOWED:
            # Authoritative SPDX marker so build_corpus does not guess.
            marker = os.path.join(target, "SPDX_LICENSE")
            if not os.path.exists(marker):
                with open(marker, "w", encoding="utf-8") as f:
                    f.write(f"SPDX-License-Identifier: {spdx}\n")
        got.append(target)

    if not got:
        raise SystemExit("no repository downloaded")

    out_file = os.path.join(args.out, "corpus.jsonl")
    stats_file = os.path.join(args.out, "corpus-stats.json")
    cmd = [
        sys.executable, os.path.join(here, "build_corpus.py"),
        "--input", *got,
        "--out", out_file,
        "--total-mb", str(args.total_mb),
        "--max-per-repo-mb", str(args.max_per_repo_mb),
        "--stats", stats_file,
    ]
    print("running:", " ".join(cmd[-6:]), flush=True)
    subprocess.run(cmd, check=True)

    # Repo trees are no longer needed once corpus.jsonl is written.
    shutil.rmtree(work, ignore_errors=True)
    size = os.path.getsize(out_file) / (1024 * 1024)
    print(f"corpus: {out_file} ({size:.1f} MB)", flush=True)
    print(json.dumps(json.load(open(stats_file, encoding="utf-8")), indent=2), flush=True)


if __name__ == "__main__":
    main()
