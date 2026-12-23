"""D21 frozen physical package and offline CPU controls.

The evaluator selects only independently pinned portable inputs. The three
package readers and the isolated production worker run in distinct trials:
starting a JavaScript subprocess from the socket-confined worker is prohibited.
No reference package, truth receipt or product observation is fabricated.
"""
from __future__ import annotations

from copy import deepcopy
import math
import re

from .checkpoint19_worked_fixtures import compile_worked_fixture, numerical_references
from .contracts import OwnedFault, digest
from .independent_metrics import compile_instrument
from .process_trial import process_policy
from .wp03_visual_trials import (
    eq, exact_measure, flat_image_trial, freeze_visual_task, name, nonzero,
    positive, reader, result_path, task_steps, truth_check,
)


PACKAGES = {"visual": "E01", "character": "K01", "theme": "K03", "style": "K04"}
PIN_FIELDS = {"namespace", "revision", "signedManifestChunk", "closureDigest"}
HEX64 = re.compile(r"[0-9a-f]{64}")
OFFLINE_SCOPE = "asterion.d21-portable-reference-cpu/1"
OUTPUT = "d21-offline-plate"


def fail(message, **details):
    raise OwnedFault("incomplete_worked_fixture", message, **details)


def _pins(values, roles):
    if not isinstance(values, dict) or set(values) != set(roles):
        fail("D21 must pin each actual portable package exactly")
    for row in values.values():
        if (not isinstance(row, dict) or set(row) != PIN_FIELDS or not isinstance(row["namespace"], str)
                or not row["namespace"] or any(not isinstance(row[field], str) or not HEX64.fullmatch(row[field])
                    for field in PIN_FIELDS - {"namespace"})):
            fail("D21 requires full immutable namespace, revision, signed manifest and closure pins")
    for field in ("namespace", "revision", "signedManifestChunk"):
        if len({row[field] for row in values.values()}) != len(roles):
            fail("D21 retains physically separate owner and package identities", field=field)
    return deepcopy(values)


def _transfers(transfers,roles):
    if (not isinstance(transfers,dict) or set(transfers)!=set(roles) or any(
            not isinstance(row,dict) or set(row)!={"sha256","size"} or not isinstance(row["sha256"],str)
            or not HEX64.fullmatch(row["sha256"]) or type(row["size"]) is not int or row["size"]<=0
            for row in transfers.values()) or len({row["sha256"] for row in transfers.values()})!=len(roles)):
        fail("D21 portable transfers need exact independently frozen physical byte digests and sizes")
    return deepcopy(transfers)


def verify_transport_bytes(path,expected,budget,maximum):
    from hashlib import sha256
    import os
    from .conformance import reserved

    if expected["size"]>maximum:
        fail("D21 portable transfer exceeds its independent read allowance")
    fingerprint=sha256()
    total=0
    key=lambda stat:(stat.st_dev,stat.st_ino,stat.st_size,stat.st_mtime_ns,stat.st_ctime_ns)
    with path.open("rb") as stream,reserved(budget,65536):
        before=key(os.fstat(stream.fileno()))
        if before[2]!=expected["size"]:
            fail("D21 transferred physical package extent differs from the native export")
        while block:=stream.read(65536):
            total+=len(block)
            budget.charge(work=len(block))
            if total>expected["size"]:
                fail("D21 transferred portable file grew while independently reopening it")
            fingerprint.update(block)
        if key(os.fstat(stream.fileno()))!=before or key(path.stat())!=before:
            fail("D21 transferred portable file changed during independent readback")
    if total!=expected["size"] or fingerprint.hexdigest()!=expected["sha256"]:
        fail("D21 actual CPU or reader input is not the exact physically materialized transport")
    return {"size":total,"sha256":fingerprint.hexdigest()}


def materialized_reader_target(runner,role,step,results):
    from pathlib import Path
    from .experiment_authority import ExperimentCapability

    selection=step["portableMaterialization"]
    identity="materialize-"+role
    if (role not in PACKAGES or not isinstance(selection,dict) or set(selection)!={"step","bytes"}
            or selection["step"]!=identity or identity not in results):
        fail("D21 readers may select only their same-role actual native export")
    expected=_transfers({role:selection["bytes"]},(role,))[role]
    capability=runner.files[role].operation_capabilities.get(identity)
    if (not isinstance(capability,ExperimentCapability) or capability.method!="nativeMaterializePortable"
            or capability.operation is not None or capability.maximum_calls!=1):
        fail("D21 portable copies must come from the actual independently granted materializer")
    target=Path(capability.bindings["/path"]).resolve(strict=True)
    if target.samefile(runner.paths[role]) or not target.is_file():
        fail("D21 native materialization must produce a physically separate original-authority package")
    row=results[identity]
    native=row["result"]
    original=results["owned-"+role]["result"]
    if (row["observation"].get("operation")!="nativeMaterializePortable"
            or row["observation"].get("hostBinding")!=identity
            or native.get("state")!="native_portable_materialization" or native.get("sourceUnchanged") is not True
            or native.get("includedReplay") is not True or native.get("includedOptional") is not False
            or native.get("manifestChunk")!=original.get("signedManifestChunk")
            or any(native.get(key)!=original.get(key) for key in ("namespace","revision"))
            or native.get("bytes")!=expected["size"]):
        fail("D21 current native materialization receipt does not identify this actual readback")
    return target,{"state":native["state"],"transport":expected,"physicallySeparate":True,
                   "revision":native["revision"],"manifestChunk":native["manifestChunk"]}


