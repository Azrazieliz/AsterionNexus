"""Read-only same-original D16 study after actual G11 K03 publication.

No predicted K03 revision, reconstructed target, extra edit grant, or
synthetic clip. The actual signed published manifest must already authorize
the independently selected optional Artwork pin. The native router still
verifies the signed lease for the actual invocation.
"""
from __future__ import annotations

from copy import deepcopy
from dataclasses import replace
import time
from types import SimpleNamespace
from uuid import UUID

from .collection import _project
from .contracts import OwnedFault
from .d16_theme_trials import TRUTH, WORKED, _make_request, _validate, observe_trial
from .independent_package import Allocation, CborDocument, IndependentPackageReader, ReaderLimits, expect
from .native_evaluation import observed_fingerprint


KEY="d16Continuation"
SCOPE="asterion.d16-actual-target-continuation/1"


def fail(message):
    raise OwnedFault("invalid_d16_same_original",message)


def _readers(route):
    return {"d16-version-"+str(i):{"mediaTypes":["image/png"],"maximumBytes":route["maximumBytes"],
            "maximumPixels":route["maximumPixels"],"maximumFrames":1} for i in range(2)}


def prepare_continuation(clean_step, *, route, brief, held, illuminance_tolerance, export_policy, max_input_bytes):
    """Author the exact continuation allocation with no predicted K03 revision."""
    from .checkpoint19_worked_fixtures import compile_worked_fixture
    _validate(route,brief,held,held.get("evidence") if isinstance(held,dict) else None,dynamic_original=True)
    name="guide_scene_illuminance_lux"
    arithmetic=compile_worked_fixture("D16",selectors={name:"/conventional/d16-independent-theme-study/"+name},
        tolerances={name:illuminance_tolerance},export_policy=export_policy,max_input_bytes=max_input_bytes,
        maximum_elements=2,maximum_checks=2)
    if not isinstance(clean_step,dict) or KEY in clean_step:
        fail("D16 needs an exact as-yet-unextended G11 K03 clean capture step")
    step={**deepcopy(clean_step),KEY:{"route":deepcopy(route),"brief":deepcopy(brief),"artwork":deepcopy(held["sources"]["artwork"])}}
    return {"step":step,"truth":{TRUTH:deepcopy(held),**arithmetic["protectedTruth"]},
            "outputObservations": {"candidate": _readers(route)},
            "independent_measurements":arithmetic["independent_measurements"]}


def freeze_continuation(step, original_route, frozen, truth, request):
    scope=step.get(KEY)
    if scope is None:
        return None
    held=truth.get(TRUTH) if isinstance(truth,dict) else None
    if (not isinstance(scope,dict) or set(scope)!={"route","brief","artwork"} or not original_route.get("d16OriginalPublication")
            or original_route.get("mode")!="original" or original_route.get("profile")!="K03"):
        fail("D16 captured-target continuation can only follow actual fresh original K03 publication")
    route,brief=scope["route"],scope["brief"]
    _validate(route,brief,held,frozen.get("evidence"),dynamic_original=True)
    if (route["roles"]!={"theme":"created","artwork":"artwork"}
            or route["versions"]!=original_route["theme"]["versions"]
            or held["semantics"]!=original_route["themeTruth"]
            or held["sources"]["theme"]!={"namespace":original_route["namespace"]}
            or held["sources"]["artwork"]!=scope["artwork"]):
        fail("D16 continuation must use the exact same original complete versions and independently pinned artwork")
    readers=request.get("outputObservations",{}).get("candidate",{})
    if any(readers.get(key)!=value for key,value in _readers(route).items()):
        fail("D16 requires the actual independently sealed PNG reader for each captured-target study artifact")
    if any(row.get("owner") in {held["sources"][role]["namespace"] for role in ("theme","artwork")}
           for row in frozen["instruments"].values()):
        fail("D16 same-original study may not use a participant's own acceptance instrument")
    mapping=frozen.get("workedObservations",{}).get("D16",{})
    if (any(mapping.get(obligation)!="all_sixteen_original" for obligation in WORKED)
            or "D16/guide_scene_illuminance_lux" not in frozen.get("workedEquations",())):
        fail("D16 same-original study requires its actual signed native observations and independent lux computation")
    return {"scope":scope,"held":held}


