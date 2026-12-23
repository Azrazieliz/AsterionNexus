"""G11 clean producer opening after Creator closes, with a Writer observer.

The independently held-out brief goes only to the actual published derivative.
This route establishes exact transport, owned dispatch and text/codec agreement;
literary, factual and causal acceptance still requires its separate evaluator.
"""
from __future__ import annotations

from dataclasses import replace
from hashlib import sha256
import os
from pathlib import Path
import stat
from tempfile import TemporaryDirectory
import time

from .contracts import OwnedFault, digest
from .conformance import decode_document, reserved


KIND = "g11CleanWriting"
OUTPUT = "g11-independent-clean-writing"
DOCUMENT_MIME = {"txt": "text/plain", "markdown": "text/markdown",
                 "docx": "application/vnd.openxmlformats-officedocument.wordprocessingml.document"}


def _fail(message):
    raise OwnedFault("invalid_g11_clean_writing", message)


def validate_step(step, capture, producer):
    fields = {"id", "file", "kind", "created", "writing"}
    if (not isinstance(step,dict) or set(step)!=fields or step["kind"]!=KIND
            or step["file"]!=producer or step["created"]!={"observedStep":capture,"pointer":""}):
        _fail("Clean Writer trial selects exactly its independently captured Creator output")
    writing = step["writing"]
    if not isinstance(writing,dict) or set(writing)!={"operation","inputs","seed"}:
        _fail("Clean Writer invokes an exact ordinary held-out production export")
    operation, inputs = writing["operation"], writing["inputs"]
    if (not isinstance(operation,str) or not operation.startswith("produce/") or operation.count("/")!=1
            or operation=="produce/" or len(operation)>256 or not isinstance(inputs,dict)
            or not isinstance(inputs.get("instruction"), str) or not inputs["instruction"].strip()
            or "revision" in inputs or "namespace" in inputs or "seed" in inputs
            or inputs.get("realizationMode","learned")!="learned" or inputs.get("documentAction","create")!="create"
            or not isinstance(inputs.get("outputFormat","txt"),str)
            or inputs.get("outputFormat","txt") not in DOCUMENT_MIME or any(inputs.get(field) is not None for field in
                ("originalText","documentSource","memoryHandle","factualSources","documentPlan","writingPlanChoice"))):
        _fail("Clean Writer must use its ordinary learned standalone creation path and selected conventional codec")
    return writing


def _copy_verified(artifact, source_path, destination, maximum, runner, deadline):
    if type(artifact.size) is not int or not 0 < artifact.size <= maximum:
        _fail("The exact created package exceeds the separately granted ordinary package extent")
    descriptor = os.open(source_path, os.O_RDONLY | getattr(os,"O_NOFOLLOW",0))
    with os.fdopen(descriptor,"rb") as source, destination.open("xb") as target, reserved(runner.budget, 128 << 10):
        before = os.fstat(source.fileno())
        if not stat.S_ISREG(before.st_mode) or before.st_size != artifact.size:
            _fail("The exact captured package is no longer an admitted ordinary package")
        fingerprint = sha256()
        count = 0
        while block := source.read(min(65536, artifact.size - count + 1)):
            if time.monotonic() >= deadline:
                _fail("The clean producer admission exceeded the frozen wall grant")
            runner.budget.charge(work=len(block), output=len(block))
            count += len(block)
            if count > artifact.size:
                _fail("The exact captured package changed extent during isolation")
            target.write(block)
            fingerprint.update(block)
        after = os.fstat(source.fileno())
        identity = lambda st: (st.st_dev,st.st_ino,st.st_size,st.st_mtime_ns,st.st_ctime_ns)
        if count!=artifact.size or fingerprint.hexdigest()!=artifact.sha256 or identity(before)!=identity(after):
            _fail("The ordinary clean copy differs from the independently retained package bytes")


def document_artifact(clean_step):
    return clean_step + ":document"


