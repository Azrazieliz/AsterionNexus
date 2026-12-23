"""Independent read-only Checkpoint 19 byte, identity and closure observations.

This reader does not import the native library, its CBOR/locator implementation,
the package writer or any product model. It accepts a host-opened ordinary file
descriptor and a bounded observation budget. It never evaluates a Mechanism.
Cryptographic origin, the host's trust decision, closure completeness and
domain competence are reported separately.

Generic codec/crypto API references:
https://python-zstandard.readthedocs.io/en/latest/decompressor.html
https://cryptography.io/en/44.0.0/hazmat/primitives/asymmetric/ed25519/
https://www.rfc-editor.org/rfc/rfc8878.html
"""
from __future__ import annotations

from contextlib import contextmanager
from dataclasses import dataclass
from hashlib import sha256
import math
import os
import stat
import struct
import unicodedata
import uuid

from .contracts import OwnedFault


def fail(code, message, **details):
    raise OwnedFault(code, message, **details)


@dataclass(frozen=True)
class Limits:
    raw_record_bytes: int = 64 << 20
    stored_record_bytes: int = 64 << 20
    directory_bytes: int = 64 << 20
    directory_entries: int = 1_000_000
    recovery_scan_bytes: int = 8 << 20
    recovery_candidates: int = 256
    zstd_window_log: int = 25
    read_bytes: int = 1 << 30
    cbor_items: int = 1_000_000
    cbor_depth: int = 128
    closure_chunks: int = 1_000_000
    closure_bytes: int = 64 << 30
    closure_depth: int = 1024

    def __post_init__(self):
        if any(type(value) is not int or value <= 0 for value in vars(self).values()) or not 10 <= self.zstd_window_log <= 30:
            fail("invalid_budget", "Independent reader limits must be explicit positive integers")


class Allocation:
    def __init__(self, budget):
        self.budget, self.bytes, self.closed = budget, 0, False

    def reserve(self, size):
        if self.closed or type(size) is not int or size < 0:
            fail("invalid_budget", "Closed or invalid independent allocation")
        self.budget.charge(reserve=size)
        self.bytes += size

    def close(self):
        if not self.closed:
            self.budget.release(self.bytes)
            self.bytes, self.closed = 0, True

    def release(self, size):
        if self.closed or type(size) is not int or not 0 <= size <= self.bytes:
            fail("invalid_budget", "Independent allocation release mismatch")
        self.budget.release(size)
        self.bytes -= size

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()


@dataclass(frozen=True, slots=True)
class Node:
    kind: str
    value: object
    start: int
    end: int

    def field(self, key):
        if self.kind != "map":
            fail("invalid_cbor", "Native record requires a CBOR map")
        kind = "uint" if type(key) is int and key >= 0 else "text"
        for candidate, value in self.value:
            if candidate.kind == kind and candidate.value == key:
                return value
        fail("invalid_cbor", "Native record lacks an exact required field", field=key)

    def fields(self, expected):
        if self.kind != "map" or len(self.value) != len(expected):
            fail("invalid_cbor", "Native envelope field set differs")
        actual = []
        for key, _ in self.value:
            if key.kind != "uint":
                fail("invalid_cbor", "Native envelope field must be an unsigned integer")
            actual.append(key.value)
        if set(actual) != set(expected):
            fail("invalid_cbor", "Native envelope has missing or additional fields")
        return self


def expect(node, kind):
    if node.kind != kind:
        fail("invalid_cbor", "Native value has the wrong exact type", expected=kind, actual=node.kind)
    return node.value


def uint(node, maximum=(1 << 64) - 1):
    value = expect(node, "uint")
    if value > maximum:
        fail("invalid_cbor", "Native unsigned value exceeds its declared field")
    return value


def raw(node, length=None):
    value = expect(node, "bytes")
    if length is not None and len(value) != length:
        fail("invalid_cbor", "Native byte field has an invalid extent")
    return bytes(value)


def tagged(node, tag, length):
    actual, value = expect(node, "tag")
    if actual != tag:
        fail("invalid_identity", "Native identity tag differs")
    return raw(value, length)


def valid_uuid(value):
    return len(value) == 16 and value[6] >> 4 == 4 and value[8] & 0xC0 == 0x80


def namespace(node):
    value = tagged(node, 60002, 16)
    if not valid_uuid(value):
        fail("invalid_identity", "Namespace is not a UUIDv4 identity")
    return value


def semantic(node):
    value = tagged(node, 60000, 32)
    if not valid_uuid(value[:16]) or not valid_uuid(value[16:]):
        fail("invalid_identity", "Semantic identity contains a non-UUIDv4 component")
    return value


def chunk_ref(node):
    tag, body = expect(node, "tag")
    values = expect(body, "array")
    if tag != 60003 or len(values) != 3:
        fail("invalid_closure", "Actual native chunk reference is malformed")
    return tagged(values[0], 60001, 32), uint(values[1], 65535), uint(values[2])


def domain_hash(domain, payload):
    state = sha256(b"ASTERION\0SHA256\0")
    state.update(struct.pack("<Q", len(domain)))
    state.update(domain)
    state.update(struct.pack("<Q", len(payload)))
    state.update(payload)
    return state.digest()


def chunk_hash(kind, payload):
    return domain_hash(b"chunk/v1/" + struct.pack("<H", kind), payload)


def _head(major, value):
    if value < 24:
        return bytes([(major << 5) | value])
    for bound, marker, form in ((255, 24, ">B"), (65535, 25, ">H"), (0xFFFFFFFF, 26, ">I"), ((1 << 64) - 1, 27, ">Q")):
        if value <= bound:
            return bytes([(major << 5) | marker]) + struct.pack(form, value)
    fail("invalid_cbor", "CBOR argument exceeds uint64")


def _text(value):
    encoded = value.encode("utf-8")
    return _head(3, len(encoded)) + encoded


def _less(left, right):
    for a, b in zip(left, right):
        if a != b:
            return a < b
    return len(left) < len(right)


def _exact_float(value, form):
    try:
        reconstructed = struct.unpack(form, struct.pack(form, value))[0]
    except (OverflowError, struct.error):
        return False
    return reconstructed == value and (value != 0.0 or math.copysign(1.0, reconstructed) == math.copysign(1.0, value))


