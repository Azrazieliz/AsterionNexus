"""Independent actual-byte observations for frozen full-product experiments.

The host supplies the exact exported handles and reader limits. These readers
retain the actual decoded content for a separately owned evaluator; file names,
candidate metadata and successful decoding cannot establish perceptual quality.
Importing this module neither loads the native product nor reads media.
"""
from __future__ import annotations

from dataclasses import dataclass
from hashlib import sha256
import math
from contextlib import nullcontext
from pathlib import Path
import tempfile

from .contracts import OwnedFault, digest
from .conformance import (decode_images, decode_png16, decode_expanded_rgba16, decode_ugoira, decode_video, decode_audio,
    decode_document, frozen_true_peak, png_schedule, strict_json, reserved)
from .independent_glb import IndependentGLB
from .independent_package import IndependentPackageReader, Limits
from .ownership import MemoryOwner


def fail(code, message, **details):
    raise OwnedFault(code, message, **details)


def limit(request, name):
    value = request.get(name)
    if type(value) is not int or value <= 0:
        fail("invalid_observation", "Each independent reader needs its frozen positive extent", field=name)
    return value


@dataclass
class ConventionalObservation:
    records: dict
    _owner: MemoryOwner

    def close(self):
        self._owner.close()

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()


def _frames(raw, mime, request, budget, owner, projector=None):
    frames, pixels = limit(request, "maximumFrames"), limit(request, "maximumPixels")
    envelope = png_schedule(raw, budget) if raw[:8] == b"\x89PNG\r\n\x1a\n" else None
    sample_format = request.get("sampleFormat", "rgba8")
    if sample_format not in ("rgba8", "rgba16", "rgba16-expanded"):
        fail("invalid_observation", "Independent image observation requires an exact admitted sample format")
    if sample_format == "rgba16-expanded":
        if mime not in ("image/png", "image/jpeg", "image/webp"):
            fail("unavailable_observation", "Common exact domain requires an actual admitted conventional still")
        decoder, implementation = decode_expanded_rgba16, "independent-still-expanded-rgba16/1"
    elif sample_format == "rgba16":
        if mime != "image/png" or envelope is None:
            fail("unavailable_observation", "Independent RGBA16 reader requires an actual still PNG16")
        decoder, implementation = decode_png16, "independent-libav-png16/1"
    elif mime in ("application/x-ugoira", "application/zip"):
        decoder, implementation = decode_ugoira, "independent-zip-pillow/1"
    elif mime.startswith("video/"):
        decoder, implementation = decode_video, "independent-libav/1"
    else:
        decoder, implementation = decode_images, "independent-pillow/1"
    if projector is not None and envelope and envelope["frames"]:
        original_projector=projector
        def projector(index,frame):
            if index>=len(envelope["frames"]):
                fail("incomplete_animation","Independent APNG decode exceeds its actual control clock")
            return original_projector(index,{**frame,"duration":envelope["frames"][index]["duration"]})
    options = {} if projector is None else {"projector":projector}
    with decoder(raw, budget, maximum_frames=frames, maximum_pixels=pixels, **options) as actual:
        rows = [dict(frame) for frame in actual]
        if envelope and envelope["frames"]:
            if len(rows) != len(envelope["frames"]):
                fail("incomplete_animation", "Independent APNG byte schedule and decoded frames differ")
            for row, schedule in zip(rows, envelope["frames"]):
                row["duration"] = schedule["duration"]
        # Preserve every decoded frame/pixel. Hashes identify actual bytes;
        # they do not replace the input to independent quality instruments.
        result = {"decoder": implementation, "frames": rows, "envelope": envelope}
        owner.claim(result)
        return result


def _audio(raw, request, budget, owner):
    codec = request.get("pcm24Container")
    if "pcm24Container" in request and codec not in ("wav", "flac"):
        fail("invalid_observation", "Audio PCM24 reader requires its exact frozen WAV or FLAC container")
    containers = {"WAV", "WAVEX"} if codec == "wav" else {"FLAC"} if codec == "flac" else None
    with decode_audio(raw, budget, maximum_frames=limit(request, "maximumFrames"),
                      maximum_channels=limit(request, "maximumChannels"), containers=containers,
                      subtype="PCM_24" if codec is not None else None) as actual:
        result = {"decoder": "independent-libsndfile/1", **actual, "originFrame": 0}
        if "truePeakPhases" in request:
            result["reconstructionPeak"] = frozen_true_peak(actual, request["truePeakPhases"], budget)
        owner.claim(result)
        return result


