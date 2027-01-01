"""Regression for source-derived E08 regional research scan receipts."""
import pathlib
import re
import sqlite3
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
STORE = (ROOT / "NexusDownloadV11Store.kt").read_text()
AGENDA = (ROOT / "NexusGroundedOpenConcepts.kt").read_text()


class RegionalResearchScan(unittest.TestCase):
    def test_concurrent_revision_does_not_exhaust_scan(self):
        db = sqlite3.connect(":memory:")
        for table in ("works", "members", "search_results"):
            db.execute(re.search(r'"""(CREATE TABLE ' + table + r'\(.*?)"""', STORE, re.S).group(1))
        sql = re.search(
            r'"""(SELECT w.id AS work_id,m.id AS member_id,m.version AS scanned_version FROM search_results r JOIN works w ON w.id=r.work_id.*?)"""',
            STORE, re.S,
        ).group(1)
        db.execute("""INSERT INTO works(id,source_id,module,title,identity,edition,inventory,metadata,kind,explicit,followed,required,revision,changed)
            VALUES('work','site','Artworks','title','identity','edition',1,'signed-field','original',0,0,0,'r',1)""")
        db.execute("INSERT INTO search_results VALUES('site','Artworks','q','work',1)")
        for index in range(35):
            db.execute("""INSERT INTO members(work_id,id,url,name,mime,bytes,sha,method,metadata,relative_path,ordinal,version,active)
                VALUES('work',?,'url','name','image/png',42,'sha','direct','{}','name',?,'v1',1)""", (f"{index:03}", index))
        def page(after_work="", after_member=""):
            return db.execute(sql, ("site", "q", "Artworks", after_work, after_work, after_member, "signed-field", "32")).fetchall()
        raw = page()
        self.assertEqual(len(raw), 32)
        # Reconciliation removes one raw result and revises another before hydration.
        db.execute("UPDATE members SET removed=1 WHERE id='003'")
        db.execute("UPDATE members SET version='v2' WHERE id='005'")
        current = {(w, m): v for w, m, v in db.execute("SELECT work_id,id,version FROM members WHERE removed=0")}
        admitted = [(w, m) for w, m, v in raw if current.get((w, m)) == v]
        self.assertEqual(len(admitted), 30)
        self.assertEqual([x[1] for x in page(*raw[-1][:2])], ["032", "033", "034"])
        # Bind the exercised SQL to the actual receipt and scheduler paths:
        # rejected hydration must not decrease scanned count or admit stale facts.
        self.assertIn("return rows.map{(id,member,version)->", STORE)
        self.assertIn("memberVersion(it)==version", STORE)
        self.assertIn("RegionalScanRow(id,member,candidate)", STORE)
        self.assertIn("w.candidate?.let{store.retainRegionalResearch", AGENDA)
        self.assertIn("after=w.workId;afterMember=w.memberId;save(0L)", AGENDA)
        self.assertIn("if(page.size<32)", AGENDA)


if __name__ == "__main__":
    unittest.main()