def is_enrolled_request(request):
    experiments=request.get("experiments",{})
    candidate=experiments.get("candidate",{}) if isinstance(experiments,dict) else {}
    rows=candidate.get("steps") if isinstance(candidate,dict) else None
    return isinstance(rows,list) and bool(rows) and isinstance(rows[-1],dict) and KEY in rows[-1]


def _identity(raw):
    return ":".join(str(UUID(bytes=raw[i:i+16])) for i in (0,16))


def original_pin(report, required, info, artwork):
    """Select exact signed current-head facts and optional manifest authority."""
    selected=tuple((str(UUID(bytes=p[0])),p[1].hex(),p[2].hex(),p[3]) for p in info["dependencies"])
    peer=(artwork["namespace"],artwork["revision"],artwork["manifestChunk"],3)
    if tuple(pin for pin in selected if pin[0]==artwork["namespace"])!=(peer,):
        fail("D16 captured K03 does not carry the independently authorized exact optional E01 manifest pin")
    exports=info["exports"]
    if (report.get("profile")!="K03" or report.get("authority")!="authorized-for-observation"
            or report.get("retainedLogicalRevision") is not False or report.get("ignoredTailBytes")!=0
            or required.get("complete") is not True
            or any(key not in exports for key in ("theme.resolve","theme.study","theme.construct"))):
        fail("D16 independently reopened the wrong actual current original or its complete Theme exports are absent")
    ordered = [exports[name] for name in ("theme.resolve", "theme.study", "theme.construct")]
    owner = UUID(report["namespace"]).bytes
    if (any(not isinstance(entry, tuple) or len(entry) != 3 or any(
                not isinstance(part, bytes) or len(part) != 32 for part in entry) or entry[0][:16] != owner for entry in ordered)
            or any(len(set(parts)) != len(ordered) for parts in zip(*ordered, strict=True))):
        fail("D16 exact ordinary Theme resolve, study and construction must be distinct owned mechanism, contract and closure identities")
    return {"namespace":report["namespace"],"revision":report["revision"],"manifestChunk":report["signedManifestChunk"],
            "closureDigest":required["closureDigest"],"resolveMechanism":_identity(ordered[0][0]),
            "studyMechanism":_identity(ordered[1][0]),"constructMechanism":_identity(ordered[2][0])}


def _expected_contracts():
    from ..knowledge_providers import ordinary_contract

    return {
        "theme.resolve": ordinary_contract("theme", "resolve", ["version"],
            ["version", "identity", "rules", "origins", "order", "content", "objects", "systems", "relations", "source", "state"]),
        "theme.construct": ordinary_contract("theme", "construct",
            ["version", "context", "seed", "maximumBranches", "maximumSolutions", "maximumFrontierStates"],
            ["version", "solutions", "unresolved", "rejected", "explored", "remainingBranches", "completeDiscreteSearch",
             "requestedSolutionsReached", "globalContinuousInfeasibilityProved", "state", "source", "receiverModified",
             "resourceLimit", "continuation", "requiredAcceptance"]),
        "theme.study": ordinary_contract("theme", "study",
            ["title", "sides", "controlledPaths", "changedPaths", "seed", "maximumBranches", "maximumSolutions",
             "maximumFrontierStates", "instruction", "producer"],
            ["artifacts", "objects", "outputs", "realizations", "scope", "receiverModified"]),
    }


