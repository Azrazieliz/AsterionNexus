#!/usr/bin/env python3
"""Record native artifact provenance and actual Linux symbol requirements.

This is build/qualification tooling. Distributed readers do not require Python.
"""
import argparse
import hashlib
import json
from pathlib import Path
import platform
import re
import subprocess
import sys


def digest(path):
    value = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            value.update(chunk)
    return value.hexdigest()


def version_key(value):
    parts = tuple(map(int, value.split(".")))
    return parts + (0,) * (3 - len(parts))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--max-glibc", help="Reject Linux artifacts exceeding this ABI requirement")
    args = parser.parse_args()
    names = (["asterion-store.exe", "asterion-studio.exe", "asterion_store.dll"]
             if sys.platform == "win32" else ["asterion-store", "asterion-studio", "libasterion_store.so"])
    artifacts = []
    for name in names:
        path = args.directory / name
        if not path.is_file():
            raise SystemExit(f"Required native artifact is missing: {name}")
        item = {"name": name, "bytes": path.stat().st_size, "sha256": digest(path)}
        if sys.platform.startswith("linux"):
            symbols = subprocess.check_output(["readelf", "--version-info", str(path)], text=True)
            versions = sorted(set(re.findall(r"\bGLIBC_(\d+\.\d+(?:\.\d+)?)\b", symbols)), key=version_key)
            item["required_glibc"] = versions[-1] if versions else None
            dynamic = subprocess.check_output(["readelf", "--dynamic", str(path)], text=True)
            item["linked_sonames"] = re.findall(r"\(NEEDED\).*?\[(.*?)\]", dynamic)
            if args.max_glibc and versions and version_key(versions[-1]) > version_key(args.max_glibc):
                raise SystemExit(f"{name} requires GLIBC {versions[-1]}, exceeding release baseline {args.max_glibc}")
        artifacts.append(item)
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
    dirty = bool(subprocess.check_output(["git", "status", "--porcelain"], text=True).strip())
    receipt = {"schema": "asterion/native-platform-receipt/v1", "source_revision": revision,
               "source_dirty": dirty, "platform": platform.platform(), "machine": platform.machine(),
               "build_libc": platform.libc_ver(), "linux_maximum_glibc": args.max_glibc,
               "artifacts": artifacts,
               "qualification": "artifact provenance and native ABI requirement; not physical-device acceptance"}
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(receipt, indent=2) + "\n")
    print(json.dumps({"status": "passed", "artifacts": artifacts, "receipt": str(args.output)}))


if __name__ == "__main__":
    main()
