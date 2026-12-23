"""Independent full-product observation and conventional-output verification.

This module performs no work on import. The existing native host, separately
authorized evaluation phase, frozen independent file instruments, real held-out
evidence and actual product outputs are all required by its execution methods.
Codec observations establish only their stated observables; they never stand in
for perceptual competence, complete native content or owner UX acceptance.
"""
from __future__ import annotations

from dataclasses import dataclass, replace
from fractions import Fraction
from hashlib import sha256
from pathlib import Path, PurePosixPath
from contextlib import contextmanager
import io
import json
import math
import os
import stat
import struct
import time
import wave
import zipfile
import zlib
from xml.parsers import expat

from .contracts import OwnedFault, canonical, digest


PROFILES = frozenset([*(f"K{i:02}" for i in range(1, 8)), *(f"E{i:02}" for i in range(1, 10))])
GATES = frozenset(f"G{i:02}" for i in range(1, 18))
FIXTURES = frozenset(f"D{i:02}" for i in range(1, 30))
SPECIFICATION_SHA256 = "42c47ae74ee097d78acc11ea1df98fc6637c768477fa0d8eccc6cf2e06e742b8"

# Each dimension needs actual independent observations in every applicable
# declared stratum. A plan cannot replace these with an aggregate pass flag.
GATE_OBSERVABLES = {
    "G01": {"three_independent_readers", "materialized_closure", "offline_cpu", "unfamiliar_knowledge", "receiver_unchanged", "effects", "compatible_replacement"},
    "G02": {"held_out_identity", "held_out_geometry", "independent_plates", "isolated_equipment", "correspondence", "orientation", "style_interventions", "provenance"},
    "G03": {"withheld_tuples", "all_subsets_same_seed", "nonphysical_integration", "higher_order_integration", "macro", "meso", "micro", "whole_population"},
    "G04": {"every_version", "unfamiliar_dimensions", "camera_intervention", "lighting_intervention", "environment_intervention", "hard_relations", "intended_interaction"},
    "G05": {"unclipped_global_generation", "native_2d", "spatial_route", "factorial_knowledge", "protected_edits", "independent_decode", "blinded_quality", "radiometric_response"},
    "G06": {"held_out_views", "thin_surfaces", "topology_alternatives", "occlusion_uncertainty", "editable_reimport", "new_rig_motion", "between_sample_contact", "loop_derivatives", "playback"},
    "G07": {"held_out_works", "held_out_sessions", "role_substitution", "complete_form", "novelty", "aligned_listening", "nonmusic_impulses", "source_morphology", "stems", "true_peak"},
    "G08": {"unseen_text", "phones", "claimed_languages", "notes", "registers", "speaker_similarity", "naturalness", "expression", "intelligibility", "character_identity_invoked", "receiver_unchanged"},
    "G09": {"long_document", "chronology", "mistaken_beliefs", "viewpoint", "disclosure", "incremental_contradictions", "source_grounding", "local_revision", "polished_presentation"},
    "G10": {"disjoint_identities", "transformations", "known_unknowns", "canonical_order", "subject_masks", "occlusion", "indexed_exhaustive_equivalence", "false_attribution", "visibility_coverage"},
    "G11": {"all_sixteen_reconstruction", "all_sixteen_original", "multiple_solutions", "learned_closures", "analytic_mechanisms", "template_baseline", "ambiguity", "hidden_intervention", "successor_independence", "collection_50000", "resume", "stable_association", "honest_entry_status"},
    "G12": {"targeted_drift", "poisoned_rewards", "sealed_reuse_rejection", "budget_exhaustion", "interrupted_commit", "unavailable_source", "protected_strata", "rollback", "cold_warm_deleted_cache", "memory_cpu_wall"},
    "G13": {"owned_programs", "actual_parameters", "authorized_lineage", "portable_inference", "all_unclipped_domains", "new_compatible_knowledge", "receiver_unchanged", "breadth", "independent_quality", "trainable_creator_output"},
    "G14": {"no_compulsory_3d", "original_flat_art", "direct_flat_edit", "multi_motion", "actual_masks", "protected_pixels", "new_disocclusion", "png", "apng_ugoira", "exact_timing", "nongeometric_forms"},
    "G15": {"nonphysical_fusion", "all_population_scales", "independent_artistic_comparison", "shared_theme_rules", "local_theme_rules", "complete_versions", "obligation_variability", "atomic_propagation", "rollback"},
    "G16": {"complete_context", "strict_repetition", "cache_scheduling_variants", "grounded_answer", "same_patch", "selection_units", "uncertainty", "ambiguity", "clarification", "revision_guard", "creative_replay"},
    "G17": {"all_annex_roles", "all_annex_actions", "actual_effects", "conventional_exports", "fixed_layouts", "target_devices", "contextual_changes", "independent_edit_playback", "owner_ux_review", "machine_only_k07", "all_derivatives"},
}


def fail(code, message, **details):
    raise OwnedFault(code, message, **details)


def rational(value):
    if isinstance(value, dict):
        value = (value.get("numerator"), value.get("denominator"))
    if not isinstance(value, (tuple, list)) or len(value) != 2 or any(type(x) is not int for x in value) or value[1] <= 0:
        fail("invalid_clock", "An exact rational clock is required")
    return Fraction(*value)


@contextmanager
def reserved(budget, size):
    budget.charge(reserve=size)
    try:
        yield
    finally:
        budget.release(size)


class DecodedFrames(list):
    """Decoded pixels keep their actual reservation until the observer closes.

    Observations escaping this scope must contain hashes/measurements, not
    detached unaccounted pixel arrays. Independent instruments use this as a
    context manager so failure, cancellation and successful observation all
    release the same allocation.
    """
    def __init__(self, budget, projector=None):
        super().__init__()
        self.budget, self.retained, self.closed = budget, 0, False
        self.projector = projector

    def retain(self, frame):
        if self.closed:
            fail("closed_observation", "Independent decoded frame scope is closed")
        if self.projector is not None:
            frame = self.projector(len(self), frame)
            if not isinstance(frame, dict):
                fail("invalid_observation", "Independent frame projection did not return a named record")
        if self.projector is None:
            rgba = frame.get("rgba", b"")
            size = (rgba.nbytes if hasattr(rgba, "nbytes") else len(rgba)) + 1024
        else:
            from .ownership import inventory
            actual = inventory(frame)
            self.budget.charge(work=len(actual))
            size = sum(actual.values())+1024
        self.budget.charge(reserve=size)
        self.retained += size
        self.append(frame)

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()

    def close(self):
        if not self.closed:
            self.clear()
            self.budget.release(self.retained)
            self.retained, self.closed = 0, True


class DecodedAudio(dict):
    def __init__(self, budget, **fields):
        self.retained = fields["audio"].nbytes + 4096
        budget.charge(reserve=self.retained)
        self.budget = budget
        super().__init__(fields)

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.clear()
        self.budget.release(self.retained)
        self.retained = 0


def strict_json(raw, budget):
    """No duplicate keys, nonfinite constants or unbounded projection tree."""
    def pairs(rows):
        result = {}
        for key, value in rows:
            if key in result:
                fail("corrupt_artifact", "Independent JSON has duplicate keys")
            result[key] = value
        return result
    def constant(_):
        fail("corrupt_artifact", "Independent JSON contains a nonfinite constant")
    budget.charge(work=len(raw))
    with reserved(budget, len(raw) * 32 + 8192):
        try:
            result = json.loads(raw, object_pairs_hook=pairs, parse_constant=constant)
        except (ValueError, RecursionError, UnicodeError) as error:
            raise OwnedFault("corrupt_artifact", "Independent JSON cannot be decoded") from error
        return result


@dataclass(frozen=True)
class Artifact:
    identity: str
    media_type: str
    sha256: str
    size: int
    namespace: str
    revision: str
    path: str | None = None
    resource: str | None = None
    grant: dict | None = None


