"""Owned variable-topology geometric construction and evidence fitting."""
from __future__ import annotations

import math
import torch
from .contracts import OwnedFault


END, PART, VERTEX, FACE, MATERIAL, JOINT, SKIN, CLOSE = 2, 8, 9, 10, 11, 12, 13, 14


def joint_transform(joint, *, device=None, dtype=torch.float64):
    q = torch.as_tensor(joint["rotation"], device=device, dtype=dtype)
    if q.shape != (4,) or torch.linalg.vector_norm(q) <= 1e-12:
        raise OwnedFault("invalid_rig", "Native joint has no valid quaternion")
    x, y, z, w = q / torch.linalg.vector_norm(q)
    rows = (torch.stack((1 - 2 * (y*y + z*z), 2 * (x*y - z*w), 2 * (x*z + y*w))),
            torch.stack((2 * (x*y + z*w), 1 - 2 * (x*x + z*z), 2 * (y*z - x*w))),
            torch.stack((2 * (x*z - y*w), 2 * (y*z + x*w), 1 - 2 * (x*x + y*y))))
    matrix = torch.eye(4, device=device, dtype=dtype)
    scale = torch.as_tensor(joint["scale"], device=device, dtype=dtype)
    if scale.shape != (3,) or not torch.isfinite(scale).all() or (scale <= 0).any():
        raise OwnedFault("invalid_rig", "Native joint scale is not invertible")
    matrix[:3, :3] = torch.stack(rows) * scale[None]
    matrix[:3, 3] = torch.as_tensor(joint["translation"], device=device, dtype=dtype)
    return matrix


