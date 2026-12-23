"""G11 ordinary E03 clean-use proof of editable geometry and portable GLB.

Independently unpack actual positions, oriented triangles, authored surface
vertex attributes, active face-to-material incidence, ordinary base material
factors, parent incidence and static rest transforms in the glTF scene. This
is not a proof of skinning, deformation, texture sampling, material rendering
or artistic quality.
"""
from __future__ import annotations

from dataclasses import replace
from hashlib import sha256
import math
from struct import pack, unpack_from

from .contracts import OwnedFault, digest
from .conformance import reserved, strict_json


KIND = "g11CleanGeometry"
OUTPUT = "g11-independent-clean-geometry"
MIME = "model/gltf-binary"


def _fail(message):
    raise OwnedFault("invalid_g11_clean_geometry", message)


def validate_step(step, capture, producer):
    if (not isinstance(step, dict) or set(step) != {"id", "file", "kind", "created", "geometry"}
            or step["kind"] != KIND or step["file"] != producer
            or step["created"] != {"observedStep": capture, "pointer": ""}):
        _fail("Clean Geometry selects its own independently read construction")
    geometry = step["geometry"]
    if not isinstance(geometry, dict) or set(geometry) != {
            "operation", "inputs", "seed", "glbArtifact", "maximumBytes", "maximumComponents",
            "maximumVertices", "maximumTriangles"}:
        _fail("Clean Geometry needs an ordinary operation, held-out brief and independent GLB limits")
    operation, inputs, label = (geometry[key] for key in ("operation", "inputs", "glbArtifact"))
    if (not isinstance(operation, str) or not operation.startswith("produce/") or operation == "produce/"
            or operation.count("/") != 1 or len(operation) > 256 or not isinstance(label, str) or not 0 < len(label) <= 256
            or any(type(geometry[key]) is not int or geometry[key] <= 0
                   for key in ("maximumBytes", "maximumComponents", "maximumVertices", "maximumTriangles"))
            or not isinstance(inputs, dict) or set(inputs) != {"instruction"}
            or not isinstance(inputs["instruction"], str) or not inputs["instruction"].strip()):
        _fail("Clean E03 uses its own standalone generation without any borrowed geometry, appearance or measured source")
    return geometry


def request(geometry, revision):
    return {"method": "nativeInvoke", "operation": geometry["operation"], "revision": revision, "seed": geometry["seed"],
            "inputs": {**geometry["inputs"], "revision": revision, "seed": geometry["seed"]}}


def _array(value):
    if not isinstance(value, list):
        _fail("Exact geometry requires an actual finite native or glTF array")
    return value


def _entry(roster, index):
    if type(index) is not int or not 0 <= index < len(roster) or not isinstance(roster[index], dict):
        _fail("GLB object reference lies outside its actual table")
    return roster[index]


def _position(value):
    if (not isinstance(value, list) or len(value) != 3
            or any(type(x) not in (int, float) or (type(x) is int and x.bit_length() > 128)
                   or not math.isfinite(x) or abs(x) > 3.4028234663852886e38 for x in value)):
        _fail("Native E03 position does not have a conventional finite f32 representation")
    return pack("<3f", *value)


def _oriented(face, extent):
    if not isinstance(face, (tuple, list)) or len(face) != 3 or any(type(i) is not int or not 0 <= i < extent for i in face):
        _fail("E03 has an invalid triangle incidence")
    a, b, c = face
    if a == b or b == c or c == a:
        _fail("E03 has an index-degenerate triangle")
    # Ignore its cyclic starting corner, not its winding or multiplicity.
    return min((a, b, c), (b, c, a), (c, a, b))


def _face_hash(faces, budget):
    budget.charge(work=len(faces) * (8 + len(faces).bit_length()))
    fingerprint = sha256(b"ASTERION/G11/clean-E03-oriented-faces/v1\0")
    for face in sorted(faces):
        fingerprint.update(pack("<3I", *face))
    return fingerprint.hexdigest()


_IDENTITY_TRANSLATION = [0.0, 0.0, 0.0]
_IDENTITY_ROTATION = [0.0, 0.0, 0.0, 1.0]
_IDENTITY_SCALE = [1.0, 1.0, 1.0]


