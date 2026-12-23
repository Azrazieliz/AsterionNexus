"""Matched native musical observations through one actual Sound producer.

The two Artist files develop identical pitched/timed input material. Each
retains its own operations, tempo-aligned score, synthesis and processing.
Sound independently renders and retains the actual paired audio and stems.
"""
from ..knowledge_providers import (
    At, Both, C, Call, Filter, G, I, L, Len, List, Map, Merge, Program, Q, R,
    Range, Require, T, V, Z, ordinary_contract,
)
from .production_native import scoped_request


ARTIST_DEVELOPMENT_EXPORT = "artist.prepare-development"


def study_contract():
    contract = ordinary_contract("sound", "artist-study",
        ["reference", "candidate", "referenceSettings", "candidateSettings", "brief", "seed"],
        ["artifacts", "objects", "outputs", "studyObject", "comparisonReceipt", "state"])
    for role in ("reference", "candidate"):
        contract["inputs"][role].update(semantic_id="asterion:sound/artist-development-provider", native_type="asterion:native-operation-handle")
    contract["inputs"]["brief"].update(semantic_id="asterion:sound/matched-musical-brief", native_type="asterion:musical-brief")
    return contract


def _honest_score():
    """Derive the comparable material from actual Artist lineage, not labels."""
    score, expected = V("score"), V("source")
    lineage = Filter(G(score, "/score/arrangement/motifs"),
        Q("eq", G(V("item"), "/relation/sourceKind", C("")), C("caller-supplied-motif")))
    observed, requested = V("motifNotes"), G(V("brief"), "/motif/events")
    witness = Map(observed, R(pitch=G(V("item"), "/pitch"), startTick=G(V("item"), "/startTick"),
        durationTicks=G(V("item"), "/durationTicks"), anchor=G(V("item"), "/anchor")))
    expected_note = At(requested, V("item"))
    actual_note = At(observed, V("item"))
    cross = lambda path: Q("eq",
        Z("mul", G(actual_note, path), G(V("brief"), "/motif/ticksPerBeat")),
        Z("mul", G(expected_note, path), G(V("brief"), "/ticksPerBeat")))
    matches_inputs = Filter(Range(C(0), Len(observed)), Both(
        Q("eq", G(actual_note, "/degree"), G(expected_note, "/degree")),
        Q("eq", G(actual_note, "/anchor"), G(expected_note, "/anchor")),
        cross("/startTick"), cross("/durationTicks")))
    source_notes = L([("motifNotes", G(At(V("lineage"), C(0)), "/relation/sourceEvents"))],
        Require(Both(Q("gt", Len(requested), C(0)), Q("eq", Len(observed), Len(requested)),
            Q("eq", Len(matches_inputs), Len(requested))), witness, "Artist-source-notes-match-the-exact-input-brief"))
    return {"parameters": ["score", "source", "settings", "brief"], "body": Require(Both(
        Q("eq", G(score, "/authority"), G(expected, "/namespace")),
        Q("eq", G(score, "/source/namespace"), G(expected, "/namespace")),
        Q("eq", G(score, "/source/revision"), G(expected, "/revision")),
        Q("eq", G(score, "/source/era"), G(V("settings"), "/era")),
        Q("eq", G(score, "/clock/ticksPerBeat"), G(V("brief"), "/ticksPerBeat")),
        Q("eq", G(score, "/clock/tempoBeatsPerMinute"), G(V("brief"), "/tempoBeatsPerMinute")),
        Q("eq", G(score, "/score/metre"), G(V("brief"), "/metre"))),
        L([("lineage", lineage)], Require(Q("eq", Len(V("lineage")), C(1)), source_notes, "Artist-used-the-commonly-supplied-motif-once")),
        "actual-Artist-source-and-common-study-clock")}


