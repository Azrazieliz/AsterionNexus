"""Authorized streaming evidence and provenance-group isolation.

Acquisition has no import-time effects. The caller must pass a current authority
receipt, exact source URL and expected bytes. No external dataset is selected.
"""
from __future__ import annotations

from dataclasses import asdict
from pathlib import Path
from hashlib import sha256
from io import BytesIO
import ast
import json
import os
import struct
import zipfile
import urllib.request
import urllib.parse
from .contracts import AcquisitionRecord, EvidenceGrant, OwnedFault, canonical, digest
from .bundle import hashlib_file


def numeric_archive(raw, *, maximum_bytes, maximum_header_bytes=65536, maximum_rank=16, budget=None):
    """Decode only pre-admitted numeric NPY members from one immutable snapshot.

    Compressed ZIP extents and NPY shape/dtype are checked before NumPy can
    allocate an array. This also rejects duplicate fields, trailing array
    payloads, object pickles and compression bombs within a tiny outer file.
    The caller owns the returned numeric storage and its reservation.
    """
    import numpy as np
    if len(raw)>maximum_bytes or maximum_bytes<=0:
        raise OwnedFault("resource_exhausted","Numeric evidence snapshot exceeds its admitted extent")
    total,descriptors=0,{}
    with zipfile.ZipFile(BytesIO(raw),"r") as archive:
        for entry in archive.infolist():
            name=entry.filename
            if entry.is_dir() or entry.flag_bits&1 or not name.endswith(".npy") or not name[:-4] or any(value in name for value in ("/","\\","\x00")) or name in descriptors:
                raise OwnedFault("invalid_evidence","Numeric evidence member is not a unique literal array field")
            if entry.file_size>maximum_bytes+maximum_header_bytes+12 or entry.file_size<10:
                raise OwnedFault("resource_exhausted","Decoded numeric evidence member exceeds its bound")
            with archive.open(entry) as stream:
                prefix=stream.read(8)
                if prefix[:6]!=b"\x93NUMPY" or prefix[6:] not in (b"\x01\x00",b"\x02\x00",b"\x03\x00"):
                    raise OwnedFault("invalid_evidence","Numeric evidence requires a supported explicit NPY header")
                wide=prefix[6]!=1
                encoded_length=stream.read(4 if wide else 2)
                if len(encoded_length)!=(4 if wide else 2):
                    raise OwnedFault("invalid_evidence","Truncated NPY header extent")
                length=struct.unpack("<I" if wide else "<H",encoded_length)[0]
                if length>maximum_header_bytes:
                    raise OwnedFault("resource_exhausted","Numeric evidence header exceeds its parser grant")
                header=stream.read(length)
                if len(header)!=length:
                    raise OwnedFault("invalid_evidence","Truncated numeric evidence header")
                try:metadata=ast.literal_eval(header.decode("utf-8" if prefix[6]==3 else "latin1").strip())
                except (ValueError,SyntaxError,RecursionError,UnicodeError) as error:
                    raise OwnedFault("invalid_evidence","Numeric evidence header is not a bounded literal") from error
                if not isinstance(metadata,dict) or set(metadata)!={"descr","fortran_order","shape"} or type(metadata["fortran_order"]) is not bool:
                    raise OwnedFault("invalid_evidence","Numeric evidence header fields differ")
                shape=metadata["shape"]
                if not isinstance(shape,tuple) or len(shape)>maximum_rank or any(type(size) is not int or size<0 for size in shape):
                    raise OwnedFault("invalid_evidence","Numeric evidence rank/extent is outside its grant")
                dtype=np.dtype(metadata["descr"])
                if dtype.hasobject or dtype.fields is not None or dtype.kind not in "biuf" or dtype.itemsize<=0:
                    raise OwnedFault("invalid_evidence","Object, structured and nonnumeric evidence arrays are forbidden")
                elements=1
                for size in shape:
                    elements*=size
                    if elements>maximum_bytes//dtype.itemsize:
                        raise OwnedFault("resource_exhausted","Declared numeric shape exceeds the admitted decoded memory")
                extent=elements*dtype.itemsize
                if entry.file_size!=8+len(encoded_length)+length+extent:
                    raise OwnedFault("invalid_evidence","NPY byte count does not equal its declared actual array")
                total+=extent
                if total>maximum_bytes:
                    raise OwnedFault("resource_exhausted","Complete numeric example exceeds its decoded memory grant")
                descriptors[name]=(shape,dtype,extent)
        if not descriptors:
            raise OwnedFault("invalid_evidence","Empty numeric archive cannot supply actual paired evidence")
        if budget is not None:budget.charge(work=total,reserve=total+max(value[2] for value in descriptors.values()))
        result={}
        try:
            for name,(shape,dtype,extent) in descriptors.items():
                with archive.open(name) as stream:
                    value=np.lib.format.read_array(stream,allow_pickle=False,max_header_size=maximum_header_bytes)
                    if value.shape!=shape or value.dtype!=dtype or value.nbytes!=extent or stream.read(1):
                        raise OwnedFault("invalid_evidence","Decoded numeric array differs from its admitted immutable header")
                if not np.isfinite(value).all():
                    raise OwnedFault("invalid_evidence","Actual acquired numeric array contains nonfinite values")
                result[name[:-4]]=value
        except BaseException:
            if budget is not None:budget.release(total+max(value[2] for value in descriptors.values()))
            raise
        if budget is not None:budget.release(max(value[2] for value in descriptors.values()))
        return result


