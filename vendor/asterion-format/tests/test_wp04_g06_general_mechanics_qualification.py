"""Future ordinary E04 spatial journal, moving contact, and wet footprint cohort."""
from copy import deepcopy
from fractions import Fraction
from hashlib import file_digest, sha256
import json
import os
from pathlib import Path
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.conformance import decode_images, png_schedule, rational, reserved
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.wp04_g06_swept_observation import observe_swept_triangles
from asterion.owned.wp04_g06_wet_observation import observe_wet_pixels, observe_wet_trajectory


def _swept(construction,policy,budget):
    solved=construction["mechanicalResult"]
    deployed=construction["scene"]["timeline"]
    source=deployed["coordinatePath"]
    clocks=[Fraction(0),*(rational(frame["integration"]["sourceClock"]["end"]) for frame in solved["frames"])]
    actual=[solved["initial"],*(row["state"] for row in solved["frames"])]
    assert clocks==[rational(time) for time in deployed["times"]]
    for state,rendered in zip(actual,source["states"],strict=True):
        assert state["coordinates"]==rendered["coordinates"]
    return observe_swept_triangles(solved["collisionGeometry"],source["bindings"],clocks,source["states"],source["interpolation"],policy,budget)


def _scheduled_pixels(raw,by_frame,cap,budget,*,ordinary_png=False):
    schedule=png_schedule(raw,budget)
    delays=[rational(v["duration"]) for v in schedule["frames"]]
    if ordinary_png:
        assert not delays
    else:
        assert len(delays)>=3
    def project(i,frame):
        width,height=frame["width"],frame["height"]
        rgba=frame["rgba"]
        assert len(rgba)==width*height*4
        wanted=by_frame.get(i,())
        budget.charge(work=len(rgba)+8*len(wanted))
        cells={}
        for x,y in wanted:
            assert 0<=x<width and 0<=y<height
            at=(y*width+x)*4
            cells[(x,y)]=tuple(rgba[at:at+4])
        return {"sha256":sha256(rgba).hexdigest(),"selectedPixels":cells,"extent":(width,height)}
    with decode_images(raw,budget,maximum_frames=1 if ordinary_png else cap["maximumFrames"],
                       maximum_pixels=cap["maximumPixels"],projector=project) as images:
        chosen=list(images)
    assert len(chosen)==(1 if ordinary_png else len(delays))
    return chosen,delays


def _run(library,case,spec,root,*,interrupt,permit_failure=False):
    host={**case["hostOptions"],"journal":str(root)}
    task=spec["id"]
    assert spec["continuation_protocol"]=="asterion.continuation/1"
    assert spec["entry"]["operation"].startswith("produce/spatial-render-task/")
    library.task({**host,"operation":"submit","spec":spec})
    historical={}
    interruption=None
    for attempt in range(case["limits"]["maximumStages"]):
        with library.open(case["executable"],**case["openOptions"]) as session:
            result=session.request({**host,"method":"nativeTask","operation":"run","task":task})
        row=library.task({**host,"operation":"state","task":task})
        stage=row["task"]["stage"]
        checkpoint=row["checkpoint"]
        native=checkpoint["native_state"]
        status=row["task"]["status"]
        if permit_failure and status=="failed":
            assert native["objects"]==native["outputs"]==native["artifacts"]==[]
            rec=native["mechanicalFailure"]["result"]
            geometry=rec["continuousVerification"]["geometry"]
            assert geometry["state"] in ("violating","unresolved")
            return {"terminal":status,"actualRejectedContinuous":geometry},host
        assert "incomplete" not in result and status in {"queued","completed"}, (status,result)
        if status=="completed":
            break
        assert not native["outputs"]
        if interrupt and interruption is None and native.get("completedMechanicalSteps",0)>=1:
            assert native.get("completedFrames")==0
            spatial=checkpoint["continuation"]["spatial"]
            assert spatial["frames"] and spatial["definitions"]
            if spec["request"]["nativeDynamics"].get("liquidChannel"):
                assert spatial["liquidFrontier"]["schema"]=="asterion.native-liquid-window-frontier/2"
                assert spatial["liquidFrontier"]["state"]==spatial["current"]
            library.task({**host,"operation":"pause","task":task,"reason":{"qualification":"G06-owner-mechanical-boundary"}})
            frozen=library.task({**host,"operation":"state","task":task})
            assert frozen["checkpoint"]==checkpoint
            interruption=stage
            historical[stage]=checkpoint
            library.task({**host,"operation":"resume","task":task})
    else:
        raise AssertionError("E04 whole qualified spatial task exceeded its exact finite stage grant")
    assert not interrupt or interruption is not None
    for stage,saved in historical.items():
        reopened=library.task({**host,"operation":"checkpoint","task":task,"stage":stage})
        assert reopened["checkpoint"]==saved
    assert row["task"]["stage"]>max(historical,default=-1)
    actual=next(rec["payload"] for rec in native["objects"] if rec["id"]==native["construction"])
    artifact=next(item for item in native["artifacts"] if item["filename"].endswith(".apng"))
    index={}
    raw_ids=checkpoint["artifacts"]
    assert spec["request"]["frameCount"]+1<=len(raw_ids)<=spec["request"]["frameCount"]+3
    for raw_id in raw_ids:
        info=library.task({**host,"operation":"artifactInfo","task":task,"stage":row["task"]["stage"],"artifact":raw_id})
        assert info["name"] not in index
        index[info["name"]]=raw_id
    return {"terminal":"completed","check":actual,"artifact":artifact,"stage":row["task"]["stage"],"task":task,
            "pauseBoundary":interruption,"journalNames":index},host