def _paired_audio():
    envelope, result = V("envelope"), V("result")
    matches = Filter(G(result, "/objects"), Q("eq", G(V("item"), "/id"), V("mixID")))
    resource = G(V("mix"), "/payload/resource")
    artifact = Filter(G(result, "/artifacts"), Q("eq", G(V("item"), "/id"), resource))
    lyric_request = V("lyricRequest")
    vocal_role = V("vocalRole")
    actual_parts = Filter(G(V("mix"), "/payload/score/sources"),
        Q("eq", G(V("item"), "/id"), vocal_role))
    actual_stems = Filter(G(V("mix"), "/payload/stems"), Q("eq", G(V("item"), "/id"), vocal_role))
    vocal_receipt = T(Q("eq", lyric_request, C(None)), C(None), L([
        ("parts", Require(Q("eq", Len(actual_parts), C(1)), actual_parts, "actual-selected-Artist-vocal-role")),
        ("stems", Require(Q("eq", Len(actual_stems), C(1)), actual_stems, "separately-audible-Artist-vocal-role")),
        ("source", At(V("parts"), C(0))),
        ("passages", G(V("source"), "/vocal/passages")),
        ("passage", At(Require(Q("eq", Len(V("passages")), C(1)), V("passages"), "actual-literal-Artist-vocal-passage"), C(0))),
    ], Require(Both(Q("eq", G(V("passage"), "/id"), G(lyric_request, "/id")),
        Q("eq", G(V("passage"), "/text"), G(lyric_request, "/text")),
        Q("eq", G(V("passage"), "/mode"), C("singing"))), R(role=vocal_role,
        stem=G(At(V("stems"), C(0)), "/object"), scansion=G(V("source"), "/vocal/artistScansion")),
        "same-literal-lyrics-in-each-actual-playable-Artist-study-take")))
    return {"parameters": ["envelope", "score", "revision", "namespace", "renderOperation", "lyricRequest", "vocalRole"], "body": L([
        ("result", G(envelope, "/result")),
        ("mixID", At(Require(Q("eq", Len(G(result, "/outputs")), C(1)), G(result, "/outputs"), "one-actual-Sound-study-mix"), C(0))),
        ("mix", At(Require(Q("eq", Len(matches), C(1)), matches, "mix-resolves-to-actual-Sound-object"), C(0))),
        ("artifacts", artifact)],
        Require(Both(Q("eq", G(envelope, "/namespace"), V("namespace")), Q("eq", G(envelope, "/revision"), V("revision")),
            Q("eq", G(envelope, "/mechanism"), V("renderOperation")), Q("eq", G(V("mix"), "/type"), C("media:audio")),
            Q("eq", G(V("mix"), "/payload/sameTimeOrigin"), C(True)), Q("eq", G(V("mix"), "/payload/nativeScore"), V("score")),
            Q("gt", G(V("mix"), "/payload/sampleRate"), C(0)), Q("gt", G(V("mix"), "/payload/samples"), C(0)),
            Q("eq", Len(V("artifacts")), C(1)), Q("eq", G(At(V("artifacts"), C(0)), "/mime"), C("audio/wav"))),
            R(object=V("mixID"), sampleRate=G(V("mix"), "/payload/sampleRate"), samples=G(V("mix"), "/payload/samples"),
                sha256=G(At(V("artifacts"), C(0)), "/sha256"), retainedStems=G(V("mix"), "/payload/stems"),
                vocalTreatment=vocal_receipt, executionReceipt=G(envelope, "/receipt")),
            "actual-playable-common-origin-Sound-observation"))}