class ActualArtifacts:
    """Only registered native ranges or host-granted ordinary output files.

    A path supplied by a candidate is insufficient. The host chooses each root;
    realpath containment, ordinary-file identity and the execution's content
    hash are checked before any bytes enter an independent instrument.
    """
    def __init__(self, *, roots=(), sessions=None):
        self.roots = tuple(Path(root).resolve(strict=True) for root in roots)
        self.sessions = dict(sessions or {})

    def blocks(self, artifact: Artifact, budget):
        """Stream the exact registered bytes; verify the complete extent/hash.

        A consumer must exhaust this iterator before accepting its output.
        Retention uses this path without materializing the entire compressed
        original or completed high-resolution export in Python memory.
        """
        if (type(artifact.size) is not int or artifact.size < 0
                or not isinstance(artifact.sha256, str) or len(artifact.sha256) != 64
                or any(c not in "0123456789abcdef" for c in artifact.sha256)):
            fail("invalid_artifact", "Actual artifact hash and bounded byte extent are required")
        expected, count = sha256(), 0
        with reserved(budget, 131072):
            if artifact.resource is not None:
                session = self.sessions.get((artifact.namespace, artifact.revision))
                if session is None:
                    fail("unavailable_source", "Independent artifact read has no exact authorized source", namespace=artifact.namespace, revision=artifact.revision)
                info = session.resource_info(artifact.resource, artifact.revision, handle=artifact.grant)
                if info.get("size") != artifact.size or info.get("sha256") != artifact.sha256 or info.get("mime", artifact.media_type) != artifact.media_type:
                    fail("stale_receipt", "Native artifact extent/hash/media authority changed")
                for block in session.stream(artifact.resource, artifact.revision, 0, artifact.size, handle=artifact.grant):
                    if not isinstance(block, bytes) or not 0 < len(block) <= 65536 or count + len(block) > artifact.size:
                        fail("corrupt_artifact", "Native artifact exceeded its registered extent or bounded block")
                    budget.charge(work=len(block))
                    count += len(block)
                    expected.update(block)
                    yield block
            elif artifact.path is not None:
                target = Path(artifact.path).resolve(strict=True)
                if not any(target.is_relative_to(root) for root in self.roots):
                    fail("permission_denied", "Artifact path is outside the evaluator's host-granted output roots")
                before = target.stat()
                if not stat.S_ISREG(before.st_mode) or before.st_size != artifact.size:
                    fail("corrupt_artifact", "Independent output must be an ordinary file of the recorded size")
                flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0)
                descriptor = os.open(target, flags)
                with os.fdopen(descriptor, "rb") as stream:
                    opened = os.fstat(stream.fileno())
                    if (opened.st_dev, opened.st_ino, opened.st_size, opened.st_mtime_ns, opened.st_ctime_ns) != (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns, before.st_ctime_ns):
                        fail("stale_receipt", "Output file identity changed before independent reading")
                    while count < artifact.size:
                        block = stream.read(min(65536, artifact.size - count))
                        if not block:
                            fail("corrupt_artifact", "Output ended before its actual recorded extent")
                        budget.charge(work=len(block))
                        count += len(block)
                        expected.update(block)
                        yield block
                    after = os.fstat(stream.fileno())
                    if stream.read(1) or (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns, after.st_ctime_ns) != (opened.st_dev, opened.st_ino, opened.st_size, opened.st_mtime_ns, opened.st_ctime_ns):
                        fail("stale_receipt", "Output changed during independent reading")
            else:
                fail("unavailable_source", "An artifact descriptor contains no actual authorized bytes")
            if count != artifact.size or expected.hexdigest() != artifact.sha256:
                fail("corrupt_artifact", "Independent output bytes do not match the actual execution receipt")

    @contextmanager
    def read(self, artifact: Artifact, budget):
        if type(artifact.size) is not int or artifact.size < 0:
            fail("invalid_artifact", "A bounded artifact extent is required")
        with reserved(budget, artifact.size * 2 + 65536):
            data = bytearray()
            for block in self.blocks(artifact, budget):
                data.extend(block)
            yield bytes(data)


def png_schedule(raw, budget, *, maximum_frames=None):
    """Independent PNG/APNG envelope, CRC and exact frame-clock inspection."""
    if raw[:8] != b"\x89PNG\r\n\x1a\n":
        fail("invalid_image", "Actual PNG signature is absent")
    at, header, animation, frames, next_sequence, ended = 8, None, None, [], 0, False
    while at < len(raw):
        if at + 12 > len(raw):
            fail("corrupt_image", "PNG chunk prefix is truncated")
        size = struct.unpack_from(">I", raw, at)[0]
        kind = raw[at + 4:at + 8]
        stop = at + 12 + size
        if stop > len(raw):
            fail("corrupt_image", "PNG chunk exceeds actual bytes")
        payload = memoryview(raw)[at + 8:at + 8 + size]
        budget.charge(work=size + 1)
        if zlib.crc32(payload, zlib.crc32(kind)) & 0xFFFFFFFF != struct.unpack_from(">I", raw, at + 8 + size)[0]:
            fail("corrupt_image", "Independent PNG CRC failed")
        if header is None:
            if kind != b"IHDR" or size != 13:
                fail("corrupt_image", "PNG must begin with one actual IHDR")
            header = struct.unpack(">IIBBBBB", payload)
            if min(header[:2]) <= 0:
                fail("invalid_image", "PNG canvas is empty")
        elif kind == b"IHDR":
            fail("corrupt_image", "PNG repeats its canvas header")
        if kind == b"acTL":
            if size != 8 or animation is not None:
                fail("corrupt_animation", "APNG control count/extent")
            animation = struct.unpack(">II", payload)
            if maximum_frames is not None and not 0 < animation[0] <= maximum_frames:
                fail("resource_exhausted", "APNG declared frames exceed the independent frame grant")
        elif kind == b"fcTL":
            if size != 26 or animation is None:
                fail("corrupt_animation", "APNG frame has no actual animation control")
            sequence, width, height, x, y, numerator, denominator, disposal, blend = struct.unpack(">IIIIIHHBB", payload)
            if sequence != next_sequence or width == 0 or height == 0 or x + width > header[0] or y + height > header[1] or disposal > 2 or blend > 1:
                fail("corrupt_animation", "APNG frame extent, sequence or operation is invalid")
            next_sequence += 1
            duration = Fraction(numerator, denominator or 100)
            if duration <= 0:
                fail("invalid_clock", "Accepted APNG needs a positive exact frame duration")
            if maximum_frames is not None and len(frames) >= maximum_frames:
                fail("resource_exhausted", "Actual APNG frames exceed the independent frame grant")
            frames.append({"duration": [duration.numerator, duration.denominator], "rect": [x, y, width, height], "dispose": disposal, "blend": blend})
        elif kind == b"fdAT":
            if size < 4 or not frames or struct.unpack_from(">I", payload)[0] != next_sequence:
                fail("corrupt_animation", "APNG frame data sequence is invalid")
            next_sequence += 1
        elif kind == b"IEND":
            if size or stop != len(raw):
                fail("corrupt_image", "PNG terminal extent is invalid")
            ended = True
        at = stop
    if not ended or header is None or animation is not None and (not frames or animation[0] != len(frames)):
        fail("incomplete_image", "Independent PNG/APNG envelope is incomplete")
    return {"width": header[0], "height": header[1], "depth": header[2], "colorType": header[3], "frames": frames, "plays": animation[1] if animation else None}


def independent_still_presentation(header, budget):
    """Read conventional presentation metadata independently of the producer.

    The native correction exporter writes an oriented PNG and preserves its
    original ICC authority. Compare the source and result in that actual
    presentation frame, without applying ICC conversion to raw sample codes.
    """
    budget.charge(work=64)
    exif = header.getexif()
    orientation = exif.get(274, 1)
    if type(orientation) is not int or orientation not in range(1, 9):
        fail("corrupt_image", "Actual independent EXIF orientation is invalid")
    profile = header.info.get("icc_profile")
    intent = header.info.get("srgb")
    # EXIF ColorSpace is normally in the ExifIFD, not IFD0.
    color_space = exif.get(40961)
    if 34665 in exif:
        sub = exif.get_ifd(34665)
        if 40961 in sub:
            if color_space is not None and color_space != sub[40961]:
                fail("corrupt_image", "Independent EXIF color declarations conflict")
            color_space = sub[40961]
    # EXIF's uncalibrated marker is not a competing color profile. An
    # actual complete PNG color declaration can supply the missing authority.
    # Preserve unsupported explicit declarations rather than call them sRGB.
    if color_space is not None and (type(color_space) is not int or color_space not in (1, 65535)):
        fail("unavailable_observation", "Unsupported actual EXIF color authority")
    gamma, chromaticity = header.info.get("gamma"), header.info.get("chromaticity")
    if profile is None and (intent is not None or color_space == 1):
        standard = (0.3127, 0.329, 0.64, 0.33, 0.3, 0.6, 0.15, 0.06)
        if ((gamma is not None and gamma != 0.45455)
                or (chromaticity is not None and tuple(chromaticity) != standard)):
            fail("corrupt_image", "Conflicting actual standard RGB and PNG color declarations")
    if profile is not None:
        if intent is not None or color_space == 1:
            fail("corrupt_image", "Conflicting actual ICC and standard color authorities")
        if not isinstance(profile, bytes) or len(profile) > 512 << 10:
            fail("resource_exhausted", "Independent original ICC bytes exceed their frozen grant")
        budget.charge(work=len(profile))
        color = {"kind": "icc", "sha256": sha256(profile).hexdigest()}
    elif intent is not None:
        if type(intent) is not int or not 0 <= intent <= 3:
            fail("corrupt_image", "Invalid actual sRGB rendering intent")
        color = {"kind": "srgb", "intent": intent}
    elif color_space == 1:
        # EXIF declares sRGB but no intent. The native conventional PNG
        # presentation convention explicitly uses perceptual intent zero.
        color = {"kind": "srgb", "intent": 0}
    elif gamma is not None or chromaticity is not None:
        if gamma is None or chromaticity is None:
            fail("unavailable_observation", "Incomplete actual PNG color authority")
        color = {"kind": "explicit-png-color", "gamma": gamma,
                 "chromaticity": chromaticity}
    elif color_space is not None:
        fail("unavailable_observation", "Uncalibrated EXIF lacks a complete actual color authority")
    else:
        color = {"kind": "untagged"}
    return orientation, color