def _read(library,host,run,which,expected,maximum,budget,consume):
    common={**host,"task":run["task"],"artifact":run["journalNames"][which],"stage":run["stage"]}
    info=library.task({**common,"operation":"artifactInfo"})
    size=info["bytes"]
    assert type(size) is int and 0<size<=maximum
    with reserved(budget,2*size+2**20):
        data=bytearray()
        raw_hash=sha256()
        for start in range(0,size,65536):
            end=min(start+65536,size)
            part=library.task({**common,"operation":"readArtifact","start":start,"end":end})
            assert part["actual"]
            raw=bytes(part["bytes"])
            assert len(raw)==end-start
            budget.charge(work=len(raw))
            raw_hash.update(raw)
            data.extend(raw)
        assert raw_hash.hexdigest()==expected
        return consume(bytes(data))


def _compare_playback(library,case,host,run,policy,budget):
    contract=run["check"]
    cap=case["limits"]
    journal=contract["frameJournal"]
    selected={}
    for row in policy:
        try:
            matches=[mark for mark in journal[row["index"]]["sampledSurfacePointObservation"]["points"] if mark["id"]==row["probe"]]
        except (TypeError,KeyError,IndexError) as exc:
            raise AssertionError("Actual committed native render did not contain its enrolled surface probe") from exc
        assert len(matches)==1 and isinstance(matches[0]["pixel"],list)
        selected.setdefault(row["index"],set()).add(tuple(matches[0]["pixel"]))
    name=run["artifact"].get("taskArtifactName",case["specification"]["entry"]["namespace"]+"@"+
        case["specification"]["entry"]["revision"]+"/"+run["artifact"]["id"])
    decoded,delays=_read(library,host,run,name,run["artifact"]["sha256"],cap["maximumPlaybackBytes"],budget,
        lambda raw:_scheduled_pixels(raw,selected,cap,budget))
    assert len(journal)==len(decoded)
    clock=Fraction(0)
    for decoded_frame,duration,row in zip(decoded,delays,journal,strict=True):
        assert rational(row["time"])==clock and duration==rational(row["duration"]) and duration>0
        clock+=duration
        actual_png,_=_read(library,host,run,row["name"],row["sha256"],cap["maximumFrameBytes"],budget,
            lambda raw:_scheduled_pixels(raw,{},cap,budget,ordinary_png=True))
        assert (actual_png[0]["sha256"],actual_png[0]["extent"])==(decoded_frame["sha256"],decoded_frame["extent"])
    assert clock==rational(contract["mechanicalPlan"]["duration"])
    return decoded


