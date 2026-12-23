"""Future source fixtures for exact E06 musical anchors; not acoustic acceptance."""
from copy import deepcopy
from fractions import Fraction

import pytest

from asterion.owned.contracts import OwnedFault
from asterion.owned.phonology import contour_control_rows, singing_timeline, sung_pitch_knots
from asterion.owned.voice_native import singing_functions


def melisma(*, note_two_start=Fraction(1, 4), register="chest"):
    pronunciation = {"units": [{"phone": 8, "start": 0, "end": 1}]}

    def note(identity, start, hz, voice_register, control):
        return {"id": identity, "start": start, "duration": Fraction(1, 4),
                "frequency_hz": hz, "text_start": 0, "text_end": 1,
                "register": voice_register, "effort": .5, "dynamics": .5, "pitch_control": control}

    score = {"kind": "singing", "notes": [
        note("A4", Fraction(), 440.0, "chest", {}),
        note("A5", note_two_start, 880.0, register,
             {"legatoSamples": 8, "vibratoRateHz": 8, "vibratoDepthCents": 100}),
    ]}
    mapping = {"segments": [{"phone_index": 0, "note_id": key, "weight": 1} for key in ("A4", "A5")]}
    return score, mapping, pronunciation


def test_pitched_melisma_preserves_literal_clock_and_semispace_glide():
    score, mapping, pronunciation = melisma()
    actual = singing_timeline(score, mapping, pronunciation, "o", sample_rate=2048, maximum_samples=2048)
    assert [(p["start_sample"], p["end_sample"]) for p in actual["segments"]] == [(0, 512), (512, 1024)]
    knots = {r["sample"]: r["valueHz"] for r in sung_pitch_knots(actual, 4)}
    # Halfway through a smooth legato, log-frequency is centered between
    # the two note centers. Vibrato is tapered to zero at either note edge.
    assert knots[0] == 440
    assert knots[511] == 440
    assert knots[512] == 440
    assert 620 < knots[516] < 625
    assert 880 < knots[520] < 885
    assert knots[1023] == 880
    assert min(knots.values()) > 0
    assert max(knots.values()) < 2**(1/12)*881


def test_held_rest_or_different_register_never_glides_across_the_boundary():
    for start, register in ((Fraction(3, 8), "chest"), (Fraction(1, 4), "head")):
        score, mapping, pronunciation = melisma(note_two_start=start, register=register)
        actual = singing_timeline(score, mapping, pronunciation, "o", sample_rate=2048, maximum_samples=2048)
        knots = {r["sample"]: r["valueHz"] for r in sung_pitch_knots(actual, 4)}
        assert knots[int(start*2048)] == 880


@pytest.mark.parametrize("control", [{"legatoSamples": 512}, {"vibratoDepthCents": 42}, {"synthetic": 1}])
def test_controlled_pitch_refuses_unknown_and_out_of_scope_controls(control):
    score, mapping, pronunciation = melisma()
    score["notes"][1]["pitch_control"] = deepcopy(control)
    with pytest.raises(OwnedFault):
        singing_timeline(score, mapping, pronunciation, "o", sample_rate=2048, maximum_samples=2048)


def test_native_contour_is_in_the_same_owned_score_program():
    functions = singing_functions({"sample_rate": 2048, "samples": 2048, "acoustic_hop_samples": 4, "phone_capacity": 12})
    assert functions["voice.sung-pitch-knots"]["parameters"] == ["timeline", "segments"]
    # The independent fixture above proves target values; this check ensures
    # the compile-time source emits a callable operator, not inert metadata.
    assert "voice.note-pitch-control" in str(functions["voice.sung-pitch-knots"])


def test_autonomous_conditioner_projection_retains_acoustics_rows_and_clock():
    timeline = {"segments":[{"start_sample":0,"end_sample":8},{"start_sample":8,"end_sample":16}]}
    pitch = [{"sample":0,"valueHz":400.},{"sample":4,"valueHz":800.},{"sample":8,"valueHz":800.},{"sample":15,"valueHz":800.}]
    controls = contour_control_rows(timeline,pitch,maximum_controls=4)
    assert [(row["phoneRow"],row["startSample"],row["endSample"]) for row in controls] == [(0,0,4),(0,4,8),(1,8,15),(1,15,16)]
    assert abs(controls[0]["valueHz"] - 400*2**.5) < 1e-12
    assert all(row["valueHz"]==800 for row in controls[1:])
    with pytest.raises(OwnedFault):
        contour_control_rows(timeline,pitch,maximum_controls=3)
