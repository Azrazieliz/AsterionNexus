"""Independent, bounded re-import of actual self-contained editable GLB output.

This verifier does not call Asterion's production exporter or renderer. It reads
the conventional bytes, follows actual accessors (including sparse accessors),
reconstructs the scene hierarchy, samples actual animation channels and applies
morph targets and skinning. Its observations establish re-import/edit behavior,
not whether the model depicts the intended subject or meets a quality gate.
No input is opened or processed on import.
"""
from __future__ import annotations

from hashlib import sha256
import math
import struct

from .contracts import OwnedFault, canonical


def require(condition, message):
    if not condition:
        raise OwnedFault("invalid_glb", message)


def identity():
    return tuple(float(row == column) for row in range(4) for column in range(4))


def multiply(a, b):
    return tuple(sum(a[r * 4 + k] * b[k * 4 + c] for k in range(4)) for r in range(4) for c in range(4))


def point(matrix, value):
    return tuple(sum(matrix[r * 4 + k] * value[k] for k in range(3)) + matrix[r * 4 + 3] for r in range(3))


def normalized_quaternion(value):
    require(len(value) == 4 and all(math.isfinite(x) for x in value), "Rotation quaternion has no finite four-component value")
    length = math.sqrt(sum(x * x for x in value))
    require(length > 0, "Rotation quaternion is zero")
    return tuple(x / length for x in value)


def local_matrix(node, channels):
    if "matrix" in node:
        require(not any(name in node or name in channels for name in ("translation", "rotation", "scale")), "Node cannot combine matrix and animated TRS")
        values = node["matrix"]
        require(len(values) == 16 and all(math.isfinite(x) for x in values), "Node matrix extent or numeric domain")
        return tuple(float(values[c * 4 + r]) for r in range(4) for c in range(4))
    translation = channels.get("translation", node.get("translation", [0, 0, 0]))
    scale = channels.get("scale", node.get("scale", [1, 1, 1]))
    require(len(translation) == len(scale) == 3 and all(math.isfinite(x) for x in [*translation, *scale]), "Node TRS extent or numeric domain")
    x, y, z, w = normalized_quaternion(channels.get("rotation", node.get("rotation", [0, 0, 0, 1])))
    rotation = ((1 - 2 * (y*y + z*z), 2 * (x*y - z*w), 2 * (x*z + y*w)),
                (2 * (x*y + z*w), 1 - 2 * (x*x + z*z), 2 * (y*z - x*w)),
                (2 * (x*z - y*w), 2 * (y*z + x*w), 1 - 2 * (x*x + y*y)))
    return tuple(rotation[r][c] * scale[c] if r < 3 and c < 3 else translation[r] if r < 3 else float(c == 3)
                 for r in range(4) for c in range(4))


