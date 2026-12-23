"""Future independent E03 readback fixtures; no production is qualified here."""
from copy import deepcopy
import json
from struct import pack

import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.g11_clean_geometry import independently_observe_glb, native_geometry


SCOPE = {"maximumComponents": 2, "maximumVertices": 6, "maximumTriangles": 2}
VERTICES = [[0, 0, 0], [1, 0, 0], [0, 1, 0]]
FACES = [[0, 1, 2]]
AFFINE = [[1, 0, 0, 0.25], [0, 1, 0, -0.5], [0, 0, 1, 1], [0, 0, 0, 1]]
COLUMN = [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0.25, -0.5, 1, 1]


def fixture():
    native = {"components": [
        {"id": "Frame", "vertices": VERTICES, "triangles": FACES,
         "nodeTransform": {"schema": "asterion.native-component-trs/1", "translation": [5, 1, -3],
                           "rotation": [0, 0, 1, 0], "scale": [1, 3, 0.5]}},
        {"id": "Inlay", "vertices": VERTICES, "triangles": FACES,
         "parentComponent": "Frame", "transform": deepcopy(AFFINE), "matrixConvention": "row-major"},
    ]}
    binary = b"".join(pack("<3f", *vertex) for vertex in VERTICES) + pack("<3I", *FACES[0])
    presentation = [
        {"name": "Inlay", "mesh": 1, "matrix": COLUMN[:]},
        # Physically opposite quaternion signs express the same static rotation.
        {"name": "Frame", "mesh": 0, "translation": [5, 1, -3], "rotation": [0, 0, -1, 0],
         "scale": [1, 3, 0.5], "children": [0]},
    ]
    doc = {"asset": {"version": "2.0"}, "scene": 0, "scenes": [{"nodes": [1]}], "nodes": presentation,
           "meshes": [{"name": name, "primitives": [{"attributes": {"POSITION": 0}, "indices": 1}]}
                      for name in ("Frame", "Inlay")],
           "accessors": [{"bufferView": 0, "componentType": 5126, "count": 3, "type": "VEC3"},
                         {"bufferView": 1, "componentType": 5125, "count": 3, "type": "SCALAR"}],
           "bufferViews": [{"buffer": 0, "byteOffset": 0, "byteLength": 36},
                           {"buffer": 0, "byteOffset": 36, "byteLength": 12}],
           "buffers": [{"byteLength": len(binary)}]}
    return native, doc, binary


def portable(doc, binary):
    encoded = json.dumps(doc).encode()
    encoded += b" " * (-len(encoded) % 4)
    return (b"glTF" + pack("<IIII", 2, 28 + len(encoded) + len(binary), len(encoded), 0x4e4f534a) + encoded
            + pack("<II", len(binary), 0x004e4942) + binary)


def budget():
    return Budget(32 << 20, 1_000_000, 32 << 20)


@pytest.mark.parametrize("convention", ["row-major", "column-major"])
def test_independently_observed_rest_forest_proves_static_world_placement(convention):
    native, doc, binary = fixture()
    if convention == "column-major":
        native["components"][1]["matrixConvention"] = convention
        native["components"][1]["transform"] = [COLUMN[i:i+4] for i in range(0, 16, 4)]
    expected = native_geometry(native, SCOPE, budget())
    observed = independently_observe_glb(portable(doc, binary), expected, SCOPE, budget())
    assert observed["actualComponents"] == expected
    assert observed["componentRestPlacementEstablished"] is True
    assert observed["worldPlacementEstablished"] is True
    assert observed["materialAndRigEquivalenceEstablished"] is False


@pytest.mark.parametrize("substitution", ["parent", "ancestor", "translation", "affine", "skin", "morph"])
def test_same_local_triangles_do_not_excuse_world_placement_substitutions(substitution):
    native, doc, binary = fixture()
    expected = native_geometry(native, SCOPE, budget())
    if substitution == "parent":
        del doc["nodes"][1]["children"]
        doc["scenes"][0]["nodes"].append(0)
    elif substitution == "ancestor":
        doc["nodes"].append({"name": "Unobserved", "children": [1], "translation": [7, 0, 0]})
        doc["scenes"][0]["nodes"] = [2]
    elif substitution == "translation":
        doc["nodes"][1]["translation"][0] += 1
    elif substitution == "affine":
        doc["nodes"][0]["matrix"][12] += 1
    elif substitution == "skin":
        doc["nodes"][0]["skin"] = 0
    else:
        doc["meshes"][1]["weights"] = [1]
        doc["meshes"][1]["primitives"][0]["targets"] = [{"POSITION": 0}]
    with pytest.raises(OwnedFault):
        independently_observe_glb(portable(doc, binary), expected, SCOPE, budget())

