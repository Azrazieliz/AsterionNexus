#!/usr/bin/env python3
"""Exercise the actual translation evidence SQL against an isolated SQLite DB."""
import hashlib
import pathlib
import re
import sqlite3
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus/NexusProseTermEvidence.kt"
CODE = SOURCE.read_text()
INDEPENDENT = re.search(r'private const val independent = "([^"]+)"', CODE).group(1)
TRIPLES = [s.replace("$independent", INDEPENDENT) for s in re.findall(r'"""(.*?)"""', CODE, re.S)]

def sql(prefix):
    matches = [q for q in TRIPLES if q.strip().startswith(prefix)]
    if len(matches) != 1:
        raise AssertionError((prefix, len(matches)))
    return matches[0]

class EvidenceTests(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        for q in TRIPLES:
            if q.strip().startswith(("CREATE TABLE", "CREATE INDEX")):
                self.db.execute(q)
        self.insert = sql("INSERT OR IGNORE INTO prose_term_contexts")
        self.promote = sql("UPDATE prose_term_contexts SET origin=")
        self.positive = sql("SELECT c.source_hash,c.target_hash,c.source,c.target,c.origin")
        self.negative = sql("SELECT c.target FROM prose_term_target_anchors")
    def record(self, original, target, origin, run="edition", language="ja"):
        hashes = [hashlib.sha256(x.encode()).hexdigest() for x in (original,target)]
        args = [run,language,*hashes,original,target,origin]
        row = self.db.execute(self.insert,args)
        if origin in ("native-direct","owner-wording","approved-exact-term"):
            added=self.db.execute("INSERT OR IGNORE INTO prose_term_independent_sources VALUES(?,?,?)",(run,language,hashes[0])).rowcount
            if added: self.db.execute(sql("INSERT INTO prose_term_independent_totals VALUES"),(run,language))
        if row.rowcount:
            for n in range(len(original)-1):
                self.db.execute("INSERT OR IGNORE INTO prose_term_source_anchors VALUES(?,?,?,?)",(run,language,original[n:n+2],row.lastrowid))
            for word in target.split():
                self.db.execute("INSERT OR IGNORE INTO prose_term_target_anchors VALUES(?,?,?,?)",(run,language,word,row.lastrowid))
        elif origin in ("native-direct","owner-wording","approved-exact-term"):
            self.db.execute(self.promote,(origin,run,language,*hashes,origin,origin))
    def positive_rows(self):
        return self.db.execute(self.positive,("edition","ja","青石")).fetchall()
    def negative_rows(self):
        return self.db.execute(self.negative,("edition","ja","azure","青石","azure")).fetchall()
    def total(self):
        row=self.db.execute("SELECT distinct_sources FROM prose_term_independent_totals WHERE run=? AND language=?",("edition","ja")).fetchone()
        return row[0] if row else 0
    def test_self_reinforcing_outputs_never_add_positive_or_negative_evidence(self):
        for i in range(25):
            self.record(f"青石{i}","azure", "context-dependent")
        self.record("砂金","azure","context-dependent")
        self.record("青石甲","azure","native-complete")
        self.assertEqual(self.positive_rows(),[])
        self.assertEqual(self.negative_rows(),[])
        self.assertEqual(self.total(),0)
        self.record("青石一","azure","native-direct")
        self.record("青石二","azure","owner-wording")
        self.record("青石三","azure","approved-exact-term")
        self.record("砂金","azure","native-direct")
        self.record("金川","river","native-direct")
        self.assertEqual(len(self.positive_rows()),3)
        self.assertEqual(self.negative_rows(),[("azure",)])
        self.assertEqual(self.total(),5)
    def test_exact_promotion_does_not_duplicate_and_conflicting_targets_retained(self):
        self.record("青石","azure","context-dependent")
        self.record("青石","azure","native-direct")
        self.record("青石","azure","context-dependent")
        self.record("青石","azure","owner-wording")
        self.record("青石","blue","native-direct")
        self.assertEqual(self.total(),1)
        self.assertEqual({(r[3],r[4]) for r in self.positive_rows()},{("azure","owner-wording"),("blue","native-direct")})
    def test_historical_readback_only_promotes_exact_direct_window_and_paginates(self):
        self.db.execute("CREATE TABLE prose_segments(run TEXT,part INT,sequence INT,address TEXT,original TEXT,english TEXT,PRIMARY KEY(run,part,sequence))")
        self.db.execute("CREATE TABLE prose_context_windows(run TEXT,address TEXT,mode TEXT,learned_applied INT,PRIMARY KEY(run,address))")
        for i in range(130):
            self.db.execute("INSERT INTO prose_segments VALUES(?,?,?,?,?,?)",("edition",i//5,i%5,str(i),f"青石{i}","azure"))
            if i%3!=0:
                self.db.execute("INSERT INTO prose_context_windows VALUES(?,?,?,?)",("edition",str(i),"standalone",1 if i%3==1 else 0))
        cursor=(-1,-1)
        seen=[]
        while True:
            rows=self.db.execute(sql("SELECT p.part,p.sequence,p.original,p.english,w.mode,w.learned_applied"),("edition",cursor[0],cursor[0],cursor[1])).fetchall()
            if not rows: break
            for part,sequence,source,target,mode,applied in rows:
                self.record(source,target,"native-direct" if mode=="standalone" and applied==0 else "retained-complete")
                seen.append((part,sequence))
            cursor=seen[-1]
        self.assertEqual(len(seen),130)
        self.assertEqual(len(set(seen)),130)
        self.assertEqual(self.total(),43)
        self.assertEqual(len(self.positive_rows()),43)
        self.assertEqual(self.db.execute("SELECT COUNT(*) FROM prose_term_contexts").fetchone()[0],130)
    def test_migration_keeps_legacy_data_and_rebuilds_only_derived_counters(self):
        self.record("青石","azure","context-dependent")
        self.record("青石","blue","owner-wording")
        self.record("青石","blue","native-direct","other")
        self.db.execute("INSERT INTO prose_term_backfill VALUES(?,?,?,?)",("edition","ja",2,3))
        self.db.execute("DELETE FROM prose_term_independent_sources")
        self.db.execute("DELETE FROM prose_term_independent_totals")
        self.db.execute(sql("INSERT OR IGNORE INTO prose_term_independent_sources\n"))
        self.db.execute(sql("INSERT OR REPLACE INTO prose_term_independent_totals"))
        self.db.execute("DELETE FROM prose_term_backfill")
        self.assertEqual(self.total(),1)
        self.assertEqual(self.db.execute("SELECT COUNT(*) FROM prose_term_contexts").fetchone()[0],3)
        self.assertEqual(self.db.execute("SELECT COUNT(*) FROM prose_term_backfill").fetchone()[0],0)
        self.assertEqual(len(self.positive_rows()),1)

if __name__=="__main__":
    unittest.main()
