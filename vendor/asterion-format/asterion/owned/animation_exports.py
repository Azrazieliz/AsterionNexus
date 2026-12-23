"""Actual conventional animation selection with explicit GIF approximations."""
from __future__ import annotations

from copy import deepcopy
from .contracts import OwnedFault
from .production_native import native_invocation
from .resolver_native import const, var, get, bind, compare, branch, require, function, record


FORMATS = ("apng", "gif", "ugoira", "mov")


def format_control():
    return {"id": "outputFormat", "label": "Output format", "type": "choice", "default": "apng",
        "options": [{"value": name, "label": {"apng": "APNG", "gif": "GIF", "ugoira": "Ugoira", "mov": "Video (MOV)"}[name]} for name in FORMATS]}


def stream_format_control():
    control=format_control()
    return {**control,"options":[option for option in control["options"] if option["value"] in ("apng","ugoira","mov")]}


def exact_ugoira_clock(delay):
    from ..knowledge_providers import C, G, Q
    milliseconds = {"op": "rational", "value": delay, "scale": C(1000)}
    return Q("eq", G(milliseconds, "/denominator"), C(1))


def ugoira_clock_policy(raw):
    if raw not in ("exact", "exact-total-nearest-millisecond"):
        raise OwnedFault("invalid_resource_profile", "Select exact Ugoira delays or an explicitly balanced exact-total clock")
    return raw


def admitted_ugoira_task_clock(delay, duration, policy):
    from ..knowledge_providers import Both, C, G, Q
    if ugoira_clock_policy(policy) == "exact":
        return exact_ugoira_clock(delay)
    span = {"op": "rational", "value": delay, "scale": C(1000)}
    return Both(exact_ugoira_clock(duration), Q("ge", G(span,"/numerator"), G(span,"/denominator")))


def playback_control():
    return {"id": "playback", "label": "Playback", "type": "choice", "default": "auto",
        "options": [{"value": "auto", "label": "Repeat if verified"}, {"value": "once", "label": "Play once"},
                    {"value": "repeat", "label": "Require a loop"}]}


def playback_functions():
    from .construction_native import or_, and_
    requested, closed = var("requested"), var("closed")
    validated = require(and_(compare("in",requested,const(["auto","once","repeat"])),
        or_(compare("ne",requested,const("repeat")),closed)),requested,"explicit-loop-requires-observed-native-closure")
    return {"animation.loop": function(["requested","closed"],bind([("choice",validated)],
        record(repeat=and_(compare("ne",var("choice"),const("once")),closed),requested=var("choice"),
            closureObserved=closed,observation=const("independent-playback-seam-samples; not artistic acceptance"))))}


def gif_policy(policy):
    """Admit actual file-owned choices; do not infer quality from encoding."""
    if not isinstance(policy, dict) or policy.get("schema") != "asterion.gif-export/1":
        raise OwnedFault("invalid_resource_profile", "GIF needs the actual file-owned palette, alpha and timing policy")
    if policy.get("palette") not in ("exact", "median-cut") or type(policy.get("maximumColors")) is not int or not 2 <= policy["maximumColors"] <= 256:
        raise OwnedFault("invalid_resource_profile", "GIF palette must fit its conventional color table")
    if type(policy.get("maximumSquaredColorError")) is not int or not 0 <= policy["maximumSquaredColorError"] <= 3 * 255 * 255:
        raise OwnedFault("invalid_resource_profile", "GIF palette approximation needs an explicit actual error bound")
    alpha = policy.get("alpha", {})
    if not isinstance(alpha, dict):
        raise OwnedFault("invalid_resource_profile", "GIF alpha conversion must be an explicit native policy")
    if alpha.get("mode") == "threshold":
        if type(alpha.get("threshold")) is not int or not 1 <= alpha["threshold"] <= 255:
            raise OwnedFault("invalid_resource_profile", "GIF partial-alpha conversion needs its actual threshold")
    elif alpha.get("mode") == "matte":
        colors = alpha.get("color")
        if not isinstance(colors, list) or len(colors) != 3 or any(type(c) is not int or not 0 <= c <= 255 for c in colors):
            raise OwnedFault("invalid_resource_profile", "GIF matte must contain three explicit color octets")
    elif alpha.get("mode") != "binary":
        raise OwnedFault("invalid_resource_profile", "GIF alpha conversion must be explicit")
    timing = policy.get("timing", {})
    if not isinstance(timing, dict):
        raise OwnedFault("invalid_resource_profile", "GIF timing must be an explicit native policy")
    if timing.get("mode") == "cumulative-round":
        error = timing.get("maximumBoundaryError", {})
        if type(error.get("numerator")) is not int or error["numerator"] < 0 or type(error.get("denominator")) is not int or error["denominator"] <= 0:
            raise OwnedFault("invalid_resource_profile", "GIF clock rounding needs its actual rational error bound")
    elif timing.get("mode") != "exact":
        raise OwnedFault("invalid_resource_profile", "GIF timing must be exact or explicitly bounded cumulative rounding")
    return deepcopy(policy)


