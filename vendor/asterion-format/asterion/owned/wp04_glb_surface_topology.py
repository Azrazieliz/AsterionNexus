"""Independent D09/G06 readback for exact boundary, seam and thin-sheet fixtures.

The admissible fixture is an independently authored, named oriented manifold
with known boundary/seam graph. Equal decoded world positions weld only inside
that active component; nearly coincident unsupported positions never weld.
This observes tested poses, not temporal, perceptual or all-scene equivalence.
"""
from __future__ import annotations

from collections import defaultdict
from fractions import Fraction
import math

from .contracts import OwnedFault
from .conformance import reserved


def fail(message, **details):
    raise OwnedFault("incomplete_worked_fixture", message, **details)


def _number(value):
    if (type(value) not in (int, float) or
            (type(value) is int and value.bit_length() > 80) or
            (type(value) is float and (not math.isfinite(value) or abs(value) > 2.0**80))):
        fail("Independent GLB surface topology needs a finite bounded number")
    return Fraction(value)


def _point(values, n):
    if not isinstance(values, list) or len(values) != n:
        fail("Independent GLB surface topology observed the wrong coordinate extent")
    return tuple(map(_number, values))


def _sub(a, b):
    return tuple(x-y for x, y in zip(a, b, strict=True))


def _dot(a, b):
    return sum(x*y for x, y in zip(a, b, strict=True))


def _cross(a, b):
    return a[1]*b[2]-a[2]*b[1], a[2]*b[0]-a[0]*b[2], a[0]*b[1]-a[1]*b[0]


def _edge(a, b):
    return (a, b) if a < b else (b, a)


def _reach(graph, root, budget):
    seen = {root}
    pending = [root]
    while pending:
        for neighbor in graph[pending.pop()]:
            budget.charge(work=1)
            if neighbor not in seen:
                seen.add(neighbor)
                pending.append(neighbor)
    return seen


def _curve_groups(edges, budget):
    graph = defaultdict(set)
    for a, b in edges:
        budget.charge(work=4)
        graph[a].add(b)
        graph[b].add(a)
    for links in graph.values():
        budget.charge(work=1)
        if not 1 <= len(links) <= 2:
            fail("Independent GLB expected nonbranching boundary/UV seam curves")
    remaining = set(graph)
    curves = []
    # Iterate original insertion order for deterministic disjoint curve IDs,
    # never sort or repeatedly scan the increasingly sparse remaining set.
    for root in graph:
        if root not in remaining:
            continue
        members = _reach(graph, root, budget)
        remaining.difference_update(members)
        ends = sum(len(graph[item]) == 1 for item in members)
        if ends not in (0, 2):
            fail("Independent GLB boundary or UV seam is neither a loop nor a path")
        spans = [_edge(item, neighbor) for item in members for neighbor in graph[item] if item < neighbor]
        curves.append((not ends, spans))
    return curves


def _close_distance_squared(point, a, b):
    direction = _sub(b, a)
    axis_length = _dot(direction, direction)
    if not axis_length:
        fail("Independent GLB contains a collapsed observed curve span")
    offset = _sub(point, a)
    t = min(Fraction(1), max(Fraction(0), _dot(offset, direction) / axis_length))
    residual = tuple(value-t*axis for value, axis in zip(offset, direction, strict=True))
    return _dot(residual, residual)


