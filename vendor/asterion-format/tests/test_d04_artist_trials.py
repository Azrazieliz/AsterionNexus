"""D04 source regressions only. No native file, evidence work or listening verdict is synthesized here."""
import pytest

from asterion.knowledge_music import infer_native_motif_relation
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.d04_artist_trials import (
    EQUATIONS, GATES, WORKED, TRUTH, _fingerprint, _response, compile_route, freeze_route)
from asterion.owned.checkpoint19_worked_fixtures import REQUIRED_OBSERVATIONS


def _phrase(degrees, starts, durations):
    return [{"degree": degree, "startTick": start, "durationTicks": duration}
            for degree,start,duration in zip(degrees, starts, durations, strict=True)]


def test_return_delay_preserves_release_and_learns_only_the_moved_anchor():
    opening = _phrase([0,2,4,2], [0,3,8,14], [3,5,6,2])
    closing = _phrase([0,2,4,0], [96,101,104,110], [3,3,6,2])
    budget = Budget(1<<20, 1<<20, 0)
    assert infer_native_motif_relation(opening, closing, budget=budget) == [
        {"kind": "displace", "indices": [1], "ticks": 2},
        {"kind": "closure", "indices": [3], "minimumDegree": 0, "maximumDegree": 0}]
    closing[1]["durationTicks"] += 1
    assert infer_native_motif_relation(opening, closing, budget=budget) is None


def test_original_audition_does_not_supply_a_motif_or_its_protected_works():
    route = {"era": "separate-return", "seed": "7"*64, "ticksPerBeat": 480, "producerInputs": {},
             "maximumFrames": 1000000, "maximumAudioBytes": 12<<20, "maximumChannels": 2, "maximumEvents": 256}
    artist = {"namespace": "artist", "revision": "1"*64, "manifestChunk": "2"*64, "closureDigest": "3"*64,
              "profileObject": "profile", "compose": "compose", "audition": "audition", "articulate": "articulate"}
    sound = {"namespace": "sound", "revision": "4"*64, "manifestChunk": "5"*64, "closureDigest": "6"*64,
             "operation": "produce/sound", "mechanism": "produce"}
    works = [{"sourceWork": split, "split": split, "sections": [{"function":"phrase", "bars":1}],
              "events": [{"id": str(i), "pitch": pitch, "role": "lead", "startTick": i, "durationTicks": 1}
                         for i,pitch in enumerate(pitches)]}
             for split,pitches in (("source",[63,66,65,60]), ("heldout",[55,62,61,64]))]
    truth = {"evidence":"comparison", "sources": {"artist":artist, "sound":sound}, "form":["A","B","return"],
             "returnFunction":"resolve", "parts":{"plucked":"lead","bowed":"foundation","bass":"foundation"},
             "instruments":{"lead":"pluck","foundation":"bow"}, "noteCount":[8,256], "salientNotes":4,"works":works}
    compiled = compile_route(route=route, truth=truth, export_policy={}, max_input_bytes=32<<20)
    query, audition = compiled["request"]["experiments"]["candidate"]["steps"]
    assert query["request"]["pointer"] == "/payload/data/artist"
    assert audition["request"]["operation"] == "artist.audition"
    inputs = audition["request"]["inputs"]
    assert "motif" not in inputs and "nativeScore" not in inputs["producer"]["inputs"]
    assert not set(inputs) & {"works", "instruments", "parts", "form"}
    assert compiled["truth"][TRUTH]["works"] == works
    assert set(WORKED) == set(REQUIRED_OBSERVATIONS["D04"])
    assert len(audition["artifacts"]) == 4
    assert {r["specification"]["metric"] for r in compiled["independent_measurements"]} == (
        set(GATES.values()) | {"D04/"+k for k in EQUATIONS})
    with pytest.raises(OwnedFault):
        freeze_route(compiled["request"], {"fixtures":["D04"]}, compiled["truth"], Budget(1<<20, 1<<20, 0))
    route["producerInputs"] = {"nativeScore": {"score": {}}}
    with pytest.raises(OwnedFault):
        compile_route(route=route, truth=truth, export_policy={}, max_input_bytes=32<<20)


def test_relative_fingerprint_does_not_treat_retiming_and_transposition_as_new_music():
    a = [{"pitch":k, "startTick":t, "durationTicks":d} for k,t,d in [(62,0,3),(65,3,5),(69,8,6)]]
    b = [{"pitch":r["pitch"]+5, "startTick":37+4*r["startTick"], "durationTicks":4*r["durationTicks"]} for r in a]
    assert _fingerprint(a) == _fingerprint(b)
    b[-1]["startTick"] += 1
    assert _fingerprint(a) != _fingerprint(b)


def test_replay_rejects_a_declared_but_removed_dark_response():
    edge = {"from":"dry","delaySamples":0,"gain":1,"matrix":[[1]]}
    graph = {"schema":"asterion.signal-graph/1", "sampleRate":48000, "channelLayout":["M"], "output":"out",
             "nodes":[{"id":"eq","channels":1,"effect":{"kind":"biquad","coefficients":{"a":[1,0,0],"b":[.5,.5,0]}},
                       "inputs":[edge],"tailSamples":0},
                      {"id":"out","channels":1,"effect":{"kind":"sum"},"tailSamples":0,
                       "inputs":[edge, {**edge,"from":"eq","delaySamples":9000,"gain":.15}]}]}
    body = {"signalGraph": graph, "score":{"signalGraph": graph}, "nativeScore":{"score":{"signalChains":{"graph":graph}}},
            "signalGraphReceipt":{"schema":"asterion.signal-graph-receipt/1", "channelLayout":["M"], "output":"out",
                                  "sourceGainAppliedOnce": True, "completeDeclaredTail":True},
            "stems":[{"id":"dry","source":{"gain":[{"time":0,"gain":1}]},"signal":{"shape":[1,1,2],"values":[1,0]}}],
            "mix":{"values":[1]+[0]*8999+[.075,.075]}, "mastering":{"masterGain":1}}
    budget = Budget(1<<27, 1<<27, 0)
    assert _response(body, 9002, 1, budget) == [.1875,.15]
    body["mix"]["values"][-2:] = [0,0]
    with pytest.raises(OwnedFault):
        _response(body, 9002, 1, budget)
