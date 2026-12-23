"""Reconcile actual sound measurements with independently authorized score labels."""
from .contracts import OwnedFault
from .production_native import native_invocation, resource_functions, scoped_request
from .resolver_native import bind, call, compare, const, get, record, require, var


def alignment_policy(profile, observation):
    desired = profile.get("native_music_alignment", {})
    if not isinstance(desired, dict):
        raise OwnedFault("invalid_resource_profile", "Musical alignment policy must be a typed record")
    values = {
        "maximumAnchors": desired.get("maximumAnchors", 128),
        "maximumRegions": desired.get("maximumRegions", 512),
        "maximumSystems": desired.get("maximumSystems", 24),
        "maximumAcousticObservations": observation["maximumFrames"],
        "maximumAnchorOnsetErrorSamples": desired.get("maximumAnchorOnsetErrorSamples", observation["frameSamples"]),
        "minimumSegmentFrames": desired.get("minimumSegmentFrames", 3),
    }
    if any(type(value) is not int or value <= 0 for value in values.values()):
        raise OwnedFault("invalid_resource_profile", "Musical alignment needs finite positive native evidence bounds")
    return {**values, "maximumSelectionResidualSamples": desired.get("maximumSelectionResidualSamples", observation["hopSamples"]),
        "minimumAnnotatedPitchClassMass": desired.get("minimumAnnotatedPitchClassMass", 0.6),
        "minimumPitchedPeakSupport": desired.get("minimumPitchedPeakSupport", 0.001)}


def alignment_contract(operation):
    from ..knowledge_providers import ordinary_contract
    c = ordinary_contract("sound", operation,
        ["audio", "audioSha256", "track", "annotations", "annotationSha256"],
        ["alignment", "reconstructionEvidence", "source"], nullable=["track"])
    c["outputs"]["reconstructionEvidence"].update(semantic_id="asterion:artist/source-bound-grammar-observations",
        native_type="asterion:native-reconstruction-evidence")
    return c


def bridge_program(namespace, plan, operations):
    entries = {name: operations[operation] for name, operation in plan["entries"].items()}
    inputs = {"op":"input", "path":""}
    audio = get(inputs, "/audio")
    annotations = get(inputs, "/annotations")
    audio_digest = get(inputs, "/audioSha256")
    annotation_digest = get(inputs, "/annotationSha256")
    raw = get(var("sidecar"),"/bytes")
    verified = {"op":"bytes.sha256","value":raw}
    observer_revision = {"op":"digest","domain":"original-music-observation-revision/v1","value":record(
        namespace=get(var("observed"),"/namespace"),revision=get(var("observed"),"/revision"),
        actualKernel=get(var("observed"),"/mechanism"),body=get(var("observed"),"/receipt/body"))}
    body = bind([
        ("sidecarMetadata",get({"op":"native.query","request":scoped_request(annotations,operation=const("resourceInfo"),
            id=get(annotations,"/object"))},"/info")),
        ("sidecarAdmission",require({"op":"and","items":[
            compare("eq",get(var("sidecarMetadata"),"/sha256"),annotation_digest),
            compare("ne",annotation_digest,audio_digest),
            compare("gt",get(var("sidecarMetadata"),"/size"),const(0)),
            compare("le",get(var("sidecarMetadata"),"/size"),const(plan["maximum_annotation_bytes"]))]},
            const(True),"independent-annotation-revision-and-bounded-extent")),
        ("sidecar",call("read_resource",annotations)),
        ("sidecarVerified",require(compare("eq",verified,annotation_digest),const(True),"exact-annotator-provided-media")),
        ("decoded",get(native_invocation(namespace,entries["annotations"],record(bytes=raw)),"/result/value")),
        ("observed",native_invocation(namespace,entries["observer"],record(resource=audio,originalSha256=audio_digest,
            track=get(inputs,"/track",None),selectPulseHypothesis=const(None)))),
        ("actualAudio",require(compare("eq",get(var("observed"),"/result/source/sha256"),audio_digest),
            get(var("observed"),"/result/source"),"actual-raw-audio-observer-pin")),
        ("alignment",get(native_invocation(namespace,entries["align"],record(
            observation=get(var("observed"),"/result/observation"),annotations=var("decoded"),
            audioSha256=audio_digest,audioTrack=get(var("actualAudio"),"/track",None),annotationSha256=annotation_digest,
            audioRoot=get(audio,"/object"),annotationRoot=get(annotations,"/object"),
            observationRevision=observer_revision)),"/result/alignment")),
    ], record(alignment=var("alignment"),reconstructionEvidence=get(var("alignment"),"/reconstructionEvidence"),
        source=record(audio=var("actualAudio"),annotations=record(handle=annotations,sha256=annotation_digest,
            size=get(var("sidecarMetadata"),"/size"),scope=const("independently-supplied-score-annotation")),
            interpretation=const("no-transcription-or-taxonomy-authority"),observerReceipt=get(var("observed"),"/receipt"))))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":resource_functions(),"body":body}