def _f32_bytes(values, width):
    if (not isinstance(values, list) or len(values) != width
            or any(type(x) not in (int, float) or (type(x) is int and x.bit_length() > 128)
                   or not math.isfinite(x) or abs(x) > 3.4028234663852886e38 for x in values)):
        _fail("Native component data lacks a finite conventional f32 vector")
    return pack("<" + "f" * width, *values)


def _f32_vector(values, width):
    return list(unpack_from("<" + "f" * width, _f32_bytes(values, width)))


def _rest_transform(matrix, trs):
    if matrix is not None:
        if trs is not None:
            _fail("A component has competing matrix and TRS placement authority")
        values = _f32_vector(matrix, 16)
        if [values[i] for i in (3, 7, 11, 15)] != [0.0, 0.0, 0.0, 1.0]:
            _fail("Static component placement is not affine")
        return {"matrix": values}
    fields = trs or {}
    translation = _f32_vector(fields.get("translation", _IDENTITY_TRANSLATION), 3)
    rotation = _f32_vector(fields.get("rotation", _IDENTITY_ROTATION), 4)
    scale = _f32_vector(fields.get("scale", _IDENTITY_SCALE), 3)
    if abs(math.fsum(x*x for x in rotation) - 1.0) > 1e-5 or 0.0 in scale:
        _fail("Conventional component TRS must have unit rotation and nonsingular scales")
    # q and -q express the same static rotation. Canonicalizing this sign
    # never makes a different rotation, scale or translation pass.
    if next(value for value in rotation if value != 0.0) < 0:
        rotation = [-x for x in rotation]
    return {"translation": translation, "rotation": rotation, "scale": scale}


def _native_placement(part, identity):
    parent = part.get("parentComponent")
    if parent is not None and (not isinstance(parent, str) or not 0 < len(parent) <= 4096 or parent == part[identity]):
        _fail("Native E03 frame has no exact other parent component identity")
    matrix, flat, trs = (part.get(k) for k in ("transform", "flatNodeMatrix", "nodeTransform"))
    if matrix is not None:
        if identity != "id" or flat is not None:
            _fail("Native E03 contains competing or unsupported static affine authorities")
        if not isinstance(matrix, list) or len(matrix) != 4:
            _fail("Native component placement is not a four-by-four affine matrix")
        matrix = [value for row in matrix for value in _f32_vector(row, 4)]
        convention = part.get("matrixConvention")
        if convention in (None, "row-major"):
            matrix = [matrix[row*4+column] for column in range(4) for row in range(4)]
        elif convention != "column-major":
            _fail("A native affine transform lacks its matrix convention")
    if trs is not None:
        if (not isinstance(trs, dict) or trs.get("schema") != "asterion.native-component-trs/1"
                or not set(trs) <= {"schema", "translation", "rotation", "scale"} or len(trs) < 2):
            _fail("Native component placement lacks its exact typed local TRS authority")
    skinned = bool(part.get("joint_indices") if identity == "id" else part.get("joints"))
    morphing = any(bool(part.get(k)) for k in ("morphTargets", "morph_targets", "finalWorldDeformation"))
    return {"parentComponent": parent, "restTransform": _rest_transform(flat if flat is not None else matrix, trs),
            "deforming": skinned or morphing}


def _glb_placement(node, parent, mesh):
    if node.get("extensions") or mesh.get("extensions"):
        _fail("Unexamined GLB extensions can change the active component's placement")
    fields = {k: node[k] for k in ("translation", "rotation", "scale") if k in node}
    if "matrix" in node and node["matrix"] is None:
        _fail("Conventional component matrix is not an affine vector")
    morphing = "weights" in node or "weights" in mesh or any("targets" in row for row in mesh["primitives"])
    return {"parentComponent": parent, "restTransform": _rest_transform(node.get("matrix"), fields or None),
            "deforming": "skin" in node or morphing}


def _surface_width(semantic):
    if semantic == "NORMAL":
        return 3
    if semantic == "TANGENT" or semantic.startswith("COLOR_"):
        return 4
    if semantic.startswith("TEXCOORD_"):
        return 2
    _fail("Unknown independently compared surface attribute")


