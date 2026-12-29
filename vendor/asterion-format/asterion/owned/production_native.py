"""Compile derivative-owned production control into actual portable terms.

Each plan binds acquired topology entries, native constraints and conventional
codecs. The generic interpreter supplies no domain model. Produced artifacts
contain actual encoder bytes and retained native construction state.
"""
from __future__ import annotations

from .contracts import OwnedFault
from .resolver_native import const, var, record, array, get, at, bind, call, compare, branch, map_, concat, merge, require, function


def integer(operator, *args):
    return {"op": "integer", "operator": operator, "args": list(args)}


def uuid_functions():
    hexadecimal = const(list("0123456789abcdef"))
    byte = var("byte")
    adjusted = branch(compare("eq", var("index"), const(6)), integer("or", integer("and", byte, const(15)), const(64)),
        branch(compare("eq", var("index"), const(8)), integer("or", integer("and", byte, const(63)), const(128)), byte))
    return {
        "hex_uuid_byte": function(["byte", "index"], bind([("byte", adjusted)], concat(
            branch(compare("in", var("index"), const([4, 6, 8, 10])), const("-"), const("")),
            at(hexadecimal, integer("div", byte, const(16))), at(hexadecimal, integer("rem", byte, const(16)))))),
        "identity": function(["namespace", "seed", "purpose"], bind([
            ("bytes", {"op": "digest", "domain": "owned-production-identity", "bytes": True,
                       "value": record(namespace=var("namespace"), seed=var("seed"), purpose=var("purpose"))}),
            ("uuid", {"op": "fold", "value": {"op": "range", "start": const(0), "end": const(16)},
                "initial": const(""), "itemName": "index", "body": concat(var("acc"), call("hex_uuid_byte", at(var("bytes"), var("index")), var("index")))}),
        ], concat(var("namespace"), const(":"), var("uuid")))),
    }


def native_invocation(namespace, operation, inputs):
    return {"op": "native.invoke", "request": record(namespace=const(namespace), revision=const("self"),
                                                       operation=const(operation), inputs=inputs)}


def scoped_request(handle, **fields):
    """Preserve actual optional scope assertions without inventing their values.

    An omitted lease/generation lets the router use the already admitted exact
    source scope. A supplied value remains an assertion checked by the router;
    null or a fabricated zero must never replace absence.
    """
    entry = var("native_scope_entry")
    selected = {"op": "filter", "value": {"op": "entries", "value": handle}, "itemName": "native_scope_entry",
                "body": {"op": "and", "items": [compare("in", at(entry, const(0)),
                    const(["lease", "lease_epoch", "generation", "selector", "binding"])), compare("ne", at(entry, const(1)), const(None))]}}
    return merge({"op": "object", "entries": selected},
                 record(namespace=get(handle, "/namespace"), revision=get(handle, "/revision"), **fields))


def resource_functions(*,with_preflight=False):
    handle = var("handle")
    def request(operation, **fields):
        return {"op": "native.query", "request": scoped_request(handle, operation=const(operation), id=get(handle, "/object"), **fields)}
    info = var("info")
    chunk = var("chunk")
    same = {"op": "and", "items": [
        compare("eq", get(chunk, "/resource"), get(handle, "/object")),
        compare("eq", get(chunk, "/namespace"), get(handle, "/namespace")),
        compare("eq", get(chunk, "/revision"), get(var("description"), "/revision")),
        compare("eq", get(chunk, "/sha256"), get(info, "/sha256")),
        compare("eq", get(chunk, "/mime"), get(info, "/mime")),
        compare("eq", get(chunk, "/start"), var("start")),
        compare("eq", get(chunk, "/end"), var("end")),
        compare("eq", {"op":"bytes.length","bytes":get(chunk,"/bytes")}, integer("sub", var("end"), var("start")))]}
    # Non-streaming consumers must pre-admit the entire original *before*
    # concatenating even the first slice, and verify the actual assembled hash.
    functions = {
        "resource.read-with-info": function(["handle", "description", "maximum"], bind([
            ("info", get(var("description"), "/info")),
            ("resource_pin", require({"op":"and","items":[
                compare("eq",get(var("description"),"/namespace"),get(handle,"/namespace")),
                compare("ne",get(var("description"),"/revision"),const("self")),
                branch(compare("eq",get(handle,"/revision"),const("self")),const(True),
                    compare("eq",get(var("description"),"/revision"),get(handle,"/revision")))]},
                record(namespace=get(var("description"),"/namespace"),revision=get(var("description"),"/revision"),
                    object=get(handle,"/object"),sha256=get(info,"/sha256")),
                "resolved-exact-signed-original-resource-locator")),
            ("size", require(compare("le", get(info, "/size"), var("maximum")), get(info, "/size"), "original-source-extent-preflight")),
            ("count", integer("div", integer("add", var("size"), const((1 << 20) - 1)), const(1 << 20))),
            ("bytes", {"op": "bytes.concat", "parts": map_(
                {"op": "range", "start": const(0), "end": var("count")}, "index", bind([
                    ("start", integer("mul", var("index"), const(1 << 20))),
                    ("end", branch(compare("lt", integer("add", var("start"), const(1 << 20)), var("size")),
                                   integer("add", var("start"), const(1 << 20)), var("size"))),
                    ("chunk", request("readResource", start=var("start"), end=var("end"))),
                ], require(same, get(chunk, "/bytes"), "authenticated-original-resource-range")))}),
        ], require({"op":"and","items":[compare("eq", {"op":"bytes.length","bytes":var("bytes")},var("size")),
            compare("eq",{"op":"bytes.sha256","bytes":var("bytes")},get(info,"/sha256"))]},
            record(bytes=var("bytes"), metadata=info, handle=handle, resourcePin=var("resource_pin")), "authenticated-complete-original-resource"))),
        "read_resource_bounded": function(["handle", "maximum"], call("resource.read-with-info", handle, request("resourceInfo"), var("maximum"))),
        "read_resource": function(["handle"], bind([("description", request("resourceInfo"))],
            call("resource.read-with-info", handle, var("description"), get(var("description"), "/info/size")))),
    }
    admitted=var("admittedInfo")
    functions["resource.read-identified-original"]=function(["handle","maximum","admittedInfo"],
        require({"op":"and","items":[compare("gt",var("maximum"),const(0)),
                compare("gt",get(admitted,"/info/size"),const(0))]},
            call("resource.read-with-info",handle,admitted,var("maximum")),"actual-positive-original-resource-extent"))
    functions["read_animation_original"]=function(["handle"],bind([("admittedInfo",request("resourceInfo"))],
        call("resource.read-identified-original",handle,get(admitted,"/info/size"),admitted)))
    functions["read_bounded_animation_original"]=function(["handle","maximum"],
        call("resource.read-identified-original",handle,var("maximum"),request("resourceInfo")))
    if with_preflight:
        functions["read_bounded_preflight_original"]=function(["handle","maximum","admittedInfo"],
            call("resource.read-identified-original",handle,var("maximum"),admitted))
    return functions


def bounded_image_codec(mime):
    """One native-codec admission expression shared by direct and tiled producers."""
    choices=(("image/png","png"),("image/jpeg","jpeg"),("image/webp","webp"),("image/gif","gif"),("image/bmp","bmp"),("image/x-ms-bmp","bmp"),("image/tiff","tiff"))
    result=require(compare("eq",mime,const(choices[-1][0])),const(choices[-1][1]),
                   "admitted-bounded-original-image-codec")
    for media_type,codec in reversed(choices[:-1]):
        result=branch(compare("eq",mime,const(media_type)),const(codec),result)
    return result


def bounded_image_projection(handle, plan, *, extent=None, channels=None, maximum_pixels=None, window=None, exact_origin=None, linear_source=False,
                             full_sample_precision=False):
    """Generic source projection through the existing immutable resource grant.

    This constructs a portable native-program expression, not a host-side
    image decoder. Original media is retained; no complete compressed JSON
    value or decoded source canvas is needed for a bounded condition.
    """
    height,width=plan["extent"][-2:]
    extent=[width,height] if extent is None else extent
    channels=plan["source_conditioning_channels"] if channels is None else channels
    maximum_pixels=plan["maximum_source_pixels"] if maximum_pixels is None else maximum_pixels
    def request(operation, **fields):
        return {"op":"native.query","request":scoped_request(handle,operation=const(operation),id=get(handle,"/object"),**fields)}
    mime=get(var("bounded_image_info"),"/mime")
    codec=bounded_image_codec(mime)
    return bind([
        ("bounded_image_info",get(request("resourceInfo"),"/info")),
        ("bounded_image_codec",codec),
    ],request("conditionImage",codec=var("bounded_image_codec"),maximumSourceBytes=const(plan["maximum_source_bytes"]),
        maximumPixels=const(maximum_pixels),conditioningExtent=extent if isinstance(extent,dict) else const(extent),
        conditioningChannels=const(channels),window=const(None) if window is None else window,
        **({"mode":const("exact-source-tile"),"origin":exact_origin,"linearSourcePixels":const(linear_source)} if exact_origin is not None else {}),
        **({"fullSamplePrecision":const(True) if exact_origin is not None else compare("eq",var("bounded_image_codec"),const("png"))}
           if full_sample_precision else {})))


