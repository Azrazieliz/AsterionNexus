"""Decode selected immutable native resources for owned domain mechanisms.

Generic format codecs expose original bytes and native construction state.
No source is acquired here and no learned media representation replaces the
original image, sound, editable spatial objects or authored document.
"""
from __future__ import annotations

from fractions import Fraction
from io import BytesIO
import json
import math
import struct

from .contracts import NativeHandle, OwnedFault


def handle_from_record(value, *, role):
    if isinstance(value, NativeHandle):
        return value
    required = ("namespace", "revision", "lease", "lease_epoch", "generation")
    if any(key not in value for key in required):
        raise OwnedFault("unavailable_resource", "Resource selection lacks its actual pinned native handle")
    return NativeHandle(value["namespace"], value["revision"], value.get("object", value.get("object_id")), role,
                        value.get("native_type", value.get("representation")), value["lease"],
                        value.get("units", "dimensionless"), value.get("frame"), value["lease_epoch"],
                        value["generation"], value.get("selector", ""))


def image_pixels(raw, *, maximum_pixels, maximum_frames=1):
    import numpy as np
    from PIL import Image, ImageSequence, ImageOps
    with Image.open(BytesIO(raw)) as image:
        count = getattr(image, "n_frames", 1)
        if image.width * image.height * count > maximum_pixels or count > maximum_frames:
            raise OwnedFault("resource_exhausted", "Image decoded extent exceeds admitted resource profile")
        frames, durations = [], []
        orientation=image.getexif().get(274,1)
        if type(orientation) is not int or orientation not in range(1,9):
            raise OwnedFault("invalid_resource","Actual image presentation orientation is unsupported")
        for frame in ImageSequence.Iterator(image):
            frames.append(np.asarray(ImageOps.exif_transpose(frame).convert("RGBA")).copy())
            durations.append(Fraction(frame.info.get("duration", 0), 1000))
        return {"pixels": frames[0], "frames": frames, "durations": durations,
                "size": [frames[0].shape[1],frames[0].shape[0]],"source_size":[image.width,image.height],"icc_profile": image.info.get("icc_profile"),
                "mode": image.mode, "format": image.format, "orientation": orientation,"orientation_applied":True}


def audio_samples(raw, *, maximum_samples):
    import numpy as np
    import soundfile
    with soundfile.SoundFile(BytesIO(raw)) as source:
        if source.frames * source.channels > maximum_samples or source.samplerate <= 0:
            raise OwnedFault("resource_exhausted", "Decoded audio extent exceeds admitted resource profile")
        samples = source.read(dtype="float32", always_2d=True)
        if not np.isfinite(samples).all():
            raise OwnedFault("invalid_resource", "Native audio has nonfinite decoded samples")
        return {"samples": samples, "sample_rate": source.samplerate, "format": source.format,
                "subtype": source.subtype, "channels": source.channels}