def _request(writing, revision):
    return {"method":"nativeInvoke","operation":writing["operation"],"revision":revision,"seed":writing["seed"],
        "inputs":{**writing["inputs"],"revision":revision,"seed":writing["seed"],"outputFormat":writing["inputs"].get("outputFormat","txt"),
            "realizationMode":"learned","documentAction":"create"}}


def _capture_text(native, writing, identity, runner, role, artifacts, source_pin):
    budget = runner.budget
    maximum = min(runner.grant.output_bytes, runner.grant.read_bytes)
    value = native.get("result")
    if not isinstance(value,dict) or value.get("state")!="unaccepted-candidate":
        _fail("No actual ordinary E07 discourse construction was returned")
    assets, objects, outputs = (value.get(name) for name in ("artifacts","objects","outputs"))
    if (not isinstance(assets,list) or len(assets)!=1 or not isinstance(objects,list) or len(objects)!=2
            or not isinstance(outputs,list) or len(outputs)!=1 or not all(isinstance(row,dict) for row in [*objects,*assets])):
        _fail("Ordinary E07 must expose its exact text artifact and separate native result and construction")
    art = assets[0]
    output = next((row for row in objects if row.get("id")==outputs[0] and row.get("type")=="media:text"), None)
    construction = next((row for row in objects if row.get("id")==value.get("construction")
                         and row.get("type")=="owned:E07-construction"), None)
    if output is None or construction is None or not isinstance(output.get("payload"),dict) or not isinstance(construction.get("payload"),dict):
        _fail("Ordinary E07 omitted its typed native discourse objects")
    text, body = output["payload"], construction["payload"]
    encoded = art.get("bytes", {})
    octets = encoded.get("nativeBytes") if isinstance(encoded,dict) else None
    selected = writing["inputs"].get("outputFormat","txt")
    mime = DOCUMENT_MIME[selected]
    exports = text.get("exports")
    literal = text.get("text")
    if (art.get("mime")!=mime or art.get("construction")!=construction["id"]
            or not isinstance(art.get("id"),str) or not art["id"]
            or text.get("construction")!=construction["id"] or text.get("resource")!=art["id"]
            or not isinstance(exports,list) or len(exports)!=1 or not isinstance(exports[0],dict)
            or exports[0].get("format")!=selected or exports[0].get("resource")!=art["id"]
            or not isinstance(literal,str) or not literal or len(literal)>maximum
            or literal!=body.get("text") or identity in artifacts
            or not isinstance(octets,list) or not 0<len(octets)<=maximum
            or not isinstance(body.get("causalTrace"),dict) or not isinstance(body.get("plan"),dict)
            or not isinstance(body.get("tokens"),list) or not body["tokens"]):
        _fail("Ordinary E07 must expose the actual conventional text and operative learned discourse state")
    budget.charge(work=len(octets))
    if any(type(octet) is not int or not 0<=octet<=255 for octet in octets):
        _fail("Ordinary E07 returned a malformed conventional text byte stream")
    with reserved(budget,len(octets)*2+len(literal)*8+4096):
        raw=bytes(octets)
        fingerprint=sha256(raw).hexdigest()
        native_text=literal.encode("utf-8")
        budget.charge(work=len(native_text))
        if (not literal.strip() or len(native_text)>maximum or fingerprint!=art.get("sha256")):
            _fail("The exact authored document is empty, oversized, or differs from its export digest")
        physical=runner._capture(raw,identity=identity,role=role,media_type=mime)
        artifacts[identity]=replace(physical,namespace=source_pin[0],revision=source_pin[1])
        return {"text":literal,"textSha256":sha256(native_text).hexdigest(),"textBytes":len(native_text),
            "documentId":output["id"],"constructionId":construction["id"],
            "eventPlan":body["plan"],"causalTrace":body["causalTrace"],"qualityEstablished":False,
            "export":{"artifact":identity,"resource":art["id"],"mime":mime,"format":selected,
                      "sha256":fingerprint,"bytes":len(raw)}}


