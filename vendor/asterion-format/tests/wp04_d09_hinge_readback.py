"""Independent authored D09 conventional joint edit instrument.

The caller supplies actual GLB bytes from the E03 future fixture and the
owner's frozen geometry/currentness expectations. This file is not a native
realization or an E03 dependency.
"""
from io import BytesIO
import json
import struct

GLB_JSON = 0x4E4F534A
GLB_BIN = 0x004E4942


def _chunks(raw):
    magic, version, declared = struct.unpack_from("<4sII", raw)
    assert (magic, version, declared) == (b"glTF", 2, len(raw))
    result = []
    at = 12
    while at < len(raw):
        n, kind = struct.unpack_from("<II", raw, at)
        at += 8
        assert n % 4 == 0 and n <= len(raw) - at
        result.append((kind, raw[at:at + n]))
        at += n
    assert at == len(raw) and result[0][0] == GLB_JSON
    assert [kind for kind, _ in result].count(GLB_JSON) == 1
    return result


def _document(chunks):
    document = json.loads(chunks[0][1].decode("utf-8"))
    bins = [body for kind, body in chunks if kind == GLB_BIN]
    assert len(bins) == 1
    return document, bins[0]


def _rewrite(chunks, document):
    body = json.dumps(document, separators=(",", ":"), allow_nan=False).encode("utf-8")
    body += b" " * (-len(body) % 4)
    changed = [(GLB_JSON, body), *chunks[1:]]
    return struct.pack("<4sII", b"glTF", 2, 12 + sum(8 + len(p) for _, p in changed)) + b"".join(
        struct.pack("<II", len(p), kind) + p for kind, p in changed)


def _accessor(np, doc, raw, index):
    types = {5121: "u1", 5123: "<u2", 5125: "<u4", 5126: "<f4"}
    extent = {"SCALAR": 1, "VEC3": 3, "VEC4": 4, "MAT4": 16}
    field = doc["accessors"][index]
    assert "sparse" not in field
    view = doc["bufferViews"][field["bufferView"]]
    assert view["buffer"] == 0
    kind = np.dtype(types[field["componentType"]])
    count, width = field["count"], extent[field["type"]]
    start = view.get("byteOffset", 0)
    offset = field.get("byteOffset", 0)
    stride = view.get("byteStride", kind.itemsize * width)
    assert count > 0 and stride >= kind.itemsize * width
    length = offset + (count - 1) * stride + kind.itemsize * width
    assert 0 <= offset < length <= view["byteLength"] and start + length <= len(raw)
    values = np.ndarray((count, width), dtype=kind, buffer=raw, offset=start + offset,
                        strides=(stride, kind.itemsize))
    if field.get("normalized"):
        assert kind.kind == "u"
        values = values.astype(float) / np.iinfo(kind).max
    return values


def _rotation(np, axis, theta):
    x, y, z = np.asarray(axis, dtype=float)
    skew = np.asarray([[0., -z, y], [z, 0., -x], [-y, x, 0.]])
    return np.eye(3) + np.sin(theta) * skew + (1. - np.cos(theta)) * (skew @ skew)


def _local_matrix(np, node):
    if "matrix" in node:
        assert not any(key in node for key in ("translation", "rotation", "scale"))
        return np.asarray(node["matrix"], dtype=float).reshape((4, 4), order="F")
    x, y, z, w = node.get("rotation", [0., 0., 0., 1.])
    q = np.asarray([x, y, z], dtype=float)
    root = np.linalg.norm(np.asarray([x, y, z, w], dtype=float))
    assert abs(root - 1.) < 1e-5
    q /= root
    norm = np.linalg.norm(q)
    matrix = np.eye(4)
    if norm != 0.:
        axis = q / norm
        matrix[:3, :3] = _rotation(np, axis, 2 * np.arctan2(norm, w / root))
    matrix[:3, :3] *= np.asarray(node.get("scale", [1., 1., 1.]))
    matrix[:3, 3] = node.get("translation", [0., 0., 0.])
    return matrix