def verify_original_export_contracts(reader, budget):
    """Independently verify the captured original's signed operative contracts."""
    programs = set()
    for name,expected in _expected_contracts().items():
        mechanism,contract,_ = reader.selected.info["exports"][name]
        fingerprint = observed_fingerprint(expected, budget)
        with reader.chunk(contract) as raw:
            if raw.kind != 6:
                fail("D16 actual original export has no signed native contract bytes")
            with CborDocument(raw.data,budget,reader.limits,borrowed=True) as document, Allocation(budget) as allocation:
                actual = _project(document.root,budget,allocation)
                if observed_fingerprint(actual,budget) != fingerprint:
                    fail("D16 signed original export contract differs from the exact authored ordinary Theme operation")
        with reader.semantic_record("mechanisms",_identity(mechanism)) as record, Allocation(budget) as allocation:
            if record is None or expect(record.field("type"),"text") != "owned:knowledge-closure":
                fail("D16 original export does not own its actual portable Knowledge mechanism")
            payload = record.field("payload")
            if (expect(payload.field("abi"),"text") != "asterion.native/1"
                    or expect(payload.field("entry"),"text") != "run"
                    or expect(payload.field("mode"),"text") != ("deterministic" if name.endswith(".resolve") else "creative")
                    or expect(payload.field("effects"),"array")
                    or observed_fingerprint(_project(payload.field("contract"),budget,allocation),budget) != fingerprint):
                fail("D16 original operative mechanism contract, calling convention or read-only scope differs")
            program = expect(payload.field("program"),"text")
        if program in programs:
            fail("D16 original resolve, study and construction cannot alias one portable native program")
        programs.add(program)
        with reader.semantic_record("objects",program) as record:
            if record is None or expect(record.field("type"),"text") != "owned:native-program":
                fail("D16 original mechanism does not address actual scoped native program data")
            if expect(record.field("payload").field("schema"),"text") != "asterion.program/1":
                fail("D16 original scoped program schema differs from ordinary portable Theme execution")


def _restricted_options(options, namespace):
    keys=options.get("trustedKeys",{})
    epochs=options.get("minimumEpochs",{})
    revoked=options.get("revokedKeys",())
    if (not isinstance(keys,dict) or not keys.get(namespace) or not isinstance(epochs,dict)
            or not isinstance(revoked,(list,tuple))):
        fail("D16 actual read-only participant has no exact independently admitted public trust")
    return {"trustedKeys":{namespace:deepcopy(keys[namespace])},"minimumEpochs":{namespace:epochs.get(namespace,0)},
            "revokedKeys":list(revoked)}