def _native_surface(part, identity, extent, budget):
    texcoords = part.get("texcoords")
    if identity == "id" and texcoords is None:
        texcoords = part.get("uvSets")
    colors = part.get("colors")
    if identity == "id" and isinstance(colors, list):
        colors = {"0": colors}
    uv0 = part.get("uv")
    normals, tangents = part.get("normals"), part.get("tangents")
    result = {}
    ordinary = (("TEXCOORD_0", uv0), ("NORMAL", normals), ("TANGENT", tangents))
    extra = 0
    for catalog in (texcoords, colors):
        if catalog is not None:
            if not isinstance(catalog, dict):
                _fail("Native indexed surface attributes have no typed set catalog")
            extra += len(catalog)
    with reserved(budget, 1024 + 512 * extra):
        def observe(semantic, data):
            width = _surface_width(semantic)
            if not isinstance(data, list) or len(data) != extent:
                _fail("Native surface attribute does not cover the exact component vertex domain")
            budget.charge(work=64 + extent * width * 4)
            h = sha256()
            for row in data:
                bits = _f32_bytes(row, width)
                if semantic.startswith("COLOR_") and not all(0 <= value <= 1 for value in unpack_from("<4f", bits)):
                    _fail("Native vertex colors exceed the portable channel domain")
                h.update(bits)
            result[semantic] = h.hexdigest()
        for semantic, data in ordinary:
            if data is not None and data != []:
                observe(semantic, data)
        for prefix, catalog in (("TEXCOORD_", texcoords), ("COLOR_", colors)):
            for name, data in (catalog or {}).items():
                if (not isinstance(name, str) or not 1 <= len(name) <= 20 or not name.isascii()
                        or not name.isdecimal() or str(int(name)) != name or int(name) >= 2**64):
                    _fail("Native indexed surface attributes need a canonical conventional set index")
                semantic = prefix + name
                if semantic == "TEXCOORD_0" and semantic in result:
                    # UV0 may have a legacy alias only if the two native f32
                    # views agree; the directly stored UV order is authoritative.
                    if not isinstance(data, list) or len(data) != extent:
                        _fail("The native direct UV and indexed UV0 domains disagree")
                    budget.charge(work=64 + extent * 16)
                    for direct, indexed in zip(uv0, data):
                        if _f32_vector(direct, 2) != _f32_vector(indexed, 2):
                            _fail("The native direct UV and indexed UV0 authorities disagree")
                else:
                    observe(semantic, data)
    return result


def _material_core(row, *, component=False):
    """Compare only conventional surface factors, never textures or extensions."""
    if not isinstance(row, dict):
        _fail("Material declaration is not an actual object")
    imported = row.get("gltf") if component else None
    if component and "gltf" in row and not isinstance(imported, dict):
        _fail("Native material lacks its declared ordinary material record")
    direct_component = component and imported is None
    source = imported if imported is not None else ({} if direct_component else row)
    pbr = source.get("pbrMetallicRoughness", {})
    if not isinstance(pbr, dict):
        _fail("Conventional base material factors must be a typed record")
    color = row.get("base_color") if component else None
    if direct_component and "base_color" not in row:
        color = row.get("baseColor")
    if component and ("base_color" in row or (direct_component and "baseColor" in row)):
        base = color
    else:
        base = pbr.get("baseColorFactor", [1.0, 1.0, 1.0, 1.0])
    metallic = row.get("metallic", pbr.get("metallicFactor", 0.0 if direct_component else 1.0)) if component else pbr.get("metallicFactor", 1.0)
    if metallic is None and direct_component:
        metallic = 0.0
    roughness = row.get("roughness", pbr.get("roughnessFactor", 1.0)) if component else pbr.get("roughnessFactor", 1.0)
    alpha_source = row if direct_component else source
    mode = alpha_source.get("alphaMode")
    name = row.get("id") if direct_component else source.get("name")
    if name is not None and (not isinstance(name, str) or len(name) > 4096):
        _fail("Material identity is not a bounded ordinary name")
    values = _f32_vector(base, 4)
    factors = _f32_vector([metallic, roughness, alpha_source.get("alphaCutoff", 0.5)], 3)
    if not all(0.0 <= value <= 1.0 for value in [*values, *factors[:2]]) or factors[2] < 0.0:
        _fail("Ordinary material factors exceed their unit domain")
    if mode is None:
        # Component projection infers BLEND from the authored alpha before
        # conversion to conventional factors. Ordinary glTF defaults to OPAQUE.
        mode = "BLEND" if direct_component and base[3] < 1.0 else "OPAQUE"
    double_sided = alpha_source.get("doubleSided", False)
    if mode not in ("OPAQUE", "MASK", "BLEND") or type(double_sided) is not bool:
        _fail("Material lacks its actual alpha or facing behavior")
    return {"name": name, "baseColor": values, "metallic": factors[0], "roughness": factors[1],
            "alphaMode": mode, "alphaCutoff": factors[2], "doubleSided": double_sided}


