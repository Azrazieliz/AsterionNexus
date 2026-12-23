"""Offline integer/string task authoring for E01–E03 and E05–E09.

This prepares fragments for an existing owner-authorized nativeConstruct
request, not a package, signature, admission policy, or publication. The
independent issuer and actual current receiver owner sign different domain
fingerprints of the same body. The separate carrier publisher commits the
record/export. Native still verifies the actual live role, trust and bytes.
"""
from hashlib import sha256
import json
import re
from unicodedata import category, normalize

DOMAIN = b"nexus-signed-task/1"
RECEIVER_DOMAIN = b"nexus-receiver-task-approval/1"
SCHEMA = "nexus.signed-task/1"
PIN = {"profile", "namespace", "revision", "sha256", "bytes", "manifestChunk"}
ROLES = {
    "E01": {"K01", "K02", "K03", "K04"},
    "E02": {"K01", "K02", "K03", "K04"},
    "E03": {"K02", "K03", "K04"},
    "E05": {"K05"},
    "E06": {"K01"},
    "E07": {"K01", "K02", "K03", "K04"},
    "E08": {"K01"},
    "E09": {"K01", "K02", "K03", "K04", "K05", "K06"},
}
HEX = r"[0-9a-f]{64}"
UUID = r"[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}"
U64 = 2**64 - 1


def exact(value, fields):
    if type(value) is not dict or set(value) != set(fields):
        raise ValueError("Exact signed task fields required")


def matches(pattern, value):
    if type(value) is not str or not re.fullmatch(pattern, value):
        raise ValueError("Canonical signed task identity required")
    return value


def positive(value, lower=1):
    if type(value) is not int or not lower <= value <= U64:
        raise ValueError("Exact signed task integer required")
    return value


def authored(value, ceiling=16 << 10):
    if (type(value) is not str or not value.strip() or "\0" in value or
            normalize("NFC", value) != value or len(value.encode("utf-8")) > ceiling):
        raise ValueError("Bounded exact authored task text required")


def bounded_integer(value, lower, upper):
    if type(value) is not int or not lower <= value <= upper:
        raise ValueError("Exact bounded task integer required")


def authored_line(value, ceiling=16 << 10):
    authored(value, ceiling)
    if value != value.strip() or any(category(c) == "Cc" or c in "\u2028\u2029" for c in value):
        raise ValueError("A signed line cannot be trimmed or split")


def _creator(request, namespace):
    if type(request) is not dict:
        raise ValueError("Exact signed Creator request required")
    derivative = request.get("derivative")
    if derivative not in ("K02", "K03", "K04", "K05", "K06"):
        raise ValueError("First Character and canonical issuance need their own approval")
    fields = {"derivative", "instruction", "originals"}
    if derivative == "K05":
        fields.add("artist")
    if derivative == "K06":
        fields.add("fps")
    exact(request, fields)
    instruction = request["instruction"]
    authored(instruction)
    if instruction.strip() != instruction or len(instruction.encode("utf-16-le")) // 2 > 4096:
        raise ValueError("Exact compatible Creator instruction required")
    if derivative == "K05":
        artist = request["artist"]
        authored_line(artist, 1024)
        if len(artist.encode("utf-16-le")) // 2 > 256:
            raise ValueError("Exact artist attribution exceeds its authorized format")
    if derivative == "K06":
        bounded_integer(request["fps"], 1, 240)
    paired = derivative in ("K02", "K05")
    minimum = 6 if paired else 4 if derivative == "K06" else 3
    originals = request["originals"]
    if type(originals) is not list or len(originals) < minimum or (paired and len(originals) % 2):
        raise ValueError("Incomplete signed Creator evidence sequence")
    objects, hashes = set(), set()
    allowed_mimes = ("audio/wav",) if derivative == "K05" else ("image/png", "image/jpeg", "image/webp")
    for item in originals:
        exact(item, ("object", "sha256", "bytes", "mime"))
        object_id = matches(re.escape(namespace + ":") + UUID, item["object"])
        sha = matches(HEX, item["sha256"])
        bounded_integer(item["bytes"], 1, 2**63 - 1)
        if item["mime"] not in allowed_mimes or object_id in objects or sha in hashes:
            raise ValueError("Distinct exact compatible Creator originals must be embedded")
        objects.add(object_id)
        hashes.add(sha)