def execute(runner, role, step, results, artifacts, deadline, *, probe_trainability=False):
    from .native_experiments import ExperimentFile, NativeExperimentSession
    from . import (g11_clean_voice, g11_clean_sound, g11_clean_animation, g11_clean_geometry, g11_clean_visual,
                   g11_clean_taxonomy, g11_clean_motion,
                   g11_clean_character, g11_clean_methodology, g11_clean_theme, g11_clean_style, g11_clean_artist, g11_clean_identification, g11_clean_creator)
    capture = step.get("created", {}).get("observedStep")
    kind=step.get("kind")
    extra={g11_clean_character.KIND:("K01","character",g11_clean_character),
           g11_clean_methodology.KIND:("K02","methodology",g11_clean_methodology),
           g11_clean_theme.KIND:("K03","theme",g11_clean_theme),
           g11_clean_style.KIND:("K04","style",g11_clean_style),
           g11_clean_artist.KIND:("K05","artist",g11_clean_artist),
           g11_clean_identification.KIND:("E08","identification",g11_clean_identification),
           g11_clean_creator.KIND:("E09","successor",g11_clean_creator)}
    if kind in extra:
        desired_profile,key,module=extra[kind]
        operation=module.validate_step(step,capture,role)
        create_request=getattr(module,"request",None)
    elif kind==g11_clean_taxonomy.KIND:
        operation=g11_clean_taxonomy.validate_step(step,capture,role)
        desired_profile="K07"
    elif kind==g11_clean_motion.KIND:
        operation=g11_clean_motion.validate_step(step,capture,role)
        desired_profile="K06"
        create_request=g11_clean_motion.request
    elif kind==g11_clean_visual.KIND:
        operation=g11_clean_visual.validate_step(step,capture,role)
        desired_profile=operation["profile"]
        create_request=g11_clean_visual.request
    elif kind==g11_clean_geometry.KIND:
        operation=g11_clean_geometry.validate_step(step,capture,role)
        desired_profile="E03"
        create_request=g11_clean_geometry.request
    elif kind==g11_clean_animation.KIND:
        operation=g11_clean_animation.validate_step(step,capture,role)
        desired_profile="E04"
        create_request=g11_clean_animation.request
    elif kind==g11_clean_sound.KIND:
        operation=g11_clean_sound.validate_step(step,capture,role)
        desired_profile="E05"
        create_request=g11_clean_sound.request
    elif kind==g11_clean_voice.KIND:
        operation=g11_clean_voice.validate_step(step,capture,role)
        desired_profile="E06"
        create_request=g11_clean_voice.request
    else:
        operation=validate_step(step,capture,role)
        desired_profile="E07"
        create_request=_request
    row = results.get(capture,{})
    observed, record = row.get("result",{}), row.get("observation",{})
    creator = runner.files[role]
    profile, namespace, revision = (observed.get(key) for key in ("profile","namespace","revision"))
    if (runner.primary!=role or creator.profile!="E09" or profile!=desired_profile or not namespace or not revision
            or namespace==creator.namespace or runner.capture_root is None or runner._closed
            or record.get("operation")!="independent_created_package" or record.get("file")!=role):
        _fail("The created derivative must be independently captured before clean use")
    target=creator.created_package_targets.get(record.get("targetGrant"))
    artifacts_for_source=[art for art in artifacts.values() if
        (art.namespace,art.revision,art.sha256,art.size)==(namespace,revision,observed.get("sha256"),observed.get("size"))]
    if (target is None or target.namespace!=namespace or target.profile!=desired_profile or len(artifacts_for_source)!=1
            or any(art.resource is not None for art in artifacts.values())):
        _fail("Clean use requires one physical output and no still-live producer resources")
    physical=artifacts_for_source[0]
    source=target.validate(creator.writable_root)
    if physical.path!=str(source):
        _fail("Clean-use copy is not the independent physical observation destination")
    trust=creator.options.get("trustedKeys", {})
    if not isinstance(trust,dict) or not trust.get(namespace):
        _fail("Clean use has no independently allocated target public trust")
    options={"trustedKeys":{namespace:trust[namespace]},"revokedKeys":creator.options.get("revokedKeys",()),
             "minimumEpochs":{namespace:creator.options.get("minimumEpochs",{}).get(namespace,0)}}
    with TemporaryDirectory(prefix="asterion-g11-clean-",dir=runner.capture_root) as private:
        path=Path(private)/"observed.asterion"
        _copy_verified(physical,source,path,min(target.maximum_bytes,runner.grant.read_bytes),runner,deadline)
        for opened in tuple(runner.sessions):
            runner._close_file(opened)
        if runner.sessions:
            _fail("Clean use must not retain an open Creator or any other producer session")
        left=int(deadline-time.monotonic())
        if left <= 0:
            _fail("No frozen wall allowance remains for ordinary clean use")
        multi=extra.get(kind) if desired_profile in ["K02","K03"] else None
        if desired_profile=="E08":
            origin=record.get("source")
            finish=results.get(origin.get("observedStep"),{}) if isinstance(origin,dict) else {}
            completed=finish.get("result")
            g11_clean_identification.check_lineage(completed,results,operation,runner.budget,package_sha=physical.sha256)
            if completed.get("revision")!=revision or completed.get("namespace")!=namespace or completed.get("job")!=observed.get("job"):
                _fail("Clean Identification lineage is not for the actual captured publication")
            capability=creator.operation_capabilities.get(operation["hostBinding"])
            if capability is None:
                _fail("Clean Identification requires an exact original read capability")
            file=ExperimentFile(path,namespace,revision,desired_profile,options,
                operation_capabilities={operation["hostBinding"]:capability})
            observed,receipts=g11_clean_identification.execute_identification(runner,file,operation,deadline,artifacts)
            return ({"namespace":namespace,"revision":revision,"profile":desired_profile,"sourceSha256":physical.sha256,
                "creatorActive":False,"ordinaryReadOnlyOpening":True,"identificationObservation":observed},
                {"operation":kind,"source":capture,"actualNativeDispatch":True,"invocations":receipts})
        clinical = desired_profile == "K01" and "clinical" in operation
        if clinical:
            from .g11_character_clinical import requests as clinical_requests, capture as capture_clinical
        calls=(clinical_requests(operation,namespace,revision) if clinical else
               multi[2].requests(operation,revision) if multi else
               g11_clean_taxonomy.requests(operation,revision) if desired_profile=="K07"
               else {"operate":create_request(operation,revision)})
        if len(calls)>runner.grant.maximum_steps:
            _fail("Clean file measurements exceed the frozen native call grant")
        grant=replace(runner.grant,wall_seconds=min(left,runner.grant.wall_seconds),maximum_steps=len(calls))
        file=ExperimentFile(path,namespace,revision,desired_profile,options)
        with NativeExperimentSession(runner.library,{"created":file},primary="created",grant=grant,budget=runner.budget,
                phase_grants=runner.phase_grants) as child:
            recipe={"schema":"asterion.native-experiment/1","steps":[{"id":key,"file":"created","request":call}
                for key,call in calls.items()]}
            with child.run(recipe) as trial:
                if multi:
                    _, extra_key, extra_module=multi
                    observed_extra,receipts=getattr(extra_module,"capture_"+extra_key)(trial,operation,namespace,revision,runner.budget)
                    result = {"namespace":namespace,"revision":revision,"profile":desired_profile,"sourceSha256":physical.sha256,
                              "creatorActive":False,"ordinaryReadOnlyOpening":True,extra_key+"Observation":observed_extra}
                    if desired_profile=="K03" and "d16Continuation" in step:
                        from .d16_created_continuation import KEY, run_continuation
                        if len(results)+len(calls)+3>runner.grant.maximum_steps:
                            _fail("Same-original Theme continuation exceeds the actual aggregate native step allowance")
                        trial.close()
                        child.close()
                        try:
                            result[KEY]=run_continuation(runner,step,path,physical,observed,options,artifacts,deadline)
                        except Exception as error:
                            # A denied or unavailable follow-on must not erase
                            # the already captured original publication report.
                            # Cancellation and exhaustion must not allocate a
                            # substitute result outside the effective grant.
                            code=getattr(error,"code","unclassified_d16_study_failure")
                            if code in {"cancelled","E_CANCELLED","resource_exhausted","E_RESOURCE_EXHAUSTED"}:
                                raise
                            result[KEY]={"unavailable":code,"detail":str(error)[:4096]}
                    return result,{"operation":kind,"source":capture,"actualNativeDispatch":True,"invocations":receipts}
                if desired_profile=="K07":
                    taxonomy,receipts=g11_clean_taxonomy.capture_taxonomy(trial,operation,namespace,revision,runner.budget)
                    return ({"namespace":namespace,"revision":revision,"profile":desired_profile,"sourceSha256":physical.sha256,
                        "creatorActive":False,"ordinaryReadOnlyOpening":True,"taxonomyObservation":taxonomy},
                        {"operation":kind,"source":capture,"actualNativeDispatch":True,"invocations":receipts})
                dispatched=trial.native_state["steps"]["operate"]
                observation=dispatched["observation"]
                if (observation.get("actualNativeDispatch") is not True or observation.get("nativeOperation")!=operation["operation"]
                        or observation.get("sourceNamespace")!=namespace or observation.get("sourceRevision")!=revision):
                    _fail("Clean use must observe an ordinary native dispatch from the exact published file")
                clinical_proof = None
                if desired_profile=="K01":
                    observed_output={"characterObservation":g11_clean_character.capture_character(dispatched["result"],operation,runner.budget,namespace,revision)}
                    if clinical:
                        observed_output["clinicalObservation"],clinical_proof=capture_clinical(
                            trial.native_state["steps"],operation["clinical"],runner,role,artifacts,namespace,revision)
                elif desired_profile=="K04":
                    observed_output={"styleObservation":g11_clean_style.capture_style(dispatched["result"],operation,runner.budget)}
                elif desired_profile=="K05":
                    observed_output={"artistObservation":g11_clean_artist.capture_artist(dispatched["result"],operation,runner.budget)}
                elif desired_profile=="E09":
                    observed_output={"successorObservation":g11_clean_creator.capture_successor(
                        dispatched["result"],operation,runner,role,results,physical,artifacts,step["id"],deadline)}
                elif desired_profile=="K06":
                    observed_output={"motionObservation":g11_clean_motion.capture_motion(dispatched["result"],operation,runner.budget)}
                elif desired_profile in {"E01","E02"}:
                    observed_output={"visualObservation":g11_clean_visual.capture_visual(dispatched["result"],operation,
                        runner,role,artifacts,(namespace,revision))}
                elif desired_profile=="E03":
                    observed_output={"geometryObservation":g11_clean_geometry.capture_geometry(dispatched["result"],operation,
                        runner,role,artifacts,(namespace,revision))}
                elif desired_profile=="E04":
                    observed_output={"animationObservation":g11_clean_animation.capture_animation(dispatched["result"],operation,
                        runner,role,artifacts,(namespace,revision))}
                elif desired_profile=="E05":
                    observed_output={"soundObservation":g11_clean_sound.capture_sound(dispatched["result"],operation,
                        runner,role,artifacts,(namespace,revision))}
                elif desired_profile=="E06":
                    observed_output={"voiceObservation":g11_clean_voice.capture_voice(dispatched["result"],operation,
                        runner,role,artifacts,(namespace,revision))}
                else:
                    observed_output={"textObservation":_capture_text(dispatched["result"],operation,
                        document_artifact(step["id"]),runner,role,artifacts,(namespace,revision))}
                result={"namespace":namespace,"revision":revision,"profile":desired_profile,"sourceSha256":physical.sha256,
                    "creatorActive":False,"ordinaryReadOnlyOpening":True,**observed_output}
                proof={"operation":kind,"source":capture,"requestDigest":observation["requestDigest"],
                    "resultDigest":observation["resultDigest"],"actualNativeDispatch":True,
                    "nativeReceipt":observation["nativeReceipt"],"nativeBudget":observation["nativeBudget"],
                    "wallNanoseconds":observation["wallNanoseconds"]}
                if probe_trainability and desired_profile in {"E05","E06","E07"}:
                    # Retain the actual dispatch identity separately from the
                    # transcribed media facts. Never grant training to the child.
                    native=dispatched["result"]
                    from .d26_domain_omission import selection
                    result["learnedDispatch"]=selection(native,desired_profile,
                        {"E05":"music","E06":"speech","E07":"document"}[desired_profile])
                if clinical_proof is not None:
                    proof["clinicalInvocations"]=clinical_proof
                return result,proof


