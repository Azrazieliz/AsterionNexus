"""Independent physical-output binding for the two G11 construction tracks."""
from __future__ import annotations

import re

from .contracts import OwnedFault, digest


REQUEST = "g11CreatedPackage"
OUTPUT = "g11-independent-created-package"
TRACKS = {"original": "all_sixteen_original", "reconstruction": "all_sixteen_reconstruction"}


def _fail(message):
    raise OwnedFault("invalid_g11_construction", message)


def _token(value):
    return isinstance(value, str) and 0 < len(value) <= 256


def _pin(value):
    return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def _role(step, expected):
    return step.get("file") == expected and "expectedError" not in step


def frozen_route(request, frozen, *, truth=None):
    """Bind the actual E09 sequence in the already independently sealed request."""
    from .d16_original_publication import validate_original_allocation
    d16_original_publication = validate_original_allocation(frozen)
    mode = frozen.get("constructionMode")
    names = set(frozen["observables"]) & set(TRACKS.values())
    route = request.get(REQUEST)
    from .d26_domain_omission import g13_creator
    training_target = g13_creator(frozen)
    if not names and not training_target:
        if REQUEST in request:
            _fail("An unrelated trial cannot borrow the G11 created package route")
        return None
    if not training_target and (frozen["gate"] != "G11" or names != {TRACKS.get(mode) if isinstance(mode,str) else None}):
        _fail("An all-derivative G11 observation must name its exact construction track")
    if (not isinstance(route, dict) or set(route) != {"producer","namespace","artifact","start","finish","capture"}
            or not all(_token(value) for value in route.values())):
        _fail("G11 requires a frozen Creator role, created target namespace and three observed steps")
    experiment = request["experiments"]["candidate"]
    if experiment.get("schema") != "asterion.native-experiment/1" or not isinstance(experiment.get("steps"), list):
        _fail("G11 requires the actual native experiment and its ordered step roster")
    steps = experiment["steps"]
    if not all(isinstance(step, dict) and _token(step.get("id")) for step in steps):
        _fail("G11 native steps need stable exact identities")
    index = {step["id"]: i for i, step in enumerate(steps)}
    if (len(index) != len(steps) or not all(route[key] in index for key in ("start","finish","capture"))
            or not index[route["start"]] < index[route["finish"]] < index[route["capture"]]):
        _fail("G11 requires an actual start before a finished publication and independent physical capture")
    start, finish, capture = (steps[index[route[key]]] for key in ("start","finish","capture"))
    if not all(_role(step, route["producer"]) for step in (start,finish,capture)):
        _fail("G11 construction and physical capture must use the exact same actual Creator host role")
    def native(step, operations):
        call = step.get("request")
        if (step.get("kind", "request") != "request" or not isinstance(call, dict)
                or call.get("method") != "nativeCreator" or call.get("operation") not in operations
                or not _token(call.get("job")) or not _token(call.get("hostBinding"))):
            _fail("G11 must dispatch the exact owner-granted durable native Creator operation")
        return call

    started, finished = native(start, {"start"}), native(finish, {"advance","inspect"})
    objective = started.get("request")
    if training_target:
        # A G13 case is never a G11 track allocation. Its mode belongs to
        # the independently frozen actual construction request itself.
        mode = objective.get("mode") if isinstance(objective,dict) else None
        if names or not isinstance(mode,str) or mode not in TRACKS:
            _fail("The separate G13 target needs its own real original or reconstruction request")
    if (not isinstance(objective, dict) or not isinstance(objective.get("objective"), dict)
            or objective.get("derivative") != frozen["profile"] or objective.get("mode") != mode
            or objective["objective"].get("namespace") != route["namespace"]
            or started["job"] != finished["job"] or capture.get("target") != objective.get("target")
            or not _token(capture.get("target")) or capture.get("kind") != "captureCreatedPackage"
            or capture.get("artifact") != route["artifact"]
            or capture.get("source") != {"observedStep": route["finish"], "pointer": ""}
            or capture.get("observeRequiredManifestProfiles") is not True):
        _fail("G11 must capture its own newly constructed target with actual required closure traversal")
    sealed = {**route,"profile":frozen["profile"],"mode":mode,"job":started["job"],"target":capture["target"],
        "startDigest":digest(started),"finishDigest":digest(finished),"startBinding":started["hostBinding"],
        "finishBinding":finished["hostBinding"]}
    from . import (g11_clean_writing, g11_clean_voice, g11_clean_sound, g11_clean_animation, g11_clean_geometry,
                   g11_clean_visual, g11_clean_taxonomy, g11_clean_motion,
                   g11_clean_character, g11_clean_methodology, g11_clean_theme, g11_clean_style, g11_clean_artist, g11_clean_identification, g11_clean_creator)
    ordinary={"E07": (g11_clean_writing, "writing", "instruction"),
              "E06": (g11_clean_voice, "voice", "transcript"),
              "E05": (g11_clean_sound, "sound", "instruction"),
              "E04": (g11_clean_animation, "animation", "instruction"),
              "E03": (g11_clean_geometry, "geometry", "instruction"),
              "E02": (g11_clean_visual, "visual", "instruction"),
              "E01": (g11_clean_visual, "visual", "instruction"),
              "K07": (g11_clean_taxonomy, "taxonomy", None),
              "K06": (g11_clean_motion, "motion", None),
              "K01": (g11_clean_character, "character", None),
              "K02": (g11_clean_methodology, "methodology", None),
              "K03": (g11_clean_theme, "theme", None),
              "K04": (g11_clean_style, "style", None),
              "K05": (g11_clean_artist, "artist", None),
              "E08": (g11_clean_identification, "identification", None),
              "E09": (g11_clean_creator, "successor", None)}
    clean_kinds={module.KIND for module,_,_ in ordinary.values()}
    clean_steps = [step for step in steps if step.get("kind") in clean_kinds]
    if frozen["profile"] in ordinary:
        module,key,brief=ordinary[frozen["profile"]]
        if (len(clean_steps)!=1 or clean_steps[0] is not steps[-1] or index[route["capture"]]>=len(steps)-1
                or experiment.get("immutableReceivers") or experiment.get("recovery") is not None
                or experiment.get("publicationRecovery") is not None):
            _fail(f'{frozen["profile"]} G11 construction requires its clean ordinary operation after actual output capture')
        operation=module.validate_step(clean_steps[0],route["capture"],route["producer"])
        if key=="visual" and operation["profile"]!=frozen["profile"]:
            _fail("Visual clean use cannot qualify another derivative")
        goals=objective["objective"].get("goals", {})
        if brief is not None and isinstance(goals,dict) and operation["inputs"][brief] in (goals.get(brief),goals.get("instruction")):
            _fail("Clean production needs its distinct independently frozen held-out brief")
        media_label = {"voice": "wavArtifact", "sound": "wavArtifact", "animation": "apngArtifact",
                       "geometry": "glbArtifact", "visual": "pngArtifact"}.get(key)
        if (media_label is not None and operation[media_label]==route["artifact"]
                or key=="voice" and g11_clean_voice.flac_artifact(operation)==route["artifact"]
                or key=="writing" and g11_clean_writing.document_artifact(clean_steps[0]["id"])==route["artifact"]):
            _fail("Clean playback and physical package must have distinct output identities")
        sealed.update({"clean":clean_steps[0]["id"],key:operation})
        if key=="taxonomy":
            sealed["taxonomyTruth"]=g11_clean_taxonomy.validate_truth(truth,frozen,operation)
        elif key=="motion":
            sealed["motionTruth"]=g11_clean_motion.validate_truth(truth,frozen,operation)
        elif key=="character":
            if "clinical" in operation and operation["clinical"]["artifact"] == route["artifact"]:
                _fail("Independent clinical export and created package must have distinct physical output identities")
            sealed["characterTruth"]=g11_clean_character.validate_truth(truth,frozen,operation)
        elif key=="methodology":
            sealed["methodologyTruth"]=g11_clean_methodology.validate_truth(truth,frozen,operation)
        elif key=="theme":
            sealed["themeTruth"]=g11_clean_theme.validate_truth(truth,frozen,operation)
        elif key=="style":
            sealed["styleTruth"]=g11_clean_style.validate_truth(truth,frozen,operation)
        elif key=="artist":
            sealed["artistTruth"]=g11_clean_artist.validate_truth(truth,frozen,operation)
        elif key=="identification":
            annotation=g11_clean_identification.validate_truth(truth,frozen,operation)
            if "acquiredLineage" in operation:
                binding=operation["acquiredLineage"]
                proof_index=index.get(binding["step"],-1)
                acquisition_job=objective.get("acquisitionJob")
                if (not _token(acquisition_job) or objective.get("operation") is not None
                        or objective.get("expectedAcquisitionRequest")!=annotation["acquiredConstruction"]["acquisitionRequestDigest"]
                        or not index[route["finish"]] < proof_index < len(steps)-1):
                    _fail("Acquired E08 must bind its frozen acquisition job and request before clean use")
                proof=steps[proof_index]
                if (not _role(proof,route["producer"]) or proof.get("kind","request")!="request"
                        or proof.get("request")!=g11_clean_identification.acquired_request(
                            binding,started["job"],route["namespace"],
                            {"observedStep":route["finish"],"pointer":"/revision"})):
                    _fail("Acquired E08 requires actual native inspection of the exact completed Creator revision")
                sealed["acquisitionJob"]=acquisition_job
            elif objective.get("acquisitionJob") is not None:
                _fail("Direct E08 cannot substitute for an acquired construction observation")
            sealed["identificationTruth"]=annotation
        elif key=="successor":
            sealed["successorTruth"]=g11_clean_creator.seal_case(truth,frozen,operation,steps[:-1],route["producer"],started["job"])
    elif clean_steps:
        _fail("Ordinary G11 probe cannot qualify a different derivative")
    if d16_original_publication:
        if "theme" not in sealed or "themeTruth" not in sealed:
            _fail("D16 original publication requires actual clean complete-version reopening of the created K03")
        sealed["d16OriginalPublication"] = True
    if clean_steps and "d16Continuation" in clean_steps[0]:
        from .d16_created_continuation import freeze_continuation
        if "theme" not in sealed or truth is None:
            _fail("D16 captured-target continuation cannot use another clean derivative")
        sealed["d16Continuation"] = freeze_continuation(clean_steps[0],sealed,frozen,truth,request)
    return sealed


