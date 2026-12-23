"""Independent exact reconstruction of fixed whole-cell liquid geometry.

This works on actual world-coordinate expressions and retained source keys,
not the producer's success flags. It is not a continuous wet-front solver.
"""
from fractions import Fraction


def reconstruct(config, geometry, bindings, initial, topology, rows, columns,
                extent, dx, dz, budget, number, fail):
    n = rows * columns
    name = config["component"]
    axis = config["verticalAxis"]
    plane = tuple(k for k in range(3) if k != axis)
    if len(initial) != len(bindings):
        fail("G06 original liquid coordinate roster is incomplete")
    owner = {}
    for i, binding in enumerate(bindings):
        budget.charge(work=32)
        if binding.get("id") != name:
            continue
        v, k = binding.get("vertex"), binding.get("axis")
        if (binding.get("kind") != "component" or binding.get("frame") != "world"
                or binding.get("unit") != "m" or type(v) is not int or v < 0
                or type(k) is not int or not 0 <= k < 3 or (v, k) in owner):
            fail("G06 unique original liquid XYZ world-metre ownership is required")
        owner[v, k] = i
    if len(owner) != 12*n:
        fail("G06 original liquid vertex coordinate roster has missing or extra ownership")
    target = {}
    original_beds = {}
    for entry in config["coordinateTargets"]:
        budget.charge(work=32)
        c, i = entry["cell"], entry["coordinate"]
        if (type(c) is not int or not 0 <= c < n or type(i) is not int
                or not 0 <= i < len(bindings) or i in target):
            fail("G06 original liquid corner target is repeated or outside the physical grid")
        bed = number(entry["bedLevelMetres"])
        if c in original_beds and original_beds[c] != bed:
            fail("G06 original liquid cell contains conflicting bed authorities")
        original_beds[c] = bed
        target[i] = c
    if len(target) != 4*n or len(original_beds) != n:
        fail("G06 original liquid grid lacks exactly four corner targets per cell")
    groups = [[] for _ in range(n)]
    used_vertices = set()
    used_heights = set()
    for index, row in enumerate(geometry["vertices"]):
        budget.charge(work=64)
        source = row["source"]
        if source["component"] != name:
            continue
        v = source["vertex"]
        terms = row["position"]
        if (type(v) is not int or v < 0 or v in used_vertices or not isinstance(terms, list)
                or len(terms) != 3 or any(not isinstance(t, dict) or t.get("op") != "coordinate"
                                          or type(t.get("index")) is not int for t in terms)):
            fail("G06 original liquid collision vertex has ambiguous coordinate incidence")
        indices = tuple(t["index"] for t in terms)
        if any(owner.get((v, k)) != i for k, i in enumerate(indices)):
            fail("G06 original liquid collision vertex uses a foreign or wrong-axis coordinate")
        h = indices[axis]
        if h not in target or h in used_heights:
            fail("G06 original liquid vertex has no unique conserved height target")
        used_vertices.add(v)
        used_heights.add(h)
        planar = tuple(indices[k] for k in plane)
        groups[target[h]].append((index, v, h, planar, tuple(number(initial[i]) for i in planar)))
    if len(used_vertices) != 4*n or used_heights != set(target):
        fail("G06 original liquid geometry omits a signed corner target")
    x = [None]*(columns+1)
    z = [None]*(rows+1)
    cells = []
    local = {}
    for c, group in enumerate(groups):
        budget.charge(work=192)
        if len(group) != 4:
            fail("G06 original liquid cell lacks four distinct corners")
        bounds = [(min(v[4][k] for v in group), max(v[4][k] for v in group)) for k in range(2)]
        if any(a >= b for a, b in bounds):
            fail("G06 original liquid cell has zero horizontal area")
        for lines, at, (a, b) in ((x, c % columns, bounds[0]), (z, c // columns, bounds[1])):
            for i, value in ((at, a), (at+1, b)):
                if lines[i] is not None and lines[i] != value:
                    fail("G06 original neighbouring liquid cells have a planar gap or overlap")
                lines[i] = value
        corners = [None]*4
        for index, v, h, planar, point in group:
            if any(point[k] not in bounds[k] for k in range(2)):
                fail("G06 original liquid corner is not on its rectangular boundary")
            corner = int(point[0] == bounds[0][1])+2*int(point[1] == bounds[1][1])
            if corners[corner] is not None:
                fail("G06 original liquid cell repeats a geometric corner")
            corners[corner] = (v, h, planar, point)
            local[index] = (c, corner)
        cells.append(corners)
    exact = True
    for lines, spacing in ((x, dx), (z, dz)):
        if any(v is None for v in lines) or any(b <= a for a, b in zip(lines, lines[1:])):
            fail("G06 original liquid grid lines are incomplete or not ordered")
        if any(abs(v-lines[0]-i*spacing) > extent for i, v in enumerate(lines)):
            fail("G06 original liquid grid departs from its physical registration")
        exact = exact and all(v-lines[0] == i*spacing for i, v in enumerate(lines))
    if (topology.get("wholePhysicalCellCoverageProved") is not exact
            or topology.get("wholeOriginalWetFootprintCoverageProved") is not True
            or topology.get("continuousWetFrontProved") is not False):
        fail("G06 retained liquid coverage claim exceeds independently reconstructed geometry")
    faces = {}
    tiles = [[] for _ in range(n)]
    materials = set()
    winding = None
    for row in geometry["triangles"]:
        budget.charge(work=96)
        source = row["source"]
        if source["component"] != name:
            continue
        identity, material = source["triangle"], row["sourceMaterial"]
        indices = row["vertices"]
        if (type(identity) is not int or not 0 <= identity < 2*n or identity in faces
                or type(material) is not int or material < 0 or material in materials
                or number(row["thickness"]) != 0 or len(indices) != 3
                or any(type(i) is not int or i not in local for i in indices)):
            fail("G06 original liquid face lacks unique zero-thickness ownership and exclusive material")
        refs = [local[i] for i in indices]
        c = refs[0][0]
        corners = tuple(k for _, k in refs)
        if any(cell != c for cell, _ in refs) or len(set(corners)) != 3:
            fail("G06 original liquid face crosses cells or repeats a corner")
        a, b, d = [(k % 2, k // 2) for k in corners]
        sign = (b[0]-a[0])*(d[1]-a[1])-(b[1]-a[1])*(d[0]-a[0])
        if abs(sign) != 1 or winding is not None and winding != sign:
            fail("G06 original liquid faces have inconsistent oriented incidence")
        winding = sign
        materials.add(material)
        faces[identity] = (c, corners, material)
        tiles[c].append(set(corners))
    if (set(faces) != set(range(2*n)) or any(len(t) != 2 or t[0] | t[1] != {0, 1, 2, 3}
            or t[0] & t[1] not in ({0, 3}, {1, 2}) for t in tiles)):
        fail("G06 original liquid grid lacks a complete nonoverlapping diagonal cover")
    ordered = [faces[i] for i in range(2*n)]
    areas = [(x[c % columns+1]-x[c % columns])*(z[c // columns+1]-z[c // columns]) for c in range(n)]
    # Compare independently reconstructed metadata with the actual retained
    # native source roster. Nothing here derives geometry from that roster.
    derived = {"verticalAxis": axis, "sourceCellVertices": [[v[0] for v in c] for c in cells],
               "sourceHeightCoordinates": [[v[1] for v in c] for c in cells],
               "sourcePlanarCoordinates": [[list(v[2]) for v in c] for c in cells],
               "sourceCellBedLevelsMetres": [original_beds[i] for i in range(n)],
               "sourceFaceCells": [f[0] for f in ordered], "sourceFaceCorners": [list(f[1]) for f in ordered],
               "sourceFaceMaterials": [f[2] for f in ordered], "planarGridLinesMetres": [x, z],
               "projectedWinding": winding}
    if any(topology.get(k) != v for k, v in derived.items()):
        fail("G06 retained liquid topology differs from independently reconstructed original geometry")
    return cells, ordered, areas, winding



def bind_open_liquid_source(config, fluid, original_beds, budget, number, fail):
    """Bind the zero-clock state to the authored nonperiodic liquid input.

    A retained trajectory cannot choose a different initial conserved state
    and then use that substituted state as its own conservation reference.
    Fixed beds are also original authorities, not solver-selected elevations.
    Moving/immersed boundaries keep their separate native bed mechanism.
    """
    cells = len(original_beds)
    original, retained = config.get("initialState"), fluid.get("initialState")
    if (not isinstance(original, list) or not isinstance(retained, list)
            or len(original) != cells or len(retained) != cells):
        fail("G06 actual open liquid initial storage differs from original cell roster")
    for source, observed in zip(original, retained, strict=True):
        budget.charge(work=64)
        if (not isinstance(source, list) or not isinstance(observed, list)
                or len(source) != 4 or len(observed) != 4):
            fail("G06 actual open liquid initial storage lacks a complete original cell")
        # Native grid admission converts the authored JSON values to binary64.
        # Compare exactly in that representation; do not apply the later
        # physical drift tolerance to initial depth, dye or either discharge.
        if any(number(float(number(a))) != number(z) for a, z in zip(source, observed, strict=True)):
            fail("G06 actual open liquid initial storage changed the original conserved state")
    dynamic = any(config.get(k) is not None for k in (
        "immersedParticle", "immersedFleet", "immersedPlanarSolid", "movingBottomCoupling"))
    if dynamic:
        return None
    expected = tuple(number(v) for v in original_beds)
    verify_fixed_liquid_bed(expected, fluid.get("actualCellBedLevelsMetres"), budget, number, fail)
    if "initialActualBedLevelsMetres" in fluid:
        verify_fixed_liquid_bed(expected, fluid["initialActualBedLevelsMetres"], budget, number, fail)
    return expected


def verify_fixed_liquid_bed(expected, actual, budget, number, fail):
    if expected is None:
        return
    if not isinstance(actual, list) or len(actual) != len(expected):
        fail("G06 actual fixed liquid bed lacks the original cell roster")
    for source, observed in zip(expected, actual, strict=True):
        budget.charge(work=16)
        if source != number(observed):
            fail("G06 actual fixed liquid bed changed the original elevation authority")


def observe_phase(layout, world, values, beds, targets, key, rows, columns,
                  dx, dz, extent, volume_limit, dye_limit, budget, number, fail):
    cells, faces, areas, winding = layout
    if len(values) != len(cells) or len(beds) != len(cells):
        fail("G06 actual liquid storage or bed roster is incomplete")
    target = {}
    for row in targets:
        budget.charge(work=32)
        i = row["coordinate"]
        if type(i) is not int or i in target:
            fail("G06 actual solved liquid height target is repeated")
        target[i] = number(row["heightMetres"])
    if set(target) != {v[1] for cell in cells for v in cell}:
        fail("G06 actual solved liquid height roster differs from original ownership")
    wet = set()
    totals = [Fraction(0), Fraction(0)]
    rendered = Fraction(0)
    mismatch = Fraction(0)
    nominal = dx*dz
    native_nominal = number(float(dx)*float(dz))
    for c, (state, raw_bed, cell) in enumerate(zip(values, beds, cells, strict=True)):
        budget.charge(work=192)
        if not isinstance(state, list) or len(state) != 4:
            fail("G06 actual liquid state omitted conserved storage or discharge")
        depth, qx, dye, qz = map(number, state)
        bed = number(raw_bed)
        if (depth < 0 or dye < 0 or dye > depth+dye_limit/nominal
                or depth == 0 and (qx != 0 or qz != 0 or dye != 0)):
            fail("G06 actual dry/liquid cell contains inadmissible conserved state")
        elevation = number(float(raw_bed)+float(state[0]))
        if abs(elevation-(bed+depth)) > extent:
            fail("G06 actual solved elevation exceeds the independent metric tolerance")
        for _, h, planar, point in cell:
            if (h >= len(world) or any(i >= len(world) for i in planar)
                    or tuple(number(world[i]) for i in planar) != point):
                fail("G06 actual retained horizontal liquid footprint changed at a source key")
            if number(world[h]) != elevation or target[h] != elevation:
                fail("G06 actual retained liquid corner disagrees with solved height")
        totals[0] += depth*nominal
        totals[1] += dye*nominal
        if depth > 0:
            if elevation <= bed:
                fail("G06 actual rendered wet surface collapses at the bed")
            wet.add(c)
            actual = (elevation-bed)*areas[c]
            rendered += actual
            mismatch += abs(actual-depth*native_nominal)
    active = [i for i, (c, _, _) in enumerate(faces) if c in wet]
    area = sum((areas[c] for c in wet), Fraction(0))
    edges = []
    stride = columns+1
    for c in sorted(wet):
        budget.charge(work=64)
        i, j = c % columns, c // columns
        at = j*stride+i
        corners = (at, at+1, at+stride+1, at+stride)
        adjacent = (c-columns if j else None, c+1 if i+1 < columns else None,
                    c+columns if j+1 < rows else None, c-1 if i else None)
        for k, other in enumerate(adjacent):
            if other not in wet:
                edge = [corners[k], corners[(k+1)%4]]
                edges.append(edge if winding > 0 else edge[::-1])
    edges.sort()
    degree = {}
    for a, b in edges:
        degree.setdefault(a, [0, 0])[0] += 1
        degree.setdefault(b, [0, 0])[1] += 1
    branches = sorted(i for i, d in degree.items() if d != [1, 1])
    def contains(v, bounds):
        return isinstance(bounds, list) and len(bounds) == 2 and number(bounds[0]) <= v <= number(bounds[1])
    if (key.get("activeFaces") != active or key.get("wetCells") != sorted(wet)
            or key.get("orientedBoundaryGridEdges") != edges
            or key.get("nonManifoldBoundaryGridVertices") != branches
            or not contains(area, key.get("wetHorizontalAreaSquareMetresEnclosure"))
            or not contains(rendered, key.get("reconstructedVolumeCubicMetresEnclosure"))
            or not mismatch <= number(key["absoluteCellVolumeMismatchCubicMetresUpperBound"]) <= volume_limit
            or key.get("continuousWetFrontProved") is not False):
        fail("G06 independent liquid geometry, boundary, or conserved volume contradicts retained evidence")
    return active, totals