def _partition_pins(groups, material_at, budget):
    result = {}
    for slot, faces in groups.items():
        budget.charge(work=256)
        material = None if slot is None else material_at(slot)
        if material is not None and material["name"] is not None:
            budget.charge(work=len(material["name"]))
        result["default" if slot is None else str(slot)] = {
            "triangles": len(faces), "faceSha256": _face_hash(faces, budget), "material": material}
    return result


def _native_material_partitions(part, position, faces, palette, names, inline, original_count, budget):
    assignments = part.get("faceMaterials")
    default = part.get("material")
    if isinstance(default, dict) and position in inline:
        default = inline[position]
    elif isinstance(default, str):
        if default not in names:
            _fail("Native component does not name an original palette entry")
        default = names[default]
    elif default is not None and (type(default) is not int or not 0 <= default < original_count):
        _fail("Native component default material escapes its original palette")
    if assignments is not None and (not isinstance(assignments, list) or len(assignments) != len(faces)):
        _fail("Native face assignments do not cover the exact triangle domain")
    groups = {}
    for i, face in enumerate(faces):
        budget.charge(work=24)
        slot = default if assignments is None else assignments[i]
        if assignments is not None and (type(slot) is not int or not 0 <= slot < original_count):
            _fail("Native face material index escapes its original palette")
        groups.setdefault(slot, []).append(face)
    return _partition_pins(groups, lambda slot: palette[slot], budget)


def native_geometry(asset, scope, budget):
    if not isinstance(asset, dict):
        _fail("Actual E03 construction carries no editable native asset")
    if "components" in asset and "parts" in asset:
        _fail("E03 native geometry has competing component rosters")
    if "components" in asset:
        rows, identity = _array(asset["components"]), "id"
    elif "parts" in asset:
        rows, identity = _array(asset["parts"]), "name"
    else:
        _fail("Actual E03 standalone generation must preserve its metric native components")
    if not 0 < len(rows) <= scope["maximumComponents"]:
        _fail("Native component count escaped the frozen grant")
    authored_palette = _array(asset.get("materials", []))
    result, total_vertices, total_faces = {}, 0, 0
    original_count = len(authored_palette)
    with reserved(budget, 4096 + 2048 * len(rows) + 1024 * (original_count + len(rows))):
        palette, names, inline = [], {}, {}
        def append_material(row, index):
            budget.charge(work=256)
            core = _material_core(row, component=identity == "id")
            palette.append(core)
            name = core["name"]
            if name is not None and index < original_count:
                budget.charge(work=len(name))
                names.setdefault(name, index)

        for index, material in enumerate(authored_palette):
            append_material(material, index)
        if identity == "id":
            for index, part in enumerate(rows):
                if isinstance(part, dict) and isinstance(part.get("material"), dict):
                    inline[index] = len(palette)
                    append_material(part["material"], len(palette))

        for index, part in enumerate(rows):
            name = part.get(identity) if isinstance(part, dict) else None
            if not isinstance(name, str) or not 0 < len(name) <= 4096 or name in result:
                _fail("E03 native components need unique exact identities")
            vertices = _array(part.get("vertices"))
            faces = _array(part.get("triangles") if identity == "id" else part.get("faces"))
            total_vertices += len(vertices)
            total_faces += len(faces)
            if (not 3 <= len(vertices) <= 2**32-1 or not faces
                    or total_vertices > scope["maximumVertices"] or total_faces > scope["maximumTriangles"]):
                _fail("Native geometry escaped independently frozen vertex or triangle limits")
            budget.charge(work=len(vertices) * 12 + len(faces) * 12 + 128)
            positions = sha256()
            for row in vertices:
                positions.update(_position(row))
            maximum_partitions = min(len(faces), original_count + 2)
            with reserved(budget, 4096 + 256 * len(faces) + 768 * maximum_partitions):
                oriented = [_oriented(face, len(vertices)) for face in faces]
                triangles = _face_hash(oriented, budget)
                face_materials = _native_material_partitions(part, index, oriented, palette, names, inline, original_count, budget)
            result[name] = {"vertices": len(vertices), "triangles": len(faces), "positionSha256": positions.hexdigest(),
                            "orientedIncidenceSha256": triangles, "placement": _native_placement(part, identity),
                            "authoredSurfaceAttributes": _native_surface(part, identity, len(vertices), budget),
                            "faceMaterialPartitions": face_materials}
        # The independent conventional graph below must be a forest. Require
        # every declared native parent to be present in the exact mesh roster,
        # not a hidden package object or invented transform carrier.
        if any(pin["placement"]["parentComponent"] is not None and pin["placement"]["parentComponent"] not in result
               for pin in result.values()):
            _fail("Native E03 component depends on an unobserved parent")
    return result