def d21_package_trial(*, pins, essential_omissions, transfers=None):
    """Observe actual signed packages and actual separately granted omitted copies."""
    pins = _pins(pins, PACKAGES)
    transfers=None if transfers is None else _transfers(transfers,PACKAGES)
    if not isinstance(essential_omissions, dict) or not essential_omissions:
        fail("D21 needs a real essential absence on an independently allocated physical copy")
    if len(essential_omissions) > len(PACKAGES):
        fail("D21 needs a bounded omission from each selected package")
    for role, value in essential_omissions.items():
        if role not in PACKAGES or not isinstance(value, str) or not HEX64.fullmatch(value):
            fail("D21 needs an actual independently selected essential chunk digest")
    steps = []
    for role in PACKAGES:
        steps.append({"id":"owned-"+role,"kind":"closure","file":role,"includeReplay":True})
        readers={"id":"readers-"+role,"kind":"threeReaders","file":role,"includeReplay":True,"includeOptional":False}
        if transfers is not None:
            identity="materialize-"+role
            steps.append({"id":identity,"file":role,"request":{"method":"nativeMaterializePortable",
                          "hostBinding":identity,"revision":pins[role]["revision"]}})
            readers["portableMaterialization"]={"step":identity,"bytes":transfers[role]}
        steps.append(readers)
        if role in essential_omissions:
            steps.append({"id": "missing-" + role, "kind": "d21MalformedPortable", "file": role,
                          "variant": "d21-essential-" + role, "omittedDigest": essential_omissions[role]})
    return {"fixture": "D21",
            "request": {"experiments": {"candidate": {"schema": "asterion.native-experiment/1",
                "steps": steps, "immutableReceivers": list(PACKAGES)}}},
            "truth": {"D21PackagePins": pins, "D21Essential": deepcopy(essential_omissions),
                      **({"D21PortableTransfers":deepcopy(transfers)} if transfers is not None else {})}}


def d21_package_instruments(*, roles, export_policy, max_input_bytes, maximum_elements, materializes=False):
    """Separate closure, three-reader agreement, and real physical omission oracles."""
    if not roles or not set(roles) <= set(PACKAGES) or len(set(roles)) != len(roles):
        fail("D21 must bind the exact preselected essential-omission roster")
    args = {"export_policy": export_policy, "max_input_bytes": max_input_bytes,
            "maximum_elements": maximum_elements}
    closure, readers, omissions = [], [], []
    for role, profile in PACKAGES.items():
        root = result_path("owned-" + role)
        closure.extend([eq(root + "/materialized", True), eq(root + "/authority", "authorized-for-observation")])
        closure.extend(truth_check(root + "/" + key, "/D21PackagePins/" + role + "/" + key)
                       for key in sorted(PIN_FIELDS))
        if materializes:
            copied=result_path("readers-"+role,"/portableMaterialization")
            closure.extend([eq(copied+"/state","native_portable_materialization"),eq(copied+"/physicallySeparate",True),
                truth_check(copied+"/transport","/D21PortableTransfers/"+role),
                truth_check(copied+"/revision","/D21PackagePins/"+role+"/revision"),
                truth_check(copied+"/manifestChunk","/D21PackagePins/"+role+"/signedManifestChunk")])
        comp = result_path("readers-" + role, "/comparison")
        readers.append(eq(comp + "/verdict", "true"))
        for index in range(3):
            prefix = result_path("readers-" + role, "/observations/" + str(index))
            readers.extend([eq(prefix + "/closure/complete", True), eq(prefix + "/closure/includeReplay", True),
                            eq(prefix + "/report/profile", profile), eq(prefix + "/report/ignoredTailBytes", 0),
                            eq(prefix + "/report/authority", "authorized-for-observation")])
            readers.extend(truth_check(prefix + "/" + ("closure" if key == "closureDigest" else "report") + "/" + key,
                                       "/D21PackagePins/" + role + "/" + key) for key in sorted(PIN_FIELDS))
        if role in roles:
            missing = result_path("missing-" + role)
            omissions.extend([truth_check(missing + "/omittedDigest", "/D21Essential/" + role),
                              eq(missing + "/actualLocatorAbsent", True),
                              eq(missing + "/requiredClosureRejected", True),
                              nonzero(missing + "/omittedRawBytes"),
                              eq(missing + "/nativeValidation/method", "verifyClosure"),
                              eq(missing + "/nativeValidation/code", "E_UNAVAILABLE"),
                              truth_check(missing + "/nativeValidation/missingDigest", "/D21Essential/" + role),
                              eq(missing + "/nativeValidation/previewAdmitted", False)])
    return [exact_measure("D21/materialized_closure", "", closure + omissions, **args),
            exact_measure("D21/three_readers", "", readers, **args),
            exact_measure("D21/essential_missing_rejection", "", omissions, **args)]


