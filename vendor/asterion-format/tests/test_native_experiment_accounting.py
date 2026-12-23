"""Future boundary regressions. Authored only during the code-only phase."""
from copy import deepcopy
from types import SimpleNamespace
import time
import unittest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.native_experiments import ExperimentGrant, NativeExperimentSession
from asterion.owned.ownership import MemoryOwner


class Boundary:
    def __init__(self, respond):
        self.respond = respond
        self.calls = []

    def request(self, request):
        self.calls.append(deepcopy(request))
        return self.respond(request)

    def cancel(self):
        pass


def experiment(respond, cancelled=lambda: False):
    # This fixture exercises only the host boundary; it is not product quality
    # evidence or a replacement for the independently observed native trials.
    value = object.__new__(NativeExperimentSession)
    value.grant = ExperimentGrant(work=10000, read_bytes=32 << 20,
        memory_bytes=8 << 20, output_bytes=16 << 20, wall_seconds=10,
        maximum_steps=3)
    value.budget = Budget(32 << 20, 20000, 32 << 20, cancelled=cancelled)
    value.budget.charge(reserve=8 << 20)
    value._native_reservations = {"owner": 8 << 20}
    value._reopen_required = set()
    value._capability_uses = {"owner": {}}
    value.files = {"owner": SimpleNamespace(allowed_effects=frozenset(),
        operation_capabilities={}, writable_root=None)}
    value.sessions = {"owner": Boundary(respond)}
    return value


class NativeExperimentAccounting(unittest.TestCase):
    request = {"method": "nativeQuery", "operation": "manifestMetadata"}

    def invoke(self, value):
        with MemoryOwner(value.budget) as owner:
            return value._invoke("owner", self.request, time.monotonic() + 10, owner)

    def test_retained_bytes_do_not_require_their_json_projection_in_memory(self):
        value = experiment(lambda request: {"revision": "a" * 64,
            "budget": {"work": 240, "outputBytes": 2 << 20}})
        _, observed = self.invoke(value)
        actual = value.sessions["owner"].calls[0]
        self.assertEqual(actual["budget"]["output_bytes"], 16 << 20)
        self.assertLess(actual["maximumReplyBytes"], 2 << 20)
        self.assertEqual(value.budget.output_bytes, 2 << 20)
        self.assertEqual(value.budget.work, 240)
        self.assertEqual(value.budget.reservations, 8 << 20)
        self.assertEqual(observed["outputAccounting"], "actual_native_budget")
        self.assertLess(observed["replyBytes"], observed["chargedOutputBytes"])

    def test_unknown_output_is_a_reserved_ceiling_not_a_zero_cost_measurement(self):
        value = experiment(lambda request: {"receipt": {"fuel": 7, "hostWork": 13}})
        _, observed = self.invoke(value)
        self.assertEqual(value.budget.work, 20)
        self.assertEqual(value.budget.output_bytes, 16 << 20)
        self.assertEqual(observed["outputAccounting"], "reserved_unreported_ceiling")

    def test_cancellation_after_native_entry_does_not_erase_the_reserved_debit(self):
        stopped = [False]
        def stop(request):
            stopped[0] = True
            raise OwnedFault("cancelled", "interrupted native boundary")
        value = experiment(stop, lambda: stopped[0])
        with self.assertRaises(OwnedFault):
            self.invoke(value)
        self.assertEqual(value.budget.work, 10000)
        self.assertEqual(value.budget.output_bytes, 16 << 20)
        self.assertEqual(value.budget.reservations, 8 << 20)

    def test_negative_or_over_grant_output_cannot_refund_an_effectful_call(self):
        for invalid in (-1, True, 17 << 20):
            with self.subTest(invalid=invalid):
                value = experiment(lambda request: {"budget": {"work": 20, "outputBytes": invalid}})
                with self.assertRaises(OwnedFault):
                    self.invoke(value)
                self.assertEqual(value.budget.work, 10000)
                self.assertEqual(value.budget.output_bytes, 16 << 20)


if __name__ == "__main__":
    unittest.main()
