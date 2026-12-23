"""Owned spatial motion planning and actual retained mechanical realization.

The neural planner proposes native controls over actual scene identities.
Analytical FK, constrained IK, material strain/bending, swept contact and
periodic shooting operate on those controls and retain their residuals.
Unconverged proposals never acquire an acceptance label. Direct 2D generation
and animation remain the independent temporal-flow path in ProductionSession.
"""
from __future__ import annotations

from copy import deepcopy
from fractions import Fraction
import math
import numpy as np

from .contracts import OwnedFault, digest
from .dsp import exact_time
from . import dynamics
from .resolver import object_schema
from .structured import DecodePolicy, decode_values


def spatial_plan_schema(scene, *, maximum_frames, maximum_goals, maximum_colliders, maximum_cloth_components, text_bytes=1024):
    number = {"type": "number", "maxDigits": 20}
    positive = {**number, "minimum": 1e-12}
    nonnegative = {**number, "minimum": 0}
    integer = {"type": "integer", "minimum": 0, "maxDigits": 20}
    label = {"type": "string", "minLength": 1, "maxLength": text_bytes}
    array = lambda item, count, minimum=0: {"type": "array", "items": item, "minItems": minimum, "maxItems": count}
    vec3, quat = array(number, 3, 3), array(number, 4, 4)
    time = object_schema({"numerator": integer, "denominator": {**integer, "minimum": 1}})
    joints = [joint["id"] for joint in scene["joints"]]
    if not joints or len(joints) != len(set(joints)):
        raise OwnedFault("incompatible_scene", "Spatial animation requires an actual independently identified rig")
    goal = object_schema({"joint": {"enum": joints}, "position": vec3, "orientation": {"oneOf": [{"type": "null"}, quat]},
        "localPoint": vec3, "weight": positive, "orientationWeight": positive, "frame": {"const": "world"}, "units": {"const": "m"}})
    cloth_variants = []
    for component in scene["components"]:
        count = len(component["vertices"])
        if count == 0:
            raise OwnedFault("incompatible_scene", "Mechanical component has no actual vertices")
        index = {**integer, "maximum": count-1}
        field = object_schema({"time": time, "force": array(vec3, count, count)})
        cloth_variants.append(object_schema({"component": {"const": component["id"]}, "masses": array(nonnegative, count, count),
            "pinnedVertices": array(index, count), "initialVelocity": array(vec3, count, count),
            "warpCompliance": nonnegative, "weftCompliance": nonnegative, "shearCompliance": nonnegative,
            "bendCompliance": nonnegative, "thickness": positive, "friction": nonnegative, "damping": nonnegative,
            "forces": array(field, maximum_frames, 2), "units": {"const": "m-kg-s-N"},
            "parameterEvidence": array(label, maximum_goals), "uncertainty": nonnegative}))
    collider = {"oneOf": [object_schema({"id": label, "kind": {"const": "plane"}, "normal": vec3, "offset": number}),
        object_schema({"id": label, "kind": {"const": "sphere"}, "center": vec3, "radius": positive})]}
    frame = object_schema({"time": time, "root": vec3, "rotations": array(quat, len(joints), len(joints)), "goals": array(goal, maximum_goals)})
    return object_schema({"duration": time, "periodic": {"type": "boolean"}, "frames": array(frame, maximum_frames, 2),
        "cloth": array({"oneOf": cloth_variants} if cloth_variants else {"type": "null"}, maximum_cloth_components),
        "colliders": array(collider, maximum_colliders), "sourcePins": array(label, maximum_goals), "uncertainty": nonnegative})


