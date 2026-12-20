"""Offline SQLite regression for one-output selected-original provenance."""
from pathlib import Path
import re
import sqlite3
import unittest

APP = Path(__file__).resolve().parents[1] / "app/src/main/java"
SRC = (APP / "com/asterion/videoflow/DirectTransferIndex.kt").read_text(encoding="utf-8")
TRANSFER = (APP / "com/azrael/galleryflow/SelectedPageTransfer.kt").read_text(encoding="utf-8")

def statement(pattern):
    return re.search(pattern,SRC,re.S)[1]

BASE = statement(r'db\.execSQL\("""(CREATE TABLE attempts\(.*?\))"""\)')
MEMBERS = statement(r'db\.execSQL\("""(CREATE TABLE selected_members\(.*?\))"""\)')
MEMBER_TRIGGER = statement(r'db\.execSQL\("""(CREATE TRIGGER forget_selected_members .*? END)"""\)')
FROZEN = statement(r'db\.execSQL\("""(CREATE TABLE selected_frozen\(.*?\))"""\)')
FROZEN_TRIGGER = statement(r'db\.execSQL\("""(CREATE TRIGGER forget_selected_frozen .*? END)"""\)')
OWNER = statement(r'longForQuery\(db,"""(SELECT COUNT\(\*\) FROM attempts\s+WHERE job=.*?\))""",')
EXISTS = statement(r'"(SELECT EXISTS\(SELECT 1 FROM selected_frozen.*?)"')
CONFLICT = statement(r'"(SELECT 1 FROM selected_members WHERE root=\? AND witness<>\? LIMIT 1)"')
CURRENT = statement(r'"(SELECT witness FROM selected_frozen WHERE root=\?)"')
OLD_WITNESS = "a"*64
NEW_WITNESS = "b"*64

class ExactSelectedProvenance(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        for sql in (BASE,MEMBERS,MEMBER_TRIGGER):
            self.db.execute(sql)

    def upgrade(self):
        self.assertIn("if(oldVersion<5)createFrozenSelections(db)",SRC)
        for sql in (FROZEN,FROZEN_TRIGGER):self.db.execute(sql)

    def offer(self,job,root,listed):
        self.db.execute("INSERT INTO attempts(job,root,stamp,offered,name,listed) VALUES(?,?,12,7,'Selected',?)",
                        (job,root,listed))

    def has(self,root):
        return bool(self.db.execute(EXISTS,(root,root)).fetchone()[0])

    def pin(self,job,root,witness):
        if self.db.execute(OWNER,(job,root,root,job)).fetchone()[0]!=1:
            return False
        conflict=self.db.execute(CONFLICT,(root,witness)).fetchone()
        retained=self.db.execute(CURRENT,(root,)).fetchone()
        if conflict or retained and retained[0]!=witness:
            return False
        if not retained:
            self.db.execute("INSERT INTO selected_frozen(root,witness) VALUES(?,?)",(root,witness))
        return True

    def test_single_output_plan_survives_restart_and_is_not_a_fake_gallery_member(self):
        self.upgrade()
        self.offer("first","comic",1)
        self.assertFalse(self.has("comic"))
        self.assertTrue(self.pin("first","comic",OLD_WITNESS))
        self.assertEqual(self.db.execute("SELECT COUNT(*) FROM selected_members").fetchone()[0],0)
        self.db.commit()
        restarted=sqlite3.connect(":memory:")
        self.addCleanup(restarted.close)
        self.db.backup(restarted)
        self.db=restarted
        self.assertTrue(self.has("comic"))
        self.assertFalse(self.has("different"))
        recovery=TRANSFER.split("val originals=freeze",1)[1]
        self.assertLess(recovery.index("if(history.hasFrozenSelection(root))throw FrozenSelectionUnavailable()"),recovery.index("inspect(app,request"))
        self.assertLess(recovery.index("history.pinFrozenSelection(job,root,seal)"),recovery.index("files.download"))
        self.assertFalse(self.pin("first","comic",NEW_WITNESS))
        self.assertTrue(self.pin("first","comic",OLD_WITNESS))

    def test_existing_multi_member_witness_and_replacement_attempt_remain_exact(self):
        self.offer("old","album",1)
        for ordinal in (1,2):
            self.db.execute("INSERT INTO selected_members(root,ordinal,expected,witness,origin) VALUES ('album',?,2,?,?)",
                            (ordinal,OLD_WITNESS,str(ordinal)*64))
        self.upgrade()
        self.assertTrue(self.has("album"))
        self.assertFalse(self.pin("old","album",NEW_WITNESS))
        self.assertIsNone(self.db.execute(CURRENT,("album",)).fetchone())
        self.assertTrue(self.pin("old","album",OLD_WITNESS))
        self.offer("new","album",0)
        self.assertFalse(self.pin("old","album",OLD_WITNESS))
        self.db.execute("DELETE FROM attempts WHERE job='old'")
        self.assertTrue(self.has("album"))
        self.assertTrue(self.pin("new","album",OLD_WITNESS))
        self.db.execute("DELETE FROM attempts WHERE job='new'")
        self.assertFalse(self.has("album"))
        self.assertFalse(self.pin("new","album",OLD_WITNESS))

if __name__=="__main__":
    unittest.main()