def bounded_artwork_original(handle, plan):
    """E04 fixed source raster from authenticated ranges, retaining its exact locator."""
    height,width=plan["extent"][-2:]
    channels=plan["artwork_profile"]["channels"]
    def query(operation, **fields):
        return {"op":"native.query","request":scoped_request(handle,operation=const(operation),id=get(handle,"/object"),**fields)}
    description=var("artwork_description")
    info=get(description,"/info")
    decoded=var("artwork_decoded")
    pin=record(namespace=get(description,"/namespace"),revision=get(description,"/revision"),
        object=get(handle,"/object"),sha256=get(info,"/sha256"))
    return bind([
        ("artwork_description",query("resourceInfo")),
        ("artwork_pin",require({"op":"and","items":[
            compare("eq",get(description,"/namespace"),get(handle,"/namespace")),
            compare("ne",get(description,"/revision"),const("self")),
            branch(compare("eq",get(handle,"/revision"),const("self")),const(True),
                compare("eq",get(description,"/revision"),get(handle,"/revision")))]},
            pin,"resolved-exact-signed-original-resource-locator")),
        ("artwork_decoded",query("conditionImage",mode=const("native-artwork-canvas"),
            codec=bounded_image_codec(get(info,"/mime")),maximumSourceBytes=const(plan["max_input_bytes"]),
            maximumPixels=const(width*height),conditioningExtent=const([width,height]),conditioningChannels=const(channels))),
    ],require({"op":"and","items":[
        compare("eq",get(decoded,"/sourceSha256"),get(var("artwork_pin"),"/sha256")),
        compare("eq",get(decoded,"/pixels/shape"),const([1,channels,height,width]))]},
        record(decoded=decoded,resourcePin=var("artwork_pin")),"actual-decoded-artwork-binds-signed-original-bytes"))


def length(value):
    return {"op": "length", "value": value}


def arithmetic(operator, *values):
    return {"op": "arithmetic", "operator": operator, "args": list(values)}


def value_functions():
    """Representation-only operations; learned choices stay in owned models."""
    return {
        "padded_tokens": function(["tokens", "capacity"], require(compare("le", length(var("tokens")), var("capacity")),
            record(shape=array(const(1), var("capacity")), values=map_({"op": "range", "start": const(0), "end": var("capacity")}, "i",
                branch(compare("lt", var("i"), length(var("tokens"))), at(var("tokens"), var("i")), const(0)))), "token-capacity-requires-resume")),
        "choose": function(["decoded", "seed", "deterministic"], bind([
            ("values", require(get(var("decoded"), "/complete"), get(var("decoded"), "/values"), "decode-frontier-incomplete")),
            ("values", require(compare("gt", length(var("values")), const(0)), var("values"), "no-valid-owned-construction")),
            ("values", require(branch(var("deterministic"), compare("eq", length(var("values")), const(1)), const(True)), var("values"), "ambiguous-owned-construction")),
            ("random", get({"op": "random", "seed": var("seed"), "stream": "owned-structural-choice", "shape": const([1]), "distribution": "uniform"}, "/values")),
            ("index", {"op": "fold", "value": {"op": "range", "start": const(0), "end": length(var("values"))}, "itemName": "i", "initial": const(0),
                       "body": branch(compare("ge", at(var("random"), const(0)), arithmetic("div", var("i"), length(var("values")))), var("i"), var("acc"))}),
        ], at(var("values"), var("index")))),
    }


def native_result(profile, namespace, plan, *, payload, construction, encoded=None, format_=None, medium=None,
                  alternate_exports=(), acquisition_state=None):
    inputs = {"op": "input", "path": ""}
    values = [
        ("identity_scope", record(operation=const(plan["operation"]), revision=get(inputs, "/revision"), input=inputs)),
        ("output_id", call("identity", const(namespace), get(inputs, "/seed"), record(scope=var("identity_scope"), role=const("output")))),
        ("construction_id", call("identity", const(namespace), get(inputs, "/seed"), record(scope=var("identity_scope"), role=const("construction")))),
    ]
    payload = merge(payload, record(role=const("executable.results"), construction=var("construction_id"),
        title=get(inputs, "/instruction", plan.get("output_title", "")), acquisitionState=const("trained_candidate") if acquisition_state is None else acquisition_state))
    artifacts = const([])
    exports = const([])
    if encoded is not None:
        values.append(("artifact_id", call("identity", const(namespace), get(inputs, "/seed"), record(scope=var("identity_scope"), role=const("artifact")))))
        dynamic_format = isinstance(format_, dict)
        filename = concat(const("Asterion-output."), format_) if dynamic_format else const(plan.get("filename", "Asterion-output." + format_))
        exports = array(record(format=format_ if dynamic_format else const(format_), resource=var("artifact_id"), filename=filename))
        if not plan.get("independent_native_mesh_view"):
            payload = merge(payload, record(resource=var("artifact_id"), mime=get(encoded, "/mime")))
        artifacts = array(record(id=var("artifact_id"), bytes=get(encoded, "/bytes"), mime=get(encoded, "/mime"),
                                 sha256=get(encoded, "/sha256"), filename=filename, construction=var("construction_id")))
    for index, (extension, alternate) in enumerate(alternate_exports):
        identifier = "alternate_resource_" + str(index)
        values.append((identifier, call("identity", const(namespace), get(inputs, "/seed"),
            record(scope=var("identity_scope"), role=const("alternate-export"), format=const(extension)))))
        filename = const("Asterion-output." + extension)
        exports = concat(exports, array(record(format=const(extension), resource=var(identifier), filename=filename)))
        artifacts = concat(artifacts, array(record(id=var(identifier), bytes=get(alternate, "/bytes"), mime=get(alternate, "/mime"),
            sha256=get(alternate, "/sha256"), filename=filename, construction=var("construction_id"))))
    if encoded is not None or alternate_exports:
        payload = merge(payload, record(exports=exports))
    objects=array(
        record(id=var("output_id"),kind=const("Object"),type=const(medium or "owned:" + profile + "-result"),payload=payload),
        record(id=var("construction_id"),kind=const("Object"),type=const("owned:" + profile + "-construction"),payload=construction))
    if profile=="E03" and encoded is not None and plan.get("kind") in {
            "native-editable-surface","native-editable-stereo-surface","native-editable-character-surface",
            "native-editable-depth-task","native-editable-axis-assembly"}:
        values.append(("scene_reference_id",call("identity",const(namespace),get(inputs,"/seed"),
            record(scope=var("identity_scope"),role=const("editable-native-scene-reference")))))
        objects=concat(objects,array(record(id=var("scene_reference_id"),kind=const("Object"),
            type=const("owned:E03-editable-scene-reference"),payload=record(title=get(inputs,"/instruction",""),
                construction=var("construction_id"),producer=const(plan["operation"]),representation=const("editable-metric-scene")))))
    return bind(values,record(artifacts=artifacts,objects=objects,
        outputs=array(var("output_id")),construction=var("construction_id"),state=const("unaccepted-candidate")))