def video_frames(raw, *, maximum_pixels, maximum_frames, budget=None, schedule=None,
                 maximum_metadata_bytes=1 << 20, maximum_encoded_frame_bytes=32 << 20):
    if raw.startswith(b"PK\x03\x04"):
        if budget is None:
            raise OwnedFault("permission_denied", "Ugoira preparation requires its actual host acquisition budget")
        return ugoira_frames(raw, schedule=schedule, maximum_pixels=maximum_pixels, maximum_frames=maximum_frames,
                             maximum_metadata_bytes=maximum_metadata_bytes,
                             maximum_encoded_frame_bytes=maximum_encoded_frame_bytes, budget=budget)
    if schedule is not None:
        raise OwnedFault("invalid_resource", "An external Ugoira schedule cannot override another codec's native clock")
    if raw.startswith((b"GIF87a", b"GIF89a")):
        decoded = image_pixels(raw, maximum_pixels=maximum_pixels, maximum_frames=maximum_frames)
        if decoded["format"] != "GIF":
            raise OwnedFault("invalid_resource", "GIF signature and decoded format differ")
        positions, elapsed = [], Fraction(0)
        for delay in decoded["durations"]:
            if delay < 0:
                raise OwnedFault("invalid_resource", "Negative actual GIF delay")
            positions.append(elapsed)
            elapsed += delay
        return {"frames": decoded["frames"], "durations": decoded["durations"], "positions": positions,
                "time_base": Fraction(1, 100), "codec": "gif-lzw", "zero_delay_policy": "source-preserved"}
    import av
    frames, durations, positions = [], [], []
    with av.open(BytesIO(raw), mode="r") as container:
        streams = container.streams.video
        if len(streams) != 1:
            raise OwnedFault("ambiguous_resource", "Select a specific native video stream")
        stream = streams[0]
        extent = 0
        for frame in container.decode(stream):
            extent += frame.width * frame.height
            if extent > maximum_pixels or len(frames) >= maximum_frames:
                raise OwnedFault("resource_exhausted", "Decoded video exceeds admitted resource profile")
            if frame.pts is None or frame.time_base is None:
                raise OwnedFault("invalid_resource", "Video frame lacks a native time position")
            position = Fraction(frame.pts) * Fraction(frame.time_base)
            if positions and position <= positions[-1]:
                raise OwnedFault("invalid_resource", "Decoded frame presentation positions are not increasing")
            positions.append(position)
            frames.append(frame.to_ndarray(format="rgba"))
            duration = getattr(frame, "duration", None)
            durations.append(Fraction(duration) * Fraction(frame.time_base) if duration else None)
        for index in range(len(durations) - 1):
            durations[index] = positions[index + 1] - positions[index]
        if not frames:
            raise OwnedFault("invalid_resource", "Video has no actual decodable frames")
        if durations[-1] is None:
            if stream.duration is None or stream.time_base is None:
                raise OwnedFault("unknown_extent", "Final video frame duration is unavailable")
            origin = Fraction(stream.start_time or 0) * Fraction(stream.time_base)
            durations[-1] = origin + Fraction(stream.duration) * Fraction(stream.time_base) - positions[-1]
        if any(duration is None or duration <= 0 for duration in durations):
            raise OwnedFault("invalid_resource", "Video time intervals are invalid")
        return {"frames": frames, "durations": durations, "positions": positions,
                "time_base": Fraction(stream.time_base), "codec": stream.codec_context.name}


