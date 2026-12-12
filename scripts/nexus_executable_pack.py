#!/usr/bin/env python3
"""Transport already-preserved Asterion Executable first editions; never make a grant."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import struct
import tempfile

MAGIC = b"NEXEXE01"
FORMAT = "asterion.initial-owned-baselines/1"
PROFILES = tuple(f"K{i:02}" for i in range(1, 8)) + tuple(f"E{i:02}" for i in range(1, 10))
EXECUTABLES = PROFILES[7:]
HASH_FIELDS = ("revision", "manifestChunk", "candidateSha256", "closureDigest")
FIELDS = frozenset((*HASH_FIELDS, "namespace", "profile"))
HASH = re.compile(r"[0-9a-f]{64}")
OWNER = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
MAX_MANIFEST = 65536
MAX_WIRE = (1 << 63) - 1
BLOCK = 128 * 1024


def _unique_pairs(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"Duplicate manifest field: {key}")
        result[key] = value
    return result


def _regular(path):
    before = path.lstat()
    if not stat.S_ISREG(before.st_mode):
        raise ValueError("Select an exact regular file, not a link or directory")
    stream = path.open("rb")
    try:
        actual = os.fstat(stream.fileno())
        if not stat.S_ISREG(actual.st_mode) or not os.path.samestat(before, actual):
            raise ValueError("Selected file changed while opening")
        return stream, actual.st_size
    except BaseException:
        stream.close()
        raise


def _manifest(path):
    src, size = _regular(path)
    with src:
        if not 1 <= size <= MAX_MANIFEST:
            raise ValueError("Manifest budget exceeded")
        raw = src.read(MAX_MANIFEST + 1)
        if len(raw) != size:
            raise ValueError("Manifest changed while reading")
    return _manifest_bytes(raw)


def _manifest_bytes(raw):
    doc = json.loads(raw.decode("utf-8"), object_pairs_hook=_unique_pairs)
    if type(doc) is not dict or set(doc) != {"schema", "files"} or doc["schema"] != FORMAT:
        raise ValueError("Expected the existing first-edition cohort manifest")
    rows = doc["files"]
    if type(rows) is not list or len(rows) != len(PROFILES):
        raise ValueError("The manifest must name all sixteen first editions in bootstrap order")
    owners, files = set(), set()
    for wanted, row in zip(PROFILES, rows):
        if (type(row) is not dict or set(row) != FIELDS or row["profile"] != wanted
                or type(row["namespace"]) is not str or not OWNER.fullmatch(row["namespace"])
                or any(type(row[key]) is not str or not HASH.fullmatch(row[key]) for key in HASH_FIELDS)):
            raise ValueError(f"Invalid exact first-edition pins for {wanted}")
        owners.add(row["namespace"])
        files.add(row["candidateSha256"])
    if len(owners) != len(rows) or len(files) != len(rows):
        raise ValueError("First-edition namespaces and exact package bytes must be distinct")
    canonical = json.dumps(doc, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
    return canonical, rows[7:]


def export(manifest, files, output, maximum_bytes):
    if type(maximum_bytes) is not int or not 1 <= maximum_bytes <= MAX_WIRE:
        raise ValueError("Supply the independently approved pack byte ceiling")
    if set(files) != set(EXECUTABLES):
        raise ValueError("Supply exactly E01 through E09; Knowledge bytes never enter this pack")
    canonical, rows = _manifest(Path(manifest))
    output = Path(output)
    if output.exists() or output.is_symlink():
        raise FileExistsError("Never replace an existing pack")
    whole = hashlib.sha256()
    remaining = maximum_bytes
    temp = None
    try:
        with tempfile.NamedTemporaryFile(prefix=".nexexec-", suffix=".pending", dir=output.parent,
                                         delete=False) as dest:
            temp = Path(dest.name)

            def write(data):
                nonlocal remaining
                if len(data) > remaining:
                    raise ValueError("Pack exceeds the independent byte ceiling")
                remaining -= len(data)
                if dest.write(data) != len(data):
                    raise OSError("Short pack write")
                whole.update(data)

            write(MAGIC)
            write(struct.pack(">I", len(canonical)))
            write(canonical)
            for row in rows:
                profile = row["profile"]
                source, size = _regular(Path(files[profile]))
                with source:
                    if not 200 <= size <= remaining - 8:
                        raise ValueError(f"{profile} is outside the permitted pack extent")
                    write(struct.pack(">Q", size))
                    digest = hashlib.sha256()
                    left = size
                    while left:
                        block = source.read(min(BLOCK, left))
                        if not block:
                            raise ValueError(f"{profile} was truncated during export")
                        write(block)
                        digest.update(block)
                        left -= len(block)
                    if source.read(1) or digest.hexdigest() != row["candidateSha256"]:
                        raise ValueError(f"{profile} is not the exact preserved file in the manifest")
            dest.flush()
            os.fsync(dest.fileno())
        # Publish only complete bytes, without racing a pre-existing destination.
        # Fails closed on a filesystem that cannot atomically create a hard link.
        os.link(temp, output)
    finally:
        if temp is not None:
            temp.unlink(missing_ok=True)
    return {
        "packSha256": whole.hexdigest(),
        "manifestSha256": hashlib.sha256(canonical).hexdigest(),
        "bytes": maximum_bytes - remaining,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, required=True)
    parser.add_argument("--file", action="append", required=True, metavar="PROFILE=PATH")
    parser.add_argument("--maximum-bytes", type=int, required=True)
    parser.add_argument("--output", type=Path, required=True)
    options = parser.parse_args()
    selected = {}
    for item in options.file:
        role, sep, path = item.partition("=")
        if not sep or not path or role not in EXECUTABLES or role in selected:
            parser.error("Pass one --file Ei=PATH for each distinct E01 through E09")
        selected[role] = Path(path)
    try:
        result = export(options.manifest, selected, options.output, options.maximum_bytes)
    except (OSError, ValueError) as problem:
        parser.exit(1, f"Executable pack not exported: {problem}\n")
    print(json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    main()