def _native_request(grant):
    return {"method":"verifyClosure","history":True,"includeOptional":False,
            "maximumClosureDepth":1024,"maximumClosureBytes":grant.read_bytes}


def native_admit_complete(runner,scope,deadline,owner):
    """The actual pre-production native gate used by normal portable CPU trials."""
    pins=scope["portablePins"]
    for role,expected in pins.items():
        native,receipt=runner._invoke(role,_native_request(runner.grant),deadline,owner)
        report=native.get("report",{})
        closure=native.get("closure",{})
        if (receipt.get("operation")!="verifyClosure" or report.get("profile")!=PACKAGES[role]
                or report.get("authority")!="authorized-for-observation" or closure.get("complete") is not True
                or closure.get("includeReplay") is not True or closure.get("includeOptional") is not False
                or any(report.get(key)!=expected[key] for key in PIN_FIELDS-{"closureDigest"})
                or closure.get("closureDigest")!=expected["closureDigest"]):
            fail("Actual native closure validation cannot admit D21 preview on substituted or incomplete package bytes",role=role)


def native_reject_malformed(runner,role,variant,omitted,deadline):
    """Replay the same native admission, on a proven physical omission and without preview/effect rights."""
    from ..store import Fault
    from .conformance import reserved
    from .package_observation import native_deadline
    import time

    file=runner.files[role]
    named=file.closure_variants.get(variant)
    if (role not in PACKAGES or file.profile!=PACKAGES[role] or variant!="d21-essential-"+role or named is None):
        fail("D21 native malformed probe must use the exact same host-allocated omitted transport")
    path=named.resolve(strict=True)
    identity=lambda stat:(stat.st_dev,stat.st_ino,stat.st_size,stat.st_mtime_ns,stat.st_ctime_ns)
    before=identity(path.stat())
    missing=runner.closure_variant_observation(role,variant,omitted)
    if (missing.get("actualLocatorAbsent") is not True or missing.get("requiredClosureRejected") is not True
            or missing.get("omittedDigest")!=omitted or identity(path.stat())!=before):
        fail("D21 cannot attribute a native failure to an independently unproven essential omission")
    grant=runner.grant
    reply_limit=min(grant.output_bytes,65536)
    limits={**grant.native(),"output_bytes":reply_limit}
    options={"revision":runner.revisions[role],"trustedKeys":file.options["trustedKeys"],
             "revokedKeys":file.options.get("revokedKeys",()),"minimumEpochs":file.options.get("minimumEpochs",{}),
             "compute":False,"edit":False,"presentation":False,"budget":limits}
    if time.monotonic()>=deadline:
        raise OwnedFault("resource_exhausted","D21 native negative admission cannot start after its wall grant")
    # The negative boundary does not return a meter receipt. Debit the full
    # finite native open + verification allowance, not a guessed cheap fault.
    runner.budget.charge(work=grant.work*2,output=reply_limit)
    with reserved(runner.budget,grant.memory_bytes+reply_limit*96+65536):
        entered=False
        try:
            with runner.library.open(path,**options) as session, native_deadline(session,deadline,runner.budget.cancelled):
                entered=True
                session.request({**_native_request(grant),"budget":limits,"maximumReplyBytes":reply_limit})
        except Fault as error:
            if (not entered or error.code!="E_UNAVAILABLE" or str(error)!="E_UNAVAILABLE: native chunk "+omitted
                    or runner.budget.cancelled() or time.monotonic()>=deadline or identity(path.stat())!=before):
                raise
        else:
            fail("Native pre-preview validation unexpectedly admitted the verified malformed D21 package")
    return {**missing,"nativeValidation":{"method":"verifyClosure","code":"E_UNAVAILABLE",
        "missingDigest":omitted,"previewAdmitted":False}}


def _cpu(policy):
    actual = process_policy(policy)
    if actual["requireCpuDispatch"] is not True:
        fail("D21 must require actual CPU-only dispatch under the isolated process host")
    return actual


