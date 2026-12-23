"""Future source fixtures for native K06 period candidates on a common support."""
from fractions import Fraction

from asterion.knowledge_motion_acquisition import _compare_native_period_candidates
from asterion.owned.contracts import Budget


def test_motion_period_ranking_uses_the_same_independent_observations_not_raw_fit_totals():
    budget = Budget(1 << 24, 1 << 24, 1 << 24)
    measured = [{"time": Fraction(i, 4), "value": [value], "sigma": [1.0], "visible": [True]}
                for i, value in enumerate([0.0, 1.0, 0.0, -1.0])]
    selection = [{"id": "independent-study", "sourceWork": "selection-original", "dimensions": 1, "rows": measured,
                  "phaseAnchor": {"time": 0, "phase": 0, "evidence": ["actual-observed-phase-origin"]}}]
    native = {"offset": [0.0], "harmonics": [{"order": 1, "sin": [1.0], "cos": [0.0]}]}
    actual = {"id": "correct-period", "native": native, "nativePeriod": {"numerator": 1, "denominator": 1},
              "fit": {"weightedResidual": 100.0}}
    rival = {"id": "poorer-period", "native": native, "nativePeriod": {"numerator": 1, "denominator": 2},
             "fit": {"weightedResidual": 0.0}}
    basis = {"kind": "harmonic", "order": 1}
    policy = {"minimumIndependentWinnerMargin": 0.01, "minimumTrackSamples": 3}
    result = _compare_native_period_candidates([rival, actual], selection, basis, policy, budget)
    assert result["selectedCandidate"] == "correct-period"
    assert all(row["observedScalars"] == 4 for row in result["scores"])
    tie = _compare_native_period_candidates([actual, {**actual, "id": "equal-fit"}], selection, basis, policy, budget)
    assert tie["selectedCandidate"] is None
    selection[0]["phaseAnchor"] = None
    assert _compare_native_period_candidates([actual, rival], selection, basis, policy, budget)["state"] ==         "unresolved-independent-period-comparison"



def test_independent_period_threshold_cannot_hide_a_failed_source_work_in_the_mean():
    budget = Budget(1 << 24, 1 << 24, 1 << 24)
    n = {"offset": [0.0], "harmonics": [{"order": 1, "sin": [1.0], "cos": [0.0]}]}
    candidate = {"id": "period", "native": n, "nativePeriod": {"numerator": 1, "denominator": 1}}
    observed = lambda values: [{"time": Fraction(i, 4), "value": [v], "sigma": [1.0], "visible": [True]}
                               for i, v in enumerate(values)]
    selection = [{"id": str(i), "sourceWork": str(i), "dimensions": 1, "rows": observed(values),
                  "phaseAnchor": {"time": 0, "phase": 0, "evidence": ["original-phase"]}}
                 for i, values in enumerate(([0., 1., 0., -1.], [0., 1., 0., -1.], [0., -1., 0., 1.]))]
    receipt = _compare_native_period_candidates([candidate], selection, {"kind": "harmonic", "order": 1},
        {"minimumIndependentWinnerMargin": 0.0, "minimumTrackSamples": 3, "maximumIndependentSourceNormalizedRmse": 1.0}, budget)
    assert receipt["scores"][0]["normalizedRmse"] < 1.0
    assert receipt["scores"][0]["maximumSourceNormalizedRmse"] > 1.0
    assert receipt["selectedCandidate"] is None


def test_motion_inspection_and_direct_sampling_use_the_same_wrapped_native_field():
    from asterion.knowledge_providers import compile_motion_trace
    from asterion.knowledge_motion_samples import compile_motion_samples

    def calls(value):
        if isinstance(value,dict):
            if value.get("op")=="call":
                yield value.get("name")
            for child in value.values():
                yield from calls(child)
        elif isinstance(value,list):
            for child in value:
                yield from calls(child)
    trace=compile_motion_trace("future-motion-profile")
    samples=compile_motion_samples("future-native-field-operation")
    assert "motion.field-rational" in set(calls(trace["body"]))
    assert "motion.field-rational" in set(calls(samples["body"]))