def _glb(raw, request, budget, owner):
    edits = request.get("poses")
    if not isinstance(edits, list) or not edits or len(edits) > limit(request, "maximumPoses"):
        fail("invalid_observation", "Editable re-import needs a bounded actual independent pose schedule")
    with IndependentGLB(raw, budget, maximum_nodes=limit(request, "maximumNodes"),
        maximum_vertices=limit(request, "maximumVertices"), maximum_triangles=limit(request, "maximumTriangles")) as reader:
        poses = []
        for edit in edits:
            if not isinstance(edit, dict) or set(edit) - {"animation", "time", "scene", "overrides", "weightTolerance"}:
                fail("invalid_observation", "Independent re-import pose fields differ from the frozen native edit")
            time = edit.get("time", 0.0)
            if type(time) not in (int, float) or not math.isfinite(time):
                fail("invalid_observation", "Independent pose time must be finite")
            overrides = {}
            for index, value in edit.get("overrides", {}).items():
                if not isinstance(index, str) or not index.isascii() or not index.isdecimal() or str(int(index)) != index:
                    fail("invalid_observation", "Independent JSON pose uses exact canonical node indices")
                overrides[int(index)] = value
            poses.append(reader.pose(animation=edit.get("animation"), time=time, scene=edit.get("scene"),
                overrides=overrides, weight_tolerance=edit.get("weightTolerance", 1e-4),
                include_geometry=request.get("includeGeometry", False), uv_geometry_sets=request.get("uvGeometrySets", ())))
            owner.claim(poses)
        # The complete independently parsed source and actual conventional
        # bitstream remain available to geometry/material instruments. Pose
        # bounds alone cannot certify topology, identity or hidden surfaces.
        result = {"decoder": "asterion.independent-glb/1", "document": reader.document,
                  "poses": poses, "materials": reader.materials(maximum_texture_pixels=limit(request, "maximumTexturePixels"))}
        owner.claim(result)
        return result


def package_semantic_selectors(selectors):
    """Bounded independently named typed records in an actual created package."""
    if not isinstance(selectors, dict) or not 1 <= len(selectors) <= 24:
        fail("invalid_observation", "Package witness needs bounded actual typed record selectors")
    seen = set()
    for name, row in selectors.items():
        if (not isinstance(name, str) or not 1 <= len(name) <= 64 or not name.isascii()
                or not name.replace("-", "").replace("_", "").isalnum() or not isinstance(row, dict)
                or set(row) != {"table", "identity"} or not isinstance(row.get("table"), str)
                or row["table"] not in {"objects", "assertions", "relations", "mechanisms"}
                or not isinstance(row.get("identity"), str) or len(row["identity"]) != 73):
            fail("invalid_observation", "A package witness must select one exact native record")
        address = (row["table"], row["identity"])
        if address in seen:
            fail("invalid_observation", "One package record cannot stand for independent witnesses")
        seen.add(address)
    return selectors