def artist_study_program(namespace, profile_id, render_operation, production_defaults):
    brief = I("/brief")
    seed = I("/seed")
    revision = G(V("owner"), "/revision")
    clock = G(brief, "/tempoBeatsPerMinute")
    shared_lyrics = G(brief, "/lyrics", C(None))
    def vocal_role(side):
        return G(I("/" + side + "Settings"), "/vocalRole", C(None))
    requested_beats = Z("mul", G(brief, "/metre/beatsPerBar"), G(brief, "/bars"))
    durations = {"op": "rational", "value": requested_beats, "scale": R(
        numerator=Z("mul", C(60), G({"op": "rational", "value": clock}, "/denominator")),
        denominator=G({"op": "rational", "value": clock}, "/numerator"))}
    owner = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=C("self"), id=C(profile_id), limit=C(1))}

    def prepare(side):
        source, settings = I("/" + side), I("/" + side + "Settings")
        notes = R(key=G(settings, "/key"), family=G(settings, "/family"),
            ticksPerBeat=G(brief, "/motif/ticksPerBeat"), events=G(brief, "/motif/events"))
        parameters = R(era=G(settings, "/era"), bars=G(brief, "/bars"), tonic=G(brief, "/tonic"),
            ticksPerBeat=G(brief, "/ticksPerBeat"), tempoBeatsPerMinute=clock, seed=seed, motif=notes,
            producer=R(namespace=C(namespace), revision=revision))
        return {"op": "native.invoke", "request": scoped_request(source,
            operation=C(ARTIST_DEVELOPMENT_EXPORT), inputs=parameters)}

    def render(side):
        lyric_inputs = T(Q("eq", shared_lyrics, C(None)), C({}), R(
            voiceProvider=G(shared_lyrics, "/voiceProvider"),
            voiceLyrics=List(R(role=vocal_role(side), id=G(shared_lyrics, "/id"),
                text=G(shared_lyrics, "/text"), syllables=G(shared_lyrics, "/syllables"),
                locale=G(shared_lyrics,"/locale",C(None)),pronunciationContext=G(shared_lyrics,"/pronunciationContext",C([]))))))
        return {"op": "native.invoke", "request": R(namespace=C(namespace), revision=C("self"), operation=C(render_operation),
            inputs=Merge(Merge(C(production_defaults), R(revision=revision, instruction=C("Matched Artist study"),
                seed=seed, nativeScore=V(side + "Score"))), lyric_inputs))}

    owner_valid = Require(Q("eq", Len(G(V("owner"), "/records")), C(1)), C(True), "exact-Sound-study-owner-profile")
    left, right = V("referenceAudio"), V("candidateAudio")
    receipt = R(schema=C("asterion.matched-artist-study/1"), brief=brief,
        sameSourceMaterial=V("commonMaterial"), fixedProducer=R(namespace=C(namespace), revision=revision, mechanism=C(render_operation)),
        reference=Merge(left, R(artist=G(V("referenceScore"), "/source"), settings=I("/referenceSettings"),
            constructionReceipt=G(V("referencePrepared"), "/result/constructionReceipt"))),
        candidate=Merge(right, R(artist=G(V("candidateScore"), "/source"), settings=I("/candidateSettings"),
            constructionReceipt=G(V("candidatePrepared"), "/result/constructionReceipt"))),
        commonFormSeconds=V("expectedDuration"), musicalAcceptance=C("pending-independent-listening"))
    study = R(id=V("studyID"), kind=C("Object"), type=C("artist:study"), authority=C(namespace),
        payload=R(title=C("Matched Artist comparison"), role=C("executable.results"), comparisons=List(R(
            reference=G(left, "/object"), generated=G(right, "/object"), alignment=R(
                offsetSeconds=C({"numerator": 0, "denominator": 1}), commonFormSeconds=V("expectedDuration")))), comparisonReceipt=V("comparison")))
    return Program(L([("owner", owner), ("ownerBound", owner_valid)], Require(Both(
        Q("ne", G(I("/reference"), "/namespace"), G(I("/candidate"), "/namespace")),
        Q("eq", G(I("/reference"), "/operation"), C(ARTIST_DEVELOPMENT_EXPORT)),
        Q("eq", G(I("/candidate"), "/operation"), C(ARTIST_DEVELOPMENT_EXPORT)),
        Q("gt", G(brief, "/bars"), C(0)), Q("gt", G(brief, "/ticksPerBeat"), C(0)), Q("gt", clock, C(0))),
        L([("expectedDuration", durations), ("referencePrepared", prepare("reference")), ("candidatePrepared", prepare("candidate")),
            ("referenceScore", G(V("referencePrepared"), "/result/nativeScore")),
            ("candidateScore", G(V("candidatePrepared"), "/result/nativeScore")),
            ("referenceMaterial", Call("study.material", V("referenceScore"), I("/reference"), I("/referenceSettings"), brief)),
            ("candidateMaterial", Call("study.material", V("candidateScore"), I("/candidate"), I("/candidateSettings"), brief)),
            ("commonMaterial", Require(Both(Q("eq", V("referenceMaterial"), V("candidateMaterial")),
                Q("eq", G(V("referenceScore"), "/pitch"), G(V("candidateScore"), "/pitch"))),
                V("referenceMaterial"), "same-actual-pitches-rhythms-anchors-and-tuning")),
            ("referenceTake", render("reference")), ("candidateTake", render("candidate")),
            ("referenceAudio", Call("study.mix", V("referenceTake"), V("referenceScore"), revision, C(namespace), C(render_operation), shared_lyrics, vocal_role("reference"))),
            ("candidateAudio", Call("study.mix", V("candidateTake"), V("candidateScore"), revision, C(namespace), C(render_operation), shared_lyrics, vocal_role("candidate"))),
            ("minimumSamples", {"op": "rational", "value": V("expectedDuration"), "scale": G(left, "/sampleRate")})],
            Require(Both(Q("eq", G(left, "/sampleRate"), G(right, "/sampleRate")),
                    Q("ne", G(left, "/object"), G(right, "/object")),
                    Q("eq", G(V("minimumSamples"), "/denominator"), C(1)),
                    Q("ge", G(left, "/samples"), G(V("minimumSamples"), "/numerator")),
                    Q("ge", G(right, "/samples"), G(V("minimumSamples"), "/numerator"))),
                L([("comparison", receipt), ("studyID", {"op": "identity", "namespace": C(namespace),
                    "seed": R(seed=seed, inputs=I(), actual=V("comparison")), "stream": "matched-artist-study"})],
                    R(artifacts=C([]), objects=List(study), outputs=List(V("studyID"),
                        R(index=C(0), production=V("referenceTake")), R(index=C(1), production=V("candidateTake"))),
                        studyObject=V("studyID"), comparisonReceipt=V("comparison"), state=C("unaccepted-matched-native-observation"))),
                "two-retained-independent-mixes-cover-the-same-form-sample-clock")),
        "two-different-bound-Artist-files-and-explicit-common-clock")), {
        "study.material": _honest_score(), "study.mix": _paired_audio(),
    })
