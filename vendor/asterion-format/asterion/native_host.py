"""Python binding to Asterion's existing native C ABI, with no build fallback.

Loading and all calls happen only when a host explicitly instantiates a library
or session. File-owned mechanisms never receive this host path capability.
"""
from __future__ import annotations

import ctypes
import json
import os
import struct
import threading
import zlib
from pathlib import Path
from .store import Fault, require


class _Buffer(ctypes.Structure):
    _fields_ = [("data", ctypes.c_void_p), ("length", ctypes.c_size_t), ("status", ctypes.c_int32)]


def _encode(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False).encode("utf-8")


def is_neutral(path):
    with Path(path).open("rb") as stream:
        header = stream.read(32)
    return (len(header) == 32 and header[:8] == b"ASTERION"
            and header[8:12] != b"\0\x01\0\0"
            and int.from_bytes(header[16:20], "little") == 32)


class NativeLibrary:
    def __init__(self, path=None):
        selected = path or os.environ.get("ASTERION_NATIVE_LIBRARY")
        require(selected, "E_DEP", "An explicitly installed Asterion native shared library is required")
        self.path = Path(selected).resolve(strict=True)
        self._lib = ctypes.CDLL(str(self.path))
        self._lib.ast_abi_version.argtypes = []
        self._lib.ast_abi_version.restype = ctypes.c_uint32
        require(self._lib.ast_abi_version() == 1, "E_ABI", "Unsupported Asterion native ABI")
        specifications = {
            "ast_open": [ctypes.c_char_p, ctypes.c_size_t],
            "ast_request": [ctypes.c_uint64, ctypes.c_char_p, ctypes.c_size_t],
            "ast_construct": [ctypes.c_char_p, ctypes.c_size_t],
            "ast_stage_candidate": [ctypes.c_char_p, ctypes.c_size_t],
            "ast_publish_candidate": [ctypes.c_char_p, ctypes.c_size_t],
            "ast_transaction": [ctypes.c_char_p, ctypes.c_size_t],
            "ast_evolution": [ctypes.c_char_p, ctypes.c_size_t],
            "ast_task": [ctypes.c_char_p, ctypes.c_size_t],
            "ast_frame": [ctypes.c_uint64, ctypes.c_uint32, ctypes.c_uint32],
            "ast_object_frame": [ctypes.c_uint64, ctypes.c_char_p, ctypes.c_size_t, ctypes.c_uint32, ctypes.c_uint32],
            "ast_range": [ctypes.c_uint64, ctypes.c_char_p, ctypes.c_size_t, ctypes.c_uint64, ctypes.c_uint64],
        }
        for name, arguments in specifications.items():
            require(hasattr(self._lib, name), "E_ABI", "Native host lacks the required source revision", symbol=name)
            function = getattr(self._lib, name)
            function.argtypes, function.restype = arguments, _Buffer
        for name in ("ast_cancel", "ast_close"):
            function = getattr(self._lib, name)
            function.argtypes, function.restype = [ctypes.c_uint64], None
        self._lib.ast_free.argtypes, self._lib.ast_free.restype = [ctypes.c_void_p, ctypes.c_size_t], None

    def _bytes(self, name, *arguments):
        result = getattr(self._lib, name)(*arguments)
        try:
            require(result.data or result.length == 0, "E_ABI", "Native buffer has no data")
            raw = ctypes.string_at(result.data, result.length) if result.length else b""
            if result.status:
                message = raw.decode("utf-8", errors="replace")
                code = message.split(":", 1)[0]
                raise Fault(code if code.startswith("E_") else "E_NATIVE", message)
            return raw
        finally:
            self._lib.ast_free(result.data, result.length)

    def _json(self, name, value, *prefix):
        raw = _encode(value)
        return json.loads(self._bytes(name, *prefix, raw, len(raw)))

    def construct(self, request):
        require(request.get("construct") is True and request.get("edit") is True,
                "E_PERMISSION", "Construction requires the host's granted publication capability")
        return self._json("ast_construct", request)

    def stage_candidate(self, request):
        require(request.get("construct") is True and request.get("edit") is True,
                "E_PERMISSION", "Candidate staging requires the authorized construction envelope")
        return self._json("ast_stage_candidate", request)

    def publish_candidate(self, request):
        require(request.get("construct") is True and request.get("edit") is True and request.get("publicationGrant") is True,
                "E_PERMISSION", "Candidate publication requires the independent owner's host grant")
        return self._json("ast_publish_candidate", request)

    def transaction(self, request):
        require(request.get("operation") in ("state", "inspect", "proposalDigest", "prepared", "coordinatorDecision", "coherentState") or request.get("transactionGrant") is True,
                "E_PERMISSION", "Publication changes require the host transaction capability")
        return self._json("ast_transaction", request)

    def evolution(self, request):
        require(request.get("operation") in ("inspect", "review") or
                (request.get("evaluationGrant") is True and request.get("executionAuthorized") is True),
                "E_PERMISSION", "Independent evaluation needs its separately authorized execution phase")
        return self._json("ast_evolution", request)

    def task(self, request):
        require(request.get("operation") in ("describeExport", "state", "list", "specification", "checkpoint", "readArtifact", "artifactInfo", "resolveArtifact", "receipt", "events", "storage")
                or request.get("taskGrant") is True,
                "E_PERMISSION", "Durable task changes require the host task capability")
        require(request.get("operation") != "run", "E_SCOPE", "Task stages require a granted live native session")
        return self._json("ast_task", request)

    def open(self, path, **options):
        return NativeSession(self, path, options)