def _body(body):
    exact(body, ("schema", "purpose", "issuer", "epoch", "notBefore", "expiresAt",
                 "carrier", "receiver", "project", "sources", "request"))
    carrier, receiver, request = (body[name] for name in ("carrier", "receiver", "request"))
    exact(carrier, ("profile", "namespace", "object"))
    exact(receiver, ("profile", "namespace", "revision", "sha256"))
    role = receiver["profile"]
    ns = matches(UUID, carrier["namespace"])
    target = matches(UUID, receiver["namespace"])
    issuer = matches(UUID, body["issuer"])
    matches(re.escape(ns + ":") + UUID, carrier["object"])
    if len({ns, target, issuer}) != 3:
        raise ValueError("Task carrier, tool and independent approver must differ")
    if body["schema"] != SCHEMA or body["purpose"] != "run" or carrier["profile"] not in ROLES.get(role, set()):
        raise ValueError("Unsupported signed task scope")
    for field in ("revision", "sha256"):
        matches(HEX, receiver[field])
    if body["project"] != "":
        matches(UUID, body["project"])
    positive(body["epoch"], 0)
    start = positive(body["notBefore"], 0)
    positive(body["expiresAt"], start + 1)
    sources = body["sources"]
    limit = 3 if role == "E03" else 0 if role in {"E05", "E08", "E09"} else 256
    if type(sources) is not list or len(sources) > limit:
        raise ValueError("Unsupported signed task source roster")
    if role == "E06" and len(sources) != 1:
        raise ValueError("One exact independently retained Voice evidence file is required")
    source_role = "voice-evidence" if role == "E06" else "conditioning"
    seen = {ns, target}
    for source in sources:
        exact(source, PIN | {"role"})
        source_ns = matches(UUID, source["namespace"])
        if source["role"] != source_role or source["profile"] not in ROLES[role] or source_ns in seen:
            raise ValueError("Ambiguous or incompatible source")
        seen.add(source_ns)
        positive(source["bytes"])
        for field in ("revision", "sha256", "manifestChunk"):
            matches(HEX, source[field])
    if role == "E03" and len({row.get("profile") for row in sources if isinstance(row, dict)}) != len(sources):
        raise ValueError("Geometry needs one pinned revision per conditioning role")
    if role == "E03":
        exact(request, ("instruction", "construction"))
        authored(request["construction"])
    elif role == "E05":
        exact(request, ("instruction", "score", "bpm", "beats", "bars", "seed"))
        bounded_integer(request["bpm"], 30, 300)
        bounded_integer(request["beats"], 1, 16)
        bounded_integer(request["bars"], 1, 128)
        authored_line(request["seed"], 256)
        if type(request["score"]) is not list or not 1 <= len(request["score"]) <= 128:
            raise ValueError("Exact ordered Sound sections required")
        for section in request["score"]:
            authored_line(section)
            if "|" in section:
                raise ValueError("A signed section cannot add alternate notation")
    elif role == "E06":
        exact(request, ("phrases", "pauseMs", "seed"))
        bounded_integer(request["pauseMs"], 0, 5000)
        authored_line(request["seed"], 256)
        phrases = request["phrases"]
        if type(phrases) is not list or not 1 <= len(phrases) <= 1024:
            raise ValueError("Exact ordered Voice phrases required")
        for phrase in phrases:
            authored_line(phrase, 131072)
        if sum(len(phrase.encode("utf-8")) for phrase in phrases) + len(phrases) - 1 > 131072:
            raise ValueError("The exact Voice text exceeds its receiver capacity")
    elif role == "E07":
        if type(request) is dict and ("revisionOf" in request or "section" in request):
            exact(request, ("instruction", "revisionOf", "section"))
            prior = request["revisionOf"]
            exact(prior, ("id", "file", "bytes", "sha256"))
            matches(UUID, prior["id"])
            matches(HEX, prior["sha256"])
            if prior["file"] != "output-0.txt":
                raise ValueError("An exact retained Writing result is required")
            bounded_integer(prior["bytes"], 1, 2**63 - 1)
            bounded_integer(request["section"], 1, 2**31 - 1)
        else:
            exact(request, ("instruction", "continuations"))
            if type(request["continuations"]) is not list:
                raise ValueError("Exact continuation array required")
            for text in request["continuations"]:
                authored(text)
    elif role == "E08":
        exact(request, ("instruction", "original"))
        original = request["original"]
        exact(original, ("object", "sha256", "bytes", "mime"))
        matches(re.escape(ns + ":") + UUID, original["object"])
        matches(HEX, original["sha256"])
        positive(original["bytes"])
        if original["mime"] not in {"image/png", "image/jpeg", "image/webp"}:
            raise ValueError("Compatible exact image original required")
    elif role == "E09":
        _creator(request, ns)
    else:
        exact(request, ("instruction", "width", "height", "seed"))
        if positive(request["width"], 16) * positive(request["height"], 16) > (2**31 - 1) // 4:
            raise ValueError("Image dimensions exceed the existing RGBA address boundary")
        authored(request["seed"], 256)
    if role != "E06":
        authored(request["instruction"])
    return role


