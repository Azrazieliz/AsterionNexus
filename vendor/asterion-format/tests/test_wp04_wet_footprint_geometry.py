"""Pure independent geometry regression, not acquired G06 qualification."""
from copy import deepcopy
from fractions import Fraction
from math import isfinite
import unittest

try:
    from asterion.owned.wp04_wet_footprint_geometry import (reconstruct, observe_phase,
        bind_open_liquid_source, verify_fixed_liquid_bed)
except ModuleNotFoundError as e:
    if e.name != "asterion":
        raise
    from wp04_wet_footprint_geometry import (reconstruct, observe_phase,
        bind_open_liquid_source, verify_fixed_liquid_bed)


class EvidenceError(ValueError):
    pass


def fail(message):
    raise EvidenceError(message)


def number(v):
    if type(v) not in (int, float) or not isfinite(v):
        fail("nonfinite source number")
    return Fraction(v)


class Budget:
    def __init__(self):
        self.work = 0

    def charge(self, *, work):
        self.work += work
        if self.work > 100000:
            fail("budget exhausted")


def fixture():
    config = {"component": "water", "verticalAxis": 1, "coordinateTargets": []}
    bindings, world, vertices, triangles = [], [], [], []
    topology = {"verticalAxis": 1, "sourceCellVertices": [], "sourceHeightCoordinates": [],
                "sourcePlanarCoordinates": [], "sourceCellBedLevelsMetres": [0]*4,
                "sourceFaceCells": [], "sourceFaceCorners": [], "sourceFaceMaterials": [],
                "planarGridLinesMetres": [[0, 1, 2], [0, 1, 2]], "projectedWinding": 1,
                "wholePhysicalCellCoverageProved": True, "wholeOriginalWetFootprintCoverageProved": True,
                "continuousWetFrontProved": False}
    for c in range(4):
        vs, hs, ps = [], [], []
        for k in range(4):
            v = 4*c+k
            indices = [len(bindings)+i for i in range(3)]
            vs.append(v)
            hs.append(indices[1])
            ps.append([indices[0], indices[2]])
            config["coordinateTargets"].append({"cell": c, "coordinate": indices[1], "bedLevelMetres": 0})
            for i in range(3):
                bindings.append({"id": "water", "kind": "component", "vertex": v, "axis": i, "frame": "world", "unit": "m"})
            world.extend([c % 2 + k % 2, int(c == 0), c // 2 + k // 2])
            vertices.append({"source": {"component": "water", "vertex": v},
                             "position": [{"op": "coordinate", "index": i} for i in indices]})
        for corners in ([0, 1, 3], [0, 3, 2]):
            i = len(triangles)
            triangles.append({"source": {"component": "water", "triangle": i}, "sourceMaterial": i,
                              "vertices": [4*c+k for k in corners], "thickness": 0})
            topology["sourceFaceCells"].append(c)
            topology["sourceFaceCorners"].append(corners)
            topology["sourceFaceMaterials"].append(i)
        topology["sourceCellVertices"].append(vs)
        topology["sourceHeightCoordinates"].append(hs)
        topology["sourcePlanarCoordinates"].append(ps)
    return config, {"vertices": vertices, "triangles": triangles}, bindings, world, topology


def layout(data, budget):
    return reconstruct(*data, 2, 2, Fraction(1, 1000), Fraction(1), Fraction(1), budget, number, fail)


def phase_data(data, wet_cell):
    world = deepcopy(data[3])
    values = [[int(c == wet_cell), 0, 0, 0] for c in range(4)]
    targets = []
    for c, heights in enumerate(data[4]["sourceHeightCoordinates"]):
        for h in heights:
            world[h] = int(c == wet_cell)
            targets.append({"coordinate": h, "heightMetres": int(c == wet_cell)})
    at = (wet_cell // 2)*3 + wet_cell % 2
    corners = [at, at+1, at+4, at+3]
    key = {"activeFaces": [2*wet_cell, 2*wet_cell+1], "wetCells": [wet_cell],
           "orientedBoundaryGridEdges": sorted([[corners[i], corners[(i+1)%4]] for i in range(4)]),
           "nonManifoldBoundaryGridVertices": [], "wetHorizontalAreaSquareMetresEnclosure": [1, 1],
           "reconstructedVolumeCubicMetresEnclosure": [1, 1],
           "absoluteCellVolumeMismatchCubicMetresUpperBound": 0, "continuousWetFrontProved": False}
    return [world, values, [0]*4, targets, key]


def phase(derived, data, budget):
    return observe_phase(derived, *data, 2, 2, Fraction(1), Fraction(1), Fraction(1, 1000),
                         Fraction(1, 1000), Fraction(1, 1000), budget, number, fail)


class FootprintTests(unittest.TestCase):
    def test_actual_conserved_wet_transition(self):
        original = fixture()
        budget = Budget()
        derived = layout(original, budget)
        for c in (0, 3, 1):
            active, totals = phase(derived, phase_data(original, c), budget)
            self.assertEqual(active, [2*c, 2*c+1])
            self.assertEqual(totals, [1, 0])
        self.assertGreater(budget.work, 0)

    def test_open_conservation_reference_cannot_substitute_initial_storage(self):
        config = {"initialState": [[1.0, 0.125, 0.25, -0.5], [0, 0, 0, 0]]}
        fluid = {"initialState": deepcopy(config["initialState"]), "actualCellBedLevelsMetres": [0, 0]}
        original_beds = [0, 0]
        self.assertEqual(bind_open_liquid_source(config, fluid, original_beds, Budget(), number, fail), (0, 0))
        for lane in range(4):
            changed = deepcopy(fluid)
            changed["initialState"][0][lane] += 0.000001
            with self.subTest(lane=lane), self.assertRaisesRegex(EvidenceError, "changed the original conserved state"):
                bind_open_liquid_source(config, changed, original_beds, Budget(), number, fail)

    def test_fixed_bed_cannot_shift_with_coordinated_replacement_elevations(self):
        config = {"initialState": [[1, 0, 0, 0], [0, 0, 0, 0]]}
        fluid = {"initialState": deepcopy(config["initialState"]), "actualCellBedLevelsMetres": [0.125, -0.25]}
        expected = bind_open_liquid_source(config, fluid, [0.125, -0.25], Budget(), number, fail)
        verify_fixed_liquid_bed(expected, [0.125, -0.25], Budget(), number, fail)
        with self.assertRaisesRegex(EvidenceError, "changed the original elevation authority"):
            verify_fixed_liquid_bed(expected, [0.25, -0.25], Budget(), number, fail)
        changed = deepcopy(fluid)
        changed["initialActualBedLevelsMetres"] = [0.125, -0.5]
        with self.assertRaisesRegex(EvidenceError, "changed the original elevation authority"):
            bind_open_liquid_source(config, changed, [0.125, -0.25], Budget(), number, fail)
        changed = deepcopy(fluid)
        changed["actualCellBedLevelsMetres"] = [0.125]
        with self.assertRaisesRegex(EvidenceError, "original cell roster"):
            bind_open_liquid_source(config, changed, [0.125, -0.25], Budget(), number, fail)

    def test_dynamic_bed_preserves_separate_native_authority_but_not_initial_substitution(self):
        config = {"initialState": [[1, 0, 0.125, 0]], "movingBottomCoupling": {}}
        fluid = {"initialState": [[1, 0, 0.125, 0]], "actualCellBedLevelsMetres": [0],
                 "initialActualBedLevelsMetres": [0.25]}
        self.assertIsNone(bind_open_liquid_source(config, fluid, [0], Budget(), number, fail))
        fluid["initialState"][0][0] = 2
        with self.assertRaisesRegex(EvidenceError, "changed the original conserved state"):
            bind_open_liquid_source(config, fluid, [0], Budget(), number, fail)

    def test_foreign_horizontal_coordinate(self):
        data = fixture()
        data[1]["vertices"][0]["position"][0]["index"] = 3
        with self.assertRaisesRegex(EvidenceError, "foreign or wrong-axis"):
            layout(data, Budget())

    def test_adjacent_gap_smaller_than_registration_tolerance(self):
        data = fixture()
        for k in (0, 2):
            data[3][3*(4+k)] += 0.00001
        with self.assertRaisesRegex(EvidenceError, "gap or overlap"):
            layout(data, Budget())

    def test_duplicate_target(self):
        data = fixture()
        data[0]["coordinateTargets"][1] = deepcopy(data[0]["coordinateTargets"][0])
        with self.assertRaisesRegex(EvidenceError, "repeated"):
            layout(data, Budget())

    def test_forged_source_face_receipt(self):
        data = fixture()
        data[4]["sourceFaceMaterials"][0] = 9
        with self.assertRaisesRegex(EvidenceError, "retained liquid topology differs"):
            layout(data, Budget())

    def test_false_continuous_coverage_claim(self):
        data = fixture()
        data[4]["continuousWetFrontProved"] = True
        with self.assertRaisesRegex(EvidenceError, "coverage claim"):
            layout(data, Budget())

    def test_unreported_later_planar_motion(self):
        data = fixture()
        changed = phase_data(data, 3)
        # Move a dry corner: unchanged visibility and wet volume are not proof.
        changed[0][0] += 0.125
        with self.assertRaisesRegex(EvidenceError, "horizontal liquid footprint changed"):
            phase(layout(data, Budget()), changed, Budget())

    def test_forged_boundary(self):
        data = fixture()
        changed = phase_data(data, 3)
        changed[4]["orientedBoundaryGridEdges"].pop()
        with self.assertRaisesRegex(EvidenceError, "boundary"):
            phase(layout(data, Budget()), changed, Budget())

    def test_forged_height_targets(self):
        data = fixture()
        changed = phase_data(data, 3)
        changed[3][0]["heightMetres"] = 0.00001
        with self.assertRaisesRegex(EvidenceError, "solved height"):
            phase(layout(data, Budget()), changed, Budget())

    def test_nonzero_dry_discharge(self):
        data = fixture()
        changed = phase_data(data, 3)
        changed[1][0][3] = 0.1
        with self.assertRaisesRegex(EvidenceError, "inadmissible conserved state"):
            phase(layout(data, Budget()), changed, Budget())

    def test_unbounded_volume_receipt(self):
        data = fixture()
        changed = phase_data(data, 3)
        changed[4]["absoluteCellVolumeMismatchCubicMetresUpperBound"] = 100
        with self.assertRaisesRegex(EvidenceError, "conserved volume"):
            phase(layout(data, Budget()), changed, Budget())

    def test_diagonal_wet_cells_expose_branch(self):
        data = fixture()
        changed = phase_data(data, 0)
        changed[1][3][0] = 1
        for h in data[4]["sourceHeightCoordinates"][3]:
            changed[0][h] = 1
            next(t for t in changed[3] if t["coordinate"] == h)["heightMetres"] = 1
        a, b = changed[4], phase_data(data, 3)[4]
        a["activeFaces"] += b["activeFaces"]
        a["wetCells"] += b["wetCells"]
        a["orientedBoundaryGridEdges"] = sorted(a["orientedBoundaryGridEdges"] + b["orientedBoundaryGridEdges"])
        a["nonManifoldBoundaryGridVertices"] = [4]
        a["wetHorizontalAreaSquareMetresEnclosure"] = [2, 2]
        a["reconstructedVolumeCubicMetresEnclosure"] = [2, 2]
        active, totals = phase(layout(data, Budget()), changed, Budget())
        self.assertEqual(active, [0, 1, 6, 7])
        self.assertEqual(totals, [2, 0])
        a["nonManifoldBoundaryGridVertices"] = []
        with self.assertRaisesRegex(EvidenceError, "boundary"):
            phase(layout(data, Budget()), changed, Budget())


if __name__ == "__main__":
    unittest.main()