def cloth_constraints(component, material, *, budget):
    """Rest strain and hinge angles come from the actual original surface."""
    positions = dynamics.finite_array(component["vertices"])
    faces = np.asarray(component["triangles"], dtype=np.int64)
    uv = dynamics.finite_array(component["uv"])
    if positions.ndim != 2 or positions.shape[1] != 3 or faces.ndim != 2 or faces.shape[1] != 3 or uv.shape != (len(positions), 2):
        raise OwnedFault("incompatible_material", "Anisotropic cloth requires its actual surface and material UV frame")
    if (faces < 0).any() or (faces >= len(positions)).any():
        raise OwnedFault("invalid_topology", "Cloth material faces reference absent actual vertices")
    constraints, edges = [], {}
    for index, face in enumerate(faces):
        budget.charge(work=64)
        coordinates = uv[face]
        rest = np.stack((coordinates[1]-coordinates[0], coordinates[2]-coordinates[0]), axis=1)
        if abs(float(np.linalg.det(rest))) <= np.finfo(float).eps * max(1.0, float(np.linalg.norm(rest))**2):
            raise OwnedFault("singular_material_frame", "An actual cloth triangle has no invertible material coordinates")
        inverse = np.linalg.inv(rest)
        # Normalize the material coordinate basis to the measured rest metric;
        # UV scale itself is not a physical length or fabricated material law.
        tangent = np.stack((positions[face[1]]-positions[face[0]], positions[face[2]]-positions[face[0]]), axis=1) @ inverse
        metric = tangent.T @ tangent
        eigenvalues, eigenvectors = np.linalg.eigh(metric)
        if (eigenvalues <= 0).any():
            raise OwnedFault("singular_material_frame", "Actual rest surface has a degenerate metric")
        inverse = inverse @ (eigenvectors @ np.diag(1 / np.sqrt(eigenvalues)) @ eigenvectors.T)
        for kind, field in (("warp", "warpCompliance"), ("weft", "weftCompliance"), ("shear", "shearCompliance")):
            constraints.append(dynamics.Constraint(f"{component['id']}/face/{index}/{kind}", tuple(map(int, face)), kind,
                {"inverse_rest": inverse}, float(material[field])))
        for a, d, opposite in ((face[0], face[1], face[2]), (face[1], face[2], face[0]), (face[2], face[0], face[1])):
            key = tuple(sorted((int(a), int(d))))
            edges.setdefault(key, []).append((int(a), int(d), int(opposite)))
    for edge, adjacent in sorted(edges.items()):
        if len(adjacent) > 2:
            raise OwnedFault("invalid_material_topology", "Nonmanifold edge has no unique cloth hinge")
        if len(adjacent) != 2:
            continue
        a, d, first = adjacent[0]
        second = adjacent[1][2]
        v = positions[d]-positions[a]
        one = np.cross(v, positions[first]-positions[a]); two = np.cross(positions[second]-positions[a], v)
        lengths = [np.linalg.norm(one), np.linalg.norm(two), np.linalg.norm(v)]
        if min(lengths) <= 0:
            raise OwnedFault("singular_constraint", "Cloth hinge has a degenerate actual face")
        one, two, axis = one/lengths[0], two/lengths[1], v/lengths[2]
        angle = math.atan2(float(np.cross(one, two) @ axis), float(one @ two))
        constraints.append(dynamics.Constraint(f"{component['id']}/edge/{edge[0]}/{edge[1]}/bend", (a,d,first,second), "bend", angle, float(material["bendCompliance"])))
    return constraints


def interpolate_quaternions(left, right, fraction):
    rows=[]
    for a,d in zip(left,right):
        a,d=dynamics.quaternion(a),dynamics.quaternion(d)
        cosine=float(a@d)
        if cosine<0:d=-d;cosine=-cosine
        angle=math.acos(min(1,max(-1,cosine)))
        result=(1-fraction)*a+fraction*d if angle<1e-8 else (math.sin((1-fraction)*angle)*a+math.sin(fraction*angle)*d)/math.sin(angle)
        rows.append(dynamics.quaternion(result))
    return np.asarray(rows)