def selected_export(namespace, entries, inputs, media, durations, *, spatial=False, periodic=None):
    """Evaluate only the selected codec; its constraints cannot block another."""
    from .resolver_native import record
    keys = {name: "spatial_" + name if spatial else "export" if name == "apng" else "export_" + name for name in FORMATS}
    if not set(keys.values()) <= entries.keys():
        raise OwnedFault("incomplete_plan", "Animation lacks an actual conventional export operation")
    def invoke(name):
        values = {"media": media, "durations": durations}
        if name in ("apng", "gif"):
            if spatial and periodic is None:
                raise OwnedFault("incomplete_plan", "Spatial loop-capable exports require the actual observed closure")
            if periodic is not None:
                values["plays"] = branch(periodic, const(0), const(1))
        return get(native_invocation(namespace, entries[keys[name]], record(**values)), "/result")
    selected = var("selected_animation_format")
    result = invoke("mov")
    for name in reversed(FORMATS[:-1]):
        result = branch(compare("eq", selected, const(name)), invoke(name), result)
    return bind([("selected_animation_format", require(compare("in", get(inputs, "/outputFormat", "apng"), const(list(FORMATS))),
        get(inputs, "/outputFormat", "apng"), "actual-selected-conventional-animation-format"))], result)


def admitted_additional_spatial_formats(inputs,prior=None):
    """Bounded same-render outputs or the exact verified retained edit bundle."""
    from .construction_native import all_,and_,length,map_,or_
    from .resolver_native import at
    formats=var("formats")
    requested=get(inputs,"/additionalOutputFormats",[])
    chosen=branch(compare("eq",requested,const(None)),const([]),requested)
    primary=get(inputs,"/outputFormat","apng")
    expected_mime={"apng":"image/apng","gif":"image/gif","ugoira":"application/zip","mov":"video/quicktime"}
    if prior is not None:
        # The protected interval edit is not an export-format change. Recover
        # only real earlier alternative encoder observations, not the native
        # animated GLB (which the owned scene lane revalidates independently).
        inherited=var("retainedFormats")
        trace=var("encoding")
        traces=get(prior,"/additionalConventionalEncodings",[])
        prior_format=get(trace,"/format")
        exact=and_(compare("eq",get(prior,"/exportFormat"),primary),
            all_(traces,"encoding",and_(compare("in",prior_format,const(list(FORMATS))),
                compare("eq",get(trace,"/mime"),at(const(expected_mime),prior_format)),
                compare("eq",length(get(trace,"/sha256")),const(64)))),
            or_(compare("eq",length(chosen),const(0)),compare("eq",chosen,inherited)))
        chosen=branch(compare("eq",prior,const(None)),chosen,
            bind([("retainedFormats",map_(traces,"encoding",prior_format))],
                require(exact,inherited,"spatial-correction-retains-the-original-conventional-export-bundle")))
    check=and_(compare("lt",length(formats),const(len(FORMATS))),
        compare("eq",length(formats),length({"op":"unique","value":formats})),
        all_(formats,"format",and_(compare("in",var("format"),const(list(FORMATS))),compare("ne",var("format"),primary))))
    return bind([("formats",chosen)],
        require(check,formats,"explicit-distinct-additional-conventional-animation-formats"))


def encode_additional_spatial_formats(namespace,entries,formats,media,durations,periodic):
    from .construction_native import map_
    return map_(formats,"extension",bind([
        ("actual",selected_export(namespace,entries,record(outputFormat=var("extension")),
            media,durations,spatial=True,periodic=periodic))
    ],record(extension=var("extension"),artifact=var("actual"))))


def attach_additional_spatial_formats(namespace,inputs,result,extra):
    """Attach the verified alternate bytes, not a second render or new solve.

    An explicitly requested codec error is returned as an actual failure of the
    requested bundle; it cannot fabricate partial success. Unrequested codecs
    are never invoked, preserving the existing single-output behavior.
    """
    from .construction_native import length,map_
    from .resolver_native import array, at, call, concat, filter_, merge
    row=var("row")
    ext=get(row,"/extension")
    typed=get(row,"/artifact")
    outputs=var("base")
    original_output=at(get(outputs,"/objects"),const(0))
    original_construction=at(get(outputs,"/objects"),const(1))
    formatter=concat(const("Asterion-output."),ext)
    original_artifacts=get(outputs,"/artifacts")
    original_exports=get(original_output,"/payload/exports")
    first_artifact=at(original_artifacts,const(0))
    first_export=at(original_exports,const(0))
    existing=var("existing")
    additions=map_(extra,"row",bind([
        ("identity",call("identity",const(namespace),get(inputs,"/seed"),record(scope=get(outputs,"/construction"),
            role=const("same-spatial-render-conventional-output"),extension=ext))),
        ("filename",formatter),
    ],record(artifact=record(id=var("identity"),bytes=get(typed,"/bytes"),mime=get(typed,"/mime"),
                sha256=get(typed,"/sha256"),filename=var("filename"),construction=get(outputs,"/construction")),
            export=record(format=ext,resource=var("identity"),filename=var("filename")),
            trace=record(format=ext,mime=get(typed,"/mime"),sha256=get(typed,"/sha256"),codec=get(typed,"/metadata",None)))))
    primary_artifacts=concat(array(first_artifact),map_(var("additional"),"added",get(var("added"),"/artifact")),
        filter_(original_artifacts,"existing",compare("ne",get(existing,"/id"),get(first_artifact,"/id"))))
    primary_exports=concat(array(first_export),map_(var("additional"),"added",get(var("added"),"/export")),
        filter_(original_exports,"existing",compare("ne",get(existing,"/resource"),get(first_export,"/resource"))))
    presented=merge(original_output,record(payload=merge(get(original_output,"/payload"),record(exports=primary_exports))))
    metadata=record(additionalConventionalEncodings=map_(var("additional"),"added",get(var("added"),"/trace")))
    construction=merge(original_construction,record(payload=merge(get(original_construction,"/payload"),metadata)))
    with_extras=bind([("additional",additions)],merge(outputs,
        record(artifacts=primary_artifacts,objects=array(presented,construction))))
    return bind([("base",result)],branch(compare("eq",length(extra),const(0)),outputs,with_extras))