def observe_created(outcome, route, frozen, budget):
    """Read live or byte-retained native dispatch and the independent byte reader."""
    state = outcome.native_state
    steps, files = state.get("steps", {}), state.get("files", {})
    producer = files.get(route["producer"])
    if (not isinstance(producer, dict) or producer.get("profile") != "E09"
            or not _pin(producer.get("revision")) or producer.get("namespace") == route["namespace"]
            or any(binding["owner"] in (producer.get("namespace"),route["namespace"])
                   for binding in frozen["instruments"].values())):
        _fail("G11 requires an actual separate Creator producer, target and independent evaluator")
    def step(name):
        row = steps.get(route[name], {})
        result, record = row.get("result"), row.get("observation")
        if not isinstance(result, dict) or not isinstance(record, dict):
            _fail("G11 lost its actual native or independent physical observation")
        return result, record

    start, start_o = step("start")
    finish, finish_o = step("finish")
    for result, observation, operations, key in (
            (start,start_o,{"start"},"start"), (finish,finish_o,{"advance","inspect"},"finish")):
        budget.charge(work=1)
        if (observation.get("operation") != "nativeCreator" or observation.get("nativeOperation") not in operations
                or observation.get("requestDigest") != route[key + "Digest"]
                or observation.get("resultDigest") != digest(result)
                or observation.get("hostBinding") != route[key + "Binding"]
                or result.get("protocol") != "asterion.native-creator/1" or result.get("job") != route["job"]
                or result.get("producerNamespace") != producer["namespace"] or result.get("producerRevision") != producer["revision"]
                or result.get("derivative") != route["profile"]):
            _fail("G11 retained native start/finish no longer binds the producer, job, exact request and derivative")
    resumed = start.get("published") is True
    if (type(start.get("published")) is not bool or finish.get("published") is not True
            or finish.get("phase") != "complete" or finish.get("namespace") != route["namespace"]
            or finish.get("status") != "independently_admitted_native_file" or not _pin(finish.get("revision"))
            or (resumed and (start.get("namespace"),start.get("revision"),start.get("status")) !=
                (finish["namespace"],finish["revision"],finish["status"]))):
        _fail("G11 requires an actual construction publication, not a readmitted or substituted candidate")
    created, read_o = step("capture")
    artifact = outcome.outputs.get(route["artifact"])
    report = created.get("report", {})
    closure = created.get("requiredClosure", {})
    profiles = closure.get("reachableManifestProfiles", ())
    revision = finish["revision"]
    identity = (route["namespace"], revision, route["profile"])
    if (read_o.get("operation") != "independent_created_package"
            or read_o.get("implementation") != "asterion.independent-python-reader/1"
            or read_o.get("file") != route["producer"] or read_o.get("targetGrant") != route["target"]
            or read_o.get("source") != {"observedStep":route["finish"],"pointer":""}
            or artifact is None or artifact.media_type != "application/x-asterion"
            or (artifact.namespace,artifact.revision) != identity[:2]
            or not _pin(artifact.sha256) or created.get("sha256") != artifact.sha256
            or created.get("size") != artifact.size or created.get("job") != route["job"]
            or tuple(report.get(key) for key in ("namespace","revision","profile")) != identity
            or report.get("authority") != "authorized-for-observation" or report.get("ignoredTailBytes") != 0
            or not created.get("semanticTables") or created.get("closure", {}).get("complete") is not True
            or closure.get("complete") is not True or closure.get("includeReplay") is not False
            or closure.get("includeOptional") is not False or not _pin(closure.get("closureDigest"))
            or not isinstance(profiles,list)):
        _fail("G11 retained file is not the independently read translated target and required byte closure")
    actual_identity, creator_required = False, False
    for row in profiles:
        budget.charge(work=1)
        if not isinstance(row,dict):
            _fail("G11 required closure contains an invalid manifest identity")
        pin = tuple(row.get(key) for key in ("namespace","revision","profile"))
        actual_identity |= pin == identity
        creator_required |= pin[0] == producer["namespace"]
    if not actual_identity or creator_required:
        _fail("G11 target is missing from its actual closure or still requires the Creator identity")
    return {"schema":"asterion.g11-physical-construction/1","mode":route["mode"],"job":route["job"],
        "producerNamespace":producer["namespace"],"producerRevision":producer["revision"],
        "namespace":identity[0],"revision":identity[1],"profile":identity[2],
        "sha256":artifact.sha256,"bytes":artifact.size,"requiredClosureDigest":closure["closureDigest"],
        "producerRequired":False,"resumedOwnPublication":resumed,"behaviorAcceptanceEstablished":False}