def _free_adverse(specification,adverse):
    motion=specification["request"]["nativeDynamics"]
    # Exactly one held-out physical intervention. Do not allow an invalid
    # schema, altered mesh, authorization, or output request to fake rejection.
    assert motion.get("liquidChannel") is None
    assert not motion["constraints"] and not motion["fixed"]
    assert all(not any(step["forces"]) and step["damping"]==0 and step.get("forceRoots") is None
               and step.get("boundaryContactImpact") is None for step in motion["steps"])
    assert motion.get("initialContactImpact") is None and motion.get("viscousMetric") is None and motion.get("potentialRoot") is None
    assert motion["trajectory"]["interpolation"]=="cubic-hermite"
    assert isinstance(adverse,list) and len(adverse)==len(motion["initialCoordinates"]) and motion["initialVelocity"]!=adverse
    next_request=deepcopy(specification)
    next_request["request"]["nativeDynamics"]["initialVelocity"]=adverse
    clocks=[Fraction(0),*(rational(step["time"]) for step in motion["steps"])]
    values=motion["initialCoordinates"]
    states=[{"coordinates":[Fraction(value)+clock*Fraction(speed) for value,speed in zip(values,adverse,strict=True)],
             "velocity":adverse} for clock in clocks]
    # Inputs are ordinary finite scalars. Select a real authored exact case
    # representable without a float midpoint/trajectory perturbation.
    for state in states:
        exact=state["coordinates"]
        encoded=list(map(float,exact))
        assert [Fraction(v) for v in encoded]==exact
        state["coordinates"]=encoded
    return next_request,clocks,states


def test_g06_polynomial_swept_motion_counterexample_crosses_between_safe_keys():
    # Independently reconstructed free trajectory with the same harmless
    # endpoints. One transverse finite triangle pierces only mid-interval.
    bindings=[{"id":"transverse"},{"id":"carrier"}]
    c=lambda x:{"op":"coordinate","index":x}
    def height(base,index):
        return {"op":"add","args":[base,c(index)]}
    g={"sourceBindings":bindings,"positionUnit":"m","frame":"world",
       "vertices":[{"position":p} for p in (
        [-1,-1,c(1)],[1,-1,c(1)],[0,1,c(1)],
        [-.25,0,height(0,0)],[.25,0,height(.25,0)],[0,.25,height(-.25,0)])],
       "triangles":[{"source":{"component":"sheet","triangle":0},"vertices":[0,1,2],"thickness":0},
                    {"source":{"component":"fin","triangle":0},"vertices":[3,4,5],"thickness":0}]}
    policy={"componentPairs":[["sheet","fin"]],"contacts":[],"maximumVertices":6,"maximumTriangles":2,
            "maximumExpressions":128,"maximumPairs":16,"maximumCells":256,"maximumDepth":12}
    work=Budget(max_work=10**7,max_bytes=64<<20,max_outputs=1<<20)
    a={"coordinates":[1,0],"velocity":[.25,.25]}
    b={"coordinates":[1.25,.25],"velocity":[.25,.25]}
    report=observe_swept_triangles(g,bindings,[Fraction(0),Fraction(1)],[a,b],"cubic-hermite",policy,work)
    assert report["actualCheckedFacetIntervals"]==1
    a["velocity"][0]=-4
    b["velocity"][0]=3.75
    with pytest.raises(OwnedFault) as failure:
        observe_swept_triangles(g,bindings,[Fraction(0),Fraction(1)],[a,b],"cubic-hermite",policy,work)
    assert failure.value.code=="independent_between_key_piercing"