def ugoira_frames(raw, *, schedule, maximum_pixels, maximum_frames, maximum_metadata_bytes,
                  maximum_encoded_frame_bytes, budget):
    """Actual frame members and exact millisecond schedule, including external
    Nexus timing evidence. Do not infer frame order from filenames or FPS.
    """
    import numpy as np
    import zipfile
    from PIL import Image, ImageOps
    from .conformance import safe_archive, archive_member, strict_json, reserved
    if any(type(value) is not int or value <= 0 for value in (maximum_pixels,maximum_frames,maximum_metadata_bytes,maximum_encoded_frame_bytes)):
        raise OwnedFault("invalid_resource", "Explicit positive Ugoira acquisition limits required")
    before = budget.reservations
    frames, positions, durations = [], [], []
    try:
        # The existing ZIP parser independently preflights the full central
        # directory, ZIP64 extents and actual member count before allocation.
        maximum_expanded = maximum_frames * maximum_encoded_frame_bytes + maximum_metadata_bytes
        with safe_archive(raw,budget,maximum_members=maximum_frames+1,maximum_expanded=maximum_expanded) as archive:
            members = archive.infolist()
            by_name = {}
            for member in members:
                name = member.filename
                budget.charge(work=1)
                if (not name or name in by_name or name in (".","..") or "/" in name or "\\" in name or "\x00" in name
                        or member.is_dir() or member.flag_bits & 0x41
                        or member.compress_type not in (zipfile.ZIP_STORED,zipfile.ZIP_DEFLATED)
                        or not 0 < member.file_size <= max(maximum_encoded_frame_bytes,maximum_metadata_bytes)):
                    raise OwnedFault("invalid_resource", "Unsupported or repeated Ugoira member")
                by_name[name] = member
            embedded = "animation.json" in by_name
            if embedded:
                if by_name["animation.json"].file_size > maximum_metadata_bytes:
                    raise OwnedFault("resource_exhausted", "Actual Ugoira timing metadata exceeds its grant")
                with archive_member(archive,"animation.json",budget) as raw_schedule:
                    # Keep the parsed timing tree reserved for its full use.
                    budget.charge(reserve=len(raw_schedule)*32+8192)
                    actual_schedule = strict_json(raw_schedule,budget)
                if schedule is not None and actual_schedule != schedule:
                    raise OwnedFault("conflicting_evidence", "Embedded and external Ugoira clocks differ")
                schedule = actual_schedule
            if not isinstance(schedule,dict) or not isinstance(schedule.get("frames"),list):
                raise OwnedFault("missing_evidence", "Ugoira archive requires its actual acquired timing manifest")
            rows=schedule["frames"]
            if not 0 < len(rows) <= maximum_frames or len(by_name)!=len(rows)+int(embedded):
                raise OwnedFault("invalid_resource", "Ugoira schedule must identify every actual frame member")
            elapsed,total,seen,extent=Fraction(0),0,set(),None
            for row in rows:
                if not isinstance(row,dict):
                    raise OwnedFault("invalid_resource", "Ugoira timing row is not an actual record")
                name,delay=row.get("file"),row.get("delay")
                if (not isinstance(name,str) or name in seen or name not in by_name or name=="animation.json"
                        or type(delay) is not int or not 0 <= delay < 1<<64):
                    raise OwnedFault("invalid_resource", "Distinct frame member and exact unsigned millisecond delay required")
                seen.add(name)
                if by_name[name].file_size>maximum_encoded_frame_bytes:
                    raise OwnedFault("resource_exhausted", "Actual encoded Ugoira frame exceeds its grant")
                with archive_member(archive,name,budget) as encoded, Image.open(BytesIO(encoded)) as image:
                    count=image.width*image.height
                    if image.format not in ("PNG","JPEG","WEBP") or count<=0 or total+count>maximum_pixels or getattr(image,"n_frames",1)!=1:
                        raise OwnedFault("invalid_resource", "Unsupported member codec, animated member or unadmitted pixel extent")
                    budget.charge(work=count*16,reserve=count*4+1024)
                    with reserved(budget,count*12+65536):
                        orientation=image.getexif().get(274,1)
                        if type(orientation) is not int or not 1<=orientation<=8:
                            raise OwnedFault("invalid_resource", "Actual Ugoira image orientation")
                        pixels=np.asarray(ImageOps.exif_transpose(image).convert("RGBA")).copy()
                actual=tuple(pixels.shape[:2])
                if extent is not None and extent!=actual:
                    raise OwnedFault("invalid_resource", "Changing Ugoira display extent requires independent segments")
                extent=actual;total+=count;duration=Fraction(delay,1000)
                frames.append(pixels);positions.append(elapsed);durations.append(duration);elapsed+=duration
            if set(by_name)!=seen|({"animation.json"} if embedded else set()):
                raise OwnedFault("invalid_resource", "Ugoira has unaccounted original members")
        return {"frames":frames,"positions":positions,"durations":durations,"time_base":Fraction(1,1000),
                "codec":"independent-images","schedule":schedule,"zero_delay_policy":"source-preserved"}
    except BaseException:
        budget.release(max(0,budget.reservations-before))
        raise


