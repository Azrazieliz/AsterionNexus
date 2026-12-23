"""D11 controlled Sound qualification source, not native audio execution."""
from copy import deepcopy

import pytest

from asterion.owned.contracts import Budget, OwnedFault, digest
from asterion.owned.d11_sound_trials import (
    MODES, TRUTH, GATES, WORKED, PHYSICAL_EQUATIONS, DEVELOPMENT_WORKED, compile_route,
    compile_development, freeze_route, _logical_motif, _measure_return)
from asterion.owned.wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY


def _case():
    source={"namespace":"sound-owner","revision":"1"*64,"mechanism":"retained-e05-mechanism-id"}
    route={"producer":"sound","maximumFrames":4096,"maximumChannels":2,"maximumAudioBytes":1<<20}
    response={"sampleRate":48000,"originFrame":0,"frames":1024,"channels":1,
              "audio":[[float((i%3)-1)/8] for i in range(1024)]}
    enrolled={"evidence":"held-out-sound-original","source":source,
              "stems":{"music":["motif","harmony"],"acoustic":["impulse"]},
              "pluckStem":"motif","impulseStem":"impulse",
              "truePeak":{"phases":[[0,1],[.5,.5]],"ceiling":.98},
              "arrivals":{"referenceSha256":digest(response),"response":response,
                          "windows":[{"startFrame":32,"endFrame":64},{"startFrame":512,"endFrame":544}]}}
    takes={mode:{"method":"nativeInvoke","operation":"produce/sound","revision":source["revision"],"seed":3,
                 "inputs":{"seed":3,"revision":source["revision"],"soundMode":mode,"instruction":"Distinct "+mode+" brief"}}
           for mode in MODES}
    return dict(route=route,enrolled=enrolled,takes=takes,export_policy={},max_input_bytes=32<<20,
                 tolerances={"arrivals":.5},
                arrival_policy={"maximumLag":8,"lagScaleFrames":2,"levelScaleDb":3,"correlationScale":.25,
                                "minimumMeanSquare":1e-8,"missingArrivalLoss":3.})


def _admission(compiled):
    request = deepcopy(compiled["request"])
    equations={"D11/"+k for k in PHYSICAL_EQUATIONS}
    bindings={**GATES, **{k:k for k in equations}}
    request[TRIAL_ENROLLMENT_KEY]={d["specification"]["metric"]:{"descriptorSha256":digest(d)}
                                   for d in compiled["independent_measurements"]}
    frozen = {"profile":"E05","gate":"G07","evidence":compiled["truth"][TRUTH]["evidence"],
              "fixtures":["D11"],"workedEquations":sorted(equations),"workedObservations":{"D11":WORKED},
              "instruments":{k:{"identity":v,"kind":"exact","owner":"independent-once-opened"}
                             for k,v in bindings.items()}}
    return request,frozen


def test_d11_frozen_route_connects_original_modes_full_stems_and_independent_waveform_measures():
    compiled=compile_route(**_case())
    request,frozen=_admission(compiled)
    bound=freeze_route(request,frozen,compiled["truth"],Budget(1<<20,1<<20,0))
    assert [step["id"] for step in bound["steps"]]==list(MODES)
    assert [len(step["artifacts"]) for step in bound["steps"]]==[4,3]
    assert request["experiments"]["candidate"]["immutableReceivers"]==["sound"]
    readers=request["outputObservations"]["candidate"]
    assert readers["d11-music-wav"]["truePeakPhases"]==[[0,1],[.5,.5]]
    assert readers["d11-music-flac"]["pcm24Container"]=="flac"
    specs={item["specification"]["metric"]:item["specification"] for item in compiled["independent_measurements"]}
    actual=specs["G07/D11/nonmusic_impulses"]
    assert actual["measure"]=="acoustic-arrivals" and actual["actual"].endswith("/acousticArrivalInput")
    assert set(compiled["truth"]["worked"]["D11"]) == set(PHYSICAL_EQUATIONS)
    for field in PHYSICAL_EQUATIONS:
        assert specs["D11/"+field]["actual"] == "/conventional/d11-independent-sound/"+field
    assert not {"D11/motif_onsets_seconds","D11/inverted_midi_notes"} & set(specs)


@pytest.mark.parametrize("defect",("missing-stem","reader-substitution","arrival-substitution","self-rating",
                                  "changed-instrument","missing-equation","changed-reference","supplied-score"))
