#!/usr/bin/env python3
"""Build a hotfix archive from release dex files and print version.json metadata.

The archive is loaded before the base APK classes on the next app start. Build a
release APK first, then run this script with --id and --version.
"""
from __future__ import annotations
import argparse, hashlib, json, zipfile
from pathlib import Path


def md5(path: Path) -> str:
    h = hashlib.md5()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--id", required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--base-version-code", type=int, required=True)
    parser.add_argument("--dex-dir", default="app/build/intermediates/dex/release/minifyReleaseWithR8")
    parser.add_argument("--output", default="dist/hotfix.zip")
    parser.add_argument("--version-json", default="version.json")
    args = parser.parse_args()

    dex_dir = Path(args.dex_dir)
    dex_files = sorted(dex_dir.glob("classes*.dex"), key=lambda p: (len(p.name), p.name))
    if not dex_files:
        raise SystemExit(f"No classes*.dex found in {dex_dir}; build release first")
    output = Path(args.output)
    output.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(output, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        for dex in dex_files:
            archive.write(dex, dex.name)
    digest = md5(output)
    data = {
        "version_code": args.base_version_code,
        "version_name": f"v{args.version}",
        "apk_name": f"my-tv-0_{args.version}.apk",
        "apk_url": f"https://github.com/351493913/my-tv-0/releases/download/v{args.version}/my-tv-0_{args.version}.apk",
        "hotfix": {
            "id": args.id,
            "version": args.version,
            "url": f"https://github.com/351493913/my-tv-0/releases/download/v{args.version}/hotfix-{args.id}.zip",
            "md5": digest,
            "size": output.stat().st_size,
            "base_version_code": args.base_version_code,
        },
    }
    Path(args.version_json).write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"archive": str(output), "md5": digest, "size": output.stat().st_size}, ensure_ascii=False))


if __name__ == "__main__":
    main()