def _fingerprint(body, domain):
    _body(body)
    data = json.dumps(body, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False).encode("utf-8")
    if len(data) > 160 << 10:
        raise ValueError("Signed task statement too large")
    return sha256(b"ASTERION/request/v1\0" + len(domain).to_bytes(8, "little") + domain +
                  len(data).to_bytes(8, "little") + data).hexdigest()


def statement_fingerprint(body):
    """The independent approval signs this lower-case ASCII digest."""
    return _fingerprint(body, DOMAIN)


def receiver_fingerprint(body):
    """The current receiver owner countersigns this distinct ASCII digest."""
    return _fingerprint(body, RECEIVER_DOMAIN)


def export_fragment(body, proof, receiver_approval):
    """Return one exact record, typed contract and export for nativeConstruct."""
    role = _body(body)
    statement_fingerprint(body)
    for evidence in (proof, receiver_approval):
        exact(evidence, ("publicKey", "signature"))
        matches(HEX, evidence["publicKey"])
        matches(r"[0-9a-f]{128}", evidence["signature"])
    if proof["publicKey"] == receiver_approval["publicKey"]:
        raise ValueError("Independent and receiver approvals cannot use the same key")
    operation = f"nexus.task.{role.lower()}/1"
    object_id = body["carrier"]["object"]
    # Fixed deterministic CBOR map with text keys ordered by encoded length.
    def encoded(value):
        raw = value.encode("ascii")
        return (bytes([0x60 + len(raw)]) if len(raw) < 24 else bytes([0x78, len(raw)])) + raw

    wire = b"\xa2" + encoded("schema") + encoded("nexus.signed-task-export/1") + encoded("operation") + encoded(operation)
    domain = b"chunk/v1/" + (6).to_bytes(2, "little")
    key = sha256(b"ASTERION\0SHA256\0" + len(domain).to_bytes(8, "little") + domain +
                 len(wire).to_bytes(8, "little") + wire).hexdigest()
    payload = json.loads(json.dumps({"body": body, "proof": proof, "receiverApproval": receiver_approval},
                                    ensure_ascii=False))
    export = {"object": object_id, "contract": key,
              "policy": {"method": "nexusSignedTask", "purpose": "run"}}
    if role == "E09":
        # These objects must already exist, or be supplied separately by the
        # authorized carrier publisher. Preparation never creates media.
        export["closureRoots"] = [{"id": item["object"]} for item in body["request"]["originals"]]
    return {"records": {"objects": {object_id: {"id": object_id, "kind": "Object",
                                               "type": "nexus:signed-task", "payload": payload}}},
            "chunks": [{"kind": 6, "bytes": list(wire), "expectedDigest": key,
                        "expectedSha256": sha256(wire).hexdigest()}],
            "exports": {operation: export}}
