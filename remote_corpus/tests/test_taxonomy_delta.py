import sqlite3
from remote_corpus.knowledge import Knowledge
from remote_corpus.provider import CorpusError
from remote_corpus.tests.test_gateway import TestGateway

class TaxonomyDeltaTest(TestGateway):
    def setUp(self):
        super().setUp()
        old=self.dir/"old.db"
        new=self.dir/"new.db"
        for path,revision,rows in ((old,1,[("A","unchanged"),("B","alias edit"),("C","deleted")]),
                                   (new,2,[("A","unchanged"),("B","alias edit"),("D","new")])):
            with sqlite3.connect(path) as db:
                db.executescript("""
                    CREATE TABLE fusion_taxonomy_revision(id INTEGER PRIMARY KEY,revision INTEGER);
                    CREATE TABLE fusion_tags(tag_id TEXT PRIMARY KEY,canonical_name TEXT,category TEXT,parent_tag_id TEXT,updated_at_ms INTEGER);
                    CREATE TABLE fusion_tag_aliases(alias_id TEXT PRIMARY KEY,tag_id TEXT,alias_value TEXT,locale TEXT);
                """)
                db.execute("INSERT INTO fusion_taxonomy_revision VALUES(1,?)",(revision,))
                for key,name in rows:
                    db.execute("INSERT INTO fusion_tags VALUES(?,?,'fixture',NULL,100)",(key,name))
                db.execute("INSERT INTO fusion_tag_aliases VALUES('b_alias','B',?,'en')",
                           ("before" if revision==1 else "after",))
        previous=dict(snapshot_id="previous",fusion=str(old))
        self.old_revision=Knowledge(previous).revision()
        self.config["previous_knowledge"]=[previous]
        self.config["knowledge"]=dict(snapshot_id="current",fusion=str(new))
        self.config["grants"][0]["taxonomy"]=True
        self.save()

    def test_paginated_alias_edit_addition_and_tombstone(self):
        body=dict(from_knowledge_revision=self.old_revision,limit=1)
        changes=[]
        cursors=set()
        for _ in range(5):
            page=self.call("/v1/taxonomy/changes",body)
            self.assertEqual(page["from_taxonomy_revision"],1)
            self.assertEqual(page["to_taxonomy_revision"],2)
            changes.extend(page["items"])
            cursor=page["next_cursor"]
            if not cursor:
                break
            self.assertNotIn(cursor,cursors)
            cursors.add(cursor)
            body["cursor"]=cursor
        else:
            self.fail("taxonomy cursor did not terminate")
        self.assertEqual([(x["tag_id"],x["operation"]) for x in changes],
                         [("B","upsert"),("C","remove"),("D","upsert")])
        self.assertEqual(changes[0]["tag"]["aliases"][0]["alias_value"],"after")

    def test_denial_and_expired_history(self):
        with self.assertRaises(CorpusError) as missing:
            self.call("/v1/taxonomy/changes",dict(from_knowledge_revision="0"*64))
        self.assertEqual(missing.exception.code,"previous_knowledge_revision_unavailable")
        self.config["grants"][0]["taxonomy"]=False
        self.save()
        with self.assertRaises(CorpusError) as denied:
            self.call("/v1/taxonomy/changes",dict(from_knowledge_revision=self.old_revision))
        self.assertEqual(denied.exception.status,403)

# Inherited live-provider tests are independently discovered in TestGateway.
for _name in tuple(dir(TestGateway)):
    if _name.startswith("test_"):
        setattr(TaxonomyDeltaTest,_name,None)