class CborDocument:
    """Canonical CBOR with exact integer/float/tag/map-key distinctions."""
    def __init__(self, payload, budget, limits=Limits(), *, borrowed=False):
        self.allocation, self.budget, self.limits = Allocation(budget), budget, limits
        self.data, self.at, self.items, self.root = memoryview(payload), 0, 0, None
        try:
            if not borrowed:
                self.allocation.reserve(len(payload))
            self.root = self._node(0)
            if self.at != len(self.data):
                fail("invalid_cbor", "Trailing bytes after a canonical CBOR value")
        except UnicodeError as error:
            self.close()
            raise OwnedFault("invalid_cbor", "Native canonical text is not valid UTF-8") from error
        except BaseException:
            self.close()
            raise

    def _take(self, length):
        if length < 0 or self.at + length > len(self.data):
            fail("invalid_cbor", "Truncated canonical CBOR value")
        value = self.data[self.at:self.at + length]
        self.at += length
        return value

    def _argument(self, extra):
        if extra < 24:
            return extra
        if extra not in (24, 25, 26, 27):
            fail("invalid_cbor", "Indefinite or reserved CBOR argument")
        size = 1 << (extra - 24)
        value = int.from_bytes(self._take(size), "big")
        if value < (24, 256, 65536, 1 << 32)[extra - 24]:
            fail("invalid_cbor", "Nonpreferred CBOR integer or length")
        return value

    def _node(self, depth):
        self.budget.charge(work=8)
        self.items += 1
        if depth > self.limits.cbor_depth or self.items > self.limits.cbor_items:
            fail("resource_exhausted", "Independent CBOR depth or item grant exhausted")
        self.allocation.reserve(192)
        start = self.at
        first = self._take(1)[0]
        major, extra = first >> 5, first & 31
        if major == 7:
            if extra in (20, 21, 22):
                return Node("null" if extra == 22 else "bool", None if extra == 22 else extra == 21, start, self.at)
            if extra not in (25, 26, 27):
                fail("invalid_cbor", "Unsupported CBOR simple value")
            encoded = self._take((2, 4, 8)[extra - 25])
            value = struct.unpack((">e", ">f", ">d")[extra - 25], encoded)[0]
            if (extra == 25 and math.isnan(value) and bytes(encoded) != b"\x7e\x00") or (extra > 25 and math.isnan(value)):
                fail("invalid_cbor", "Noncanonical NaN representation")
            if extra == 26 and _exact_float(value, ">e") or extra == 27 and _exact_float(value, ">f"):
                fail("invalid_cbor", "Nonpreferred floating-point width")
            return Node("float", value, start, self.at)
        argument = self._argument(extra)
        if major in (0, 1):
            return Node("uint" if major == 0 else "negative", argument, start, self.at)
        if major in (2, 3):
            encoded = self._take(argument)
            if major == 2:
                return Node("bytes", encoded, start, self.at)
            self.allocation.reserve(argument * 4 + 128)
            with Allocation(self.budget) as scratch:
                scratch.reserve(argument * 8 + 128)
                text = bytes(encoded).decode("utf-8", "strict")
                if unicodedata.normalize("NFC", text) != text:
                    fail("invalid_cbor", "Native canonical text is not NFC")
            self.budget.charge(work=argument)
            return Node("text", text, start, self.at)
        if major in (4, 5):
            terms = argument * (2 if major == 5 else 1)
            if terms > self.limits.cbor_items - self.items or terms > len(self.data) - self.at:
                fail("resource_exhausted", "CBOR declared collection exceeds remaining input or item grant")
            self.allocation.reserve(argument * (128 if major == 5 else 32) + 128)
            values, previous = [], None
            for _ in range(argument):
                item = self._node(depth + 1)
                if major == 4:
                    values.append(item)
                else:
                    key = self.data[item.start:item.end]
                    if previous is not None:
                        self.budget.charge(work=len(previous) + len(key))
                        if not _less(previous, key):
                            fail("invalid_cbor", "Duplicate or unordered canonical map key")
                    previous = key
                    values.append((item, self._node(depth + 1)))
            return Node("array" if major == 4 else "map", tuple(values), start, self.at)
        if major == 6:
            return Node("tag", (argument, self._node(depth + 1)), start, self.at)
        fail("invalid_cbor", "Unknown CBOR major type")

    def span(self, node):
        return self.data[node.start:node.end]

    def close(self):
        self.root, self.data = None, None
        self.allocation.close()

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()


def crc32c(value):
    state = 0xFFFFFFFF
    for octet in value:
        state ^= octet
        for _ in range(8):
            state = (state >> 1) ^ (0x82F63B78 if state & 1 else 0)
    return state ^ 0xFFFFFFFF