def _glb_extent(raw):
    if len(raw) < 28 or raw[:4] != b"glTF" or unpack_from("<II", raw, 4) != (2, len(raw)):
        _fail("GLB lacks its exact self-contained version and extent")
    json_bytes, json_type = unpack_from("<II", raw, 12)
    start_bin = 20 + json_bytes
    if json_type != 0x4e4f534a or not json_bytes or json_bytes % 4 or start_bin + 8 > len(raw):
        _fail("GLB has no bounded JSON document")
    bin_bytes, bin_type = unpack_from("<II", raw, start_bin)
    if bin_type != 0x004e4942 or not bin_bytes or bin_bytes % 4 or start_bin + 8 + bin_bytes != len(raw):
        _fail("GLB has no exact complete embedded binary chunk")
    return start_bin, bin_bytes


def _accessor(doc, index, available, count_limit, kind, components):
    row = _entry(_array(doc.get("accessors")), index)
    view = _entry(_array(doc.get("bufferViews")), row.get("bufferView"))
    component = row.get("componentType")
    widths = {5121: 1, 5123: 2, 5125: 4, 5126: 4}
    count = row.get("count")
    start, size, offset = view.get("byteOffset", 0), view.get("byteLength"), row.get("byteOffset", 0)
    if (type(component) is not int or component not in components or row.get("type") != kind
            or any(type(x) is not int for x in (count, start, size, offset, view.get("buffer")))
            or row.get("normalized", False) is not False or row.get("sparse") is not None
            or row.get("extensions") or view.get("extensions") or view["buffer"] != 0 or not 0 < count <= count_limit
            or not 0 <= start < start + size <= available or not 0 <= offset < size):
        _fail("GLB lacks a conforming exact embedded position or index accessor")
    width = widths[component]
    packed = width * {"SCALAR": 1, "VEC2": 2, "VEC3": 3, "VEC4": 4}[kind]
    stride = view.get("byteStride", packed)
    if (type(stride) is not int or (kind == "SCALAR" and stride != packed)
            or not packed <= stride <= 252 or stride % width or (start + offset) % width
            or offset + (count - 1) * stride + packed > size):
        _fail("GLB accessor stride or packed extent escapes its embedded buffer view")
    return start + offset, stride, count, component


def _scene_meshes(doc, maximum, budget):
    meshes, nodes, scenes = (_array(doc.get(k)) for k in ("meshes", "nodes", "scenes"))
    if not 0 < len(meshes) <= maximum or not nodes:
        _fail("GLB has no bounded active mesh roster")
    with reserved(budget, 4096 + 512 * len(nodes) + 256 * len(meshes)):
        visited, used = set(), set()
        roots = _array(_entry(scenes, doc.get("scene")).get("nodes"))
        if not 0 < len(roots) <= len(nodes):
            _fail("GLB active scene roots do not fit the actual node roster")
        queue = [(index, None, 0) for index in reversed(roots)]
        result = {}
        while queue:
            budget.charge(work=64)
            node_index, parent_index, depth = queue.pop()
            if depth > 256:
                _fail("GLB static component hierarchy escaped the bounded independent depth")
            node = _entry(nodes, node_index)
            if node_index in visited:
                _fail("GLB scene contains shared or cyclic presentation nodes")
            visited.add(node_index)
            children = _array(node.get("children", []))
            if len(queue) + len(children) > len(nodes) - len(visited):
                _fail("GLB scene node incidence is not a bounded tree")
            queue.extend((child, node_index, depth+1) for child in reversed(children))
            if "mesh" not in node:
                continue
            index = node["mesh"]
            mesh = _entry(meshes, index)
            name = node.get("name")
            if (index in used or not isinstance(name, str) or not 0 < len(name) <= 4096
                    or name in result or mesh.get("name") != name):
                _fail("Actual GLB component is repeated or lost its native mesh/node identity")
            parent = None
            if parent_index is not None:
                parent_node = _entry(nodes, parent_index)
                parent = parent_node.get("name")
                if "mesh" not in parent_node or parent not in result:
                    _fail("GLB component is attached to a non-native or unobserved parent frame")
            used.add(index)
            result[name] = (mesh, node, parent)
        if len(used) != len(meshes):
            _fail("GLB contains geometry that is not actually reachable from its active scene")
        return result