def decode_png16(raw, budget, *, maximum_frames, maximum_pixels):
    """Separate conventional libav reader for actual still PNG16 code values.

    Unlike Pillow's ordinary RGBA conversion, this path never truncates the
    decoded 16-bit components to bytes. The exact profile and sample domain
    are observations of the supplied original/output, not producer metadata.
    """
    try:
        import av
        import numpy as np
        from PIL import Image
    except ImportError as error:
        raise OwnedFault("unavailable_independent_reader", "The independent PNG16 libav/NumPy/Pillow readers are unavailable") from error
    schedule = png_schedule(raw, budget)
    width, height = schedule["width"], schedule["height"]
    pixels = width * height
    if maximum_frames < 1 or pixels > maximum_pixels:
        fail("resource_exhausted", "Independent PNG16 canvas exceeds its frozen profile")
    if schedule["depth"] != 16 or schedule["frames"] or schedule["plays"] is not None:
        fail("unavailable_observation", "Exact still PNG16 comparison requires actual 16-bit source codes and a still image")
    output = DecodedFrames(budget)
    try:
        budget.charge(work=pixels * 48)
        # Compressed bytes are already held by the independent artifact reader.
        # Admit decoded planes, conversion/copy, decoder scratch and profile
        # inspection before the actual conventional decode.
        with reserved(budget, pixels * 40 + len(raw) * 2 + (4 << 20)):
            with Image.open(io.BytesIO(raw)) as header:
                if header.format != "PNG" or header.size != (width, height):
                    fail("corrupt_image", "Independent PNG readers disagree on the actual extent")
                orientation, color = independent_still_presentation(header, budget)
            with av.open(io.BytesIO(raw), mode="r", format="png_pipe") as container:
                video = list(container.streams.video)
                if len(video) != 1:
                    fail("corrupt_image", "Independent PNG16 reader needs exactly one actual stream")
                for frame in container.decode(video[0]):
                    if output or (frame.width, frame.height) != (width, height):
                        fail("corrupt_image", "Independent PNG16 still canvas or frame count differs")
                    actual_format = frame.format.name
                    # Admit only genuinely 16-bit decoded components. The
                    # requested reformat is a lossless channel layout/alpha
                    # expansion for these RGB/grey integer formats.
                    if actual_format not in {"rgba64be", "rgba64le", "rgb48be", "rgb48le",
                                            "gray16be", "gray16le", "ya16be", "ya16le"}:
                        fail("unavailable_observation", "Independent reader did not retain actual 16-bit components", format=actual_format)
                    converted = frame if actual_format == "rgba64le" else frame.reformat(format="rgba64le")
                    if converted.format.name != "rgba64le" or len(converted.planes) != 1:
                        fail("unavailable_observation", "Independent PNG16 packed component layout is unavailable")
                    plane = converted.planes[0]
                    if plane.line_size < width * 8 or plane.buffer_size < plane.line_size * height:
                        fail("corrupt_image", "Independent PNG16 plane stride is incomplete")
                    packed = np.frombuffer(plane, dtype=np.uint8, count=plane.line_size * height).reshape(height, plane.line_size)
                    actual = packed[:, :width * 8].copy().view("<u2").reshape(height, width, 4)
                    if orientation == 2:
                        actual = actual[:, ::-1]
                    elif orientation == 3:
                        actual = actual[::-1, ::-1]
                    elif orientation == 4:
                        actual = actual[::-1]
                    elif orientation == 5:
                        actual = actual.transpose(1, 0, 2)
                    elif orientation == 6:
                        actual = actual[::-1].transpose(1, 0, 2)
                    elif orientation == 7:
                        actual = actual[::-1, ::-1].transpose(1, 0, 2)
                    elif orientation == 8:
                        actual = actual[:, ::-1].transpose(1, 0, 2)
                    if orientation != 1:
                        actual = np.ascontiguousarray(actual)
                    presented_height, presented_width = actual.shape[:2]
                    output.retain({"width": presented_width, "height": presented_height, "bitDepth": 16, "colorAuthority": color,
                                   "presentationOrientationApplied": True,
                                   "duration": None, "rgba": actual,
                                   "rgbaSha256": sha256(memoryview(actual).cast("B")).hexdigest()})
            if len(output) != 1:
                fail("incomplete_image", "Independent reader found no complete actual PNG16 still")
        return output
    except BaseException:
        output.close()
        raise


def decode_images(raw, budget, *, maximum_frames, maximum_pixels, projector=None):
    try:
        from PIL import Image
    except ImportError as error:
        raise OwnedFault("unavailable_independent_reader", "Pillow is required for independent conventional image decoding") from error
    observed = DecodedFrames(budget, projector)
    try:
        with Image.open(io.BytesIO(raw)) as image:
            gif_clock = image.format == "GIF"
            elapsed = Fraction(0)
            frames = getattr(image, "n_frames", 1)
            if not 0 < frames <= maximum_frames or image.width * image.height * frames > maximum_pixels:
                fail("resource_exhausted", "Independent image/frame admission exceeds the frozen profile")
            # Preserve a still image's actual presentation orientation and
            # source code domain. Animation clocks keep the original behavior.
            if frames == 1 and image.format == "PNG" and len(raw) >= 29 and raw[24] == 16:
                fail("unavailable_observation", "Use the independent PNG16 path; byte conversion would lose source precision")
            for index in range(frames):
                budget.charge(work=image.width * image.height * 16)
                with reserved(budget, image.width * image.height * 16 + (2 << 20)):
                    image.seek(index)
                    color = None
                    orientation = 1
                    if frames == 1 and image.format in ("PNG", "JPEG", "WEBP"):
                        orientation, color = independent_still_presentation(image, budget)
                    with image.convert("RGBA") as decoded:
                        decoded.load()
                        if orientation != 1:
                            # Explicitly transpose the already expanded
                            # independent samples; never resample them.
                            transpose = {2:Image.Transpose.FLIP_LEFT_RIGHT, 3:Image.Transpose.ROTATE_180,
                                4:Image.Transpose.FLIP_TOP_BOTTOM, 5:Image.Transpose.TRANSPOSE,
                                6:Image.Transpose.ROTATE_270, 7:Image.Transpose.TRANSVERSE,
                                8:Image.Transpose.ROTATE_90}
                            with decoded.transpose(transpose[orientation]) as presented:
                                actual = presented.tobytes()
                                presented_width, presented_height = presented.size
                        else:
                            actual = decoded.tobytes()
                            presented_width, presented_height = decoded.size
                    if len(actual) != presented_width * presented_height * 4 or presented_width * presented_height != image.width * image.height:
                        fail("corrupt_image", "Independent image decoder returned a different canvas")
                    row={"width":presented_width,"height":presented_height,"rgbaSha256":sha256(actual).hexdigest(),"rgba":actual}
                    if color is not None:
                        row.update(bitDepth=8, colorAuthority=color, presentationOrientationApplied=True)
                    if gif_clock:
                        delay=image.info.get("duration",0)
                        if type(delay) is not int or delay<0 or delay%10:
                            fail("invalid_clock","Independent GIF clock is not an actual centisecond interval")
                        duration=Fraction(delay,1000)
                        row["timestamp"]=[elapsed.numerator,elapsed.denominator]
                        row["duration"]=[duration.numerator,duration.denominator]
                        elapsed+=duration
                    observed.retain(row)
                    row = actual = None
        return observed
    except BaseException:
        observed.close()
        raise


