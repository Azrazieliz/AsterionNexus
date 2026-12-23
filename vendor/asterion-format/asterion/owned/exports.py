"""Conventional independent media/asset/document encoders.

These encode actual supplied native state. Encoding success is not a quality or
identity acceptance receipt. Callers must run independent readers in the later
authorized validation phase before accepted publication.
"""
from __future__ import annotations

from fractions import Fraction
from hashlib import sha256
from pathlib import Path
import io
import json
import math
import os
import struct
import tempfile
import wave
import zipfile
import zlib
from xml.sax.saxutils import escape

from .contracts import OwnedFault, canonical


def publish_bytes(path, data, media_type, **metadata):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    if path.exists():
        raise OwnedFault("output_collision", "Export destination already exists")
    descriptor, temporary = tempfile.mkstemp(prefix=".export-", dir=path.parent)
    try:
        with os.fdopen(descriptor, "wb") as stream:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
        # Hard-link publication is atomic and refuses overwrite races.
        os.link(temporary, path)
        return {"path": str(path), "sha256": sha256(data).hexdigest(), "bytes": len(data),
                "media_type": media_type, "independent_validation": "pending", **metadata}
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)


def chunk(kind, payload):
    return struct.pack(">I", len(payload)) + kind + payload + struct.pack(">I", zlib.crc32(kind + payload) & 0xFFFFFFFF)


def rgba_bytes(pixels):
    import numpy as np
    array = np.asarray(pixels)
    if array.ndim != 3 or array.shape[2] not in (3, 4) or array.dtype != np.uint8:
        raise OwnedFault("invalid_image", "Export expects exact H×W RGB/RGBA uint8 pixels")
    if min(array.shape[:2]) <= 0:
        raise OwnedFault("invalid_image", "Image extent is empty")
    return array, b"".join(b"\x00" + row.tobytes() for row in array)


def png_bytes(pixels):
    array, scanlines = rgba_bytes(pixels)
    height, width, channels = array.shape
    header = struct.pack(">IIBBBBB", width, height, 8, 6 if channels == 4 else 2, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"sRGB", b"\x00") + chunk(b"IDAT", zlib.compress(scanlines)) + chunk(b"IEND", b"")


def image(path, pixels, *, format="png"):
    if format.lower() == "png":
        return publish_bytes(path, png_bytes(pixels), "image/png", shape=list(pixels.shape))
    # Pillow is a generic codec, not an intelligence or a mandatory PNG dependency.
    try:
        from PIL import Image
    except ImportError as error:
        raise OwnedFault("unavailable_codec", "Requested image codec requires Pillow") from error
    rgba_bytes(pixels)
    stream = io.BytesIO()
    Image.fromarray(pixels).save(stream, format=format.upper())
    return publish_bytes(path, stream.getvalue(), "image/" + format.lower())


def apng(path, frames, durations, *, loops=0):
    if len(frames) == 0 or len(frames) != len(durations):
        raise OwnedFault("invalid_animation", "Every actual frame needs an exact duration")
    height, width, channels = frames[0].shape
    output = bytearray(b"\x89PNG\r\n\x1a\n")
    output += chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6 if channels == 4 else 2, 0, 0, 0))
    output += chunk(b"sRGB", b"\x00")
    output += chunk(b"acTL", struct.pack(">II", len(frames), loops))
    sequence = 0
    total = Fraction(0)
    for i, (frame, duration) in enumerate(zip(frames, durations)):
        array, scanlines = rgba_bytes(frame)
        if array.shape != frames[0].shape:
            raise OwnedFault("invalid_animation", "APNG frames must share the declared canvas")
        duration = Fraction(duration)
        if duration <= 0 or duration.numerator > 65535 or duration.denominator > 65535:
            raise OwnedFault("unsupported_timing", "Frame duration is not exactly representable in APNG")
        total += duration
        output += chunk(b"fcTL", struct.pack(">IIIIIHHBB", sequence, width, height, 0, 0, duration.numerator, duration.denominator, 0, 0))
        sequence += 1
        compressed = zlib.compress(scanlines)
        if i == 0:
            output += chunk(b"IDAT", compressed)
        else:
            output += chunk(b"fdAT", struct.pack(">I", sequence) + compressed)
            sequence += 1
    output += chunk(b"IEND", b"")
    return publish_bytes(path, output, "image/apng", frames=len(frames), duration=[total.numerator, total.denominator])