class IndependentGLB:
    """Use as a context manager; accessor trees and decoded scalars are retained.

    The host supplies the exact independent observation budget. Every array is
    bounded before allocation and every decoded float must be finite. External
    URI resolution is deliberately not implicit in a self-contained export.
    """
    COMPONENTS = {5120: ("b", 1, 127), 5121: ("B", 1, 255), 5122: ("h", 2, 32767),
                  5123: ("H", 2, 65535), 5125: ("I", 4, 4294967295), 5126: ("f", 4, None)}
    SHAPES = {"SCALAR": (1, 1), "VEC2": (1, 2), "VEC3": (1, 3), "VEC4": (1, 4),
              "MAT2": (2, 2), "MAT3": (3, 3), "MAT4": (4, 4)}

    def __init__(self, raw, budget, *, maximum_nodes, maximum_vertices, maximum_triangles):
        from .conformance import strict_json
        self.budget, self.retained, self.closed, self.cache = budget, 0, False, {}
        self.maximum_vertices, self.maximum_triangles = maximum_vertices, maximum_triangles
        try:
            require(len(raw) >= 20 and raw[:4] == b"glTF", "Actual GLB signature is missing")
            version, size = struct.unpack_from("<II", raw, 4)
            require(version == 2 and size == len(raw), "GLB version or actual byte extent differs")
            at, document, blob = 12, None, None
            while at < size:
                require(at + 8 <= size, "Truncated GLB chunk header")
                length, kind = struct.unpack_from("<II", raw, at)
                require(length % 4 == 0 and at + 8 + length <= size, "GLB chunk extent/alignment")
                payload = memoryview(raw)[at + 8:at + 8 + length]
                budget.charge(work=length + 1)
                if kind == 0x4E4F534A:
                    require(document is None and at == 12, "GLB requires one first JSON chunk")
                    self._retain(length * 40 + 8192)
                    document = strict_json(bytes(payload), budget)
                elif kind == 0x004E4942:
                    require(document is not None and blob is None, "GLB has repeated or misplaced binary data")
                    blob = payload
                at += 8 + length
            require(isinstance(document, dict) and document.get("asset", {}).get("version") == "2.0", "Actual glTF 2.0 document is required")
            buffers = document.get("buffers", [])
            require(len(buffers) == 1 and "uri" not in buffers[0] and blob is not None, "Independent self-contained GLB needs its actual embedded buffer")
            length = buffers[0]["byteLength"]
            require(type(length) is int and 0 <= length <= len(blob) and len(blob) - length <= 3, "Actual embedded buffer extent differs")
            self.document, self.blob = document, blob[:length]
            nodes = document.get("nodes", [])
            require(len(nodes) <= maximum_nodes, "Node count exceeds the independent observation grant")
            self.parents = {}
            for index, node in enumerate(nodes):
                budget.charge(work=1)
                for child in node.get("children", []):
                    require(type(child) is int and 0 <= child < len(nodes) and child not in self.parents and child != index, "Scene hierarchy repeats a parent or escapes its nodes")
                    self.parents[child] = index
            for index in range(len(nodes)):
                seen, node = set(), index
                while node in self.parents:
                    budget.charge(work=1)
                    require(node not in seen and len(seen) <= maximum_nodes, "Scene hierarchy cycle")
                    seen.add(node)
                    node = self.parents[node]
            self._retain(len(nodes) * 256)
            required = set(document.get("extensionsRequired", []))
            # Unsupported required extensions cannot be silently decoded as a
            # different geometry/material model. Optional metadata is retained.
            require(required <= {"KHR_materials_unlit", "KHR_texture_transform", "KHR_materials_emissive_strength",
                                 "KHR_animation_pointer", "KHR_lights_punctual"},
                    "This independent reader cannot certify an unsupported required glTF extension")
        except BaseException:
            self.close()
            raise

    def _retain(self, size):
        self.budget.charge(reserve=size)
        self.retained += size

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()

    def close(self):
        if not self.closed:
            self.cache.clear()
            self.document, self.blob, self.parents = {}, None, {}
            self.budget.release(self.retained)
            self.retained, self.closed = 0, True

    def _view(self, index):
        views = self.document.get("bufferViews", [])
        require(type(index) is int and 0 <= index < len(views), "Accessor buffer-view index")
        row = views[index]
        offset, length = row.get("byteOffset", 0), row["byteLength"]
        require(row["buffer"] == 0 and type(offset) is int and type(length) is int and min(offset, length) >= 0 and offset + length <= len(self.blob), "Accessor view exceeds actual embedded bytes")
        return self.blob[offset:offset + length], row

    def accessor(self, index):
        require(not self.closed, "Closed independent re-import")
        require(type(index) is int, "Actual accessor index must be an integer")
        if index in self.cache:
            return self.cache[index]
        entries = self.document.get("accessors", [])
        require(type(index) is int and 0 <= index < len(entries), "Actual accessor index")
        row = entries[index]
        component, kind, count = row["componentType"], row["type"], row["count"]
        require(component in self.COMPONENTS and kind in self.SHAPES and type(count) is int and count >= 0, "Actual accessor shape or component domain")
        fmt, scalar, maximum = self.COMPONENTS[component]
        columns, width = self.SHAPES[kind]
        column_stride = (width * scalar + 3) // 4 * 4 if columns > 1 else width * scalar
        element = column_stride * columns
        dimensions = columns * width
        self._retain(count * (dimensions * 40 + 80) + 512)
        self.budget.charge(work=count * (dimensions + 1))
        offsets = [c * column_stride + r * scalar for c in range(columns) for r in range(width)]
        def unpack(raw, offset):
            result = [struct.unpack_from("<" + fmt, raw, offset + component_offset)[0] for component_offset in offsets]
            require(all(math.isfinite(x) for x in result), "Accessor contains nonfinite actual values")
            if row.get("normalized", False):
                require(component in (5120, 5121, 5122, 5123), "Only byte/short accessors can use normalized representation")
                result = [max(float(value) / maximum, -1.0) if fmt.islower() else float(value) / maximum for value in result]
            return tuple(result)
        if "bufferView" in row:
            raw, view = self._view(row["bufferView"])
            offset, stride = row.get("byteOffset", 0), view.get("byteStride", element)
            require(type(offset) is int and type(stride) is int and offset >= 0 and offset % scalar == 0 and stride >= element and stride % scalar == 0, "Accessor alignment or byte stride")
            require(count == 0 or offset + (count - 1) * stride + element <= len(raw), "Accessor extends beyond its actual view")
            values = [unpack(raw, offset + number * stride) for number in range(count)]
        else:
            require(row.get("byteOffset", 0) == 0, "Implicit zero accessor cannot have a buffer offset")
            values = [(0,) * dimensions for _ in range(count)]
        if "sparse" in row:
            sparse = row["sparse"]
            number, indices = sparse["count"], sparse["indices"]
            require(type(number) is int and 0 <= number <= count and indices["componentType"] in (5121, 5123, 5125), "Sparse accessor index domain")
            raw_indices, index_view = self._view(indices["bufferView"])
            raw_values, value_view = self._view(sparse["values"]["bufferView"])
            require("byteStride" not in index_view and "byteStride" not in value_view, "Sparse values are tightly packed")
            index_fmt, index_size, _ = self.COMPONENTS[indices["componentType"]]
            io, vo = indices.get("byteOffset", 0), sparse["values"].get("byteOffset", 0)
            require(type(io) is int and type(vo) is int and min(io, vo) >= 0 and io % index_size == 0 and vo % scalar == 0 and io + number * index_size <= len(raw_indices) and vo + number * element <= len(raw_values), "Sparse accessor exceeds actual bytes")
            previous = -1
            for number_index in range(number):
                self.budget.charge(work=dimensions + 1)
                position = struct.unpack_from("<" + index_fmt, raw_indices, io + number_index * index_size)[0]
                require(previous < position < count, "Sparse indices must be unique, increasing and in bounds")
                values[position] = unpack(raw_values, vo + number_index * element)
                previous = position
        self.cache[index] = values
        return values

    def _standard_pointer(self, target):
        """Resolve only actual standard properties produced by Asterion's GLB interchange."""
        ext="KHR_animation_pointer"
        envelope=target.get("extensions",{}).get(ext)
        require(ext in self.document.get("extensionsUsed",[]) and set(target)=={"path","extensions"} and
            isinstance(envelope,dict) and set(envelope)=={"pointer"} and set(target["extensions"])=={ext},
            "Actual animation pointer must be a node-free declared extension channel")
        pointer=envelope["pointer"]
        require(isinstance(pointer,str) and len(pointer)<=256 and pointer.startswith("/") and "~" not in pointer,
            "Actual supported animation pointer must be a bounded canonical path")
        fields=pointer[1:].split("/")
        suffix=None
        if len(fields)>=3 and fields[0]=="materials":
            index_at=1
            suffix="/".join(fields[2:])
            profiles={
                "pbrMetallicRoughness/metallicFactor":(1,(1.,),0.,1.),
                "pbrMetallicRoughness/roughnessFactor":(1,(1.,),0.,1.),
                "pbrMetallicRoughness/baseColorFactor":(4,(1.,)*4,0.,1.),
                "pbrMetallicRoughness/baseColorTexture/extensions/KHR_texture_transform/offset":(2,(0.,0.),None,None),
                "extensions/KHR_materials_ior/ior":(1,(1.5,),1.,None),
                "extensions/KHR_materials_specular/specularFactor":(1,(1.,),0.,1.),
                "extensions/KHR_materials_specular/specularColorFactor":(3,(1.,)*3,0.,1.),
                "extensions/KHR_materials_clearcoat/clearcoatFactor":(1,(0.,),0.,1.),
                "extensions/KHR_materials_clearcoat/clearcoatRoughnessFactor":(1,(0.,),0.,1.),
                "alphaCutoff":(1,(0.5,),0.,None),"emissiveFactor":(3,(0.,)*3,0.,1.),
                "normalTexture/scale":(1,(1.,),None,None),"occlusionTexture/strength":(1,(1.,),0.,1.)}
            profile=profiles.get(suffix)
        elif len(fields)==5 and fields[:3]==["extensions","KHR_lights_punctual","lights"] and fields[4]=="color":
            index_at=3
            profile=(3,(1.,)*3,0.,1.)
        elif len(fields)==4 and fields[0]=="cameras" and fields[2:]==["perspective","yfov"]:
            index_at=1
            profile=(1,None,0.,math.pi)
        else:
            profile=None
        require(profile is not None,"Unknown conventional animated property cannot be treated as pose-equivalent")
        width,default,lo,hi=profile
        raw=fields[index_at]
        require(raw.isascii() and raw.isdecimal() and len(raw)<=9 and str(int(raw))==raw,
            "Actual animation property has noncanonical target index")
        cursor=self.document
        for i,field in enumerate(fields):
            self.budget.charge(work=1)
            if i==index_at:
                index=int(raw)
                require(isinstance(cursor,list) and index<len(cursor),"Actual animated property has no such target")
                cursor=cursor[index]
            else:
                require(isinstance(cursor,dict),"Actual animated property lost its standard parent")
                if i!=len(fields)-1:
                    require(field in cursor,"Actual animated property lost its standard parent")
                    cursor=cursor[field]
                else:
                    initial=cursor.get(field,default)
                    if type(initial) in (int,float):initial=(initial,)
                    require(isinstance(initial,(tuple,list)) and len(initial)==width and all(type(x) in (int,float) and math.isfinite(x) for x in initial),
                        "Actual standard property has invalid initial arity")
        return pointer,width,lo,hi

    def _animation_channels(self, animation, time):
        animations = self.document.get("animations", [])
        if animation is None:
            return {},{}
        require(type(animation) is int and 0 <= animation < len(animations) and math.isfinite(time), "Independent animation selection/time")
        clip = animations[animation]
        result,properties = {},{}
        for channel in clip["channels"]:
            self.budget.charge(work=1)
            index=channel.get("sampler")
            require(type(index) is int and 0<=index<len(clip["samplers"]),"Animation channel has no actual sampler")
            target, sampler = channel["target"], clip["samplers"][index]
            node, path = target.get("node"), target["path"]
            if path=="pointer":
                pointer,width,lo,hi=self._standard_pointer(target)
                require(pointer not in properties,"Animation has competing channels for one standard property")
                accessors=self.document["accessors"]
                for accessor,kind in ((sampler["input"],"SCALAR"),(sampler["output"],"SCALAR" if width==1 else f"VEC{width}")):
                    require(type(accessor) is int and 0<=accessor<len(accessors) and
                        accessors[accessor]["componentType"]==5126 and accessors[accessor]["type"]==kind and
                        not accessors[accessor].get("normalized"),"Actual standard property keys must use ordinary FLOAT arity")
            else:
                require(type(node) is int and 0 <= node < len(self.document.get("nodes", [])) and path in ("translation", "rotation", "scale", "weights"), "Actual animated target")
                require(path not in result.get(node, {}), "Animation has competing channels for one target")
            times = self.accessor(sampler["input"])
            require(times and all(len(row) == 1 and row[0] >= 0 for row in times) and all(a[0] < b[0] for a, b in zip(times, times[1:])), "Actual animation clock must be finite and strictly increasing")
            output = self.accessor(sampler["output"])
            interpolation = sampler.get("interpolation", "LINEAR")
            require(interpolation in ("STEP", "LINEAR", "CUBICSPLINE"), "Animation interpolation is not supported by this independent reader")
            factor = 3 if interpolation == "CUBICSPLINE" else 1
            if path == "weights":
                mesh = self.document["meshes"][self.document["nodes"][node]["mesh"]]
                width = len(mesh["primitives"][0].get("targets", []))
                require(width > 0 and len(output) == len(times) * factor * width and all(len(row) == 1 for row in output), "Morph animation actual scalar extent")
                output = [tuple(row[0] for row in output[start:start + width]) for start in range(0, len(output), width)]
            else:
                if path!="pointer":
                    width = 4 if path == "rotation" else 3
                require(len(output) == len(times) * factor and all(len(row) == width for row in output), "Animation actual vector extent")
            left = max(0, next((i - 1 for i, row in enumerate(times) if row[0] > time), len(times) - 1))
            right = min(left + 1, len(times) - 1)
            duration = times[right][0] - times[left][0]
            alpha = 0.0 if duration == 0 else min(1.0, max(0.0, (time - times[left][0]) / duration))
            if interpolation == "CUBICSPLINE":
                a, outgoing = output[left * 3 + 1:left * 3 + 3]
                incoming, b = output[right * 3:right * 3 + 2]
                t2, t3 = alpha * alpha, alpha * alpha * alpha
                value = tuple((2*t3 - 3*t2 + 1)*x + (t3 - 2*t2 + alpha)*duration*m + (-2*t3 + 3*t2)*y + (t3 - t2)*duration*n for x, m, y, n in zip(a, outgoing, b, incoming))
            elif interpolation == "STEP" or left == right:
                value = output[left]
            elif path == "rotation":
                a, b = normalized_quaternion(output[left]), normalized_quaternion(output[right])
                cosine = sum(x*y for x, y in zip(a, b))
                if cosine < 0:
                    b, cosine = tuple(-x for x in b), -cosine
                if cosine > 0.9995:
                    value = tuple((1-alpha)*x + alpha*y for x, y in zip(a, b))
                else:
                    angle = math.acos(min(1.0, cosine))
                    value = tuple((math.sin((1-alpha)*angle)*x + math.sin(alpha*angle)*y) / math.sin(angle) for x, y in zip(a, b))
            else:
                value = tuple((1-alpha)*x + alpha*y for x, y in zip(output[left], output[right]))
            if path=="pointer":
                require(all(math.isfinite(v) and (lo is None or v>=lo) and (hi is None or v<=hi) for v in value)
                    and (not pointer.endswith("/yfov") or 0.<value[0]<math.pi),"Actual sampled standard property is outside its bounded physical domain")
                self._retain(len(pointer)*4+width*48+512)
                properties[pointer]=list(value)
            else:
                result.setdefault(node, {})[path] = normalized_quaternion(value) if path == "rotation" else value
        return result,properties

    def _channels(self, animation, time):
        return self._animation_channels(animation,time)[0]

    def animated_properties(self, *, animation, time):
        """Independently sample actual decoded standard float channels, not a producer receipt."""
        return self._animation_channels(animation,time)[1]

    def materials(self, *, maximum_texture_pixels):
        """Inspect actual PBR channels and independently decode embedded images.

        The result preserves texture coordinate sets, sampler addressing and
        transforms. It certifies the byte-backed channels present in the
        conventional asset; photometric rendering is a separate observation.
        """
        from .conformance import decode_images
        require(type(maximum_texture_pixels) is int and maximum_texture_pixels >= 0, "An explicit independent texture pixel grant is required")
        materials, textures = self.document.get("materials", []), self.document.get("textures", [])
        images, samplers = self.document.get("images", []), self.document.get("samplers", [])
        decoded, output, pixels = {}, [], 0
        def finite_vector(value, count, label):
            require(isinstance(value, (tuple, list)) and len(value) == count and all(type(x) in (int, float) and math.isfinite(x) for x in value), label)
            return list(value)
        for identity, material in enumerate(materials):
            self.budget.charge(work=1)
            pbr = material.get("pbrMetallicRoughness", {})
            base = finite_vector(pbr.get("baseColorFactor", [1, 1, 1, 1]), 4, "Actual base color factor extent")
            emission = finite_vector(material.get("emissiveFactor", [0, 0, 0]), 3, "Actual emissive factor extent")
            metallic, roughness = pbr.get("metallicFactor", 1), pbr.get("roughnessFactor", 1)
            strength = material.get("extensions", {}).get("KHR_materials_emissive_strength", {}).get("emissiveStrength", 1)
            require(all(0 <= value <= 1 for value in [*base, *emission, metallic, roughness]) and math.isfinite(strength) and strength >= 0,
                    "Actual material factors leave their declared numeric domain")
            alpha = material.get("alphaMode", "OPAQUE")
            cutoff = material.get("alphaCutoff", 0.5)
            require(alpha in ("OPAQUE", "MASK", "BLEND") and math.isfinite(cutoff) and cutoff >= 0, "Actual material opacity domain")
            channels = {}
            for name, info in (("baseColor", pbr.get("baseColorTexture")), ("metallicRoughness", pbr.get("metallicRoughnessTexture")),
                               ("normal", material.get("normalTexture")), ("occlusion", material.get("occlusionTexture")), ("emissive", material.get("emissiveTexture"))):
                if info is None:
                    continue
                texture_id = info["index"]
                require(type(texture_id) is int and 0 <= texture_id < len(textures), "Actual material texture index")
                texture = textures[texture_id]
                image_id = texture["source"]
                require(type(image_id) is int and 0 <= image_id < len(images), "Actual texture image index")
                image = images[image_id]
                require("uri" not in image and image.get("mimeType") in ("image/png", "image/jpeg"), "Actual self-contained glTF image encoding")
                if image_id not in decoded:
                    raw, view = self._view(image["bufferView"])
                    require("byteStride" not in view, "Encoded image data cannot use a vertex stride")
                    # Bytes are copied only under a reservation; the decoder's
                    # returned pixel lease stays live through the observation.
                    self.budget.charge(reserve=len(raw))
                    try:
                        with decode_images(bytes(raw), self.budget, maximum_frames=1, maximum_pixels=maximum_texture_pixels - pixels) as actual:
                            frame = actual[0]
                            pixels += frame["width"] * frame["height"]
                            decoded[image_id] = {"image": image_id, "mime": image["mimeType"], "encodedSha256": sha256(raw).hexdigest(),
                                "rgbaSha256": frame["rgbaSha256"], "width": frame["width"], "height": frame["height"]}
                    finally:
                        self.budget.release(len(raw))
                transform = info.get("extensions", {}).get("KHR_texture_transform", {})
                coordinate = transform.get("texCoord", info.get("texCoord", 0))
                offset = finite_vector(transform.get("offset", [0, 0]), 2, "Actual UV offset")
                scale = finite_vector(transform.get("scale", [1, 1]), 2, "Actual UV scale")
                rotation = transform.get("rotation", 0)
                require(type(coordinate) is int and coordinate >= 0 and math.isfinite(rotation), "Actual texture coordinate selection/rotation")
                sampler = {}
                if "sampler" in texture:
                    selected = texture["sampler"]
                    require(type(selected) is int and 0 <= selected < len(samplers), "Actual sampler index")
                    sampler = samplers[selected]
                wrap_s, wrap_t = sampler.get("wrapS", 10497), sampler.get("wrapT", 10497)
                require(wrap_s in (33071, 33648, 10497) and wrap_t in (33071, 33648, 10497), "Actual sampler addressing mode")
                require(sampler.get("magFilter", 9729) in (9728, 9729) and sampler.get("minFilter", 9987) in (9728, 9729, 9984, 9985, 9986, 9987), "Actual sampler filter")
                modifier = info.get("scale", 1) if name == "normal" else info.get("strength", 1) if name == "occlusion" else 1
                require(math.isfinite(modifier) and (name != "occlusion" or 0 <= modifier <= 1), "Actual material channel modifier")
                channels[name] = {**decoded[image_id], "texture": texture_id, "texCoord": coordinate, "offset": offset, "scale": scale,
                                  "rotation": rotation, "modifier": modifier, "wrapS": wrap_s, "wrapT": wrap_t,
                                  "magFilter": sampler.get("magFilter"), "minFilter": sampler.get("minFilter")}
            output.append({"material": identity, "baseColorFactor": base, "metallicFactor": metallic, "roughnessFactor": roughness,
                "emissiveFactor": emission, "emissiveStrength": strength, "alphaMode": alpha, "alphaCutoff": cutoff,
                "doubleSided": material.get("doubleSided", False), "unlit": "KHR_materials_unlit" in material.get("extensions", {}), "channels": channels})
        for mesh in self.document.get("meshes", []):
            for primitive in mesh.get("primitives", []):
                if "material" not in primitive:
                    continue
                identity = primitive["material"]
                require(type(identity) is int and 0 <= identity < len(output), "Primitive actual material index")
                for channel in output[identity]["channels"].values():
                    require("TEXCOORD_" + str(channel["texCoord"]) in primitive["attributes"], "Actual material channel has no corresponding editable UV set")
        result = {"source": "actual conventional material channels and independently decoded embedded pixels", "materials": output,
                  "texturePixels": pixels, "materialRenderingObserved": False}
        self.budget.charge(output=len(canonical(result)))
        return result

    def pose(self, *, animation=None, time=0.0, overrides=None, weight_tolerance=1e-4, scene=None,
             include_geometry=False, uv_geometry_sets=()):
        """Return observations of actual posed geometry under a novel edit.

        ``overrides`` is the independent task's explicit local TRS/weight edit,
        not a producer-suggested pose. The editable source graph is preserved.
        """
        require(type(include_geometry) is bool, "Actual decoded geometry retention must be explicitly granted")
        require(isinstance(uv_geometry_sets, (list, tuple)) and len(uv_geometry_sets) <= 8
                and all(isinstance(value, str) and value in {f"TEXCOORD_{i}" for i in range(8)} for value in uv_geometry_sets)
                and len(set(uv_geometry_sets)) == len(uv_geometry_sets) and (include_geometry or not uv_geometry_sets),
                "Actual per-vertex UV retention requires explicit geometry and bounded unique chart sets")
        selected_uv = set(uv_geometry_sets)
        require(math.isfinite(weight_tolerance) and weight_tolerance >= 0, "Explicit finite skin weight tolerance is required")
        channels,properties = self._animation_channels(animation,time)
        nodes = self.document.get("nodes", [])
        scenes = self.document.get("scenes", [])
        scene = self.document.get("scene", 0) if scene is None else scene
        require(type(scene) is int and 0 <= scene < len(scenes), "Independent re-import needs an actual selected scene")
        active, pending = set(), list(scenes[scene].get("nodes", []))
        active_names={}
        while pending:
            self.budget.charge(work=1)
            index = pending.pop()
            require(type(index) is int and 0 <= index < len(nodes) and index not in active, "Selected scene repeats or escapes its hierarchy")
            active.add(index)
            pending.extend(nodes[index].get("children", []))
            name=nodes[index].get("name")
            if overrides and isinstance(name,str):
                self.budget.charge(work=1+len(name))
                if name not in active_names:
                    self._retain(256+4*len(name))
                active_names[name]=active_names.get(name,0)+1
        edited=[]
        for index, values in (overrides or {}).items():
            require(type(index) is int and 0 <= index < len(nodes) and isinstance(values,dict)
                    and set(values) <= {"translation", "rotation", "scale", "weights"},
                    "Independent pose edit escapes actual node roles")
            self.budget.charge(work=1+len(values))
            if values:
                name=nodes[index].get("name")
                name=name if isinstance(name,str) else None
                self._retain(512+4*len(name or "")+64*len(values))
                edited.append({"node":index,"name":name,"active":index in active,
                    "activeNameMatches":active_names.get(name,0),"properties":sorted(values)})
                channels.setdefault(index, {}).update(values)
        globals_ = {}
        for index in range(len(nodes)):
            stack, current = [], index
            while current not in globals_:
                stack.append(current)
                if current not in self.parents:
                    break
                current = self.parents[current]
            for current in reversed(stack):
                self.budget.charge(work=128)
                matrix = local_matrix(nodes[current], channels.get(current, {}))
                globals_[current] = multiply(globals_[self.parents[current]], matrix) if current in self.parents else matrix
        summaries, total_vertices, total_triangles = [], 0, 0
        for index, node in enumerate(nodes):
            if index not in active or "mesh" not in node:
                continue
            mesh = self.document["meshes"][node["mesh"]]
            skin = self.document.get("skins", [])[node["skin"]] if "skin" in node else None
            joint_matrices = []
            if skin is not None:
                joints = skin["joints"]
                require(joints and len(set(joints)) == len(joints) and all(j in globals_ for j in joints), "Actual skin joints are incomplete")
                inverse = self.accessor(skin["inverseBindMatrices"]) if "inverseBindMatrices" in skin else [identity()] * len(joints)
                require(len(inverse) == len(joints) and all(len(row) == 16 for row in inverse), "Inverse bind matrices differ from actual joints")
                for joint, matrix in zip(joints, inverse):
                    local = tuple(matrix[c*4+r] for r in range(4) for c in range(4))
                    joint_matrices.append(multiply(globals_[joint], local))
            for primitive_index, primitive in enumerate(mesh["primitives"]):
                attributes = primitive["attributes"]
                positions = self.accessor(attributes["POSITION"])
                require(all(len(row) == 3 for row in positions), "Actual positions are not vectors")
                for attribute, accessor in attributes.items():
                    require(len(self.accessor(accessor)) == len(positions), "Actual vertex attribute coverage differs: " + attribute)
                total_vertices += len(positions)
                require(total_vertices <= self.maximum_vertices, "Re-imported vertices exceed independent grant")
                indices = self.accessor(primitive["indices"]) if "indices" in primitive else [(i,) for i in range(len(positions))]
                require(all(len(row) == 1 and type(row[0]) is int and 0 <= row[0] < len(positions) for row in indices), "Actual topology index is outside the vertex array")
                mode = primitive.get("mode", 4)
                require(mode in (0, 1, 2, 3, 4, 5, 6), "Actual primitive mode")
                triangles = len(indices)//3 if mode == 4 else max(0, len(indices)-2) if mode in (5, 6) else 0
                require(mode != 4 or len(indices) % 3 == 0, "Triangle list is incomplete")
                total_triangles += triangles
                require(total_triangles <= self.maximum_triangles, "Re-imported topology exceeds independent grant")
                targets = primitive.get("targets", [])
                weights = channels.get(index, {}).get("weights", node.get("weights", mesh.get("weights", [0.0]*len(targets))))
                require(len(weights) == len(targets) and all(math.isfinite(value) for value in weights), "Actual morph weights/targets differ")
                deltas = [self.accessor(target["POSITION"]) if "POSITION" in target else None for target in targets]
                require(all(delta is None or len(delta) == len(positions) and all(len(row) == 3 for row in delta) for delta in deltas), "Actual morph position extent")
                joint_sets = sorted(name for name in attributes if name.startswith("JOINTS_"))
                weight_sets = sorted(name for name in attributes if name.startswith("WEIGHTS_"))
                require(skin is None or joint_sets and {name[7:] for name in joint_sets} == {name[8:] for name in weight_sets}, "Every actual joint set needs its corresponding full weight set")
                influence_sets = []
                if skin is not None:
                    suffixes = [name[7:] for name in joint_sets]
                    require(all(suffix.isdecimal() for suffix in suffixes) and {int(suffix) for suffix in suffixes} == set(range(len(suffixes))), "Actual skin support sets must be consecutive")
                    influence_sets = [(self.accessor(attributes[f"JOINTS_{n}"]), self.accessor(attributes[f"WEIGHTS_{n}"])) for n in range(len(suffixes))]
                lower, upper, observed = [math.inf]*3, [-math.inf]*3, sha256()
                if include_geometry:
                    self._retain(len(positions)*192 + len(indices)*48 + 1024)
                actual_positions = [] if include_geometry else None
                for vertex, position in enumerate(positions):
                    self.budget.charge(work=256 + len(weights)*12 + len(influence_sets)*256)
                    position = tuple(position[axis] + sum(weight*delta[vertex][axis] for weight, delta in zip(weights, deltas) if delta is not None) for axis in range(3))
                    if skin is None:
                        position = point(globals_[index], position)
                    else:
                        ids, values = [], []
                        for joints, skin_weights in influence_sets:
                            require(len(joints[vertex]) == len(skin_weights[vertex]) == 4, "Each actual skin support set must contain four components")
                            ids.extend(joints[vertex])
                            values.extend(skin_weights[vertex])
                        require(all(type(j) is int and 0 <= j < len(joint_matrices) for j in ids) and all(value >= 0 for value in values), "Actual skin influence domain")
                        total = sum(values)
                        require(total > 0 and abs(total-1.0) <= weight_tolerance, "Actual skin weights do not sum to one within frozen tolerance")
                        transformed = [point(joint_matrices[joint], position) for joint in ids]
                        position = tuple(sum(value*p[axis] for value, p in zip(values, transformed))/total for axis in range(3))
                    require(all(math.isfinite(value) for value in position), "Actual posed geometry overflowed")
                    observed.update(struct.pack("<ddd", *position))
                    if include_geometry:
                        actual_positions.append(list(position))
                    lower = [min(a, b) for a, b in zip(lower, position)]
                    upper = [max(a, b) for a, b in zip(upper, position)]
                topology = sha256()
                for row in indices:
                    topology.update(struct.pack("<Q", row[0]))
                summaries.append({"node": index, "primitive": primitive_index, "vertices": len(positions), "triangles": triangles,
                    "posedPositionSha256": observed.hexdigest(), "topologySha256": topology.hexdigest(), "bounds": [lower, upper] if positions else None,
                    "attributes": sorted(attributes), "morphTargets": len(targets), "skinJoints": len(joint_matrices), "skinInfluenceSets": len(influence_sets), "material": primitive.get("material")})
                if include_geometry:
                    summaries[-1]["mode"] = mode
                    summaries[-1]["actualPositions"] = actual_positions
                    summaries[-1]["actualIndices"] = [row[0] for row in indices]
                    # Read actual two-dimensional accessor values and retain
                    # compact, pose-independent chart evidence, not accessor names.
                    texcoords = {}
                    chart_geometry = {}
                    for attribute, accessor in attributes.items():
                        if not attribute.startswith("TEXCOORD_"):
                            continue
                        mapping = self.accessor(accessor)
                        require(len(mapping) == len(positions) and all(len(uv) == 2 for uv in mapping),
                                "Actual texture coordinate incidence or dimensionality differs from posed vertices")
                        if attribute in selected_uv:
                            self._retain(512 + len(mapping) * 160)
                            self.budget.charge(work=len(mapping) * 8 + 1)
                            chart_geometry[attribute] = [list(uv) for uv in mapping]
                        uv_digest = sha256()
                        for uv in mapping:
                            self.budget.charge(work=16)
                            uv_digest.update(struct.pack("<dd", *uv))
                        collapsed = 0
                        if mode == 4:
                            for offset in range(0, len(indices), 3):
                                self.budget.charge(work=24)
                                a,b,c = (mapping[indices[offset+k][0]] for k in range(3))
                                area = (b[0]-a[0])*(c[1]-a[1]) - (b[1]-a[1])*(c[0]-a[0])
                                require(math.isfinite(area), "Actual texture chart area is nonfinite")
                                collapsed += area == 0
                        self._retain(512 + len(attribute)*4)
                        texcoords[attribute] = {"wireSha256":uv_digest.hexdigest(),
                            "actualTriangles":triangles if mode == 4 else None, "collapsedTriangles":collapsed if mode == 4 else None}
                    summaries[-1]["actualTextureCoordinates"] = texcoords
                    if selected_uv:
                        summaries[-1]["actualUvGeometry"] = chart_geometry
        result = {"source": "actual independent GLB accessor, animation, morph and skin re-import", "animation": animation, "time": time, "scene": scene,
                "vertices": total_vertices, "triangles": total_triangles, "primitives": summaries, "materialCount": len(self.document.get("materials", [])),
                "materialSha256": sha256(canonical(self.document.get("materials", []))).hexdigest(),
                "animations": len(self.document.get("animations", [])), "nodes": len(nodes), "independentEditApplied": bool(edited)}
        if edited:
            result["independentEditNodes"]=edited
        if properties:
            result["animatedStandardProperties"]=properties
        self.budget.charge(output=len(canonical(result)))
        return result