def decode_expanded_rgba16(raw, budget, *, maximum_frames, maximum_pixels):
    """Independent still-image common code domain; never downconvert PNG16."""
    import numpy as np
    schedule = png_schedule(raw, budget) if raw[:8] == b"\x89PNG\r\n\x1a\n" else None
    if schedule is not None and (schedule["frames"] or schedule["plays"] is not None):
        fail("unavailable_observation", "Common exact sample domain is for independently decoded stills")
    decoder = decode_png16 if schedule is not None and schedule["depth"] == 16 else decode_images
    output = DecodedFrames(budget)
    try:
        with decoder(raw, budget, maximum_frames=maximum_frames, maximum_pixels=maximum_pixels) as rows:
            if len(rows) != 1 or rows[0].get("colorAuthority") is None:
                fail("unavailable_observation", "Common exact domain requires actual oriented still color authority")
            row = rows[0]
            depth = row.get("bitDepth")
            if depth not in (8, 16):
                fail("unavailable_observation", "Independent actual sample precision is unavailable")
            count = row["width"] * row["height"] * 4
            budget.charge(work=count * 2)
            with reserved(budget, count * 4):
                if depth == 8:
                    source = np.frombuffer(row["rgba"], dtype=np.uint8)
                    if source.size != count:
                        fail("corrupt_image", "Incomplete independently decoded original codes")
                    actual = source.astype("<u2")
                    actual *= 257
                    actual = actual.reshape(row["height"], row["width"], 4)
                else:
                    source = row["rgba"]
                    if source.dtype.str != "<u2" or source.size != count:
                        fail("corrupt_image", "Actual unsigned sixteen-bit codes unavailable")
                    actual = np.ascontiguousarray(source).copy()
                output.retain({**row, "rgba": actual, "bitDepth": 16,
                    "decodedSourceBitDepth": depth, "sampleFormat": "rgba16-expanded",
                    "rgbaSha256": sha256(memoryview(actual).cast("B")).hexdigest()})
        return output
    except BaseException:
        output.close()
        raise

def archive_directory_extent(raw, budget, *, maximum_members, maximum_expanded):
    """Admit actual central metadata before ZipFile allocates ZipInfo objects."""
    if len(raw) < 22:
        fail("corrupt_archive", "Independent ZIP has no complete end record")
    at = len(raw) - 22
    floor = max(0, at - 65535)
    while at >= floor:
        budget.charge(work=1)
        if raw[at:at + 4] == b"PK\x05\x06" and at + 22 + struct.unpack_from("<H", raw, at + 20)[0] == len(raw):
            break
        at -= 1
    if at < floor:
        fail("corrupt_archive", "Independent ZIP terminal comment/record extent")
    _, disk, central_disk, local_count, count, size, offset, _ = struct.unpack_from("<4s4H2IH", raw, at)
    terminal = at
    if disk or central_disk or local_count != count:
        fail("unsupported_reader", "Independent ZIP reader requires one actual disk")
    if count == 65535 or size == 0xFFFFFFFF or offset == 0xFFFFFFFF:
        locator = at - 20
        if locator < 0 or raw[locator:locator + 4] != b"PK\x06\x07":
            fail("corrupt_archive", "Independent ZIP64 has no actual locator")
        _, start_disk, zip64, disks = struct.unpack_from("<4sIQI", raw, locator)
        if start_disk or disks != 1 or zip64 + 56 > locator or raw[zip64:zip64 + 4] != b"PK\x06\x06":
            fail("corrupt_archive", "Independent ZIP64 terminal location")
        record_size, _, _, disk, central_disk, local_count, count, size, offset = struct.unpack_from("<Q2H2I4Q", raw, zip64 + 4)
        if record_size < 44 or zip64 + 12 + record_size != locator or disk or central_disk or local_count != count:
            fail("corrupt_archive", "Independent ZIP64 terminal bounds/counts")
        terminal = zip64
    if not 0 <= count <= maximum_members or offset + size != terminal or offset > len(raw):
        fail("resource_exhausted", "Independent ZIP central directory exceeds its exact frozen extent")
    cursor, expanded = offset, 0
    for _ in range(count):
        budget.charge(work=1)
        if cursor + 46 > terminal or raw[cursor:cursor + 4] != b"PK\x01\x02":
            fail("corrupt_archive", "Independent ZIP central entry is truncated")
        flags = struct.unpack_from("<H", raw, cursor + 8)[0]
        unpacked = struct.unpack_from("<I", raw, cursor + 24)[0]
        name, extra, comment, disk = struct.unpack_from("<4H", raw, cursor + 28)
        end = cursor + 46 + name + extra + comment
        if end > terminal or not name or disk not in (0, 65535) or flags & 1 or b"\0" in raw[cursor + 46:cursor + 46 + name]:
            fail("corrupt_archive", "Independent ZIP entry names, disks, flags or extents are invalid")
        if unpacked == 0xFFFFFFFF:
            extra_at, extra_end, found = cursor + 46 + name, cursor + 46 + name + extra, False
            while extra_at < extra_end:
                if extra_at + 4 > extra_end:
                    fail("corrupt_archive", "Independent ZIP64 extra prefix")
                kind, length = struct.unpack_from("<HH", raw, extra_at)
                extra_at += 4
                if extra_at + length > extra_end:
                    fail("corrupt_archive", "Independent ZIP64 extra extent")
                if kind == 1:
                    if found or length < 8:
                        fail("corrupt_archive", "Independent ZIP64 expanded extent is ambiguous")
                    unpacked, found = struct.unpack_from("<Q", raw, extra_at)[0], True
                extra_at += length
            if not found:
                fail("corrupt_archive", "Independent ZIP64 expanded extent is absent")
        expanded += unpacked
        if expanded > maximum_expanded:
            fail("resource_exhausted", "Independent ZIP expansion exceeds its frozen byte grant")
        budget.charge(work=end - cursor)
        cursor = end
    if cursor != terminal:
        fail("corrupt_archive", "Independent ZIP has unaccounted central metadata")
    return count, size * 24 + count * 4096 + len(raw) + 65536


class IndependentArchive(zipfile.ZipFile):
    def __init__(self, raw, budget, retained):
        self._observation_budget, self._observation_retained = budget, retained
        try:
            super().__init__(io.BytesIO(raw))
        except BaseException:
            self.close()
            raise

    def close(self):
        try:
            if hasattr(self, "fp"):
                super().close()
        finally:
            retained = getattr(self, "_observation_retained", 0)
            if retained:
                self._observation_retained = 0
                self._observation_budget.release(retained)


def safe_archive(raw, budget, *, maximum_members, maximum_expanded):
    count, retained = archive_directory_extent(raw, budget, maximum_members=maximum_members, maximum_expanded=maximum_expanded)
    budget.charge(reserve=retained)
    archive = IndependentArchive(raw, budget, retained)
    try:
        rows = archive.infolist()
        if len(rows) != count or len(rows) > maximum_members or sum(row.file_size for row in rows) > maximum_expanded:
            fail("resource_exhausted", "Independent archive extent exceeds its frozen grant")
        names = set()
        for row in rows:
            budget.charge(work=1)
            path = PurePosixPath(row.filename)
            if row.filename in names or not path.parts or path.is_absolute() or ".." in path.parts or "\\" in row.filename or row.flag_bits & 1 or "\0" in row.filename:
                fail("corrupt_archive", "Independent archive has ambiguous, external or encrypted members")
            names.add(row.filename)
        return archive
    except BaseException:
        archive.close()
        raise


@contextmanager
def archive_member(archive, name, budget):
    info = archive.getinfo(name)
    if info.is_dir():
        fail("corrupt_archive", "An actual media member cannot be a directory")
    budget.charge(work=info.file_size)
    with reserved(budget, info.file_size * 2 + 65536):
        raw = archive.read(name)
        if len(raw) != info.file_size:
            fail("corrupt_archive", "Member did not decode to its declared actual length")
        yield raw