def d21_offline_trial(action_object, *, pins, policy, library_sha256, instruction, seed,
                      extent, pixel, limits, maximum_bytes, knowledge=None, regions=None, transfers=None):
    """Freeze either the exact clipped compositing case or the separate default case.

    The PNG export is independently decoded outside the process. The source
    capture stays inside the same process as the actual product task. This
    constructor does not allocate dependencies or create the portable files.
    """
    policy = _cpu(policy)
    if not isinstance(library_sha256, str) or not HEX64.fullmatch(library_sha256):
        fail("D21 needs the independently allocated reference runtime's exact digest")
    if (not isinstance(extent, (list, tuple)) or len(extent) != 2 or
            any(type(axis) is not int or axis <= 0 for axis in extent)):
        fail("D21 needs a valid independent PNG extent")
    clipped = knowledge is not None
    roles = tuple(PACKAGES) if clipped else ("visual",)
    pins = _pins(pins, roles)
    args = {"extent": list(extent), "maximum_bytes": positive(maximum_bytes)}
    if clipped:
        fields = {"characterSources", "characterSelections", "themeSource", "themeSelection",
                  "styleKnowledgeSource", "styleSelection"}
        if not isinstance(knowledge, dict) or set(knowledge) != fields or not all(knowledge.values()):
            fail("D21 cannot omit Character geometry, Theme staging or Style realization")
        if (not isinstance(knowledge["themeSelection"], dict) or not isinstance(knowledge["styleSelection"], dict)
                or knowledge["themeSelection"].get("directRealization", "conditioning") != "conditioning"
                or knowledge["styleSelection"].get("directRealization") != "drawing"
                or knowledge["styleSelection"].get("subject") is not None):
            fail("D21 clipped compositing needs separately realized native Style over the admitted Theme state")
        if (not isinstance(pixel, (list, tuple)) or len(pixel) != 2
                or any(type(i) is not int or not 0 <= i < extent[n] for n, i in enumerate(pixel))):
            fail("D21 needs one independently registered composite pixel within the admitted export")
        inputs = deepcopy(knowledge)
        inputs.update(instruction=name(instruction), seed=seed, nativeInputs={},
                      nativeConstruction=None, nativeDrawing=None,
                      protectedFeatures=deepcopy(knowledge["styleSelection"].get("protectedFeatures", [])))
        trial = {"fixture": "D21", "request": {"experiments": {"candidate": task_steps(action_object, inputs, limits)}},
                 "truth": {"worked": {"D21": numerical_references("D21")}}}
        trial["truth"]["D21OfflineSample"] = {"extent": list(extent), "pixel": list(pixel)}
        trial["request"]["outputObservations"] = {"candidate": {OUTPUT: reader(extent, maximum_bytes)}}
    else:
        if pixel is not None:
            fail("D21 unclipped generation cannot borrow the Character sample")
        trial = flat_image_trial(action_object, instruction=instruction, seed=seed, limits=limits, regions=regions or {},
                                 immutable=roles, identity="D21", **args)
    request = trial["request"]
    experiment = request["experiments"]["candidate"]
    experiment["immutableReceivers"] = list(roles)
    experiment["executionScope"] = OFFLINE_SCOPE
    experiment["d21PortablePins"] = pins
    if clipped:
        experiment["steps"][1]["artifacts"][0]["id"] = OUTPUT
    request["processTrials"] = {"candidate": policy}
    trial["truth"]["D21PackagePins"] = deepcopy(pins)
    if transfers is not None:
        experiment["d21PortableTransport"]=_transfers(transfers,roles)
        trial["truth"]["D21PortableTransfers"]=deepcopy(experiment["d21PortableTransport"])
    # Native durable task admission captures its own producing closure as
    # well as every actual mounted source, in namespace/revision order.
    trial["truth"]["D21CapturedSources"] = sorted(
        ({"namespace": pins[role]["namespace"], "revision": pins[role]["revision"], "profile": PACKAGES[role]}
         for role in roles), key=lambda row: (row["namespace"], row["revision"]))
    trial["truth"]["processObservation"] = {"policy": deepcopy(policy), "experiment": digest(experiment),
                                            "librarySha256": library_sha256}
    return trial


