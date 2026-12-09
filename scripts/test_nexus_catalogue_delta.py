"""Regression for actual Kotlin catalogue delta SQL (source-only fixture)."""
import pathlib
import re
import sqlite3
import unittest

SOURCE = (pathlib.Path(__file__).resolve().parents[1] /
          "app/src/main/java/com/asterion/nexus/NexusCatalogueDelta.kt").read_text()
COLUMNS = re.search(r'const val COLUMNS="([^"]+)"', SOURCE).group(1)
MERGE = re.search(r'db.execSQL\("""(INSERT INTO inventory_entries.*?)"""', SOURCE, re.S).group(1).replace("$COLUMNS", COLUMNS)
CHANGED = re.search(r'val changed="""(.*?)"""', SOURCE, re.S).group(1)
COUNTS = re.search(r'db.rawQuery\("""(SELECT COALESCE\(SUM.*?WHERE n.inventory_id=\?)"""', SOURCE, re.S).group(1).replace("$changed", CHANGED)
REMOVED = re.search(r'val removed=db.rawQuery\("""(SELECT COUNT\(\*\).*?)"""', SOURCE, re.S).group(1)


class CatalogueDeltaTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.execute("CREATE TABLE inventory_entries(inventory_id TEXT,ordinal INTEGER,asset_id TEXT,fs_id INTEGER,path TEXT,bytes INTEGER,md5 TEXT,mime TEXT,revision TEXT,display_name TEXT,modified INTEGER,PRIMARY KEY(inventory_id,ordinal),UNIQUE(inventory_id,asset_id),UNIQUE(inventory_id,path))")
        for sql in re.findall(r'db.execSQL\("(CREATE TEMP TABLE [^"]+)"\)', SOURCE):
            self.db.execute(sql)

    def test_move_replace_remove_add(self):
        for i, path in enumerate(["/same", "/old-name", "/gone", "/replaced"]):
            self.db.execute("INSERT INTO inventory_entries VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                            ("old", i, str(i), i + 1, path, 1, "", "text/plain", "r"+str(i), path, 1))
        self.db.executemany("INSERT INTO nexus_capture_removed VALUES(?)",
                            [(p,) for p in ("/old-name", "/gone", "/replaced")])
        for identity, path in (("1", "/new-name"), ("4", "/replaced"), ("5", "/added")):
            self.db.execute("INSERT INTO nexus_capture_changed VALUES(?,?,?,?,?,?,?,?,?)",
                            (identity, int(identity)+1, path, 2, "", "text/plain", "new"+identity, path, 2))
        self.db.execute(MERGE, ("current", "old"))
        self.assertEqual(self.db.execute(COUNTS, ("old", "current")).fetchone(), (2, 1, 1))
        self.assertEqual(self.db.execute(REMOVED, ("old", "current")).fetchone(), (2,))
        self.assertEqual(self.db.execute("SELECT ordinal,path FROM inventory_entries WHERE inventory_id='current' ORDER BY ordinal").fetchall(),
                         [(0, "/added"), (1, "/new-name"), (2, "/replaced"), (3, "/same")])
        self.assertEqual(self.db.execute("SELECT COUNT(*) FROM inventory_entries WHERE inventory_id='old'").fetchone(), (4,))

    def test_unchanged_baseline_and_empty_population(self):
        self.db.execute("INSERT INTO inventory_entries VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                        ("old", 0, "id", 1, "/one", 0, "", "text/plain", "rev", "one", 1))
        self.db.execute(MERGE, ("current", "old"))
        self.assertEqual(self.db.execute(COUNTS, ("old", "current")).fetchone(), (0, 0, 1))
        self.db.execute("INSERT INTO nexus_capture_removed VALUES('/one')")
        self.db.execute(MERGE, ("empty", "current"))
        self.assertEqual(self.db.execute(REMOVED, ("current", "empty")).fetchone(), (1,))
        self.assertEqual(self.db.execute("SELECT COUNT(*) FROM inventory_entries WHERE inventory_id='empty'").fetchone(), (0,))


if __name__ == "__main__":
    unittest.main()