def test_g06_separated_source_face_cannot_collapse_between_two_nondegenerate_keys():
    bindings=[{"id":"fold"},{"id":"carrier"}]
    c=lambda index:{"op":"coordinate","index":index}
    geometry={"sourceBindings":bindings,"positionUnit":"m","frame":"world",
              "vertices":[{"position":p} for p in (
                 [0,0,c(1)],[1,0,c(1)],[0,c(0),c(1)],
                 [0,0,2],[1,0,2],[0,1,2])],
              "triangles":[{"source":{"component":"fold","triangle":0},"vertices":[0,1,2],"thickness":0},
                           {"source":{"component":"support","triangle":0},"vertices":[3,4,5],"thickness":0}]}
    policy={"componentPairs":[["fold","support"]],"contacts":[],"maximumVertices":6,"maximumTriangles":2,
            "maximumExpressions":128,"maximumPairs":16,"maximumCells":256,"maximumDepth":12}
    clocks=[Fraction(0),Fraction(1)]
    work=Budget(max_work=10**7,max_bytes=64<<20,max_outputs=1<<20)
    # Both ordinary layers move. Separation by height alone remains true
    # throughout the second case, yet the fold reverses with zero area.
    geometry["vertices"][3]["position"][2]={"op":"add","args":[2,c(1)]}
    geometry["vertices"][4]["position"][2]={"op":"add","args":[2,c(1)]}
    geometry["vertices"][5]["position"][2]={"op":"add","args":[2,c(1)]}
    old={"coordinates":[1,0]}
    safe={"coordinates":[2,1]}
    folded={"coordinates":[-1,1]}
    assert observe_swept_triangles(geometry,bindings,clocks,[old,safe],"linear",policy,work)["actualCheckedFacetIntervals"]==1
    with pytest.raises(OwnedFault) as failure:
        observe_swept_triangles(geometry,bindings,clocks,[old,folded],"linear",policy,work)
    assert failure.value.code=="independent_collapsed_swept_facet"
    assert failure.value.details["phase"]==[1,2]


@pytest.mark.parametrize("variant",["SWEEP","WET"])
def test_future_ordinary_g06_spatial_journal_mechanics_and_actual_playback(variant):
    path=os.environ.get("ASTERION_WP04_G06_"+variant+"_CASE")
    if not path:
        raise OwnedFault("unacquired_acceptance_case","Enroll the exact source-built ordinary E04 and separately calibrated G06 cohort.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    if (case.get("schema")!="asterion.wp04.g06-spatial-mechanics-cohort/1"
            or not {"product_execution","independent_evaluation"}<=grants or case.get("variant")!=variant):
        raise OwnedFault("execution_not_authorized","Actual G06 solver and recovery execution belongs to the later qualification phase.")
    assert any(Path(entry["path"]).resolve()==Path(case["executable"]).resolve() for entry in case["sourceFiles"])
    for entry in case["sourceFiles"]:
        with Path(entry["path"]).open("rb") as source:
            assert file_digest(source,"sha256").hexdigest()==entry["sha256"]
    limits=case["limits"]
    assert all(type(v) is int and 0<v<=2**31 for v in limits.values())
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-g06-wp04-") as directory:
        root=Path(directory)
        original,host=_run(library,case,case["specification"],root/"ordinary",interrupt=False)
        resumed,rehost=_run(library,case,case["specification"],root/"resumed",interrupt=True)
        assert original["stage"]==resumed["stage"] and resumed["pauseBoundary"] and original["check"]==resumed["check"]
        assert original["artifact"]["sha256"]==resumed["artifact"]["sha256"]
        pixels=case["wetPixels"] if variant=="WET" else []
        first_playback=_compare_playback(library,case,host,original,pixels,budget)
        later_playback=_compare_playback(library,case,rehost,resumed,pixels,budget)
        assert first_playback==later_playback
        if variant=="WET":
            measured=observe_wet_trajectory(resumed["check"],case["wetPolicy"],budget)
            assert measured["actualWetFrontChanges"]>=1
            assert observe_wet_pixels(resumed["check"],measured,later_playback,pixels,budget)["actualWetDryFaceTransitions"]>=1
        else:
            assert _swept(resumed["check"],case["sweptPolicy"],budget)["actualCheckedFacetIntervals"]>=1
            adverse,clock,unconstrained=_free_adverse(case["specification"],case["adverseInitialVelocity"])
            geometry=resumed["check"]["mechanicalResult"]["collisionGeometry"]
            with pytest.raises(OwnedFault) as failure:
                observe_swept_triangles(geometry,geometry["sourceBindings"],clock,unconstrained,"cubic-hermite",{**case["sweptPolicy"],"contacts":[]},budget)
            assert failure.value.code=="independent_between_key_piercing"
            negative,_=_run(library,case,adverse,root/"adverse",interrupt=False,permit_failure=True)
            if negative["terminal"]=="completed":
                # Collision-safe native solving may replace the free path with
                # an admissible contact response. It must be proved, not claimed.
                assert _swept(negative["check"],case["sweptPolicy"],budget)["actualCheckedFacetIntervals"]>=1


