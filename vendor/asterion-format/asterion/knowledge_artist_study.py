"""Durable actual musical auditions and matched era comparison."""
from .knowledge_providers import C,V,I,G,Q,R,L,List,Both,Require,Program


def compile_artist_task(namespace, operation, task_operation):
    context={"op":"native.query","request":C({"operation":"taskContext"})}
    invoke={"op":"native.invoke","request":R(namespace=C(namespace),revision=C("self"),
        operation=C(operation),inputs=I("/request"))}
    return Program(L([("context",context)],Require(Both(
        Q("eq",G(V("context"),"/protocol"),C("asterion.task-context/1")),
        Q("eq",G(V("context"),"/authenticated"),C(True)),
        Q("eq",G(V("context"),"/entry/mechanism"),C(task_operation)),
        Q("eq",G(V("context"),"/request"),I("/request"))),
        L([("actual",invoke)],R(protocol=C("asterion.continuation/1"),status=C("completed"),
            phase=C("actual-Artist-study-retained"),nativeState=G(V("actual"),"/result"),
            continuation=C(None),retainedArtifacts=C([]))),"authenticated-Artist-construction-task")))


def compile_artist_era_study(namespace, operation):
    from .knowledge_providers import At,Call,T
    from .owned.music_study_native import _paired_audio,_honest_score
    def audition(era):
        return {"op":"native.invoke","request":R(namespace=C(namespace),revision=C("self"),operation=C(operation),
            inputs=R(era=era,**{key:I("/"+key) for key in ("bars","tonic","ticksPerBeat","tempoBeatsPerMinute","motif","producer","seed")}))}
    producer=I("/producer")
    def score(side):
        return G(V(side),"/result/nativeScore")
    def material(side,era):
        return Call("study.material",score(side),G(score(side),"/source"),R(era=era),
            R(motif=I("/motif"),metre=G(score(side),"/score/metre"),ticksPerBeat=I("/ticksPerBeat"),
                tempoBeatsPerMinute=I("/tempoBeatsPerMinute")))
    def production(side):
        return G(At(G(V(side),"/result/outputs"),C(0)),"/production")
    def mix(side):
        return Call("study.mix",production(side),score(side),
            G(producer,"/revision"),G(producer,"/namespace"),G(production(side),"/mechanism"),C(None),C(None))
    left,right=V("leftAudio"),V("rightAudio")
    identity={"op":"identity","namespace":C(namespace),"seed":R(left=G(left,"/sha256"),right=G(right,"/sha256"),
        firstEra=I("/firstEra"),secondEra=I("/secondEra"),seed=I("/seed")),"stream":"matched-artist-eras"}
    study=R(id=V("studyID"),kind=C("Object"),type=C("artist:study"),authority=C(namespace),payload=R(
        title=C("Matched musical material across creative eras"),role=C("executable.results"),
        comparisons=List(R(reference=G(left,"/object"),generated=G(right,"/object"),
            alignment=R(offsetSeconds=C({"numerator":0,"denominator":1}),commonFormSeconds=V("commonClock")))),
        comparisonReceipt=R(firstEra=I("/firstEra"),secondEra=I("/secondEra"),motif=I("/motif"),
            firstMaterial=V("leftMaterial"),secondMaterial=V("rightMaterial"),left=left,right=right,
            controlledClock=R(ticksPerBeat=I("/ticksPerBeat"),tempoBeatsPerMinute=I("/tempoBeatsPerMinute")),
            musicalAcceptance=C("pending-independent-listening"))))
    return Program(Require(Q("ne",I("/firstEra"),I("/secondEra")),
        L([("left",audition(I("/firstEra"))),("right",audition(I("/secondEra"))),
            ("leftMaterial",material("left",I("/firstEra"))),("rightMaterial",material("right",I("/secondEra"))),
            ("leftAudio",mix("left")),("rightAudio",mix("right")),
            ("commonClock",{"op":"rational","value":R(numerator=T(Q("le",G(left,"/samples"),G(right,"/samples")),G(left,"/samples"),G(right,"/samples")),
                denominator=G(left,"/sampleRate"))}),("studyID",identity)],
            Require(Both(Q("eq",G(left,"/sampleRate"),G(right,"/sampleRate")),Q("eq",G(production("left"),"/mechanism"),G(production("right"),"/mechanism"))),
                R(objects=List(study),outputs=List(V("studyID"),V("left"),V("right")),leftScore=score("left"),
                    rightScore=score("right"),scope=C("task-state"),receiverModified=C(False)),
                "actual-common-sample-clock-of-matched-artist-study")),
        "distinct-actual-creative-eras"),{"study.mix":_paired_audio(),"study.material":_honest_score()})