def decode_ugoira(raw, budget, *, maximum_frames, maximum_pixels, projector=None):
    output = DecodedFrames(budget, projector)
    try:
        with safe_archive(raw, budget, maximum_members=maximum_frames + 1, maximum_expanded=budget.max_bytes - budget.reservations) as archive:
            if "animation.json" not in archive.namelist():
                fail("incomplete_animation", "Ugoira has no actual timing manifest")
            with archive_member(archive, "animation.json", budget) as manifest:
                schedule = strict_json(manifest, budget)["frames"]
            if not isinstance(schedule, list) or not 0 < len(schedule) <= maximum_frames:
                fail("incomplete_animation", "Ugoira frame schedule is empty or outside its bound")
            names, total_pixels = set(), 0
            for row in schedule:
                name, delay = row["file"], row["delay"]
                if name in names or type(delay) is not int or delay <= 0 or name == "animation.json":
                    fail("invalid_clock", "Ugoira requires unique actual frames and exact positive milliseconds")
                names.add(name)
                with archive_member(archive, name, budget) as data, decode_images(data, budget, maximum_frames=1, maximum_pixels=maximum_pixels - total_pixels) as decoded:
                    frame = decoded[0]
                    total_pixels += frame["width"] * frame["height"]
                    frame["duration"] = [delay, 1000]
                    output.retain(frame)
                    frame = None
            if set(archive.namelist()) != names | {"animation.json"}:
                fail("incomplete_animation", "Ugoira carries unaccounted frame members")
        return output
    except BaseException:
        output.close()
        raise


def decode_video(raw, budget, *, maximum_frames, maximum_pixels, projector=None):
    """Independently decode actual video frames and retain the container clock.

    Timestamps come from the decoder/container. Missing duration metadata is
    never replaced by a guessed frame rate; the unobserved timing fails its
    exact acceptance condition until a suitable independent reader is used.
    """
    try:
        import av
    except ImportError as error:
        raise OwnedFault("unavailable_independent_reader", "PyAV/libav is required for independent conventional video decoding") from error
    output = DecodedFrames(budget, projector)
    try:
        with av.open(io.BytesIO(raw), mode="r") as container:
            video = list(container.streams.video)
            if len(video) != 1:
                fail("incomplete_video", "This video observation needs exactly one actual selected video stream")
            stream = video[0]
            if stream.codec_context.width * stream.codec_context.height > maximum_pixels:
                fail("resource_exhausted", "Independent video canvas exceeds its frozen profile")
            total_pixels = 0
            for frame in container.decode(stream):
                pixels = frame.width * frame.height
                if pixels <= 0 or len(output) >= maximum_frames or total_pixels + pixels > maximum_pixels:
                    fail("resource_exhausted", "Actual decoded video extent exceeds its frozen frame/pixel grant")
                if frame.pts is None or frame.time_base is None:
                    fail("unobserved_clock", "Independent video frame has no actual presentation clock")
                timestamp = Fraction(frame.pts) * Fraction(frame.time_base)
                if output and timestamp <= rational(output[-1]["timestamp"]):
                    fail("invalid_clock", "Actual decoded presentation times are not strictly increasing")
                budget.charge(work=pixels * 32)
                with reserved(budget, pixels * 16):
                    actual = frame.to_ndarray(format="rgba").tobytes()
                    if len(actual) != pixels * 4:
                        fail("corrupt_video", "Independent video decode changed its actual canvas")
                    row = {"width": frame.width, "height": frame.height, "rgba": actual, "rgbaSha256": sha256(actual).hexdigest(),
                           "timestamp": [timestamp.numerator, timestamp.denominator]}
                    duration = getattr(frame, "duration", None)
                    if duration is not None and duration > 0:
                        duration = Fraction(duration) * Fraction(frame.time_base)
                        row["duration"] = [duration.numerator, duration.denominator]
                    output.retain(row)
                total_pixels += pixels
            if not output:
                fail("incomplete_video", "Independent reader found no actual decoded frames")
            for left, right in zip(output, output[1:]):
                duration = rational(right["timestamp"]) - rational(left["timestamp"])
                if "duration" in left and rational(left["duration"]) != duration:
                    fail("invalid_clock", "Actual frame duration disagrees with the next presentation time")
                left["duration"] = [duration.numerator, duration.denominator]
            if "duration" not in output[-1]:
                if stream.duration is None or stream.time_base is None:
                    fail("unobserved_clock", "Independent video reader cannot establish the last frame duration")
                end = Fraction((stream.start_time or 0) + stream.duration) * Fraction(stream.time_base)
                duration = end - rational(output[-1]["timestamp"])
                if duration <= 0:
                    fail("invalid_clock", "Actual stream endpoint does not follow its last frame")
                output[-1]["duration"] = [duration.numerator, duration.denominator]
        return output
    except BaseException:
        output.close()
        raise


def protected_pixels(before, after, editable_mask, budget):
    """Compare every independently decoded protected sample without precision loss."""
    if before["width"] != after["width"] or before["height"] != after["height"] or len(editable_mask) != before["width"] * before["height"]:
        return {"verdict": "false", "reason": "actual_canvas_or_mask_extent_changed"}
    depth = before.get("bitDepth", 8)
    if depth not in (8, 16) or after.get("bitDepth", 8) != depth:
        return {"verdict": "unknown", "reason": "independent_sample_domains_differ"}
    if depth == 16 or "colorAuthority" in before or "colorAuthority" in after:
        if before.get("colorAuthority") is None or after.get("colorAuthority") is None:
            return {"verdict": "unknown", "reason": "independent_color_authority_missing"}
        if before["colorAuthority"] != after["colorAuthority"]:
            return {"verdict": "false", "reason": "actual_color_authority_changed"}
    if depth == 16:
        if any(getattr(row["rgba"], "dtype", None) is None or row["rgba"].dtype.str != "<u2"
               for row in (before, after)):
            return {"verdict": "unknown", "reason": "actual_unsigned_16bit_samples_unavailable"}
    stride = depth // 8 * 4
    left, right = memoryview(before["rgba"]).cast("B"), memoryview(after["rgba"]).cast("B")
    if len(left) != len(editable_mask) * stride or len(right) != len(left):
        return {"verdict": "unknown", "reason": "complete_actual_decoded_sample_extent_unavailable"}
    changed = 0
    protected = 0
    for start in range(0, len(editable_mask), 65536):
        budget.charge(work=min(65536, len(editable_mask) - start) * stride)
        for index in range(start, min(start + 65536, len(editable_mask))):
            if editable_mask[index] not in (0, 1):
                fail("invalid_observation", "Independent protected mask must contain exact binary selections")
            if not editable_mask[index]:
                protected += 1
                if left[index * stride:(index + 1) * stride] != right[index * stride:(index + 1) * stride]:
                    changed += 1
    if protected == 0:
        return {"verdict": "unknown", "reason": "no_independently_protected_samples", "protectedPixels": 0}
    return {"verdict": "false" if changed else "true", "protectedPixels": protected, "changedProtectedPixels": changed,
            "bitDepth": depth, "source": "actual independently decoded RGBA"}


def decode_audio(raw, budget, *, maximum_frames, maximum_channels, containers=None, subtype=None):
    try:
        import soundfile
        import numpy as np
    except ImportError as error:
        raise OwnedFault("unavailable_independent_reader", "The independent libsndfile/NumPy audio reader is unavailable") from error
    with soundfile.SoundFile(io.BytesIO(raw)) as source:
        if ((containers is not None and source.format not in containers)
                or (subtype is not None and source.subtype != subtype)):
            fail("corrupt_audio", "Independent audio container or sample profile differs from its grant")
        if not 0 < source.frames <= maximum_frames or not 0 < source.channels <= maximum_channels or source.samplerate <= 0:
            fail("resource_exhausted", "Independent audio extent exceeds its actual frozen grant")
        frames, rate, channels = source.frames, source.samplerate, source.channels
        with reserved(budget, frames * channels * 16):
            audio = source.read(frames, dtype="float64", always_2d=True)
            budget.charge(work=frames * channels * 8)
            if audio.shape != (frames, channels) or not np.isfinite(audio).all() or source.read(1).size:
                fail("corrupt_audio", "Independent reader found nonfinite, truncated or excess audio")
            return DecodedAudio(budget, frames=frames, sampleRate=rate, channels=channels, duration=[frames, rate],
                    samplePeak=float(np.max(np.abs(audio), initial=0)), audio=audio)


def frozen_true_peak(audio, phases, budget):
    """Apply the independent frozen reconstruction filters, retaining scope.

    The filter coefficients and their calibration belong to the independently
    frozen instrument. This routine makes no unstated continuous-time bound.
    """
    import numpy as np
    values = audio["audio"]
    if not phases or any(not row or any(not math.isfinite(float(value)) for value in row) for row in phases):
        fail("unavailable_instrument", "True-peak reconstruction requires actual frozen finite filter coefficients")
    peak = float(np.max(np.abs(values), initial=0))
    for phase in phases:
        for channel in range(values.shape[1]):
            budget.charge(work=len(values) * len(phase) * 2)
            with reserved(budget, (len(values) + len(phase) - 1) * 16):
                signal = np.convolve(values[:, channel], np.asarray(phase, dtype=np.float64), mode="full")
                if not np.isfinite(signal).all():
                    fail("invalid_numeric", "Independent peak reconstruction overflowed")
                peak = max(peak, float(np.max(np.abs(signal), initial=0)))
    return {"peak": peak, "filterDigest": digest(phases), "scope": "actual frozen polyphase reconstruction; calibration is a separate required witness"}


