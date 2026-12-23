"""Ordinary D19 role-loss candidate, independent denial and predecessor service.

A later host must separately authorize disposable staging, product execution
and protected evaluation. Nothing runs at import, and this route never calls
nativePublishCandidate or promotes a head. The existing native Evolution
authority owns the eligibility decision and its durable signed record.
"""
from copy import deepcopy
from fractions import Fraction
from dataclasses import replace
from hashlib import sha256
import os
from pathlib import Path
import re
import time

from ..store import Fault
from .contracts import OwnedFault, digest
from .conformance import NativeIndependentInstrument, rational
from .d19_numerical_certificate import certified_error, fixed_law, fixed_transform
from .full_product_validation import ObservedProduct
from .independent_package import IndependentPackageReader, Limits
from .native_evaluation import NativeEvolutionAuthority, observed_fingerprint, save_evaluation_record
from .native_experiments import ExperimentFile, NativeExperimentSession, resolve_observed
from .wp03_visual_trials import eq, exact_measure, ref, step
from .wp04_d19_producer import OPERATION, ROLE_REJECTION, d19_publication_request
from .wp04_d19_signed_replacement import _signed_export, observe_signed_replacement, valid_export
from .wp04_instrument_enrollment import seal_verified_wp04_request
from .wp04_replacement_observation import vector


SCHEMA="asterion.wp04.d19-rejected-activation/1"
METRIC="D19/protected-role-frame-compatibility"
FIDELITY_METRIC="D19/protected-numerical-fidelity-compatibility"
OUTPUT="d19-protected-role-observation"
REQUIRED_PHASES=frozenset({"disposable_candidate_staging","product_execution","independent_evaluation"})
SHA=re.compile(r"[0-9a-f]{64}")


def fail(message):
    raise OwnedFault("incomplete_d19_rejected_activation",message)


def _sha(value):
    return isinstance(value,str) and SHA.fullmatch(value) is not None


def role_evaluator(*,export_policy,max_input_bytes,maximum_elements,mode="role"):
    if mode not in {"role","fidelity"}:
        fail("D19 protected cutover must select its independently frozen role or numerical obligation")
    metric,check=(METRIC,"/candidateServedRetainedRole") if mode=="role" else (FIDELITY_METRIC,"/candidateWithinSignedFidelity")
    # This is deliberately the drop-in requirement, not a check that favors
    # the test's expected negative result. A denied capability is false.
    return {"schema":SCHEMA,"independent_measurements":[exact_measure(metric,
        "/conventional/"+OUTPUT,[eq(check,True)],
        export_policy=export_policy,max_input_bytes=max_input_bytes,maximum_elements=maximum_elements)]}


def _scope(role,motion,attachment):
    if (not isinstance(role,str) or not re.fullmatch(r"[A-Za-z0-9._:/-]{1,120}",role) or role=="hinge"
            or not isinstance(motion,dict) or set(motion)!={"namespace","revision","signedManifestChunk","closureDigest","lease","object","operation","driver"}
            or not all(isinstance(motion.get(key),str) and motion[key] for key in motion)
            or not all(_sha(motion[key]) for key in ("revision","signedManifestChunk","closureDigest"))
            or not valid_export(motion["operation"]) or not motion["object"].startswith(motion["namespace"]+":")):
        fail("D19 needs an independently enrolled real legacy role frame and unchanged exact K06 flap authority")
    if (not isinstance(attachment,dict) or set(attachment)!={"method","namespace","revision","manifestChunk","policy"}
            or attachment["method"]!="clipAttach"
            or any(attachment[key]!=motion[key] for key in ("namespace","revision"))
            or attachment["manifestChunk"]!=motion["signedManifestChunk"]
            or not isinstance(attachment["policy"],dict) or attachment["policy"].get("activeLease")!=motion["lease"]):
        fail("D19 may only attach the original owner's exact existing K06 lease")


def _role_call(identity,arm,role,motion,attached):
    source={"operation":motion["operation"],"object":ref("clip","/records/0/id")}
    source.update({key:ref(attached,"/"+key) for key in ("namespace","revision","lease","lease_epoch","generation")})
    return step(identity,arm,"nativeInvoke",operation=OPERATION,inputs={
        "motion":source,"driver":motion["driver"],"time":{"numerator":1,"denominator":4},
        "phase":{"numerator":1,"denominator":8},"axis":[0,0,1],"point":[.4,0,0],"translation":[0,0,0],
        "angleLimitRadians":.5,"role":role})


