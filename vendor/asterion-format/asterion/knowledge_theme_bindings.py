"""Owned Theme bindings from pinned native objects and producer mechanisms.

A binding is part of the Theme's computational grammar. It identifies the
actual quantity/semantic role consumed by a constraint and the paths in the
producer's native result; it is not a receiver-side learned representation.
Acquisition is performed once for each constructed branch, before the pure
continuous solve. Missing or uncertain source state stays explicit and does
not become a zero residual or an invented canonical fact.
"""
from __future__ import annotations

from copy import deepcopy

from .knowledge_providers import (
    C, V, G, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Merge, Both, Require, Entries, Obj, fail, keyed,
    dependency_order, native_request_scope, pointer_segment,
)


_MEANING = ("role", "nativeType", "units", "frame")
_MISSING = {
    "unknown", "conflicted", "missing", "missing-evidence", "unavailable",
    "unsupported", "not-visible", "inapplicable", "deferred-review",
}


def _type(value, name):
    return G({"op": "match", "value": value,
              "pattern": {"$var": "quantity", "$type": name}}, "/matched")


def _shape(value, shape, leaf):
    """Emit bounded structural checks without coercing quantities or units."""
    if not shape:
        return _type(value, leaf)
    member = V("quantityDimension" + str(len(shape)))
    return Both(_type(value, "array"), Q("eq", Len(value), C(shape[0])),
        Q("eq", Len(Filter(value, _shape(member, shape[1:], leaf),
            "quantityDimension" + str(len(shape)))), Len(value)))