def glb_native(raw, *, maximum_elements):
    """Decode glTF accessors without collapsing materials, rigs or primitives.

    Every original JSON extension and byte buffer is retained. Unsupported
    compression/external buffers are explicit dependencies, not silently dropped.
    """
    import numpy as np
    if len(raw) < 20 or raw[:4] != b"glTF":
        raise OwnedFault("invalid_resource", "Native spatial resource is not GLB")
    version, length = struct.unpack_from("<II", raw, 4)
    if version != 2 or length != len(raw):
        raise OwnedFault("invalid_resource", "GLB version or extent differs")
    offset, document, binary = 12, None, None
    while offset < length:
        if offset + 8 > length:
            raise OwnedFault("invalid_resource", "Truncated GLB chunk")
        extent, kind = struct.unpack_from("<II", raw, offset)
        offset += 8
        if extent % 4 or offset + extent > length:
            raise OwnedFault("invalid_resource", "GLB chunk extent/alignment")
        data = raw[offset:offset + extent]
        offset += extent
        if kind == 0x4E4F534A:
            if document is not None:
                raise OwnedFault("invalid_resource", "Duplicate GLB document")
            document = json.loads(data.decode("utf-8"))
        elif kind == 0x004E4942:
            if binary is not None:
                raise OwnedFault("invalid_resource", "Duplicate GLB binary buffer")
            binary = data
    if document is None:
        raise OwnedFault("invalid_resource", "GLB has no native document")
    buffers = document.get("buffers", [])
    if len(buffers) != 1 or buffers[0].get("uri") or binary is None or buffers[0]["byteLength"] > len(binary):
        raise OwnedFault("unavailable_dependency", "Spatial resource requires explicit external native buffers")
    if any(name in document.get("extensionsRequired", []) for name in ("KHR_draco_mesh_compression", "EXT_meshopt_compression")):
        raise OwnedFault("unavailable_codec", "Required spatial compression needs its generic authorized codec")
    types = {5120: ("i1", 1), 5121: ("u1", 1), 5122: ("<i2", 2), 5123: ("<u2", 2), 5125: ("<u4", 4), 5126: ("<f4", 4)}
    widths = {"SCALAR": (1, 1), "VEC2": (1, 2), "VEC3": (1, 3), "VEC4": (1, 4),
              "MAT2": (2, 2), "MAT3": (3, 3), "MAT4": (4, 4)}
    total = 0

    def view_bytes(index):
        view = document["bufferViews"][index]
        if view.get("buffer", 0) != 0:
            raise OwnedFault("unavailable_dependency", "Accessor references another native buffer")
        start, extent = view.get("byteOffset", 0), view["byteLength"]
        if min(start, extent) < 0 or start + extent > buffers[0]["byteLength"]:
            raise OwnedFault("invalid_resource", "Native accessor buffer view is out of range")
        return binary[start:start + extent], view

    def accessor(index):
        nonlocal total
        declaration = document["accessors"][index]
        count = declaration["count"]
        if type(count) is not int or count < 0:
            raise OwnedFault("invalid_resource", "Native accessor count")
        try:
            dtype, width = types[declaration["componentType"]]
            columns, rows = widths[declaration["type"]]
        except KeyError as error:
            raise OwnedFault("unavailable_codec", "Native accessor representation is unsupported") from error
        total += count * columns * rows
        if total > maximum_elements:
            raise OwnedFault("resource_exhausted", "Native mesh accessor extent exceeds declared profile")
        column_stride = (rows * width + 3) // 4 * 4 if columns > 1 else rows * width
        element_extent = columns * column_stride
        output = np.zeros((count, columns * rows), dtype=dtype)
        if "bufferView" in declaration:
            data, view = view_bytes(declaration["bufferView"])
            start = declaration.get("byteOffset", 0)
            stride = view.get("byteStride", element_extent)
            end = start + (count - 1) * stride + element_extent if count else start
            if start < 0 or stride < element_extent or stride % width or end > len(data):
                raise OwnedFault("invalid_resource", "Native accessor stride or range")
            for column in range(columns):
                column_offset = start + column * column_stride
                if count:
                    output[:, column * rows:(column + 1) * rows] = np.ndarray(
                        (count, rows), dtype=dtype, buffer=data, offset=column_offset, strides=(stride, width))
        sparse = declaration.get("sparse")
        if sparse:
            sparse_count = sparse["count"]
            index_type = sparse["indices"]["componentType"]
            if not 0 <= sparse_count <= count or index_type not in (5121, 5123, 5125):
                raise OwnedFault("invalid_resource", "Sparse native accessor extent/type")
            index_data, _ = view_bytes(sparse["indices"]["bufferView"])
            value_data, _ = view_bytes(sparse["values"]["bufferView"])
            index_dtype, index_width = types[index_type]
            index_start = sparse["indices"].get("byteOffset", 0)
            value_start = sparse["values"].get("byteOffset", 0)
            if index_start < 0 or value_start < 0 or index_start + sparse_count * index_width > len(index_data) or value_start + sparse_count * element_extent > len(value_data):
                raise OwnedFault("invalid_resource", "Sparse accessor buffer extent")
            indices = np.frombuffer(index_data, dtype=index_dtype, count=sparse_count, offset=index_start)
            if sparse_count and (int(indices[-1]) >= count or np.any(indices[1:] <= indices[:-1])):
                raise OwnedFault("invalid_resource", "Sparse accessor indices must be unique and increasing")
            for column in range(columns):
                if sparse_count:
                    values = np.ndarray((sparse_count, rows), dtype=dtype, buffer=value_data,
                        offset=value_start + column * column_stride, strides=(element_extent, width))
                    output[indices, column * rows:(column + 1) * rows] = values
        if declaration.get("normalized"):
            if declaration["componentType"] == 5126:
                raise OwnedFault("invalid_resource", "A floating accessor cannot declare integer normalization")
            bound = np.iinfo(output.dtype)
            output = np.maximum(output.astype("float32") / bound.max, -1) if bound.min < 0 else output.astype("float32") / bound.max
        if not np.isfinite(output).all():
            raise OwnedFault("invalid_resource", "Native spatial accessor is nonfinite")
        return output[:, 0] if declaration["type"] == "SCALAR" else output

    decoded = {index: accessor(index) for index in range(len(document.get("accessors", [])))}
    primitives = []
    for mesh_index, mesh in enumerate(document.get("meshes", [])):
        for primitive_index, primitive in enumerate(mesh["primitives"]):
            primitives.append({"mesh": mesh_index, "primitive": primitive_index, "mode": primitive.get("mode", 4),
                "attributes": {name: decoded[index] for name, index in primitive["attributes"].items()},
                "indices": decoded[primitive["indices"]] if "indices" in primitive else None,
                "targets": [{name: decoded[index] for name, index in target.items()} for target in primitive.get("targets", [])],
                "material": primitive.get("material"), "extensions": primitive.get("extensions", {})})
    return {"document": document, "binary": binary, "accessors": decoded, "primitives": primitives,
            "materials": document.get("materials", []), "nodes": document.get("nodes", []),
            "skins": document.get("skins", []), "animations": document.get("animations", []),
            "native_representation": "gltf-2"}