def _world(np, doc):
    result = {}
    pending = [(node, np.eye(4)) for node in doc["scenes"][doc["scene"]]["nodes"]]
    while pending:
        i, parent = pending.pop()
        assert i not in result
        result[i] = parent @ _local_matrix(np, doc["nodes"][i])
        pending.extend((child, result[i]) for child in doc["nodes"][i].get("children", []))
    return result


def _mesh_position(np, doc, raw, world, node):
    record = doc["nodes"][node]
    result = []
    for primitive in doc["meshes"][record["mesh"]]["primitives"]:
        attributes = primitive["attributes"]
        xyz = _accessor(np, doc, raw, attributes["POSITION"]).astype(float)
        native = np.column_stack((xyz, np.ones(len(xyz))))
        if "skin" not in record:
            points = native @ world[node].T
        else:
            skin = doc["skins"][record["skin"]]
            inverse = _accessor(np, doc, raw, skin["inverseBindMatrices"]).reshape((-1, 4, 4)).transpose(0, 2, 1)
            assert len(inverse) == len(skin["joints"])
            joint_world = np.asarray([world[id_] for id_ in skin["joints"]])
            transforms = joint_world @ inverse
            points = np.zeros_like(native)
            weights = np.zeros(len(native))
            seen = set()
            for field, a in attributes.items():
                if not field.startswith("JOINTS_"):
                    continue
                suffix = field[7:]
                seen.add(suffix)
                ids = _accessor(np, doc, raw, a)
                coefficients = _accessor(np, doc, raw, attributes["WEIGHTS_" + suffix]).astype(float)
                assert np.issubdtype(ids.dtype, np.integer)
                assert coefficients.shape == ids.shape and ids.shape[0] == len(native)
                assert np.all(ids < len(transforms)) and np.all(coefficients >= 0.)
                for k in range(ids.shape[1]):
                    points += np.einsum("nij,nj->ni", transforms[ids[:, k]], native) * coefficients[:, k, None]
                    weights += coefficients[:, k]
            assert seen and seen == {key[8:] for key in attributes if key.startswith("WEIGHTS_")}
            assert np.allclose(weights, 1., rtol=0., atol=1e-5)
        assert np.isfinite(points).all() and np.allclose(points[:, 3], 1., rtol=0., atol=1e-5)
        result.append(points[:, :3])
    return np.concatenate(result)


def _named_active_node(doc, world, identity):
    matches = [i for i in world if doc["nodes"][i].get("name") == identity]
    assert len(matches) == 1
    return matches[0]


def _active_triangles(np, doc, raw, world, node):
    """Decode world positions and conventional primitive triangle incidence."""
    record = doc["nodes"][node]
    primitives = doc["meshes"][record["mesh"]]["primitives"]
    vertices = _mesh_position(np, doc, raw, world, node)
    base, faces = 0, []
    for primitive in primitives:
        assert primitive.get("mode", 4) == 4
        count = doc["accessors"][primitive["attributes"]["POSITION"]]["count"]
        if "indices" in primitive:
            indices = _accessor(np, doc, raw, primitive["indices"])
            assert indices.shape[1] == 1 and np.issubdtype(indices.dtype, np.integer)
            indices = indices.reshape(-1)
        else:
            indices = np.arange(count)
        assert count > 0 and len(indices) > 0 and len(indices) % 3 == 0
        assert np.all(indices >= 0) and np.all(indices < count)
        faces.extend(base+indices.astype(np.int64).reshape(-1, 3))
        base += count
    assert len(vertices) == base and faces
    return vertices, np.asarray(faces)


def _line_projected_minimum(np, triangles):
    """Distance from the axis to the union of actual projected triangles."""
    distance = np.inf
    z = np.zeros(2)
    cross = lambda x, y: float(x[0]*y[1]-x[1]*y[0])
    for a,b,c in triangles:
        edges = ((a,b),(b,c),(c,a))
        side = [cross(v-u,z-u) for u,v in edges]
        area = cross(b-a,c-a)
        if area != 0 and (all(x >= 0 for x in side) if area > 0 else all(x <= 0 for x in side)):
            return 0.
        for u,v in edges:
            direction = v-u
            denominator = float(direction @ direction)
            projection = float(np.clip(-float(u @ direction)/denominator,0.,1.)) if denominator else 0.
            distance = min(distance,float(np.linalg.norm(u+projection*direction)))
    return distance


