"""Future D19 exact signed normal E04 replacement qualification."""
from copy import deepcopy
import json
import os
from pathlib import Path
import shutil
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.checkpoint19_wp04_scenarios import observe_worked_scenario, validate_worked_request
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments
from asterion.owned.contracts import Budget, NativeHandle, Offer, OwnedFault
from asterion.owned.full_product_validation import ObservedProduct
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession, exact_pointer
from asterion.owned.wp04_d19_qualification import (
    ANGLE_PAIRS,ANGLE_REJECTION,ATTACHMENTS,EQUATIONS,METRICS,OUTPUT,RAW_STAGES,
    build_d19_request,d19_measurement_input,require_signed_fidelity,seal_d19_task,
)


def _recipe():
    source_ids={"motion":"b54231ac-5e08-4ce4-9632-0284b56784b5","unfamiliar":"cc526eb6-3211-4d34-a1cf-e8ffda40cbfe",
                "animation":"e870fcb5-b0a2-4bfc-a5c4-afc9cbcec924","predecessor":"e870fcb5-b0a2-4bfc-a5c4-afc9cbcec924"}
    sources={role:{"namespace":owner,"revision":str(index+1)*64,"signedManifestChunk":"a"*64,"closureDigest":"b"*64}
             for index,(role,owner) in enumerate(source_ids.items())}
    for clip in ("motion","unfamiliar"):
        sources[clip].update(object=sources[clip]["namespace"]+":e0f55c56-e299-4db4-b0cc-a53a5119960a",
                             operation="motion.mechanical-fields",lease=clip+"-owner-exact")
    attachments={stage:{"method":"clipAttach","namespace":sources[RAW_STAGES[stage][1]]["namespace"],
                        "revision":sources[RAW_STAGES[stage][1]]["revision"],"manifestChunk":"a"*64,
                        "policy":{"activeLease":sources[RAW_STAGES[stage][1]]["lease"]}} for stage in ATTACHMENTS}
    known={"phase":[1,8],"time":[1,4],"role":"hinge","driver":"hinge/flap","axis":[0,0,1],"point":[.4,0,0],
           "translation":[0,0,0],"angleLimitRadians":.5}
    novel=deepcopy(known)
    novel.update(phase=[1,4],time=[1,2],driver="independent/hinge")
    return dict(sources=sources,attachments=attachments,operation="animation.d19-hinge-transform/ordinary",known=known,
                unfamiliar=novel,reference={"maximumPositionError":1e-8,"maximumVelocityError":1e-7,
                "unfamiliar":{"phase":[1,4],"position":[.397,.03,0],"velocity":[-.01,.04,0],"role":"hinge"}},
                adverse_role="outside-retained-hinge-contract",adverse_error="E_PREDICATE",
                equation_tolerances={"retargeted_tip_metres":1e-8,"retargeted_tip_velocity_metres_per_second":1e-7},
                export_policy={},max_input_bytes=1<<20)


def test_d19_exact_stable_export_actual_clips_and_same_adverse_native_path_are_bound():
    args=_recipe()
    compiled=build_d19_request(**args)
    assert {descriptor["specification"]["metric"] for descriptor in compiled["independent_measurements"]}==set(METRICS.values())|set(EQUATIONS)
    for row in compiled["independent_measurements"]:
        spec=row["specification"]
        branch=exact_pointer(compiled["truth"],spec["truth"])
        for check in spec.get("checks",()):
            if "truth" in check:
                assert exact_pointer(branch,check["truth"]) is not None
    request=compiled["request"]
    assert validate_worked_request(request,{"profile":"E04","fixtures":["D19"]})["fixture"]=="D19"
    candidate=request["experiments"]["candidate"]
    assert set(candidate["immutableReceivers"])==set(args["sources"])|{"historical-reopen"}
    actual={row["id"]:row for row in candidate["steps"]}
    assert actual["d19-signed-replacement"]["operation"]==args["operation"]
    assert actual["d19-attach-unfamiliar"]["file"]=="animation"
    assert actual["d19-signed-replacement"]["historicalRole"]=="historical-reopen"
    assert actual["history"]["file"]==actual["d19-attach-history"]["file"]=="historical-reopen"
    assert actual["history"]["request"]["inputs"]["motion"]["lease"]["observedStep"]=="d19-attach-history"
    assert actual["unfamiliar"]["request"]["inputs"]["motion"]["object"]["observedStep"]=="other-clip"
    assert actual["adverse"]["request"]["inputs"]["role"]!=actual["after"]["request"]["inputs"]["role"]
    assert actual["adverse"]["request"]["operation"]==actual["after"]["request"]["operation"]
    changed=_recipe()
    changed["attachments"]["after"]["policy"]["activeLease"]="unedited-lease-not-admitted"
    with pytest.raises(OwnedFault,match="actual.*authorization cannot change|owner-issued motion authorization cannot change"):
        build_d19_request(**changed)


