"""Private, explicitly pinned release inputs. No exporter, issuer or native authorization."""
import hashlib
import json
import os
import re
from pathlib import Path
import zipfile

import nexus_executable_pack as wire

ROOT = Path(__file__).resolve().parents[1]
FOLDER = "nexus-executables"
PACK = "assets/" + FOLDER + "/first-edition.nexexec"
GRANT = "assets/" + FOLDER + "/receiver-grant.json"
VARIABLES = ("NEXUS_EXECUTABLE_ASSET_DIR", "NEXUS_EXECUTABLE_PACK_SHA256", "NEXUS_EXECUTABLE_GRANT_SHA256")


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def _json(raw):
    require(isinstance(raw, str), "Expected UTF-8 Executable metadata")
    obj = json.loads(raw, object_pairs_hook=wire._unique_pairs)
    require(isinstance(obj, dict), "Expected an Executable bundle control object")
    return obj


def _check_pack(path, expected, grant):
    # Reuse the exporter's cohort rules. This is a transport check, not
    # cryptographic validation of a native package or the Motion witness.
    source, size = wire._regular(path)
    with source as stream:
        opening = grant["opening"]
        limits = (opening["maximumStoreBytes"], opening["resources"]["read_bytes"])
        require(all(type(n) is int and size <= n <= wire.MAX_WIRE for n in limits),
                "Executable pack exceeds independent grant limits")
        digest = hashlib.sha256()

        def take(n):
            data = stream.read(n)
            require(len(data) == n, "Truncated Executable pack")
            digest.update(data)
            return data

        require(take(8) == wire.MAGIC, "Expected the original Executable pack")
        length = int.from_bytes(take(4), "big")
        require(0 < length <= wire.MAX_MANIFEST, "Invalid cohort extent")
        raw = take(length)
        canonical, rows = wire._manifest_bytes(raw)
        require(canonical == raw and hashlib.sha256(raw).hexdigest() == grant["manifestSha256"],
                "Unexpected Executable cohort")
        proof = _json(grant["preCreator"]["signed"])
        require(set(proof) == {"schema", "creatorNamespace", "seed", "seedObservation"}
                and set(proof["seedObservation"]) == {"task", "requestDigest", "truthDigest",
                                                      "observedSeedDigest", "instruments"}
                and proof["schema"] == "nexus.pre-creator-observation/1"
                and proof["creatorNamespace"] == rows[-1]["namespace"]
                and proof["seed"] == _json(raw.decode("utf-8"))["files"][5], "Wrong pre-Creator K06/E09 binding")
        for row in rows:
            require(row["namespace"] in opening["trustedKeys"], "Missing Executable public trust")
            remaining = int.from_bytes(take(8), "big")
            require(200 <= remaining <= size - stream.tell(), "Invalid Executable extent")
            member = hashlib.sha256()
            while remaining:
                block = take(min(remaining, wire.BLOCK))
                member.update(block)
                remaining -= len(block)
            require(member.hexdigest() == row["candidateSha256"], "Executable member does not match cohort")
        require(not stream.read(1) and digest.hexdigest() == expected, "Unexpected Executable pack bytes")
    return size