def test_d11_rejects_altered_scope_before_production(defect):
    compiled=compile_route(**_case())
    request,frozen=_admission(compiled)
    truth=deepcopy(compiled["truth"])
    if defect=="missing-stem":
        request["experiments"]["candidate"]["steps"][0]["artifacts"].pop()
    elif defect=="reader-substitution":
        request["outputObservations"]["candidate"]["d11-music-wav"]["truePeakPhases"]=[[1,0],[.5,.5]]
    elif defect=="arrival-substitution":
        truth[TRUTH]["arrivals"]["response"]["audio"][0]=[0.5]
    elif defect=="self-rating":
        frozen["instruments"]["stems"]["owner"]="sound-owner"
    elif defect=="changed-instrument":
        request[TRIAL_ENROLLMENT_KEY]["D11/pluck_period_samples"]["descriptorSha256"]="0"*64
    elif defect=="missing-equation":
        frozen["workedEquations"].pop()
    elif defect=="changed-reference":
        truth["worked"]["D11"]["reflection_seconds"]=[0]
    else:
        request["experiments"]["candidate"]["steps"][0]["request"]["inputs"]["nativeScore"]={"score":"supplied"}
    with pytest.raises(OwnedFault):
        freeze_route(request,frozen,truth,Budget(1<<20,1<<20,0))


def test_d11_worked_modification_reads_actual_note_incidence_not_expected_label():
    motif={"source":"motif","events":["first","second","third"]}
    frequencies=[440 * 2**((midi-69)/12) for midi in (64,62,59)]
    score={"events":[{"id":identity,"kind":"note","source":"motif","frequency_hz":hz,
                      "start":{"numerator":i,"denominator":1}} for i,(identity,hz) in
                     enumerate(zip(motif["events"],frequencies,strict=True))]}
    budget=Budget(1<<20,1<<20,0)
    times,notes=_logical_motif(score,motif,budget)
    assert times==[0,1,2]
    assert notes==pytest.approx([64,62,59])
    score["events"][1]["source"]="harmony"
    with pytest.raises(OwnedFault):
        _logical_motif(score,motif,budget)


def test_d11_development_reuses_the_ordinary_original_audition_not_an_answer():
    route = {"era":"original", "bars":4, "seed":"1"*64, "maximumEvents":128, "ticksPerBeat":480,
             "maximumFrames":600000, "maximumChannels":2, "maximumAudioBytes":8<<20}
    artist = {"namespace":"artist", "revision":"1"*64, "closureDigest":"2"*64, "manifestChunk":"3"*64,
              "compose":"compose", "audition":"audition", "articulate":"articulate", "profileObject":"artist-profile"}
    sound = {"namespace":"sound", "revision":"4"*64, "closureDigest":"5"*64, "manifestChunk":"6"*64,
             "operation":"produce/sound", "mechanism":"emit"}
    enrolled = {"evidence":"independent", "sources":{"artist":artist,"sound":sound},
                "instruments":{"lead":"strings","bass":"bass","third":"third"},
                "parts":{"plucked":"lead","low":"bass","suspension":"third"}}
    result = compile_development(route=route,enrolled=enrolled,export_policy={},max_input_bytes=32<<20)
    query, audition = result["request"]["experiments"]["candidate"]["steps"]
    assert query["request"]["method"] == "nativeQuery"
    assert audition["request"]["operation"] == "artist.audition"
    assert len(audition["artifacts"]) == 5
    assert "motif" not in audition["request"]["inputs"]
    assert "nativeScore" not in audition["request"]["inputs"]["producer"]["inputs"]
    assert set(result["truth"]["worked"]["D11"]) == {"motif_onsets_seconds","inverted_midi_notes"}
    assert "motif_development" in DEVELOPMENT_WORKED
    with pytest.raises(OwnedFault):
        freeze_route(result["request"], {"fixtures":["D11"]}, result["truth"], Budget(1<<20,1<<20,0))


def test_d11_rejects_a_single_inverted_triple_and_undoubled_return():
    def note(identity, source, pitch, start, duration):
        return {"id":identity, "kind":"note", "source":source, "frequency_hz":440*2**((pitch-69)/12),
                "start":{"numerator":start,"denominator":16}, "duration":{"numerator":duration,"denominator":16}}
    roles = {"plucked":"lead","low":"bass","suspension":"third"}
    score = {"events":[note("c","lead",60,0,10), note("d","lead",62,10,5), note("f","lead",65,15,5),
                       note("e","lead",64,40,20), note("d2","lead",62,60,10), note("b","lead",59,70,10),
                       note("base","bass",52,40,40), note("hold","third",57,40,20), note("resolve","third",56,60,20)]}
    head, back = ["c","d","f"], ["e","d2","b"]
    budget = Budget(1<<20,1<<20,0)
    onsets, notes = _measure_return(score,head,back,roles,budget)
    assert onsets == [0,.625,.9375] and notes == pytest.approx([64,62,59])
    with pytest.raises(OwnedFault):
        _measure_return(score,back,back,roles,budget)
    score["events"][4]["duration"]["numerator"] = 5
    with pytest.raises(OwnedFault):
        _measure_return(score,head,back,roles,budget)