def admit_d21_host(session, experiment, fixed):
    """Validate actual live, pure portable host allocation inside the isolated worker."""
    roles = tuple(PACKAGES) if "character" in fixed else ("visual",)
    pins = _pins(experiment.get("d21PortablePins"), roles)
    if session.primary != "visual" or set(session.files) != set(fixed) or set(fixed) != set(roles):
        fail("D21 execution must use all and only the allocated E01 and its exact portable Knowledge")
    transport=experiment.get("d21PortableTransport")
    if transport is not None:
        transport=_transfers(transport,roles)
        for role,expected in transport.items():
            verify_transport_bytes(session.paths[role],expected,session.budget,session.grant.read_bytes)
    paths = [session.paths[role] for role in roles]
    for i, current in enumerate(paths):
        if any(current.samefile(other) for other in paths[:i]):
            fail("D21 requires independently portable physical package files")
    for role in roles:
        actual = session.files[role]
        options = session.options[role]
        if (actual.profile != PACKAGES[role] or (actual.namespace, actual.revision) !=
                (pins[role]["namespace"], pins[role]["revision"]) or actual.allowed_effects
                or any(options.get(key) for key in ("construct", "edit", "signingKeyFile", "publication"))):
            fail("D21 cannot retarget or update an exact portable closure", role=role)
        if role != "visual" and (actual.operation_capabilities or options.get("dependencies")):
            fail("D21 clipped Knowledge must be separately portable and immutable", role=role)
    deps = session.options["visual"].get("dependencies", [])
    from pathlib import Path
    if (not isinstance(deps, list) or len(deps) != len(roles)-1 or
            any(not isinstance(row, dict) or not isinstance(row.get("path"), str) for row in deps) or
            {(Path(row["path"]).resolve(strict=True), row.get("revision")) for row in deps} !=
            {(session.paths[role], pins[role]["revision"]) for role in roles if role != "visual"}):
        fail("D21 reference worker must open exactly the separately pinned clips, or none")
    return {"schema": OFFLINE_SCOPE, "portablePins": pins}


def d21_closure_matches(result, scope, role):
    pin = scope["portablePins"][role]
    if (result.get("authority") != "authorized-for-observation"
            or result.get("materialized") is not True or any(result.get(key) != value for key, value in pin.items())):
        fail("D21 actual retained bytes differ from the independently pinned complete portable closure", role=role)


D21_REQUEST_KEY = "d21FrozenAcceptance"
D21_CASE_SCHEMA = "asterion.d21-frozen-acceptance/1"
_D21_POLICY_FIELDS = {"export_policy", "max_input_bytes", "maximum_elements", "maximum_checks"}


def _frozen_instrument_policy(policy):
    if (not isinstance(policy,dict) or set(policy)!=_D21_POLICY_FIELDS
            or not isinstance(policy["export_policy"],dict)):
        fail("D21 needs a separate exact evaluator resource and export policy")
    for key in _D21_POLICY_FIELDS-{"export_policy"}:
        positive(policy[key])
    return deepcopy(policy)


def _rebuild_trial(request,truth):
    """Regenerate the controlling recipe, never trust a candidate-supplied oracle."""
    if not isinstance(request,dict) or not isinstance(truth,dict):
        fail("D21 must use an exact native recipe and separately frozen independent truth")
    from .wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY
    stripped={key:value for key,value in request.items() if key not in {D21_REQUEST_KEY,TRIAL_ENROLLMENT_KEY}}
    try:
        if "processTrials" not in stripped:
            authoritative=d21_package_trial(pins=truth["D21PackagePins"],essential_omissions=truth["D21Essential"],
                                              transfers=truth.get("D21PortableTransfers"))
            kind="packages"
            runtime=None
        else:
            experiment=stripped["experiments"]["candidate"]
            start,complete,*_=experiment["steps"]
            produced=start["request"]
            inputs=produced["inputs"]
            recovery=experiment["recovery"]
            limits={key:recovery[key] for key in ("maximumAttempts","maximumEventPages","eventPageSize","recoveryBudget")}
            limits.update({key:complete[key] for key in ("maximumStages","runBudget","resultBudget")})
            clipped="D21OfflineSample" in truth
            if clipped:
                kind="clipped-cpu"
                sample=truth["D21OfflineSample"]
                extent,pixel=sample["extent"],sample["pixel"]
                reader_request=stripped["outputObservations"]["candidate"][OUTPUT]
                fields=("characterSources","characterSelections","themeSource","themeSelection","styleKnowledgeSource","styleSelection")
                knowledge={key:inputs[key] for key in fields}
                regions=None
            else:
                kind="default-cpu"
                pixel,knowledge=None,None
                extent,regions=truth["flatImage"]["extent"],truth["flatImage"]["regions"]
                reader_request=stripped["visualImageObservations"]["candidate"]["flat"]["reader"]
            runtime=truth["processObservation"]["librarySha256"]
            authoritative=d21_offline_trial(produced["object"],pins=truth["D21PackagePins"],
                policy=stripped["processTrials"]["candidate"],library_sha256=runtime,instruction=inputs["instruction"],
                seed=inputs["seed"],extent=extent,pixel=pixel,limits=limits,maximum_bytes=reader_request["maximumBytes"],
                knowledge=knowledge,regions=regions,transfers=truth.get("D21PortableTransfers"))
    except (AttributeError,IndexError,KeyError,TypeError,ValueError) as error:
        raise OwnedFault("incomplete_worked_fixture","D21 actual experiment recipe is incomplete") from error
    if authoritative["request"]!=stripped or authoritative["truth"]!=truth:
        fail("D21 recipe must reopen its exact frozen portable packages and run the actual independently allocated native steps")
    return {"schema":D21_CASE_SCHEMA,"kind":kind,"portablePins":deepcopy(truth["D21PackagePins"]),
            "referenceRuntimeSha256":runtime,"portableTransfers":deepcopy(truth.get("D21PortableTransfers"))}