def sources(env=None):
    """The build never learns approved hashes by hashing its inputs."""
    env = os.environ if env is None else env
    root, pack_pin, grant_pin = (env.get(name) for name in VARIABLES)
    if root is None and pack_pin is None and grant_pin is None:
        return {}
    require(root and Path(root).is_absolute() and wire.HASH.fullmatch(pack_pin or "")
            and wire.HASH.fullmatch(grant_pin or "") and pack_pin != grant_pin,
            "Set a private release asset root and both independent Executable approvals")
    root = Path(root)
    folder = root / FOLDER
    require(not root.resolve().is_relative_to(ROOT) and not root.is_symlink()
            and not folder.is_symlink() and folder.resolve() == root.resolve() / FOLDER
            and set(root.iterdir()) == {folder}
            and {p.name for p in folder.iterdir()} == {Path(PACK).name, Path(GRANT).name},
            "Use a dedicated private asset directory outside the source checkout")
    control, n = wire._regular(folder / Path(GRANT).name)
    with control:
        require(0 < n <= 256 * 1024, "Invalid receiver grant extent")
        raw = control.read(n + 1)
    require(len(raw) == n and hashlib.sha256(raw).hexdigest() == grant_pin, "Receiver grant changed")
    grant = _json(raw.decode("utf-8"))
    require(set(grant) == {"schema", "packSha256", "manifestSha256", "opening", "preCreator"}
            and grant["schema"] == "nexus.executable-pack-grant/1" and grant["packSha256"] == pack_pin
            and set(grant["opening"]) <= {"trustedKeys", "revokedKeys", "minimumEpochs", "resources", "maximumStoreBytes"}
            and set(grant["preCreator"]) == {"signed", "signatureDerHex", "checkerSpkiHex", "frozen"},
            "Supply the separate public receiver grant for this exact pack")
    opening, witness = grant["opening"], grant["preCreator"]
    resources = opening["resources"]
    require(set(resources) == {"work", "memory_bytes", "read_bytes", "output_bytes", "wall_nanos", "cpu_nanos"}
            and all(type(n) is int and 0 < n <= wire.MAX_WIRE for n in resources.values())
            and opening["maximumStoreBytes"] >= 1024 * 1024, "Invalid native resource ceilings")
    keys, revoked = opening["trustedKeys"], opening.get("revokedKeys", [])
    epochs = opening.get("minimumEpochs", {})
    public_key = re.compile("[0-9a-fA-F]{64}").fullmatch
    require(isinstance(keys, dict) and 1 <= len(keys) <= 256
            and all(isinstance(group, list) and 1 <= len(group) <= 64
                    and all(public_key(key) for key in group) for group in keys.values())
            and isinstance(revoked, list) and len(revoked) <= 4096 and all(public_key(key) for key in revoked)
            and isinstance(epochs, dict) and len(epochs) <= 256
            and all(type(n) is int and 0 <= n <= wire.MAX_WIRE for n in epochs.values()),
            "Expected public Executable trust roots")
    frozen = witness["frozen"]
    require(set(frozen) == {"profile", "gate", "fixtures", "identity", "requestDigest", "truthDigest",
                            "workedEquations", "instruments"}
            and (frozen["profile"], frozen["gate"], frozen["fixtures"]) == ("K06", "G11", ["D23"])
            and len(witness["signed"].encode("utf-8")) <= 96 * 1024
            and re.fullmatch("3059301306072a8648ce3d020106082a8648ce3d03010703420004[0-9a-f]{128}",
                             witness["checkerSpkiHex"])
            and re.fullmatch("30(?:[0-9a-f]{2}){7,71}", witness["signatureDerHex"]),
            "Expected public P-256 checker evidence, not private or unrelated key material")
    size = _check_pack(folder / Path(PACK).name, pack_pin, grant)
    return {PACK: (size, pack_pin), GRANT: (n, grant_pin)}


def verify(apk, env=None):
    """Check both unsigned and signed payloads against independent source pins."""
    approved = sources(env)
    entries = [info for info in apk.infolist() if not info.is_dir() and
               (info.filename.startswith("assets/" + FOLDER + "/") or
                info.filename.endswith((".nexexec", "/receiver-grant.json")))]
    require(len(entries) == len(approved) and {e.filename for e in entries} == set(approved),
            "Unexpected or incomplete Executable APK payload")
    for entry in entries:
        size, pin = approved[entry.filename]
        require(entry.file_size == size and (entry.filename != PACK or entry.compress_type == zipfile.ZIP_STORED),
                "Unexpected Executable asset extent or compressed pack")
        with apk.open(entry) as stream:
            require(hashlib.file_digest(stream, "sha256").hexdigest() == pin, "Executable APK asset changed")
    return {name: pin for name, (_, pin) in approved.items()}


def receipt(components):
    if PACK not in components and GRANT not in components:
        return {"bundled": False}
    require(PACK in components and GRANT in components, "Missing Executable component proof")
    return {"bundled": True, "packSha256": components[PACK], "grantSha256": components[GRANT]}


if __name__ == "__main__":
    try:
        require(sources(), "Bundled release inputs missing")
    except (OSError, ValueError, TypeError, KeyError, AttributeError, RecursionError):
        raise SystemExit("Executable source admission failed. Check the separate public grant, source pair and pins.") from None
