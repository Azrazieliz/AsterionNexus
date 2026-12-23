"""Portable E09 perception of actual scoped image/audio/video/mesh/text bytes.

Every selected source extent is covered by explicit windows. Padding is marked
as a conditioning view and never represented as observed source data. Source
bytes, coordinate frames, time positions, uncertainty and native decoded state
remain independently reachable by the eventual construction mechanisms.
"""
from __future__ import annotations

import math

from .contracts import OwnedFault
from .closure_native import tree_functions
from .resolver_native import const, var, record, array, get, at, bind, call, compare, branch, map_, concat, merge, require, function
from .production_native import length, integer, native_invocation, value_functions, resource_functions
from .construction_native import and_, range_, fold, native_functions, flat
from .image_window_native import image_window_functions
from .audio_window_native import audio_window_functions
from .video_window_native import video_window_functions


def product(values):
    result = const(1)
    for value in values: result = integer("mul", result, value)
    return result


def window_functions(extent):
    if not extent or any(type(value) is not int or value <= 0 for value in extent):
        raise OwnedFault("invalid_observation_profile", "Owned source windows need their actual positive tensor extent")
    rank = len(extent)
    source_shape = get(var("source"), "/shape")
    source_axes = [at(source_shape, const(index+1)) for index in range(rank)]
    counts = [integer("div", integer("add", size, const(target-1)), const(target)) for size, target in zip(source_axes, extent)]
    coordinates = [integer("rem", integer("div", var("index"), product([const(value) for value in extent[axis+1:]])), const(extent[axis])) for axis in range(rank)]
    start = [integer("mul", integer("rem", integer("div", var("window"), product(counts[axis+1:])), counts[axis]), const(extent[axis])) for axis in range(rank)]
    positions = [integer("add", at(var("start"), const(axis)), coordinates[axis]) for axis in range(rank)]
    valid_extent = []
    for axis, (size, target) in enumerate(zip(source_axes, extent)):
        end = integer("add", at(var("start"), const(axis)), const(target))
        valid_extent.append(branch(compare("lt", end, size), const(target), integer("sub", size, at(var("start"), const(axis)))))
    offset = const(0)
    for size, position in zip(source_axes, positions): offset = integer("add", integer("mul", offset, size), position)
    inside = and_(*(compare("lt", position, size) for position, size in zip(positions, source_axes)))
    return {
        "observation.window-count":function(["source"], require(and_(compare("eq", at(source_shape, const(0)), const(1)),
            compare("eq", length(source_shape), const(rank+1))), product(counts), "actual-source-window-rank")),
        "observation.window":function(["source", "window"], bind([
            ("start", array(*start)),
            ("valid", array(*valid_extent)),
            ("values", map_(range_(const(math.prod(extent))), "index", branch(inside, at(get(var("source"), "/values"), offset), const(0.0)))),
        ], record(tensor=record(shape=const([1,*extent]), values=var("values"), dtype=get(var("source"), "/dtype", "f32")),
            selection=record(start=var("start"), validExtent=var("valid"), viewExtent=const(list(extent)), sourceShape=source_shape,
                paddingIsObserved=const(False), coordinateSystem=const("original-source-index"))))),
    }


