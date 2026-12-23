"""Future D29 qualification allocation tests; no product execution."""
import unittest
from asterion.owned.contracts import OwnedFault
from asterion.owned.wp08_interface_trials import _require_e09_package_witness


class TypedCreatedPackageObservations(unittest.TestCase):
    def test_counts_and_implementation_do_not_substitute_for_typed_payloads(self):
        owner = "00000000-0000-4000-8000-000000000001"
        obj = owner + ":00000000-0000-4000-8000-000000000002"
        mech = owner + ":00000000-0000-4000-8000-000000000003"
        selectors = {"authored-body": {"table": "objects", "identity": obj}}
        expected = {"/report/profile": "K01", "/report/authority": "authorized-for-observation",
                    "/closure/complete": True, "/semanticTables/objects/entries": 5}
        def verify(config, values):
            _require_e09_package_witness({"semanticRecords": config}, [{"path": p,"value": v} for p,v in values.items()])
        with self.assertRaisesRegex(OwnedFault, "actual typed payload"):
            verify(selectors, expected)
        expected["/semanticRecords/authored-body/payloadSha256"] = "a" * 64
        verify(selectors, expected)
        with self.assertRaisesRegex(OwnedFault, "relevant actual semantic witnesses"):
            verify(selectors, {**expected, "/report/profile": "E03"})
        with self.assertRaisesRegex(OwnedFault, "fixed actual record address"):
            verify(selectors, {**expected, "/semanticRecords/authored-body/identity": mech})
        verify({**selectors, "owned-operation": {"table": "mechanisms", "identity": mech}},
               {**expected, "/report/profile": "E03", "/semanticRecords/owned-operation/payloadSha256": "b" * 64})