def observe_retained(outcome, route, budget):
    row=outcome.native_state.get("steps",{}).get(route["clean"],{})
    created=outcome.native_state.get("steps",{}).get(route["capture"],{}).get("result",{})
    result,proof=row.get("result",{}),row.get("observation",{})
    text=result.get("textObservation",{})
    if (result.get("namespace")!=route["namespace"] or result.get("revision")!=created.get("revision")
            or result.get("profile")!="E07" or result.get("sourceSha256")!=created.get("sha256")
            or result.get("creatorActive") is not False or result.get("ordinaryReadOnlyOpening") is not True
            or proof.get("operation")!=KIND or proof.get("source")!=route["capture"]
            or proof.get("actualNativeDispatch") is not True
            or proof.get("requestDigest")!=digest(_request(route["writing"],result["revision"]))
            or text.get("qualityEstablished") is not False):
        _fail("Retained clean Writer output differs from its actual captured file and held-out operation")
    identity=document_artifact(route["clean"])
    document=outcome.outputs.get(identity)
    selected=route["writing"]["inputs"].get("outputFormat","txt")
    mime=DOCUMENT_MIME[selected]
    export=text.get("export")
    if (document is None or document.identity!=identity or document.media_type!=mime
            or (document.namespace,document.revision)!=(route["namespace"],result["revision"])
            or not isinstance(export,dict) or set(export)!={"artifact","resource","mime","format","sha256","bytes"}
            or export["artifact"]!=identity or export["mime"]!=mime or export["format"]!=selected
            or not isinstance(export["resource"],str) or not export["resource"]
            or export["sha256"]!=document.sha256 or export["bytes"]!=document.size or document.size<=0):
        _fail("Retained Writer export must be the exact physical artifact from the freshly opened revision")
    if not isinstance(text.get("eventPlan"),dict) or not isinstance(text.get("causalTrace"),dict):
        _fail("Retained Writer result has no actual operative learned causal state")
    with outcome.sources.read(document,budget) as raw:
        comparison=independently_observe_text(raw,mime,text,budget)
    return {**result,"dispatch":proof,"independentDocument":comparison}