def observation_program(namespace, plan, operations):
    modality = plan["modality"]
    if modality not in ("image", "audio", "video", "geometry", "text"):
        raise OwnedFault("invalid_observation_profile", "Owned source modality has no actual acquired mechanism")
    entries = {name:operations[operation] for name,operation in plan["entries"].items()}
    inputs = {"op":"input", "path":""}
    handle = get(inputs, "/resource")
    functions = {**value_functions(), **tree_functions(), **resource_functions()}
    if modality == "geometry": functions.update(native_functions(namespace, plan, entries))
    if modality in ("image", "audio", "video"): functions.update(window_functions(plan["source_extent"]))
    native_metadata = get(var("decoded_source"), "/native", {})
    if modality == "video":
        native_metadata = var("video_metadata")
    sample_source = record(handle=handle, sha256=get(var("read"), "/metadata/sha256"), mime=get(var("read"), "/metadata/mime"),
        bytes=get(var("read"), "/metadata/size"), modality=const(modality), nativeMetadata=native_metadata,
        decodedSourceSha256=get(var("decoded_source"), "/sourceSha256", None), embeddedImage=get(inputs, "/embeddedImage", None))
    actual_bytes = get(var("read"), "/bytes")
    if modality == "image":
        embedded = bind([
            ("geometry", get(native_invocation(namespace, entries["geometry_decode"], record(bytes=actual_bytes)), "/result")),
            ("image", at(get(var("geometry"), "/images"), get(inputs, "/embeddedImage"))),
        ], require(and_(compare("eq", get(var("image"), "/index"), get(inputs, "/embeddedImage")),
            compare("eq", get(var("image"), "/state"), const("materialized"))), get(var("image"), "/bytes"), "actual-acquired-embedded-source-image"))
        actual_bytes = branch(compare("eq", get(inputs, "/embeddedImage", None), const(None)), actual_bytes, embedded)
    direct_image = compare("eq", get(inputs, "/embeddedImage", None), const(None))
    if modality == "image":
        functions.update(image_window_functions(plan))
    elif modality == "audio":
        functions.update(audio_window_functions(plan))
    elif modality == "video":
        functions.update(video_window_functions(plan))
    bounded_read = call("read_resource_bounded", handle, const(plan["maximum_source_bytes"]))
    prefix = [
        ("read", branch(direct_image, call("image.describe", handle), bounded_read) if modality == "image" else
            call("audio.describe", handle, get(inputs, "/track", None)) if modality == "audio" else
            call("video.describe", handle, get(inputs, "/track", None), get(inputs, "/schedule", None)) if modality == "video" else bounded_read),
        ("extent", require(compare("le", get(var("read"), "/metadata/size"), const(plan["maximum_source_bytes"])), const(True), "actual-source-bytes-within-observation-grant")),
        ("decoded_source", branch(direct_image, var("read"), get(native_invocation(namespace, entries["decode"], record(bytes=actual_bytes)), "/result")) if modality == "image" else get(native_invocation(namespace, entries["decode"], record(bytes=actual_bytes,
            **({"track":get(inputs, "/track", None)} if modality in ("audio", "video") else {}),
            **({"schedule":get(inputs, "/schedule", None)} if modality == "video" else {}),
            **({"sourceMime":get(var("read"), "/metadata/mime")} if modality == "text" else {}))), "/result") if modality not in ("audio", "video") else var("read")),
    ]
    if modality == "video":
        prefix.append(("video_metadata", call("video.evidence-metadata", get(var("decoded_source"), "/native"),
            get(var("decoded_source"), "/metadataDigest"))))
    interpret = bind([
        ("selected", call("choose", var("decoded"), get(inputs, "/seed"), get(inputs, "/deterministic", True))),
        ("value", call("tree.decode", get(var("selected"), "/value"))),
    ], record(native=var("value"), source=sample_source, selection=var("selection"),
        sourceRevision=get(inputs, "/revision"), evidence=get(inputs, "/evidence"),
        epistemic=const("owned-inferred-from-observed-source"), uncertainty=get(var("value"), "/uncertainty", []),
        calibration=const(plan["calibration"]), claimsCanonicalTruth=const(False)))
    if modality in ("image", "audio", "video"):
        field = {"image":"pixels", "audio":"audio", "video":"frames"}[modality]
        prefix.extend([
            ("source", get(var("decoded_source"), "/"+field)),
            ("count", call("observation.window-count", var("source"))),
            ("complete", require(compare("le", var("count"), const(plan["maximum_windows"])), const(True), "complete-source-observation-needs-admitted-window-frontier")),
        ])
        clock = (get(var("window_value"), "/clock") if modality == "video" else
            record(positions=get(var("decoded_source"), "/positions", None), durations=get(var("decoded_source"), "/durations", None)))
        observed = map_(range_(var("count")), "window", bind([
            ("window_value", branch(direct_image, call("image.window", handle, var("decoded_source"), var("window")),
                call("observation.window", var("source"), var("window"))) if modality == "image" else
                call(modality+".window", handle, var("decoded_source"), var("window"))),
            ("selection", merge(get(var("window_value"), "/selection"), merge(clock, record(
                sampleRate=get(var("decoded_source"), "/sampleRate", None),
                nativeWindow=get(var("window_value"), "/native", None))))),
            ("encoded", get(native_invocation(namespace, entries["context"], record(captured_context=record(source=sample_source, selection=var("selection"), objective=get(inputs, "/objective")))), "/result")),
            ("features", get(native_invocation(namespace, entries["features"], record(media=get(var("window_value"), "/tensor"))), "/result/outputs/context")),
            ("context", record(shape=const([1,plan["decoder_context_capacity"],plan["context_width"]]),
                values=concat(get(var("encoded"), "/context/values"), get(var("features"), "/values")))),
            ("mask", record(shape=const([1,1,1,plan["decoder_context_capacity"]]),
                values=concat(get(var("encoded"), "/mask/values"), const([1.0]*plan["feature_count"])))),
            ("decoded", get(native_invocation(namespace, entries["observe"], record(context_tensor=var("context"), context_mask=var("mask"))), "/result")),
        ], interpret))
    elif modality == "geometry":
        native_geometry = record(parts=get(var("decoded_source"), "/parts"), nodes=get(var("decoded_source"), "/nodes"),
            skins=get(var("decoded_source"), "/skins"), animations=get(var("decoded_source"), "/animations"), document=get(var("decoded_source"), "/document"),
            images=map_(get(var("decoded_source"), "/images"), "image", record(index=get(var("image"), "/index"), mime=get(var("image"), "/mime", None),
                sha256=get(var("image"), "/sha256", None), uri=get(var("image"), "/uri", None), state=get(var("image"), "/state"))))
        prefix.extend([
            ("encoded", get(native_invocation(namespace, entries["context"], record(captured_context=record(source=sample_source, objective=get(inputs, "/objective")))), "/result")),
            ("native_context", call("construction.context", native_geometry, get(var("encoded"), "/context"), get(var("encoded"), "/mask"))),
            ("selection", record(nativeGeometry=native_geometry, exactSource=handle)),
            ("decoded", get(native_invocation(namespace, entries["observe"], record(context_tensor=get(var("native_context"), "/context"), context_mask=get(var("native_context"), "/mask"))), "/result")),
        ])
        textures = flat(map_(get(var("decoded_source"), "/images"), "image", branch(compare("eq", get(var("image"), "/state"), const("materialized")),
            get(native_invocation(namespace, entries["texture_observe"], record(resource=handle, objective=get(inputs, "/objective"),
                evidence=get(inputs, "/evidence"), seed=get(inputs, "/seed"), revision=get(inputs, "/revision"), deterministic=get(inputs, "/deterministic", True),
                embeddedImage=get(var("image"), "/index"), track=const(None), schedule=const(None))), "/result/observations"),
            array(record(source=sample_source, selection=var("image"), epistemic=const("external-dependency-not-acquired"),
                native=const(None), uncertainty=array(record(reason=const("Actual external texture bytes are not acquired"))), claimsCanonicalTruth=const(False))))))
        observed = concat(array(interpret), textures)
    else:
        prefix.extend([
            ("exact_text_original", require(branch(compare("eq",get(var("decoded_source"),"/sourceSha256",None),const(None)),const(True),
                compare("eq",get(var("decoded_source"),"/sourceSha256"),get(var("read"),"/metadata/sha256"))),
                const(True),"decoded-document-projection-must-bind-the-exact-signed-original")),
            ("selection", record(text=get(var("decoded_source"), "/text"), start=const(0), end=length(get(var("decoded_source"), "/text")),
                units=const("Unicode scalar positions"), documentCoverage=get(var("decoded_source"),"/native/documentCoverage",None))),
            ("decoded", get(native_invocation(namespace, entries["observe"], record(captured_context=record(source=sample_source,
                nativeText=get(var("decoded_source"), "/text"), objective=get(inputs, "/objective")))), "/result")),
        ])
        observed = array(interpret)
    body = bind(prefix+[("observations", observed)], record(observations=var("observations"), source=sample_source,
        sourceRevision=get(inputs, "/revision"), state=const("unaccepted-observations"), sourceBytesPreserved=const(True),
        completeSourceCoverage=const(True), canonicalWrite=const(False), receiverAdaptation=const(False)))
    return {"schema":"asterion.program/1", "numericPolicy":"strict-reference-v1", "functions":functions, "body":body}
