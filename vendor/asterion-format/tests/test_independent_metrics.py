"""Future concrete independent-instrument policy and discovery tests."""
import unittest

from asterion.owned.contracts import Budget, NativeContext, NativeHandle, Offer, OwnedFault
from asterion.owned.conformance import NativeIndependentInstrument
from asterion.owned.independent_metrics import compile_instrument, validate


def specification():
    return {"schema": "asterion.independent-measurement/1", "metric": "decoded-position-error", "measure": "numeric",
        "kind": "exact", "maximumElements": 100, "maximumChecks": 16, "actual": "/conventional/geometry/decoded/samples",
        "truth": "/positions", "maximumLoss": 0.0001, "scale": 1, "aggregation": "maximum",
        "observationScope": "Actual independently decoded sampled coordinates in metres"}


class IndependentPolicies(unittest.TestCase):
    def test_exact_required_predicates_cannot_tolerate_missing_success(self):
        spec = specification()
        spec.update(measure="assertions", maximumLoss=0.25, checks=[{"actual": "/result", "truth": "/expected", "relation": "equal"}])
        with self.assertRaises(OwnedFault):
            validate(spec)

    def test_candidate_cannot_select_an_unimplemented_algorithm(self):
        spec = specification()
        spec["measure"] = "trust-candidate-complete-flag"
        with self.assertRaises(OwnedFault):
            validate(spec)

    def test_frozen_policy_is_owned_by_the_actual_program(self):
        spec = specification()
        descriptor = {"operation": "evaluation.measure/positions", "specification": spec, "export_policy": {}, "max_input_bytes": 1 << 20}
        compiled = compile_instrument(descriptor)
        spec["maximumLoss"] = 100
        body = compiled["program"]["body"]["fields"]["measurement"]
        self.assertEqual(body["op"], "independent.measure")
        self.assertEqual(body["spec"]["value"]["maximumLoss"], 0.0001)
        self.assertEqual(compiled["contract"]["effects"], [])

    def test_frequency_grid_cannot_repeat_an_observation_or_exceed_nyquist(self):
        spec = specification()
        spec.update(measure="spectral-window", windowSamples=64, magnitudeFloor=0.000001, bins=[1, 1])
        with self.assertRaises(OwnedFault):
            validate(spec)
        spec["bins"] = [33]
        with self.assertRaises(OwnedFault):
            validate(spec)


class ActualInstrumentDiscovery(unittest.TestCase):
    def test_catalog_does_not_authorize_an_unbound_or_self_owned_offer(self):
        class ObservedBackend:
            def query(self, handle, selector, budget):
                budget.charge(work=1)
                return {"revision": handle.revision, "records": [{"id": handle.object_id, "type": "asterion:profile",
                    "payload": {"data": {"independentMeasurementOperations": {"position": {"mechanism": "native-metric", "contract": "actual-contract",
                        "requestRole": "observation", "resultRole": "measurement"}}}}}]}
        handle = NativeHandle("independent", "a" * 64, "independent:profile", "profile", "native", "lease")
        offer = Offer("independent", "a" * 64, "native-metric", "actual-contract", ("observation",), ("measurement",))
        context = NativeContext(ObservedBackend(), {"independent": "a" * 64}, (handle,), (), frozenset({"independent_evaluation"}),
            Budget(max_bytes=1 << 20, max_work=1_000_000, max_outputs=1 << 20))
        with self.assertRaises(OwnedFault):
            NativeIndependentInstrument.from_native_file(context, handle, metric="position", candidates={("candidate", "b" * 64)})
        context.offers = (offer,)
        with self.assertRaises(OwnedFault):
            NativeIndependentInstrument.from_native_file(context, handle, metric="position", candidates={("independent", "a" * 64)})
        instrument = NativeIndependentInstrument.from_native_file(context, handle, metric="position", candidates={("candidate", "b" * 64)})
        self.assertEqual(instrument.offer, offer)


if __name__ == "__main__":
    unittest.main()