def validate_partitions(records):
    groups, sources = {}, {}
    for record in records:
        record.validate()
        for category, group in (("source", record.source_group), ("identity", record.identity_group), ("work", record.work_group)):
            key = (category, group)
            if key in groups and groups[key] != record.split:
                raise OwnedFault("evidence_leakage", "Related evidence crosses an independent partition", group=key)
            groups[key] = record.split
        for root in (record.sha256, *record.lineage):
            if root in sources and sources[root] != record.split:
                raise OwnedFault("evidence_leakage", "Derived source crosses independent partition", root=root)
            sources[root] = record.split
    return digest([asdict(r) for r in sorted(records, key=lambda x: (x.source, x.sha256))])


class Corpus:
    """Manifest-indexed, hash-verified examples; no pickle and no hidden holdout."""
    def __init__(self, records, root, grant, observed_time, *, max_sample_bytes):
        self.records = tuple(records)
        self.revision = validate_partitions(self.records)
        self.root, self.grant, self.observed_time = Path(root).resolve(), grant, observed_time
        self.max_sample_bytes = max_sample_bytes

    def samples(self, split, *, start=0, evaluation_grant=None):
        import numpy as np
        if split == "sealed" and evaluation_grant is None:
            raise OwnedFault("permission_denied", "Sealed evidence belongs to independent evaluation")
        selected = sorted((r for r in self.records if r.split == split), key=lambda r: (r.source_group, r.sha256))
        for index, record in enumerate(selected[start:], start):
            purpose = "independent_evaluation" if split == "sealed" else "training" if split == "construction" else "development"
            self.grant.require(record.source, purpose, self.observed_time)
            path = (self.root / record.path).resolve()
            if not path.is_relative_to(self.root) or path.stat().st_size > self.max_sample_bytes:
                raise OwnedFault("invalid_evidence", "Evidence path/size exceeds granted scope")
            with path.open("rb") as stream:
                raw=stream.read(self.max_sample_bytes+1)
            if len(raw)>self.max_sample_bytes or sha256(raw).hexdigest()!=record.sha256:
                raise OwnedFault("corrupt_evidence", "Complete evidence snapshot differs from its authorized identity/extent")
            sample=numeric_archive(raw,maximum_bytes=self.max_sample_bytes)
            del raw
            yield index, record, sample


class ScopedRedirect(urllib.request.HTTPRedirectHandler):
    def __init__(self, hosts):
        self.hosts = hosts

    def redirect_request(self, request, fp, code, message, headers, newurl):
        parsed = urllib.parse.urlsplit(newurl)
        if parsed.scheme != "https" or parsed.hostname not in self.hosts or parsed.username or parsed.password:
            raise OwnedFault("permission_denied", "Evidence redirect leaves the authorized source scope")
        return super().redirect_request(request, fp, code, message, headers, newurl)


def acquire(source, url, destination, expected_sha256, expected_bytes, grant, observed_time, *, budget, etag=None):
    """Resumable authenticated-host acquisition under an explicit evidence grant.

    Credential injection belongs to the authorized host connector, not URLs or
    persisted checkpoints. A changed ETag restarts only after explicit caller
    reconciliation; content identity is always checked before publication.
    """
    grant.require(source, "acquire", observed_time)
    parsed = urllib.parse.urlsplit(url)
    if parsed.scheme != "https" or parsed.hostname not in grant.allowed_hosts or parsed.username or parsed.password:
        raise OwnedFault("permission_denied", "Source endpoint is not authorized")
    path = Path(destination)
    if path.exists():
        with path.open("rb") as stream:
            if path.stat().st_size == expected_bytes and hashlib_file(stream) == expected_sha256:
                return {"sha256": expected_sha256, "bytes": expected_bytes, "reused": True}
        raise OwnedFault("revision_collision", "Existing evidence has a different identity")
    path.parent.mkdir(parents=True, exist_ok=True)
    partial = path.with_suffix(path.suffix + ".part")
    offset = partial.stat().st_size if partial.exists() else 0
    if offset > expected_bytes:
        raise OwnedFault("corrupt_evidence", "Partial evidence exceeds expected extent")
    headers = {"Accept-Encoding": "identity"}
    if offset:
        headers["Range"] = f"bytes={offset}-"
        if etag:
            headers["If-Range"] = etag
    request = urllib.request.Request(url, headers=headers)
    opener = urllib.request.build_opener(ScopedRedirect(grant.allowed_hosts))
    with opener.open(request, timeout=30) as response:
        if offset and response.status != 206:
            raise OwnedFault("resume_conflict", "Source did not honor the pinned byte range")
        if offset and response.headers.get("Content-Range", "").split(" ")[-1].split("-")[0] != str(offset):
            raise OwnedFault("resume_conflict", "Source returned a different byte range")
        actual_etag = response.headers.get("ETag")
        if etag and actual_etag != etag:
            raise OwnedFault("resume_conflict", "Source evidence changed during acquisition")
        with partial.open("ab") as stream:
            while block := response.read(1 << 20):
                budget.charge(work=len(block), output=len(block))
                offset += len(block)
                if offset > expected_bytes:
                    raise OwnedFault("invalid_evidence", "Source exceeds its declared extent")
                stream.write(block)
            stream.flush()
            os.fsync(stream.fileno())
    with partial.open("rb") as stream:
        if offset != expected_bytes or hashlib_file(stream) != expected_sha256:
            raise OwnedFault("corrupt_evidence", "Acquired evidence does not match the authorized source identity")
    os.rename(partial, path)
    return {"sha256": expected_sha256, "bytes": offset, "etag": actual_etag, "rights": grant.receipt}
