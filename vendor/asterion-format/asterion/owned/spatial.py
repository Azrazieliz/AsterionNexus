"""Editable native surfaces, reconstruction, topology and UV correspondence.

Operations retain independent components, calibrated observations, seam maps and
uncertainty. A reconstructed scalar field is one optional source representation;
it never replaces explicit meshes or forces another derivative through 3D.
"""
from __future__ import annotations

from collections import defaultdict, deque
from copy import deepcopy
import math
import numpy as np

from .contracts import OwnedFault


def mesh_arrays(component):
    vertices = np.asarray(component["vertices"], dtype=np.float64)
    faces = np.asarray(component["triangles"], dtype=np.int64)
    if vertices.ndim != 2 or vertices.shape[1] != 3 or not len(vertices) or not np.isfinite(vertices).all():
        raise OwnedFault("invalid_geometry", "Native vertex positions are not finite 3D points")
    if faces.ndim != 2 or faces.shape[1] != 3 or not len(faces) or faces.min() < 0 or faces.max() >= len(vertices):
        raise OwnedFault("invalid_geometry", "Native face incidence is invalid")
    if np.any(np.sort(faces, axis=1)[:, 1:] == np.sort(faces, axis=1)[:, :-1]):
        raise OwnedFault("invalid_geometry", "A native triangle repeats a vertex")
    return vertices, faces


def topology(component, *, area_tolerance, require_manifold=False):
    vertices, faces = mesh_arrays(component)
    area_vectors = np.cross(vertices[faces[:, 1]] - vertices[faces[:, 0]], vertices[faces[:, 2]] - vertices[faces[:, 0]])
    lengths = np.linalg.norm(area_vectors, axis=1)
    if np.any(lengths <= area_tolerance):
        raise OwnedFault("degenerate_surface", "Native face has no resolvable surface area", faces=np.flatnonzero(lengths <= area_tolerance).tolist())
    normals = area_vectors / lengths[:, None]
    halfedges = defaultdict(list)
    face_keys = set()
    for index, face in enumerate(faces):
        key = tuple(sorted(face))
        if key in face_keys:
            raise OwnedFault("duplicate_surface", "Native surface contains duplicate face incidence")
        face_keys.add(key)
        for a, b in zip(face, np.roll(face, -1)):
            halfedges[tuple(sorted((int(a), int(b))))].append((index, int(a), int(b)))
    nonmanifold = [list(edge) for edge, incidences in halfedges.items() if len(incidences) > 2]
    winding = [list(edge) for edge, incidences in halfedges.items() if len(incidences) == 2 and incidences[0][1:] == incidences[1][1:]]
    if require_manifold and (nonmanifold or winding):
        raise OwnedFault("invalid_topology", "Required oriented manifold surface is not satisfied", nonmanifold=nonmanifold, winding=winding)
    vertex_normals = np.zeros_like(vertices)
    for corner in range(3):
        np.add.at(vertex_normals, faces[:, corner], area_vectors)
    magnitude = np.linalg.norm(vertex_normals, axis=1)
    if np.any(magnitude <= area_tolerance):
        raise OwnedFault("unresolved_normal", "Isolated or cancelling surface incidence has no valid vertex normal", vertices=np.flatnonzero(magnitude <= area_tolerance).tolist())
    return {"edges": dict(halfedges), "face_normals": normals, "areas": lengths / 2,
            "normals": vertex_normals / magnitude[:, None], "nonmanifold": nonmanifold,
            "inconsistent_winding": winding, "boundary": [edge for edge, uses in halfedges.items() if len(uses) == 1]}


def conjugate_gradient(operator, rhs, *, tolerance, iterations, budget, initial=None):
    rhs = np.asarray(rhs, dtype=np.float64)
    x = np.zeros_like(rhs) if initial is None else np.asarray(initial, dtype=np.float64).copy()
    residual = rhs - operator(x)
    direction = residual.copy()
    square = float(np.sum(residual * residual))
    target = tolerance * max(1.0, float(np.linalg.norm(rhs)))
    for index in range(iterations):
        budget.charge(work=rhs.size * 8)
        if math.sqrt(square) <= target:
            return x, {"iterations": index, "residual": math.sqrt(square), "tolerance": target}
        projected = operator(direction)
        denominator = float(np.sum(direction * projected))
        if denominator <= 0 or not math.isfinite(denominator):
            raise OwnedFault("singular_surface", "Native constrained system is not positive definite")
        step = square / denominator
        x += step * direction
        residual -= step * projected
        updated = float(np.sum(residual * residual))
        direction = residual + updated / square * direction
        square = updated
    raise OwnedFault("resumable_pause", "Native surface solve needs more work", solution=x.tolist(), residual=math.sqrt(square))