def observe_outputs(outcome, requests, budget, *, authorities=None, scratch_root=None, frame_projection=None, d26_created=None):
    """Read exact actual output bytes under independent, preregistered limits.

    ``requests`` is a mapping from actual output identity to the independent
    reader's explicit caps and interventions. Trust roots for newly constructed
    Asterion files come from the host, never from their output descriptors.
    """
    if not isinstance(requests, dict) or not set(requests) <= set(outcome.outputs):
        fail("invalid_observation", "Independent reader selects an absent actual conventional output")
    owner, records = MemoryOwner(budget), {}
    try:
        # Observer-owned projection may use already decoded original plate and
        # mask, so canonical JSON key order cannot dictate acquisition order.
        names = requests if frame_projection is None else sorted(requests, key=lambda n:n in {"apng","ugoira"})
        for identity in names:
            request = requests[identity]
            budget.charge(work=1)
            if not isinstance(request, dict):
                fail("invalid_observation", "Independent output reader requires its frozen request record")
            artifact = outcome.outputs[identity]
            if artifact.size > limit(request, "maximumBytes"):
                fail("resource_exhausted", "Actual conventional output exceeds the frozen reader byte grant", output=identity)
            expected = request.get("mediaTypes")
            if not isinstance(expected, list) or not expected or artifact.media_type not in expected:
                fail("incompatible_output", "Actual conventional output has a different frozen media type", output=identity)
            projection = None if frame_projection is None else frame_projection(identity, records)
            manager = projection if projection is not None else nullcontext(None)
            with manager as projector, outcome.sources.read(artifact, budget) as raw:
                mime = artifact.media_type
                if mime.startswith(("image/", "video/")) or mime in ("application/x-ugoira", "application/zip"):
                    decoded = _frames(raw, mime, request, budget, owner, projector)
                elif mime.startswith("audio/"):
                    decoded = _audio(raw, request, budget, owner)
                elif mime == "model/gltf-binary":
                    decoded = _glb(raw, request, budget, owner)
                elif mime in ("text/plain", "text/markdown", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"):
                    maximum_text = limit(request, "maximumDecodedBytes")
                    with reserved(budget, min(len(raw), maximum_text) * 8 + 65536):
                        decoded = {"decoder": "independent-unicode-docx/1", **decode_document(raw, mime, budget, maximum_decoded_bytes=maximum_text)}
                        encoded = decoded["text"].encode("utf-8")
                        if len(encoded) > request["maximumDecodedBytes"]:
                            fail("resource_exhausted", "Actual decoded document exceeds its frozen text grant")
                        decoded["utf8Sha256"] = sha256(encoded).hexdigest()
                        owner.claim(decoded)
                elif mime == "application/json":
                    decoded = {"decoder": "independent-strict-json/1", "value": strict_json(raw, budget)}
                elif mime in ("application/x-asterion", "application/vnd.asterion"):
                    policy = (authorities or {}).get(artifact.namespace)
                    if not isinstance(policy, dict) or not policy.get("trustedKeys"):
                        fail("unavailable_authority", "Independent successor reading requires its host-owned admitted authority")
                    bounds = request.get("readerLimits")
                    if not isinstance(bounds, dict):
                        fail("invalid_observation", "Independent successor closure needs its frozen physical-reader limits")
                    if scratch_root is None or not Path(scratch_root).resolve(strict=True).is_dir():
                        fail("unavailable_output", "Independent physical-package re-import needs its host-granted disposable storage")
                    # The physical reader intentionally uses a real ordinary
                    # file descriptor and pread. Materialize only the actual
                    # already hash-checked output, under a separate host grant.
                    with tempfile.TemporaryFile(dir=Path(scratch_root).resolve(strict=True)) as stream:
                        for offset in range(0, len(raw), 65536):
                            block = memoryview(raw)[offset:offset + 65536]
                            budget.charge(work=len(block), output=len(block))
                            stream.write(block)
                        stream.flush()
                        with IndependentPackageReader(stream, budget, limits=Limits(**bounds),
                            trusted_keys=policy["trustedKeys"], revoked_keys=policy.get("revokedKeys", ()),
                            minimum_epoch=policy.get("minimumEpochs", {}), revision=artifact.revision) as reader:
                            decoded = {"decoder": "asterion.independent-python-reader/1", "report": reader.report(),
                                "closure": reader.closure(include_replay=True), "semanticTables": reader.verify_semantic_tables()}
                            if decoded["report"]["namespace"] != artifact.namespace:
                                fail("stale_receipt", "Independently decoded successor has another actual namespace")
                            if d26_created is not None and identity == d26_created["creator"]["artifact"]:
                                from .d26_domain_omission import created_observation
                                decoded["d26CallableTrainer"] = created_observation(reader, outcome, d26_created)
                            if "semanticRecords" in request:
                                decoded["semanticRecords"] = {}
                                for name, address in package_semantic_selectors(request["semanticRecords"]).items():
                                    with reader.semantic_record(address["table"], address["identity"], with_payload_digest=True) as measured:
                                        if measured is None:
                                            fail("missing_observation", "Exact typed witness is absent from the actual physical package", witness=name)
                                        _, payload_digest = measured
                                        decoded["semanticRecords"][name] = {**address, "payloadSha256": payload_digest}
                            reader.unchanged_source()
                            owner.claim(decoded)
                else:
                    fail("unavailable_independent_reader", "No independent decoder has been declared for the actual output", media_type=mime)
                record = {"identity": identity, "mediaType": mime, "namespace": artifact.namespace, "revision": artifact.revision,
                    "sha256": artifact.sha256, "size": artifact.size, "readerRequestDigest": digest(request),
                    "encoded": raw, "decoded": decoded, "scope": "actual conventional bytes and independent decoded content"}
                records[identity] = record
                owner.claim(records)
        return ConventionalObservation(records, owner)
    except BaseException:
        owner.close()
        raise