def ugoira(path, frames, durations):
    if len(frames) == 0 or len(frames) != len(durations):
        raise OwnedFault("invalid_animation", "Frame archive needs ordered durations")
    data = io.BytesIO()
    timing = []
    with zipfile.ZipFile(data, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for i, (frame, duration) in enumerate(zip(frames, durations)):
            milliseconds = Fraction(duration) * 1000
            if milliseconds.denominator != 1 or milliseconds <= 0:
                raise OwnedFault("unsupported_timing", "Ugoira duration requires exact integer milliseconds")
            filename = f"{i:08d}.png"
            archive.writestr(zipfile.ZipInfo(filename, (1980, 1, 1, 0, 0, 0)), png_bytes(frame))
            timing.append({"file": filename, "delay": milliseconds.numerator})
        archive.writestr(zipfile.ZipInfo("animation.json", (1980, 1, 1, 0, 0, 0)), canonical({"frames": timing, "mime_type": "image/png"}))
    return publish_bytes(path, data.getvalue(), "application/zip", frames=timing)


def gif(path, frames, durations, *, policy, budget, plays=0):
    from .gif_export import encode
    with encode(frames, durations, policy=policy, budget=budget, plays=plays) as (data, metadata):
        return publish_bytes(path, data, "image/gif", conventionalEncoding=metadata)


def video(path, frames, durations, *, codec="libx264", pixel_format="yuv420p", container_format="mp4"):
    try:
        import av
    except ImportError as error:
        raise OwnedFault("unavailable_codec", "Video encoding requires the generic PyAV codec runtime") from error
    if len(frames) == 0 or len(frames) != len(durations):
        raise OwnedFault("invalid_animation", "Video frames/timing differ")
    rational = [Fraction(d) for d in durations]
    ticks = math.lcm(*(d.denominator for d in rational))
    if ticks > 2**31 - 1 or any(d <= 0 for d in rational):
        raise OwnedFault("unsupported_timing", "Exact video clock cannot represent requested schedule")
    data = io.BytesIO()
    if container_format not in ("mp4", "webm", "mov"):
        raise OwnedFault("unsupported_codec", "Video container was not explicitly admitted")
    with av.open(data, mode="w", format=container_format) as container:
        stream = container.add_stream(codec)
        stream.width, stream.height = frames[0].shape[1], frames[0].shape[0]
        stream.pix_fmt, stream.time_base = pixel_format, Fraction(1, ticks)
        timestamp = 0
        sample_durations = {}
        def mux(packet):
            if packet.pts is None or packet.time_base is None:
                raise OwnedFault("invalid_codec_output", "Video encoder omitted exact sample timing")
            time = Fraction(packet.pts) * packet.time_base
            duration = sample_durations.get(time)
            if duration is None or (duration / packet.time_base).denominator != 1:
                raise OwnedFault("invalid_codec_output", "Encoder changed the admitted presentation schedule")
            packet.duration = int(duration / packet.time_base)
            container.mux(packet)
        for pixels, duration in zip(frames, rational):
            frame = av.VideoFrame.from_ndarray(pixels, format="rgba" if pixels.shape[2] == 4 else "rgb24")
            frame.pts, frame.time_base = timestamp, Fraction(1, ticks)
            sample_durations[Fraction(timestamp, ticks)] = duration
            timestamp += int(duration * ticks)
            for packet in stream.encode(frame):
                mux(packet)
        for packet in stream.encode():
            mux(packet)
    return publish_bytes(path, data.getvalue(), {"mp4": "video/mp4", "webm": "video/webm", "mov": "video/quicktime"}[container_format], duration=[timestamp, ticks], codec=codec)


def audio(path, samples, sample_rate, *, format="wav", bits=24):
    import numpy as np
    samples = np.asarray(samples)
    if samples.ndim == 1:
        samples = samples[:, None]
    if samples.ndim != 2 or not 1 <= samples.shape[1] <= 8 or not np.isfinite(samples).all() or sample_rate <= 0 or abs(samples).max(initial=0) > 1:
        raise OwnedFault("invalid_audio", "Audio must be finite frame×channel PCM within the declared ceiling")
    if format != "wav":
        try:
            import soundfile
        except ImportError as error:
            raise OwnedFault("unavailable_codec", "Requested audio codec requires libsndfile") from error
        stream = io.BytesIO()
        soundfile.write(stream, samples, sample_rate, format=format.upper(), subtype="PCM_24" if format == "flac" else None)
        return publish_bytes(path, stream.getvalue(), "audio/" + format, samples=len(samples), sample_rate=sample_rate)
    if bits not in (16, 24, 32):
        raise OwnedFault("unsupported_codec", "WAV PCM depth")
    peak = 2 ** (bits - 1)
    quantized = np.clip(np.rint(samples * peak), -peak, peak - 1).astype("<i4")
    if bits == 24:
        packed = quantized.view(np.uint8).reshape(-1, 4)[:, :3].tobytes()
    else:
        packed = quantized.astype("<i2" if bits == 16 else "<i4").tobytes()
    channels = samples.shape[1]
    if channels > 2:
        # Match the native conventional FLAC/WAVE channel order.
        import struct
        masks = (4, 3, 7, 0x33, 0x37, 0x3f, 0x70f, 0x63f)
        block = channels * (bits // 8)
        subtype = bytes.fromhex("0100000000001000800000aa00389b71")
        fmt = struct.pack("<HHIIHHHHI", 0xfffe, channels, sample_rate, sample_rate * block, block, bits, 22, bits, masks[channels - 1]) + subtype
        padded = len(packed) + (len(packed) & 1)
        if padded + 60 > 0xffffffff:
            raise OwnedFault("resource_exhausted", "Conventional RIFF extent requires a different admitted export profile")
        data = (b"RIFF" + struct.pack("<I", padded + 60) + b"WAVEfmt " + struct.pack("<I", len(fmt)) + fmt +
                b"data" + struct.pack("<I", len(packed)) + packed + (b"\x00" if len(packed) & 1 else b""))
    else:
        stream = io.BytesIO()
        with wave.open(stream, "wb") as writer:
            writer.setnchannels(channels)
            writer.setsampwidth(bits // 8)
            writer.setframerate(sample_rate)
            writer.writeframes(packed)
        data = stream.getvalue()
    return publish_bytes(path, data, "audio/wav", samples=len(samples), sample_rate=sample_rate, channels=channels)


def stems(directory, components, sample_rate, *, format="wav"):
    if not components:
        raise OwnedFault("invalid_audio", "No component audio was supplied")
    lengths = {len(value) for value in components.values()}
    if len(lengths) != 1:
        raise OwnedFault("invalid_audio", "Stems do not share the exact time origin and length")
    exports = {}
    for index, (identity, samples) in enumerate(sorted(components.items())):
        exports[identity] = audio(Path(directory) / f"stem-{index:04d}.{format}", samples, sample_rate, format=format)
    return exports


def glb(path, asset):
    """Export explicit editable components/materials/UVs/rig/weights to glTF 2."""
    import numpy as np
    binary = bytearray()
    document = {"asset": {"version": "2.0", "generator": "Asterion owned native export"},
                "scene": 0, "scenes": [{"nodes": []}], "nodes": [], "meshes": [], "materials": [],
                "accessors": [], "bufferViews": [], "buffers": []}
    def accessor(values, dtype, kind, component, *, bounds=False):
        array = np.asarray(values, dtype=dtype)
        if array.dtype.kind == "f" and not np.isfinite(array).all():
            raise OwnedFault("invalid_asset", "Nonfinite asset buffer")
        binary.extend(b"\x00" * ((-len(binary)) % 4))
        offset = len(binary)
        raw = array.tobytes()
        binary.extend(raw)
        view = len(document["bufferViews"])
        document["bufferViews"].append({"buffer": 0, "byteOffset": offset, "byteLength": len(raw)})
        record = {"bufferView": view, "componentType": component, "count": len(array), "type": kind}
        if bounds:
            record.update({"min": np.atleast_1d(array.min(axis=0)).tolist(), "max": np.atleast_1d(array.max(axis=0)).tolist()})
        document["accessors"].append(record)
        return len(document["accessors"]) - 1
    materials = asset.get("materials", [])
    for material in materials:
        item = {"name": material["id"], "pbrMetallicRoughness": {
            "baseColorFactor": material["base_color"], "metallicFactor": material.get("metallic", 0),
            "roughnessFactor": material.get("roughness", 0.5)}}
        if "texture_rgba" in material:
            texture = png_bytes(material["texture_rgba"])
            binary.extend(b"\x00" * ((-len(binary)) % 4))
            view = len(document["bufferViews"])
            document["bufferViews"].append({"buffer": 0, "byteOffset": len(binary), "byteLength": len(texture)})
            binary.extend(texture)
            images = document.setdefault("images", [])
            textures = document.setdefault("textures", [])
            images.append({"bufferView": view, "mimeType": "image/png"})
            textures.append({"source": len(images) - 1})
            item["pbrMetallicRoughness"]["baseColorTexture"] = {"index": len(textures) - 1}
        document["materials"].append(item)
    joints = asset.get("joints", [])
    for joint in joints:
        rotation=np.asarray(joint.get("rotation",[0,0,0,1]),dtype=float)
        if rotation.shape!=(4,) or not np.isfinite(rotation).all() or not np.isclose(np.linalg.norm(rotation),1,rtol=0,atol=1e-6):
            raise OwnedFault("invalid_asset","Actual joint rotation is not a normalized quaternion")
        node = {"name": joint["id"], "translation": joint["translation"], "rotation": rotation.tolist()}
        if "scale" in joint:
            node["scale"] = joint["scale"]
        document["nodes"].append(node)
    for index, joint in enumerate(joints):
        parent = joint.get("parent")
        if parent is None:
            document["scenes"][0]["nodes"].append(index)
        elif type(parent) is int and 0 <= parent < index:
            document["nodes"][parent].setdefault("children", []).append(index)
        else:
            raise OwnedFault("invalid_asset", "Rig hierarchy must be acyclic and ordered")
    if joints:
        inverse = asset.get("inverse_bind_matrices")
        if inverse is None or len(inverse) != len(joints):
            raise OwnedFault("invalid_asset", "Actual inverse bind matrices are required")
        matrices = np.asarray(inverse, dtype="<f4").reshape(len(joints), 4, 4).transpose(0, 2, 1).reshape(len(joints), 16)
        document["skins"] = [{"joints": list(range(len(joints))), "inverseBindMatrices": accessor(matrices, "<f4", "MAT4", 5126)}]
    timeline=asset.get("timeline")
    cloth={} if not timeline else {row["component"]:row for row in timeline.get("cloth",())}
    component_nodes={}
    cloth_channels=[]
    for component in asset["components"]:
        vertices = np.asarray(component["vertices"], dtype="<f4")
        triangles = np.asarray(component["triangles"], dtype="<u4")
        if vertices.ndim != 2 or vertices.shape[1] != 3 or not len(vertices) or triangles.ndim != 2 or triangles.shape[1] != 3 or triangles.max(initial=0) >= len(vertices):
            raise OwnedFault("invalid_asset", "Explicit mesh topology is invalid")
        attributes = {"POSITION": accessor(vertices, "<f4", "VEC3", 5126, bounds=True)}
        for key, semantic, kind in (("normals", "NORMAL", "VEC3"), ("uv", "TEXCOORD_0", "VEC2")):
            if key in component:
                if len(component[key]) != len(vertices):
                    raise OwnedFault("invalid_asset", "Vertex attribute extent mismatch")
                if key=="normals" and not np.allclose(np.linalg.norm(np.asarray(component[key]),axis=1),1,rtol=0,atol=1e-5):
                    raise OwnedFault("invalid_asset","Actual normals must be nonzero normalized geometry")
                attributes[semantic] = accessor(component[key], "<f4", kind, 5126)
        skinned=len(component.get("weights",()))>0 and component["id"] not in cloth
        if skinned:
            weights,indices=component["weights"],component["joint_indices"]
            if len(weights)!=len(vertices) or len(indices)!=len(vertices) or not joints:
                raise OwnedFault("invalid_asset", "Actual native skin has a different vertex or joint domain")
            maximum=0
            for row,palette in zip(weights,indices):
                if len(row)==0 or len(row)!=len(palette) or any(not isinstance(index,(int,np.integer)) or isinstance(index,(bool,np.bool_)) or not 0<=index<min(len(joints),65536) for index in palette):
                    raise OwnedFault("invalid_asset", "Actual native skin palette exceeds the conventional output's index domain")
                if not np.isfinite(row).all() or min(row)<0 or not math.isclose(math.fsum(row),1,rel_tol=0,abs_tol=1e-6):
                    raise OwnedFault("invalid_asset", "Complete actual skin influences must be finite and normalized")
                maximum=max(maximum,len(row))
            for start in range(0,maximum,4):
                values=np.zeros((len(vertices),4),dtype="<f4")
                palette=np.zeros((len(vertices),4),dtype="<u2")
                for vertex,(row,joint_row) in enumerate(zip(weights,indices)):
                    count=min(4,max(0,len(row)-start))
                    values[vertex,:count]=row[start:start+count]
                    palette[vertex,:count]=joint_row[start:start+count]
                attributes[f"WEIGHTS_{start//4}"]=accessor(values,"<f4","VEC4",5126)
                attributes[f"JOINTS_{start//4}"]=accessor(palette,"<u2","VEC4",5123)
        primitive = {"attributes": attributes, "indices": accessor(triangles.flatten(), "<u4", "SCALAR", 5125), "mode": 4}
        if "material" in component:
            if not 0 <= component["material"] < len(materials):
                raise OwnedFault("invalid_asset", "Unknown component material")
            primitive["material"] = component["material"]
        targets=[]
        for target in component.get("morph_targets",()):
            entry={}
            for key,semantic in (("positions","POSITION"),("normals","NORMAL"),("tangents","TANGENT")):
                if key in target:
                    values=np.asarray(target[key],dtype="<f4")
                    if values.shape!=vertices.shape:
                        raise OwnedFault("invalid_asset","Actual morph target differs from its native vertex extent")
                    entry[semantic]=accessor(values,"<f4","VEC3",5126)
            if not entry:raise OwnedFault("invalid_asset","Empty native morph target")
            targets.append(entry)
        if component["id"] in cloth:
            from .spatial import topology
            sample=cloth[component["id"]]
            if sample.get("space")!="world" or sample.get("deformation")!="final" or targets:
                raise OwnedFault("incompatible_frame","Cloth export requires explicit final world samples, separate from authored morph channels")
            positions=np.asarray(sample["positions"],dtype="<f4")
            if positions.shape!=(len(timeline["times"]),len(vertices),3):raise OwnedFault("invalid_asset","Actual cloth timeline extent")
            base_normals=np.asarray(component["normals"] if "normals" in component else topology({"vertices":vertices,"triangles":triangles},area_tolerance=0)["normals"],dtype="<f4")
            if "NORMAL" not in attributes:attributes["NORMAL"]=accessor(base_normals,"<f4","VEC3",5126)
            for posed in positions:
                normals=topology({"vertices":posed,"triangles":triangles},area_tolerance=0)["normals"]
                targets.append({"POSITION":accessor(posed-vertices,"<f4","VEC3",5126),
                    "NORMAL":accessor(normals-base_normals,"<f4","VEC3",5126)})
            cloth_channels.append({"target":{"kind":"component","id":component["id"]},"path":"weights","interpolation":"LINEAR",
                "samples":np.eye(len(positions),dtype="<f4")})
        if targets:primitive["targets"]=targets
        document["meshes"].append({"name": component["id"], "primitives": [primitive], "extras": {"semantic_id": component["id"]}})
        if targets:document["meshes"][-1]["weights"]=[0.0]*len(targets)
        node = {"mesh": len(document["meshes"]) - 1, "name": component["id"]}
        if skinned:
            node["skin"] = 0
        document["nodes"].append(node)
        node_index=len(document["nodes"])-1
        document["scenes"][0]["nodes"].append(node_index)
        component_nodes[component["id"]]=node_index
    if timeline:
        from .dsp import exact_time
        node_ids={joint["id"]:index for index,joint in enumerate(joints)}
        samplers,channels=[],[]
        for channel in [*timeline.get("channels",()),*cloth_channels]:
            clock=[exact_time(time) for time in channel.get("times",timeline["times"])]
            times=np.asarray([float(time) for time in clock],dtype="<f4")
            if not len(times) or not np.isfinite(times).all() or any(time<0 for time in clock) or not (np.diff(times)>0).all():
                raise OwnedFault("invalid_clock","Standard animation sample precision cannot retain the selected native clock")
            targets=node_ids if channel["target"]["kind"]=="joint" else component_nodes
            if channel["target"]["id"] not in targets:raise OwnedFault("invalid_asset","Timeline target is not an actual native joint or component")
            path_=channel["path"];interpolation=channel["interpolation"]
            if path_ not in ("translation","rotation","scale","weights") or interpolation not in ("LINEAR","STEP","CUBICSPLINE"):
                raise OwnedFault("unsupported_animation","Unknown native animation channel/interpolation")
            values=np.asarray(channel["samples"],dtype="<f4")
            node=targets[channel["target"]["id"]]
            width=4 if path_=="rotation" else len(document["meshes"][document["nodes"][node]["mesh"]]["primitives"][0]["targets"]) if path_=="weights" else 3
            shape=(len(times),3,width) if interpolation=="CUBICSPLINE" else (len(times),width)
            if values.shape!=shape:raise OwnedFault("invalid_asset","Actual native animation samples do not match their clock/target")
            if path_=="rotation":
                rotations=values[:,1] if interpolation=="CUBICSPLINE" else values
                if not np.allclose(np.linalg.norm(rotations,axis=-1),1,rtol=0,atol=1e-5):raise OwnedFault("invalid_rotation","Authored animation contains non-unit rotations")
            input_=accessor(times,"<f4","SCALAR",5126,bounds=True)
            output=accessor(values.reshape(-1) if path_=="weights" else values.reshape(-1,width),"<f4","SCALAR" if path_=="weights" else "VEC"+str(width),5126)
            samplers.append({"input":input_,"output":output,"interpolation":interpolation})
            channels.append({"sampler":len(samplers)-1,"target":{"node":node,"path":path_}})
        if channels:document["animations"]=[{"name":timeline.get("name","Asterion native timeline"),"samplers":samplers,"channels":channels}]
    document["buffers"] = [{"byteLength": len(binary)}]
    encoded = canonical(document)
    encoded += b" " * ((-len(encoded)) % 4)
    binary += b"\x00" * ((-len(binary)) % 4)
    total = 12 + 8 + len(encoded) + 8 + len(binary)
    output = struct.pack("<III", 0x46546C67, 2, total) + struct.pack("<II", len(encoded), 0x4E4F534A) + encoded + struct.pack("<II", len(binary), 0x004E4942) + binary
    return publish_bytes(path, output, "model/gltf-binary", components=len(asset["components"]), joints=len(joints))


def text_document(path, paragraphs, *, format="txt", title=""):
    if any(not isinstance(p, str) for p in paragraphs):
        raise OwnedFault("invalid_document", "Document contains non-text paragraphs")
    if format in ("txt", "md"):
        text = "\n\n".join(paragraphs)
        return publish_bytes(path, text.encode("utf-8"), "text/plain" if format == "txt" else "text/markdown")
    if format != "docx":
        raise OwnedFault("unsupported_codec", "Document export profile")
    body = "".join('<w:p><w:r><w:t xml:space="preserve">' + escape(p) + '</w:t></w:r></w:p>' for p in paragraphs)
    document = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>' + body + '<w:sectPr/></w:body></w:document>'
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED) as archive:
        archive.writestr(zipfile.ZipInfo("[Content_Types].xml", (1980, 1, 1, 0, 0, 0)), '<?xml version="1.0"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>')
        archive.writestr(zipfile.ZipInfo("_rels/.rels", (1980, 1, 1, 0, 0, 0)), '<?xml version="1.0"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>')
        archive.writestr(zipfile.ZipInfo("word/document.xml", (1980, 1, 1, 0, 0, 0)), document)
    return publish_bytes(path, output.getvalue(), "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