def realize_spatial(scene, proposal, *, budget, solver):
    """Realize and verify actual kinematic boundaries and material dynamics.

    Rigs with two-way dynamic reaction requirements must declare and supply
    that generalized-coordinate system; this path reports its kinematic rig
    boundary explicitly and never claims it solved omitted rigid inertia.
    """
    scene=deepcopy(scene)
    duration=exact_time(proposal["duration"])
    frames=proposal["frames"]
    times=[exact_time(frame["time"]) for frame in frames]
    if duration<=0 or len(times)<2 or times[0]!=0 or times[-1]!=duration or any(a>=d for a,d in zip(times,times[1:])):
        raise OwnedFault("invalid_clock", "Spatial controls must cover both actual temporal boundaries")
    joints=scene["joints"]
    rotations=[];roots=[];ik_receipts=[]
    for frame in frames:
        pose=np.asarray([dynamics.quaternion(value) for value in frame["rotations"]])
        root=dynamics.finite_array(frame["root"],(3,))
        if pose.shape!=(len(joints),4):
            raise OwnedFault("invalid_rig", "Spatial planner omitted an actual joint")
        if frame["goals"]:
            goals=[{k:v for k,v in goal.items() if v is not None} for goal in frame["goals"]]
            result=dynamics.inverse_kinematics(joints,pose,root,goals,budget=budget,**solver["ik"])
            if not result["converged"]:
                raise OwnedFault("unaccepted_candidate", "Actual inverse-kinematic constraints did not converge", residual=result)
            pose=result["rotations"];ik_receipts.append(result)
        rotations.append(pose);roots.append(root)
    rotations,roots=np.asarray(rotations),np.asarray(roots)
    if proposal["periodic"]:
        rotation_error=max(float(np.linalg.norm(dynamics.qlog(dynamics.qmul(np.r_[-a[:3],a[3]],d)))) for a,d in zip(rotations[0],rotations[-1]))
        position_error=float(np.linalg.norm(roots[0]-roots[-1]))
        if rotation_error>solver["closure_rotation_tolerance"] or position_error>solver["closure_position_tolerance"]:
            raise OwnedFault("unaccepted_candidate", "Periodic articulation endpoints do not share an actual pose", rotation=rotation_error,position=position_error)
    by_component={component["id"]:component for component in scene["components"]}
    if len(by_component)!=len(scene["components"]):
        raise OwnedFault("invalid_scene", "Independent component identities repeat")
    if len({cloth["component"] for cloth in proposal["cloth"]})!=len(proposal["cloth"]):
        raise OwnedFault("invalid_dynamics", "More than one material system claims the same component")
    cloth_fields=[];mechanical_receipts=[]
    for material in proposal["cloth"]:
        if material["units"]!="m-kg-s-N" or material["component"] not in by_component:
            raise OwnedFault("semantic_incompatibility", "Cloth mechanics have unresolved component/unit authority")
        component=by_component[material["component"]]
        force_times=[exact_time(row["time"]) for row in material["forces"]]
        forces=[dynamics.finite_array(row["force"],(len(component["vertices"]),3)) for row in material["forces"]]
        if not force_times or force_times[0]!=0 or force_times[-1]!=duration or any(a>=d for a,d in zip(force_times,force_times[1:])):
            raise OwnedFault("incomplete_force_clock", "Actual mechanical forces do not cover the full temporal boundary")
        pins=material["pinnedVertices"]
        if len(set(pins))!=len(pins) or any(type(i) is not int or i<0 or i>=len(component["vertices"]) for i in pins):
            raise OwnedFault("invalid_boundary", "Cloth pin references an absent actual vertex")
        masses=dynamics.finite_array(material["masses"],(len(component["vertices"]),)).copy()
        if any(masses[i]<=0 for i in range(len(masses)) if i not in pins):
            raise OwnedFault("invalid_material", "Free cloth requires actual positive inertial masses")
        masses[pins]=0
        constraints=cloth_constraints(component,material,budget=budget)
        def boundary(time):
            section=min(len(times)-2,max(0,next((i-1 for i,t in enumerate(times) if t>time),len(times)-2)))
            fraction=float((time-times[section])/(times[section+1]-times[section]))
            pose=interpolate_quaternions(rotations[section],rotations[section+1],fraction)
            root=roots[section]*(1-fraction)+roots[section+1]*fraction
            if len(component.get("joint_indices", ())) == 0:
                return dynamics.finite_array(component["vertices"])
            return dynamics.skin([component],joints,pose,root,scene["inverse_bind_matrices"],budget)[0]["vertices"]
        initial_positions=boundary(Fraction(0));initial_velocity=dynamics.finite_array(material["initialVelocity"],initial_positions.shape)
        system=dynamics.XPBD(initial_positions,initial_velocity,masses,constraints,triangles=component["triangles"],thickness=material["thickness"],friction=material["friction"])
        count=initial_positions.size
        initial=np.r_[initial_positions.ravel(),initial_velocity.ravel()]
        def cycle(state, retain=False):
            system.restore({"positions":state[:count].reshape(initial_positions.shape),"velocities":state[count:].reshape(initial_positions.shape),"multipliers":[0.]*len(constraints)})
            recorded=[system.positions.copy()];receipts=[]
            for frame_index in range(1,len(times)):
                interval=times[frame_index]-times[frame_index-1]
                substeps=solver["substeps"]
                if type(substeps) is not int or substeps<=0:
                    raise OwnedFault("invalid_solver", "Mechanical substep count must be an admitted positive integer")
                step=interval/substeps
                for substep in range(substeps):
                    time=times[frame_index-1]+step*(substep+1)
                    span=min(len(force_times)-2,max(0,next((i-1 for i,t in enumerate(force_times) if t>time),len(force_times)-2)))
                    fraction=float((time-force_times[span])/(force_times[span+1]-force_times[span]))
                    force=forces[span]*(1-fraction)+forces[span+1]*fraction
                    actual_boundary=boundary(time)
                    if pins:
                        system.positions[pins]=actual_boundary[pins]
                        system.velocities[pins]=0
                    result=system.step(float(step),force,budget=budget,colliders=proposal["colliders"],damping=material["damping"],**solver["xpbd"])
                    if not result["converged"]:
                        raise OwnedFault("unaccepted_candidate", "Actual strain/contact solve did not satisfy its residual gate", component=component["id"],time=str(time),residual=result)
                    if retain:receipts.append({"time":str(time),"residual":result["residual"],"contacts":result["contacts"],"iterations":result["iterations"]})
                if retain:recorded.append(system.positions.copy())
            return np.r_[system.positions.ravel(),system.velocities.ravel()],{"frames":recorded if retain else None,"steps":receipts}
        closure=None
        if proposal["periodic"]:
            fixed={int(i*3+axis):float(initial_positions[i,axis]) for i in pins for axis in range(3)}
            fixed.update({int(count+i*3+axis):0.0 for i in pins for axis in range(3)})
            closure=dynamics.periodic_shooting(cycle,initial,budget=budget,fixed=fixed,**solver["periodic"])
            if not closure["converged"]:
                raise OwnedFault("unaccepted_candidate", "Nonlinear material cycle has not closed", closure=closure)
            initial=closure["initial"]
        final,trace=cycle(initial,True)
        cloth_fields.append({"component":component["id"],"space":"world","deformation":"final","positions":[frame.tolist() for frame in trace["frames"]]})
        mechanical_receipts.append({"component":component["id"],"material":material,"closure":closure,"trace":trace["steps"],
            "initial":initial,"final":final,"boundary":"kinematic-rig","twoWayRigidDynamicsSolved":False})
    result=dynamics.timeline(joints,rotations,roots,times,duration=duration,cloth=cloth_fields,source_pins=proposal["sourcePins"])
    result["periodic"]=proposal["periodic"]
    scene["timeline"]=result
    return {"scene":scene,"plan":proposal,"inverseKinematics":ik_receipts,"mechanics":mechanical_receipts,
            "state":"unaccepted-candidate","empiricalAcceptance":"pending","retainedNativeConstruction":True}