@pytest.mark.parametrize("variant",["SWEEP","WET","PAIRED","EDGE_BEARING","FACE_BEARING"])
def test_future_g06_mechanics_frozen_signed_release_plan_entry(variant):
    from asterion.owned.conventional_observation import observe_outputs
    from asterion.owned.contracts import NativeHandle, Offer
    from asterion.owned.experiment_authority import ExperimentCapability
    from asterion.owned.full_product_validation import ObservedProduct
    from asterion.owned.native_backend import SessionBackend
    from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession
    from asterion.owned.wp04_g06_mechanics_qualification import (
        OUTPUT, compile_g06_mechanics_qualification,g06_mechanics_measurement_input,observe_g06_mechanics,
        seal_g06_mechanics_task,validate_g06_mechanics_request,wp04_g06_projection,
    )
    from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments

    path=os.environ.get("ASTERION_WP04_G06_PLAN_"+variant+"_CASE")
    if not path:
        raise OwnedFault("unacquired_acceptance_case","Enroll ordinary E04, actual scoped host journal capabilities and signed G06 operative instruments.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    if (case.get("schema")!="asterion.wp04.g06-native-enrolled-product/1"
            or not {"product_execution","independent_evaluation"}<=grants
            or case["recipe"]["binding"]["kind"]!=variant.lower().replace("_","-")):
        raise OwnedFault("execution_not_authorized","G06 uses the actual later authorized signed procedure and original task recipe.")
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    compiled=compile_g06_mechanics_qualification(**case["recipe"])
    evaluator=case["instrumentFile"]
    producer=case["producer"]
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-g06-enrolled-") as folder, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"]}) as inspection:
        root=Path(folder)
        capabilities={}
        for identity,row in case["hostCapabilities"].items():
            bindings={**row["bindings"]}
            # Fixture configuration declares only a journal leaf, not arbitrary
            # externally writable paths. Same signed controller IDs resolve to
            # distinct disposable journals selected by the admitted host.
            journal=bindings["/journal"]
            assert isinstance(journal,str) and Path(journal).name==journal and journal not in ("",".","..")
            bindings["/journal"]=str(root/journal)
            capabilities[identity]=ExperimentCapability(row["method"],row["operation"],bindings,row["maximum_calls"])
        file=ExperimentFile(Path(producer["path"]),producer["namespace"],producer["revision"],"E04",producer["options"],
            writable_root=root,operation_capabilities=capabilities)
        backend=SessionBackend(inspection,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
        offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
                             "effects":frozenset(row.get("effects",()))}) for row in evaluator["offers"])
        handle=NativeHandle(**evaluator["profileHandle"])
        context=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},handles=(handle,),offers=offers,grants=grants,budget=budget)
        instruments=bind_wp04_instruments(compiled,context,handle,path=evaluator["path"],trust=evaluator["openOptions"],
            candidates={(file.namespace,file.revision)},budget=budget,read_bytes=evaluator["independentReadBytes"])
        row,task=seal_g06_mechanics_task(compiled,**case["allocation"],instruments=instruments,budget=budget)
        request=task["request"]
        protected=validate_g06_mechanics_request(request,row,task["truth"])
        capture=root/"conventional"
        capture.mkdir()
        roles={"producer":file}
        if variant=="PAIRED":
            source=case["pairedOriginal"]
            frozen_original=protected["pairedPlayback"]["original"]
            assert len({source["namespace"],evaluator["namespace"],producer["namespace"]})==3
            assert (source["namespace"],source["revision"])==(frozen_original["namespace"],frozen_original["revision"])
            assert "original" in request["experiments"]["candidate"]["immutableReceivers"]
            assert not any(value["revision"]==source["revision"] for value in producer["options"].get("dependencies",[]))
            roles["original"]=ExperimentFile(Path(source["path"]),source["namespace"],source["revision"],source["profile"],
                {**source["options"],"edit":False})
        with NativeExperimentSession(library,roles,primary="producer",grant=ExperimentGrant(**case["experimentGrant"]),
                                     budget=budget,phase_grants=grants,capture_root=capture) as runner:
            with runner.run(request["experiments"]["candidate"]) as native, observe_outputs(native,request["outputObservations"]["candidate"],
                    budget,scratch_root=root,frame_projection=wp04_g06_projection(protected,budget)) as conventional:
                measured=observe_g06_mechanics(native.native_state,conventional.records,protected,budget,outcome=native)
                if variant=="PAIRED":
                    assert row["observables"]==["playback"] and measured["actualPairedFrames"]>=2
                    assert measured["actualOffKeyPoses"]>=1 and measured["actualHeldOutOriginalCount"]>=2
                product=ObservedProduct(native.profile,native.native_state,native.outputs,native.receipts,{OUTPUT:measured})
                scoped,observed=g06_mechanics_measurement_input(task,row,product)
                for metric in row["instruments"].values():
                    outcome=instruments[metric["identity"]].measure(scoped,None,observed,budget)
                    assert outcome["verdict"]=="true" and outcome["receipt"]
                if variant in ("EDGE_BEARING","FACE_BEARING"):
                    face=variant=="FACE_BEARING"
                    intervals=measured["actualIndependentFaceIntervals" if face else "actualIndependentEdgeIntervals"]
                    assert intervals>=2
                    assert measured["actualCoupledLoadRows"]>=(3 if face else 2)*intervals
                    # Alter the two native reaction pins without changing
                    # the original force schedule or independently decoded
                    # actual retained APNG bytes.
                    forged=deepcopy(native.native_state)
                    result=forged["steps"]["ordinary-mechanics"]["result"]["result"]
                    construction=next(x["payload"] for x in result["objects"] if x["id"]==result["construction"])
                    mechanical=construction["mechanicalResult"]
                    force=mechanical["frames"][0]["continuousVerification"]["continuousManifoldForceBalance"]
                    force["intervals"][0]["actualFiniteLoadSupport"][0]["normalLoadNewtons"]=[0.,0.]
                    with pytest.raises(OwnedFault,match="independently recovered contact load"):
                        observe_g06_mechanics(forged,conventional.records,protected,budget,outcome=native)
                    forged=deepcopy(native.native_state)
                    result=forged["steps"]["ordinary-mechanics"]["result"]["result"]
                    construction=next(x["payload"] for x in result["objects"] if x["id"]==result["construction"])
                    geometry=construction["mechanicalResult"]["collisionGeometry"]
                    scope=protected["mechanics"]
                    body=scope["body"]
                    triangle=next(row for row in geometry["triangles"] if row["source"]==body)
                    corner=0 if face else next(iter(set(range(3))-{lane["corner"] for lane in scope["lanes"]}))
                    position=geometry["vertices"][triangle["vertices"][corner]]["position"]
                    for axis,value in enumerate(scope["normal"]):
                        direction=float(rational(value)) if isinstance(value,(dict,list)) else value
                        if direction:
                            position[axis]={"op":"sub","args":[position[axis],1024*direction]}
                    with pytest.raises(OwnedFault,match="leaves or crosses" if face else "positive whole-interval finite clearance"):
                        observe_g06_mechanics(forged,conventional.records,protected,budget,outcome=native)