def test_d11_measures_delayed_loop_samples_and_rejects_a_retained_label_over_changed_audio():
    import math
    import numpy as np
    from asterion.owned.d11_physical_sound import _period
    omega = math.tau*440/48000
    delay = 48000/440-108.5
    ratio = math.tan(delay*omega/2)/math.tan(omega/2)
    a = (1-ratio)/(1+ratio)
    # A finite impulse attack with three traversals. The reference expresses
    # the loop as a second-order difference equation, independent of Rust state.
    attack = np.zeros((1,324))
    attack[0,0] = 1.
    signal = attack.copy()
    for k in range(108,324):
        tap = lambda j: signal[0,j] if j>=0 else 0.
        signal[0,k] = .95/2*(a*tap(k-108)+(1+a)*tap(k-109)+tap(k-110))
        if k>108:
            signal[0,k] -= a*signal[0,k-1]
    receipt = {"integerDelay":108,"averagingPhaseSamples":.5,"allpassBypassed":False,"allpass":a,"retention":.95}
    event = {"amplitude":1.,"kind":"note","frequency_hz":440}
    assert _period(signal,attack,event,{"retention":.95},receipt) == pytest.approx(48000/440)
    signal[0,215] += .001
    with pytest.raises(OwnedFault):
        _period(signal,attack,event,{"retention":.95},receipt)


def test_d11_reopens_a_wall_response_and_refuses_missing_delayed_energy():
    import math
    import numpy as np
    from asterion.owned.d11_physical_sound import _reflection
    room = {"source":[1.715,2,2],"dimensions":[5,5,5],"receivers":[[2.058,2,2]],
            "walls":[.5,0,0,0,0,0],"soundSpeed":343,"reflectionOrder":1,"airAbsorption":0}
    impulse = np.zeros(1024)
    impulse[56] = 1/(4*math.pi*.343)
    impulse[536] = .5/(4*math.pi*3.773)
    windows = _case()["enrolled"]["arrivals"]["windows"]
    assert _reflection(room,impulse,8,0,windows,Budget(1<<20,1<<20,0)) == pytest.approx(.01)
    impulse[536] = 0.
    with pytest.raises(OwnedFault):
        _reflection(room,impulse,8,0,windows,Budget(1<<20,1<<20,0))


def test_d11_rechecks_global_voicing_instead_of_accepting_a_greedy_or_named_support():
    from asterion.owned.d11_sound_trials import _verify_voice_solution
    roles = {"low":"bass","suspension":"high","plucked":"lead"}
    tuning = {"semitonesPerOctave":12,"referencePitch":69,"referenceFrequencyHz":440}
    def note(label,source,start,pitch):
        return {"id":label,"start":start,"duration":1,"source":source,"nativeArtistEvent":{"pitch":pitch},
                "voicedPitch":pitch,"frequency_hz":440*2**((pitch-69)/12)}
    events = [note("return","lead",0,64),note("e3","bass",0,52),note("held","high",0,57),
              note("next","lead",1,62),note("base","bass",1,52),note("resolution","high",1,56)]
    opening = {"low":52,"upper":57,"penalty":0}
    closure = {"low":52,"upper":56,"penalty":0}
    local = {"low":48,"upper":57,"penalty":1}
    collision = {"low":64,"upper":69,"penalty":0}
    frames = [{"leadIndex":0,"lowIndex":1,"upperIndex":2,"suspended":True,"chordClasses":[0,4,8],
               "choices":[local,collision,opening]},
              {"leadIndex":3,"lowIndex":4,"upperIndex":5,"suspended":False,"chordClasses":[4,8],"choices":[closure]}]
    policy = {**tuning,"lead":"lead","low":"bass","upper":"high","minimumGap":2,
              "resolutionStep":2,"maximumLeap":4,"frames":frames,
              "bassRange":{"minimum":40,"maximum":68,"initial":48},
              "upperRange":{"minimum":50,"maximum":72,"initial":57}}
    chosen = {"algorithm":"owned-joint-register-resolution-dp/1","protected":True,"path":[opening,closure],"cost":5}
    score = {"voiceSolution":chosen,"voiceLeading":policy,"events":events,"nativeArtistAuthority":{"pitch":tuning}}
    _verify_voice_solution(score,"return",roles,Budget(1<<20,1<<20,0))
    # Same pitches, honest path cost, but another legal path now costs less.
    opening["penalty"] = 2
    chosen["cost"] = 7
    with pytest.raises(OwnedFault):
        _verify_voice_solution(score,"return",roles,Budget(1<<20,1<<20,0))
    opening["penalty"],chosen["cost"] = 0,5
    frames[0]["choices"].remove(collision)
    with pytest.raises(OwnedFault):
        _verify_voice_solution(score,"return",roles,Budget(1<<20,1<<20,0))