def _recipe(role,motion,attachment,*,paired,mode="role"):
    arms=("predecessor","rejected") if paired else ("predecessor",)
    result=[step("clip","motion","nativeQuery",operation="get",kind="objects",id=motion["object"],limit=1)]
    for arm in arms:
        attached="attach-"+arm
        result.append({"id":attached,"file":arm,"request":deepcopy(attachment)})
        if arm=="predecessor":
            result.append(_role_call("old-role",arm,role,motion,attached))
        else:
            result.append(_role_call("candidate-control",arm,"hinge",motion,attached))
            comparison=_role_call("candidate-protected-role",arm,role,motion,attached)
            if mode=="role":
                comparison["expectedError"]="E_PREDICATE"
            result.append(comparison)
    return {"schema":"asterion.native-experiment/1","immutableReceivers":[*arms,"motion"],"steps":result}


def _active(file,read_cap,budget):
    kwargs={"trusted_keys":file.options["trustedKeys"],"revoked_keys":file.options.get("revokedKeys",()),
            "minimum_epoch":file.options.get("minimumEpochs",{})}
    with file.path.open("rb") as source, IndependentPackageReader(source,budget,limits=Limits(read_bytes=read_cap,
                closure_bytes=read_cap),**kwargs) as package:
        # No revision override: physical current must still serve the old role.
        actual=_signed_export(package,OPERATION,budget)
    if (actual["namespace"],actual["revision"])!=(file.namespace,file.revision):
        fail("D19 predecessor revision is no longer the unchanged physical operational head")
    return actual


def _file_pin(path,maximum,budget):
    total=0
    fingerprint=sha256()
    with path.open("rb") as stream:
        before=os.fstat(stream.fileno())
        if before.st_size<=0 or before.st_size>maximum:
            fail("D19 exact staged package exceeds its independently authorized read allocation")
        while block:=stream.read(65536):
            total+=len(block)
            budget.charge(work=len(block))
            if total>maximum:
                fail("D19 staged package expanded beyond the independent read allocation")
            fingerprint.update(block)
        after=os.fstat(stream.fileno())
        if ((before.st_dev,before.st_ino,before.st_size,before.st_mtime_ns,before.st_ctime_ns)!=
                (after.st_dev,after.st_ino,after.st_size,after.st_mtime_ns,after.st_ctime_ns)
                or not os.path.samestat(before,path.stat()) or total!=before.st_size):
            fail("D19 staged package changed during independent reopening")
    return fingerprint.hexdigest(),total


def _success(native,recipe,identity,arm,role,volume,motion,budget,*,require_fidelity=True):
    steps=native["steps"]
    resolved=resolve_observed(next(row["request"] for row in recipe["steps"] if row["id"]==identity),steps,budget)
    row=steps[identity]
    envelope,observed=row["result"],row["observation"]
    result,receipt=envelope.get("result"),envelope.get("receipt")
    attached=steps["attach-"+arm]["result"]
    source={key:motion[key] for key in ("namespace","revision","object","lease")}
    if (observed.get("actualNativeDispatch") is not True or observed.get("nativeRequestMethod")!="nativeInvoke"
            or observed.get("nativeOperation")!=OPERATION or observed.get("requestDigest")!=digest(resolved)
            or any(envelope.get(key)!=volume[key] for key in ("namespace","revision","mechanism"))
            or not isinstance(receipt,dict) or observed.get("nativeReceipt")!=receipt
            or type(receipt.get("fuel")) is not int or receipt["fuel"]<=0
            or not isinstance(result,dict) or result.get("role")!=role or result.get("source")!=source
            or result.get("phase")!={"numerator":1,"denominator":8}
            or attached.get("attached") is not True or attached.get("receiverUnchanged") is not True
            or attached.get("recipient")!={key:volume[key] for key in ("namespace","revision")}
            or attached.get("lease")!=motion["lease"]):
        fail("D19 expected the actual signed ordinary old-role (or healthy candidate control) dispatch")
    dependencies=[entry for entry in envelope.get("dependencies",()) if isinstance(entry,dict)
                 and entry.get("caller")==volume["namespace"] and entry.get("consumerRevision")==volume["revision"]
                 and entry.get("operation")==motion["operation"] and entry.get("leaseOperation")=="invoke"
                 and all(entry.get(key)==value for key,value in source.items())
                 and all(entry.get(key)==attached.get(key) for key in ("lease_epoch","generation"))]
    if len(dependencies)!=1:
        fail("D19 old-role service must consume the live exact K06 sample mechanism under its unchanged signed lease")
    if require_fidelity:
        signed=volume["fidelity"]
        pos_limit=float(rational(signed["position_error_m"]["upper"]))
        vel_limit=float(rational(signed["velocity_error_m_per_s"]["upper"]))
        position,velocity=fixed_transform((.4,0,0),fixed_law(budget),budget)
        certified_error(vector(result["position"]),position,pos_limit,budget)
        certified_error(vector(result["velocity"]),velocity,vel_limit,budget)
    return result