def independently_observe_glb(raw, expected, scope, budget):
    if not isinstance(expected, dict) or not 0 < len(expected) <= scope["maximumComponents"]:
        _fail("Retained native geometry has no bounded component observations")
    total_vertices = total_triangles = 0
    for name, pins in expected.items():
        budget.charge(work=64)
        if (not isinstance(name, str) or not isinstance(pins, dict)
                or set(pins) != {"vertices", "triangles", "positionSha256", "orientedIncidenceSha256", "placement",
                                 "authoredSurfaceAttributes", "faceMaterialPartitions"}
                or not isinstance(pins["authoredSurfaceAttributes"], dict)
                or not isinstance(pins["faceMaterialPartitions"], dict)
                or any(type(pins[k]) is not int or pins[k] <= 0 for k in ("vertices", "triangles"))):
            _fail("Retained native geometry has malformed independent pins")
        total_vertices += pins["vertices"]
        total_triangles += pins["triangles"]
        if total_vertices > scope["maximumVertices"] or total_triangles > scope["maximumTriangles"]:
            _fail("Retained native geometry escaped its frozen aggregate extent")
    json_end, binary_bytes = _glb_extent(raw)
    with reserved(budget, (json_end - 20) * 32 + 8192 + 2048 * len(expected)):
        doc = strict_json(raw[20:json_end], budget)
        asset = doc.get("asset") if isinstance(doc, dict) else None
        if not isinstance(asset, dict) or asset.get("version") != "2.0":
            _fail("GLB embedded document does not use glTF 2.0")
        buffers = _array(doc.get("buffers"))
        if (len(buffers) != 1 or not isinstance(buffers[0], dict) or "uri" in buffers[0]
                or type(buffers[0].get("byteLength")) is not int
                or not max(1, binary_bytes - 3) <= buffers[0]["byteLength"] <= binary_bytes):
            _fail("GLB geometry requires a single entirely embedded buffer")
        available = buffers[0]["byteLength"]
        materials = _array(doc.get("materials", []))
        binary = memoryview(raw)[json_end + 8:]
        meshes = _scene_meshes(doc, scope["maximumComponents"], budget)
        if set(meshes) != set(expected):
            _fail("Active conventional GLB component identities differ from the actual native asset")
        result = {}
        for name, (mesh, node, parent) in meshes.items():
            pins = expected[name]
            primitives = _array(mesh.get("primitives"))
            if not 0 < len(primitives) <= pins["triangles"]:
                _fail("GLB has no complete conventional triangle partition")
            position = None
            faces = []
            authored = pins["authoredSurfaceAttributes"]
            projections, partitions = {}, {}
            maximum_partitions = min(len(primitives), len(materials) + 1)
            with reserved(budget, 4096 + 256 * pins["triangles"] + 512 * len(authored) + 768 * maximum_partitions):
                for primitive in primitives:
                    attributes = primitive.get("attributes") if isinstance(primitive, dict) else None
                    if (not isinstance(attributes, dict) or primitive.get("mode", 4) != 4 or primitive.get("extensions")):
                        _fail("GLB primitive must expose ordinary independently decoded indexed triangles")
                    projection = _accessor(doc, attributes.get("POSITION"), available, pins["vertices"], "VEC3", {5126})
                    if position is not None and projection != position:
                        _fail("GLB material parts do not share the exact same component position domain")
                    position = projection
                    budget.charge(work=len(attributes) * 8 + len(authored) * 32)
                    for key in attributes:
                        if ((key.startswith(("COLOR_", "TEXCOORD_")) or key == "TANGENT") and key not in authored):
                            _fail("GLB introduces an unobserved surface attribute set")
                    for semantic in authored:
                        width = _surface_width(semantic)
                        slot = _accessor(doc, attributes.get(semantic), available, pins["vertices"], f"VEC{width}", {5126})
                        if slot[2] != position[2] or (semantic in projections and projections[semantic] != slot):
                            _fail("GLB surface data loses its exact vertex or material-partition domain")
                        projections[semantic] = slot
                    slot = primitive.get("material")
                    if "material" in primitive:
                        _entry(materials, slot)
                    incidence = partitions.setdefault(slot, [])
                    at, stride, count, component = _accessor(doc, primitive.get("indices"), available,
                        3 * (pins["triangles"] - len(faces)), "SCALAR", {5121, 5123, 5125})
                    if count % 3:
                        _fail("GLB triangle indices have an incomplete final face")
                    code = {5121: "<3B", 5123: "<3H", 5125: "<3I"}[component]
                    budget.charge(work=count * 8)
                    for i in range(0, count, 3):
                        face = _oriented(unpack_from(code, binary, at + i * stride), position[2])
                        faces.append(face)
                        incidence.append(face)
                face_materials = _partition_pins(partitions, lambda slot: _material_core(_entry(materials, slot)), budget)
                if face_materials != pins["faceMaterialPartitions"]:
                    _fail("GLB face-to-material incidence or ordinary material factors differ from native E03")
                at, stride, count, _ = position
                if count != pins["vertices"] or len(faces) != pins["triangles"]:
                    _fail("GLB drops native vertices or oriented face incidences")
                budget.charge(work=count * 12)
                positions = sha256()
                for i in range(count):
                    begin = at + i * stride
                    values = unpack_from("<3f", binary, begin)
                    if not all(map(math.isfinite, values)):
                        _fail("Independent GLB has nonfinite positions")
                    positions.update(binary[begin:begin + 12])
                surface = {}
                for semantic, (at, stride, count, _) in projections.items():
                    width = _surface_width(semantic)
                    form = "<" + "f" * width
                    budget.charge(work=count * width * 4)
                    output = sha256()
                    for i in range(count):
                        begin = at + i * stride
                        if not all(map(math.isfinite, unpack_from(form, binary, begin))):
                            _fail("Independent GLB has nonfinite authored surface attributes")
                        output.update(binary[begin:begin + 4*width])
                    surface[semantic] = output.hexdigest()
                if surface != authored:
                    _fail("GLB surface attributes disagree with exact native UV, color, normal or tangent samples")
                placement = _glb_placement(node, parent, mesh)
                if placement != pins["placement"]:
                    _fail("Active conventional GLB parent, rest pose or deformation mode does not match native E03")
                summary = {"vertices": count, "triangles": len(faces), "positionSha256": positions.hexdigest(),
                           "orientedIncidenceSha256": _face_hash(faces, budget), "placement": placement,
                           "authoredSurfaceAttributes": surface, "faceMaterialPartitions": face_materials}
                if summary != pins:
                    _fail("Independent GLB local positions or oriented triangle multiplicities differ from native E03")
                result[name] = summary
        # Equality of the parent forest and local affine maps implies equality
        # of every composed world map. It proves placement of the actual
        # decoded static vertices, not skin/morph evaluation or motion.
        static = not doc.get("animations") and not any(pin["placement"]["deforming"] for pin in result.values())
        return {"actualComponents": result, "componentRestPlacementEstablished": True,
                "authoredSurfaceAttributeParityEstablished": any(row["authoredSurfaceAttributes"] for row in result.values()),
                "materialIncidenceAndBaseFactorsEstablished":
                    any(any(key != "default" for key in row["faceMaterialPartitions"]) for row in result.values()),
                "worldPlacementEstablished": static, "materialAndRigEquivalenceEstablished": False}


