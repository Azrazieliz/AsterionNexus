"""Future continuation-trial boundary counterexamples, not product evidence."""
import time
import unittest
from types import SimpleNamespace
from unittest.mock import Mock

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.experiment_authority import ExperimentCapability
from asterion.owned.native_experiments import ExperimentGrant, NativeExperimentSession
from asterion.owned.ownership import MemoryOwner


class CompletionTrial(unittest.TestCase):
    def fixture(self):
        session = object.__new__(NativeExperimentSession)
        session.grant = ExperimentGrant(work=100000, read_bytes=1 << 20,
            memory_bytes=1 << 20, output_bytes=1 << 20, wall_seconds=10, maximum_steps=8)
        session.budget = Budget(16 << 20, 1000000, 8 << 20)
        session.files = {"visual": SimpleNamespace(operation_capabilities={
            "run": ExperimentCapability("derivativeTask", "run", {}, 4),
            "result": ExperimentCapability("derivativeTask", "result", {}, 1)})}
        session._invoke = Mock()
        observations = {"start": {"result": {"task": {"id": "actual-task", "status": "queued"}},
            "observation": {"operation": "derivativeTask", "nativeOperation": "start"}}}
        step = {"id": "complete", "kind": "completeDerivativeTask", "file": "visual",
            "task": {"observedStep": "start", "pointer": "/task/id"}, "maximumStages": 4,
            "runBinding": "run", "resultBinding": "result",
            "runBudget": session.grant.native(), "resultBudget": session.grant.native()}
        return session, observations, step

    def stage(self, status, identity="actual-task"):
        return ({"status": status, "task": {"id": identity, "status": status},
                 "stageExecuted": True, "canonicalPublication": False}, {"operation": "derivativeTask"})

    def test_completion_selects_actual_durable_result_not_intermediate_stage(self):
        session, observations, step = self.fixture()
        retained = {"artifacts": [{"resource": "actual-output"}], "taskCheckpoint": {
            "task": "actual-task", "recoveredActualBytes": True, "newExecution": False}}
        session._invoke.side_effect = [self.stage("queued"), self.stage("completed"),
            (retained, {"operation": "derivativeTask"})]
        with MemoryOwner(session.budget) as owner:
            result, witness = session._complete_derivative_task("visual", step, observations, time.monotonic() + 10, owner)
            self.assertIs(result, retained)
            self.assertEqual(len(witness["stageCalls"]), 2)
            self.assertEqual([call.args[1]["operation"] for call in session._invoke.call_args_list], ["run", "run", "result"])

    def test_unfinished_or_wrong_identity_cannot_return_retained_result(self):
        for replies in ([self.stage("queued")] * 4, [self.stage("completed", "other")],
                        [({"status": "pending", "executed": False}, {})]):
            session, observations, step = self.fixture()
            session._invoke.side_effect = replies
            with MemoryOwner(session.budget) as owner:
                with self.assertRaises(OwnedFault):
                    session._complete_derivative_task("visual", step, observations, time.monotonic() + 10, owner)
            self.assertTrue(all(call.args[1]["operation"] == "run" for call in session._invoke.call_args_list))

    def test_literal_task_and_missing_host_capability_rejected_before_execution(self):
        session, observations, step = self.fixture()
        for changed in ({**step, "task": "actual-task"}, {**step, "runBinding": "not-granted"}):
            with MemoryOwner(session.budget) as owner:
                with self.assertRaises(OwnedFault):
                    session._complete_derivative_task("visual", changed, observations, time.monotonic() + 10, owner)
        session._invoke.assert_not_called()


if __name__ == "__main__":
    unittest.main()
