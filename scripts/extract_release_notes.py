#!/usr/bin/env python3
"""Extract structured release notes for the target version from RELEASE_NOTES.md.

Falls back to structured git commit log generation if a version heading is not
present yet, and optionally appends a SHA-256 checksums table from --checksums-dir.
"""

from __future__ import annotations

import argparse
import hashlib
from pathlib import Path
import re
import subprocess
import sys


def read_version(root: Path, override: str | None) -> str:
    if override and override.strip():
        return override.strip().lstrip("vV")
    version_file = root / "VERSION"
    if version_file.is_file():
        return version_file.read_text(encoding="utf-8").strip().lstrip("vV")
    return "1.0.0"


def extract_section(notes_path: Path, version: str) -> str | None:
    if not notes_path.is_file():
        return None
    lines = notes_path.read_text(encoding="utf-8").splitlines()
    pattern = re.compile(rf"^##\s+\[?v?{re.escape(version)}\]?(?:\s|$|-)")
    captured: list[str] = []
    in_section = False
    for line in lines:
        if line.startswith("## "):
            if in_section:
                break
            if pattern.match(line):
                in_section = True
                continue
        elif in_section:
            captured.append(line)
    body = "\n".join(captured).strip()
    return body or None


def generate_from_git(root: Path, version: str) -> str:
    try:
        tags = subprocess.check_output(
            ["git", "tag", "--sort=-v:refname"], cwd=root, text=True, stderr=subprocess.DEVNULL
        ).splitlines()
        range_spec = f"{tags[0]}..HEAD" if tags else "-n25"
        cmd = ["git", "log", "--pretty=format:- %s (`%h`)", range_spec]
        commits = subprocess.check_output(cmd, cwd=root, text=True, stderr=subprocess.DEVNULL).strip()
    except (OSError, subprocess.SubprocessError):
        commits = ""

    return "\n".join(
        [
            f"### Highlights for v{version}",
            "- Automated multi-platform release build across Android, Windows, macOS, and Linux.",
            "",
            "### Changes",
            commits if commits else "- Maintenance and stability improvements.",
        ]
    ).strip()


def build_checksums_table(artifacts_dir: Path) -> str:
    files = sorted(p for p in artifacts_dir.rglob("*") if p.is_file())
    if not files:
        return ""
    rows = [
        "### SHA-256 Checksums",
        "| File | Size (MB) | SHA-256 |",
        "| --- | ---: | --- |",
    ]
    for path in files:
        digest = hashlib.sha256()
        with path.open("rb") as f:
            while chunk := f.read(1024 * 1024):
                digest.update(chunk)
        size_mb = path.stat().st_size / (1024.0 * 1024.0)
        rows.append(f"| `{path.name}` | {size_mb:.2f} MB | `{digest.hexdigest()}` |")
    return "\n".join(rows)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--version", type=str, default=None)
    parser.add_argument("--checksums-dir", type=Path, default=None)
    parser.add_argument("--output", type=Path, default=None)
    args = parser.parse_args()

    version = read_version(args.root, args.version)
    notes = extract_section(args.root / "RELEASE_NOTES.md", version)
    if not notes:
        notes = generate_from_git(args.root, version)

    sections = [notes]
    if args.checksums_dir and args.checksums_dir.is_dir():
        table = build_checksums_table(args.checksums_dir)
        if table:
            sections.append(table)

    final_body = "\n\n".join(sections).strip() + "\n"
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(final_body, encoding="utf-8")
    else:
        sys.stdout.write(final_body)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
