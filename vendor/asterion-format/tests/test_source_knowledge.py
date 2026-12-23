"""Original synthetic fixtures for complete-source taxonomy import semantics."""
import json
import tempfile
import unittest
from pathlib import Path
from native.qa.build_source_knowledge import full_taxonomy


class SourceTaxonomyTests(unittest.TestCase):
    def fixture(self,root):
        original="""# Generated test source
## 5. SELECTABLE CHARACTER CONCEPT ENTRIES
### SC001 — Test body
Complete source body. Preserve this detail, uncertainty and counterexample.
#### Boundary
Do not silently remove the alternative construction.
### SC002 — Test body variant
An independently fixed legacy source contract, including its exact variant.
## 6. VARIANT / SUBCONCEPT REGISTRY
Historical variant commentary remains in the original resource.
## 7. NON-SELECTABLE MATERIALIZATION LIBRARY
### MK001 — Test internal mechanism
This generated mechanism is not a selectable identity.
## 7A. INTERACTION TOPOLOGY / FUSION STRUCTURES
### T01 — Test topology
Full topology definition and generated failure cases.
## 8. CANONICAL NON-SELECTABLE DISPOSITIONS
End of source.
"""
        graph={"roots":["BC001"],"nodes":{"BC001":{"leaves":["SC001","SC002","SC003"],"children":[]}},
            "aliases":[{"terms":["test bodies"],"targets":["BC001"]}],"domains":{"test":{"targets":["BC001"]}}}
        overlay={"legacyContracts":[{"id":"SC001","name":"Test body"},{"id":"SC002","name":"Test body variant"}],
            "newContracts":[{"id":"SC003","name":"New test body","coreIdentity":"Generated independent test definition"}],
            "graph":graph,"legacyVariantMap":{"SC002":{"activeIdentity":"SC001","preserveFixedLiteral":True}},"activeIds":["SC001","SC003"]}
        specialists={"status":"generated test data; no owner approval","populations":[{"code":"ZZ","records":[
            {"id":"ZZ001","name":"Specialist test","path":["Generated","Branch"],"visualIdentity":"Original generated test definition","applicationAndBoundary":"Explicit test boundary"}]}]}
        paths={k:root/(k+suffix) for k,suffix in (("original",".md"),("overlay",".json"),("specialists",".json"))}
        paths["original"].write_text(original,encoding="utf-8")
        paths["overlay"].write_text(json.dumps(overlay),encoding="utf-8")
        paths["specialists"].write_text(json.dumps(specialists),encoding="utf-8")
        return {k:str(p) for k,p in paths.items()},overlay

    def test_exact_legacy_contract_and_branch_remapping_remain_distinct(self):
        with tempfile.TemporaryDirectory() as d:
            spec,_=self.fixture(Path(d));result=full_taxonomy(spec)
            self.assertEqual(result["exact"]["Test body variant"],"SC002")
            self.assertEqual(result["pools"]["test bodies"],["SC001","SC003"])
            self.assertEqual(result["pools"]["ZZ/Generated/Branch"],["ZZ001"])
            self.assertIn("uncertainty and counterexample",result["definitions"]["SC001"]["originalContract"])
            self.assertIn("alternative construction",result["definitions"]["SC001"]["originalContract"])
            self.assertNotIn("SC002",result["definitions"]["SC001"]["originalContract"])
            self.assertIn("exact variant",result["definitions"]["SC002"]["originalContract"])
            self.assertFalse(result["materialization"]["MK001"]["selectable"])
            self.assertFalse(result["materialization"]["T01"]["selectable"])
            self.assertNotIn("T01",result["materialization"]["MK001"]["originalContract"])
            self.assertNotIn("MK001",result["pools"]["X"])

    def test_missing_original_contract_and_orphaned_graph_are_not_silently_normalized(self):
        with tempfile.TemporaryDirectory() as d:
            spec,overlay=self.fixture(Path(d))
            overlay["legacyContracts"].pop();Path(spec["overlay"]).write_text(json.dumps(overlay))
            with self.assertRaisesRegex(ValueError,"coverage"):full_taxonomy(spec)
            spec,overlay=self.fixture(Path(d))
            overlay["graph"]["nodes"]["ORPHAN"]={"leaves":[],"children":[]}
            Path(spec["overlay"]).write_text(json.dumps(overlay))
            with self.assertRaisesRegex(ValueError,"unreachable"):full_taxonomy(spec)

    def test_population_names_preserve_homonyms_and_reject_order_dependent_lookup(self):
        with tempfile.TemporaryDirectory() as d:
            spec,_=self.fixture(Path(d));path=Path(spec["specialists"])
            s=json.loads(path.read_text());s["populations"][0]["records"][0]["name"]="Test body"
            s["populations"].append({"code":"YY","records":[
                {"id":"YY001","name":"Common specialist","path":["Branch"]},
                {"id":"YY002","name":"Test body","path":["Branch"]}]})
            s["populations"][0]["records"].append({"id":"ZZ002","name":"Common specialist","path":["Branch"]})
            path.write_text(json.dumps(s));result=full_taxonomy(spec)
            self.assertEqual(result["exact"]["Test body"],"SC001")
            self.assertEqual(result["exact"]["SC/Test body"],"SC001")
            self.assertEqual(result["exact"]["ZZ/Test body"],"ZZ001")
            self.assertEqual(result["exact"]["YY/Test body"],"YY002")
            self.assertNotIn("Common specialist",result["exact"])
            self.assertEqual(result["exact"]["YY/Common specialist"],"YY001")


if __name__=="__main__":unittest.main()