def charts(component, *, crease_radians, protected_seams=(), maximum_faces, budget):
    vertices, faces = mesh_arrays(component)
    structure = topology(component, area_tolerance=1e-14, require_manifold=True)
    protected = {tuple(sorted(pair)) for pair in protected_seams}
    adjacency = defaultdict(list)
    for edge, uses in structure["edges"].items():
        if len(uses) == 2 and edge not in protected:
            a, b = uses[0][0], uses[1][0]
            if np.dot(structure["face_normals"][a], structure["face_normals"][b]) >= math.cos(crease_radians):
                adjacency[a].append(b)
                adjacency[b].append(a)
    visited, result = set(), []
    for root in range(len(faces)):
        if root in visited:
            continue
        queue, chosen = deque([root]), []
        while queue and len(chosen) < maximum_faces:
            index = queue.popleft()
            if index in visited:
                continue
            visited.add(index)
            chosen.append(index)
            queue.extend(sorted(adjacency[index]))
            budget.charge(work=1 + len(adjacency[index]))
        result.append(chosen)
    return result


def harmonic_uv(component, face_indices, *, budget, tolerance, iterations):
    """Positive-weight disk parameterization with exact source correspondence.

    Closed/genus/hole charts require an explicit cut, reported as a native
    topology condition. No silently overlapping projection is accepted.
    """
    vertices, all_faces = mesh_arrays(component)
    faces = all_faces[np.asarray(face_indices, dtype=np.int64)]
    source_ids = sorted(set(faces.flatten()))
    local = {identity: i for i, identity in enumerate(source_ids)}
    positions = vertices[source_ids]
    triangles = np.asarray([[local[int(v)] for v in face] for face in faces])
    uses, neighbors = defaultdict(list), defaultdict(set)
    for face in triangles:
        for a, b in zip(face, np.roll(face, -1)):
            uses[tuple(sorted((int(a), int(b))))].append((int(a), int(b)))
            neighbors[int(a)].add(int(b))
            neighbors[int(b)].add(int(a))
    outgoing = {}
    for incidences in uses.values():
        if len(incidences) == 1:
            a, b = incidences[0]
            if a in outgoing:
                raise OwnedFault("requires_chart_cut", "UV chart boundary is not a simple disk")
            outgoing[a] = b
    if not outgoing:
        raise OwnedFault("requires_chart_cut", "A closed native chart needs retained seam cuts")
    boundary, cursor = [], min(outgoing)
    while cursor not in boundary:
        boundary.append(cursor)
        if cursor not in outgoing:
            raise OwnedFault("requires_chart_cut", "UV boundary is open or unoriented")
        cursor = outgoing[cursor]
    if cursor != boundary[0] or len(boundary) != len(outgoing):
        raise OwnedFault("requires_chart_cut", "Multiply connected chart requires explicit additional seam cuts")
    lengths = np.linalg.norm(positions[boundary] - positions[np.roll(boundary, -1)], axis=1)
    if lengths.sum() <= 0:
        raise OwnedFault("degenerate_surface", "UV boundary has no arc length")
    phase = np.concatenate(([0.0], np.cumsum(lengths[:-1]))) / lengths.sum() * 2 * math.pi
    uv = np.zeros((len(source_ids), 2))
    uv[boundary] = np.stack((np.cos(phase), np.sin(phase)), 1)
    interior = sorted(set(range(len(source_ids))) - set(boundary))
    index = {v: i for i, v in enumerate(interior)}
    diagonal = np.asarray([len(neighbors[v]) for v in interior], dtype=float)
    rhs = np.zeros((len(interior), 2))
    edges = []
    for v in interior:
        for neighbor in neighbors[v]:
            if neighbor in index:
                edges.append((index[v], index[neighbor]))
            else:
                rhs[index[v]] += uv[neighbor]
    def multiply(x):
        out = diagonal[:, None] * x
        for a, b in edges:
            out[a] -= x[b]
        return out
    witness = {"iterations": 0, "residual": 0}
    if interior:
        solved, witness = conjugate_gradient(multiply, rhs, tolerance=tolerance, iterations=iterations, budget=budget)
        uv[interior] = solved
    a = uv[triangles[:, 1]] - uv[triangles[:, 0]]
    b = uv[triangles[:, 2]] - uv[triangles[:, 0]]
    signed = a[:, 0] * b[:, 1] - a[:, 1] * b[:, 0]
    if np.any(abs(signed) <= tolerance) or np.any(signed * signed[0] <= 0):
        raise OwnedFault("invalid_uv", "Native UV chart contains a foldover or singular face")
    return {"source_vertices": source_ids, "source_faces": list(face_indices), "triangles": triangles,
            "uv": (uv + 1) / 2, "solver": witness, "seams": [source_ids[v] for v in boundary]}


