"""Portable Artist reconstruction from actual aligned musical observations.

Semi-Markov duration/transition factors, transposition-invariant motif factors
and role-specific arrangement distributions are computed from retained note
events. Unknown functions in independent works remain unsupported. No genre
template, generated score proposal or artist name supplies observed counts.
"""
from __future__ import annotations

from .knowledge_providers import C,V,I,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Either,Require,Range,Entries,Obj
from .owned.knowledge_reconstruction_native import G,All,Not,Unique,Sum,Max,Flat


def music_source_functions(namespace, plan, operations):
    """Materialize selected acoustic samples from exact authorized originals.

    Native source I/O precedes the pure fitting attempt. A model-proposed signal
    never reaches the numerical fitter; only actual decoded bytes do.
    """
    from .owned.production_native import resource_functions, native_invocation
    functions=resource_functions()
    policy=plan["reconstruction_policy"].get("acoustics")
    if policy is None:
        return functions
    decode=operations[plan["entries"]["audio_decode"]]
    selected=G(V("row"),"/sourceSelection")
    matching=Filter(I("/evidence"),Q("eq",G(V("item"),"/root"),G(V("selection"),"/root")))
    source=At(Require(Q("eq",Len(matching),C(1)),matching,"one-exact-acoustic-original"),C(0))
    decoded=G(native_invocation(namespace,decode,R(bytes=G(V("read"),"/bytes"),track=G(V("selection"),"/track",None))),"/result")
    start=G(V("selection"),"/startSample");end=G(V("selection"),"/endSample")
    channel_rows=G(V("selection"),"/channels")
    values=Flat(Map(channel_rows,Map(Range(start,end),At(G(V("decoded"),"/audio/values"),
        Z("add",Z("mul",V("channel"),G(V("decoded"),"/audio/shape/2")),V("sample"))),"sample"),"channel"))
    actual=Merge(V("row"),R(signal=R(shape=List(C(1),Len(channel_rows),Z("sub",end,start)),values=values,dtype=C("float64")),
        sampleRate=G(V("decoded"),"/sampleRate"),onsetSample=Z("sub",G(V("row"),"/onsetSample"),start),
        sourceSha256=G(V("decoded"),"/sourceSha256"),sampleBinding=V("selection"),signalOrigin=C("actual-decoded-original-samples")))
    body=L([("selection",selected),("source",source),("descriptor",G(V("source"),"/native/nativeResource/descriptor")),
        ("sourceBound",Require(Both(Q("in",G(V("source"),"/root"),G(V("row"),"/sourceRoots")),
            Q("eq",G(V("source"),"/sha256"),G(V("selection"),"/sha256")),
            Q("eq",G(V("descriptor"),"/sha256"),G(V("source"),"/sha256")),
            Q("le",G(V("descriptor"),"/size"),C(policy["maximumSourceBytes"]))),C(True),"actual-acoustic-source-byte-binding")),
        ("read",Call("read_resource",G(V("source"),"/native/nativeResource/source"))),
        ("readBound",Require(Both(Q("eq",G(V("read"),"/metadata/size"),G(V("descriptor"),"/size")),
            Q("eq",{"op":"bytes.sha256","value":G(V("read"),"/bytes")},G(V("source"),"/sha256"))),C(True),"exact-acoustic-source-read")),
        ("decoded",decoded)],Require(Both(Q("eq",G(V("decoded"),"/sourceSha256"),G(V("source"),"/sha256")),
            Q("eq",G(V("decoded"),"/sampleRate"),G(V("row"),"/sampleRate")),
            Q("eq",G(V("decoded"),"/audio/shape/0"),C(1)),Q("ge",start,C(0)),Q("gt",end,start),
            Q("le",end,G(V("decoded"),"/audio/shape/2")),Q("le",Z("sub",end,start),C(policy["maximumSamples"])),
            Q("gt",Len(channel_rows),C(0)),Q("eq",Len(Unique(channel_rows)),Len(channel_rows)),
            All(channel_rows,Both(Q("ge",V("item"),C(0)),Q("lt",V("item"),G(V("decoded"),"/audio/shape/1")))),
            Q("ge",G(V("row"),"/onsetSample"),start),Q("le",Z("add",G(V("row"),"/onsetSample"),G(V("row"),"/gateSamples")),end)),
        actual,"acoustic-fit-uses-complete-selected-original-sample-window"))
    functions["music.prepare-source"]={"parameters":["row"],"body":T(Q("eq",G(V("row"),"/kind"),C("acoustic-articulation")),body,V("row"))}
    return functions


