"""Reviewable semantic mapping with real private SQLite history fixtures."""
import json
from remote_corpus.mapping import MappingLedger,verify_taxonomies
from remote_corpus.provider import CorpusError
from remote_corpus.tests.test_taxonomy_delta import TaxonomyDeltaTest

ACTOR=dict(actor="fixture-reviewer",reason="synthetic validation")
class MappingTest(TaxonomyDeltaTest):
    def setUp(self):
        super().setUp()
        self.ledger=MappingLedger.initialize(self.dir/"mappings.db")
        manifest=self.dir/"astra.json"
        manifest.write_text(json.dumps(dict(namespace="astra.art",revision="r1",
            concepts=[dict(id="creation-a",kind="tag"),dict(id="creation-b",kind="tag")])))
        manifest.chmod(0o600)
        self.config["mapping_store"]=str(self.ledger.path)
        self.config["astra_taxonomy_manifest"]=str(manifest)
        self.config["grants"][0]["taxonomy_mappings"]=True
        self.save()
    def record(self,astra="creation-a",relation="exact",**extra):
        return dict(nexus_id="A",nexus_kind="tag",astra_id=astra,astra_kind="tag",
                    nexus_taxonomy_revision=2,astra_taxonomy_revision="r1",relation=relation,**extra)
    def approve(self,proposal):
        return self.ledger.review(proposal["mapping_id"],proposal["mapping_revision"],"approved",ACTOR,
                                  verify=lambda record:verify_taxonomies(record,self.config))
    def test_conflict_requires_explicit_review_and_reversible_history(self):
        first=self.approve(self.ledger.propose(self.record(),ACTOR))
        competing=self.ledger.propose(self.record("creation-b"),ACTOR)
        with self.assertRaises(CorpusError) as conflict:
            self.approve(competing)
        self.assertEqual(conflict.exception.code,"mapping_exact_conflict_review_required")
        successor=self.ledger.propose(self.record("creation-b",supersedes={
            "mapping_id":first["mapping_id"],"mapping_revision":first["mapping_revision"]}),ACTOR)
        approved=self.approve(successor)
        restore=self.ledger.propose(self.record(supersedes={
            "mapping_id":approved["mapping_id"],"mapping_revision":approved["mapping_revision"]}),ACTOR)
        restored=self.approve(restore)
        self.assertEqual(restored["astra_id"],"creation-a")
        page=self.call("/v1/taxonomy/mappings",dict(limit=200))
        states=[e["review_state"] for e in page["items"]]
        self.assertEqual(states.count("superseded"),2)
        self.assertEqual(states.count("approved"),3)
        self.assertEqual(len(page["items"]),9)
        self.assertIsNone(page["next_cursor"])
    def test_approval_requires_actual_taxonomies(self):
        proposal=self.ledger.propose(self.record("missing"),ACTOR)
        with self.assertRaises(CorpusError) as missing:
            self.approve(proposal)
        self.assertEqual(missing.exception.code,"astra_canonical_id_unavailable")
        self.config.pop("astra_taxonomy_manifest")
        proposal=self.ledger.propose(self.record(),ACTOR)
        with self.assertRaises(CorpusError):
            self.approve(proposal)
        with self.assertRaises(CorpusError):
            self.ledger.review(proposal["mapping_id"],1,"rejected",ACTOR)
    def test_cursor_pins_ledger_highwater_and_revocation(self):
        proposal=self.ledger.propose(self.record(),ACTOR)
        self.approve(proposal)
        first=self.call("/v1/taxonomy/mappings",dict(limit=1))
        self.ledger.propose(self.record("creation-b",relation="related"),ACTOR)
        second=self.call("/v1/taxonomy/mappings",dict(limit=1,cursor=first["next_cursor"]))
        self.assertEqual(second["mapping_revision"],2)
        self.assertIsNone(second["next_cursor"])
        self.assertEqual(self.call("/v1/taxonomy/mappings",dict(since_revision=2))["items"][0]["mapping_revision"],3)
        self.config["grants"][0]["taxonomy_mappings"]=False
        self.save()
        with self.assertRaises(CorpusError) as denied:
            self.call("/v1/taxonomy/mappings",{})
        self.assertEqual(denied.exception.status,403)

for _name in tuple(dir(TaxonomyDeltaTest)):
    if _name.startswith("test_"):
        setattr(MappingTest,_name,None)
