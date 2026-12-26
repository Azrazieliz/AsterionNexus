"""Profile contracts must survive the shared Knowledge/Executable assembler."""
import unittest
import uuid
from asterion.knowledge_providers import Assembly, DOMAIN, ordinary_contract
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.creator import WorkItem

class AssemblyProfileContract(unittest.TestCase):
    def assemble(self, derivative, contract=None):
        namespace = str(uuid.uuid4())
        objective = {"export_policy": {}}
        if contract is not None:
            objective["profile_contract"] = contract
        item = WorkItem("profile", derivative, "original", None, (), namespace, "engineering",
                        ("profile",), objective, 1)
        return Assembly(item, Budget(1<<20, 100000, 1<<20), namespace).finish()["profile_export"]["contract"]

    def test_explicit_and_default_contract_for_every_profile(self):
        for derivative, domain in {**DOMAIN, **{f"E{i:02}": f"e{i:02}" for i in range(1,10)}}.items():
            with self.subTest(derivative=derivative):
                explicit = ordinary_contract(domain, "explicit", [], ["native"])
                self.assertEqual(self.assemble(derivative, explicit), explicit)
                self.assertEqual(self.assemble(derivative), ordinary_contract(domain, "profile", [], ["native"]))

    def test_unrecognized_default_is_not_invented(self):
        with self.assertRaises(OwnedFault):
            self.assemble("X99")