def _point_nonweak(encoded):
    """Bounded point admission before a generic Ed25519 verifier.

    Reject small-order keys and R as required by the strict native profile.
    This is public-data field arithmetic; signing is never implemented here.
    """
    if len(encoded) != 32:
        fail("invalid_signature", "Ed25519 compressed point extent")
    p = (1 << 255) - 19
    d = -121665 * pow(121666, p - 2, p) % p
    word = int.from_bytes(encoded, "little")
    y, sign = word & ((1 << 255) - 1), word >> 255
    if y >= p:
        fail("invalid_signature", "Noncanonical Ed25519 point")
    denominator = (d * y * y + 1) % p
    if not denominator:
        fail("invalid_signature", "Invalid public point field denominator")
    ratio = (y * y - 1) * pow(denominator, p - 2, p) % p
    x = pow(ratio, (p + 3) // 8, p)
    if x * x % p != ratio:
        x = x * pow(2, (p - 1) // 4, p) % p
    if x * x % p != ratio or x == 0 and sign:
        fail("invalid_signature", "Ed25519 point is not canonically on curve")
    if x & 1 != sign:
        x = p - x
    for _ in range(3):
        xx, yy = x * x % p, y * y % p
        t = d * xx * yy % p
        if (1 + t) % p == 0 or (1 - t) % p == 0:
            fail("invalid_signature", "Invalid public point doubling denominator")
        x, y = 2 * x * y * pow((1 + t) % p, p - 2, p) % p, (yy + xx) * pow((1 - t) % p, p - 2, p) % p
    if x == 0 and y == 1:
        fail("invalid_signature", "Small-order Ed25519 point")


def verify_signature(key, signature, message, budget):
    try:
        from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey
        from cryptography.exceptions import InvalidSignature
    except ImportError as error:
        raise OwnedFault("unavailable_independent_reader", "The generic Ed25519 verifier is unavailable") from error
    if len(key) != 32 or len(signature) != 64 or int.from_bytes(signature[32:], "little") >= (1 << 252) + 27742317777372353535851937790883648493:
        fail("invalid_signature", "Ed25519 signature extent or scalar")
    budget.charge(work=100000 + len(message))
    with Allocation(budget) as scratch:
        scratch.reserve(65536 + len(message) * 2)
        _point_nonweak(key)
        _point_nonweak(signature[:32])
        try:
            Ed25519PublicKey.from_public_bytes(key).verify(signature, bytes(message))
        except (InvalidSignature, ValueError) as error:
            raise OwnedFault("invalid_signature", "Independent Ed25519 origin verification failed") from error


def zstd_frame_extent(encoded, raw_size, maximum_window, budget):
    """Admit exactly one ordinary frame before entering a generic decoder."""
    if len(encoded) < 6 or encoded[:4] != b"\x28\xb5\x2f\xfd":
        fail("invalid_codec", "An independent ordinary Zstandard frame is required")
    at, descriptor = 5, encoded[4]
    if descriptor & 8:
        fail("invalid_codec", "Reserved Zstandard frame bit")
    single, flag = bool(descriptor & 32), descriptor >> 6
    window = None
    if not single:
        value = encoded[at]
        at += 1
        base = 1 << (10 + (value >> 3))
        window = base + (base >> 3) * (value & 7)
    dictionary_size = (0, 1, 2, 4)[descriptor & 3]
    content_size = (1 if single else 0, 2, 4, 8)[flag]
    if at + dictionary_size + content_size > len(encoded):
        fail("invalid_codec", "Truncated Zstandard frame header")
    if int.from_bytes(encoded[at:at + dictionary_size], "little"):
        fail("invalid_codec", "External Zstandard dictionary is not part of this independent record")
    at += dictionary_size
    declared = None if not content_size else int.from_bytes(encoded[at:at + content_size], "little") + (256 if content_size == 2 else 0)
    at += content_size
    if declared is not None and declared != raw_size:
        fail("invalid_codec", "Zstandard content size differs from the native record")
    window = declared if single else window
    if window is None or window > maximum_window:
        fail("resource_exhausted", "Zstandard frame window exceeds its admitted memory")
    while True:
        budget.charge(work=1)
        if at + 3 > len(encoded):
            fail("invalid_codec", "Truncated Zstandard block header")
        header = int.from_bytes(encoded[at:at + 3], "little")
        at += 3
        final, kind, size = header & 1, header >> 1 & 3, header >> 3
        if kind == 3 or size > min(window, 128 << 10):
            fail("invalid_codec", "Reserved or oversized Zstandard block")
        at += 1 if kind == 1 else size
        if at > len(encoded):
            fail("invalid_codec", "Truncated Zstandard block")
        if final:
            break
    if descriptor & 4:
        at += 4
    if at != len(encoded):
        fail("invalid_codec", "Zstandard record has an extra frame or trailing data")
    return window


@dataclass(frozen=True)
class Location:
    offset: int
    length: int
    kind: int
    raw: int


@dataclass(frozen=True)
class Commit:
    offset: int
    locator_offset: int
    locator_length: int
    locator_digest: bytes
    manifest_digest: bytes
    previous: int | None
    end: int


class Payload:
    def __init__(self, kind, data, allocation):
        self.kind, self.data, self.allocation = kind, data, allocation

    def close(self):
        self.data = None
        self.allocation.close()

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()


class Candidate:
    def __init__(self, commit, directory, allocation, payload, document, info):
        self.commit, self.directory, self.allocation = commit, directory, allocation
        self.payload, self.document, self.info = payload, document, info

    def close(self):
        self.directory.clear()
        self.info = None
        self.document.close()
        self.payload.close()
        self.allocation.close()


class IndependentPackageReader:
    implementation = "asterion.independent-python-reader/1"

    def __init__(self, file, budget, *, limits=Limits(), trusted_keys=None, revoked_keys=(), minimum_epoch=None, revision=None):
        self.file, self.budget, self.limits = file, budget, limits
        self.fd = file.fileno()
        status = os.fstat(self.fd)
        if not stat.S_ISREG(status.st_mode):
            fail("invalid_source", "Independent package inspection requires a host-opened regular file")
        self.original = (status.st_dev, status.st_ino, status.st_size, status.st_mtime_ns, status.st_ctime_ns)
        self.size, self.read_bytes, self.scan_bytes, self.rejected = status.st_size, 0, 0, 0
        self.trust, self.revoked, self.epochs = trusted_keys, frozenset(revoked_keys), minimum_epoch or {}
        self.selected, self.retained_history, self.closed = None, False, False
        self.base = Allocation(budget)
        try:
            self.base.reserve(65536)
            self._header()
            self._select(None if revision is None else bytes.fromhex(revision))
        except BaseException:
            self.close()
            raise

    def _read(self, offset, length):
        if self.closed or offset < 0 or length < 0 or offset + length > self.size:
            fail("invalid_container", "Read exceeds the pinned ordinary file")
        if self.read_bytes + length > self.limits.read_bytes:
            fail("resource_exhausted", "Independent package read-byte grant exhausted")
        self.budget.charge(work=(length + 31) // 32 + 1)
        self.read_bytes += length
        result = bytearray(length)
        for start in range(0, length, 65536):
            self.budget.charge()
            value = os.pread(self.fd, min(65536, length - start), offset + start)
            if not value:
                fail("changed_source", "Pinned package became truncated during inspection")
            result[start:start + len(value)] = value
            if len(value) != min(65536, length - start):
                fail("changed_source", "Short read from the pinned ordinary file")
        return bytes(result)

    def _header(self):
        if self.size < 144:
            fail("invalid_container", "No complete native commit")
        value = self._read(0, 32)
        if value[:8] != b"ASTERION" or struct.unpack_from("<HHII", value, 8) != (1, 0, 0, 32) or any(value[20:]):
            fail("invalid_container", "Unsupported neutral header")

    def _footer(self, offset):
        if offset < 32 or offset + 112 > self.size:
            fail("invalid_container", "Commit trailer extent")
        value = self._read(offset, 112)
        self.budget.charge(work=104 * 8)
        if value[:8] != b"ASTRCMT1" or any(value[108:]) or crc32c(value[:104]) != struct.unpack_from("<I", value, 104)[0]:
            fail("invalid_container", "Commit trailer magic, reserved bytes or CRC32C")
        start, length = struct.unpack_from("<QQ", value, 8)
        previous, end = struct.unpack_from("<QQ", value, 88)
        if end != offset + 112 or start < 32 or not 56 <= length <= self.limits.directory_bytes + 56 or start + length > offset:
            fail("invalid_container", "Commit locator bounds")
        if previous == (1 << 64) - 1:
            previous = None
        elif previous < 32 or previous + 112 > offset:
            fail("invalid_container", "Commit previous pointer is not backward")
        return Commit(offset, start, length, value[24:56], value[56:88], previous, end)

    def _payload(self, digest, location, boundary, *, locator=False):
        if location.offset < 32 or location.length < 56 or location.offset + location.length > boundary:
            fail("invalid_container", "Record exceeds its committed extent")
        prefix = self._read(location.offset, 56)
        kind, codec, flags, raw_size, stored = struct.unpack_from("<HHIQQ", prefix)
        maximum_raw = self.limits.directory_bytes if locator else self.limits.raw_record_bytes
        maximum_stored = self.limits.directory_bytes if locator else self.limits.stored_record_bytes
        if flags or codec not in (0, 1) or kind != location.kind or raw_size != location.raw or prefix[24:] != digest or stored + 56 != location.length:
            fail("invalid_container", "Record descriptor disagrees with actual framing")
        if raw_size > maximum_raw or stored > maximum_stored:
            fail("resource_exhausted", "Record declared byte extent exceeds the observation grant")
        if codec == 0 and stored != raw_size or locator and (kind != 9 or codec != 0):
            fail("invalid_container", "Invalid raw record or locator codec")
        allocation = Allocation(self.budget)
        try:
            allocation.reserve(stored * 2 + raw_size * 2 + 65536 + ((1 << self.limits.zstd_window_log) if codec else 0))
            encoded = self._read(location.offset + 56, stored)
            if codec:
                try:
                    import zstandard
                except ImportError as error:
                    raise OwnedFault("unavailable_independent_reader", "The independent generic Zstandard decoder is unavailable") from error
                zstd_frame_extent(encoded, raw_size, 1 << self.limits.zstd_window_log, self.budget)
                try:
                    data = zstandard.ZstdDecompressor(max_window_size=(1 << self.limits.zstd_window_log) // 1024).decompress(
                        encoded, max_output_size=max(1, raw_size), read_across_frames=False, allow_extra_data=False)
                except zstandard.ZstdError as error:
                    raise OwnedFault("invalid_codec", "Actual native Zstandard frame failed independent decoding") from error
            else:
                data = encoded
            self.budget.charge(work=raw_size + 1)
            if len(data) != raw_size or chunk_hash(kind, data) != digest:
                fail("invalid_digest", "Actual decompressed native bytes fail their typed hash")
            return Payload(kind, data, allocation)
        except BaseException:
            allocation.close()
            raise

    def _directory(self, commit, allocation):
        location = Location(commit.locator_offset, commit.locator_length, 9, commit.locator_length - 56)
        with self._payload(commit.locator_digest, location, commit.offset, locator=True) as payload, CborDocument(payload.data, self.budget, self.limits, borrowed=True) as document:
            rows = expect(document.root, "map")
            if len(rows) > self.limits.directory_entries:
                fail("resource_exhausted", "Locator entry grant exhausted")
            allocation.reserve(len(rows) * 768 + 4096)
            directory, ranges, previous = {}, [], None
            for key, row in rows:
                digest = raw(key, 32)
                if previous is not None and previous >= digest:
                    fail("invalid_container", "Locator digest order")
                previous = digest
                fields = expect(row, "array")
                if len(fields) != 4:
                    fail("invalid_container", "Locator entry has the wrong arity")
                entry = Location(uint(fields[0]), uint(fields[1]), uint(fields[2], 65535), uint(fields[3]))
                if entry.offset < 32 or entry.length < 56 or entry.offset + entry.length > commit.locator_offset or entry.kind == 9:
                    fail("invalid_container", "Locator entry range or kind")
                if entry.raw > self.limits.raw_record_bytes or entry.length - 56 > self.limits.stored_record_bytes:
                    fail("resource_exhausted", "Located record exceeds its admitted byte extent")
                directory[digest] = entry
                ranges.append((entry.offset, entry.offset + entry.length))
            self.budget.charge(work=len(rows) * max(1, len(rows).bit_length()))
            ranges.sort()
            if any(left[1] > right[0] for left, right in zip(ranges, ranges[1:])):
                fail("invalid_container", "Locator record intervals overlap")
            return directory

    def _manifest(self, document, allocation, *, authorize):
        envelope = document.root.fields(range(3))
        if expect(envelope.field(0), "text") != "asterion.signed-revision/1":
            fail("invalid_manifest", "Signed native manifest schema")
        body = envelope.field(1).fields(range(14))
        if expect(body.field(0), "text") != "asterion.revision/1":
            fail("invalid_manifest", "Logical native revision schema")
        ns = namespace(body.field(1))
        genesis = tagged(body.field(2), 60001, 32)
        revision = domain_hash(b"revision/v1", document.span(body))
        parents = [tagged(value, 60001, 32) for value in expect(body.field(3), "array")]
        if len(parents) > 64 or len(set(parents)) != len(parents):
            fail("invalid_manifest", "Logical parent vector")
        profile = None if body.field(4).kind == "null" else expect(body.field(4), "text")
        if profile is not None and profile not in {*(f"K{i:02}" for i in range(1, 8)), *(f"E{i:02}" for i in range(1, 10))}:
            fail("invalid_manifest", "Unregistered derivative profile")
        root_rows, export_rows = expect(body.field(5), "map"), expect(body.field(11), "map")
        dependencies = expect(body.field(10), "array")
        groups = [expect(body.field(index), "array") for index in (8, 9, 12)]
        allocation.reserve((len(parents) + len(root_rows) + len(export_rows) + len(dependencies) + sum(map(len, groups))) * 512 + 16384)
        roots, exports, pins = {}, {}, []
        for key, value in root_rows:
            role = expect(key, "text")
            if not 0 < len(role.encode()) <= 4096:
                fail("invalid_manifest", "Semantic role extent")
            roots[role] = tagged(value, 60001, 32)
        extra = [tagged(body.field(index), 60001, 32) for index in (6, 7) if body.field(index).kind != "null"]
        sets = []
        for values in groups:
            values = [tagged(value, 60001, 32) for value in values]
            if any(left >= right for left, right in zip(values, values[1:])):
                fail("invalid_manifest", "Unordered or repeated manifest root")
            sets.extend(values)
        for value in dependencies:
            row = expect(value, "array")
            if len(row) != 5:
                fail("invalid_manifest", "Dependency pin arity")
            pins.append((namespace(row[0]), tagged(row[1], 60001, 32), tagged(row[2], 60001, 32), uint(row[3], 3)))
        for key, value in export_rows:
            role = expect(key, "text")
            row = expect(value, "array")
            if not 0 < len(role.encode()) <= 4096 or len(row) != 4 or semantic(row[0])[:16] != ns:
                fail("invalid_manifest", "Native export authority, name or arity")
            exports[role] = (semantic(row[0]), tagged(row[1], 60001, 32), tagged(row[2], 60001, 32))
        signatures = expect(envelope.field(2), "array")
        if not 1 <= len(signatures) <= 64:
            fail("invalid_manifest", "Native publication signature count")
        ns_text, accepted, previous = str(uuid.UUID(bytes=ns)), False, None
        for signed in signatures:
            signed.fields(range(3))
            key, signature = raw(signed.field(0), 32), raw(signed.field(2), 64)
            scope = signed.field(1).fields(range(5))
            if previous is not None and previous >= key:
                fail("invalid_signature", "Repeated or unordered manifest signing key")
            previous = key
            if namespace(scope.field(0)) != ns or expect(scope.field(1), "array") or expect(scope.field(2), "text") != "revision.publish":
                fail("invalid_signature", "Publication scope differs from the file's authority")
            epoch = uint(scope.field(4))
            with Allocation(self.budget) as scratch:
                scratch.reserve((scope.end - scope.start) * 2 + 512)
                message = _head(4, 3) + _text("asterion.authority/1") + _head(6, 60001) + _head(2, 32) + revision + bytes(document.span(scope))
                verify_signature(key, signature, message, self.budget)
            if self.trust is not None and key.hex() in self.trust.get(ns_text, ()) and key.hex() not in self.revoked and epoch >= self.epochs.get(ns_text, 0) and scope.field(3).kind == "null":
                accepted = True
        if authorize and self.trust is not None and not accepted:
            fail("untrusted_authority", "No actual in-scope host-trusted publication signature")
        return {"namespace": ns, "revision": revision, "genesis": genesis, "parents": parents, "profile": profile,
                "roots": roots, "extra": extra + sets, "dependencies": pins, "exports": exports, "authorized": accepted}

    def _candidate(self, offset, *, authorize):
        allocation, payload, document = Allocation(self.budget), None, None
        try:
            commit = self._footer(offset)
            directory = self._directory(commit, allocation)
            location = directory.get(commit.manifest_digest)
            if location is None or location.kind != 1:
                fail("invalid_manifest", "Committed signed manifest is absent")
            payload = self._payload(commit.manifest_digest, location, commit.locator_offset)
            document = CborDocument(payload.data, self.budget, self.limits, borrowed=True)
            info = self._manifest(document, allocation, authorize=authorize)
            self._genesis(directory, commit, info)
            return Candidate(commit, directory, allocation, payload, document, info)
        except BaseException:
            if document is not None:
                document.close()
            if payload is not None:
                payload.close()
            allocation.close()
            raise

    def _genesis(self, directory, commit, info):
        location = directory.get(info["genesis"])
        if location is None or location.kind != 10 or location.raw > 16 << 10:
            fail("invalid_identity", "Actual namespace genesis bytes are unavailable")
        with self._payload(info["genesis"], location, commit.locator_offset) as payload, CborDocument(payload.data, self.budget, self.limits, borrowed=True) as doc:
            values = expect(doc.root, "array")
            if len(values) != 2:
                fail("invalid_identity", "Genesis envelope arity")
            body = values[0].fields(range(4))
            if expect(body.field(0), "text") != "asterion.genesis/1" or namespace(body.field(1)) != info["namespace"]:
                fail("invalid_identity", "Genesis identity differs from manifest")
            owner = expect(body.field(2), "text")
            if not 0 < len(owner.encode()) <= 4096:
                fail("invalid_identity", "Genesis owner extent")
            verify_signature(raw(body.field(3), 32), raw(values[1], 64), domain_hash(b"genesis/v1", doc.span(body)), self.budget)

    def _try_candidate(self, offset, *, authorize):
        try:
            return self._candidate(offset, authorize=authorize)
        except OwnedFault as error:
            if error.code in ("resource_exhausted", "cancelled", "unavailable_independent_reader", "changed_source"):
                raise
            self.rejected += 1
            if self.rejected > self.limits.recovery_candidates:
                fail("resource_exhausted", "Independent footer recovery candidate grant exhausted")
            return None

    def _select(self, required):
        tail = self.size - 112
        selected = self._try_candidate(tail, authorize=required is None)
        lower, end = max(32, self.size - self.limits.recovery_scan_bytes), self.size
        while selected is None and end > lower:
            start = max(lower, end - 65536)
            with Allocation(self.budget) as scratch:
                scratch.reserve((end - start) * 2 + 65536)
                block = self._read(start, end - start)
                self.scan_bytes += len(block)
                at = len(block)
                while at >= 0:
                    at = block.rfind(b"ASTRCMT1", 0, at)
                    if at < 0:
                        break
                    offset = start + at
                    if offset != tail and offset + 112 <= self.size:
                        selected = self._try_candidate(offset, authorize=required is None)
                        if selected is not None:
                            break
            if start == lower:
                break
            end = start + 7
        if selected is None:
            fail("invalid_container", "No complete authorized native commit in the admitted recovery interval")
        self.selected = selected
        storage, ns, genesis = selected.commit, selected.info["namespace"], selected.info["genesis"]
        traversed = 0
        while required is not None and self.selected.info["revision"] != required:
            previous = self.selected.commit.previous
            if previous is None or traversed >= self.limits.recovery_candidates:
                self.selected.close()
                self.selected = self._candidate(storage.offset, authorize=False)
                for count, (digest, location) in enumerate((row for row in self.selected.directory.items() if row[1].kind == 1), 1):
                    if count > self.limits.recovery_candidates:
                        fail("resource_exhausted", "Retained logical manifest search grant exhausted")
                    with Allocation(self.budget) as metadata, self._payload(digest, location, storage.locator_offset) as payload, CborDocument(payload.data, self.budget, self.limits, borrowed=True) as document:
                        info = self._manifest(document, metadata, authorize=False)
                        matched = info["namespace"] == ns and info["genesis"] == genesis and info["revision"] == required
                    if matched:
                        self._replace_manifest(digest, location)
                        self.retained_history = True
                        break
                else:
                    fail("unavailable_revision", "Exact revision absent from retained physical and logical history")
                break
            self.selected.close()
            self.selected = self._candidate(previous, authorize=False)
            if self.selected.info["namespace"] != ns or self.selected.info["genesis"] != genesis:
                fail("invalid_identity", "Historical footer changes namespace genesis")
            traversed += 1
        if required is not None and self.trust is not None and not self.selected.info["authorized"]:
            fail("untrusted_authority", "Pinned historical revision lacks an actual trusted publication signature")

    def _replace_manifest(self, digest, location):
        selected = self.selected
        payload = self._payload(digest, location, selected.commit.locator_offset)
        document = None
        try:
            document = CborDocument(payload.data, self.budget, self.limits, borrowed=True)
            info = self._manifest(document, selected.allocation, authorize=True)
        except BaseException:
            if document is not None:
                document.close()
            payload.close()
            raise
        selected.document.close()
        selected.payload.close()
        selected.document, selected.payload, selected.info = document, payload, info

    @contextmanager
    def chunk(self, digest):
        if self.closed or self.selected is None:
            fail("closed_source", "Independent package reader is closed")
        digest = bytes.fromhex(digest) if isinstance(digest, str) else digest
        location = self.selected.directory.get(digest)
        if location is None:
            fail("missing_closure", "Required native bytes are not materialized", digest=digest.hex())
        with self._payload(digest, location, self.selected.commit.locator_offset) as payload:
            yield payload

    def report(self):
        if self.closed or self.selected is None:
            fail("closed_source", "Independent package reader is closed")
        info, commit = self.selected.info, self.selected.commit
        return {"implementation": self.implementation, "namespace": str(uuid.UUID(bytes=info["namespace"])),
                "revision": info["revision"].hex(), "signedManifestChunk": chunk_hash(1, self.selected.payload.data).hex(),
                "profile": info["profile"], "authority": "authorized-for-observation" if info["authorized"] else "verified-origin-only",
                "committedBytes": commit.end, "physicalBytes": self.size, "ignoredTailBytes": self.size - commit.end,
                "readBytes": self.read_bytes, "recoveryScanBytes": self.scan_bytes, "rejectedFooters": self.rejected,
                "retainedLogicalRevision": self.retained_history, "locatedChunks": len(self.selected.directory),
                "mechanismsExecuted": False, "domainCompetenceObserved": False}

    def _required(self, info, replay, optional):
        roots = {info["genesis"], *info["roots"].values(), *info["extra"]}
        roots.update(value for export in info["exports"].values() for value in export[1:])
        roots.update(pin[2] for pin in info["dependencies"] if pin[3] in (0, 2) or pin[3] == 1 and replay or pin[3] == 3 and optional)
        return roots

    def closure(self, *, roots=None, include_replay=False, include_optional=False, include_manifest_profiles=False):
        if self.closed or self.selected is None:
            fail("closed_source", "Independent package reader is closed")
        if roots is not None and not isinstance(roots, (list, tuple)):
            fail("invalid_closure", "Explicit closure roots must be an admitted finite array")
        with Allocation(self.budget) as metadata, Allocation(self.budget) as frontier:
            owner = self.selected.info
            bound = 1 + len(owner["roots"]) + len(owner["extra"]) + 2 * len(owner["exports"]) + len(owner["dependencies"]) if roots is None else len(roots)
            metadata.reserve(bound * 512 + 4096)
            selected_roots = sorted(self._required(owner, include_replay, include_optional) if roots is None else
                                    {bytes.fromhex(value) if isinstance(value, str) else value for value in roots})
            if any(type(value) is not bytes or len(value) != 32 for value in selected_roots):
                fail("invalid_closure", "Closure roots must be exact actual digest bytes")
            frontier.reserve(len(selected_roots) * 384)
            pending = [(value, None, 0) for value in reversed(selected_roots)]
            seen, total, fingerprint = {}, 0, sha256(b"ASTERION/independent-closure/v1\0")
            pins, identities, profiles = {}, {}, {}

            def observe(manifest_digest, info):
                if include_manifest_profiles:
                    if manifest_digest is None:
                        # A selected retained logical revision can share the
                        # latest physical footer. Hash the pinned payload,
                        # never borrow that footer's newer manifest identity.
                        self.budget.charge(work=len(self.selected.payload.data))
                        actual = chunk_hash(1,self.selected.payload.data)
                    else:
                        actual = manifest_digest
                    if actual not in profiles:
                        metadata.reserve(768)
                        profiles[actual] = {"manifest":actual.hex(),"namespace":str(uuid.UUID(bytes=info["namespace"])),
                            "revision":info["revision"].hex(),"profile":info["profile"]}
                if manifest_digest is not None:
                    identity = (info["namespace"], info["revision"])
                    if manifest_digest in pins and pins[manifest_digest] != identity:
                        fail("invalid_closure", "Dependency pin differs from actual signed manifest identity")
                    if manifest_digest not in identities:
                        metadata.reserve(512)
                        identities[manifest_digest] = identity
                for namespace, revision, digest, category in info["dependencies"]:
                    if category not in (0, 2) and not (category == 1 and include_replay or category == 3 and include_optional):
                        continue
                    identity = (namespace, revision)
                    if digest in pins and pins[digest] != identity or digest in identities and identities[digest] != identity or digest in seen and seen[digest][0] != 1:
                        fail("invalid_closure", "Conflicting or false exact foreign revision pin")
                    if digest not in pins:
                        metadata.reserve(640)
                        pins[digest] = identity

            observe(None, owner)
            while pending:
                self.budget.charge(work=1)
                digest, expected, depth = pending.pop()
                frontier.release(384)
                if depth > self.limits.closure_depth:
                    fail("resource_exhausted", "Native closure depth grant exhausted")
                if digest in seen:
                    if expected is not None and expected != seen[digest]:
                        fail("invalid_closure", "Conflicting typed references to one digest")
                    continue
                if len(seen) >= self.limits.closure_chunks:
                    fail("resource_exhausted", "Native closure chunk-count grant exhausted")
                with self.chunk(digest) as payload:
                    actual = (payload.kind, len(payload.data))
                    if expected is not None and expected != actual or digest in pins and payload.kind != 1:
                        fail("invalid_closure", "Typed dependency extent or kind differs from actual bytes")
                    total += len(payload.data)
                    if total > self.limits.closure_bytes:
                        fail("resource_exhausted", "Native closure byte grant exhausted")
                    children = self._dependencies(payload, include_replay, include_optional, frontier, manifest_digest=digest, observe=observe)
                    metadata.reserve(512)
                    seen[digest] = actual
                    pending.extend((target, reference, depth + 1) for target, reference in reversed(children))
            with Allocation(self.budget) as order:
                order.reserve(len(seen) * 128 + 4096)
                self.budget.charge(work=len(seen) * max(1, len(seen).bit_length()))
                for digest, (kind, size) in sorted(seen.items()):
                    fingerprint.update(digest + struct.pack("<HQ", kind, size))
            result = {"complete": True, "chunks": len(seen), "rawBytes": total, "closureDigest": fingerprint.hexdigest(),
                      "roots": [value.hex() for value in selected_roots], "includeReplay": include_replay, "includeOptional": include_optional,
                      "readBytes": self.read_bytes, "scope": "all and only reachable declared byte dependencies", "pinsChecked": len(pins)}
            if include_manifest_profiles:
                with Allocation(self.budget) as order:
                    order.reserve(4096+128*len(profiles))
                    self.budget.charge(work=len(profiles)*max(1,len(profiles).bit_length()))
                    result["reachableManifestProfiles"] = [profiles[key] for key in sorted(profiles)]
            return result

    def _dependencies(self, payload, replay, optional, retained, *, manifest_digest=None, observe=None):
        if payload.kind == 6:
            return []
        with CborDocument(payload.data, self.budget, self.limits, borrowed=True) as document:
            root = document.root
            if payload.kind == 1:
                with Allocation(self.budget) as scratch:
                    info = self._manifest(document, scratch, authorize=False)
                    self._genesis(self.selected.directory, self.selected.commit, info)
                    if observe is not None:
                        observe(manifest_digest, info)
                    scratch.reserve((1 + len(info["roots"]) + len(info["extra"]) + 2 * len(info["exports"]) + len(info["dependencies"])) * 256 + 4096)
                    roots = sorted(self._required(info, replay, optional))
                    retained.reserve(len(roots) * 384)
                    return [(digest, None) for digest in roots]
            if payload.kind == 7:
                node = self._merkle_node(root)
                children = tuple(digest for digest in (node["value"], node["left"], node["right"]) if digest is not None)
                retained.reserve(len(children) * 384)
                return [(digest, None) for digest in children]
            if payload.kind == 8:
                root.fields(range(3))
                if expect(root.field(0), "text") != "asterion.closure/1" or not 0 < len(expect(root.field(1), "text").encode()) <= 4096:
                    fail("invalid_closure", "Closure schema or operation role")
                result, previous = [], None
                for edge in expect(root.field(2), "array"):
                    row = expect(edge, "array")
                    if len(row) != 3:
                        fail("invalid_closure", "Closure edge arity")
                    digest, kind, size = chunk_ref(row[0])
                    category, scope = uint(row[1], 3), expect(row[2], "text")
                    key = (digest, category, scope)
                    if not 0 < len(scope.encode()) <= 4096 or previous is not None and previous >= key:
                        fail("invalid_closure", "Closure edge scope, order or duplicate")
                    previous = key
                    if category in (0, 2) or category == 1 and replay or category == 3 and optional:
                        retained.reserve(384)
                        result.append((digest, (kind, size)))
                return result
            if payload.kind not in (2, 3, 4, 5, 10):
                fail("unsupported_closure", "Unknown chunk kind has no enrolled independent dependency semantics", kind=payload.kind)
            # The decoded nodes own their data; this additional stack contains
            # borrowed references only and is admitted before traversal.
            document.allocation.reserve(document.items * 16 + 4096)
            result, pending = [], [root]
            while pending:
                self.budget.charge(work=1)
                node = pending.pop()
                if node.kind == "tag":
                    if node.value[0] == 60003:
                        digest, kind, size = chunk_ref(node)
                        retained.reserve(384)
                        result.append((digest, (kind, size)))
                    else:
                        pending.append(node.value[1])
                elif node.kind == "array":
                    pending.extend(node.value)
                elif node.kind == "map":
                    pending.extend(value for pair in node.value for value in pair)
            return result

    @staticmethod
    def _merkle_node(root):
        row = expect(root, "array")
        if len(row) != 9 or uint(row[0]) != 1:
            fail("invalid_merkle", "Native AVL node schema")
        key, minimum, maximum = raw(row[1]), raw(row[7]), raw(row[8])
        height, count = uint(row[5], 128), uint(row[6])
        if not 0 < len(key) <= 4096 or not 0 < len(minimum) <= 4096 or not 0 < len(maximum) <= 4096 or not minimum <= key <= maximum or not height or not count:
            fail("invalid_merkle", "Native AVL key, height or count bounds")
        return {"key": key, "value": tagged(row[2], 60001, 32),
                "left": None if row[3].kind == "null" else tagged(row[3], 60001, 32),
                "right": None if row[4].kind == "null" else tagged(row[4], 60001, 32),
                "height": height, "count": count, "minimum": minimum, "maximum": maximum}

    def merkle(self, root, *, semantic_namespace=None, expected_kind=None):
        root = bytes.fromhex(root) if isinstance(root, str) else root
        active, count = set(), 0
        with Allocation(self.budget) as path:
            def walk(digest, depth):
                nonlocal count
                count += 1
                self.budget.charge(work=1)
                if depth > 128 or count > self.limits.closure_chunks:
                    fail("resource_exhausted", "Independent AVL path/node grant exhausted")
                if digest in active:
                    fail("invalid_merkle", "Cyclic native AVL index")
                active.add(digest)
                retained = 65536
                path.reserve(retained)
                try:
                    with self.chunk(digest) as payload:
                        if payload.kind != 7 or len(payload.data) > 16 << 10:
                            fail("invalid_merkle", "Actual AVL chunk kind or encoded extent")
                        with CborDocument(payload.data, self.budget, self.limits, borrowed=True) as document:
                            node = self._merkle_node(document.root)
                    if semantic_namespace is not None:
                        key = node["key"]
                        if len(key) != 32 or key[:16] != semantic_namespace or not valid_uuid(key[:16]) or not valid_uuid(key[16:]):
                            fail("invalid_merkle", "Semantic table key differs from actual namespace identity")
                    if expected_kind is not None:
                        with self.chunk(node["value"]) as payload, CborDocument(payload.data, self.budget, self.limits, borrowed=True) as document:
                            if payload.kind != expected_kind or semantic(document.root.field("id")) != node["key"]:
                                fail("invalid_merkle", "Semantic index record kind or actual object identity differs")
                    left = walk(node["left"], depth + 1) if node["left"] else None
                    right = walk(node["right"], depth + 1) if node["right"] else None
                    lh, rh = (left["height"] if left else 0), (right["height"] if right else 0)
                    if abs(lh - rh) > 1 or node["height"] != 1 + max(lh, rh) or node["count"] != 1 + (left["count"] if left else 0) + (right["count"] if right else 0):
                        fail("invalid_merkle", "AVL subtree height/count/balance witness is false")
                    if left and left["maximum"] >= node["key"] or right and right["minimum"] <= node["key"]:
                        fail("invalid_merkle", "AVL child ordering is false")
                    if node["minimum"] != (left["minimum"] if left else node["key"]) or node["maximum"] != (right["maximum"] if right else node["key"]):
                        fail("invalid_merkle", "AVL extrema differ from actual child subtrees")
                    return node
                finally:
                    active.remove(digest)
                    path.bytes -= retained
                    self.budget.release(retained)
            summary = walk(root, 0)
            return {"root": root.hex(), "entries": summary["count"], "height": summary["height"], "nodesRead": count, "complete": True}

    def verify_semantic_tables(self):
        info = self.selected.info
        kinds = {"objects": 2, "assertions": 3, "relations": 4, "mechanisms": 5}
        return {role: self.merkle(root, semantic_namespace=info["namespace"] if role in kinds else None, expected_kind=kinds.get(role))
                for role, root in info["roots"].items()}

    @contextmanager
    def semantic_record(self, table, identity, *, with_payload_digest=False):
        """Read one actual typed record through its authenticated AVL path.

        The returned CBOR ``Node`` remains borrowed until this context closes.
        With a payload digest request, a present record yields its borrowed
        node and the actual canonical CBOR payload SHA-256. No JSON projection,
        native runtime or domain mechanism is involved.
        Each visited node and its immediate child summaries are read from their
        real hashed chunks; ordering, height, count and namespace are checked.
        This is a selective path observation. A claim about the consistency of
        *every* unvisited branch still requires ``verify_semantic_tables``.
        """
        kinds = {"objects": (2, "Object"), "assertions": (3, "Assertion"),
                 "relations": (4, "Relation"), "mechanisms": (5, "Mechanism")}
        if self.closed or table not in kinds or not isinstance(identity, str):
            fail("invalid_identity", "Selective observation requires an open reader and an actual semantic table")
        try:
            parts = identity.split(":")
            if len(parts) != 2:
                raise ValueError("semantic identity arity")
            components = tuple(uuid.UUID(value) for value in parts)
            key = b"".join(value.bytes for value in components)
        except (ValueError, AttributeError) as error:
            raise OwnedFault("invalid_identity", "Selective semantic identity is malformed") from error
        if identity != ":".join(str(value) for value in components) or not valid_uuid(key[:16]) or not valid_uuid(key[16:]):
            fail("invalid_identity", "Selective semantic key requires its exact canonical UUIDv4 components")
        info = self.selected.info
        if key[:16] != info["namespace"]:
            fail("invalid_identity", "Selective record belongs to a different independent namespace")
        root = info["roots"].get(table)
        if root is None:
            yield None
            return
        expected_kind, expected_name = kinds[table]
        with Allocation(self.budget) as retained:
            retained.reserve(65536)
            seen, depth, visited = set(), 0, 0

            def read_node(digest):
                nonlocal visited
                self.budget.charge(work=1)
                visited += 1
                if visited > self.limits.closure_chunks:
                    fail("resource_exhausted", "Selective AVL path read grant exhausted")
                with self.chunk(digest) as payload:
                    if payload.kind != 7 or len(payload.data) > 16 << 10:
                        fail("invalid_merkle", "Selective AVL node kind or encoded extent differs")
                    with CborDocument(payload.data, self.budget, self.limits, borrowed=True) as document:
                        node = self._merkle_node(document.root)
                for field in ("key", "minimum", "maximum"):
                    value = node[field]
                    if len(value) != 32 or value[:16] != info["namespace"] or not valid_uuid(value[:16]) or not valid_uuid(value[16:]):
                        fail("invalid_merkle", "Selective AVL semantic range contains a different namespace or malformed identity")
                return node

            current, lower, upper = root, None, None
            while current is not None:
                if depth > 128 or current in seen:
                    fail("invalid_merkle", "Selective AVL path is cyclic or exceeds its height bound")
                retained.reserve(128)
                seen.add(current)
                node = read_node(current)
                if lower is not None and node["minimum"] <= lower or upper is not None and node["maximum"] >= upper:
                    fail("invalid_merkle", "Selective AVL subtree crosses an authenticated ancestor boundary")
                left = read_node(node["left"]) if node["left"] is not None else None
                right = read_node(node["right"]) if node["right"] is not None else None
                lh, rh = (left["height"] if left else 0), (right["height"] if right else 0)
                if abs(lh-rh) > 1 or node["height"] != 1+max(lh,rh) or node["count"] != 1+(left["count"] if left else 0)+(right["count"] if right else 0):
                    fail("invalid_merkle", "Selective AVL child height/count/balance witness is false")
                if left and left["maximum"] >= node["key"] or right and right["minimum"] <= node["key"]:
                    fail("invalid_merkle", "Selective AVL child ordering is false")
                if node["minimum"] != (left["minimum"] if left else node["key"]) or node["maximum"] != (right["maximum"] if right else node["key"]):
                    fail("invalid_merkle", "Selective AVL extrema differ from actual child summaries")
                if key == node["key"]:
                    with self.chunk(node["value"]) as payload:
                        if payload.kind != expected_kind:
                            fail("invalid_merkle", "Selective semantic record has a different native chunk kind")
                        with CborDocument(payload.data, self.budget, self.limits, borrowed=True) as document:
                            if semantic(document.root.field("id")) != key or expect(document.root.field("kind"), "text") != expected_name:
                                fail("invalid_merkle", "Selective semantic record identity or four-kind declaration differs")
                            if with_payload_digest:
                                body = document.span(document.root.field("payload"))
                                self.budget.charge(work=len(body)+64)
                                yield document.root, sha256(body).hexdigest()
                            else:
                                yield document.root
                    return
                if key < node["key"]:
                    current, upper = node["left"], node["key"]
                else:
                    current, lower = node["right"], node["key"]
                depth += 1
            yield None

    def unchanged_source(self):
        status = os.fstat(self.fd)
        if self.original != (status.st_dev, status.st_ino, status.st_size, status.st_mtime_ns, status.st_ctime_ns):
            fail("changed_source", "Actual package identity/extent/metadata changed during independent observation")
        return True

    def close(self):
        if not self.closed:
            if self.selected is not None:
                self.selected.close()
                self.selected = None
            self.base.close()
            self.closed = True

    def __enter__(self):
        return self

    def __exit__(self, error_type, *_):
        try:
            if error_type is None:
                self.unchanged_source()
        finally:
            self.close()