def verify_world_radial_clearance(raw, truth):
    import numpy as np
    doc, payload = _document(_chunks(raw))
    world = _world(np,doc)
    outer = _named_active_node(doc,world,truth["outerComponent"])
    inner = _named_active_node(doc,world,truth["innerComponent"])
    assert outer != inner
    outside, faces = _active_triangles(np,doc,payload,world,outer)
    inside, pin_faces = _active_triangles(np,doc,payload,world,inner)
    axis, origin = (np.asarray(truth[k],dtype=float) for k in ("axisDirection","axisOriginMetres"))
    assert axis.shape == origin.shape == (3,) and np.isfinite(axis).all() and np.isfinite(origin).all()
    assert np.linalg.norm(axis) > 0.
    axis /= np.linalg.norm(axis)
    helper = np.eye(3)[np.argmin(np.abs(axis))]
    u = np.cross(axis,helper);u /= np.linalg.norm(u)
    basis = np.stack((u,np.cross(axis,u)),axis=1)
    inner_radius = float(np.max(np.linalg.norm((inside[np.unique(pin_faces)]-origin) @ basis,axis=1)))
    outer_radius = _line_projected_minimum(np,((outside-origin) @ basis)[faces])
    minimum = float(truth["minimumRadialClearanceMetres"])
    assert np.isfinite(minimum) and minimum > 0.
    assert np.isfinite(inner_radius) and np.isfinite(outer_radius) and outer_radius-inner_radius >= minimum
    return outer_radius-inner_radius


def verify_roundtripped_hinge(raw, truth):
    import numpy as np
    import trimesh

    original = _chunks(raw)
    doc, binary = _document(original)
    world = _world(np, doc)

    def locate(name):
        ids = [i for i in world if doc["nodes"][i].get("name") == name]
        assert len(ids) == 1
        return ids[0]

    hinge = locate(truth["joint"])
    pin = locate(truth["pinComponent"])
    plate = locate(truth["fixedComponent"])
    assert len({hinge, pin, plate}) == 3
    axis = np.eye(3)[{"x": 0, "y": 1, "z": 2}[truth["localAxis"]]]
    direction = np.asarray(truth["independentWorldAxis"], dtype=float)
    direction /= np.linalg.norm(direction)
    center = np.asarray(truth["independentWorldAxisOriginMetres"], dtype=float)
    angle = float(truth["editRadians"])
    tolerance = float(truth["maximumDecodedPoseErrorMetres"])
    assert angle != 0. and tolerance > 0.
    local = _local_matrix(np, doc["nodes"][hinge])
    # This direct GLB edit is intentionally restricted to the enrolled
    # rigid, uniformly scaled hinge chart.
    scale = np.linalg.norm(local[:3, :3], axis=0)
    assert np.allclose(scale, scale[0], rtol=0., atol=1e-6)
    local[:3, :3] = local[:3, :3] @ _rotation(np, axis, angle)
    for field in ("translation", "rotation", "scale"):
        doc["nodes"][hinge].pop(field, None)
    doc["nodes"][hinge]["matrix"] = local.reshape(16, order="F").tolist()
    reopened = _rewrite(original, doc)
    after_doc, after_bin = _document(_chunks(reopened))
    assert binary == after_bin
    after = _world(np, after_doc)
    active = trimesh.load(BytesIO(reopened), file_type="glb", force="scene", process=False)
    assert truth["pinComponent"] in active.geometry and truth["fixedComponent"] in active.geometry
    original_doc, _ = _document(original)
    before_pin = _mesh_position(np, original_doc, binary, world, pin)
    after_pin = _mesh_position(np, after_doc, after_bin, after, pin)
    before_plate = _mesh_position(np, original_doc, binary, world, plate)
    after_plate = _mesh_position(np, after_doc, after_bin, after, plate)
    expected_pin = center + (before_pin - center) @ _rotation(np, direction, angle).T
    assert np.max(np.linalg.norm(after_pin - before_pin, axis=1)) >= truth["minimumRealPinMovementMetres"]
    assert np.allclose(after_pin, expected_pin, rtol=0., atol=tolerance)
    assert np.array_equal(after_plate, before_plate)