def surface_fixture():
    native, doc, binary = fixture()
    frame = native["components"][0]
    frame["triangles"] = [[0, 1, 2], [0, 2, 1]]
    frame["uv"] = [[-0.0, 0.0], [1.0, 0.0], [0.25, 1.0]]
    frame["uvSets"] = {"0": [[0.0, 0.0], [1.0, 0.0], [0.25, 1.0]],
                       "1": [[0.25, 0.5], [0.75, 0.5], [0.25, 0.75]]}
    frame["colors"] = [[1, 0, 0, 1], [0, 1, 0, 1], [0, 0, 1, 1]]
    frame["normals"] = [[0, 0, 1]] * 3
    frame["tangents"] = [[1, 0, 0, 1]] * 3
    attributes = doc["meshes"][0]["primitives"][0]["attributes"]
    def append(rows, width, component, form, stride=0):
        nonlocal binary
        view, accessor = len(doc["bufferViews"]), len(doc["accessors"])
        extra = (b"\x00" * 4) if stride else b""
        raw = b"".join(pack("<" + form * width, *row) + extra for row in rows)
        doc["bufferViews"].append({"buffer": 0, "byteOffset": len(binary), "byteLength": len(raw)})
        if stride:
            doc["bufferViews"][-1]["byteStride"] = stride
        binary += raw
        doc["accessors"].append({"bufferView": view, "componentType": component, "count": len(rows),
                                "type": "SCALAR" if width == 1 else f"VEC{width}"})
        return accessor
    for name, rows, width in [("TEXCOORD_0", frame["uv"], 2), ("TEXCOORD_1", frame["uvSets"]["1"], 2),
                              ("COLOR_0", frame["colors"], 4), ("NORMAL", frame["normals"], 3),
                              ("TANGENT", frame["tangents"], 4)]:
        attributes[name] = append(rows, width, 5126, "f", 12 if name == "TEXCOORD_0" else 0)
    # Disjoint oriented faces in different primitive partitions use the same
    # native vertex and editable surface data.
    doc["meshes"][0]["primitives"].append({"attributes": dict(attributes),
        "indices": append([[0], [2], [1]], 1, 5125, "I")})
    doc["buffers"][0]["byteLength"] = len(binary)
    return native, doc, binary


SURFACE_SCOPE = {"maximumComponents": 2, "maximumVertices": 6, "maximumTriangles": 3}


def test_g11_decodes_exact_surface_vertex_data_in_every_primitive():
    native, doc, binary = surface_fixture()
    expected = native_geometry(native, SURFACE_SCOPE, budget())
    observed = independently_observe_glb(portable(doc, binary), expected, SURFACE_SCOPE, budget())
    assert observed["actualComponents"]["Frame"]["authoredSurfaceAttributes"] == expected["Frame"]["authoredSurfaceAttributes"]
    assert observed["authoredSurfaceAttributeParityEstablished"] is True
    assert observed["materialAndRigEquivalenceEstablished"] is False


@pytest.mark.parametrize("change", ["uv-edited", "uv-lost", "uv-rebound", "color-edited", "normal-edited", "tangent-added"])
def test_correct_positions_and_triangles_cannot_hide_surface_attribute_regressions(change):
    native, doc, binary = surface_fixture()
    expected = native_geometry(native, SURFACE_SCOPE, budget())
    primitives = doc["meshes"][0]["primitives"]
    first, second = [primitive["attributes"] for primitive in primitives]
    if change == "uv-lost":
        del second["TEXCOORD_1"]
    elif change == "uv-rebound":
        second["TEXCOORD_0"] = second["TEXCOORD_1"]
    elif change == "tangent-added":
        doc["meshes"][1]["primitives"][0]["attributes"]["TANGENT"] = first["TANGENT"]
    else:
        semantic = {"uv-edited": "TEXCOORD_0", "color-edited": "COLOR_0", "normal-edited": "NORMAL"}[change]
        view = doc["accessors"][first[semantic]]["bufferView"]
        start = doc["bufferViews"][view]["byteOffset"]
        binary = binary[:start] + pack("<f", .125) + binary[start+4:]
    with pytest.raises(OwnedFault):
        independently_observe_glb(portable(doc, binary), expected, SURFACE_SCOPE, budget())