def test_d19_historical_session_is_not_a_second_predecessor_copy(tmp_path):
    from types import SimpleNamespace
    from asterion.owned.wp04_d19_signed_replacement import require_historical_host
    active,previous=tmp_path/"active",tmp_path/"predecessor"
    active.touch()
    previous.touch()
    paths={"animation":active,"predecessor":previous,"historical-reopen":active}
    revisions={"animation":"new","predecessor":"old","historical-reopen":"old"}
    files={role:SimpleNamespace(namespace="e04",profile="E04") for role in paths}
    require_historical_host(paths,revisions,files,"historical-reopen")
    with pytest.raises(OwnedFault,match="active physical file"):
        require_historical_host({**paths,"historical-reopen":previous},revisions,files,"historical-reopen")
    with pytest.raises(OwnedFault,match="old-revision session"):
        require_historical_host(paths,{**revisions,"historical-reopen":"new"},files,"historical-reopen")


def test_d19_angle_certificate_and_native_rejection_are_bound_to_both_signed_editions():
    from fractions import Fraction
    from asterion.owned.conformance import rational

    compiled=build_d19_request(**_recipe())
    task=compiled["request"]
    trial=task["experiments"]["candidate"]
    roster={row["id"]:row for row in trial["steps"]}
    certificate=compiled["truth"]["wp04D19Enrollment"]["angleCertificate"]
    lower,upper=(rational(certificate[edge]) for edge in ("lower","upper"))
    assert Fraction.from_float(certificate["outside"])<lower<upper<Fraction.from_float(certificate["within"])
    assert lower**2<Fraction(1,200)<upper**2
    for identity,(base,kind) in ANGLE_PAIRS.items():
        row=roster[identity]
        expected=deepcopy(roster[base]["request"])
        expected["inputs"]["angleLimitRadians"]=certificate[kind]
        assert row["file"]==roster[base]["file"] and row["request"]==expected
        assert row.get("expectedError")== (ANGLE_REJECTION if kind=="outside" else None)
        assert list(roster).index(base)<list(roster).index(identity)<list(roster).index("history")
    spec=next(row["specification"] for row in compiled["independent_measurements"]
              if row["specification"]["metric"]==METRICS["effects"])
    assert {"/actualAngleCertificate","/actualNearLimitAccepted","/actualOutOfRangeRejected","/angleCasesPreservePredecessor"} <= {
        row["actual"] for row in spec["checks"]}
    mutated=deepcopy(task)
    mutated["wp04Scenario"]["stages"]["angle-after-outside"][0]["request"]["inputs"]["driver"]="substitute-driver"
    with pytest.raises(OwnedFault,match="change only"):
        validate_worked_request(mutated,{"profile":"E04","fixtures":["D19"]})


def test_d19_gate_fails_closed_without_both_native_protected_decisions():
    from asterion.owned.d19_protected_gate_join import require_frozen_cutovers, require_join
    args=_recipe()
    partial=build_d19_request(**args)
    with pytest.raises(OwnedFault,match="both separately signed"):
        require_frozen_cutovers(partial["truth"])
    evaluator={"namespace":"0a000000-1100-4000-8000-000000000005","revision":"9"*64}
    old=args["sources"]["predecessor"]
    declaration={"retainedRole":"owner-selected-legacy-frame","forks":{mode:{
        "candidate":{**old,"revision":revision*64,"signedManifestChunk":revision*64},
        "allocation":"signed-d19-"+mode,"reviewDigest":review*64,"evaluator":evaluator}
        for mode,revision,review in (("role","5","7"),("fidelity","6","8"))}}
    compiled=build_d19_request(**args,protected_cutovers=declaration)
    scope=require_frozen_cutovers(compiled["truth"])
    assert scope["predecessor"]==old
    effects=next(row["specification"] for row in compiled["independent_measurements"]
                 if row["specification"]["metric"]==METRICS["effects"])
    assert {"/protectedCutover/forks/"+mode+"/reviewDigest" for mode in ("role","fidelity")} <= {
        row["actual"] for row in effects["checks"]}
    with pytest.raises(OwnedFault,match="both actually reopened"):
        require_join(scope,{"predecessorActuallyServesRemovedRole":True,"published":False})
    amended=deepcopy(declaration)
    amended["forks"]["fidelity"]=deepcopy(amended["forks"]["role"])
    with pytest.raises(OwnedFault,match="cannot share"):
        build_d19_request(**args,protected_cutovers=amended)