def selected_inputs(context, request):
    """Bind human selections to actual bytes and derivative-native decode paths."""
    result = dict(request)
    retained = {}
    for role, value in request.get("resources", {}).items():
        handle = handle_from_record(value, role=role)
        admitted = next((h for h in context.handles if h.namespace == handle.namespace and h.revision == handle.revision
                         and h.object_id == handle.object_id and h.lease == handle.lease and h.lease_epoch == handle.lease_epoch
                         and h.generation == handle.generation and h.selector == handle.selector), None)
        if admitted is None or not context.is_pinned(handle.namespace, handle.revision):
            raise OwnedFault("permission_denied", "Selected input resource is outside the actual pinned context", role=role)
        limits = request["resource_limits"]
        loaded = context.backend.resource(admitted, context.budget, maximum_bytes=limits["bytes"])
        raw, mime = loaded["bytes"], loaded["metadata"]["mime"]
        retained[role] = {"handle": value, "sha256": loaded["sha256"], "mime": mime, "bytes": len(raw)}
        if mime.startswith("image/"):
            decoded = image_pixels(raw, maximum_pixels=limits["pixels"], maximum_frames=limits["frames"])
            if role in ("image", "source", "source_image", "artwork", "reference"):
                result["pixels" if request["profile"] == "E08" else "source_pixels"] = decoded["pixels"]
                result.setdefault("height", decoded["size"][1])
                result.setdefault("width", decoded["size"][0])
                result["source_revision"] = handle.revision
                if request["profile"] == "E08":
                    result["source_evidence"] = {"handle": value, "sha256": loaded["sha256"], "size": decoded["size"], "scope": "actual-selected-pixels"}
            result.setdefault("source_representations", {})[role] = decoded
        elif mime.startswith("audio/"):
            decoded = audio_samples(raw, maximum_samples=limits["audio_samples"])
            result["source_audio"] = decoded
            result.setdefault("samples", len(decoded["samples"]))
        elif mime.startswith("video/"):
            result["source_video"] = video_frames(raw, maximum_pixels=limits["pixels"], maximum_frames=limits["frames"])
        elif mime in ("model/gltf-binary", "application/asterion-gltf"):
            result["source_mesh"] = glb_native(raw, maximum_elements=limits["geometry_elements"])
        elif mime in ("text/plain", "text/markdown", "application/json"):
            text = raw.decode("utf-8")
            result["text" if request["profile"] == "E06" else "original_text"] = text
            if mime == "application/json":
                result.setdefault("native_sources", {})[role] = json.loads(text)
        else:
            raise OwnedFault("unavailable_codec", "Selected native representation has no admitted decoder", mime=mime)
    result["retained_inputs"] = retained
    return result