def atlas(component, *, crease_radians, maximum_faces, padding, budget, tolerance=1e-9, iterations=10000):
    if not 0 <= padding < 0.25 or maximum_faces <= 0:
        raise OwnedFault("invalid_uv", "Atlas padding/work bound is invalid")
    selected = charts(component, crease_radians=crease_radians, maximum_faces=maximum_faces, budget=budget)
    pending = deque(selected)
    mapped = []
    while pending:
        group = pending.popleft()
        try:
            mapped.append(harmonic_uv(component, group, budget=budget, tolerance=tolerance, iterations=iterations))
        except OwnedFault as failure:
            if failure.code not in ("requires_chart_cut", "invalid_uv") or len(group) == 1:
                raise
            # Deterministic graph partitions create explicit retained seams.
            # Their source face/vertex correspondence is never discarded.
            midpoint = len(group) // 2
            pending.extend((group[:midpoint], group[midpoint:]))
    count = len(mapped)
    columns = math.ceil(math.sqrt(count))
    rows = math.ceil(count / columns)
    original, _ = mesh_arrays(component)
    result = {key: deepcopy(value) for key, value in component.items() if key not in ("vertices", "triangles", "uv", "normals", "weights", "joint_indices")}
    result.update(vertices=[], triangles=[], uv=[], source_vertex=[], charts=[])
    for i, chart in enumerate(mapped):
        offset = len(result["vertices"])
        cell = np.array([i % columns, i // columns])
        packed = (chart["uv"] * (1 - 2 * padding) + padding + cell) / np.array([columns, rows])
        result["vertices"].extend(original[chart["source_vertices"]].tolist())
        result["triangles"].extend((chart["triangles"] + offset).tolist())
        result["uv"].extend(packed.tolist())
        result["source_vertex"].extend(chart["source_vertices"])
        result["charts"].append({k: v for k, v in chart.items() if k not in ("uv", "triangles")})
        for field in ("weights", "joint_indices"):
            if field in component:
                result.setdefault(field, []).extend([component[field][v] for v in chart["source_vertices"]])
    result["normals"] = topology(result, area_tolerance=1e-14)["normals"].tolist()
    return result


def fuse_depth(views, *, origin, spacing, shape, truncation, budget):
    """Calibrated weighted TSDF with independently retained observed support."""
    if any(type(n) is not int or n <= 1 for n in shape) or spacing <= 0 or truncation <= 0:
        raise OwnedFault("invalid_reconstruction", "Native reconstruction grid/metric scale is invalid")
    count = math.prod(shape)
    budget.charge(reserve=count * 16)
    field, weights = np.zeros(count), np.zeros(count)
    try:
        for view in views:
            depth = np.asarray(view["depth"], dtype=float)
            confidence = np.asarray(view["confidence"], dtype=float)
            camera = np.asarray(view["world_to_camera"], dtype=float)
            intrinsic = np.asarray(view["intrinsic"], dtype=float)
            if depth.shape != confidence.shape or depth.ndim != 2 or camera.shape != (4, 4) or intrinsic.shape != (3, 3):
                raise OwnedFault("invalid_reconstruction", "Calibrated native depth observation shape differs")
            if not all(np.isfinite(v).all() for v in (depth, confidence, camera, intrinsic)) or (confidence < 0).any():
                raise OwnedFault("invalid_reconstruction", "Reconstruction evidence is nonfinite or has negative precision")
            for start in range(0, count, 65536):
                stop = min(count, start + 65536)
                indices = np.stack(np.unravel_index(np.arange(start, stop), shape), 1)
                world = np.asarray(origin) + spacing * indices
                points = world @ camera[:3, :3].T + camera[:3, 3]
                projected = points @ intrinsic.T
                visible = points[:, 2] > 0
                screen = projected[:, :2] / np.where(projected[:, 2:3] != 0, projected[:, 2:3], 1)
                screen = np.rint(screen).astype(np.int64)
                visible &= (screen[:, 0] >= 0) & (screen[:, 0] < depth.shape[1]) & (screen[:, 1] >= 0) & (screen[:, 1] < depth.shape[0])
                selected = np.flatnonzero(visible)
                u, v = screen[selected].T
                delta = depth[v, u] - points[selected, 2]
                usable = (depth[v, u] > 0) & (delta >= -truncation) & (confidence[v, u] > 0)
                selected, delta, precision = selected[usable], delta[usable], confidence[v[usable], u[usable]]
                field[start + selected] += precision * np.clip(delta / truncation, -1, 1)
                weights[start + selected] += precision
                budget.charge(work=(stop-start) * 32)
        known = weights > 0
        field[known] /= weights[known]
        # Unknown is a separate support field. Its zero-valued storage never
        # means an observed surface and cannot create a triangle below.
        return {"values": field.reshape(shape), "support": weights.reshape(shape), "origin": list(origin),
                "spacing": spacing, "truncation": truncation, "views": [v["evidence"] for v in views],
                "status": "derived-from-observed-depth"}
    finally:
        budget.release(count * 16)


def extract_surface(volume, *, budget):
    """Conforming tetrahedral isosurface with shared edge identities."""
    values, support = np.asarray(volume["values"]), np.asarray(volume["support"])
    if values.shape != support.shape or values.ndim != 3 or min(values.shape) < 2:
        raise OwnedFault("invalid_reconstruction", "Supported scalar surface extent differs")
    corners = np.array([[0,0,0],[1,0,0],[1,1,0],[0,1,0],[0,0,1],[1,0,1],[1,1,1],[0,1,1]])
    tetrahedra = [(0,1,2,6),(0,2,3,6),(0,3,7,6),(0,7,4,6),(0,4,5,6),(0,5,1,6)]
    edge_vertices, vertices, faces, provenance = {}, [], [], []
    for cell in np.ndindex(*(n-1 for n in values.shape)):
        budget.charge(work=6)
        ids = corners + np.array(cell)
        scalars = values[tuple(ids.T)]
        known = support[tuple(ids.T)] > 0
        for tetrahedron in tetrahedra:
            if not all(known[v] for v in tetrahedron):
                continue
            negative = [v for v in tetrahedron if scalars[v] < 0]
            positive = [v for v in tetrahedron if scalars[v] >= 0]
            if not negative or not positive:
                continue
            polygon = []
            for a in negative:
                for b in positive:
                    edge = (tuple(ids[a]),) if scalars[a] == 0 else (tuple(ids[b]),) if scalars[b] == 0 else tuple(sorted((tuple(ids[a]), tuple(ids[b]))))
                    if edge not in edge_vertices:
                        fraction = scalars[a] / (scalars[a] - scalars[b])
                        point = np.asarray(volume["origin"]) + volume["spacing"] * (ids[a] + fraction * (ids[b] - ids[a]))
                        edge_vertices[edge] = len(vertices)
                        vertices.append(point)
                        provenance.append({"edge": edge, "fraction": float(fraction)})
                    polygon.append(edge_vertices[edge])
            polygon = list(dict.fromkeys(polygon))
            if len(polygon) < 3:
                continue
            points = np.asarray([vertices[v] for v in polygon])
            gradient = np.linalg.solve(np.stack([ids[v]-ids[tetrahedron[0]] for v in tetrahedron[1:]]),
                                       np.array([scalars[v]-scalars[tetrahedron[0]] for v in tetrahedron[1:]]))
            normal = gradient / np.linalg.norm(gradient)
            center = points.mean(0)
            axis = points[0] - center
            axis /= np.linalg.norm(axis)
            second = np.cross(normal, axis)
            order = np.argsort(np.arctan2((points-center) @ second, (points-center) @ axis))
            ordered = [polygon[i] for i in order]
            for i in range(1, len(ordered)-1):
                triangle = [ordered[0], ordered[i], ordered[i+1]]
                a, b, c = (vertices[v] for v in triangle)
                if np.dot(np.cross(b-a,c-a), normal) < 0:
                    triangle[1], triangle[2] = triangle[2], triangle[1]
                if np.linalg.norm(np.cross(b-a,c-a)) > 1e-14:
                    faces.append(triangle)
    if not faces:
        raise OwnedFault("insufficient_evidence", "No supported crossing defines an actual recoverable surface")
    retained = sorted({v for face in faces for v in face})
    remap = {v: i for i, v in enumerate(retained)}
    result = {"id": "reconstructed-surface", "vertices": [vertices[v].tolist() for v in retained], "triangles": [[remap[v] for v in face] for face in faces],
              "surface_correspondence": [provenance[v] for v in retained], "source_views": volume["views"]}
    result["normals"] = topology(result, area_tolerance=1e-14)["normals"].tolist()
    return result