def decode_document(raw, media_type, budget, *, maximum_decoded_bytes=None):
    maximum = budget.max_bytes - budget.reservations if maximum_decoded_bytes is None else maximum_decoded_bytes
    if type(maximum) is not int or maximum <= 0:
        fail("invalid_observation", "Independent document needs a positive decoded byte grant")
    if media_type in ("text/plain", "text/markdown"):
        if len(raw) > maximum:
            fail("resource_exhausted", "Independent Unicode text exceeds its exact byte grant")
        budget.charge(work=len(raw))
        return {"text": raw.decode("utf-8"), "format": media_type}
    if media_type != "application/vnd.openxmlformats-officedocument.wordprocessingml.document":
        fail("unsupported_reader", "Document independent reader does not claim the requested format")
    with safe_archive(raw, budget, maximum_members=4096, maximum_expanded=maximum) as archive:
        if not {"[Content_Types].xml", "word/document.xml", "_rels/.rels"} <= set(archive.namelist()):
            fail("corrupt_document", "Authored DOCX package is incomplete")
        size = archive.getinfo("word/document.xml").file_size
        with reserved(budget, size * 96 + 65536), archive_member(archive, "word/document.xml", budget) as xml:
            budget.charge(work=len(xml))
            paragraphs, current, stack = [], [], []
            namespace = "http://schemas.openxmlformats.org/wordprocessingml/2006/main}"
            text_bytes, in_paragraph = 0, False
            parser = expat.ParserCreate(namespace_separator="}")
            def forbid(*_):
                fail("corrupt_document", "Independent document rejects every DTD/entity declaration and external resolution")
            def append(text):
                nonlocal text_bytes
                count = len(text.encode("utf-8"))
                budget.charge(work=count)
                if text_bytes + count > maximum:
                    fail("resource_exhausted", "Independent document exceeds its frozen text grant")
                text_bytes += count
                current.append(text)
            def start(name, attributes):
                nonlocal in_paragraph
                budget.charge(work=len(attributes) + 1)
                if len(stack) >= 128:
                    fail("resource_exhausted", "Independent document XML nesting")
                stack.append(name)
                if name == namespace + "p":
                    if in_paragraph:
                        fail("corrupt_document", "Independent document contains nested paragraphs")
                    in_paragraph = True
                elif in_paragraph and name in (namespace + "tab", namespace + "br", namespace + "cr"):
                    append("\t" if name == namespace + "tab" else "\n")
            def end(name):
                nonlocal in_paragraph, text_bytes
                budget.charge(work=1)
                if name == namespace + "p":
                    if paragraphs:
                        text_bytes += 1
                        if text_bytes > maximum:
                            fail("resource_exhausted", "Independent document paragraph boundaries exceed the text grant")
                    paragraphs.append("".join(current))
                    current.clear()
                    in_paragraph = False
                stack.pop()
            def characters(text):
                if in_paragraph and stack and stack[-1] == namespace + "t":
                    append(text)
            parser.StartDoctypeDeclHandler = forbid
            parser.EntityDeclHandler = forbid
            parser.ExternalEntityRefHandler = forbid
            parser.StartElementHandler, parser.EndElementHandler, parser.CharacterDataHandler = start, end, characters
            try:
                for offset in range(0, len(xml), 65536):
                    budget.charge(work=1)
                    parser.Parse(xml[offset:offset + 65536], False)
                parser.Parse(b"", True)
            except expat.ExpatError as error:
                raise OwnedFault("corrupt_document", "Independent document XML is not well formed") from error
            text = "\n".join(paragraphs)
            return {"text": text, "paragraphs": paragraphs, "format": "docx", "source": "actual package XML"}


class NativeIndependentInstrument:
    """Call the actual frozen evaluator through its declared native contract."""
    def __init__(self, context, contract, *, owner, revision, request_role, result_role, metric, candidates, review_source=None):
        matches = [offer for offer in context.offers if offer.owner == owner and offer.revision == revision and offer.contract == contract]
        if len(matches) != 1 or owner in {pin[0] for pin in candidates} or revision in {pin[1] for pin in candidates}:
            fail("circular_evaluation", "Instrument must be an exact independently owned and pinned native offer")
        if matches[0].effects or request_role not in matches[0].input_roles or result_role not in matches[0].output_roles:
            fail("incompatible_instrument", "Independent instrument input/output roles or effects do not match its actual contract")
        self.context, self.contract, self.owner, self.revision = context, contract, owner, revision
        self.request_role, self.result_role, self.metric = request_role, result_role, metric
        self.offer = matches[0]
        if review_source is not None:
            from .quality_review import ProtectedReviewSource
            if not isinstance(review_source, ProtectedReviewSource):
                fail("invalid_instrument", "Owner review requires the protected actual evidence reader")
        self.review_source = review_source
        if set(self.offer.input_roles) != {request_role}:
            fail("incompatible_instrument", "This independent measurement contract must declare its complete observation request role")

    @classmethod
    def from_native_file(cls, context, profile, *, metric, candidates, review_source=None):
        """Resolve an actual signed instrument exported by an existing file.

        The E09 materializer records this catalog alongside the actual native
        program and its declared contract. The catalog does not grant a call:
        the exact owner/revision/mechanism must also be an admitted native offer.
        """
        if profile not in context.handles or not context.is_pinned(profile.namespace, profile.revision):
            fail("stale_receipt", "Independent instrument discovery needs an exact admitted profile handle")
        observed = context.query(profile, {"operation": "get", "kind": "objects"})
        records = observed.get("records")
        if not isinstance(records, list) or len(records) != 1 or records[0].get("id") != profile.object_id or records[0].get("type") != "asterion:profile":
            fail("invalid_instrument", "Independent measurement discovery did not read the actual profile")
        entry = records[0].get("payload", {}).get("data", {}).get("independentMeasurementOperations", {}).get(metric)
        if not isinstance(entry, dict):
            fail("unavailable_instrument", "This file does not own the requested concrete independent measurement")
        matches = [offer for offer in context.offers if offer.owner == profile.namespace and offer.revision == profile.revision
            and offer.mechanism == entry.get("mechanism") and offer.contract == entry.get("contract")]
        if len(matches) != 1:
            fail("unavailable_instrument", "The signed independent catalog has no exact callable native offer")
        return cls(context, matches[0].contract, owner=profile.namespace, revision=profile.revision,
            request_role=entry["requestRole"], result_role=entry["resultRole"], metric=metric, candidates=candidates, review_source=review_source)

    def measure(self, task, baseline, candidate, budget):
        if "independent_evaluation" not in self.context.grants:
            fail("permission_denied", "Independent native observation requires the separately authorized evaluation phase")
        if task.get("independent_group") is None or task.get("evidence") is None:
            fail("evidence_leakage", "A frozen observation requires its actual source group and evidence identity")
        from .native_backend import native_value
        prior_reservation = budget.reservations
        try:
            payload = native_value({"task": task["identity"], "evidence": task["evidence"], "independent_group": task["independent_group"],
                       "stratum": task.get("stratum"), "metric": self.metric, "request": task["request"], "truth": task["truth"],
                       "baseline": baseline, "candidate": candidate}, budget=budget)
            if self.review_source is not None:
                from .quality_review import artifact_bindings
                for side, actual in (("baseline", baseline), ("candidate", candidate)):
                    if actual is not None:
                        payload[side]["reviewArtifacts"] = native_value(artifact_bindings(actual), budget=budget)
                        payload[side]["protectedOwnerReview"] = self.review_source.read(task, side, budget)
            extent = len(canonical(payload))
            scoped = replace(self.context, budget=budget, receipts=[])
            with reserved(budget, extent * 8):
                result = scoped.invoke_offer(self.offer, {self.request_role: payload})[self.result_role]
                input_digest = digest(payload)
            if not isinstance(result, dict) or len(scoped.receipts) != 1 or not scoped.receipts[0].get("receipt"):
                fail("invalid_verifier", "Independent measurement has no actual native invocation receipt")
            if result.get("instrumentRevision", self.revision) != self.revision:
                fail("invalid_verifier", "Measurement claims a different instrument from its actual pinned invocation")
            # The observer supplies these fields from the actual mediated call;
            # a candidate/result body cannot invent its own execution evidence.
            result = {**result, "receipt": scoped.receipts[-1]["receipt"], "inputDigest": input_digest,
                      "instrumentOwner": self.owner, "instrumentRevision": self.revision}
            if len(canonical(result)) > task.get("maximumObservationBytes", 1 << 20):
                fail("resource_exhausted", "Independent measurement record exceeds its frozen observation bound")
        finally:
            budget.release(budget.reservations - prior_reservation)
        if result.get("evidence") != task["evidence"] or result.get("independent_group") != task["independent_group"] or result.get("instrumentRevision") != self.revision:
            fail("invalid_verifier", "Independent observation is not bound to its actual evidence, grouping and frozen instrument")
        if result.get("source_role") == "candidate_generated_truth":
            fail("circular_evaluation", "Candidate output cannot establish its own truth")
        if "verdict" in result and result["verdict"] not in ("true", "false", "unknown"):
            fail("invalid_verifier", "An exact observation must retain unknown separately from true")
        for name in ("baseline_loss", "candidate_loss"):
            if name in result and (type(result[name]) not in (int, float) or not math.isfinite(float(result[name]))):
                fail("invalid_verifier", "An empirical instrument returned a nonfinite actual loss")
        if result.get("kind") == "empirical" and not {"baseline_loss", "candidate_loss"} <= result.keys():
            fail("unavailable_observation", "Paired empirical acceptance requires both actual losses under the independent release policy")
        return result