def test_d19_independent_limit_can_never_exceed_actual_signed_contract():
    zero={"numerator":0,"denominator":1}
    fidelity={name:{"lower":zero,"upper":{"numerator":1,"denominator":denominator}}
              for name,denominator in (("position_error_m",10**8),("velocity_error_m_per_s",10**7))}
    contracts={role:{"fidelity":deepcopy(fidelity)} for role in ("active","predecessor","history")}
    enrollment=build_d19_request(**_recipe())["truth"]["wp04D19Enrollment"]
    observed={"positionError":1e-9,"velocityError":2e-8,"maximumActualIndependentPositionErrorMetres":8e-9,
              "maximumActualIndependentVelocityErrorMetresPerSecond":5e-8}
    assert require_signed_fidelity(contracts,enrollment,observed)==fidelity
    changed=deepcopy(enrollment)
    changed["equationTolerances"]["retargeted_tip_metres"]=2e-8
    with pytest.raises(OwnedFault,match="exceeds the signed"):
        require_signed_fidelity(contracts,changed,observed)
    actual=deepcopy(observed)
    actual["maximumActualIndependentVelocityErrorMetresPerSecond"]=1.1e-7
    with pytest.raises(OwnedFault,match="exceeds the signed"):
        require_signed_fidelity(contracts,enrollment,actual)


def test_actual_d19_signed_normal_replacement_and_native_independent_instruments():
    envelope=os.environ.get("ASTERION_WP04_D19_NATIVE_QUALIFICATION_CASE")
    if not envelope:
        raise OwnedFault("unacquired_acceptance_case","Freeze the independent held-out original/flap K06, signed complete E04 revisions and actual native evaluators for D19.")
    case=json.loads(Path(envelope).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    if (case.get("schema")!="asterion.wp04.d19-native-qualification/1" or not
            {"product_execution","independent_evaluation"}<=grants):
        raise OwnedFault("execution_not_authorized","Actual D19 native verification belongs to the later authorized qualification phase.")
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    compiled=build_d19_request(**case["recipe"])
    from asterion.owned.d19_protected_gate_join import ProtectedFork, observe_join, require_frozen_cutovers
    from asterion.owned.native_evaluation import NativeEvolutionAuthority
    protected=require_frozen_cutovers(compiled["truth"])
    evaluator=case["instrumentFile"]
    original=case["files"]
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-d19-") as directory, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"]}) as inspection:
        root=Path(directory)
        files={}
        for role,profile in (("motion","K06"),("unfamiliar","K06"),("predecessor","E04"),("animation","E04")):
            file=original[role]
            source=Path(file["path"])
            opts=deepcopy(file["options"])
            disposable=profile=="E04"
            if disposable:
                source=root/(role+".asterion")
                shutil.copyfile(file["path"],source)
                opts["edit"]=True
                opts["dependencies"]=[{"path":original[clip]["path"],"revision":original[clip]["revision"]}
                                      for clip in ("motion","unfamiliar")]
            files[role]=ExperimentFile(source,file["namespace"],file["revision"],profile,opts,writable_root=root if disposable else None,
                allowed_effects=frozenset({"clipAttach"}) if disposable else frozenset())
        active=files["animation"]
        from dataclasses import replace
        files["historical-reopen"]=replace(active,revision=files["predecessor"].revision,
            options={**active.options,"revision":files["predecessor"].revision})
        backend=SessionBackend(inspection,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
        offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
                             "effects":frozenset(row.get("effects",()))}) for row in evaluator["offers"])
        handle=NativeHandle(**evaluator["profileHandle"])
        context=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},
                                handles=(handle,),offers=offers,grants=grants,budget=budget)
        instruments=bind_wp04_instruments(compiled,context,handle,path=evaluator["path"],trust=evaluator["openOptions"],
            candidates={(file.namespace,file.revision) for file in files.values()},budget=budget,read_bytes=evaluator["independentReadBytes"])
        row,task=seal_d19_task(compiled,**case["allocation"],instruments=instruments,budget=budget)
        assert validate_worked_request(task["request"],row)["fixture"]=="D19"
        with NativeExperimentSession(library,files,primary="animation",grant=ExperimentGrant(**case["experimentGrant"]),
                                      budget=budget,phase_grants=grants) as runner:
            with runner.run(task["request"]["experiments"]["candidate"]) as executed:
                report=observe_worked_scenario("D19",executed.native_state,{},budget,truth=task["truth"])
                protected_hosts={}
                for mode,host in case["protectedCutoverHosts"].items():
                    def allocated(name,profile):
                        pin=host[name]
                        return ExperimentFile(Path(pin["path"]),pin["namespace"],pin["revision"],profile,pin["options"],
                            writable_root=Path(host["privateRoot"]) if profile=="E04" else None,
                            allowed_effects=frozenset({"clipAttach"}) if profile=="E04" else frozenset())
                    protected_hosts[mode]=ProtectedFork(NativeEvolutionAuthority(library,host["authority"]),
                        allocated("predecessor","E04"),allocated("candidate","E04"),allocated("motion","K06"),
                        host["attachment"],ExperimentGrant(**host["grant"]))
                report["protectedCutover"]=observe_join(protected_hosts,protected,report,budget,grants)
                product=ObservedProduct(executed.profile,executed.native_state,executed.outputs,executed.receipts,{OUTPUT:report})
                actual_task,actual_product=d19_measurement_input(task,row,product)
                for key in row["instruments"]:
                    metric=row["instruments"][key]["identity"]
                    actual=instruments[metric].measure(actual_task,None,actual_product,budget)
                    assert actual["verdict"]=="true" and actual["receipt"]