def music_functions(policy):
    f={}
    def define(name,args,body): f[name]={"parameters":args,"body":body}
    # A renamed/transcribed recording or a second contribution from the same
    # declared recording session cannot become independent held-out evidence.
    # Check all admitted K05 systems together, not just one fitted grammar.
    def split_field(path):
        tagged=Filter(V("rows"),Q("ne",G(V("item"),path,""),C("")))
        keys=Unique(Map(tagged,G(V("item"),path)))
        return All(keys,Q("eq",Len(Unique(Map(Filter(tagged,Q("eq",G(V("item"),path),V("group"))),
            G(V("item"),"/partition")))),C(1)),"group")
    define("music.source-splits",["rows"],Both(split_field("/sourceAudioSha256"),split_field("/sourceSession")))
    define("music.histogram",["values"],Map(Unique(V("values")),R(value=V("value"),weight=Len(Filter(V("values"),Q("eq",V("item"),V("value"))))),"value"))
    define("music.weights",["rows","value"],Fold(Filter(V("rows"),Q("eq",G(V("item"),"/value"),V("value"))),C(0),Z("add",V("acc"),G(V("item"),"/weight"))))
    define("music.weighted",["rows"],Map(Unique(Map(V("rows"),G(V("item"),"/value"))),R(value=V("value"),weight=Call("music.weights",V("rows"),V("value"))),"value"))
    segments=G(V("row"),"/sequence")
    define("music.sequence",["row"],Require(Both(Q("gt",Len(segments),C(0)),Q("le",Len(segments),C(policy["maximumObservations"])),
        Q("gt",G(V("row"),"/ticksPerBeat"),C(0)),Q("gt",G(V("row"),"/posteriorWeight"),C(0)),
        All(Range(C(0),Len(segments)),Both(Q("gt",G(At(segments,V("i")),"/durationTicks"),C(0)),
            T(Q("eq",V("i"),C(0)),C(True),Q("eq",G(At(segments,V("i")),"/startTick"),Z("add",
                G(At(segments,Z("sub",V("i"),C(1))),"/startTick"),G(At(segments,Z("sub",V("i"),C(1))),"/durationTicks"))))),"i")),
        Map(Range(C(0),Len(segments)),Merge(At(segments,V("i")),R(weight=G(V("row"),"/posteriorWeight"),
            sourceWork=G(V("row"),"/sourceWork"),observation=G(V("row"),"/id"),first=Q("eq",V("i"),C(0)),
            last=Q("eq",V("i"),Z("sub",Len(segments),C(1))),next=T(Q("lt",Z("add",V("i"),C(1)),Len(segments)),
                G(At(segments,Z("add",V("i"),C(1))),"/function"),C(False)))),"i"),"actual-contiguous-native-musical-clock"))
    fit_segments=Flat(Map(V("fit"),Call("music.sequence",V("item"))))
    same=Filter(V("segments"),Q("eq",G(V("item"),"/function"),V("state")))
    weighted=lambda rows,field: Call("music.weighted",Map(rows,R(value=G(V("item"),field),weight=G(V("item"),"/weight"))))
    states=Obj(Map(Unique(Map(V("segments"),G(V("item"),"/function"))),List(V("state"),R(
        durations=weighted(same,"/durationTicks"),
        next=weighted(Filter(same,Q("ne",G(V("item"),"/next"),C(False))),"/next"),
        nativeContent=Unique(Map(same,G(V("item"),"/nativeContent",{}))),
        sourceWorks=Unique(Map(same,G(V("item"),"/sourceWork"))))),"state"))
    heldout_events=Flat(Map(V("selection"),Call("music.sequence",V("item"))))
    selected_state=At(V("states"),G(V("event"),"/function"))
    missing=Either(Not(Q("in",G(V("event"),"/function"),Map(Entries(V("states")),At(V("item"),C(0))))),
        T(Q("in",G(V("event"),"/function"),Map(Entries(V("states")),At(V("item"),C(0)))),
            Either(Not(Q("in",G(V("event"),"/durationTicks"),Map(G(selected_state,"/durations"),G(V("item"),"/value")))),
                Both(Q("ne",G(V("event"),"/next"),C(False)),Not(Q("in",G(V("event"),"/next"),Map(G(selected_state,"/next"),G(V("item"),"/value")))))),C(True)))
    define("music.grammar",["fit","selection"],L([("segments",fit_segments),("states",states),
        ("selectionEvents",heldout_events),("missing",Filter(V("selectionEvents"),missing,"event")),
        ("unsupportedFraction",A("div",Len(V("missing")),Len(V("selectionEvents"))))],
        Require(Q("le",V("unsupportedFraction"),C(policy["maximumSelectionRms"])),R(schema=C("asterion.fitted-native-musical-grammar/1"),
            kind=G(At(V("fit"),C(0)),"/kind"),era=G(At(V("fit"),C(0)),"/era"),ticksPerBeat=G(At(V("fit"),C(0)),"/ticksPerBeat"),
            starts=weighted(Filter(V("segments"),G(V("item"),"/first")),"/function"),ends=Unique(Map(Filter(V("segments"),G(V("item"),"/last")),G(V("item"),"/function"))),
            states=V("states"),selectionUnsupported=V("missing"),selectionUnsupportedFraction=V("unsupportedFraction"),
            scope=C("actual-aligned-semi-Markov-duration-and-transition-factors")),"unknown-musical-functions-in-independent-works")))
    notes=G(V("row"),"/notes")
    define("music.notes",["row"],Require(Both(Q("gt",Len(notes),C(0)),Q("le",Len(notes),C(policy["maximumObservations"])),
        Q("gt",G(V("row"),"/ticksPerBeat"),C(0)),All(Range(C(0),Len(notes)),Both(
            Q("gt",G(At(notes,V("i")),"/durationTicks"),C(0)),Q("ge",G(At(notes,V("i")),"/velocity"),C(0)),
            Q("le",G(At(notes,V("i")),"/velocity"),C(1)),T(Q("eq",V("i"),C(0)),C(True),
                Q("ge",G(At(notes,V("i")),"/startTick"),G(At(notes,Z("sub",V("i"),C(1))),"/startTick")))),"i")),notes,"observed-native-musical-note-order"))
    define("music.motif",["row"],L([("notes",Call("music.notes",V("row"))),("first",At(V("notes"),C(0)))],R(
        intervals=Map(Range(C(1),Len(V("notes"))),Z("sub",G(At(V("notes"),V("i")),"/pitch"),G(At(V("notes"),Z("sub",V("i"),C(1))),"/pitch")),"i"),
        relativePitches=Map(V("notes"),Z("sub",G(V("item"),"/pitch"),G(V("first"),"/pitch"))),
        durations=Map(V("notes"),G(V("item"),"/durationTicks")),
        onsets=Map(V("notes"),Z("sub",G(V("item"),"/startTick"),G(V("first"),"/startTick"))),
        articulations=Map(V("notes"),G(V("item"),"/articulation")),velocities=Map(V("notes"),G(V("item"),"/velocity")),
        sourceWork=G(V("row"),"/sourceWork"),observation=G(V("row"),"/id"),role=G(V("row"),"/role"),notes=V("notes"))))
    # Infer discrete interval inversion and retrograde with a single actual
    # rational duration scaling. No pair is declared related merely because
    # an embedding or generated artist label is similar.
    pair_relations=T(Q("eq",Len(G(V("left"),"/notes")),Len(G(V("right"),"/notes"))),
        Flat(Map(C([False,True]),Map(C([1,-1]),Call("music.relation",V("left"),V("right"),V("reverse"),V("sign")),"sign"),"reverse")),C([]))
    relations=Flat(Map(Range(C(0),Len(V("motifs"))),Flat(Map(Range(Z("add",V("a"),C(1)),Len(V("motifs"))),
        L([("left",At(V("motifs"),V("a"))),("right",At(V("motifs"),V("b")))],pair_relations),"b")),"a"))
    # Flatten candidate rows after evaluating both orientations and signs.
    pitch_match=Q("eq",G(At(V("b"),V("i")),"/pitch"),Z("add",V("transpose"),Z("mul",V("sign"),G(At(V("a"),V("i")),"/pitch"))))
    duration_match=Q("eq",Z("mul",G(At(V("b"),V("i")),"/durationTicks"),V("denominator")),
        Z("mul",G(At(V("a"),V("i")),"/durationTicks"),V("numerator")))
    define("music.relation",["left","right","reverse","sign"],L([
        ("a",G(V("left"),"/notes")),("b",G(V("right"),"/notes")),
        ("a",T(V("reverse"),Map(Range(C(0),Len(V("a"))),At(V("a"),Z("sub",Z("sub",Len(V("a")),C(1)),V("item")))),V("a"))),
        ("numerator",G(At(V("b"),C(0)),"/durationTicks")),("denominator",G(At(V("a"),C(0)),"/durationTicks")),
        ("transpose",Z("sub",G(At(V("b"),C(0)),"/pitch"),Z("mul",V("sign"),G(At(V("a"),C(0)),"/pitch"))))],R(
            supported=All(Range(C(0),Len(V("a"))),Both(pitch_match,duration_match),"i"),
            fromObservation=G(V("left"),"/observation"),toObservation=G(V("right"),"/observation"),
            retrograde=V("reverse"),inversion=Q("eq",V("sign"),C(-1)),transpose=V("transpose"),
            augmentation=R(numerator=V("numerator"),denominator=V("denominator")),sourceWorks=List(G(V("left"),"/sourceWork"),G(V("right"),"/sourceWork")))))
    define("music.motifs",["fit","selection"],L([("motifs",Map(V("fit"),Call("music.motif",V("item")))),
        ("heldout",Map(V("selection"),Call("music.motif",V("item")))),
        ("relations",relations)],R(schema=C("asterion.fitted-native-motif-factors/1"),
            intervals=Call("music.histogram",Flat(Map(V("motifs"),G(V("item"),"/intervals")))),
            rhythms=Call("music.histogram",Flat(Map(V("motifs"),G(V("item"),"/durations")))),
            articulations=Call("music.histogram",Flat(Map(V("motifs"),G(V("item"),"/articulations")))),
            velocities=Call("music.histogram",Flat(Map(V("motifs"),G(V("item"),"/velocities")))),
            observedRelations=Filter(V("relations"),G(V("item"),"/supported")),
            exactSourceFingerprints=Map(Concat(V("motifs"),V("heldout")),R(sourceWork=G(V("item"),"/sourceWork"),
                observation=G(V("item"),"/observation"),relativePitches=G(V("item"),"/relativePitches"),onsets=G(V("item"),"/onsets"),durations=G(V("item"),"/durations"))),
            heldoutMotifs=V("heldout"),independentOriginalityAndAudibleJudgment=C("required"))))
    ordered={"op":"sort","value":Map(V("notes"),G(V("item"),"/pitch")),"order":"numeric"}
    define("music.arrangement",["fit","selection"],L([("notes",Flat(Map(V("fit"),Call("music.notes",V("item"))))),
        ("pitches",ordered),("heldout",Flat(Map(V("selection"),Call("music.notes",V("item"))))),
        ("low",At(V("pitches"),C(0))),("high",At(V("pitches"),Z("sub",Len(V("pitches")),C(1))))],R(
            schema=C("asterion.fitted-native-role-factors/1"),role=G(At(V("fit"),C(0)),"/role"),
            observedRange=List(V("low"),V("high")),preferredPitch=At(V("pitches"),Z("div",Len(V("pitches")),C(2))),
            articulation=Call("music.histogram",Map(V("notes"),G(V("item"),"/articulation"))),
            velocity=Call("music.histogram",Map(V("notes"),G(V("item"),"/velocity"))),
            movement=Call("music.histogram",Flat(Map(V("fit"),L([("events",Call("music.notes",V("item")))],
                Map(Range(C(1),Len(V("events"))),A("abs",Z("sub",G(At(V("events"),V("i")),"/pitch"),G(At(V("events"),Z("sub",V("i"),C(1))),"/pitch"))),"i"))))),
            unacquiredRange=Filter(V("heldout"),Either(Q("lt",G(V("item"),"/pitch"),V("low")),Q("gt",G(V("item"),"/pitch"),V("high")))),
            observedRangeIsInstrumentLimit=C(False))))
    # Modal topology is an acquired hypothesis; every retained frequency,
    # decay, rise, amplitude and phase is fitted against actual original PCM.
    # The native solver streams its design accumulation, so fit memory grows
    # with topology rather than recording duration or corpus size.
    acoustic_policy=policy.get("acoustics")
    if acoustic_policy is not None:
        fitted={"op":"signal.fit-acoustics","model":G(At(V("rows"),C(0)),"/sourceModel"),
            "observations":V("rows"),"policy":C(acoustic_policy)}
        define("music.acoustics",["rows"],L([("scope",List(G(At(V("rows"),C(0)),"/era"),
            G(At(V("rows"),C(0)),"/instrument"),G(At(V("rows"),C(0)),"/articulation"))),
            ("model",G(At(V("rows"),C(0)),"/sourceModel")),
            ("consistent",Require(All(V("rows"),Both(Q("eq",G(V("item"),"/kind"),C("acoustic-articulation")),
                Q("eq",List(G(V("item"),"/era"),G(V("item"),"/instrument"),G(V("item"),"/articulation")),V("scope")),
                Q("eq",G(V("item"),"/sourceModel"),V("model")))),C(True),"one-actual-acoustic-topology-and-articulation-scope")),
            ("result",fitted)],Require(Q("eq",G(V("result"),"/state"),C("fitted")),
                R(schema=C("asterion.fitted-native-articulation/1"),era=At(V("scope"),C(0)),instrument=At(V("scope"),C(1)),
                    articulation=At(V("scope"),C(2)),model=G(V("result"),"/model"),measurement=G(V("result"),"/measurement"),
                    independentAudibleAcceptance=C("required")),"acoustic-source-fit-or-independent-selection-unresolved")))
    else:
        define("music.acoustics",["rows"],Require(C(False),C(None),"acoustic-native-acquisition-policy-not-enrolled"))
    define("music.compute",["rows"],L([("fit",Filter(V("rows"),Q("eq",G(V("item"),"/partition"),C("fit")))),
        ("selection",Filter(V("rows"),Q("eq",G(V("item"),"/partition"),C("selection")))),("kind",G(At(V("rows"),C(0)),"/kind")),
        ("scope",List(G(At(V("rows"),C(0)),"/era"),G(At(V("rows"),C(0)),"/ticksPerBeat"),G(At(V("rows"),C(0)),"/role")))],
        Require(Both(Q("ge",Len(Call("fit.works",V("fit"))),C(policy["minimumFitWorks"])),
            Q("ge",Len(Call("fit.works",V("selection"))),C(policy["minimumSelectionWorks"])),
            Q("in",V("kind"),C(["form","phrase","harmony","motif","arrangement"])),
            All(V("rows"),Both(Q("eq",G(V("item"),"/kind"),V("kind")),Q("eq",List(G(V("item"),"/era"),G(V("item"),"/ticksPerBeat"),G(V("item"),"/role")),V("scope"))))),
            T(Q("eq",V("kind"),C("motif")),Call("music.motifs",V("fit"),V("selection")),
                T(Q("eq",V("kind"),C("arrangement")),Call("music.arrangement",V("fit"),V("selection")),Call("music.grammar",V("fit"),V("selection")))),
            "independent-native-artist-evidence-and-clock-required")))
    define("fit.system",["system","rows"],L([("result",{"op":"attempt","value":T(
        Q("eq",G(At(V("rows"),C(0)),"/kind"),C("acoustic-articulation")),Call("music.acoustics",V("rows")),Call("music.compute",V("rows")))})],
        T(G(V("result"),"/accepted"),R(system=V("system"),state=C("fitted"),fit=Call("fit.envelope",V("rows"),G(At(V("rows"),C(0)),"/kind"),
            G(V("result"),"/value"),List(R(scope=C("native Artist reconstruction"),status=C("independent-audible-acceptance-required"),
                sourceUncertainty=Map(V("rows"),G(V("item"),"/uncertainty",[])))))),
            R(system=V("system"),state=C("unresolved"),uncertainty=Merge(Call("fit.missing",V("system"),C("Artist reconstruction lacks independently supported musical factors")),R(predicate=G(V("result"),"/error")))))))
    return f