def validate_frozen_strata(tasks, allocated, declared):
    """Match the independent allocation of applicable gate/profile/stratum cells.

    Applicability is not inferred from completed tasks. G11 construction
    modes are distinct even when their profile and stratum names coincide.
    """
    def normalize(rows):
        if not isinstance(rows, (list, tuple)) or not rows:
            fail("incomplete_validation", "An independent applicable stratum allocation is required")
        result = {}
        for row in rows:
            if not isinstance(row, dict) or set(row) not in (
                    {"gate", "profile", "stratum", "observables"},
                    {"gate", "profile", "stratum", "observables", "constructionMode"}):
                fail("invalid_validation", "Invalid frozen gate stratum allocation")
            gate, profile, stratum = row["gate"], row["profile"], row["stratum"]
            mode = row.get("constructionMode")
            if (not all(isinstance(value, str) and value for value in (gate, profile, stratum))
                    or gate not in GATES or profile not in PROFILES
                    or mode is not None and (gate != "G11" or mode not in ("original", "reconstruction"))):
                fail("invalid_validation", "Frozen gate stratum is outside the controlling scope")
            names = row["observables"]
            if (not isinstance(names, (list, tuple)) or not names
                    or not all(isinstance(name, str) for name in names)
                    or len(set(names)) != len(names) or not set(names) <= GATE_OBSERVABLES[gate]):
                fail("invalid_validation", "Frozen stratum contains unknown or repeated observations")
            key = (gate, profile, stratum, mode)
            if key in result:
                fail("invalid_validation", "Frozen gate stratum repeats its independent scope")
            result[key] = frozenset(names)
        return result

    required = normalize(allocated)
    if normalize(declared) != required:
        fail("evidence_leakage", "Release plan changed the independently allocated applicable strata")
    observed = {key: set() for key in required}
    for task in tasks:
        key = (task["gate"], task["profile"], task["stratum"], task.get("constructionMode"))
        if key not in required or not set(task["observables"]) <= required[key]:
            fail("incompatible_validation", "Frozen trial escapes its allocated stratum", task=task["identity"])
        observed[key].update(task["observables"])
    missing = [{"gate": key[0], "profile": key[1], "stratum": key[2],
                "constructionMode": key[3], "observables": sorted(names - observed[key])}
               for key, names in required.items() if names - observed[key]]
    if missing:
        fail("incomplete_validation", "Frozen release allocation omits applicable per-stratum observations", missing=missing)
    return required


def validate_observation_binding(actual, task, binding):
    """Validate recovered and live observations against the same frozen scope."""
    if not isinstance(actual, dict) or not actual.get("receipt"):
        return "actual_independent_observation_missing"
    fingerprint = actual.get("inputDigest")
    if (not isinstance(fingerprint, str) or len(fingerprint) != 64
            or any(ch not in "0123456789abcdef" for ch in fingerprint)):
        return "actual_independent_input_digest_invalid"
    if (actual.get("instrumentOwner") != binding["owner"]
            or actual.get("instrumentRevision") != binding["revision"]
            or actual.get("metric") != binding["identity"]
            or actual.get("kind") != binding["kind"]):
        return "actual_instrument_does_not_match_frozen_binding"
    if (actual.get("evidence") != task["evidence"]
            or actual.get("independent_group") != task["independent_group"]
            or actual.get("source_role") == "candidate_generated_truth"):
        return "actual_independent_evidence_scope_changed"
    if actual.get("stratum") != task["stratum"]:
        return "actual_independent_stratum_changed"
    if actual["kind"] == "exact":
        if actual.get("verdict") not in ("true", "false", "unknown"):
            return "invalid_exact_verdict"
    elif actual["kind"] == "empirical":
        for name in ("baseline_loss", "candidate_loss"):
            value = actual.get(name)
            if type(value) not in (int, float):
                return "actual_independent_loss_invalid"
            try:
                if not math.isfinite(float(value)):
                    return "actual_independent_loss_invalid"
            except OverflowError:
                return "actual_independent_loss_invalid"
    else:
        return "unclassified_independent_observation"
    return None