def _preserved(native,motion):
    scope=native["receiversBefore"]["motion"]
    if (native.get("receiverUnchanged") is not True or native["receiversBefore"]!=native["receiversAfter"]
            or scope.get("authority")!="authorized-for-observation" or scope.get("materialized") is not True
            or any(scope.get(key)!=motion[key] for key in ("namespace","revision","signedManifestChunk","closureDigest"))):
        fail("D19 rejection and old-role service must leave the exact original signed Motion closure unchanged")


def _incompatible(native,recipe,role,volume,budget):
    row=native["steps"]["candidate-protected-role"]
    request=resolve_observed(recipe["steps"][-1]["request"],native["steps"],budget)
    observed,result=row["observation"],row["result"]
    control=resolve_observed(recipe["steps"][-2]["request"],native["steps"],budget)
    if (request!={**control,"inputs":{**control["inputs"],"role":role}}
            or request["operation"]!=OPERATION or request["inputs"]["role"]!=role
            or observed.get("actualNativeDispatch") is not True or observed.get("nativeRequestMethod")!="nativeInvoke"
            or observed.get("requestDigest")!=digest(request) or observed.get("sourceNamespace")!=volume["namespace"]
            or observed.get("sourceRevision")!=volume["revision"] or observed.get("actualCode")!="E_PREDICATE"
            or observed.get("expectedFailureObserved") is not True or result.get("actualError")!="E_PREDICATE"
            or result.get("message")!="E_PREDICATE: "+ROLE_REJECTION):
        fail("D19 requires a real typed native role rejection, not a permission/resource failure or a fixture label")
    return {"code":"E_PREDICATE","marker":ROLE_REJECTION,"requestDigest":observed["requestDigest"]}


def _numerical_incompatibility(actual,signed,budget):
    """Prove signed fidelity failure using a lower bound, not an inconclusive upper bound."""
    position,_=fixed_transform((.4,0,0),fixed_law(budget),budget)
    def minimum_difference(axis,interval):
        scalar=Fraction.from_float(axis)
        return max(Fraction(0),interval[0]-scalar,scalar-interval[1])
    observed=vector(actual.get("position"))
    lower_sq=sum(minimum_difference(axis,interval)**2 for axis,interval in zip(observed,position,strict=True))
    ceiling=rational(signed["position_error_m"]["upper"])
    if lower_sq<=ceiling**2:
        fail("D19 observed candidate did not conclusively exceed its signed positional fidelity")
    # Retain exact squared-metre evidence, not a rounded claim of harm.
    return {"kind":"certified-position-outside-signed-fidelity","minimumSquaredPositionError":{
                "numerator":str(lower_sq.numerator),"denominator":str(lower_sq.denominator)},
            "signedPositionTolerance":deepcopy(signed["position_error_m"]["upper"]),"actualPosition":list(observed)}