def test_independent_source_rejects_competing_native_uv_aliases():
    native, _, _ = surface_fixture()
    native["components"][0]["uvSets"]["0"][0][0] = 0.5
    with pytest.raises(OwnedFault):
        native_geometry(native, SURFACE_SCOPE, budget())


def material_fixture():
    native, doc, binary = surface_fixture()
    frame, inlay = native["components"]
    native["materials"] = [
        {"id": "Glaze", "base_color": [0.25, 0.5, 0.75, 0.5], "roughness": 0.25},
        {"gltf": {"name": "Inlay Metal", "pbrMetallicRoughness": {"metallicFactor": 0.75},
                  "doubleSided": True}},
    ]
    frame["material"] = "Glaze"
    frame["faceMaterials"] = [0, 1]
    inlay["material"] = {"id": "Own Material", "metallic": 0.5, "alphaMode": "MASK", "alphaCutoff": 0.75}
    first, second = doc["meshes"][0]["primitives"]
    first["material"], second["material"] = 0, 1
    doc["meshes"][1]["primitives"][0]["material"] = 2
    doc["materials"] = [
        {"name": "Glaze", "pbrMetallicRoughness": {"baseColorFactor": [0.25, 0.5, 0.75, 0.5],
                                                "roughnessFactor": 0.25, "metallicFactor": 0.0},
         "alphaMode": "BLEND"},
        {"name": "Inlay Metal", "pbrMetallicRoughness": {"metallicFactor": 0.75}, "doubleSided": True},
        {"name": "Own Material", "pbrMetallicRoughness": {"metallicFactor": 0.5},
         "alphaMode": "MASK", "alphaCutoff": 0.75},
    ]
    return native, doc, binary


def test_g11_reopens_active_material_partitions_and_exact_base_factors():
    native, doc, binary = material_fixture()
    expected = native_geometry(native, SURFACE_SCOPE, budget())
    # Physical primitive order is not authority for which material owns a face.
    doc["meshes"][0]["primitives"].reverse()
    observed = independently_observe_glb(portable(doc, binary), expected, SURFACE_SCOPE, budget())
    assert observed["actualComponents"]["Frame"]["faceMaterialPartitions"] == expected["Frame"]["faceMaterialPartitions"]
    assert observed["actualComponents"]["Inlay"]["faceMaterialPartitions"]["2"]["material"]["alphaCutoff"] == 0.75
    assert observed["materialIncidenceAndBaseFactorsEstablished"] is True
    assert observed["materialAndRigEquivalenceEstablished"] is False


@pytest.mark.parametrize("change", ["swap-faces", "lost-assignment", "invalid-slot", "swap-materials",
                                     "change-color", "change-alpha", "change-facing"])
def test_correct_positions_uv_and_triangles_do_not_excuse_material_changes(change):
    native, doc, binary = material_fixture()
    expected = native_geometry(native, SURFACE_SCOPE, budget())
    first, second = doc["meshes"][0]["primitives"]
    if change == "swap-faces":
        first["material"], second["material"] = second["material"], first["material"]
    elif change == "lost-assignment":
        del first["material"]
    elif change == "invalid-slot":
        first["material"] = 3
    elif change == "swap-materials":
        doc["materials"][0], doc["materials"][1] = doc["materials"][1], doc["materials"][0]
    elif change == "change-color":
        doc["materials"][0]["pbrMetallicRoughness"]["baseColorFactor"][2] = 0.5
    elif change == "change-alpha":
        doc["materials"][2]["alphaCutoff"] = 0.25
    else:
        doc["materials"][1]["doubleSided"] = False
    with pytest.raises(OwnedFault):
        independently_observe_glb(portable(doc, binary), expected, SURFACE_SCOPE, budget())
