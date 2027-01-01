#!/usr/bin/env python3
"""
Align and reorder one or more `.env*` files to match the structure of `.env.example`
without exposing, printing, or losing any secret values.

Usage:
    python scripts/sync_env.py .env .env.staging .env.local
    python scripts/sync_env.py --template .env.example --dry-run --backup .env .env.prod
"""

from __future__ import annotations

import argparse
import re
import shutil
import sys
from pathlib import Path

ACTIVE_KV_RE = re.compile(r"^([A-Za-z_][A-Za-z0-9_]*)=(.*)$")
COMMENTED_KV_RE = re.compile(r"^#\s*([A-Za-z_][A-Za-z0-9_]*)=(.*)$")


def detect_newline(text: str) -> str:
    return "\r\n" if "\r\n" in text else "\n"


def parse_target_env(path: Path) -> tuple[dict[str, str], str]:
    """Return mapping of active KEY -> raw RHS value (without newline) and detected newline."""
    raw = path.read_text(encoding="utf-8")
    newline = detect_newline(raw)
    values: dict[str, str] = {}
    for line in raw.splitlines():
        match = ACTIVE_KV_RE.match(line)
        if match:
            key, rhs = match.group(1), match.group(2)
            values[key] = rhs
    return values, newline


def sync_file(
    template_lines: list[str],
    target_path: Path,
    *,
    dry_run: bool = False,
    backup: bool = False,
) -> None:
    if not target_path.exists():
        print(f"[SKIP] {target_path}: file does not exist.", file=sys.stderr)
        return

    target_values, newline = parse_target_env(target_path)
    used_keys: set[str] = set()
    output_lines: list[str] = []

    kept_keys: list[str] = []
    added_active_keys: list[str] = []
    uncommented_from_target: list[str] = []

    # First pass: determine which keys appear as ACTIVE in the template so a key
    # listed both commented and active only emits once with the target value.
    template_active_keys: set[str] = set()
    for line in template_lines:
        m = ACTIVE_KV_RE.match(line)
        if m:
            template_active_keys.add(m.group(1))

    for line in template_lines:
        active_match = ACTIVE_KV_RE.match(line)
        if active_match:
            key, default_rhs = active_match.group(1), active_match.group(2)
            if key in target_values:
                output_lines.append(f"{key}={target_values[key]}")
                used_keys.add(key)
                kept_keys.append(key)
            else:
                output_lines.append(f"{key}={default_rhs}")
                added_active_keys.append(key)
            continue

        commented_match = COMMENTED_KV_RE.match(line)
        if commented_match:
            key = commented_match.group(1)
            if key in target_values and key not in template_active_keys and key not in used_keys:
                output_lines.append(f"{key}={target_values[key]}")
                used_keys.add(key)
                uncommented_from_target.append(key)
            else:
                output_lines.append(line)
            continue

        output_lines.append(line)

    extra_keys = [k for k in target_values.keys() if k not in used_keys]
    if extra_keys:
        if output_lines and output_lines[-1] != "":
            output_lines.append("")
        output_lines.append("# ------------------------------------------------------------------------------")
        output_lines.append("# Extra / Custom keys preserved from existing file (not present in template)")
        output_lines.append("# ------------------------------------------------------------------------------")
        for key in extra_keys:
            output_lines.append(f"{key}={target_values[key]}")

    # Summary prints ONLY key counts and key names — NEVER values/secrets.
    mode = "DRY-RUN" if dry_run else "UPDATED"
    print(
        f"[{mode}] {target_path}: "
        f"reordered={len(kept_keys)}, "
        f"uncommented_active={len(uncommented_from_target)}, "
        f"added_defaults={len(added_active_keys)}, "
        f"extra_preserved={len(extra_keys)}"
    )
    if added_active_keys:
        print(f"  + added keys (template default): {', '.join(added_active_keys)}")
    if extra_keys:
        print(f"  * extra keys preserved: {', '.join(extra_keys)}")

    if dry_run:
        return

    if backup:
        backup_path = target_path.with_name(f"{target_path.name}.bak")
        shutil.copy2(target_path, backup_path)
        print(f"  backup written: {backup_path}")

    rendered = newline.join(output_lines) + newline
    target_path.write_text(rendered, encoding="utf-8")


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(
        description="Reorder and align .env* files to match .env.example without exposing secrets."
    )
    parser.add_argument(
        "files",
        nargs="+",
        help="Space-separated list of target .env* file paths to adapt.",
    )
    parser.add_argument(
        "--template",
        default=".env.example",
        help="Path to structural template file (default: .env.example).",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Preview changes (counts and key names only) without modifying files.",
    )
    parser.add_argument(
        "--backup",
        action="store_true",
        help="Save a <file>.bak copy before overwriting each file.",
    )
    args = parser.parse_args(argv)

    template_path = Path(args.template)
    if not template_path.exists():
        print(f"[ERROR] Template file not found: {template_path}", file=sys.stderr)
        return 1

    template_lines = template_path.read_text(encoding="utf-8").splitlines()
    for raw_path in args.files:
        sync_file(
            template_lines=template_lines,
            target_path=Path(raw_path),
            dry_run=args.dry_run,
            backup=args.backup,
        )
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
