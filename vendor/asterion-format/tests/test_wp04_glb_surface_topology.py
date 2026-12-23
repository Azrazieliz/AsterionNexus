"""Future independent D09/G06 readback cases: actual accessor bytes, not declarations."""
import json
import struct
import unittest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.conventional_observation import _glb
from asterion.owned.ownership import MemoryOwner
from asterion.owned.wp04_glb_surface_topology import observe_d09_surfaces


OUTER = ((-.125, -.125), (.125, -.125), (.125, .125), (-.125, .125))
INNER = ((-.0625, -.0625), (.0625, -.0625), (.0625, .0625), (-.0625, .0625))


def make_eyeletted_sheet(*, seam=True, cap=False, raised=False, reverse=False, duplicate_node=False):
    """Four actual independently encoded primitives with duplicated chart vertices."""
    blob = bytearray()
    views, accessors, primitives = [], [], []

    def store(rows, format_, name, component):
        blob.extend(bytes((-len(blob)) % 4))
        start = len(blob)
        for row in rows:
            blob.extend(struct.pack(format_, *row))
        view = len(views)
        views.append(dict(buffer=0, byteOffset=start, byteLength=len(blob)-start))
        accessor = len(accessors)
        entry = dict(bufferView=view, count=len(rows), componentType=component, type=name)
        if name == "VEC3":
            entry.update(min=[min(v) for v in zip(*rows)], max=[max(v) for v in zip(*rows)])
        accessors.append(entry)
        return accessor

    def point(pair):
        return (*pair, .015625 if raised and pair == OUTER[1] else 0)

    def store_quad(points, uv, indices):
        xyz = store([point(pair) for pair in points], "<fff", "VEC3", 5126)
        chart = store(uv, "<ff", "VEC2", 5126)
        index = store([(i,) for i in indices], "<H", "SCALAR", 5123)
        primitives.append(dict(attributes={"POSITION": xyz, "TEXCOORD_0": chart}, indices=index, mode=4))

    for first in range(4):
        second = (first+1) % 4
        low = first/4
        high = (first+1)/4 if seam or first != 3 else 0
        store_quad((OUTER[first], OUTER[second], INNER[second], INNER[first]),
                   [(low, 0), (high, 0), (high, 1), (low, 1)],
                   [0, 2, 1, 0, 3, 2] if reverse and first == 0 else [0, 1, 2, 0, 2, 3])
    if cap:
        store_quad(INNER, [(0, 0), (1, 0), (1, 1), (0, 1)], [0, 1, 2, 0, 2, 3])
    nodes = [dict(mesh=0, name="thin-eyelet")]
    if duplicate_node:
        nodes.append(dict(mesh=0, name="thin-eyelet", translation=[.25, 0, 0]))
    document = dict(asset=dict(version="2.0"), buffers=[dict(byteLength=len(blob))],
                    bufferViews=views, accessors=accessors, meshes=[dict(primitives=primitives)],
                    nodes=nodes, scenes=[dict(nodes=list(range(len(nodes))))], scene=0)
    manifest = json.dumps(document, separators=(",", ":")).encode("utf-8")
    manifest += b" " * ((-len(manifest)) % 4)
    blob.extend(bytes((-len(blob)) % 4))
    return (struct.pack("<4sII", b"glTF", 2, 28+len(manifest)+len(blob))
            + struct.pack("<II", len(manifest), 0x4E4F534A) + manifest
            + struct.pack("<II", len(blob), 0x004E4942) + blob)


def frozen_truth():
    def curve(closed, count, *coordinates):
        return dict(closed=closed, edgeCount=count, anchorsMetres=[[x, y, 0] for x, y in coordinates])
    return dict(component="thin-eyelet", pose=0, uvSet="TEXCOORD_0", maximumVertices=20, maximumTriangles=10,
                connectedComponents=1, eulerCharacteristic=0, landmarkToleranceMetres=.000001,
                boundary=[curve(True, 4, OUTER[0], OUTER[2]), curve(True, 4, INNER[0], INNER[2])],
                uvSeams=[curve(False, 1, OUTER[0], INNER[0])],
                thinSheet=dict(normal=[0, 0, 1], maximumThicknessMetres=.001,
                               minimumProjectedAreaMetresSquared=.04))


class IndependentGlbSurfaceTopology(unittest.TestCase):
    def observe(self, raw, *, retain_uv=True, edit=None, truth=None):
        budget = Budget(32 << 20, 2_000_000, 32 << 20)
        options = dict(poses=[edit or {}], includeGeometry=True, uvGeometrySets=["TEXCOORD_0"] if retain_uv else [],
                       maximumPoses=1, maximumNodes=4, maximumVertices=64,
                       maximumTriangles=32, maximumTexturePixels=1)
        with MemoryOwner(budget) as owner:
            actual = _glb(raw, options, budget, owner)
            observed = observe_d09_surfaces({"constructed-glb": {"decoded": actual}},
                                            {"constructed-glb": [truth or frozen_truth()]}, budget)
        self.assertEqual(budget.reservations, 0)
        return observed["constructed-glb"][0]

    def test_receives_actual_cross_primitive_boundary_and_chart_seam(self):
        actual = self.observe(make_eyeletted_sheet())
        self.assertEqual(actual["usedWeldedVertices"], 8)
        self.assertEqual(actual["actualTriangles"], 8)
        self.assertEqual(actual["actualEulerCharacteristic"], 0)
        self.assertEqual([entry["edges"] for entry in actual["actualBoundaryGraph"]], [4, 4])
        self.assertEqual([entry["edges"] for entry in actual["actualUvSeamGraph"]], [1])
        self.assertEqual(actual["actualThinSheet"]["actualThicknessMetres"], 0)
        self.assertEqual(actual["actualThinSheet"]["actualSummedProjectedAreaMetresSquared"], .046875)
        self.assertFalse(actual["empiricalAcceptance"])

    def test_filled_eyelet_and_uncharted_impostor_do_not_certify_an_open_uv_seam(self):
        for options, message in ((dict(cap=True), "oriented surface topology"), (dict(seam=False), "curve count")):
            with self.subTest(options=options), self.assertRaisesRegex(OwnedFault, message):
                self.observe(make_eyeletted_sheet(**options))
        with self.assertRaisesRegex(OwnedFault, "decoded per-vertex UV"):
            self.observe(make_eyeletted_sheet(), retain_uv=False)

    def test_real_geometry_and_scoped_independent_pose_are_checked(self):
        for options, message in ((dict(reverse=True), "wound interior edge"),
                                 (dict(duplicate_node=True), "uniquely select")):
            with self.subTest(options=options), self.assertRaisesRegex(OwnedFault, message):
                self.observe(make_eyeletted_sheet(**options))
        with self.assertRaisesRegex(OwnedFault, "match measured original landmarks"):
            self.observe(make_eyeletted_sheet(), edit={"overrides": {"0": {"translation": [.5, 0, 0]}}})
        truth = frozen_truth()
        truth["landmarkToleranceMetres"] = .02  # Accept observed perimeter, not excessive sheet thickness.
        with self.assertRaisesRegex(OwnedFault, "thin-sheet thickness"):
            self.observe(make_eyeletted_sheet(raised=True), truth=truth)
