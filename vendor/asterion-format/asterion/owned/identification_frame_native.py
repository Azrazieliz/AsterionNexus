"""A separate signed E08 sampled-frame observation of authenticated video.

The acquired still-image context and perception graph are actually invoked
on the native decoder's source-bound frame projection. The resulting raw
logits/features/masks are intentionally NOT calibrated semantic acceptance,
a whole-image Recognition result, a character identification, or a full-video
classification. Region measurement takes a separate explicit observed-region
policy; an image-domain threshold cannot manufacture video-domain authority.
"""
from .contracts import OwnedFault
from .resolver_native import const, var, record, array, get, at, bind, compare, branch, require
from .production_native import length, native_invocation, scoped_request
from .identification_default import acquired_default_taxonomy


def frame_perception_program(namespace, plan, operations):
    if plan["source_conditioning_channels"] != 4 or len(plan["extent"]) != 2:
        raise OwnedFault("incompatible_frame_projection", "The actual acquired perception graph must admit the native RGBA frame")
    entries = {name: operations[operation] for name, operation in plan["entries"].items()}
    taxonomy = acquired_default_taxonomy(plan["default_taxonomy"])["taxonomy"]
    inputs = {"op": "input", "path": ""}
    source = var("source")
    limits = get(inputs, "/resourceLimits")
    frame = get(inputs, "/frame")
    bound = {field: get(limits, "/" + field) for field in (
        "maximumSourceBytes", "maximumFrames", "maximumPixels", "maximumFramePixels",
        "maximumMetadataBytes", "maximumEncodedFrameBytes")}
    def query(operation, **fields):
        return {"op": "native.query", "request": scoped_request(source,
            operation=const(operation), id=get(source, "/object"), frame=frame, **bound, **fields)}
    witness = get(var("conditioned"), "/frameWitness")
    measurement = get(inputs, "/regionMeasurement", None)
    projected = get(var("conditioned"), "/observation/projection")
    # Use the actual acquired context and perception closure, not another
    # conventional model or a fabricated semantic reading. Raw graph output
    # retains the exact sampler/valid-canvas metadata beside the witness.
    body = bind([
        ("sources", get(inputs, "/nativeInputs/source")),
        ("source", require(compare("eq", length(var("sources")), const(1)),
                           at(var("sources"), const(0)), "one-exact-original-video")),
        ("conditioned", query("conditionVideoFrame", projectionExtent=const(plan["extent"]))),
        ("frame_proof", require(
            {"op": "and", "items": [
                compare("eq", get(var("conditioned"), "/schema"), const("asterion.video-frame-observation/1")),
                compare("eq", get(witness, "/originalSha256"), get(source, "/sha256")),
                compare("eq", get(witness, "/completeSelectedFrameCoverage"), const(True)),
                compare("eq", get(witness, "/wholeVideoCoverage"), const(False)),
                compare("eq", get(var("conditioned"), "/ordinaryImageOriginal"), const(False))]},
            witness, "actual-authenticated-selected-frame")),
        ("encoded", get(native_invocation(namespace, entries["context"], record(captured_context=record(
            instruction=get(inputs, "/instruction"), canonicalFamilies=const(taxonomy["families"]),
            canonicalTerms=const(taxonomy["terms"])))), "/result")),
        ("perception", get(native_invocation(namespace, entries["perception"],
            record(image=projected, native=get(var("encoded"), "/context"))), "/result/outputs")),
        ("measured", branch(compare("eq", measurement, const(None)), const(None),
            bind([("actual", query("measureVideoFrameRegions", expectedFrameWitness=var("frame_proof"),
                                  regionMeasurement=measurement))],
                require(compare("eq", get(var("actual"), "/frameWitness"), var("frame_proof")),
                        get(var("actual"), "/observation/measurements"), "same-authenticated-presented-frame")))),
    ], record(state=const("uncalibrated-sampled-frame-observation"), source=source,
        frameWitness=var("frame_proof"), projectionCoordinates=get(var("conditioned"), "/observation/projectionCoordinates"),
        rawPerception=var("perception"), measuredRegions=var("measured"),
        calibration=const("video-frame-domain-not-qualified"), semanticSceneAcceptance=const(False),
        wholeVideoClassification=const(False), identityClaim=const(False), canonicalWrite=const(False)))
    return {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1", "functions": {}, "body": body}