class NativeSession:
    native = True

    def __init__(self, library, path, options=None):
        self.library, self.root = library, Path(path).resolve(strict=True)
        self.options = dict(options or {})
        self.edit = self.options.get("edit") is True
        self.packages = tuple(Path(p["path"] if isinstance(p, dict) else p) for p in self.options.get("dependencies", ()))
        self._lock = threading.RLock()
        self._handle = library._json("ast_open", {**self.options, "path": str(self.root)})["handle"]

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()

    def close(self):
        with self._lock:
            if self._handle:
                self.library._lib.ast_close(self._handle)
                self._handle = 0

    def cancel(self):
        handle = self._handle
        if handle:
            self.library._lib.ast_cancel(handle)

    def request(self, request):
        with self._lock:
            require(self._handle, "E_HANDLE", "Native session is closed")
            return self.library._json("ast_request", request, self._handle)

    def resource_info(self, resource, revision=None, *, handle=None):
        capabilities = self.request({"method": "capabilities"})
        namespace = resource.split(":", 1)[0]
        grant = {key: handle[key] for key in ("lease", "lease_epoch", "generation", "hostView", "outputView")
                 if handle is not None and key in handle}
        if namespace != capabilities["namespace"] or revision not in (None, capabilities["revision"]) or grant.get("outputView"):
            require(revision, "E_STALE", "A clipped resource requires its actual source revision")
            result = self.request({"method": "nativeQuery", "params": {"namespace": namespace, "revision": revision,
                                    "operation": "resourceInfo", "id": resource, **grant}})
            return result["info"]
        return self.request({"method": "resourceInfo", "params": {"id": resource}})

    def stream(self, resource, revision, start=0, end=None, *, handle=None):
        capabilities = self.request({"method": "capabilities"})
        namespace = resource.split(":", 1)[0]
        current = namespace == capabilities["namespace"] and revision == capabilities["revision"] and not (handle or {}).get("outputView")
        if namespace == capabilities["namespace"] and revision is None:
            require(revision == capabilities["revision"], "E_STALE", "Media belongs to another pinned revision")
        info = self.resource_info(resource, revision, handle=handle)
        grant = {key: handle[key] for key in ("lease", "lease_epoch", "generation", "hostView", "outputView")
                 if handle is not None and key in handle}
        size = info["size"]
        end = size if end is None else end
        require(0 <= start <= end <= size, "E_RANGE", "Media range outside native resource")
        encoded = resource.encode("utf-8")
        while start < end:
            stop = min(start + (1 << 20), end)
            if current:
                with self._lock:
                    require(self._handle, "E_HANDLE", "Native session is closed")
                    raw = self.library._bytes("ast_range", self._handle, encoded, len(encoded), start, stop)
            else:
                result = self.request({"method": "nativeResourceRead", "params": {"namespace": namespace,
                    "revision": revision, "id": resource, "start": start, "end": stop, **grant}})
                require(result["revision"] == revision, "E_STALE", "Clipped source revision changed")
                raw = bytes(result["bytes"])
            require(len(raw) == stop - start, "E_INTEGRITY", "Native range length changed")
            yield raw
            start = stop

    def frame(self, width, height, view=None):
        require(isinstance(width, int) and isinstance(height, int) and 1 <= width <= 8192 and 1 <= height <= 8192
                and width * height <= 16_777_216, "E_LIMIT", "Viewport resource grant")
        with self._lock:
            require(self._handle, "E_HANDLE", "Native session is closed")
            if view is None:
                raw = self.library._bytes("ast_frame", self._handle, width, height)
            else:
                encoded = _encode(view)
                raw = self.library._bytes("ast_object_frame", self._handle, encoded, len(encoded), width, height)
        require(len(raw) == width * height * 4, "E_INTEGRITY", "Native frame extent")
        # Native frames are premultiplied RGBA. PNG stores straight alpha.
        pixels = bytearray(raw)
        for index in range(0, len(pixels), 4):
            alpha = pixels[index + 3]
            if 0 < alpha < 255:
                for channel in range(3):
                    pixels[index + channel] = min(255, (pixels[index + channel] * 255 + alpha // 2) // alpha)
        def chunk(name, body):
            return struct.pack(">I", len(body)) + name + body + struct.pack(">I", zlib.crc32(name + body) & 0xFFFFFFFF)
        rows = b"".join(b"\0" + pixels[y * width * 4:(y + 1) * width * 4] for y in range(height))
        return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b"")

    def with_dependency(self, path, *, revision=None):
        # Preserve every existing exact revision binding. Rebuilding this list
        # from display paths would silently replace historical pins with heads.
        dependencies = list(self.options.get("dependencies", ()))
        selected = str(Path(path)) if revision is None else {"path": str(Path(path)), "revision": revision}
        if selected not in dependencies:
            dependencies.append(selected)
        options = {**self.options, "dependencies": dependencies}
        return NativeSession(self.library, self.root, options)