def _allocations(case):
    kind=case["kind"]
    if kind=="packages":
        expected={"materialized_closure":"D21/materialized_closure","three_independent_readers":"D21/three_readers"}
        worked={"three_readers":"three_independent_readers","essential_missing_rejection":"materialized_closure"}
        if case["portableTransfers"] is not None:
            worked["actual_portable_materialization"]="materialized_closure"
        equations=[]
    else:
        expected={"offline_cpu":"D21/offline_cpu"}
        worked={"network_confinement":"offline_cpu","cpu_only":"offline_cpu"}
        if kind=="clipped-cpu":
            expected["effects"]="D21/clipped_effect"
            worked.update(native_knowledge_calls="effects",decoded_png="effects")
            equations=["D21/composited_linear_rgb"]
            expected[equations[0]]=equations[0]
        else:
            expected["effects"]="D21/unclipped_generation"
            worked["unclipped_generation"]="effects"
            equations=[]
    return expected,worked,equations


def d21_acceptance_definitions(trial,*,instrument_policy):
    """Author the exact independently signed observers for this D21 regime."""
    if not isinstance(trial,dict) or trial.get("fixture")!="D21":
        fail("This allocation belongs to checkpoint D21 only")
    case=_rebuild_trial(trial.get("request"),trial.get("truth"))
    policy=_frozen_instrument_policy(instrument_policy)
    expected,_,_=_allocations(case)
    if case["kind"]=="packages":
        args={key:value for key,value in policy.items() if key!="maximum_checks"}
        descriptors=d21_package_instruments(roles=tuple(trial["truth"]["D21Essential"]),
                                            materializes=case["portableTransfers"] is not None,**args)
    else:
        descriptors=d21_offline_instruments(clipped=case["kind"]=="clipped-cpu",**policy)
    # The package release oracle also checks all mandatory essential-omission
    # assertions. Keep the existing separate diagnostic instrument available.
    selected=[row for row in descriptors if row["specification"]["metric"] in set(expected.values())]
    if {row["specification"]["metric"] for row in selected}!=set(expected.values()):
        fail("D21 could not compile every controlling actual gate instrument")
    return selected


def freeze_d21_task(trial,*,instrument_pins,instrument_policy,verified_instruments,budget,**allocation):
    """Freeze real per-case metric and worked-role links in the global G01 plan."""
    definitions=d21_acceptance_definitions(trial,instrument_policy=instrument_policy)
    request=trial["request"]
    if D21_REQUEST_KEY in request:
        fail("D21 request may not supply its own protected acceptance declaration")
    case=_rebuild_trial(request,trial["truth"])
    expected,worked,equations=_allocations(case)
    if (not isinstance(instrument_pins,dict) or set(instrument_pins)!=set(expected)
            or any(not isinstance(instrument_pins[key],dict) or instrument_pins[key].get("identity")!=metric
                   or instrument_pins[key].get("kind")!="exact" for key,metric in expected.items())):
        fail("Each D21 case must use its genuine pinned independent process, effect and equation instruments")
    from .wp04_instrument_enrollment import seal_trial_request
    sealed=seal_trial_request({**request,D21_REQUEST_KEY:{"case":case,"instrumentPolicy":_frozen_instrument_policy(instrument_policy)}},
        definitions,instruments=verified_instruments,bindings=instrument_pins,budget=budget)
    frozen=freeze_visual_task({**trial,"request":sealed},profile="E01",gate="G01",instrument_pins=instrument_pins,
        worked_observations=worked,worked_equations=equations,budget=budget,**allocation)
    frozen["frozenTask"]["d21Case"]=case
    return frozen