class CompleteProductPlan:
    """Freeze scope before acquisition feedback can influence held-out trials."""
    def __init__(self, plan, *, annex_clauses, applicable_strata=None):
        from .checkpoint19_worked_fixtures import REQUIRED_OBSERVATIONS, numerical_references
        self.plan = json.loads(canonical(plan))
        plan = self.plan
        if plan.get("schema") != "asterion.full-product-validation/1" or plan.get("specificationSha256") != SPECIFICATION_SHA256:
            fail("incompatible_validation", "Full-product acceptance must bind the controlling checkpoint")
        if set(plan.get("profiles", ())) != PROFILES or set(plan.get("gates", ())) != GATES or set(plan.get("fixtures", ())) != FIXTURES:
            fail("incomplete_validation", "The frozen release plan must cover all sixteen derivatives, seventeen gates and twenty-nine fixtures")
        if not annex_clauses or set(plan.get("annexClauses", ())) != set(annex_clauses):
            fail("incomplete_validation", "Every binding Annex A clause needs its actual independent observation path")
        tasks = plan.get("tasks", ())
        ids, seen_profiles, seen_fixtures, seen_annex = set(), set(), set(), set()
        coverage = {gate: set() for gate in GATES}
        worked_coverage={fixture:set() for fixture in FIXTURES}
        equations={fixture:{fixture+"/"+name for name in numerical_references(fixture)} for fixture in FIXTURES}
        equation_coverage={fixture:set() for fixture in FIXTURES}
        originals, reconstructions = set(), set()
        for task in tasks:
            identity = task["identity"]
            if not isinstance(identity, str) or not identity or identity in ids or task["profile"] not in PROFILES or task["gate"] not in GATES:
                fail("invalid_validation", "Frozen tasks repeat or refer to an unregistered derivative/gate")
            observables = task.get("observables")
            if not isinstance(observables, list) or not observables or len(set(observables)) != len(observables) or not set(observables) <= GATE_OBSERVABLES[task["gate"]]:
                fail("invalid_validation", "Frozen trial observations must be exact dimensions of its actual gate", task=identity)
            instruments = task.get("instruments")
            worked_equations=task.get("workedEquations",[])
            fixtures=task.get("fixtures",[])
            if not isinstance(fixtures,list) or len(set(fixtures))!=len(fixtures) or not set(fixtures)<=FIXTURES:
                fail("invalid_validation","A native trial's worked traces must belong to the controlling fixture set",task=identity)
            allowed_equations=set().union(*(equations[fixture] for fixture in fixtures))
            if not isinstance(worked_equations,list) or len(set(worked_equations))!=len(worked_equations) or not set(worked_equations)<=allowed_equations:
                fail("invalid_validation","Worked arithmetic must select exact equations of this trial's declared traces",task=identity)
            if not isinstance(instruments, dict) or set(instruments) != set(observables)|set(worked_equations):
                fail("incomplete_validation", "Each frozen observable and worked equation must select its actual independent instrument", task=identity)
            for binding in instruments.values():
                if not isinstance(binding, dict) or set(binding) != {"identity", "owner", "revision", "kind"} or binding["kind"] not in ("exact", "empirical"):
                    fail("invalid_validation", "Independent instrument binding needs its exact owner/revision/kind")
                if not all(isinstance(binding[key], str) and binding[key] for key in ("identity", "owner", "revision")) or len(binding["revision"]) != 64 or any(c not in "0123456789abcdef" for c in binding["revision"]):
                    fail("invalid_validation", "Independent instrument revision is not an immutable actual pin")
            for equation in worked_equations:
                if instruments[equation]["identity"]!=equation or instruments[equation]["kind"]!="exact":
                    fail("invalid_validation","A worked equation must bind its actual named independent exact instrument",task=identity,equation=equation)
                equation_coverage[equation.split("/",1)[0]].add(equation)
            worked_observations=task.get("workedObservations",{})
            if not isinstance(worked_observations,dict) or not set(worked_observations)<=set(fixtures):
                fail("invalid_validation","Worked behavioral observations must belong to this trial's declared traces",task=identity)
            for fixture,mapping in worked_observations.items():
                if not isinstance(mapping,dict) or not mapping or not set(mapping)<=set(REQUIRED_OBSERVATIONS[fixture]) or any(name not in observables for name in mapping.values()):
                    fail("incomplete_validation","A worked behavior must select an actual independently measured gate observable",task=identity,fixture=fixture)
                worked_coverage[fixture].update(mapping)
            from .d16_original_publication import validate_original_allocation
            validate_original_allocation(task)
            from .worked_technical_trials import validate_allocation as validate_voice_writing
            validate_voice_writing(task)
            for name in ("requestDigest", "truthDigest"):
                value = task.get(name)
                if not isinstance(value, str) or len(value) != 64 or any(c not in "0123456789abcdef" for c in value):
                    fail("incomplete_validation", "Frozen trials must bind the full sealed request and independent truth", task=identity, field=name)
            ids.add(identity)
            seen_profiles.add(task["profile"])
            seen_fixtures.update(task.get("fixtures", ()))
            seen_annex.update(task.get("annexClauses", ()))
            coverage[task["gate"]].update(task["observables"])
            if not task.get("independent_group") or not task.get("evidence") or not task.get("instruments") or not task.get("stratum"):
                fail("incomplete_validation", "Each actual task needs independent source, stratum, instrument and observation bindings", task=identity)

            if task["gate"] == "G11":
                from .g11_created_trials import TRACKS
                named = set(observables) & set(TRACKS.values())
                mode = task.get("constructionMode")
                if named and named != {TRACKS.get(mode) if isinstance(mode,str) else None}:
                    fail("invalid_validation", "G11 track observable is outside its independently frozen construction mode", task=identity)
                if named == {TRACKS["original"]}:
                    originals.add(task["profile"])
                elif named == {TRACKS["reconstruction"]}:
                    reconstructions.add(task["profile"])
        if seen_profiles != PROFILES or seen_fixtures != FIXTURES or seen_annex != set(annex_clauses):
            fail("incomplete_validation", "Declared release scope contains requirements with no actual task")
        missing = {gate: sorted(required - coverage[gate]) for gate, required in GATE_OBSERVABLES.items() if required - coverage[gate]}
        if missing or originals != PROFILES or reconstructions != PROFILES:
            fail("incomplete_validation", "Frozen tasks omit complete-product observations or one of E09's two all-sixteen tracks", missing=missing)
        missing_worked={fixture:{"observations":sorted(set(REQUIRED_OBSERVATIONS[fixture])-worked_coverage[fixture]),
            "equations":sorted(equations[fixture]-equation_coverage[fixture])} for fixture in FIXTURES
            if set(REQUIRED_OBSERVATIONS[fixture])-worked_coverage[fixture] or equations[fixture]-equation_coverage[fixture]}
        if missing_worked:
            fail("incomplete_validation","Fixture IDs alone do not provide the complete worked native scenarios and independent equations",missing=missing_worked)
        from .d21_portable_trials import validate_d21_plan
        validate_d21_plan(tasks)
        from .d26_visual_omission import validate_d26_plan
        validate_d26_plan(tasks)
        from .d26_domain_omission import validate_companions, validate_domains
        validate_domains(tasks)
        validate_companions(tasks)
        validate_frozen_strata(tasks, applicable_strata, plan.get("stratumScope"))
        from .wp08_g17_allocation import validate_g17_plan_tasks
        validate_g17_plan_tasks(tasks, annex_clauses=annex_clauses)
        self.identity = digest(self.plan)

    def reconcile_observations(self, rows):
        from .checkpoint19_worked_fixtures import require_complete_worked_observations
        expected = {task["identity"]: task for task in self.plan["tasks"]}
        seen, failures, empirical_pending = set(), [], []
        worked={fixture:{} for fixture in FIXTURES}
        allocations={fixture:{} for fixture in FIXTURES}
        for row in rows:
            identity = row.get("task")
            if identity not in expected or identity in seen:
                fail("invalid_evaluation", "Actual release observations repeat or escape the frozen task set")
            seen.add(identity)
            task = expected[identity]
            if row.get("independent_group") != task["independent_group"] or row.get("evidence") != task["evidence"]:
                fail("evidence_leakage", "Observed result changed the frozen grouping or source")
            if any(row.get(field) != task[field] for field in ("gate", "profile", "stratum")):
                fail("evidence_leakage", "Observed result escaped the frozen gate, derivative or stratum", task=identity)
            observations = row.get("observations", {})
            if not isinstance(observations, dict) or not set(observations) <= set(task["instruments"]):
                fail("invalid_evaluation", "Observed result contains an unallocated instrument", task=identity)
            required_sides = {"candidate"}
            if any(binding["kind"] == "empirical" for binding in task["instruments"].values()):
                required_sides.add("baseline")
            output_digests, execution = row.get("actualOutputs"), row.get("executionEvidence")
            complete = (row.get("complete") is True and row.get("finalFailure") is False
                        and row.get("failure") is None
                        and isinstance(output_digests, dict) and isinstance(execution, dict)
                        and required_sides <= set(output_digests) == set(execution) <= {"candidate", "baseline"}
                        and all(isinstance(value, str) and len(value) == 64
                                and all(ch in "0123456789abcdef" for ch in value) for value in output_digests.values())
                        and all(isinstance(value, dict) and value for value in execution.values()))
            if not complete:
                failures.append({"task": identity, "reason": "actual_trial_incomplete_or_failed"})
            admissible = {}
            for observable in task["instruments"]:
                actual = observations.get(observable)
                binding = task["instruments"][observable]
                invalid = validate_observation_binding(actual, task, binding)
                if invalid is not None:
                    failures.append({"task": identity, "observable": observable, "reason": invalid})
                    continue
                if not complete:
                    continue
                admissible[observable] = actual
                if actual.get("kind") == "exact" and actual.get("verdict") != "true":
                    failures.append({"task": identity, "observable": observable, "reason": actual.get("verdict", "unknown")})
                elif actual.get("kind") == "empirical":
                    empirical_pending.append({"task": identity, "observable": observable, "observation": actual})
                elif actual.get("kind") != "exact":
                    failures.append({"task": identity, "observable": observable, "reason": "unclassified_independent_observation"})
            for fixture,mapping in task.get("workedObservations",{}).items():
                for obligation,observable in mapping.items():
                    actual=admissible.get(observable)
                    allocations[fixture].setdefault(obligation,[]).append({"task":identity,"observable":observable})
                    previous=worked[fixture].get(obligation)
                    # No later success can erase an allocated missing/rejected observation.
                    if obligation not in worked[fixture]:
                        worked[fixture][obligation]=actual
                    elif isinstance(previous,dict) and not (previous.get("kind")=="exact" and previous.get("verdict")!="true"):
                        if not isinstance(actual,dict) or actual.get("kind")=="exact" and actual.get("verdict")!="true":
                            worked[fixture][obligation]=actual
        failures.extend({"task": identity, "reason": "frozen_task_not_executed"} for identity in sorted(set(expected) - seen))
        worked_review={fixture:{**require_complete_worked_observations(fixture,observations),"allocations":allocations[fixture]}
            for fixture,observations in sorted(worked.items())}
        return {"plan": self.identity, "observedTasks": len(seen), "requiredTasks": len(expected),
                "exactComplete": not failures and all(review["exactComplete"] for review in worked_review.values()),"workedFixtures":worked_review,
                "failures": failures, "empiricalObservations": empirical_pending, "releaseAcceptance": "requires_native_independent_policy_admission_and_owner_review"}