def construct_mesh(model, context, request, budget, *, native_mask=None):
    """Interpret learned native geometry programs with exact incidence guards.

    Every accepted coordinate/material/face comes from the owned model or an
    explicit caller constraint. No fixed primitive/mannequin supplies the asset.
    """
    device = next(model.parameters()).device
    generator = torch.Generator(device=device).manual_seed(request["seed"])
    tokens, components, materials, joints = [1], [], [], []
    current = None
    max_events = request["max_events"]
    for step in range(max_events):
        budget.charge(work=len(tokens) * model.spec.width * model.spec.depth)
        vertices = None if current is None or not current["vertices"] else torch.tensor([current["vertices"]], device=device)
        joint_positions = None if not joints else torch.tensor([[j["translation"] for j in joints]], device=device)
        output = model(torch.tensor([tokens], device=device), context, vertices, joint_positions,native_mask=native_mask)
        if current is None:
            allowed = [PART, MATERIAL, JOINT] + ([END] if components else [])
        else:
            allowed = [VERTEX] + ([FACE] if len(current["vertices"]) >= 3 else [])
            if current["triangles"]:
                allowed.append(CLOSE)
            if joints and len(current.get("weights", ())) < len(current["vertices"]):
                allowed.append(SKIN)
        logits = torch.full_like(output["logits"][0, -1], -torch.inf)
        logits[allowed] = output["logits"][0, -1, allowed]
        temperature = request.get("temperature", 1.0)
        event = int(logits.argmax()) if temperature == 0 else int(torch.multinomial(torch.softmax(logits / temperature, -1), 1, generator=generator))
        tokens.append(event)
        if event == END:
            state = {"components": components, "materials": materials, "joints": joints,
                     "program": tokens, "epistemic": "original_construction", "source_revision": request.get("source_revision")}
            if joints:
                transforms = []
                for joint in joints:
                    matrix = joint_transform(joint, device=device)
                    if joint["parent"] is not None:
                        matrix = transforms[joint["parent"]] @ matrix
                    transforms.append(matrix)
                state["inverse_bind_matrices"] = torch.linalg.inv(torch.stack(transforms)).cpu().tolist()
            return state
        if event == PART:
            current = {"id": f"part-{len(components)}", "vertices": [], "triangles": [], "normals": [], "uv": []}
            if materials:
                current["material"] = len(materials) - 1
        elif event == VERTEX:
            coordinate = output["coordinates"][0, -1]
            if not torch.isfinite(coordinate).all():
                raise OwnedFault("unaccepted_candidate", "Generated geometric coordinate is nonfinite")
            current["vertices"].append(coordinate.cpu().tolist())
            current["normals"].append(output["normals"][0, -1].cpu().tolist())
            current["uv"].append(output["uv"][0, -1].cpu().tolist())
        elif event == FACE:
            chosen = []
            for corner in range(3):
                pointer = output["vertex_pointer"][0, -1, corner].clone()
                if chosen:
                    pointer[chosen] = -torch.inf
                chosen.append(int(pointer.argmax()) if temperature == 0 else int(torch.multinomial(torch.softmax(pointer / temperature, -1), 1, generator=generator)))
            a, b, c = (torch.tensor(current["vertices"][i], device=device) for i in chosen)
            if torch.linalg.vector_norm(torch.linalg.cross(b - a, c - a)).item() <= request.get("area_tolerance", 1e-12):
                raise OwnedFault("unaccepted_candidate", "Generated face is degenerate")
            if any(set(chosen) == set(face) for face in current["triangles"]):
                raise OwnedFault("unaccepted_candidate", "Generated duplicate face")
            current["triangles"].append(chosen)
        elif event == MATERIAL:
            material = output["material"][0, -1]
            materials.append({"id": f"material-{len(materials)}", "base_color": torch.sigmoid(material[:4]).cpu().tolist(),
                              "metallic": float(torch.sigmoid(material[4])), "roughness": float(torch.sigmoid(material[5])),
                              "native_controls": material[6:].cpu().tolist()})
        elif event == JOINT:
            joint = output["joint"][0, -1]
            parent = None
            if joints and float(joint[15]) < 0:
                logits = output["joint_parent_pointer"][0, -1]
                parent = int(logits.argmax()) if temperature == 0 else int(torch.multinomial(torch.softmax(logits / temperature, -1), 1, generator=generator))
            quaternion = joint[3:7]
            axis = joint[10:13]
            if torch.linalg.vector_norm(quaternion) <= 1e-12 or torch.linalg.vector_norm(axis) <= 1e-12:
                raise OwnedFault("unaccepted_candidate", "Generated joint orientation/axis is unidentifiable")
            joints.append({"id": f"joint-{len(joints)}", "parent": parent, "translation": joint[:3].cpu().tolist(),
                           "rotation": torch.nn.functional.normalize(quaternion, dim=0).cpu().tolist(),
                           "scale": torch.exp(joint[7:10].clamp(-8, 8)).cpu().tolist(),
                           "limits": [float(-torch.nn.functional.softplus(joint[13])), float(torch.nn.functional.softplus(joint[14]))],
                           "axis": torch.nn.functional.normalize(axis, dim=0).cpu().tolist()})
        elif event == SKIN:
            weights = output["skin_weights"][0, -1]
            if not torch.isfinite(weights).all() or bool((weights<0).any()) or weights.numel()!=len(joints):
                raise OwnedFault("unaccepted_candidate","Generated complete skin influence field is invalid")
            # Keep every actual learned influence. Conventional GLB divides
            # these into paired four-slot sets without truncating native state.
            values=weights.double().cpu().tolist()
            total=math.fsum(values)
            if total<=0:
                raise OwnedFault("unaccepted_candidate","Generated skin has no actual joint support")
            values=[value/total for value in values]
            indices=list(range(len(joints)))
            # Each skin event labels the next unbound vertex; its native vertex
            # role is part of the autoregressive program state.
            bindings = current.setdefault("weights", [])
            if len(bindings) >= len(current["vertices"]):
                raise OwnedFault("unaccepted_candidate", "Too many skin binding events")
            bindings.append(values)
            current.setdefault("joint_indices", []).append(indices)
        elif event == CLOSE:
            if "weights" in current and len(current["weights"]) != len(current["vertices"]):
                raise OwnedFault("unaccepted_candidate", "Incomplete vertex skin binding")
            components.append(current)
            current = None
    raise OwnedFault("resumable_pause", "Geometric construction exhausted its event budget", tokens=tokens, components=components, current=current, materials=materials, joints=joints)