def verify_d21_frozen_route(request,truth,frozen,budget):
    """At actual dispatch, check regenerated predicate bodies and roster again."""
    from .native_evaluation import observed_fingerprint
    from .wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY
    declaration=request.get(D21_REQUEST_KEY)
    if not isinstance(declaration,dict) or set(declaration)!={"case","instrumentPolicy"}:
        fail("D21 requires its exact independently frozen acceptance declaration")
    case=_rebuild_trial(request,truth)
    if declaration["case"]!=case or frozen.get("d21Case")!=case:
        fail("D21 frozen package or qualified reference process changed")
    expected,worked,equations=_allocations(case)
    if (frozen["profile"]!="E01" or frozen["gate"]!="G01" or set(frozen["instruments"])!=set(expected)
            or frozen.get("workedObservations",{}).get("D21")!=worked or frozen.get("workedEquations",[])!=equations
            or any(frozen["instruments"][key]["identity"]!=metric or frozen["instruments"][key]["kind"]!="exact"
                   for key,metric in expected.items())):
        fail("D21 actual instrument roles differ from the controlling allocation")
    descriptors=d21_acceptance_definitions({"fixture":"D21","request":request,"truth":truth},
                                            instrument_policy=declaration["instrumentPolicy"])
    selected=request.get(TRIAL_ENROLLMENT_KEY)
    if not isinstance(selected,dict) or set(selected)!=set(expected.values()):
        fail("D21 independently signed evaluator definitions were not fully enrolled")
    for row in descriptors:
        proof=selected[row["specification"]["metric"]]
        if (not isinstance(proof,dict) or proof.get("descriptorSha256")!=observed_fingerprint(row,budget)):
            fail("D21 enrolled evaluator does not implement its controlling authored definition")


def validate_d21_plan(tasks):
    """No unrelated package can satisfy the CPU trial's physical closure checks."""
    cases=[]
    for row in tasks:
        case=row.get("d21Case")
        if "D21" not in row.get("fixtures",()):
            if case is not None:
                fail("A different worked scenario cannot claim D21 package or CPU authority")
            continue
        if (not isinstance(case,dict) or set(case)!={"schema","kind","portablePins","referenceRuntimeSha256","portableTransfers"}
                or case["schema"]!=D21_CASE_SCHEMA or case["kind"] not in {"packages","clipped-cpu","default-cpu"}):
            fail("D21 exact scenario stages must be independently frozen in the complete plan")
        runtime=case["referenceRuntimeSha256"]
        if (case["kind"]=="packages" and runtime is not None or case["kind"]!="packages"
                and (not isinstance(runtime,str) or not HEX64.fullmatch(runtime))):
            fail("D21 CPU stages require an actual reference runtime pin")
        roles=("visual",) if case["kind"]=="default-cpu" else PACKAGES
        _pins(case["portablePins"],roles)
        _transfers(case["portableTransfers"],roles)
        expected,worked,equations=_allocations(case)
        if (row.get("profile")!="E01" or row.get("gate")!="G01" or set(row.get("instruments",{}))!=set(expected)
                or row.get("workedObservations",{}).get("D21")!=worked or row.get("workedEquations",[])!=equations
                or any(row["instruments"][key].get("identity")!=metric or row["instruments"][key].get("kind")!="exact"
                    for key,metric in expected.items())):
            fail("D21 case must cover its precise actual gate effects and independently measured equations")
        cases.append(case)
    packages=[row for row in cases if row["kind"]=="packages"]
    clipped=[row for row in cases if row["kind"]=="clipped-cpu"]
    defaults=[row for row in cases if row["kind"]=="default-cpu"]
    if not packages or not clipped or not defaults:
        fail("D21 requires separate package, clipped CPU and unclipped CPU trials")
    def portable(row):
        return digest({"closures":row["portablePins"],"bytes":row["portableTransfers"]})
    package_pins={portable(row) for row in packages}
    clip_pins={portable(row) for row in clipped}
    def machine(row):
        return digest({"visual":row["portablePins"]["visual"],"bytes":row["portableTransfers"]["visual"],
                       "library":row["referenceRuntimeSha256"]})
    if package_pins!=clip_pins or {machine(row) for row in clipped}!={machine(row) for row in defaults}:
        fail("D21 package, clipped and default CPU trials must use the same enrolled producer and applicable Knowledge")


def _linear(code):
    value = code / 65535
    return value / 12.92 if value <= .04045 else ((value + .055) / 1.055) ** 2.4


def _srgb(value):
    return value * 12.92 if value <= .0031308 else 1.055 * value ** (1 / 2.4) - .055