def produce_spatial(model,tokenizer,scene,native,*,assets,request,budget,native_mask=None):
    schema=spatial_plan_schema(scene,**assets["spatial_motion_limits"])
    policy=request.get("spatial_motion_policy",assets["spatial_motion_policy"])
    policy=policy if isinstance(policy,DecodePolicy) else DecodePolicy(**policy)
    decoded=decode_values(model.spatial_plan,tokenizer,native,schema,policy,budget,native_mask=native_mask)
    if not decoded["complete"]:
        raise OwnedFault("resumable_pause","Actual spatial motion decoder frontier is incomplete",continuation=decoded)
    candidates=[];rejected=[]
    for proposal in decoded["values"]:
        try:
            value=realize_spatial(scene,proposal["value"],budget=budget,solver=request["motion_solver"])
            candidates.append((proposal["log_probability"],value))
        except OwnedFault as failure:
            if failure.code in ("resource_exhausted","cancelled","permission_denied"):
                raise
            rejected.append({"proposal":proposal["value"],"code":failure.code,"details":failure.details})
    if not candidates:
        raise OwnedFault("unaccepted_candidate","No actual spatial proposal satisfied its declared mechanics",rejected=rejected)
    if request.get("deterministic") and len(candidates)!=1:
        raise OwnedFault("ambiguous","Several distinct actual motion constructions remain",candidates=[value for _,value in candidates])
    import random
    maximum=max(score for score,_ in candidates)
    selected=random.Random(request["seed"]).choices(candidates,[math.exp(score-maximum) for score,_ in candidates])[0][1]
    selected["rejectedProposals"]=rejected
    return selected