def _compare_curves(actual, enrolled, positions, tolerance, budget):
    if not isinstance(enrolled, list) or len(enrolled) != len(actual):
        fail("Independently decoded boundary or UV seam curve count differs from the enrolled original",
             actual=len(actual))
    observed = []
    used = set()
    for fixture in enrolled:
        if (not isinstance(fixture, dict) or set(fixture) != {"closed", "edgeCount", "anchorsMetres"}
                or type(fixture["closed"]) is not bool
                or type(fixture["edgeCount"]) is not int or fixture["edgeCount"] <= 0
                or not isinstance(fixture["anchorsMetres"], list) or not 2 <= len(fixture["anchorsMetres"]) <= 64):
            fail("Independent GLB requires frozen curve incidence and measured landmark locations")
        landmarks = tuple(_point(value, 3) for value in fixture["anchorsMetres"])
        if len(set(landmarks)) != len(landmarks) or not any(
                _dot(_sub(landmarks[0], location), _sub(landmarks[0], location)) > 4*tolerance*tolerance
                for location in landmarks[1:]):
            fail("Independent GLB curve anchors cannot distinguish a real span")
        matches = []
        for index, (closed, edges) in enumerate(actual):
            budget.charge(work=8)
            if closed != fixture["closed"] or len(edges) != fixture["edgeCount"]:
                continue
            worst = Fraction(0)
            for landmark in landmarks:
                nearest = None
                for a, b in edges:
                    budget.charge(work=192)
                    error = _close_distance_squared(landmark, positions[a], positions[b])
                    if nearest is None or error < nearest:
                        nearest = error
                if nearest > tolerance*tolerance:
                    break
                worst = max(worst, nearest)
            else:
                matches.append((index, worst))
        if len(matches) != 1 or matches[0][0] in used:
            fail("Independent GLB boundary or UV seam does not uniquely match measured original landmarks")
        index, worst = matches[0]
        used.add(index)
        closed,edges=actual[index]
        observed.append({"closed": closed, "edges": len(edges),
                         "maximumLandmarkDistanceMetres": math.sqrt(float(worst))})
    return observed


def _inspect_component(geometry, faces, chart, topology, budget):
    roster = {}
    links = defaultdict(lambda: defaultdict(set))
    adjacency = defaultdict(set)
    triangles = set()
    area = []
    for face, points in enumerate(faces):
        budget.charge(work=192)
        a, b, c = points
        canon = tuple(sorted(points))
        if len(set(points)) != 3 or canon in triangles:
            fail("Independent GLB projected geometry has a collapsed or duplicate face")
        triangles.add(canon)
        normal = _cross(_sub(geometry[b], geometry[a]), _sub(geometry[c], geometry[a]))
        if not any(normal):
            fail("Independent GLB actual surface has a zero-area world triangle")
        area.append(normal)
        adjacency[face]  # include a genuine single-face component
        for offset, (u, v, w) in enumerate(((a, b, c), (b, c, a), (c, a, b))):
            uv_u, uv_v = chart[face][offset], chart[face][(offset + 1) % 3]
            key = _edge(u, v)
            owners = roster.setdefault(key, [])
            if len(owners) == 2:
                fail("Independent GLB actual surface has a nonmanifold edge")
            if owners:
                former, direction, _ = owners[0]
                if direction == (u < v):
                    fail("Independent GLB actual surface has an inconsistently wound interior edge")
                adjacency[former].add(face)
                adjacency[face].add(former)
            owners.append((face, u < v, (uv_u, uv_v) if u < v else (uv_v, uv_u)))
            links[u][v].add(w)
            links[u][w].add(v)
    for graph in links.values():
        ends = 0
        for neighbors in graph.values():
            budget.charge(work=1)
            if not 1 <= len(neighbors) <= 2:
                fail("Independent GLB actual surface has a nonmanifold vertex link")
            ends += len(neighbors) == 1
        if ends not in (0, 2) or len(_reach(graph, next(iter(graph)), budget)) != len(graph):
            fail("Independent GLB vertex joins disconnected surface fans")
    unseen = set(adjacency)
    components = 0
    for face in adjacency:
        if face in unseen:
            unseen.difference_update(_reach(adjacency, face, budget))
            components += 1
    euler = len(links)-len(roster)+len(faces)
    if components != topology["connectedComponents"] or euler != topology["eulerCharacteristic"]:
        fail("Independently decoded oriented surface topology differs from the enrolled original",
             actualComponents=components, actualEuler=euler)
    boundary, seams = [], []
    for edge, incidences in roster.items():
        budget.charge(work=3)
        if len(incidences) == 1:
            boundary.append(edge)
        elif incidences[0][2] != incidences[1][2]:
            seams.append(edge)
    return boundary, seams, area, components, euler