def observe_d21_pixel(record, frozen, *, source_pin, budget):
    """Project exact independently decoded bytes, not a proposed native sample."""
    if (not isinstance(record, dict) or record.get("mediaType") != "image/png"
            or (record.get("namespace"), record.get("revision")) != (source_pin["namespace"], source_pin["revision"])):
        fail("D21 exact PNG must come from the retained offline producer revision")
    actual = record.get("decoded", {})
    if actual.get("decoder") != "independent-still-expanded-rgba16/1" or not isinstance(actual.get("frames"), list) or len(actual["frames"]) != 1:
        fail("D21 requires one actual independently decoded PNG frame")
    frame = actual["frames"][0]
    pixel, extent = frozen["pixel"], frozen["extent"]
    width, height = extent
    x, y = pixel
    if (not 0 <= x < width or not 0 <= y < height or [frame.get("width"), frame.get("height")] != extent
            or frame.get("sampleFormat") != "rgba16-expanded"
            or frame.get("colorAuthority", {}).get("kind") != "srgb"
            or type(frame.get("decodedSourceBitDepth")) is not int or frame["decodedSourceBitDepth"] not in (8, 16)):
        fail("D21 needs the exact registered pixel, extent and declared standard sRGB transfer")
    rgba = frame.get("rgba")
    if getattr(rgba, "shape", None) != (height, width, 4) or getattr(getattr(rgba, "dtype", None), "str", None) != "<u2":
        fail("D21 independent PNG decoder did not retain the actual full code plane")
    budget.charge(work=64)
    level = (1 << frame["decodedSourceBitDepth"]) - 1
    scale = 65535 // level
    observed = [int(code) for code in rgba[y, x]]
    linear = numerical_references("D21")["composited_linear_rgb"]
    expected = [math.floor(_srgb(value) * level + .5) * scale for value in linear] + [65535]
    return {"extent": list(extent), "pixel": list(pixel), "linearRgb": [_linear(code) for code in observed[:3]],
            "exactEncodedComposite": observed == expected, "observedCodes": observed, "opaque": observed[3] == 65535,
            "sourceBitDepth": frame["decodedSourceBitDepth"], "artifactSha256": record["sha256"]}


def d21_offline_instruments(*, clipped, export_policy, max_input_bytes, maximum_elements, maximum_checks):
    """Bind the independent process, actual native clip calls and decoded pixel."""
    args = {"export_policy": export_policy, "max_input_bytes": max_input_bytes,
            "maximum_elements": maximum_elements}
    if type(clipped) is not bool or maximum_elements < 32 or maximum_checks < 4:
        fail("D21 isolated process evidence needs its full preregistered bounds")
    process = {"operation": "evaluation.measure/D21/offline_cpu", "export_policy": deepcopy(export_policy),
               "max_input_bytes": positive(max_input_bytes),
               "specification": {"schema": "asterion.independent-measurement/1", "metric": "D21/offline_cpu",
                  "measure": "process-observation", "kind": "exact",
                  "actual": "/native_state/processObservation", "truth": "/processObservation",
                  "maximumElements": maximum_elements, "maximumChecks": maximum_checks, "maximumLoss": 0,
                  "observationScope": "D21 actual isolated CPU product operation and parent-observed limits"}}
    compile_instrument(process)
    checks = [eq("/native_state/receiverUnchanged", True),
              eq(result_path("output", "/records/0/payload/native2D"), True),
              truth_check(result_path("start", "/capturedSourceProfiles"), "/D21CapturedSources"),
              eq(result_path("start", "/capturedInputScope/nativeInputRoles"), []),
              eq(result_path("start", "/capturedInputScope/spatialInputPresent"), False)]
    checks.extend(truth_check(result_path("start", "/capturedEntry/" + field), "/D21PackagePins/visual/" + field)
                  for field in ("namespace", "revision"))
    measurement = [process]
    if clipped:
        witness = "/conventional/d21-independent-pixel"
        checks.extend([truth_check(witness + "/extent", "/D21OfflineSample/extent"),
                       truth_check(witness + "/pixel", "/D21OfflineSample/pixel"),
                       eq(witness + "/exactEncodedComposite", True), eq(witness + "/opaque", True)])
        root = result_path("construction", "/records/0/payload/knowledgeCooperation")
        for path, role, contract in (("/characters/0/invocation", "character", "asterion.character.correspondence/1"),
                                     ("/theme/invocation", "theme", "asterion.theme.construct/1"),
                                     ("/style/invocation", "style", "asterion.style.apply/1")):
            checks.append(eq(root + path + "/contract", contract))
            checks.extend(truth_check(root + path + "/source/" + field, "/D21PackagePins/" + role + "/" + field)
                          for field in ("namespace", "revision"))
        # The exact encoded-value oracle above must also pass; this tolerance
        # only accounts for inverse transfer after source-depth quantization.
        measurement.extend(compile_worked_fixture("D21",
            selectors={"composited_linear_rgb": witness + "/linearRgb"},
            tolerances={"composited_linear_rgb": .005}, maximum_checks=maximum_checks,
            **args)["independent_measurements"])
    else:
        checks.extend([eq("/independentVisual/images/flat/extentMatches", True),
                       eq("/independentVisual/images/flat/mediaType", "image/png")])
    measurement.append(exact_measure("D21/" + ("clipped_effect" if clipped else "unclipped_generation"),
                                     "", checks, **args))
    return measurement