def compile_artist_voice_audition(namespace, profile_id, performance, encoder):
    """Render a retained native vocal performance through its E06 source role.

    The E06 producer receives an exact source-owner callback to Artist voice.
    No timbre-transfer fallback represents an unacquired vocalist.
    """
    from .knowledge_providers import At,Len,Merge,Obj,native_request_scope
    producer=I("/producer")
    callback={"op":"native.query","request":R(operation=C("callbackOffers"),revision=C("self"),
        recipient=R(namespace=G(producer,"/namespace"),revision=G(producer,"/revision")),exports=C(["artist.voice"]))}
    actual=G(V("call"),"/result/waveform")
    inputs=Merge(G(producer,"/inputs"),Obj(List(List(G(producer,"/constructionRole"),
        Merge(C(performance),R(voiceIdentity=native_request_scope(V("voice")),receiverRevision=G(producer,"/revision"),seed=I("/seed")))))))
    invoke={"op":"native.invoke","request":Merge(native_request_scope(producer),R(inputs=inputs))}
    encoded={"op":"native.invoke","request":R(namespace=C(namespace),revision=C("self"),operation=C(encoder),
        inputs=R(media=G(actual,"/signal")))}
    identity=lambda stream:{"op":"identity","namespace":C(namespace),"seed":R(performance=C(performance),seed=I("/seed"),
        digest=G(V("encoded"),"/result/sha256"),producer=G(producer,"/revision")),"stream":stream}
    return Program(L([("callbacks",callback),("voice",At(Require(Q("eq",Len(G(V("callbacks"),"/offers")),C(1)),
        G(V("callbacks"),"/offers"),"actual-Artist-owned-vocal-callback"),C(0))),
        ("admission",Require(Both(Q("eq",G(V("voice"),"/bindingStatus"),C("bound")),
            Q("eq",G(V("voice"),"/namespace"),C(namespace))),C(True),"actual-Artist-identity-lease")),
        ("call",invoke),("clock",Require(Both(Q("eq",G(actual,"/sampleRate"),C(performance["sampleRate"])),
            Q("eq",G(actual,"/clock/sampleCount"),C(performance["sampleCount"]))),C(True),"Artist-vocal-performance-clock")),
        ("encoded",encoded),("resource",identity("artist-vocal-audio")),("object",identity("artist-vocal-study"))],
        R(artifacts=List(R(id=V("resource"),mime=G(V("encoded"),"/result/mime"),bytes=G(V("encoded"),"/result/bytes"),
            sha256=G(V("encoded"),"/result/sha256"),filename=C("artist-vocal-study.wav"))),
          objects=List(R(id=V("object"),kind=C("Object"),type=C("media:audio"),authority=C(namespace),
            payload=R(title=C("Artist vocal realization"),resource=V("resource"),mime=C("audio/wav"),
                sampleRate=C(performance["sampleRate"]),samples=C(performance["sampleCount"]),performance=C(performance),
                voiceSource=native_request_scope(V("voice")),constructionReceipt=G(V("call"),"/receipt"),
                exports=List(R(format=C("wav"),resource=V("resource"),filename=C("artist-vocal-study.wav")))))),
          outputs=List(V("object")),scope=C("task-state"),receiverModified=C(False))))
