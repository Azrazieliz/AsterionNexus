"""Operational G13 evidence for calibrated complete E03/E04 held-out tasks."""
from fractions import Fraction
import math

from .conformance import rational, reserved
from .contracts import digest
from .native_experiments import exact_pointer, resolve_observed
from .wp04_depth_observation import _pixel, dot, intersect, projection, vec
from .wp04_g02_geometry_observation import _marker
from .wp04_g13_learned_closure import fail


PINS=("namespace","revision","signedManifestChunk","closureDigest")
CONSTRUCTION="/result/objects/1/payload"


def _identity(native,records,binding,source,identity):
    row=records.get(identity,{})
    role=binding["sources"][source]
    item=(role["captures"][identity[len("evidence:"):]]["provenance"] if identity.startswith("evidence:")
          else role["captures"][identity])
    if (row.get("sha256")!=item["sha256"] or any(row.get(k)!=role[k] for k in PINS[:2])):
        fail("independent conventional readback differs from the preregistered exact original")
    signed=native["steps"][identity]["result"]
    if (exact_pointer(signed,"/records/0/id")!=item["object"]
            or exact_pointer(signed,"/records/0/payload/resource")!=item["resource"]):
        fail("the actual signed original does not match the authorized source object")
    return row


def observe_heldout_surface(native,records,binding,budget):
    output=records["producer-output"]
    if (output.get("mediaType")!="model/gltf-binary"
            or output["decoded"].get("decoder")!="asterion.independent-glb/1"
            or len(output["decoded"]["poses"])!=2):
        fail("actual ordinary E03 result has no independently reopened editable GLB")
    decoded=output["decoded"]
    nodes=decoded["document"]["nodes"]
    parts=decoded["poses"][0]["primitives"]
    faces=sum(len(row["actualIndices"])//3 for row in parts)
    policy=binding["policy"]
    wanted=policy["components"]
    if faces<policy["minimumTriangles"] or {nodes[p["node"]].get("name") for p in parts}!=set(wanted):
        fail("unclipped E03 must generate the independent semantic component roster and full editable geometry")
    if len({p["node"] for p in parts})<len(wanted) or any(row["mode"]!=4 for row in parts):
        fail("full generated object requires distinct editable triangle components, not grouped summary records")
    edit=policy["novelEdit"]
    edited=decoded["poses"][1]["primitives"]
    original_nodes={(p["node"],p["primitive"]):p for p in parts}
    moved_nodes={(p["node"],p["primitive"]):p for p in edited}
    if set(original_nodes)!=set(moved_nodes) or not 0<=edit["node"]<len(nodes) or nodes[edit["node"]].get("name")!=edit["component"]:
        fail("independent conventional edit cannot replace geometry or silently target a different component")
    moved=still=0
    for key,prior in original_nodes.items():
        revised=moved_nodes[key]
        if (prior["actualIndices"]!=revised["actualIndices"] or len(prior["actualPositions"])!=len(revised["actualPositions"])
                or not prior["actualPositions"]):
            fail("independent edit unexpectedly changes the generated source triangle topology")
        for a,b in zip(prior["actualPositions"],revised["actualPositions"],strict=True):
            budget.charge(work=64)
            displacement=math.dist(a,b)
            if key[0]==edit["node"]:
                if displacement<edit["minimumChangeMetres"]:
                    fail("actual targeted geometry does not follow the independently requested edit")
                moved+=1
            else:
                if displacement!=0:
                    fail("independent part edit changed a protected untargeted output component")
                still+=1
    if not moved or not still:
        fail("full editable geometry needs both a nontrivial observed targeted change and preserved original components")
    with reserved(budget,4096*faces+512*sum(len(p["actualPositions"]) for p in parts)+8192):
        mesh=[]
        for part in parts:
            name=nodes[part["node"]]["name"]
            indices,xyz=part["actualIndices"],part["actualPositions"]
            points=[vec(p,3) for p in xyz]
            for i in range(0,len(indices),3):
                budget.charge(work=64)
                mesh.append((name,tuple(points[idx] for idx in indices[i:i+3])))
        seen_origins=set()
        held_groups=set()
        seen_parts=set()
        rays=tests=0
        error=Fraction(0)
        for key,item in binding["sources"]["original"]["captures"].items():
            row=_identity(native,records,binding,"original",key)["decoded"]["value"]
            lineage=row.get("independentPartition",{})
            identifiers={lineage.get("sourceWork"),row.get("sourceGroup"),*lineage.get("captureLineage",())}
            if (row.get("schema")!="asterion.depth-observations/1" or row.get("frame")!=policy["frame"]
                    or row.get("measurementState")!="source-asserted-measured" or not row.get("calibration")
                    or row.get("imageOrigin")!="top-left-pixel-centers" or row.get("depthConvention")!="projective-denominator"
                    or row.get("lengthUnit")!="m" or lineage.get("role")!="heldout"
                    or any(not isinstance(v,str) or not v for v in identifiers)
                    or identifiers&set(policy["trainingSourceGroups"]) or identifiers&held_groups):
                fail("held-out original depth captures are not separately measured, calibrated or non-overlapping")
            held_groups.update(identifiers)
            origin,inverse,_=projection(row.get("projection"))
            if origin in seen_origins:
                fail("two aliases of one view cannot supply geometric coverage")
            seen_origins.add(origin)
            for test in item["rays"]:
                pixel=test["pixel"]
                z,sigma=_pixel(row,pixel,item["maximumPixels"])
                heading=inverse((*pixel,1))
                first=None
                for name,triangle in mesh:
                    budget.charge(work=512)
                    tests+=1
                    if tests>policy["maximumRayTests"]:
                        fail("independent E03 work exceeds the preregistered ray grant")
                    hit=intersect(origin,heading,triangle)
                    if hit is None:
                        continue
                    if first is None or hit<first[0]:
                        first=(hit,{name})
                    elif hit==first[0]:
                        first[1].add(name)
                if first is None or first[1]!={test["component"]}:
                    fail("actual reopened surface is absent or occluded by an incorrect generated component")
                seen_parts.add(test["component"])
                rays+=1
                error=max(error,abs(first[0]-z)/sigma)
        if seen_parts!=set(wanted):
            fail("every distinct generated component must have actual original held-out surface coverage")
        return {"actualHeldOutObservations":rays,"actualMeasuredComponents":sorted(seen_parts),
                "actualWorstCalibratedError":float(error),"actualCandidateComplexity":faces,"actualEditableGeometryObserved":True}


def _timed_centres(decoded,markers,minimum,maximum,budget):
    envelope=decoded.get("envelope",{})
    frames=decoded.get("frames",())
    if not isinstance(envelope,dict) or not envelope.get("frames") or len(frames)!=len(envelope["frames"]) or not minimum<=len(frames)<=maximum:
        fail("ordinary E04 and held-out reference must expose complete separate conventional APNG sequences")
    clock=Fraction(0)
    out={}
    for frame in frames:
        occurrence=clock
        length=rational(frame["duration"])
        if length<=0:
            fail("independent conventional time is nonpositive")
        clock+=length
        if occurrence not in markers:
            continue
        values=frame.get("markers")
        if not isinstance(values,list) or len(values)!=len(markers[occurrence]):
            fail("actual APNG stream did not preserve the independent bounded pixel projection")
        out[occurrence]=tuple(tuple(rational(axis) for axis in point) for point in values)
    if set(out)!=set(markers) or any(time>=clock for time in markers):
        fail("the exact held-out physical clock phases are not present in the complete conventional sequence")
    return clock,out


def observe_heldout_motion(native,records,binding,construction,budget,training_evidence):
    policy=binding["policy"]
    output=records["producer-output"]
    mark={rational(row["time"]):row["markers"] for row in policy["phases"]}
    candidate,actual=_timed_centres(output["decoded"],mark,policy["minimumFrames"],policy["maximumFrames"],budget)
    history=construction["mechanicalResult"]
    if not history.get("converged") or not history.get("definitions") or len(construction["samples"])!=len(output["decoded"]["frames"]):
        fail("actual learned temporal proposal must solve and render the complete native sequence")
    if "motion" in binding["sources"]:
        motion_identity=_ordinary_motion_clip(native,binding,construction,history,candidate,budget)
    else:
        if (construction.get("sourcePins")!=[] or construction.get("motionVerification",{}).get("sources")!=[]
                or any(phase.get("controlReceipts")!=[] for phase in history["definitions"])):
            fail("unclipped E04 unexpectedly depends on acquired external Motion controls")
        motion_identity={"actualUnclippedTimeline":True}
    error=Fraction(0)
    variation=Fraction(0)
    signed_roots=set()
    source_groups=set()
    for identity in binding["sources"]["original"]["captures"]:
        reference=_identity(native,records,binding,"original",identity)
        provenance=_identity(native,records,binding,"original","evidence:"+identity)["decoded"]["value"]
        roots=provenance.get("evidenceRoots")
        lineage=provenance.get("captureLineage")
        if (not isinstance(provenance,dict) or provenance.get("schema")!="asterion.wp04.original-temporal-capture/1"
                or provenance.get("mediaSha256")!=reference["sha256"] or provenance.get("measurementState")!="source-asserted-measured"
                or provenance.get("partition")!="heldout" or not provenance.get("calibration")
                or not isinstance(roots,list) or not roots or any(r not in policy["heldOutEvidenceRoots"] for r in roots)
                or training_evidence.intersection(roots) or not isinstance(lineage,list) or not lineage
                or any(not isinstance(member,str) or not member for member in lineage)
                or not isinstance(provenance.get("sourceWork"),str) or not provenance["sourceWork"]
                or source_groups.intersection([provenance["sourceWork"],*lineage])):
            fail("actual APNG reference lacks separately signed, disjoint measured original lineage")
        signed_roots.update(roots)
        source_groups.update([provenance["sourceWork"],*lineage])
        if reference["sha256"]==output["sha256"]:
            fail("rendered bytes cannot supply their own independent held-out observation")
        duration,marks=_timed_centres(reference["decoded"],mark,policy["minimumFrames"],policy["maximumFrames"],budget)
        if duration!=candidate:
            fail("ordinary temporal sample and actual independent source do not share the exact complete duration")
        first=marks[min(marks)]
        for phase,bodies in marks.items():
            for observed,wanted,initial in zip(actual[phase],bodies,first,strict=True):
                budget.charge(work=256)
                error=max(error,dot(tuple(a-b for a,b in zip(observed,wanted)),tuple(a-b for a,b in zip(observed,wanted))))
                variation=max(variation,dot(tuple(a-b for a,b in zip(wanted,initial)),tuple(a-b for a,b in zip(wanted,initial))))
    if signed_roots!=set(policy["heldOutEvidenceRoots"]):
        fail("actual measured APNG authority disagrees with the frozen held-out evidence groups")
    if variation<Fraction(policy["minimumTravelPixels"])**2:
        fail("original held-out phases must exhibit actual differentiated movement")
    return {"actualHeldOutObservations":len(mark)*len(next(iter(mark.values()))),
            "actualWorstCalibratedError":math.sqrt(float(error)),"actualCandidateComplexity":len(output["decoded"]["frames"]),
            **motion_identity}


def _ordinary_motion_clip(native,binding,construction,history,candidate,budget):
    motion=binding["sources"]["motion"]
    got=native["steps"]["attach-motion"]["result"]
    producer=binding["sources"]["producer"]
    if (got.get("attached") is not True or got.get("receiverUnchanged") is not True or got.get("lease")!=motion["lease"]
            or any(got.get(k)!=motion[k] for k in PINS[:2])
            or got.get("recipient")!={k:producer[k] for k in PINS[:2]}):
        fail("actual E04 did not attach the independently authored unfamiliar Motion")
    operations={(r.get("operation"),r.get("object")) for r in native["steps"]["produce"]["result"]["dependencies"]
        if r.get("consumerRevision")==producer["revision"] and all(r.get(k)==got.get(k) for k in ("namespace","revision","lease","lease_epoch","generation"))}
    if not (any(op==motion["operation"] for op,_ in operations) and ("get",motion["object"]) in operations
            and any(op==motion["verificationOperation"] for op,_ in operations)):
        fail("actual complete temporal producer did not consume and verify the unfamiliar compatible K06 clip")
    cursor=Fraction(0)
    for phase in history["definitions"]:
        end=rational(phase["clock"]["end"])
        rows=phase.get("controlReceipts",())
        if len(rows)!=1 or end<=cursor or rational(phase["clock"]["start"])!=cursor:
            fail("actual familiar/unfamiliar source summation cannot skip a native solved interval")
        row=rows[0]
        fields=row["result"]
        if (any(row.get(k)!=motion[k] for k in ("namespace","revision","mechanism"))
                or fields.get("state")!="native-continuous-fields" or fields["source"].get("object")!=motion["object"]
                or rational(fields["clock"]["start"])!=cursor or rational(fields["clock"]["end"])!=end
                or {field["id"] for field in fields["fields"]}!=set(motion["drivers"])):
            fail("actual unfamiliar Motion is not operative across the complete generated timeline")
        budget.charge(work=64)
        cursor=end
    native_verify=construction["motionVerification"]["sources"]
    if cursor!=candidate or len(native_verify)!=1:
        fail("complete conventional timeline and native verified source must share one duration")
    receipt=native_verify[0]["receipt"]
    if (any(receipt.get(k)!=motion[k] for k in ("namespace","revision"))
            or receipt.get("mechanism")!=motion["verificationMechanism"]
            or receipt["result"].get("complete") is not True or receipt["result"].get("localCoherent") is not True):
        fail("actual K06 verifier did not re-observe its unfamiliar receiver sequence")
    return {"actualUnfamiliarMotionRevision":got["revision"]}


def observe_learned_production(native,records,binding,budget):
    before=native["receiversBefore"]
    if (set(before)!=set(native["files"]) or set(before)!=set(binding["sources"]) or before!=native["receiversAfter"]
            or any(entry.get("materialized") is not True or entry.get("authority")!="authorized-for-observation"
                   or any(entry.get(key)!=binding["sources"][role][key] for key in PINS) for role,entry in before.items())):
        fail("all actual original and candidate owners must remain immutable and exactly scoped")
    steps=native["steps"]
    audit=steps["learned-before"]["result"]
    if audit!=steps["learned-after"]["result"] or set(audit["actualLearnedPrograms"])!=set(binding["learned"]):
        fail("actual trained program and original graph weights changed during production")
    held={item["sha256"] for item in binding["sources"]["original"]["captures"].values()}
    held.update(binding["policy"].get("heldOutEvidenceRoots",[]))
    total_acquired=set()
    for model in audit["actualLearnedPrograms"].values():
        acquired=set(model["evidence"])
        acquired.update(e for weight in model["parameters"].values() for e in weight["evidence"])
        if held&acquired:
            fail("actual parameter acquisition shares original held-out evidence aliases")
        total_acquired.update(acquired)
    producer=binding["sources"]["producer"]
    observed=steps["produce"]
    result=observed["result"]
    actual_request=resolve_observed(binding["actualRequest"],steps,budget)
    if (observed["observation"].get("operation")!="nativeInvoke" or observed["observation"].get("requestDigest")!=digest(actual_request)
            or any(result.get(key)!=producer[key] for key in ("namespace","revision","mechanism"))):
        fail("qualification did not dispatch the actual ordinary signed learned producer")
    construction=exact_pointer(result,CONSTRUCTION)
    if any(construction["ownedOperations"].get(role)!=identifier for role,identifier in binding["learned"].items()):
        fail("actual owned generation used another native graph")
    output=records.get("producer-output",{})
    if (output.get("sha256") in held or output.get("sha256")!=exact_pointer(result,"/result/artifacts/0/sha256")
            or any(output.get(k)!=producer[k] for k in PINS[:2])):
        fail("actual conventional result bytes are not bound to the exact native revision")
    if binding["profile"]=="E03":
        if (not construction.get("tokens") or construction.get("surfaceProducer")!=producer["operation"]
                or construction.get("surfaceCorrection") is not None or construction.get("directOriginalDepthConstruction") is not False
                or construction.get("importedGeometry") is not None or construction.get("referenceObservations")):
            fail("actual E03 source result must be learned full-native constructive generation, not a reconstruction or existing asset")
        measured=observe_heldout_surface(native,records,binding,budget)
    else:
        if not construction.get("mechanicalPlan") or construction.get("exportFormat")!="apng":
            fail("ordinary learned E04 must retain both operative native plan and actual temporal result")
        measured=observe_heldout_motion(native,records,binding,construction,budget,total_acquired)
    return {**measured,**audit,"actualImmutableScope":{role:{k:v[k] for k in PINS} for role,v in before.items()},
            "actualLearnerRoles":sorted(audit["actualLearnedPrograms"]),
            "actualIndependentCaptureCount":len(binding["sources"]["original"]["captures"]),
            "actualTotalDistinctAcquisitionEvidence":len(total_acquired)}


def g13_frame_projection(binding,budget):
    """Stream production/reference frames while retaining only actual measured pixels."""
    from contextlib import contextmanager
    if binding["profile"]!="E04":
        return None
    phases={rational(row["time"]):row["markers"] for row in binding["policy"]["phases"]}
    def projection_for(identity,_):
        @contextmanager
        def manager():
            clock=Fraction(0)
            def consume(_,frame):
                nonlocal clock
                length=rational(frame["duration"])
                at=clock
                clock+=length
                marks=None
                if at in phases:
                    marks=[[[a.numerator,a.denominator] for a in _marker(
                           {"mediaType":"image/png","decoded":{"frames":[frame]}}, item,budget,visible=True)] for item in phases[at]]
                budget.charge(work=len(frame["rgba"])+1)
                from hashlib import sha256
                return {"duration":frame["duration"],"pixelSha256":sha256(frame["rgba"]).hexdigest(),"markers":marks}
            yield consume
        return manager() if identity=="producer-output" or identity.startswith("original-") else None
    return projection_for