def _thin_sheet(geometry, oriented_areas, thin, bound_curves, budget):
    if thin is None:
        return None
    if (not isinstance(thin, dict)
            or set(thin) != {"normal", "maximumThicknessMetres", "minimumProjectedAreaMetresSquared"}
            or not bound_curves):
        fail("Independent thin-surface fixture requires an enrolled open boundary and measured envelope")
    axis = _point(thin["normal"], 3)
    squared = _dot(axis, axis)
    allowance = _number(thin["maximumThicknessMetres"])
    area_minimum = _number(thin["minimumProjectedAreaMetresSquared"])
    if squared <= 0 or allowance <= 0 or area_minimum <= 0:
        fail("Independent thin-surface fixture requires positive finite metric bounds")
    projections = []
    for point in geometry:
        budget.charge(work=32)
        projections.append(_dot(point, axis))
    extent = max(projections)-min(projections)
    doubled_area = Fraction(0)
    for normal in oriented_areas:
        budget.charge(work=32)
        doubled_area += abs(_dot(normal, axis))
    if extent*extent > allowance*allowance*squared or doubled_area*doubled_area < 4*area_minimum*area_minimum*squared:
        fail("Actual independently reopened surface misses its measured thin-sheet thickness or area")
    return {"actualThicknessMetres": math.sqrt(float(extent*extent/squared)),
            "actualSummedProjectedAreaMetresSquared": math.sqrt(float(doubled_area*doubled_area/(4*squared)))}


