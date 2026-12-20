import json
import pathlib
import re
import sqlite3
import tempfile
import unittest

HOME=pathlib.Path(__file__).resolve().parents[1]
FUSION=HOME/"fusion/src/main/java/com/ailm/android"
STORE=(FUSION/"runtime/CoreOwnerArtworkEvidence.kt").read_text()
DB=(FUSION/"runtime/LocalDatabase.kt").read_text()
RUNTIME=(FUSION/"runtime/StandaloneRuntime.kt").read_text()
UI=(FUSION/"ui/screens/Screens.kt").read_text()
class OwnerReviewDelivery(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path=pathlib.Path(self.temp.name)/"library.db"
        self.db=sqlite3.connect(self.path)
        self.addCleanup(lambda:self.db.close())
        self.db.execute("CREATE TABLE images(image_id INT PRIMARY KEY, uri TEXT NOT NULL, active INT NOT NULL)")
        self.db.execute("INSERT INTO images VALUES (8,'content://original/account-a/82',1)")
        schema=re.search(r'"""(CREATE TABLE review_items \(.*?UNIQUE\(image_uri,review_type,comparison_key\)\))"""', DB,re.S).group(1)
        self.db.execute(schema)
        self.assertIn("const val NOTICE_SQL",STORE)
        self.sql=re.search(r'const val NOTICE_SQL = """(.*?)"""',STORE,re.S).group(1)
        self.key=json.dumps(dict(revision="a"*64,edition="b"*64,authority=2,proof="c"*64),separators=(",",":"))
    def save(self,key=None,clock=1):
        self.db.execute(self.sql,(key or self.key,clock,8))
    def row(self):
        return self.db.execute("SELECT review_id,status,payload_json,last_updated_ms,comparison_key FROM review_items").fetchall()
    def test_notice_survives_restart_and_retry_does_not_reopen_dismissal(self):
        self.save()
        self.db.execute("UPDATE review_items SET status='dismissed'")
        self.db.commit()
        self.db.close()
        self.db=sqlite3.connect(self.path)
        self.save(clock=10)
        self.assertEqual(self.row(),[(1,"dismissed",self.key,1,"")])
    def test_new_result_or_reapproved_edition_updates_same_notice_without_reusing_old_action(self):
        self.save(clock=19)
        self.db.execute("UPDATE review_items SET status='dismissed',correction_json='{\"note\":true}'")
        new=self.key.replace('"authority":2','"authority":3')
        self.save(new,clock=18)
        self.assertEqual(self.row(),[(1,"pending",new,20,"")])
        self.assertEqual(self.db.execute("SELECT correction_json FROM review_items").fetchone()[0],"{}")
    def test_inactive_original_never_gets_a_notice(self):
        self.db.execute("UPDATE images SET active=0")
        self.save()
        self.assertEqual(self.row(),[])
    def test_ui_reopens_exact_evidence_without_offering_original_or_approval_by_id(self):
        self.assertIn("fun ownerReviewObservation(",RUNTIME)
        body=RUNTIME.split("fun ownerReviewObservation(",1)[1].split("private fun ",1)[0]
        self.assertIn("ReviewProcessing.revision",body)
        self.assertIn("CoreOwnerArtworkEvidence.read(",body)
        self.assertIn("CoreOwnerArtworkEvidence.noticePayload(",body)
        self.assertIn('if(reviewType==CoreOwnerArtworkEvidence.NOTICE_TYPE)',UI)
        self.assertIn('CoreOwnerArtworkEvidence.NOTICE_TYPE',(FUSION/"runtime/ReviewProcessing.kt").read_text())
    def test_review_is_committed_with_evidence_and_recovers_old_stored_results_without_inference(self):
        save=STORE.split("fun save(",1)[1].split("fun read(",1)[0]
        self.assertLess(save.index("publishNotice("),save.index("if (passOwner == null || step == null) return"))
        replay=RUNTIME.split("private fun recoverOwnerReviewPage(",1)[1].split("private fun ",1)[0]
        self.assertIn("readNexusRatingSource(",replay)
        self.assertIn("ReviewProcessing.revision(",replay)
        self.assertIn("CoreOwnerArtworkEvidence.read(",replay)
        self.assertNotIn(".analyze(",replay)
if __name__=="__main__":
    unittest.main()
