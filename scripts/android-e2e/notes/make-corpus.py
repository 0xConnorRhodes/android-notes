#!/usr/bin/env python3
"""Build the realistic-vault corpus for scripts/android-e2e/notes/agenda-corpus.sh.

    COUCH_PASSWORD=... uv run --with requests scripts/android-e2e/notes/make-corpus.py \
        [--out /tmp/notes-corpus.tgz]

Pulls every live note from the `notes` CouchDB database (the vault the app
syncs from) and packs it as <out>, a tar.gz of a `notes/` directory with
the same relative paths the app stores, for

    E2E_NOTES_CORPUS=/tmp/notes-corpus.tgz android-e2e notes agenda-corpus

On 2026-11-28 that was 1790 notes / 3.0 MB; the app's own skip list drops
`s/`. The corpus is private (it is Connor's notes): the file is written
0600 and nothing is printed about note contents, only counts.

Credentials: COUCH_PASSWORD, else /run/secrets/couchdb/adminPassword
(the build host), else `sops -d --extract` on secrets.yaml at the repo root
(thinkpad) — the same extract path forge-secrets.gradle uses.
"""
import argparse
import io
import os
import subprocess
import sys
import tarfile
from pathlib import Path

import requests

DB = "notes"


def password(repo_root: Path) -> str:
    p = os.environ.get("COUCH_PASSWORD")
    if p:
        return p.strip()
    try:
        return Path("/run/secrets/couchdb/adminPassword").read_text().strip()
    except OSError:
        pass
    # Extract by key path, as forge-secrets.gradle does: a text scan for
    # `  adminPassword:` broke when the file's nesting changed (and there is
    # a second adminPassword under another top-level key).
    out = subprocess.run(
        ["sops", "-d", "--extract", '["couchdb"]["adminPassword"]', "secrets.yaml"],
        cwd=repo_root, capture_output=True, text=True, check=True,
    ).stdout.strip()
    if not out:
        sys.exit("couchdb.adminPassword not found in secrets.yaml")
    return out


def main() -> None:
    repo_root = Path(__file__).resolve().parents[3]
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="/tmp/notes-corpus.tgz")
    ap.add_argument("--url", default=os.environ.get("COUCH_URL", "https://db.example.com").rstrip("/"))
    args = ap.parse_args()

    s = requests.Session()
    s.auth = ("connor", password(repo_root))
    r = s.get(f"{args.url}/{DB}/_all_docs", params={"include_docs": "true"}, timeout=120)
    r.raise_for_status()

    files = {}
    for row in r.json()["rows"]:
        d = row.get("doc") or {}
        path, content = d.get("path"), d.get("content")
        if not path or not path.endswith(".org") or content is None:
            continue
        if d.get("_deleted") or d.get("deleted") or d.get("tombstone"):
            continue
        rel = path.lstrip("/")
        if rel.startswith("..") or "/../" in rel:
            continue
        files[rel] = content

    out = Path(args.out)
    out.unlink(missing_ok=True)
    fd = os.open(out, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "wb") as raw, tarfile.open(fileobj=raw, mode="w:gz") as tar:
        for rel in sorted(files):
            data = files[rel].encode("utf-8")
            info = tarfile.TarInfo(f"notes/{rel}")
            info.size, info.mode, info.mtime = len(data), 0o600, 0
            tar.addfile(info, io.BytesIO(data))

    n = len(files)
    print(f"corpus: {n} notes, {sum(len(c.encode()) for c in files.values()) / 1e6:.2f} MB -> {out}")
    if n < 1000:
        sys.exit("corpus is too small to be a realistic vault (the scenario requires >= 1000 notes)")


if __name__ == "__main__":
    main()