def observe_surface_topology(decoded, truth, budget):
    """Observe one independently named active component from actual decoded GLB."""
    fields = {"component", "pose", "uvSet", "maximumVertices", "maximumTriangles", "landmarkToleranceMetres",
              "connectedComponents", "eulerCharacteristic", "boundary", "uvSeams", "thinSheet"}
    if (not isinstance(truth, dict) or set(truth) != fields
            or not isinstance(truth["component"], str) or not truth["component"]
            or type(truth["pose"]) is not int or truth["pose"] < 0
            or not isinstance(truth["uvSet"], str) or truth["uvSet"] not in {f"TEXCOORD_{i}" for i in range(8)}
            or type(truth["connectedComponents"]) is not int or truth["connectedComponents"] <= 0
            or type(truth["eulerCharacteristic"]) is not int):
        fail("Independent GLB topology requires the frozen actual component, chart and pose scope")
    for field in ("maximumVertices","maximumTriangles"):
        if type(truth[field]) is not int or not 0 < truth[field] <= 2**31:
            fail("Independent GLB topology needs explicit bounded decoded geometry")
    tolerance = _number(truth["landmarkToleranceMetres"])
    if tolerance <= 0 or not isinstance(decoded, dict) or decoded.get("decoder") != "asterion.independent-glb/1":
        fail("Independent GLB surface observer must read actual bounded conventional geometry")
    poses = decoded.get("poses")
    nodes = decoded.get("document", {}).get("nodes")
    if not isinstance(poses, list) or not 0 <= truth["pose"] < len(poses) or not isinstance(nodes, list):
        fail("Independent GLB surface observer did not reopen the actual named pose")
    pose = poses[truth["pose"]]
    if not isinstance(pose, dict) or not isinstance(pose.get("primitives"), list):
        fail("Independent GLB posed triangle output is missing")
    # Identify only actually active instances and reject a reused name. Names
    # select the frozen artifact scope, never stand in for geometric evidence.
    identity = None
    rows = vertices = triangles = 0
    for row in pose["primitives"]:
        budget.charge(work=8)
        node = row.get("node") if isinstance(row, dict) else None
        if type(node) is not int or not 0 <= node < len(nodes) or not isinstance(nodes[node], dict):
            fail("Independent GLB active surface has no actual owning instance")
        if nodes[node].get("name") != truth["component"]:
            continue
        if identity is not None and node != identity:
            fail("Independent GLB topology cannot uniquely select the named active component")
        identity = node
        xyz, indices = row.get("actualPositions"), row.get("actualIndices")
        charts = row.get("actualUvGeometry", {})
        uv = charts.get(truth["uvSet"]) if isinstance(charts, dict) else None
        if (row.get("mode") != 4 or not isinstance(xyz, list) or not xyz or
                not isinstance(indices, list) or not indices or len(indices) % 3 or
                not isinstance(uv, list) or len(uv) != len(xyz)):
            fail("Independent GLB surface requires actual triangle incidence and decoded per-vertex UV geometry")
        vertices += len(xyz)
        triangles += len(indices)//3
        if vertices > truth["maximumVertices"] or triangles > truth["maximumTriangles"]:
            fail("Independent GLB surface exceeds the frozen decoded fixture grant")
        rows += 1
    if not rows:
        fail("Independent GLB did not activate any actual triangles for the frozen component")
    with reserved(budget, 4096 + vertices*1536 + triangles*8192 + rows*1024):
        geometry, faces, face_uv = [], [], []
        welded = {}
        for row in pose["primitives"]:
            budget.charge(work=1)
            if row["node"] != identity:
                continue
            world, indices = row["actualPositions"], row["actualIndices"]
            texcoords = row["actualUvGeometry"][truth["uvSet"]]
            addresses = {}
            chart = {}
            for offset in range(0, len(indices), 3):
                budget.charge(work=128)
                local = indices[offset:offset+3]
                if any(type(index) is not int or not 0 <= index < len(world) for index in local):
                    fail("Independent GLB actual triangle incidence escapes original vertices")
                for index in local:
                    if index not in addresses:
                        coord = _point(world[index], 3)
                        if coord not in welded:
                            welded[coord] = len(geometry)
                            geometry.append(coord)
                        addresses[index] = welded[coord]
                        chart[index] = _point(texcoords[index], 2)
                actual_uv = tuple(chart[i] for i in local)
                u, v = _sub(actual_uv[1], actual_uv[0]), _sub(actual_uv[2], actual_uv[0])
                if u[0]*v[1] == u[1]*v[0]:
                    fail("Independent GLB reopened UV chart collapses an actual surface triangle")
                faces.append(tuple(addresses[i] for i in local))
                face_uv.append(actual_uv)
        boundary, seams, areas, components, euler = _inspect_component(geometry, faces, face_uv, truth, budget)
        boundary_curves = _curve_groups(boundary, budget)
        if any(not closed for closed, _ in boundary_curves):
            fail("Independent GLB oriented manifold boundary contains an open path")
        boundary_report = _compare_curves(boundary_curves, truth["boundary"], geometry, tolerance, budget)
        seam_report = _compare_curves(_curve_groups(seams, budget), truth["uvSeams"], geometry, tolerance, budget)
        thin = _thin_sheet(geometry, areas, truth["thinSheet"], boundary_report, budget)
        return {"actualNamedComponent": truth["component"], "pose": truth["pose"], "uvSet": truth["uvSet"],
                "usedWeldedVertices": len(geometry), "actualTriangles": len(faces),
                "actualBoundaryGraph": boundary_report, "actualUvSeamGraph": seam_report, "actualThinSheet": thin,
                "actualConnectedComponents": components,
                "actualEulerCharacteristic": euler, "empiricalAcceptance": False}


def observe_d09_surfaces(records, truth, budget):
    if not isinstance(truth, dict) or not truth or set(truth) - {"constructed-glb","reconstructed-glb"}:
        fail("D09 independent geometry topology must observe actual worked GLB outputs")
    result = {}
    for output, cases in truth.items():
        if not isinstance(cases, list) or not 0 < len(cases) <= 16:
            fail("D09 independent GLB topology requires a bounded nonempty set of frozen observed cases")
        actual = records.get(output, {})
        decoded = actual.get("decoded") if isinstance(actual, dict) else None
        result[output] = [observe_surface_topology(decoded, case, budget) for case in cases]
    return result