def run_continuation(runner, step, path, physical, captured, target_options, artifacts, deadline):
    from .native_experiments import ExperimentFile, NativeExperimentSession

    scope=step[KEY]
    route,brief,artwork=scope["route"],scope["brief"],scope["artwork"]
    art_role=route["roles"]["artwork"]
    source=runner.files.get(art_role)
    if (source is None or art_role==runner.primary or source.profile!="E01"
            or (source.namespace,source.revision)!=(artwork["namespace"],artwork["revision"])
            or source.allowed_effects or source.operation_capabilities or source.created_package_targets
            or source.options.get("edit") or runner.sessions):
        fail("D16 needs the exact separately authorized read-only Artwork and no running Creator")
    own=_restricted_options(target_options,physical.namespace)
    peer=_restricted_options(source.options,source.namespace)
    with path.open("rb") as stream, IndependentPackageReader(
            stream,runner.budget,limits=ReaderLimits(read_bytes=runner.grant.read_bytes,closure_bytes=runner.grant.read_bytes),
            trusted_keys=own["trustedKeys"],revoked_keys=own["revokedKeys"],minimum_epoch=own["minimumEpochs"],
            revision=physical.revision) as reader:
        report=reader.report()
        required=reader.closure()
        pin=original_pin(report,required,reader.selected.info,artwork)
        verify_original_export_contracts(reader,runner.budget)
        reader.unchanged_source()
    if ((pin["namespace"],pin["revision"])!=(physical.namespace,physical.revision)
            or captured.get("sha256")!=physical.sha256 or captured.get("size")!=physical.size
            or pin["manifestChunk"]!=captured.get("report",{}).get("signedManifestChunk")
            or pin["closureDigest"]!=captured.get("requiredClosure",{}).get("closureDigest")):
        fail("D16 cannot detach the study from the actual independently captured original bytes")
    opts={"trustedKeys":{**own["trustedKeys"],**peer["trustedKeys"]},
          "minimumEpochs":{**own["minimumEpochs"],**peer["minimumEpochs"]},
          "revokedKeys":[*own["revokedKeys"],*peer["revokedKeys"]],
          "dependencies":[{"path":str(runner.paths[art_role]),"revision":artwork["revision"]}]}
    files={"created":ExperimentFile(path,physical.namespace,physical.revision,"K03",opts),
            art_role:ExperimentFile(runner.paths[art_role],source.namespace,source.revision,"E01",peer)}
    request=_make_request(route,brief,{"sources":{"theme":pin,"artwork":artwork}})
    recipe=request["experiments"]["candidate"]
    left=int(deadline-time.monotonic())
    if left<=0:
        fail("D16 actual same-original study has no remaining authorized wall allowance")
    if len(recipe["steps"])>runner.grant.maximum_steps:
        fail("D16 same-original study and intervention calls exceed the granted step bound")
    grant=replace(runner.grant,wall_seconds=min(left,runner.grant.wall_seconds),maximum_steps=len(recipe["steps"]))
    with NativeExperimentSession(runner.library,files,primary="created",grant=grant,budget=runner.budget,
            phase_grants=runner.phase_grants,artifact_roots=runner.artifact_roots,capture_root=runner.capture_root) as child:
        with child.run(recipe) as study:
            if set(study.outputs)!={"d16-version-0","d16-version-1"} or set(study.outputs)&set(artifacts):
                fail("D16 actual same-original study must retain both distinct new conventional artifacts")
            artifacts.update(study.outputs)
            return {"schema":SCOPE,"physicalSha256":physical.sha256,"original":pin,"nativeState":study.native_state}


def observe_continuation(outcome,records,publication,clean,continuation,budget):
    value=clean.get(KEY)
    scope,held=continuation["scope"],continuation["held"]
    pin=value.get("original") if isinstance(value,dict) else None
    if isinstance(value,dict) and value.get("unavailable"):
        fail("D16 actual publication is captured, but its same-original study is unavailable: "+str(value.get("detail", "")))
    if (not isinstance(pin,dict) or set(pin)!={"namespace","revision","manifestChunk","closureDigest","resolveMechanism","studyMechanism","constructMechanism"}
            or value.get("schema")!=SCOPE or value.get("physicalSha256")!=publication["physicalSha256"]
            or not isinstance(value.get("nativeState"),dict)):
        fail("D16 same-original native observations are missing or refer to a different physical publication")
    original=publication["actualOriginalSource"]
    if (pin["namespace"],pin["revision"],pin["manifestChunk"],pin["closureDigest"])!=tuple(
            original[key] for key in ("namespace","revision","signedManifestChunk","requiredClosureDigest")):
        fail("D16 same-original study cannot substitute a previously opened K03")
    dynamic={**held,"sources":{"theme":pin,"artwork":held["sources"]["artwork"]}}
    route,brief=scope["route"],scope["brief"]
    _validate(route,brief,dynamic,held["evidence"])
    steps=_make_request(route,brief,dynamic)["experiments"]["candidate"]["steps"]
    native=SimpleNamespace(profile="K03",native_state=value["nativeState"],outputs=outcome.outputs)
    witness=observe_trial(native,records,{"route":route,"brief":brief,"held":dynamic,"steps":steps},budget)
    if witness.get("actualStudySource")!=original:
        fail("D16 independently inspected study did not use this actual new signed original")
    return {**witness,"sameOriginalLaterStudyEstablished":True,"canonicalPublicationEstablished":True}