def compile_native_inputs(prefix, construction, functions):
    """Compile source reads, semantic admission and retained native evidence.

    ``nativeInputs`` maps stable local input IDs to bindings. Each binding has
    an owned ``request`` term, ``mode`` (object or invoke), an exact ``meaning``
    (role/nativeType/units/frame), a bounded ``shape`` and ``valueType``, paths
    into the actual source payload/result, and explicit admitted source states.
    Requests may depend on role bindings and previously acquired inputs. Their
    namespace/revision and optional lease assertions go to the ordinary native
    authority checks. No generic host permission or caller-supplied value can
    stand in for the source call.
    """
    sources = keyed(construction.get("nativeInputs", {}))
    sequence = dependency_order(sources)
    dispatch = Require(C(False), C(None), "unknown-Theme-native-input")
    for identity in reversed(sequence):
        source = sources[identity]
        mode = source.get("mode")
        if mode not in ("object", "invoke"):
            fail("invalid_Theme_native_input", "A Theme input must read an actual native Object or invoke its producer", input=identity)
        request = source.get("request")
        if not isinstance(request, dict) or not request.get("op"):
            fail("unmaterialized_Theme_native_input", "A native input needs its owned source request operation", input=identity)
        meaning = source.get("meaning", {})
        if any(not isinstance(meaning.get(name), str) or not meaning[name] for name in _MEANING):
            fail("untyped_Theme_native_input", "A native input must declare its semantic role, type, units and frame", input=identity)
        paths = source.get("paths", {})
        required_paths = ("value", "status", "evidence", *_MEANING)
        if any(not isinstance(paths.get(name), str) or not paths[name].startswith("/") for name in required_paths):
            fail("unbound_Theme_native_input", "Native quantity semantics and evidence need explicit source paths", input=identity)
        if "uncertainty" in paths and (not isinstance(paths["uncertainty"], str) or not paths["uncertainty"].startswith("/")):
            fail("unbound_Theme_native_input", "Uncertainty must refer to the actual source value", input=identity)
        statuses = source.get("acceptedStatuses", ())
        if not statuses or not isinstance(statuses, list) or any(not isinstance(s, str) or not s or s in _MISSING for s in statuses):
            fail("invalid_Theme_source_status", "An unavailable or uncertain source state cannot certify a required Theme input", input=identity)
        shape = source.get("shape", [])
        if not isinstance(shape, list) or len(shape) > 8 or any(type(n) is not int or n < 0 for n in shape):
            fail("invalid_Theme_quantity_shape", "A native quantity needs a finite explicit dimensional extent", input=identity)
        value_type = source.get("valueType")
        if value_type not in ("number", "integer", "string", "boolean", "object"):
            fail("invalid_Theme_quantity_type", "A Theme input needs its actual native value kind", input=identity)
        if type(source.get("required", True)) is not bool:
            fail("invalid_Theme_input_requirement", "Native input requirement must be explicit Boolean state", input=identity)
        required = C(source.get("required", True))
        scoped = native_request_scope(V("request"), required=("namespace", "revision"))
        exact_pin = Both(_type(G(V("request"), "/namespace", C(None)), "string"),
            Q("ne", G(V("request"), "/namespace", C("")), C("")),
            _type(G(V("request"), "/revision", C(None)), "string"),
            Q("ne", G(V("request"), "/revision", C("")), C("")),
            Q("ne", G(V("request"), "/revision", C("")), C("latest")))
        if mode == "object":
            scoped = Merge(scoped, R(operation=C("get"), kind=C("objects"),
                id=G(V("request"), "/id"), limit=C(1)))
            call = {"op": "native.query", "request": scoped}
            payload = T(Q("eq", Len(G(V("reply"), "/records")), C(1)),
                G(At(G(V("reply"), "/records"), C(0)), "/payload"), C(None))
            pin = Both(Q("eq", G(V("reply"), "/namespace"), G(V("request"), "/namespace")),
                Q("eq", G(V("reply"), "/revision"), G(V("request"), "/revision")))
            subject = R(object=G(V("request"), "/id"))
            receipt = R(kind=C("native-object-read"), namespace=G(V("reply"), "/namespace"),
                revision=G(V("reply"), "/revision"), object=G(V("request"), "/id"),
                recordDigest={"op": "digest", "domain": "owned-Theme-native-input-record/v1", "value": G(V("reply"), "/records")})
        else:
            scoped = Merge(scoped, R(operation=G(V("request"), "/operation"),
                inputs=G(V("request"), "/inputs")))
            call = {"op": "native.invoke", "request": scoped}
            payload = G(V("reply"), "/result")
            # Invocation performs exact producer binding and authority checks;
            # its observed receipt, not a producer-returned success flag, is
            # retained for downstream materialization and historical evidence.
            pin = C(True)
            subject = R(operation=G(V("request"), "/operation"))
            receipt = G(V("reply"), "/receipt")
        quantity = lambda field: G(V("payload"), paths[field], C(None))
        semantic_match = Both(*[Q("eq", quantity(name), C(meaning[name])) for name in _MEANING])
        supported = Q("in", quantity("status"), C(statuses))
        evidence = Both(_type(quantity("evidence"), "array"), Q("gt", Len(quantity("evidence")), C(0)))
        uncertainty = quantity("uncertainty") if "uncertainty" in paths else C(None)
        typed = _shape(quantity("value"), shape, value_type)
        ready = Both(Q("ne", V("payload"), C(None)), semantic_match, supported, evidence, typed)
        row = R(id=C(identity), required=required, available=ready,
            value=T(ready, quantity("value"), C(None)), observedValue=quantity("value"), meaning=C(meaning),
            observedMeaning=R(**{name: quantity(name) for name in _MEANING}),
            status=quantity("status"), evidence=quantity("evidence"), uncertainty=uncertainty,
            source=Merge(R(namespace=G(V("request"), "/namespace"), revision=G(V("request"), "/revision")), subject),
            receipt=receipt, observations=R(semanticMatch=semantic_match, supported=supported,
                evidencePresent=evidence, typedValue=typed),
            state=T(ready, C("bound-native-input"), C("unresolved-native-input")))
        body = L([("request", deepcopy(request))], Require(exact_pin,
            L([("reply", call), ("payload", payload)], Require(pin, row, "exact-pinned-Theme-native-source")),
            "explicit-pinned-Theme-native-input"))
        dispatch = T(Q("eq", V("inputID"), C(identity)), body, dispatch)
    functions[prefix + "/native-input"] = {
        "parameters": ["inputID", "state", "context", "inputs"], "body": dispatch}
    # Iterate in source-declared dependency order. A dependent input is not
    # invoked with a missing predecessor or fabricated substitute.
    step = L([("dependencies", G(At(C(sources), V("inputID")), "/dependencies", C([]))),
        ("ready", Q("eq", Len(Filter(V("dependencies"), G(At(V("inputs"), V("dependency")), "/available"), "dependency")), Len(V("dependencies"))))],
        Merge(V("inputs"), Obj(List(List(V("inputID"), T(V("ready"),
            Call(prefix + "/native-input", V("inputID"), V("state"), V("context"), V("inputs")),
            R(id=V("inputID"), required=G(At(C(sources), V("inputID")), "/required", C(True)),
                available=C(False), value=C(None), state=C("unresolved-native-input-dependencies"),
                dependencies=V("dependencies"))))))))
    all_inputs = Fold(C(sequence), C({}), step, "inputID", "inputs")
    functions[prefix + "/bind-native-inputs"] = {"parameters": ["state", "context"], "body": L([
        ("inputs", all_inputs), ("unresolved", Filter(Entries(V("inputs")), Both(
            G(At(V("item"), C(1)), "/required"), {"op": "not", "value": G(At(V("item"), C(1)), "/available")})))],
        R(ready=Q("eq", Len(V("unresolved")), C(0)), inputs=V("inputs"),
            unresolved=Map(V("unresolved"), At(V("item"), C(0))),
            state=Merge(V("state"), R(nativeInputs=V("inputs")))))}
    return sources


def native_input_operand(value):
    """Read an already admitted native value without source calls in fitting."""
    identity = value["nativeInput"]
    if not isinstance(identity, str) or not identity:
        fail("unbound_Theme_native_operand", "A Theme operand needs its actual local native input identity")
    source = G(V("state"), "/nativeInputs/" + pointer_segment(identity), C(None))
    result = G(V("input"), "/value")
    path = value.get("path")
    if path is not None:
        if not isinstance(path, str) or not path.startswith("/"):
            fail("invalid_Theme_native_operand", "A native quantity subfield needs an exact pointer", input=identity)
        result = G(result, path)
    return L([("input", source)], Require(Both(Q("ne", V("input"), C(None)),
        G(V("input"), "/available", C(False))), result, "actual-bound-Theme-native-quantity"))
