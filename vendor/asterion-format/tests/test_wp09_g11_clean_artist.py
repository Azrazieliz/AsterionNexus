"""Source-only regression fixtures for the K05 independent observer.

The constructed rows exercise false-positive handling; they are not native G11 evidence.
"""
from copy import deepcopy

import pytest

from asterion.owned.contracts import OwnedFault
from asterion.owned.g11_clean_artist import (
    KIND, TRUTH, _motif_fingerprint, _native_digest, capture_artist, validate_step, validate_truth,
)


class Meter:
    def charge(self, **spent):
        assert all(type(v) is int and v >= 0 for v in spent.values())

    def release(self, *args, **kwargs):
        pass


def _case():
    source = {"key": "theme", "family": "lead", "ticksPerBeat": 480,
              "events": [{"degree": 0, "startTick": 0, "durationTicks": 120, "anchor": True}]}
    scope = validate_step({"id": "test", "kind": KIND, "file": "creator",
                           "created": {"observedStep": "capture", "pointer": ""},
                           "artist": {"operation": "artist.develop", "maximumEvents": 20,
                                      "inputs": {"era": "test", "bars": 1, "tonic": 60,
                                                 "ticksPerBeat": 480, "seed": "seed", "motif": source}}},
                          "capture", "creator")
    raw_motif = _native_digest("artist-user-motif/v1", source)
    raw_note = _native_digest("artist-user-motif-event/v1", {"motif": raw_motif, "index": 0})
    phrase, motif, event = "a" * 64, "b" * 64, "c" * 64
    linked = {"identity": event, "derivedFrom": raw_note, "degree": 1, "pitch": 62,
              "startTick": 0, "durationTicks": 120}
    native = {"result": {"era": "test", "seed": "seed", "ticksPerBeat": 480,
                          "metre": {"beatsPerBar": 4},
                          "sections": [{"state": "section", "startBar": 0, "bars": 1,
                                        "phrases": [{"identity": phrase, "motif": motif, "startTick": 240}]}],
                          "arrangement": {"motifs": [{"identity": motif, "family": "lead", "ticksPerBeat": 480,
                                                       "relation": {"source": raw_motif, "sourceKind": "caller-supplied-motif",
                                                                    "sourceEvents": [{"identity": raw_note, "anchor": True,
                                                                                      "degree": 0, "pitch": 60,
                                                                                      "startTick": 0, "durationTicks": 120}]},
                                                       "events": [linked],
                                                       "eventCorrespondence": [{"source": raw_note, "target": event}]}]},
                          "events": [{**linked, "phrase": phrase, "section": "section", "startTick": 240}]}}
    return scope, native


def test_observer_rejects_relabelled_construction_motif_even_with_changed_clock_and_key():
    scope, _ = _case()
    alias = deepcopy(scope["inputs"]["motif"])
    alias["key"] = "earlier"
    alias["ticksPerBeat"] = 960
    alias["events"][0].update({"degree": 9, "startTick": 30, "durationTicks": 240})
    truth = {TRUTH: {"evidence": "separate", "constructionMotifFingerprints": [_motif_fingerprint(alias)],
                     "projection": {"beatsPerBar": 4, "form": [["section", 1]], "developments": [
                         {"section": 0, "phrase": 0, "startTick": 240, "events": [[0, 1, 62, 0, 120]]}]}}}
    with pytest.raises(OwnedFault, match="repeats"):
        validate_truth(truth, {"evidence": "separate"}, scope)


@pytest.mark.parametrize("tamper", ["source_pin", "absolute_clock", "correspondence"])
def test_observer_rejects_detached_actual_development(tamper):
    scope, native = _case()
    original = capture_artist(native, scope, Meter())
    assert original["developments"][0]["events"] == [[0, 1, 62, 0, 120]]
    score = native["result"]
    retained = score["arrangement"]["motifs"][0]
    if tamper == "source_pin":
        retained["relation"]["source"] = "d" * 64
    elif tamper == "absolute_clock":
        score["events"][0]["startTick"] += 1
    else:
        retained["eventCorrespondence"] = []
    with pytest.raises(OwnedFault):
        capture_artist(native, scope, Meter())