def triangulate(observations, cameras, *, tolerance, budget):
    """Weighted multiview DLT with reprojection/cheirality and ambiguity status."""
    if len(observations) < 2 or len(observations) != len(cameras):
        raise OwnedFault("insufficient_evidence", "Triangulation requires at least two calibrated views")
    rows = []
    for observation, camera in zip(observations, cameras):
        projection = torch.as_tensor(camera, dtype=torch.float64)
        if projection.shape != (3, 4):
            raise OwnedFault("invalid_input", "Calibrated projection must be 3×4")
        u, v, weight = observation
        if weight <= 0:
            raise OwnedFault("invalid_input", "Observation precision must be positive")
        rows.extend([(u * projection[2] - projection[0]) * math.sqrt(weight),
                     (v * projection[2] - projection[1]) * math.sqrt(weight)])
    budget.charge(work=len(rows) * 64)
    _, singular, vh = torch.linalg.svd(torch.stack(rows))
    homogeneous = vh[-1]
    if homogeneous[3].abs() < 1e-12:
        raise OwnedFault("unidentifiable", "Reconstruction lies at an unresolved projective infinity")
    homogeneous = homogeneous / homogeneous[3]
    residuals = []
    for observation, camera in zip(observations, cameras):
        projected = torch.as_tensor(camera, dtype=torch.float64) @ homogeneous
        if projected[2] <= 0:
            raise OwnedFault("conflicting_evidence", "Reconstructed point is behind an observing camera")
        residuals.append(float(torch.linalg.vector_norm(projected[:2] / projected[2] - torch.tensor(observation[:2]))))
    if max(residuals) > tolerance:
        raise OwnedFault("conflicting_evidence", "Independent views disagree beyond their observation tolerance", residuals=residuals)
    return {"position": homogeneous[:3].tolist(), "residuals": residuals, "singular_values": singular.tolist(),
            "epistemic": "derived_reconstruction"}


def fit_mesh(vertices, triangles, landmarks, cameras, targets, visibility, *, iterations, learning_rate, budget, protected=()):
    """Native differentiable reprojection fit with protected vertices and seams."""
    original = torch.as_tensor(vertices, dtype=torch.float64)
    candidate = torch.nn.Parameter(original.clone())
    faces = torch.as_tensor(triangles, dtype=torch.long)
    indices = torch.as_tensor(landmarks, dtype=torch.long)
    camera = torch.as_tensor(cameras, dtype=torch.float64)
    target = torch.as_tensor(targets, dtype=torch.float64)
    visible = torch.as_tensor(visibility, dtype=torch.float64)
    optimizer = torch.optim.Adam([candidate], lr=learning_rate)
    edges = torch.unique(torch.cat((faces[:, [0, 1]], faces[:, [1, 2]], faces[:, [2, 0]])), dim=0)
    lengths = torch.linalg.vector_norm(original[edges[:, 0]] - original[edges[:, 1]], dim=-1)
    for _ in range(iterations):
        budget.charge(work=indices.numel() * len(camera) + len(edges))
        optimizer.zero_grad()
        selected = candidate[indices]
        homogeneous = torch.cat((selected, torch.ones_like(selected[:, :1])), -1)
        projected = torch.einsum("vij,pj->vpi", camera, homogeneous)
        if (projected[..., 2][visible > 0] <= 0).any():
            raise OwnedFault("conflicting_evidence", "Fit moved observed geometry behind its camera")
        pixels = projected[..., :2] / projected[..., 2:].clamp_min(1e-12)
        residual = torch.nn.functional.huber_loss(pixels, target, reduction="none").sum(-1)
        loss = (residual * visible).sum() / visible.sum().clamp_min(1)
        current_lengths = torch.linalg.vector_norm(candidate[edges[:, 0]] - candidate[edges[:, 1]], dim=-1)
        loss = loss + (current_lengths - lengths).square().mean() * 0.01
        loss.backward()
        if candidate.grad is None or not torch.isfinite(candidate.grad).all():
            raise OwnedFault("nonfinite_fit", "Mesh observation fit has invalid derivatives")
        candidate.grad[list(protected)] = 0
        optimizer.step()
        with torch.no_grad():
            candidate[list(protected)] = original[list(protected)]
    return {"vertices": candidate.detach().tolist(), "triangles": triangles,
            "epistemic": "fitted_candidate", "independent_verification": "pending"}