def capture_geometry(native, geometry, runner, role, artifacts, source_pin):
    result = native.get("result")
    if not isinstance(result, dict) or result.get("state") != "unaccepted-candidate":
        _fail("No actual ordinary E03 construction was returned")
    assets, objects, outputs = (result.get(key) for key in ("artifacts", "objects", "outputs"))
    if (not isinstance(assets, list) or len(assets) != 1 or not isinstance(objects, list) or not 2 <= len(objects) <= 3
            or not isinstance(outputs, list) or len(outputs) != 1 or not all(isinstance(row, dict) for row in [*objects, *assets])):
        _fail("Ordinary E03 must expose an actual editable native scene and one portable GLB")
    output = next((row for row in objects if row.get("id") == outputs[0] and row.get("type") == "media:mesh"), None)
    construction = next((row for row in objects if row.get("id") == result.get("construction")
                         and row.get("type") == "owned:E03-construction"), None)
    if output is None or construction is None or not isinstance(output.get("payload"), dict) or not isinstance(construction.get("payload"), dict):
        _fail("Actual E03 omitted its editable geometry and native construction binding")
    shown, body, export = output["payload"], construction["payload"], assets[0]
    asset = body.get("asset")
    if (not isinstance(asset, dict) or asset.get("lengthUnit") != "m" or body.get("surfaceProducer") != geometry["operation"]
            or body.get("learnedProposalUsed") is not True or body.get("directOriginalDepthConstruction") is not False
            or body.get("epistemic") != "original-construction" or body.get("seed") != geometry["seed"]
            or not isinstance(body.get("referenceObservations"), list) or any(row is not None for row in body["referenceObservations"]) or body.get("depthSources") != [] or body.get("importedGeometry") is not None
            or shown.get("title") != geometry["inputs"]["instruction"] or shown.get("reconstructionStatus") != "original-construction"
            or shown.get("nativeStateRetained") is not True or shown.get("construction") != construction["id"]
            or any(shown.get(key) != asset.get(key) for key in ("components", "parts", "materials"))
            or export.get("construction") != construction["id"] or shown.get("resource") != export.get("id")
            or shown.get("mime") != MIME or export.get("mime") != MIME):
        _fail("Actual E03 did not construct the requested independent original metric geometry")
    native_mesh = native_geometry(asset, geometry, runner.budget)
    encoded = export.get("bytes")
    octets = encoded.get("nativeBytes") if isinstance(encoded, dict) else None
    maximum = min(geometry["maximumBytes"], runner.grant.output_bytes, runner.grant.read_bytes)
    identity = geometry["glbArtifact"]
    if not isinstance(octets, list) or not 0 < len(octets) <= maximum or identity in artifacts:
        _fail("Ordinary GLB escaped the exact independent artifact grant")
    runner.budget.charge(work=len(octets))
    if any(type(octet) is not int or not 0 <= octet <= 255 for octet in octets):
        _fail("Actual E03 portable export returned malformed byte values")
    with reserved(runner.budget, 4096 + len(octets) * 2):
        raw = bytes(octets)
        fingerprint = sha256(raw).hexdigest()
        if fingerprint != export.get("sha256"):
            _fail("Actual GLB differs from its export digest")
        physical = runner._capture(raw, identity=identity, role=role, media_type=MIME)
        artifacts[identity] = replace(physical, namespace=source_pin[0], revision=source_pin[1])
    return {"artifact": identity, "sha256": fingerprint, "bytes": len(octets), "nativeGeometry": native_mesh,
            "instruction": geometry["inputs"]["instruction"], "artisticAcceptanceEstablished": False}