def test_future_actual_paired_spatial_rigid_glb_and_apng_preserve_calibrated_movement_and_lens():
    from asterion.owned.wp04_paired_spatial_playback import observe_paired_spatial
    path=os.environ.get("ASTERION_WP04_G06_SPATIAL_RIGID_PAIRED_PLAYBACK_CASE")
    if not path:
        raise OwnedFault("unacquired_acceptance_case","Enroll a signed E04 spatial-rigid journal and independent moving-camera/material originals")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.spatial-rigid-glb-apng-original-cohort/1"
    assert {"product_execution","independent_evaluation"}<=set(case["phaseGrants"])
    assert any(Path(entry["path"]).resolve()==Path(case["executable"]).resolve() for entry in case["sourceFiles"])
    for entry in case["sourceFiles"]:
        with Path(entry["path"]).open("rb") as source:
            assert file_digest(source,"sha256").hexdigest()==entry["sha256"]
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    evaluator=case["independentEvaluator"]
    entry=case["specification"]["entry"]
    assert evaluator["namespace"]!=entry["namespace"]
    with library.open(evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"],"edit":False}) as owner:
        evidence=owner.request({"method":"nativeQuery","operation":"get","kind":"objects","id":case["truthObject"],"pointer":"/payload"})
        assert evidence["complete"] and evidence["revision"]==evaluator["revision"] and evidence["namespace"]==evaluator["namespace"]
        record,=evidence["records"]
        truth=record["value"]
        assert truth["producerNamespace"]==entry["namespace"] and truth["producerRevision"]==entry["revision"]
        assert truth["independentPartition"]=="protected-independent"
        assert len(set(truth["originalMediaSha256"]))>=2 and not (set(truth["originalMediaSha256"])&set(truth["constructionMediaSha256"]))
        originals={row["sha256"]:row for row in truth["originalCaptures"]}
        assert set(originals)==set(truth["originalMediaSha256"]) and len(originals)==len(truth["originalCaptures"])
        sampled={}
        for row in truth["samples"]:
            if row.get("frame") is not None:
                sampled.setdefault(row["originalSha256"],set()).add(tuple(row["originalPixel"]))
        assert set(sampled)==set(originals)
        actual_originals={}
        for digest,original in originals.items():
            source=owner.request({"method":"nativeQuery","operation":"get","kind":"objects","id":original["object"],"pointer":"/payload"})
            actual,=source["records"]
            assert source["complete"] and source["revision"]==evaluator["revision"]
            scope=actual["value"]["captureAuthority"]
            assert scope["partition"]=="heldout" and scope["mediaSha256"]==digest and scope["calibration"] and scope["sourceWork"]
            assert actual["value"]["resource"]==original["resource"] and scope["evidenceRoot"]==original["evidenceRoot"]
            pin={"resource":original["resource"],"revision":evaluator["revision"]}
            info=owner.resource_info(pin["resource"],pin["revision"],handle=pin)
            assert 0<info["size"]<=case["limits"]["maximumFrameBytes"] and info["sha256"]==digest
            with reserved(budget,2*info["size"]+65536):
                body=bytearray()
                for block in owner.stream(pin["resource"],pin["revision"],0,info["size"],handle=pin):
                    assert len(body)+len(block)<=info["size"]
                    budget.charge(work=len(block))
                    body.extend(block)
                assert len(body)==info["size"] and sha256(body).hexdigest()==digest
                decoded,_=_scheduled_pixels(bytes(body),{0:sampled[digest]},case["limits"],budget,ordinary_png=True)
                actual_originals[digest]=decoded[0]["selectedPixels"]
        for row in truth["samples"]:
            if row.get("frame") is not None:
                assert tuple(row["calibratedRgba"])==actual_originals[row["originalSha256"]][tuple(row["originalPixel"])]
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-g06-paired-glb-") as directory:
        run,host=_run(library,case,case["specification"],Path(directory)/"resume",interrupt=True)
        assert run["pauseBoundary"] is not None
        retained=run["check"]
        assert retained["empiricalAcceptance"]=="pending"
        alternate=retained["alternateExportStatus"]["glb"]
        assert alternate["state"]=="available"
        probe_rows=[{"index":row["frame"],"probe":row["probe"]} for row in truth["samples"] if row.get("frame") is not None]
        frames=_compare_playback(library,case,host,run,probe_rows,budget)
        artifact=alternate["pin"]
        actual=_read(library,host,run,artifact["name"],artifact["sha256"],case["limits"]["maximumGlbBytes"],budget,
            lambda binary:observe_paired_spatial(binary,retained,frames,truth,budget))
        assert actual["actualPairedFrames"]>=2 and actual["actualOffKeyPoses"]>0
