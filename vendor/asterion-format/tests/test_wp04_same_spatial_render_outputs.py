"""Future authored checks for the ordinary same-render spatial output bundle."""
from asterion.owned.animation_exports import (
    admitted_additional_spatial_formats,attach_additional_spatial_formats,encode_additional_spatial_formats,
)
from asterion.owned.resolver_native import get,var


def walk(term):
    if isinstance(term,dict):
        yield term
        for child in term.values():
            yield from walk(child)
    elif isinstance(term,list):
        for child in term:
            yield from walk(child)


def test_same_render_uses_actual_owned_codecs_no_geometry_or_source_replan():
    entries={f"spatial_{name}":"codec("+name+")" for name in ("apng","gif","ugoira","mov")}
    frames=var("exact-retained-render")
    durations=var("exact-retained-clock")
    periodic=var("observed-loop")
    authored=encode_additional_spatial_formats("namespace",entries,var("checked-formats"),frames,durations,periodic)
    calls=[term["request"]["fields"] for term in walk(authored) if term.get("op")=="native.invoke"]
    assert {row["operation"]["value"] for row in calls}==set(entries.values())
    assert all(row["inputs"]["fields"]["media"]==frames and row["inputs"]["fields"]["durations"]==durations for row in calls)
    opts=admitted_additional_spatial_formats(var("ordinary-inputs"))
    assert any(term.get("path")=="/additionalOutputFormats" for term in walk(opts))
    attached=attach_additional_spatial_formats("namespace",var("ordinary-inputs"),var("base-result"),var("authored-encodings"))
    assert not any(term.get("op")=="native.invoke" for term in walk(attached))
    assert any("additionalConventionalEncodings" in term.get("fields",{}) for term in walk(attached))