def independently_observe_text(raw, mime, native, budget):
    # Reopen the actual frozen conventional bytes after closing the producing session;
    # DOCX observes Unicode body content, not application layout or artistic quality.
    literal=native.get("text")
    if not isinstance(literal,str) or not literal:
        _fail("Retained Writer result has no actual native text")
    if mime in ("text/plain","text/markdown"):
        # The shared plain-text decoder returns the decoded string beyond its
        # own decoding call, so admit that copy through the comparison.
        memory=len(raw)*4+4096
    else:
        memory=len(literal)*4+4096
    with reserved(budget,memory):
        try:
            decoded=decode_document(raw,mime,budget)
        except UnicodeError as error:
            raise OwnedFault("invalid_g11_clean_writing", "The actual conventional text is not UTF-8") from error
        text=decoded.get("text")
        if not isinstance(text,str) or text!=literal or not text.strip():
            _fail("The independently reopened conventional document differs from the native rendered text")
        with reserved(budget,len(text)*4+4096):
            observed=text.encode("utf-8")
            budget.charge(work=len(observed))
            if native.get("textBytes")!=len(observed) or native.get("textSha256")!=sha256(observed).hexdigest():
                _fail("Retained Writer text digest differs from its independently reopened document")
        budget.charge(work=len(raw))
        return {"format":mime,"textBytes":native["textBytes"],"textSha256":native["textSha256"],
                "rawBytes":len(raw),"rawSha256":sha256(raw).hexdigest()}