def observe_retained(outcome, route, budget):
    geometry = route["geometry"]
    row = outcome.native_state.get("steps", {}).get(route["clean"], {})
    created = outcome.native_state.get("steps", {}).get(route["capture"], {}).get("result", {})
    result, proof = row.get("result", {}), row.get("observation", {})
    observed, revision = result.get("geometryObservation", {}), result.get("revision")
    artifact = outcome.outputs.get(geometry["glbArtifact"])
    if (result.get("namespace") != route["namespace"] or revision != created.get("revision")
            or result.get("profile") != "E03" or result.get("sourceSha256") != created.get("sha256")
            or result.get("creatorActive") is not False or result.get("ordinaryReadOnlyOpening") is not True
            or proof.get("operation") != KIND or proof.get("source") != route["capture"] or proof.get("actualNativeDispatch") is not True
            or proof.get("requestDigest") != digest(request(geometry, revision)) or artifact is None or artifact.media_type != MIME
            or (artifact.namespace, artifact.revision) != (route["namespace"], revision)
            or observed.get("artifact") != geometry["glbArtifact"] or observed.get("sha256") != artifact.sha256
            or observed.get("bytes") != artifact.size or not 0 < artifact.size <= geometry["maximumBytes"]
            or observed.get("instruction") != geometry["inputs"]["instruction"]
            or observed.get("artisticAcceptanceEstablished") is not False):
        _fail("Retained GLB does not match the actual captured producer and frozen held-out brief")
    with outcome.sources.read(artifact, budget) as raw:
        conventional = independently_observe_glb(raw, observed.get("nativeGeometry"), geometry, budget)
    return {**result, "dispatch": proof, "independentGeometry": conventional}
