"""D12 qualification source regressions: no product, reader or audio execution."""
from copy import deepcopy

import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.d12_voice_trials import (MODES, REQUEST, TRUTH, compile_route, freeze_route,
                                            _phone_duration, _tract_reflection)
from asterion.owned.wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY


def _case():
    voice = {"namespace": "voice-owner", "revision": "1" * 64, "mechanism": "owned-actual-e06-mechanism"}
    character = {"namespace": "character-owner", "revision": "2" * 64, "operation": "character/realize"}
    route = {"producer": "voice", "character": "character", "maximumFrames": 48_000, "maximumAudioBytes": 1 << 20}

    def pitch(*values):
        return {"sampleRate": 48_000, "windows": [
            {"startFrame": i * 4000, "endFrame": (i + 1) * 4000, "voiced": True, "frequencyHz": hz}
            for i, hz in enumerate(values)]}

    enrolled = {"evidence": "held-out-vocal-original", "voice": voice, "character": character,
                "phones": [{"index": 0, "symbol": "a"}, {"index": 1, "symbol": "e"}],
                "tract": {"frame": 0, "leftSection": 0},
                "pitch": {"speech": pitch(155, 172), "singing": pitch(440, 523.25)}}
    takes = {mode: {"method": "nativeInvoke", "operation": "produce/voice", "revision": voice["revision"], "seed": 3,
                    "inputs": {"revision": voice["revision"], "seed": 3, "transcript": "Granted brief",
                               "deliveryMode": mode, "voiceIdentity": dict(character),
                               "score": {"kind": "singing"} if mode == "singing" else None}} for mode in MODES}
    names = ("selected_phone_duration_seconds", "speech_frequency_endpoints_hz", "singing_frequency_hz",
             "singing_period_samples", "tract_reflection_coefficient")
    tolerances = {name: .01 for name in names}
    return {"route": route, "enrolled": enrolled, "takes": takes, "tolerances": tolerances, "export_policy": {},
            "max_input_bytes": 64 << 20, "pitch_policy": {"minimumHz": 80, "maximumHz": 900, "minimumVariance": 1e-8,
                "differenceThreshold": .2, "voicingMismatchLoss": 3, "centsScale": 75}}


def _admission(compiled):
    request = deepcopy(compiled["request"])
    request[TRIAL_ENROLLMENT_KEY] = {}  # Only test route parsing; live trial verifies actual signed definitions first.
    return request, {"profile": "E06", "gate": "G08", "evidence": compiled["truth"][TRUTH]["evidence"],
        "fixtures": ["D12"], "instruments": {"proof": {"owner": "independent-owner"}}}


def test_d12_exact_production_and_independent_waveform_measurements_are_connected():
    compiled = compile_route(**_case())
    request, frozen = _admission(compiled)
    binding = freeze_route(request, frozen, compiled["truth"], Budget(1 << 20, 1 << 20, 0))
    assert [step["id"] for step in binding["steps"]] == list(MODES)
    assert request["experiments"]["candidate"]["immutableReceivers"] == ["voice", "character"]
    assert {row["pcm24Container"] for row in request["outputObservations"]["candidate"].values()} == {"wav", "flac"}
    metrics = {row["specification"]["metric"]: row["specification"] for row in compiled["independent_measurements"]}
    assert len(metrics) == 8
    for name in ("speech_frequency_endpoints_hz", "singing_frequency_hz", "singing_period_samples"):
        assert metrics["D12/" + name]["measure"] == "voice-periodicity"
        assert metrics["D12/" + name]["actual"].endswith("-wav/decoded")
    assert set(compiled["truth"]["worked"]["D12"]) == {"selected_phone_duration_seconds", "tract_reflection_coefficient"}


@pytest.mark.parametrize("defect",("detached-character", "changed-codec", "missing-receiver", "circular-evaluator", "wrong-pitch"))
def test_d12_source_rejects_substituted_actual_route_before_execution(defect):
    compiled = compile_route(**_case())
    request, frozen = _admission(compiled)
    truth = deepcopy(compiled["truth"])
    if defect == "detached-character":
        request["experiments"]["candidate"]["steps"][0]["request"]["inputs"]["voiceIdentity"]["revision"] = "9" * 64
    elif defect == "changed-codec":
        request["outputObservations"]["candidate"]["d12-speech-flac"]["pcm24Container"] = "wav"
    elif defect == "missing-receiver":
        request["experiments"]["candidate"]["immutableReceivers"] = ["voice"]
    elif defect == "circular-evaluator":
        frozen["instruments"]["proof"]["owner"] = "character-owner"
    else:
        truth[TRUTH]["pitch"]["speech"]["windows"][1]["frequencyHz"] = 155
    with pytest.raises(OwnedFault):
        freeze_route(request, frozen, truth, Budget(1 << 20, 1 << 20, 0))


def test_d12_actual_interval_and_measured_native_area_form_the_worked_coordinates():
    case = _case()["enrolled"]
    budget = Budget(1 << 20, 1 << 20, 0)
    actual = {"sampleCount": 8880, "units": [{"symbol": "a", "startSample": 0, "endSample": 3360},
                               {"symbol": "e", "startSample": 3360, "endSample": 8880}]}
    assert _phone_duration(actual, case["phones"], budget) == pytest.approx([.070, .115])
    actual["units"][1]["symbol"] = "o"
    with pytest.raises(OwnedFault):
        _phone_duration(actual, case["phones"], budget)
    realized = {"vocalState": {"mode": "articulatory-source-filter", "areaUnit": "cm2",
                               "frames": [{"areas": [1.5, 3.0]}]}}
    assert _tract_reflection(realized, case["tract"], budget) == pytest.approx(1/3)