def run_d19_rejected_activation(library,*,predecessor,motion_file,authoring,staging_path,role,motion,attachment,
                                release,authority,metric,metric_recipe,task,journal,grant,budget,phase_grants,mode="role"):
    """Stage a genuine authored role-loss revision, independently reject it and re-serve the role."""
    if not REQUIRED_PHASES<=set(phase_grants) or not isinstance(authority,NativeEvolutionAuthority) or authority.library is not library:
        fail("D19 needs separately authorized disposable staging, ordinary execution and protected evaluation")
    _scope(role,motion,attachment)
    if mode not in {"role","fidelity"}:
        fail("D19 needs one independently selected actual incompatibility class")
    release_metric=METRIC if mode=="role" else FIDELITY_METRIC
    if (not all(isinstance(file,ExperimentFile) for file in (predecessor,motion_file))
            or predecessor.profile!="E04" or motion_file.profile!="K06"
            or predecessor.namespace==motion_file.namespace or (motion_file.namespace,motion_file.revision)!=(motion["namespace"],motion["revision"])
            or predecessor.allowed_effects!=frozenset({"clipAttach"}) or motion_file.allowed_effects
            or predecessor.operation_capabilities or motion_file.operation_capabilities
            or authoring.get("namespace")!=predecessor.namespace
            or not isinstance(metric,NativeIndependentInstrument)
            or metric.owner in {predecessor.namespace,motion_file.namespace}
            or metric.owner!=authority.envelope["evaluatorNamespace"] or metric.revision!=release["policy"]["evaluator_revision"]
            or release["policy"]["exact_checks"]!=[release_metric] or metric.metric!=release_metric
            or set(task)!={"identity","evidence","independent_group","stratum"} or any(not isinstance(value,str) or not value for value in task.values())
            or task["evidence"] not in release["evidence_files"] or release["independent_groups"]!=[task["independent_group"]]):
        fail("D19 frozen comparison escapes its exact live authority, assigned evidence or signed schemas")
    metric_recipe=role_evaluator(**metric_recipe,mode=mode)
    frozen=seal_verified_wp04_request({**metric_recipe,"request":{"scope":SCHEMA,"mode":mode,"role":role,"motion":deepcopy(motion)}},
                                     {release_metric:metric},budget)
    # Check all dispositions and paths before effects. The signer capability
    # and staging paths remain in the private host; no recipe receives them.
    active=predecessor.validate()
    source=motion_file.validate()
    root=predecessor.writable_root.resolve(strict=True)
    stage=Path(staging_path)
    journal=Path(journal)
    if (predecessor.path!=active or motion_file.path!=source or not stage.is_absolute() or stage.resolve(strict=False)!=stage or not stage.is_relative_to(root) or stage==active
            or stage==source or os.path.lexists(stage) or journal.resolve(strict=False)!=journal or not journal.is_relative_to(root)
            or journal in (stage,source,active) or os.path.lexists(journal)):
        fail("D19 role-loss branch and retained observer must have separate unused private host destinations")
    maximum=release["maximumCandidateBytes"]
    if type(maximum) is not int or maximum<=0:
        fail("D19 requires a finite signed staging extent")
    before=_active(predecessor,grant.read_bytes,budget)
    defect={} if mode=="role" else {"retained_role_frame":role,"adverse_fidelity_frame":role}
    request=d19_publication_request(authoring,predecessor.revision,active,"rodrigues",**defect)
    request.update(baseFile=str(active),stagingPath=str(stage),maximumCandidateBytes=maximum)
    staged=library.stage_candidate(request)
    if (staged.get("state")!="private_unpublished_candidate" or staged.get("published") is not False
            or staged.get("namespace")!=predecessor.namespace or staged.get("profile")!="E04" or not _sha(staged.get("revision"))
            or staged["revision"]==predecessor.revision or staged.get("candidateFile")!=str(stage) or staged.get("targetPath")!=str(active)
            or _file_pin(stage,maximum,budget)!=(staged.get("candidateSha256"),staged.get("candidateBytes"))):
        fail("D19 actual authored stage was not a separately signed private candidate on the exact active predecessor")
    rejected=replace(predecessor,path=stage,revision=staged["revision"],options={**predecessor.options,"revision":staged["revision"]})
    lineage=observe_signed_replacement({"animation":stage,"predecessor":active},
        {"animation":rejected.revision,"predecessor":predecessor.revision},{"animation":rejected,"predecessor":predecessor},
        OPERATION,budget,grant.read_bytes,time.monotonic()+grant.wall_seconds)
    if lineage["predecessor"]!=before or lineage["active"]["signedManifestChunk"]!=staged.get("manifestChunk"):
        fail("D19 staged operative body or retained predecessor differs from independently reopened signed ancestry")
    target={"namespace":predecessor.namespace,"baseline":predecessor.revision,"candidate":rejected.revision,
            "baselineFile":str(active),"candidateFile":str(stage)}
    allocation=authority.allocate(target=target,**{key:value for key,value in release.items()
        if key in {"policy","partition","evaluator_file","truth_file","scope","allocation","evidence_files","independent_groups"}})
    if allocation["body"]["baseline"]!=predecessor.revision or allocation["body"]["candidate"]!=rejected.revision:
        fail("D19 sealed release allocation does not name the actual private staged revision and current predecessor")
    paired=_recipe(role,motion,attachment,paired=True,mode=mode)
    with NativeExperimentSession(library,{"predecessor":predecessor,"rejected":rejected,"motion":motion_file},
            primary="predecessor",grant=grant,budget=budget,phase_grants=phase_grants) as session:
        with session.run(paired) as executed:
            native=executed.native_state
            _preserved(native,motion)
            old=_success(native,paired,"old-role","predecessor",role,before,motion,budget)
            _success(native,paired,"candidate-control","rejected","hinge",lineage["active"],motion,budget)
            if mode=="role":
                refusal=_incompatible(native,paired,role,lineage["active"],budget)
                measurement_view={"candidateServedRetainedRole":False,"actualNativeRejection":refusal}
            else:
                sampled=_success(native,paired,"candidate-protected-role","rejected",role,lineage["active"],
                                 motion,budget,require_fidelity=False)
                refusal=_numerical_incompatibility(sampled,lineage["active"]["fidelity"],budget)
                measurement_view={"candidateWithinSignedFidelity":False,"actualNumericalViolation":refusal}
            product=ObservedProduct("E04",native,executed.outputs,executed.receipts,{OUTPUT:measurement_view})
            measured=metric.measure({**task,"request":frozen,"truth":{"retainedRole":role,
                "protectedAllocation":allocation["body"]["id"],"candidate":rejected.revision,"baseline":predecessor.revision}},
                None,product,budget)
            if (measured.get("verdict")!="false" or measured.get("evidence")!=task["evidence"]
                    or measured.get("independent_group")!=task["independent_group"] or not measured.get("receipt")):
                fail("D19 exact independent drop-in requirement did not reject the actual typed native incompatibility")
            paired_evidence=observed_fingerprint({"allocation":allocation,"native":native,"observation":measured},budget)
            save_evaluation_record(journal,{"schema":SCHEMA,"stage":staged["candidateSha256"],"pairedEvidence":paired_evidence,
                "allocation":allocation,"actualNegative":refusal,"measurement":measured},budget)
    # Submit the real independently witnessed failed exact check. No invented
    # numerical groups or unrelated release metric samples are counted here.
    review=authority.submit(allocation,[],{release_metric:measured["verdict"]=="true"},attempted=1,completed=1)
    body=review["review"]["body"]
    decision=body["decision"]
    if (body.get("candidate")!=rejected.revision or body.get("baseline")!=predecessor.revision or body.get("published") is not False
            or decision.get("status")!="retain_previous_revision" or decision.get("disposition")!="failed_or_unverified_requirement"
            or {"exact":release_metric,"reason":"failed_or_unverified"} not in decision.get("failures",())):
        fail("D19 did not get a real protected decision refusing the measured drop-in incompatibility")
    try:
        # Native refusal checks the actual durable signed review before any
        # owner-grant check. This read does not ask for publication rights.
        authority.promotion_witness(allocation["body"]["id"],None,allocation["body"]["id"],
                                    {predecessor.namespace:rejected.revision})
    except Fault as error:
        if error.code!="E_EVALUATION" or str(error)!="E_EVALUATION: retain previous operational revision":
            raise
    else:
        fail("D19 incompatible staged candidate unexpectedly received a protected promotion witness")
    if _active(predecessor,grant.read_bytes,budget)!=before:
        fail("D19 actual production head changed after protected denial")
    reopened=_recipe(role,motion,attachment,paired=False)
    with NativeExperimentSession(library,{"predecessor":predecessor,"motion":motion_file},
            primary="predecessor",grant=grant,budget=budget,phase_grants=phase_grants) as session:
        with session.run(reopened) as executed:
            _preserved(executed.native_state,motion)
            served=_success(executed.native_state,reopened,"old-role","predecessor",role,before,motion,budget)
            if served!=old or _active(predecessor,grant.read_bytes,budget)!=before:
                fail("D19 predecessor did not retain the same native role service after the rejected cutover")
    result={"schema":SCHEMA,"retainedRole":role,"operationalRevision":predecessor.revision,"rejectedRevision":rejected.revision,
            "reviewDigest":review["reviewDigest"],"actualNegative":refusal,"pairedEvidence":paired_evidence,"signedReview":review["review"],
            "predecessorActuallyServesProtectedRole":True,"promotionWitnessIssued":False,"published":False}
    if mode=="role":
        result["predecessorActuallyServesRemovedRole"]=True
    save_evaluation_record(journal,result,budget)
    return result
