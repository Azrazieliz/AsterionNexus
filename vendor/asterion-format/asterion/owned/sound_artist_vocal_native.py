"""Literal K05 lyric scansion and authorized E06 role realization."""
from .construction_native import and_, kind_is
from .identification_native import all_, filter_, keys, object_
from .production_native import length
from .resolver_native import array, at, bind, branch, call, compare, const, function, get, map_, merge, record, require, var


def artist_vocal_functions():
    score, native, request = var("score"), var("native"), var("request")
    role = get(request, "/role")
    event = var("event")
    original = get(event, "/nativeArtistEvent")
    events = filter_(get(score, "/events"), "event", compare("eq", get(event, "/source"), role))
    notes = map_(var("events"), "event", record(event=get(event, "/id"),
        startTick=get(original, "/startTick"), durationTicks=get(original, "/durationTicks"), velocity=get(original, "/velocity")))
    scansion = function(["score", "treatments", "request"], bind([
        ("role_authority", require(and_(compare("in", role, keys(var("treatments"))),
            kind_is(get(request, "/id"), "string"), compare("gt", length(get(request, "/id")), const(0))), const(True),
            "actual-Artist-owned-vocal-treatment-and-scoped-passage")),
        ("events", events),
        ("note_authority", require(and_(compare("gt", length(var("events")), const(0)),
            all_(var("events"), "event", compare("eq", get(event, "/kind"), const("note")))), const(True),
            "actual-Artist-vocal-role-notes")),
        ("fit", {"op":"text.scan-artist-lyrics", "request":record(style=at(var("treatments"), role),
            text=get(request, "/text"), syllables=get(request, "/syllables"), notes=notes)}),
    ], record(passages=array(record(id=get(request, "/id"), mode=const("singing"), text=get(request, "/text"),
        instruction=const(""), locale=get(request,"/locale",None),pronunciationContext=get(request,"/pronunciationContext",[]),
        events=map_(var("events"), "event", get(event, "/id")), lyrics=get(var("fit"), "/lyrics"))),
        artistScansion=var("fit"))))
    source = var("source")
    source_id = get(source, "/id")
    requests = var("requests")
    roles = var("roles")
    projected = function(["score", "native", "requests", "provider"], branch(compare("eq", requests, const([])), score, bind([
        ("scope", require(and_(kind_is(requests, "array"), compare("ne", native, const(None)),
            compare("ne", var("provider"), const(None)), compare("eq", get(score, "/nativeArtistAuthority", None), native)),
            const(True), "literal-lyrics-need-actual-Artist-authority-and-clipped-Voice")),
        ("roles", map_(requests, "request", role)),
        ("native_sources", map_(get(score, "/sources"), "source", source_id)),
        ("unique", require(and_(compare("eq", length(roles), length({"op":"unique","value":roles})),
            all_(roles, "role", compare("in", var("role"), var("native_sources")))), const(True), "unique-literal-lyric-source-roles")),
        ("treatments", get(native, "/score/arrangement/vocalTreatment", {})),
        ("parts", object_(requests, "request", role, call("sound.artist-lyric-part", score, var("treatments"), request))),
    ], merge(score, record(artistVocalRoles=roles, sources=map_(get(score, "/sources"), "source",
        branch(compare("in", source_id, roles), merge(source, record(vocal=at(var("parts"), source_id))), source)))))))
    # Keep the Artist's source specification and every instrumental binding.
    # An authorized vocal role's instrumental audition is not its Voice
    # performer. Only this verified transformation can substitute that role.
    original_ops = var("original")
    retained = function(["score", "original"], object_(
        filter_(keys(original_ops), "role", compare("eq", compare("in", var("role"), get(score, "/artistVocalRoles", [])), const(False))),
        "role", var("role"), at(original_ops, var("role"))))
    return {"sound.artist-lyric-part":scansion, "sound.artist-lyrics":projected, "sound.artist-source-operators":retained}
