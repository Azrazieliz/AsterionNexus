"""Future acceptance host-authority counterexamples; do not run in code-only work."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from asterion.owned.contracts import OwnedFault
from asterion.owned.experiment_authority import ExperimentCapability, operation_capability


class FrozenExperimentAuthority(unittest.TestCase):
    def test_returned_path_does_not_authorize_another_publication(self):
        with TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            capability = ExperimentCapability("nativePublishCandidate", None,
                {"/path": str(root / "target.asterion"), "/candidateFile": str(root / "candidate.asterion"),
                 "/construct": True, "/edit": True, "/publicationGrant": True}, 1)
            request = {"method": "nativePublishCandidate", "hostBinding": "publish", "revision": "a" * 64}
            call, name = operation_capability(request, {"publish": capability}, {}, root)
            self.assertEqual(call["path"], str(root / "target.asterion"))
            self.assertNotIn("hostBinding", call)
            self.assertEqual(name, "publish")
            for injected in ({"path": str(root / "other")}, {"candidateFile": str(root / "other")}, {"publicationGrant": True}):
                with self.assertRaises(OwnedFault):
                    operation_capability({**request, **injected}, {"publish": capability}, {}, root)

    def test_task_read_grant_cannot_become_run_or_change_journal(self):
        with TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            capability = ExperimentCapability("nativeTask", "state", {"/journal": str(root / "tasks")}, 2)
            request = {"method": "nativeTask", "operation": "state", "task": "actual-task", "hostBinding": "read"}
            call, _ = operation_capability(request, {"read": capability}, {}, None)
            self.assertNotIn("executionAuthorized", call)
            for change in ({"operation": "run"}, {"journal": str(root / "other")}, {"params": {"taskGrant": True}}):
                with self.assertRaises(OwnedFault):
                    operation_capability({**request, **change}, {"read": capability}, {}, root)

    def test_each_call_consumes_the_frozen_allocation(self):
        capability = ExperimentCapability("derivativeAction", "invoke", {}, 1)
        request = {"method": "derivativeAction", "operation": "invoke", "hostBinding": "action", "inputs": {"path": "a legitimate domain field"}}
        used = {}
        operation_capability(request, {"action": capability}, used, None)
        with self.assertRaises(OwnedFault):
            operation_capability(request, {"action": capability}, used, None)
        self.assertEqual(used, {"action": 1})

    def test_construction_chunk_source_is_bound_without_granting_a_directory(self):
        with TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            capability = ExperimentCapability("nativeStageCandidate", None,
                {"/path": str(root / "final"), "/stagingPath": str(root / "candidate"), "/chunks/0/path": str(root / "source")}, 1)
            request = {"method": "nativeStageCandidate", "hostBinding": "stage", "chunks": [{"kind": 1, "expectedSha256": "a" * 64}],
                "records": {"objects": {"id": {"payload": {"path": "domain data"}}}}, "dependencies": []}
            call, _ = operation_capability(request, {"stage": capability}, {}, root)
            self.assertEqual(call["chunks"][0]["path"], str(root / "source"))
            self.assertEqual(call["records"], request["records"])
            with self.assertRaises(OwnedFault):
                operation_capability({**request, "chunks": [{"path": str(root / "unselected")}]}, {"stage": capability}, {}, root)

    def test_actual_evaluation_file_paths_are_separate_from_observed_revision_pins(self):
        with TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            capability = ExperimentCapability("nativeEvolution", "allocate",
                {"/ledger": str(root / "sealed"), "/target/candidateFile": str(root / "candidate"),
                 "/target/baselineFile": str(root / "baseline")}, 1)
            request = {"method": "nativeEvolution", "operation": "allocate", "hostBinding": "evaluation",
                "target": {"namespace": "independent-target", "candidate": "a" * 64, "baseline": "b" * 64}}
            call, _ = operation_capability(request, {"evaluation": capability}, {}, root)
            self.assertEqual(call["target"]["candidate"], "a" * 64)
            with self.assertRaises(OwnedFault):
                operation_capability({**request, "target": {**request["target"], "candidateFile": str(root / "other")}},
                    {"evaluation": capability}, {}, root)

    def test_native_original_import_requires_host_path_and_frozen_bytes(self):
        with TemporaryDirectory() as directory:
            source = str(Path(directory).resolve() / "independent-plate.png")
            capability = ExperimentCapability("nativeImport", None, {"/path": source}, 1)
            request = {"method": "nativeImport", "hostBinding": "original", "mime": "image/png",
                "filename": "independent-plate.png", "expectedBytes": 123,
                "maximumBytes": 1024, "expectedSha256": "a" * 64}
            call, binding = operation_capability(request, {"original": capability}, {}, None)
            self.assertEqual(call["path"], source)
            self.assertEqual(call["expectedSha256"], request["expectedSha256"])
            self.assertEqual(binding, "original")
            self.assertFalse(capability.mutates)
            for change in ({"path": "/not-authorized"}, {"sourceReceipt": {}},
                    {"params": {"sourceReceipt": {}}}, {"expectedSha256": "not-a-digest"},
                    {"expectedBytes": True}, {"expectedBytes": 0}, {"maximumBytes": 122}):
                with self.assertRaises(OwnedFault):
                    operation_capability({**request, **change}, {"original": capability}, {}, None)
            with self.assertRaises(OwnedFault):
                ExperimentCapability("nativeImport", None, {}, 1).validate(None)

    def test_mutation_destination_cannot_escape_the_disposable_owner_root(self):
        with TemporaryDirectory() as granted, TemporaryDirectory() as outside:
            capability = ExperimentCapability("nativeConstruct", None, {"/path": str(Path(outside).resolve() / "target")}, 1)
            with self.assertRaises(OwnedFault):
                capability.validate(Path(granted))


if __name__ == "__main__":
    unittest.main()


def test_staged_patch_commit_receives_only_independent_publication_authority(tmp_path):
    import pytest
    trusted = ExperimentCapability("nativeCommitPatch", None, {"/publicationGrant": True}, 1)
    request = {"method": "nativeCommitPatch", "patchId": "actual-prior-stage", "hostBinding": "publish"}
    replay = {}
    bound, name = operation_capability(request, {"publish": trusted}, replay, tmp_path)
    assert name == "publish"
    assert bound == {"method":"nativeCommitPatch","patchId":"actual-prior-stage","publicationGrant":True}
    with pytest.raises(OwnedFault):
        operation_capability({**request,"publicationGrant":True},{"publish":trusted},{},tmp_path)
    with pytest.raises(OwnedFault):
        operation_capability(request,{"publish":trusted},{},None)
    with pytest.raises(OwnedFault):
        operation_capability(request,{"publish":trusted},replay,tmp_path)
    with pytest.raises(OwnedFault):
        ExperimentCapability("nativeCommitPatch",None,{},1).validate(tmp_path)