def audio_program(profile, namespace, plan, operations):
    if profile != "E05":
        raise OwnedFault("incompatible_plan", "Owned score/waveform controller requires Sound")
    entries = {name: operations[operation] for name, operation in plan["entries"].items()}
    required = {"context", "structure", "structure_context", "flow", "codec", "export"}
    if not required <= entries.keys():
        raise OwnedFault("incomplete_plan", "Sound lacks actual owned structural/field/codec mechanisms")
    inputs = {"op": "input", "path": ""}
    selected = var("selected")
    values = [
        ("encoded", get(native_invocation(namespace, entries["context"], record(text=get(inputs, "/instruction"))), "/result")),
        ("decoded", get(native_invocation(namespace, entries["structure"], record(context_tensor=get(var("encoded"), "/context"), context_mask=get(var("encoded"), "/mask"))), "/result")),
        ("selected", call("choose", var("decoded"), get(inputs, "/seed"), get(inputs, "/deterministic", False))),
        ("score", get(selected, "/value")),
        ("tokens", call("padded_tokens", get(selected, "/tokens"), const(plan["structure_capacity"]))),
        ("condition", get(native_invocation(namespace, entries["structure_context"], record(tokens=var("tokens"), native=get(var("encoded"), "/context"), native_mask=get(var("encoded"), "/mask"))), "/result/outputs")),
        ("initial", {"op": "random", "seed": get(inputs, "/seed"), "stream": "owned-sound-flow", "shape": const(plan["latent_shape"]), "distribution": "normal"}),
        ("latent", get(native_invocation(namespace, entries["flow"], record(state=var("initial"), native=get(var("condition"), "/context"),
             native_mask=get(var("condition"), "/mask"), time=const({"shape": [1], "values": [0]}))), "/result/outputs/state")),
        ("audio", get(native_invocation(namespace, entries["codec"], record(latent=var("latent"))), "/result/outputs/media")),
        ("encoded_output", get(native_invocation(namespace, entries["export"], record(media=var("audio"))), "/result")),
    ]
    construction = record(score=var("score"), tokens=get(selected, "/tokens"), latent=var("latent"), audio=var("audio"),
        seed=get(inputs, "/seed"), source_revision=get(inputs, "/revision"), ownedOperations=const(entries), empiricalAcceptance=const("pending"))
    body = bind(values, native_result(profile, namespace, plan, payload=record(sampleRate=const(plan["sample_rate"]), samples=const(plan["samples"]), score=var("score")),
        construction=construction, encoded=var("encoded_output"), format_="wav", medium="media:audio"))
    return {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1", "functions": {**uuid_functions(), **value_functions()}, "body": body}


def text_program(profile, namespace, plan, operations):
    from .document_exports import selected_export as document_export
    if profile != "E07":
        raise OwnedFault("incompatible_plan", "Owned document controller requires Writing")
    entries = {name: operations[operation] for name, operation in plan["entries"].items()}
    if not {"context", "plan", "plan_context", "document", "export"} <= entries.keys():
        raise OwnedFault("incomplete_plan", "Writing lacks actual owned plan/realization/codec mechanisms")
    inputs = {"op": "input", "path": ""}
    values = [
        ("encoded", get(native_invocation(namespace, entries["context"], record(text=get(inputs, "/instruction"))), "/result")),
        ("planned", get(native_invocation(namespace, entries["plan"], record(context_tensor=get(var("encoded"), "/context"), context_mask=get(var("encoded"), "/mask"))), "/result")),
        ("plan", call("choose", var("planned"), get(inputs, "/seed"), get(inputs, "/deterministic", False))),
        ("plan_tokens", call("padded_tokens", get(var("plan"), "/tokens"), const(plan["plan_capacity"]))),
        ("condition", get(native_invocation(namespace, entries["plan_context"], record(tokens=var("plan_tokens"), native=get(var("encoded"), "/context"), native_mask=get(var("encoded"), "/mask"))), "/result/outputs")),
        ("documents", get(native_invocation(namespace, entries["document"], record(context_tensor=get(var("condition"), "/context"), context_mask=get(var("condition"), "/mask"))), "/result")),
        ("document", call("choose", var("documents"), record(seed=get(inputs, "/seed"), plan=get(var("plan"), "/value")), get(inputs, "/deterministic", False))),
        ("text", get(var("document"), "/value/text")),
        ("encoded_output", document_export(namespace, entries, inputs, var("text"))),
    ]
    body = bind(values, native_result(profile, namespace, plan, payload=record(text=var("text"), discourse=get(var("plan"), "/value")),
        construction=record(text=var("text"), tokens=get(var("document"), "/tokens"), plan=get(var("plan"), "/value"),
                            planTokens=get(var("plan"), "/tokens"), seed=get(inputs, "/seed"), ownedOperations=const(entries), empiricalAcceptance=const("pending")),
        encoded=var("encoded_output"), format_=get(var("encoded_output"), "/format"), medium="media:text"))
    return {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1", "functions": {**uuid_functions(), **value_functions()}, "body": body}


def voice_program(profile, namespace, plan, operations):
    if profile != "E06":
        raise OwnedFault("incompatible_plan", "Owned phonology/performance controller requires Voice")
    entries = {name: operations[operation] for name, operation in plan["entries"].items()}
    if not {"context", "phonology", "performance", "performance_context", "flow", "codec", "export"} <= entries.keys():
        raise OwnedFault("incomplete_plan", "Voice lacks actual owned pronunciation/performance/waveform closures")
    inputs = {"op": "input", "path": ""}
    capacity = plan["phone_capacity"]
    values = [
        ("text", {"op": "get", "value": inputs, "path": "/transcript", "default": get(inputs, "/instruction")}),
        ("encoded", get(native_invocation(namespace, entries["context"], record(text=var("text"))), "/result")),
        ("decoded", get(native_invocation(namespace, entries["phonology"], record(context_tensor=get(var("encoded"), "/context"), context_mask=get(var("encoded"), "/mask"))), "/result")),
        ("pronunciation", get(call("choose", var("decoded"), get(inputs, "/seed"), const(True)), "/value")),
        ("units", map_(get(var("pronunciation"), "/units"), "unit", require({"op": "and", "items": [
            compare("le", get(var("unit"), "/start"), get(var("unit"), "/end")), compare("le", get(var("unit"), "/end"), length(var("text")))]}, var("unit"), "phonology-text-span"))),
        ("phones", call("padded_tokens", map_(var("units"), "unit", get(var("unit"), "/phone")), const(capacity))),
        ("phone_mask", record(shape=const([1,1,1,capacity]), values=map_({"op": "range", "start": const(0), "end": const(capacity)}, "i", branch(compare("lt", var("i"), length(var("units"))), const(1), const(0))))),
        ("performance", get(native_invocation(namespace, entries["performance"], record(tokens=var("phones"), native=get(var("encoded"), "/context"), native_mask=get(var("encoded"), "/mask"))), "/result/outputs")),
        ("identity_binding", get(inputs, "/voiceIdentity", None)),
        ("identity", branch(compare("eq", var("identity_binding"), const(None)), get(var("performance"), "/acoustic"),
            at(get({"op": "native.invoke", "request": record(namespace=get(var("identity_binding"), "/namespace"), revision=get(var("identity_binding"), "/revision"),
                operation=get(var("identity_binding"), "/operation"), inputs={"op": "object", "entries": array(array(get(var("identity_binding"), "/performanceRole"), var("performance")))})}, "/result"),
                get(var("identity_binding"), "/identityRole")))),
        ("condition", get(native_invocation(namespace, entries["performance_context"], merge(var("performance"),
            record(native=get(var("encoded"), "/context"), native_mask=get(var("encoded"), "/mask"), identity=var("identity"), phone_mask=var("phone_mask")))), "/result/outputs")),
        ("initial", {"op": "random", "seed": get(inputs, "/seed"), "stream": "owned-voice-waveform", "shape": const(plan["latent_shape"]), "distribution": "normal"}),
        ("latent", get(native_invocation(namespace, entries["flow"], record(state=var("initial"), native=get(var("condition"), "/context"), native_mask=get(var("condition"), "/mask"), time=const({"shape": [1], "values": [0]}))), "/result/outputs/state")),
        ("audio", get(native_invocation(namespace, entries["codec"], record(latent=var("latent"))), "/result/outputs/media")),
        ("encoded_output", get(native_invocation(namespace, entries["export"], record(media=var("audio"))), "/result")),
    ]
    body = bind(values, native_result(profile, namespace, plan, payload=record(sampleRate=const(plan["sample_rate"]), samples=const(plan["samples"]),
        transcript=var("text"), pronunciation=var("pronunciation"), performance=var("performance"), identity=var("identity_binding")),
        construction=record(audio=var("audio"), latent=var("latent"), phones=var("phones"), performance=var("performance"), identity=var("identity"),
                            seed=get(inputs, "/seed"), ownedOperations=const(entries), empiricalAcceptance=const("pending")),
        encoded=var("encoded_output"), format_="wav", medium="media:audio"))
    return {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1", "functions": {**uuid_functions(), **value_functions()}, "body": body}


def perception_program(profile, namespace, plan, operations):
    if profile != "E08":
        raise OwnedFault("incompatible_plan", "Owned evidence controller requires Identification")
    from .identification_native import identification_program
    return identification_program(namespace, plan, operations)


def spatial_program(profile, namespace, plan, operations):
    if profile != "E03":
        raise OwnedFault("incompatible_plan", "Owned native surface construction requires 3D Generation")
    entries = {name: operations[operation] for name, operation in plan["entries"].items()}
    if not {"context", "structure", "export"} <= entries.keys():
        raise OwnedFault("incomplete_plan", "Editable 3D construction lacks its owned structural inference/codec")
    inputs = {"op": "input", "path": ""}
    from .construction_native import native_functions, condition_bindings
    functions = {**uuid_functions(), **value_functions(), **native_functions(namespace, plan, entries)}
    values = [
        ("encoded", get(native_invocation(namespace, entries["context"], record(text=get(inputs, "/instruction"))), "/result")),
        *condition_bindings(inputs),
        ("decoded", get(native_invocation(namespace, entries["structure"], record(context_tensor=get(var("encoded"), "/context"), context_mask=get(var("encoded"), "/mask"))), "/result")),
        ("selected", call("choose", var("decoded"), get(inputs, "/seed"), get(inputs, "/deterministic", False))),
        ("asset", get(var("selected"), "/value")),
        ("encoded_output", get(native_invocation(namespace, entries["export"], record(media=var("asset"))), "/result")),
    ]
    body = bind(values, native_result(profile, namespace, plan, payload=merge(var("asset"), record(nativeStateRetained=const(True))),
        construction=record(asset=var("asset"), tokens=get(var("selected"), "/tokens"), seed=get(inputs, "/seed"),
                            nativeConstruction=get(var("construction_context"), "/retained"), ownedOperations=const(entries), empiricalAcceptance=const("pending")),
        encoded=var("encoded_output"), format_="glb", medium="media:mesh"))
    return {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1", "functions": functions, "body": body}


def creator_program(profile, namespace, plan, operations):
    if profile != "E09":
        raise OwnedFault("incompatible_plan", "Owned native construction reasoning requires File Creator")
    decoder = operations[plan["entries"]["construction"]]
    functions = value_functions()
    child = require({"op": "and", "items": [compare("gt", var("child"), var("current")), compare("lt", var("child"), var("count"))]},
        at(var("completed"), integer("sub", integer("sub", var("child"), var("current")), const(1))), "ordered-native-value-reference")
    functions["native_child"] = function(["child", "current", "count", "completed"], child)
    row, kind = var("row"), get(var("row"), "/kind")
    value = branch(compare("eq", kind, const("null")), const(None),
        branch(compare("in", kind, const(["boolean", "integer", "number", "string"])), get(row, "/value"),
        branch(compare("eq", kind, const("array")), map_(get(row, "/items"), "child", call("native_child", var("child"), var("current"), var("count"), var("completed"))),
            require(compare("eq", kind, const("object")), {"op": "object", "entries": map_(get(row, "/entries"), "entry", array(get(var("entry"), "/key"),
                call("native_child", get(var("entry"), "/value"), var("current"), var("count"), var("completed"))))}, "native-value-kind"))))
    functions["native_node"] = function(["row", "current", "count", "completed"],
        require(compare("eq", get(row, "/id"), var("current")), value, "native-value-preorder-identity"))
    inputs = {"op": "input", "path": ""}
    values = [
        ("decoded", get(native_invocation(namespace, decoder, record(captured_context=inputs)), "/result")),
        ("proposal", get(call("choose", var("decoded"), get(inputs, "/seed"), get(inputs, "/deterministic", True)), "/value")),
        ("nodes", get(var("proposal"), "/nodes")),
        ("count", length(var("nodes"))),
        ("native_values", {"op": "fold", "value": {"op": "range", "start": const(0), "end": var("count")}, "initial": const([]), "itemName": "offset",
            "body": bind([("current", integer("sub", integer("sub", var("count"), const(1)), var("offset")))],
                concat(array(call("native_node", at(var("nodes"), var("current")), var("current"), var("count"), var("acc"))), var("acc")))}),
        ("candidate", require(compare("eq", get(var("proposal"), "/root"), const(0)), at(var("native_values"), const(0)), "native-candidate-root")),
    ]
    body = bind(values, record(nativeCandidate=var("candidate"), derivative=const(plan["derivative"]),
        evidence=get(inputs, "/evidence"), state=const("requires-independent-construction-admission"),
        sourceRevision=get(inputs, "/revision", "self"), canonicalWrite=const(False), acquisitionPerformed=const(False)))
    return {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1", "functions": functions, "body": body}


def visual_program(profile, namespace, plan, operations):
    if profile not in ("E01", "E02", "E04"):
        raise OwnedFault("incompatible_plan", "Visual flow program target")
    functions = {**uuid_functions(), **resource_functions()}
    required = ("context", "flow", "flow_source", "codec", "source_codec", "source_decode", "edit_localization", "export")
    if any(key not in plan["entries"] or plan["entries"][key] not in operations for key in required):
        raise OwnedFault("incomplete_plan", "Visual production lacks an actual owned inference/codec entry")
    entries = {name: operations[operation] for name, operation in plan["entries"].items()}
    from .construction_native import native_functions, condition_bindings
    functions.update(native_functions(namespace, plan, entries))
    if profile in ("E01","E02"):
        if "exact_edit_export" not in entries:
            raise OwnedFault("incomplete_plan","Actual image-native correction requires an exact original-code exporter")
        from .visual_knowledge_native import visual_knowledge_functions
        functions.update(visual_knowledge_functions())
    if profile == "E04":
        from .artwork_free_actions import PORT as FREE_ACTIONS
        from .artwork_motion_native import artwork_functions, prepare_artwork
        from .motion_verification_native import verification_functions
        if not {"artwork_source", "artwork_plan", "artwork_cycle", "artwork_observe"} <= entries.keys():
            raise OwnedFault("incomplete_plan", "Direct artwork Motion needs the actual owned source perception and native correspondence path")
        functions.update(value_functions())
        from .visual_knowledge_native import production_theme_functions
        functions.update(production_theme_functions())
        functions.update(artwork_functions(namespace, plan, entries))
        functions.update(verification_functions())
        from .animation_correction_native import animation_correction_functions
        functions.update(animation_correction_functions(namespace,plan))
        from .animation_exports import playback_functions
        functions.update(playback_functions())
    short_material=(profile=="E04" and plan.get("kind")!="native-planar-animation-task"
        and plan.get("short_planar_layer_completion") is not None)
    if short_material:
        if "artwork_material_demand" not in entries:
            raise OwnedFault("incomplete_plan","Short learned material needs the actual native pre-render ray demand mechanism")
        from .animation_layer_completion_native import short_layer_functions
        functions.update(short_layer_functions(namespace,plan,entries))
    from .construction_native import range_,and_,or_
    from .identification_native import all_
    height,width=plan["extent"][-2:]
    count=height*width
    probability=at(get(var("localization"),"/probability/values"),var("pixel"))
    protected=at(var("protected"),var("pixel"))
    policy=plan["edit_calibration"]
    functions["visual.locality"]=function(["localization","protection"],bind([
        ("shape",require(compare("eq",get(var("localization"),"/probability/shape"),const([1,1,height,width])),const(True),"actual-source-localization-extent")),
        ("protected",branch(compare("eq",var("protection"),const(None)),const([False]*count),
            require(and_(compare("eq",get(var("protection"),"/shape"),const([height,width])),compare("eq",length(get(var("protection"),"/values")),const(count))),
                get(var("protection"),"/values"),"actual-native-protected-sample-extent"))),
        ("boolean_protection",require(all_(var("protected"),"value",get({"op":"match","value":var("value"),"pattern":{"$var":"boolean","$type":"boolean"}},"/matched")),const(True),"actual-boolean-protection")),
        ("grounded",require(all_(range_(const(count)),"pixel",or_(protected,compare("le",probability,const(policy["protectedMaximum"])),
            compare("ge",probability,const(policy["editableMinimum"])))),const(True),"ambiguous-native-source-correspondence-requires-resolution")),
    ],record(editable=map_(range_(const(count)),"pixel",and_({"op":"not","value":protected},compare("ge",probability,const(policy["editableMinimum"])))),
        probability=get(var("localization"),"/probability"),explicitProtection=var("protected"),calibration=const(policy),
        canonicalSourcePreserved=const(True),empiricalLocalityAcceptance=const("pending"))))
    frames=plan["extent"][0] if profile=="E04" else 1
    pixel=integer("rem",var("element"),const(count))
    source_element=integer("add",integer("mul",integer("div",var("element"),const(count*frames)),const(count)),pixel)
    functions["visual.preserve"]=function(["media","source"],record(shape=get(var("media"),"/shape"),
        values=map_(range_(length(get(var("media"),"/values"))),"element",branch(at(get(var("source"),"/locality/editable"),pixel),
            at(get(var("media"),"/values"),var("element")),at(get(var("source"),"/pixels/values"),source_element)))))
    if plan.get("kind") == "native-planar-animation-task":
        from .animation_continuation_native import window_program
        return window_program(namespace,plan,entries,functions)
    context_shape = plan["context_shape"]
    latent_shape = plan["latent_shape"]
    if profile == "E04" and len(latent_shape) != 5 or profile != "E04" and len(latent_shape) != 4:
        raise OwnedFault("incompatible_plan", "Owned native visual extent")
    inputs = {"op": "input", "path": ""}
    initial = {"op": "random", "seed": var("seed"), "stream": "owned-visual-flow-initial",
               "shape": const(latent_shape), "distribution": "normal"}
    sources = get(inputs, "/nativeInputs/source", [])
    fresh_latent=branch(compare("eq", var("source_state"), const(None)),
        get(native_invocation(namespace, entries["flow"], var("flow_inputs")), "/result/outputs/state"),
        get(native_invocation(namespace, entries["flow_source"], merge(var("flow_inputs"),
            record(source=get(var("source_state"), "/latent")))), "/result/outputs/state"))
    presentation_source=var("artwork_source") if profile=="E04" else var("source_state")
    values = [
        ("seed", get(inputs, "/seed")),
        ("source", sources),
        ("encoded", get(native_invocation(namespace, entries["context"], record(text=get(inputs, "/instruction"))), "/result")),
        *([("original_encoded", var("encoded")),
           ("placedMotionSources",require(or_(compare("eq",length(get(inputs,"/nativeMotionPlacements",[])),const(0)),
                compare("gt",length(get(inputs,"/motionSources",[])),const(0))),const(True),
                "every-planar-Motion-placement-needs-a-live-selected-source")),
           ("time_edit", get(inputs,"/nativeAnimationCorrection",None)),
           ("prior_animation",branch(compare("eq",var("time_edit"),const(None)),const(None),call("animation.source-state",var("time_edit")))),
           ("short_kinematic",compare("gt",length(get(var("time_edit"),"/kinematicTargets",[])),const(0))),
           ("submitted_free_actions",call("artwork.free.request",inputs,const(frames))),
           ("prior_free_actions",get(var("prior_animation"),"/ownerPlanarActions",[])),
           ("free_actions",branch(var("short_kinematic"),
                branch(compare("gt",length(var("prior_free_actions")),const(0)),
                    require(or_(compare("eq",length(var("submitted_free_actions")),const(0)),
                        compare("eq",var("submitted_free_actions"),var("prior_free_actions"))),
                        var("prior_free_actions"),"retain-the-signed-owner-action-timeline-through-selective-correction"),
                    require(compare("eq",length(var("submitted_free_actions")),const(0)),const([]),
                        "correction-cannot-replace-the-archived-live-Motion-with-a-different-timeline")),
                var("submitted_free_actions"))),
           ("has_native_artwork",or_(compare("gt",length(get(inputs,"/motionSources",[])),const(0)),
                compare("gt",length(var("free_actions")),const(0)))),
           ("prior_animation_artwork",branch(var("short_kinematic"),require(and_(get(var("prior_animation"),"/motionBound"),
                var("has_native_artwork")),
                call("animation.source-artwork",var("time_edit")),"short-kinematic-edit-requires-pinned-native-motion-authority"),const(None))),
           ("prior_physical_state",branch(compare("eq",var("prior_animation"),const(None)),const(None),record(
                schema=get(var("prior_animation"),"/schema"),operation=get(var("prior_animation"),"/operation"),
                motionBound=get(var("prior_animation"),"/motionBound"),motionBoundary=get(var("prior_animation"),"/motionBoundary",None),
                physicalCorrection=record(loads=get(var("prior_animation"),"/physicalCorrection/loads",None))))),
           ("prior_basis_editable",branch(var("short_kinematic"),require(
                compare("ne",get(var("prior_animation"),"/basisEditable",None),const(None)),
                get(var("prior_animation"),"/basisEditable"),"signed-original-short-animation-rendering-permissions"),const(None))),
           ("prior_original_recomposition", get(var("prior_animation"),"/originalRecomposition",None))]
          if profile == "E04" else []),
        *([("theme_binding",call("construction.resolve-theme",inputs,compare("eq",var("time_edit"),const(None)),
               get(var("prior_animation"),"/themeBinding",None))),
           ("design_request",call("construction.themed-input",inputs,var("theme_binding")))] if profile=="E04" else []),
        *condition_bindings(var("design_request") if profile=="E04" else inputs,visual=profile in ("E01","E02")),
        *([("direct_admission",require({"op":"and","items":[compare("eq",get(var("visual_knowledge"),"/drawing"),const(None)),
            compare("eq",get(var("visual_knowledge"),"/physical"),const(None))]},const(True),
            "direct-native-drawing-or-physical-realization-requires-its-actual-dedicated-operation"))] if profile in ("E01","E02") else []),
        ("reference_mode",get(inputs,"/nativeReferenceMode","reconstruction") if profile in ("E01","E02") else
            branch(compare("gt",length(var("source")),const(0)),const("selective-correction"),const("reconstruction"))),
        ("reference_admission",require(compare("in",var("reference_mode"),const(["reconstruction","creative-reference","selective-correction"])),
            const(True),"actual-native-visual-reference-mode")),
        ("selective",{"op":"or","items":[compare("eq",var("reference_mode"),const("selective-correction")),
            compare("ne",get(inputs,"/nativeProtection",None),const(None))]}),
        ("protection_admission",require({"op":"or","items":[{"op":"not","value":var("selective")},
            {"op":"and","items":[compare("gt",length(var("source")),const(0)),
                compare("ne",var("reference_mode"),const("creative-reference"))]}]},const(True),"native-protection-requires-an-actual-reference-correction")),
        ("context", get(var("encoded"), "/context")),
        ("mask", get(var("encoded"), "/mask")),
        *([("initial",initial)] if profile!="E04" else []),
        ("source_state", branch(compare("gt", {"op": "length", "value": var("source")}, const(0)), bind([
            ("selected", require(compare("eq", {"op": "length", "value": var("source")}, const(1)), at(var("source"), const(0)), "select-exact-native-image")),
            *(([("decoded",branch(var("selective"),
                    bounded_image_projection(var("selected"),plan,exact_origin=const([0,0]),full_sample_precision=True),
                    bounded_image_projection(var("selected"),plan,full_sample_precision=True))),
                ("source_admission",require(or_({"op":"not","value":var("selective")},
                    and_(compare("eq",get(var("decoded"),"/native/width"),const(width)),
                        compare("eq",get(var("decoded"),"/native/height"),const(height)),
                        compare("eq",get(var("decoded"),"/native/otherColorMetadata"),const(False)))),
                    const(True),"exact-correction-needs-original-oriented-extent-use-high-resolution-task-for-other-extents"))] if profile in ("E01","E02") else [
                ("resource", bounded_artwork_original(var("selected"),plan)),
                ("decoded", get(var("resource"),"/decoded")),
                ("resource_pin", get(var("resource"),"/resourcePin")),
            ])),
            ("localization",branch(var("selective"),get(native_invocation(namespace,entries["edit_localization"],record(image=get(var("decoded"),"/pixels"),native=var("context"),native_mask=var("mask"))),"/result/outputs"),const(None))),
            ("locality",branch(var("selective"),call("visual.locality",var("localization"),get(inputs,"/nativeProtection",None)),const(None))),
            ("source_latent", const(None) if profile=="E04" else get(native_invocation(namespace, entries["source_codec"], record(media=get(var("decoded"), "/pixels"))), "/result/outputs/latent")),
        ], record(latent=var("source_latent"),pixels=get(var("decoded"),"/pixels"),locality=var("locality"),handle=var("selected"), sourceSha256=get(var("decoded"), "/sourceSha256"),sourceMetadata=get(var("decoded"),"/native",None),
            **({"resourcePin":var("resource_pin")} if profile=="E04" else {}),
            **({"sourcePixels":branch(var("selective"),get(var("decoded"),"/sourcePixels"),const(None))} if profile in ("E01","E02") else {}))), const(None))),
        *([("short_source_binding",branch(compare("eq",var("source_state"),const(None)),
                record(kind=const("standalone")),
                record(kind=const("original-artwork"),resource=get(var("source_state"),"/resourcePin")))),
           ("short_source_authority",branch(compare("eq",var("time_edit"),const(None)),const(True),
                require(compare("eq",get(var("prior_animation"),"/sourceBinding",None),var("short_source_binding")),
                    const(True),"short-correction-requires-the-signed-original-artwork-or-standalone-basis"))),
           ("short_overlap_authority",branch(compare("eq",var("time_edit"),const(None)),const(True),
                require(and_(compare("eq",get(var("prior_animation"),"/motionOverlapMode","source"),get(inputs,"/motionOverlapMode","source")),
                    branch(compare("eq",get(inputs,"/motionOverlapMode","source"),const("joint-blend")),
                        and_(compare("le",get(var("prior_animation"),"/motionOverlapFirstWeight",.5),get(inputs,"/motionOverlapFirstWeight",.5)),
                            compare("ge",get(var("prior_animation"),"/motionOverlapFirstWeight",.5),get(inputs,"/motionOverlapFirstWeight",.5))),const(True))),
                    const(True),"short-correction-must-preserve-the-signed-Motion-overlap-and-balance"))),
           ("artwork_motion", branch(var("has_native_artwork"),
                prepare_artwork(namespace, plan, entries, merge(var("design_request"),record(**{FREE_ACTIONS:var("free_actions")})),
                    get(var("prior_animation"),"/kinematicControls",[]),
                    var("prior_physical_state"),var("prior_animation_artwork")), const(None))),
           ("artwork_source", branch(var("short_kinematic"),merge(var("source_state"),record(
                locality=merge(get(var("source_state"),"/locality"),record(editable=var("prior_basis_editable"))))),var("source_state"))),
           ("context", branch(compare("eq", var("artwork_motion"), const(None)), var("context"), get(var("artwork_motion"), "/context"))),
           ("mask", branch(compare("eq", var("artwork_motion"), const(None)), var("mask"), get(var("artwork_motion"), "/mask"))),
           ("available_original_recomposition",branch(compare("eq",var("artwork_motion"),const(None)),const(None),
                call("artwork.original-recomposition",var("artwork_source"),get(var("artwork_motion"),"/artwork")))),
           ("original_recomposition",branch(var("short_kinematic"),
                branch(compare("eq",var("prior_original_recomposition"),const(None)),const(None),
                    require(compare("eq",var("available_original_recomposition"),var("prior_original_recomposition")),
                        var("available_original_recomposition"),"exact-original-plane-authority-for-short-motion-correction")),
                var("available_original_recomposition"))),
           ("prior_animation_latent",branch(and_(var("short_kinematic"),compare("eq",var("original_recomposition"),const(None))),bind([
                ("actual",call("animation.source-latent",var("time_edit"))),
            ],require(compare("eq",get(var("actual"),"/shape"),const(latent_shape)),var("actual"),
                "exact-producing-short-animation-latent-clock")),const(None))),
           ("source_state",branch(and_(compare("ne",var("source_state"),const(None)),
                compare("eq",var("original_recomposition"),const(None)),compare("eq",var("short_kinematic"),const(False))),
                merge(var("source_state"),record(latent=get(native_invocation(namespace, entries["source_codec"],
                    record(media=get(var("source_state"),"/pixels"))),"/result/outputs/latent"))),var("source_state")))]
              if profile=="E04" else []),
        *([("initial",branch(compare("eq",var("original_recomposition"),const(None)),initial,const(None)))] if profile=="E04" else []),
        ("flow_inputs", record(state=var("initial"), native=var("context"), native_mask=var("mask"),
                               time=const({"shape": [1], "values": [0]}))),
        ("latent", branch(compare("ne",var("original_recomposition"),const(None)),const(None),
            branch(var("short_kinematic"),var("prior_animation_latent"),fresh_latent)) if profile=="E04" else fresh_latent),
        ("media", branch(compare("ne",var("original_recomposition"),const(None)),
            call("artwork.original-completion-input",const(frames)),
            get(native_invocation(namespace, entries["codec"], record(latent=var("latent"))), "/result/outputs/media"))
            if profile=="E04" else get(native_invocation(namespace, entries["codec"], record(latent=var("latent"))), "/result/outputs/media")),
        ("media",branch(or_({"op":"not","value":var("selective")},compare("eq",presentation_source,const(None)),
            compare("ne",var("original_recomposition"),const(None)) if profile=="E04" else const(False)),
            var("media"),call("visual.preserve",var("media"),presentation_source))),
        *([("short_prior_material",get(var("prior_animation"),"/learnedLayerCompletionSource",None)),
           ("artwork_source",branch(compare("eq",var("artwork_motion"),const(None)),var("artwork_source"),
                merge(var("artwork_source"),record(preferLocalChartMaterial=branch(
                    compare("eq",var("time_edit"),const(None)),const(True),
                    get(var("short_prior_material"),"/demandObservation/preferLocalChartMaterial",False)))))),
           ("short_material",branch(and_(compare("ne",var("artwork_motion"),const(None)),
                compare("eq",var("original_recomposition"),const(None)),
                or_(compare("eq",var("time_edit"),const(None)),compare("ne",var("short_prior_material"),const(None)))),
                call("planarLayer.short",get(var("artwork_motion"),"/artwork"),var("source_state"),
                    var("seed"),get(inputs,"/revision"),var("original_encoded"),
                    {"op":"rational","value":get(inputs,"/duration"),"scale":const({"numerator":1,"denominator":frames})},
                    var("short_prior_material"),call("artwork.material-reveal-demand",
                        get(var("artwork_motion"),"/artwork"),get(var("artwork_motion"),"/sampled"),
                        get(var("artwork_motion"),"/solved"),var("artwork_source"))),const(None)))] if short_material else []),
        *([("artwork_render", branch(compare("eq", var("artwork_motion"), const(None)), const(None),
                call("artwork.render", get(var("artwork_motion"), "/artwork"), get(var("artwork_motion"), "/sampled"),
                    get(var("artwork_motion"), "/solved"), var("artwork_source"),
                    branch(compare("eq",var("short_material"),const(None)),var("media"),
                        merge(var("media"),record(layerBank=get(var("short_material"),"/bank"),ownedLayerDemand=const(True)))) if short_material else var("media")))),
           ("verified_original_recomposition",branch(compare("ne",var("original_recomposition"),const(None)),
                require(and_(compare("eq",length(get(var("artwork_render"),"/frameProvenance")),const(frames)),
                    all_(get(var("artwork_render"),"/frameProvenance"),"frame",
                    and_(get(var("frame"),"/completeOriginalLayerDomain"),compare("eq",get(var("frame"),"/inferredPixels"),const(0)))),
                    get(var("artwork_render"),"/inspection/end/completeOriginalLayerDomain"),
                    compare("eq",get(var("artwork_render"),"/inspection/end/inferredPixels"),const(0))),
                    var("original_recomposition"),"actual-original-plane-render-does-not-use-synthetic-completion"),const(None))),
           ("media", branch(compare("eq", var("artwork_render"), const(None)), var("media"), get(var("artwork_render"), "/media")))] if profile == "E04" else []),
    ]
    if profile == "E04":
        values.extend([
            ("motion_verification",branch(compare("eq",var("artwork_motion"),const(None)),const({"complete":True,"coherent":True,"sources":[],"scope":"no-selected-Motion"}),
                call("motion.verify.artwork",var("artwork_motion"),var("artwork_render"),record(namespace=const(namespace),revision=get(inputs,"/revision"),operation=const(plan["operation"]))))),
            ("all_Motions",require(and_(get(var("motion_verification"),"/complete"),get(var("motion_verification"),"/coherent")),const(True),
                "every-selected-Motion-must-verify-all-actual-output-closure-obligations")),
        ])
        values.append(("durations", map_({"op": "range", "start": const(0), "end": const(plan["extent"][0])}, "frame",
            {"op": "rational", "value": get(inputs, "/duration"), "scale": const({"numerator": 1, "denominator": plan["extent"][0]})})))
        from .construction_native import flat
        motion_authority=record(artwork=get(var("artwork_motion"),"/artwork"),
            sourceSha256=get(var("source_state"),"/sourceSha256"),
            motionPins=map_(get(var("artwork_motion"),"/sources"),"driver",get(var("driver"),"/pin")),
            times=get(var("artwork_motion"),"/sampled/times"),fields=get(var("artwork_motion"),"/sampled/fields"))
        poses=get(var("artwork_motion"),"/solved/frames")
        values.extend([
            ("motion_signature",branch(compare("eq",var("artwork_motion"),const(None)),const(None),{"op":"digest",
                "domain":"owned-planar-correction-motion-boundary/v1","value":merge(motion_authority,record(
                    poses=map_(poses,"pose",record(
                        points=get(var("pose"),"/points"),velocity=get(var("pose"),"/velocity"),
                        constraints=get(var("pose"),"/constraints",[])))))})),
            ("motion_boundary",branch(compare("eq",var("artwork_motion"),const(None)),const(None),record(
                authority={"op":"digest","domain":"owned-planar-correction-motion-authority/v1","value":motion_authority},
                pointRegions=flat(map_(get(var("artwork_motion"),"/artwork/regions"),"region",
                    map_(get(var("region"),"/points"),"point",get(var("region"),"/id")))),
                frames=map_(poses,"pose",record(points=get(var("pose"),"/points"),velocity=get(var("pose"),"/velocity"),
                    constraintDigest={"op":"digest","domain":"owned-planar-correction-motion-constraints/v1",
                        "value":get(var("pose"),"/constraints",[])}))))),
            ("current_editable", call("animation.short-permissions",get(var("source_state"),"/locality/editable",None),
                get(inputs,"/nativeProtection",None))),
            ("time_correction", branch(compare("eq",var("time_edit"),const(None)),
                record(media=var("media"),scope=const(None),editable=var("current_editable")),
                call("animation.correct",var("media"),var("durations"),var("time_edit"),var("current_editable"),
                    get(inputs,"/nativeProtection",None),var("motion_signature"),var("motion_boundary"),var("prior_animation"),
                    var("short_source_binding")))),
            ("media", get(var("time_correction"),"/media")),
        ])
        same_frame = lambda side: map_(get(var("artwork_render"),"/inspection/"+side+"/pixels"),
            "pixel", get(var("pixel"),"/values"))
        endpoint = lambda side,key: get(var("artwork_render"),"/inspection/"+side+"/"+key,None)
        same_raster = branch(compare("ne",endpoint("start","rasterDigest"),const(None)),
            and_(compare("eq",endpoint("start","digestCodec"),const("asterion-e04-native-planar-frame-f64le/1")),
                 compare("eq",endpoint("start","digestCodec"),endpoint("end","digestCodec")),
                 compare("eq",endpoint("start","rasterDigest"),endpoint("end","rasterDigest"))),
            compare("eq",same_frame("start"),same_frame("end")))
        boundary = branch(compare("eq",var("artwork_render"),const(None)),const(False),
            and_(call("artwork.placed-physical-seam",var("artwork_motion")),
                 get(var("artwork_motion"),"/solved/sourceClosedSeam",True),
                 get(var("artwork_motion"),"/sampled/authoredPlayback/proposedClosedEnd",True),
                 compare("eq",get(var("artwork_render"),"/inspection/start/inferredPixels"),const(0)),
                 compare("eq",get(var("artwork_render"),"/inspection/end/inferredPixels"),const(0)),
                 same_raster))
        values.append(("loop",call("animation.loop",get(inputs,"/playback","auto"),boundary)))
        from .animation_exports import selected_export
        encoded_output = selected_export(namespace, entries, inputs, var("media"), var("durations"),
            periodic=get(var("loop"),"/repeat"))
    else:
        export_inputs = record(media=var("media"))
        encoded_output = get(native_invocation(namespace, entries["export"], export_inputs), "/result")
        if profile in ("E01","E02"):
            encoded_output=branch(var("selective"),get(native_invocation(namespace,entries["exact_edit_export"],record(media=record(
                pixels=var("media"),sourcePixels=get(var("source_state"),"/sourcePixels"),sourceMetadata=get(var("source_state"),"/sourceMetadata"),
                sourceSha256=get(var("source_state"),"/sourceSha256"),editable=get(var("source_state"),"/locality/editable"),
                preserveSourceAlpha=get(inputs,"/nativeProtection/preserveSourceAlpha",False)))),"/result"),encoded_output)
    values.extend([
        ("encoded_output", encoded_output),
        ("identity_scope", record(operation=const(plan["operation"]), revision=get(inputs, "/revision"),
                                  input=inputs, extent=const(plan["extent"]))),
        ("artifact_id", call("identity", const(namespace), var("seed"), record(scope=var("identity_scope"), role=const("artifact")))),
        ("object_id", call("identity", const(namespace), var("seed"), record(scope=var("identity_scope"), role=const("output")))),
        ("construction_id", call("identity", const(namespace), var("seed"), record(scope=var("identity_scope"), role=const("construction")))),
    ])
    metadata = record(profile=const(profile), revision=get(inputs, "/revision"), seed=var("seed"), latent=var("latent"),
        instruction=get(inputs, "/instruction"), source=var("source_state"), context=var("context"), contextMask=var("mask"),
        nativeConstruction=get(var("construction_context"), "/retained"),referenceMode=var("reference_mode"),
        numericPolicy=const("strict-reference-v1"), ownedOperations=const(entries), empiricalAcceptance=const("pending"))
    if profile in ("E01","E02"):
        metadata=merge(metadata,record(knowledgeCooperation=get(var("visual_knowledge"),"/retained"),
            exactCorrection=branch(var("selective"),get(var("encoded_output"),"/metadata"),const(None)),
            nativeRasterObservation=branch(var("selective"),const(None),get(var("encoded_output"),"/metadata",None))))
    if profile == "E04":
        metadata = merge(metadata, record(durations=var("durations"), frames=const(plan["extent"][0]),
            motionConstruction=var("artwork_motion"), nativeRaster=var("artwork_render"),motionVerification=var("motion_verification"),
            playback=var("loop"),
            animationSourceState=record(schema=const("asterion.native-animation-state/1"), operation=const(plan["operation"]),
                themeBinding=var("theme_binding"),
                media=var("media"), durations=var("durations"), motionBound=compare("ne",var("motion_signature"),const(None)),
                motionSignature=var("motion_signature"),motionBoundary=var("motion_boundary"),sourceBinding=var("short_source_binding"),
                originalRecomposition=var("verified_original_recomposition"),
                **({"learnedLayerCompletionSource":get(var("short_material"),"/source",None)} if short_material else {}),
                ownerPlanarActions=var("free_actions"),motionOverlapMode=get(inputs,"/motionOverlapMode","source"),
                motionOverlapFirstWeight=get(inputs,"/motionOverlapFirstWeight",.5),
                kinematicControls=get(var("artwork_motion"),"/kinematicControls",[]),
                physicalCorrection=get(var("artwork_motion"),"/solved/physicalCorrection",None),
                basisEditable=get(var("artwork_source"),"/locality/editable",None),
                editable=get(var("time_correction"),"/editable"),
                correction=get(var("time_correction"),"/scope")),
            exportFormat=get(var("encoded_output"), "/format"), conventionalEncoding=get(var("encoded_output"), "/metadata", None)))
        body=bind(values,native_result(profile,namespace,plan,payload=record(width=const(plan["extent"][-1]),height=const(plan["extent"][-2]),
            frameCount=const(plan["extent"][0]),source=var("source_state"),native2D=const(True),durations=var("durations")),
            construction=metadata,encoded=var("encoded_output"),format_=get(var("encoded_output"), "/format"),medium="media:animation"))
        return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
    extension = "apng" if profile == "E04" else "png"
    filename = const(plan.get("filename", "Asterion-output." + extension))
    output = record(id=var("object_id"), kind=const("Object"), type=const("media:animation" if profile == "E04" else "media:image"),
        payload=record(title=get(inputs, "/instruction"), role=const("executable.results"), resource=var("artifact_id"),
            construction=var("construction_id"), mime=get(var("encoded_output"), "/mime"),
            exports=array(record(format=const(extension), resource=var("artifact_id"), filename=filename)),
            width=const(plan["extent"][-1]), height=const(plan["extent"][-2]),
            source=var("source_state"), native2D=const(True), acquisitionState=const("trained_candidate")))
    body = bind(values, record(
        artifacts=array(record(id=var("artifact_id"), bytes=get(var("encoded_output"), "/bytes"), mime=get(var("encoded_output"), "/mime"),
                               sha256=get(var("encoded_output"), "/sha256"), filename=filename, construction=var("construction_id"))),
        objects=array(output, record(id=var("construction_id"), kind=const("Object"), type=const("owned:visual-construction"), payload=metadata)),
        outputs=array(var("object_id")), construction=var("construction_id"), state=const("unaccepted-candidate")))
    return {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1", "functions": functions, "body": body}


def _compile_production(profile, namespace, plan, operations):
    if plan.get("kind") == "native-room-decay-acquisition":
        from .room_decay_native import compile_room_decay
        return compile_room_decay(namespace,plan,operations)
    if plan.get("kind") == "native-pronunciation-acquisition":
        from .pronunciation_acquisition_native import compile_pronunciation_acquisition
        return compile_pronunciation_acquisition(namespace,plan,operations)
    if plan.get("kind") == "native-visual-portfolio-task":
        from .visual_study_native import visual_portfolio_program
        return visual_portfolio_program(profile,namespace,plan,operations)
    if plan.get("kind") == "native-tiled-image-study-task":
        from .visual_study_native import tiled_visual_study_program
        return tiled_visual_study_program(profile,namespace,plan,operations)
    if plan.get("kind") == "native-visual-study":
        from .visual_study_native import visual_study_program
        return visual_study_program(profile,namespace,plan,operations)
    if plan.get("kind") == "native-sensor-calibration":
        from .sensor_calibration_native import calibration_program
        return calibration_program(namespace,plan,operations)
    if plan.get("kind") == "native-recognition-calibration":
        from .recognition_calibration_native import compile_recognition_calibration
        return compile_recognition_calibration(namespace,plan,operations)
    if plan.get("kind") == "native-linguistic-acquisition":
        from .linguistic_acquisition_native import compile_linguistic_acquisition
        return compile_linguistic_acquisition(namespace,plan,operations)
    if plan.get("kind") == "native-gesture-acquisition":
        from .gesture_native import compile_gesture_acquisition
        return compile_gesture_acquisition(namespace,plan,operations)
    if plan.get("kind") == "native-character-reconstruction":
        from .character_reconstruction_native import compile_character_reconstruction
        return compile_character_reconstruction(namespace, plan, operations)
    if plan.get("kind") == "native-knowledge-reconstruction":
        from .knowledge_reconstruction_native import compile_reconstruction
        return compile_reconstruction(namespace, plan, operations)
    if plan.get("kind") == "native-vocal-acquisition":
        from ..knowledge_vocal_acquisition import compile_vocal_acquisition
        entries = {name:operations[operation] for name,operation in plan["entries"].items()}
        return compile_vocal_acquisition(namespace, plan["profile_object"], plan["vocal_policy"],
            decode_operation=entries["decode"], resample_operation=entries["resample"], encode_operation=entries["encode"],
            nasal_decode_operation=entries.get("nasal_decode"))
    if plan.get("kind") == "native-source-observation":
        from .observation_native import observation_program
        return observation_program(namespace, plan, operations)
    if plan.get("kind") == "native-architecture-synthesis":
        from .synthesis_native import architecture_program
        return architecture_program(namespace, plan, operations)
    if plan.get("kind") == "native-neutral-file":
        from .closure_native import full_file_program
        return full_file_program(namespace, plan, operations)
    if plan.get("kind") in ("native-hinge-point-transform", "native-hinge-point-batch"):
        from .spatial_hinge_transform_native import hinge_transform_program
        return hinge_transform_program(namespace, plan["hinge_policy"], batch=plan["kind"]=="native-hinge-point-batch")
    if plan.get("kind") in ("native-finite-spatial-motion","native-finite-spatial-motion-task"):
        from .spatial_finite_motion_native import build as build_finite_spatial_motion
        return build_finite_spatial_motion(namespace,plan,operations)
    if plan.get("kind") in ("native-spatial-motion", "native-spatial-render-task"):
        from .motion_native import spatial_motion_program
        return spatial_motion_program(namespace, plan, operations)
    if plan.get("kind") in ("native-spectral-image","native-spectral-tiled-task"):
        from .radiance_native import radiance_program
        return radiance_program(namespace, plan, operations)
    if plan.get("kind") in ("native-inverse-image","native-inverse-tiled-task"):
        from .radiance_inverse_native import inverse_program
        return inverse_program(namespace,plan,operations)
    if plan.get("kind") in ("native-visual-flow", "native-planar-animation-task"):
        return visual_program(profile, namespace, plan, operations)
    if plan.get("kind") == "native-tiled-image-task":
        from .visual_tiling_native import tiled_program
        return tiled_program(profile, namespace, plan, operations)
    if plan.get("kind") == "native-vector-raster":
        if profile != "E01":
            raise OwnedFault("incompatible_plan", "Direct vector/paint raster realization belongs to E01")
        source = get({"op":"input","path":""}, "/nativeIllustration")
        encoded = get(native_invocation(namespace, operations[plan["entries"]["drawing_export"]],
                                       record(media=source)), "/result")
        body = bind([("native", source), ("encoded", encoded)],
            native_result(profile, namespace, plan,
                payload=merge(var("native"), record(native2D=const(True))),
                construction=record(native=var("native"), realization=const("direct-native-vector-paint"),
                                    compositor=const(operations[plan["entries"]["drawing_export"]])),
                encoded=var("encoded"), format_="png", medium="media:image"))
        return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1",
                "functions":uuid_functions(),"body":body}
    if plan.get("kind") == "native-vector-source":
        from .animation_vector_native import source_program
        return source_program(namespace)
    if plan.get("kind") == "native-vector-animation":
        from .animation_vector_native import vector_program
        return vector_program(namespace,plan,operations)
    if plan.get("kind") == "native-analytic-drawing":
        from .illustration_native import drawing_program
        return drawing_program(namespace,plan,operations)
    if plan.get("kind") == "native-analytic-drawing-task":
        from .illustration_continuation_native import drawing_task_program
        return drawing_task_program(namespace,plan,operations)
    if plan.get("kind") in ("native-score-audio","native-long-sound-task"):
        from .sound_native import sound_program
        return sound_program(namespace, plan, operations)
    if plan.get("kind") == "native-planar-original-temporal-flow":
        from .animation_temporal_flow import observation_program
        return observation_program(namespace,plan,operations)
    if plan.get("kind") == "native-planar-loop-observation":
        from .animation_loop_observation_native import acquisition_program
        return acquisition_program(namespace,plan,operations)
    if plan.get("kind") == "native-planar-phase-input":
        from .animation_phase_native import compile_phase_features
        return compile_phase_features(plan["phase_enrollment"]["policy"])
    if plan.get("kind") == "native-planar-fractional-phase-input":
        from .animation_phase_native import compile_phase_features
        return compile_phase_features(plan["phase_enrollment"]["policy"],maximum_subframe_denominator=plan["subframe_denominator"])
    if plan.get("kind") == "native-planar-phase-lift-acquisition":
        from .animation_phase_acquisition_native import acquisition_program
        return acquisition_program(namespace,plan,operations)
    if plan.get("kind") == "native-planar-phase-production-adjudication":
        from .animation_phase_adjudication_native import adjudication_program
        return adjudication_program(namespace,plan,operations)
    if plan.get("kind") == "native-planar-phase-production-adjudication-task":
        from .animation_phase_adjudication_continuation_native import adjudication_task_program
        return adjudication_task_program(namespace,plan,operations)
    if plan.get("kind") == "native-planar-continuous-phase-observer":
        from .animation_phase_native import compile_continuous_seam_observer
        phase = plan["phase_enrollment"]
        return compile_continuous_seam_observer(phase["policy"], enrolled=phase)
    if plan.get("kind") == "native-planar-phase-conditioned-window":
        from .animation_phase_native import compile_phase_conditioned_window
        return compile_phase_conditioned_window(namespace,plan,operations)
    if plan.get("kind") == "native-planar-authored-raster-replay":
        from .animation_phase_replay_native import compile_phase_raster_replay
        return compile_phase_raster_replay(namespace,plan,operations)
    if plan.get("kind") == "native-planar-learned-subframe":
        from .animation_phase_subframe_native import subframe_program
        return subframe_program(namespace,plan,operations)
    if plan.get("kind") == "native-planar-learned-high-rate-task":
        from .animation_phase_high_rate_native import high_rate_program
        return high_rate_program(namespace,plan,operations)
    if plan.get("kind") == "native-original-music-observation":
        from .music_acquisition_native import observation_program
        return observation_program(namespace, plan, operations)
    if plan.get("kind") == "native-original-sample-bank-observation":
        from .music_acquisition_native import original_fingerprint_program
        return original_fingerprint_program(namespace,plan,operations)
    if plan.get("kind") == "native-original-mix-level-observation":
        from .music_mix_native import observe_program
        return observe_program(namespace,plan,operations)
    if plan.get("kind") == "native-original-sound-decomposition":
        from .music_decompose_native import decompose_program
        return decompose_program(namespace,plan,operations)
    if plan.get("kind") == "native-musical-anchor-alignment":
        from .music_alignment_native import bridge_program
        return bridge_program(namespace, plan, operations)
    if plan.get("kind") == "native-discourse-document":
        from .discourse_native import discourse_program
        return discourse_program(namespace, plan, operations)
    if plan.get("kind") == "native-factual-source":
        from .factual_source_native import factual_source_program
        return factual_source_program(namespace,plan,operations)
    if plan.get("kind") == "native-factual-reconciliation":
        from .factual_reconciliation_native import factual_reconciliation_program
        return factual_reconciliation_program(namespace,plan,operations)
    if plan.get("kind") == "native-writing-morphology":
        from .writing_language_native import morphology_program
        return morphology_program(namespace,plan)
    if plan.get("kind") == "native-phonology-voice":
        from .voice_native import voice_program
        return voice_program(namespace, plan, operations)
    if plan.get("kind") == "native-voice-correction":
        from .voice_correction_native import correction_program
        return correction_program(namespace,plan,operations)
    if plan.get("kind") == "native-voice-identity-evidence":
        from .voice_identity_observer import identity_observer_program
        return identity_observer_program(namespace,plan,operations)
    if plan.get("kind") == "native-sound-voice":
        from .sound_voice_native import voice_source_program
        return voice_source_program(namespace, plan, operations)
    if plan.get("kind") == "native-editable-original-glb":
        from .geometry_import import imported_scene_edit_program
        return imported_scene_edit_program(namespace,plan,operations)
    if plan.get("kind") == "native-editable-depth-task":
        from .geometry_depth_task_native import measured_depth_task_program
        return measured_depth_task_program(namespace,plan,operations)
    if plan.get("kind") in ("native-measured-volume-absorption", "native-measured-thin-sheet", "native-measured-uv-conductor", "native-measured-affine-absorption", "native-measured-ideal-mirror", "native-measured-dielectric-slab", "native-measured-participating-medium"):
        from .geometry_absorption_native import measured_absorption_program
        return measured_absorption_program(namespace,plan)
    if plan.get("kind") == "native-editable-axis-assembly":
        from .geometry_axis_assembly_native import axis_assembly_program
        return axis_assembly_program(namespace,plan,operations)
    if plan.get("kind") == "native-editable-character-surface":
        from .geometry_character_native import inherited_character_geometry_program
        return inherited_character_geometry_program(namespace,plan,operations)
    if plan.get("kind") == "native-editable-stereo-surface":
        from .geometry_stereo_native import stereo_program
        return stereo_program(namespace,plan,operations)
    if plan.get("kind") == "native-vector-animation-task":
        from .animation_vector_continuation import vector_task_program
        return vector_task_program(namespace,plan,operations)
    if plan.get("kind") == "native-retained-spatial-scene":
        from .spatial_retained_scene_native import source_program
        return source_program(namespace)
    if plan.get("kind") == "native-editable-surface":
        from .geometry_native import surface_program
        return surface_program(namespace, plan, operations)
    if plan.get("kind") == "native-file-construction":
        return creator_program(profile, namespace, plan, operations)
    if plan.get("kind") == "native-video-frame-perception":
        from .identification_frame_native import frame_perception_program
        return frame_perception_program(namespace, plan, operations)
    if plan.get("kind") == "native-perception":
        from .identification_native import identification_program
        return identification_program(namespace, plan, operations)
    if plan.get("kind") == "owned-program":
        # Domain providers may supply acquired/composed typed programs directly;
        # the complete AST and dependencies are retained in the owned closure.
        program = plan["program"]
        if program.get("schema") != "asterion.program/1" or program.get("numericPolicy") != "strict-reference-v1":
            raise OwnedFault("incompatible_plan", "Derivative provider program is not an admitted portable term body")
        return program
    raise OwnedFault("incomplete_plan", "Derivative production compiler is unavailable", profile=profile, kind=plan.get("kind"))


def compile_production(profile, namespace, plan, operations):
    """Bind declared nullable defaults inside the actual owned program body.

    Defaults are part of the signed mechanism, not UI-only behavior. Explicit
    non-null caller values are preserved. Contracts still expose every input
    role to native binders, including the direct construction role.
    """
    program = _compile_production(profile, namespace, plan, operations)
    defaults = plan.get("input_defaults", {})
    if not defaults:
        return program

    def replace_inputs(value):
        if isinstance(value, list):
            return [replace_inputs(item) for item in value]
        if not isinstance(value, dict):
            return value
        if value.get("op") == "const":
            return value
        if value.get("op") == "input":
            selected = call("production.inputs")
            return get(selected, value["path"]) if value.get("path") else selected
        return {key: replace_inputs(item) for key, item in value.items()}

    program = replace_inputs(program)
    original = {"op": "input", "path": ""}
    actual = {name: branch(compare("eq", get(original, "/" + name, None), const(None)), const(default),
                           get(original, "/" + name)) for name, default in defaults.items()}
    program.setdefault("functions", {})["production.inputs"] = function([], merge(original, record(**actual)))
    return program
