"""Execute the Control writer's actual SQLite statements on disposable host databases."""
import pathlib
import re
import sqlite3
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/com/asterion/nexus"
REGISTRY = (APP / "NexusRegistry.java").read_text()
STORE = (APP / "NexusControlArtifactStore.kt").read_text()
FUSION = ROOT / "fusion/src/main/java/com/ailm/android/runtime"
SCHEMA = STORE.split('const val SCHEMA = """', 1)[1].split('"""', 1)[0]
LOOKUP = STORE.split('const val LOOKUP = """', 1)[1].split('"""', 1)[0]
LEGACY_LOOKUP = LOOKUP
LOOKUP += STORE.split('const val LOCATION_GUARD = "', 1)[1].split('"', 1)[0]
INSERTS = re.findall(r'db.execSQL\("(INSERT INTO [^"]+)"', STORE)
EXPECTED = ("a"*64, "b"*64, "operation-1", "project-1", "K01", "namespace-1", "c"*64, "d"*64)
TAIL = ("nexus-control-project", EXPECTED[1], "origin-1", "K01.asterion", "4096", "application/x-asterion")


class ControlCreateTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = pathlib.Path(directory.name) / "registry.sqlite"
        self.db = sqlite3.connect(self.path)
        self.addCleanup(lambda: self.db.close())
        self.db.execute("PRAGMA foreign_keys=ON")
        for table in ("originals", "locations", "collection_members", "publication_staging"):
            self.db.execute(re.search(r'"(CREATE TABLE (?:IF NOT EXISTS )?' + table + r'\([^"]+)"', REGISTRY).group(1))
        self.db.execute(SCHEMA)
        self.assertEqual(len(INSERTS), 4)

    def commit(self, record=EXPECTED, fail=False):
        sha = record[-1]
        with self.db:
            self.db.execute(INSERTS[0], (sha, 4096, TAIL[-1], 100))
            self.db.execute(INSERTS[1], (sha, *TAIL[:4], 100))
            self.db.execute(INSERTS[2], record)
            self.db.execute(INSERTS[3], (record[3], sha, 100))
            if fail:
                raise FileExistsError("target exists")

    def test_receipt_reopens_exact_record_only(self):
        self.commit()
        self.db.close()
        self.db = sqlite3.connect(self.path)
        self.assertEqual(self.db.execute(LOOKUP, EXPECTED + TAIL).fetchall(), [(1,)])
        for i in range(len(EXPECTED + TAIL)):
            changed = list(EXPECTED + TAIL)
            changed[i] = "different"
            self.assertEqual(self.db.execute(LOOKUP, changed).fetchall(), [])
        self.db.execute("DELETE FROM collection_members")
        self.assertEqual(self.db.execute(LOOKUP, EXPECTED + TAIL).fetchall(), [])

    def test_old_receipt_cannot_borrow_a_readded_alias_with_identical_bytes(self):
        self.commit()
        self.db.execute("INSERT INTO locations(sha256,source_kind,account_key,origin_key,display_name,created_at) VALUES(?,?,?,?,?,?)",
                        (EXPECTED[-1], "device", "", "another-proof", "Same.asterion", 200))
        self.db.execute("UPDATE collection_members SET selected_location=2")
        self.assertEqual(self.db.execute(LOOKUP, EXPECTED + TAIL).fetchall(), [])
        self.db.execute("UPDATE collection_members SET selected_location=1")
        self.assertEqual(self.db.execute(LOOKUP, EXPECTED + TAIL).fetchall(), [(1,)])
        self.db.execute("ALTER TABLE collection_members RENAME TO selected_members")
        self.db.execute("CREATE TABLE collection_members AS SELECT collection_id,sha256,added_at FROM selected_members")
        self.assertEqual(self.db.execute(LEGACY_LOOKUP, EXPECTED + TAIL).fetchall(), [(1,)])

    def test_duplicate_tokens_operations_namespaces_and_bytes_never_rebind(self):
        self.commit()
        for index in (0, 2, 5, 7):
            changed = list(EXPECTED)
            for column in (0, 2, 5, 7):
                if column != index:
                    changed[column] = "different"
            with self.assertRaises(sqlite3.IntegrityError):
                self.commit(changed)
            for table in ("originals", "locations", "control_artifact_receipts", "collection_members"):
                self.assertEqual(self.db.execute("SELECT COUNT(*) FROM " + table).fetchone(), (1,))
        self.assertEqual(self.db.execute(LOOKUP, EXPECTED + TAIL).fetchall(), [(1,)])

    def test_failed_publication_has_no_membership_or_receipt(self):
        with self.assertRaises(FileExistsError):
            self.commit(fail=True)
        for table in ("originals", "locations", "control_artifact_receipts", "collection_members"):
            self.assertEqual(self.db.execute("SELECT COUNT(*) FROM " + table).fetchone(), (0,))

    def test_cannot_adopt_pending_publication(self):
        sha = EXPECTED[-1]
        self.db.execute(INSERTS[0], (sha, 4096, TAIL[-1], 100))
        self.db.execute("INSERT INTO publication_staging VALUES(?)", (sha,))
        self.db.commit()
        with self.assertRaises(sqlite3.IntegrityError):
            self.commit()
        self.assertEqual(self.db.execute("SELECT sha256 FROM publication_staging").fetchall(), [(sha,)])
        self.assertEqual(self.db.execute(LOOKUP, EXPECTED + TAIL).fetchall(), [])

    def test_dedicated_project_definition_never_replaces_foreign_collection(self):
        template = (FUSION / "FusionDatabaseSchema.kt").read_text()
        sql = re.search(r'(CREATE TABLE \$\{ifNotExistsSql\}\$TABLE_COLLECTIONS \(.*?)"""', template, re.S).group(1)
        self.db.execute(sql.replace("${ifNotExistsSql}", "").replace("$TABLE_COLLECTIONS", "fusion_collections"))
        body = (FUSION / "FusionSmartCollections.kt").read_text().split("fun <T> controlProject(", 1)[1]
        stmt = "".join(re.findall(r'"([^"]+)"', body.split('db.execSQL(', 1)[1].split('arrayOf(', 1)[0]))
        self.db.execute(stmt, ("id", "other", "untouched", 10, 10, "id"))
        self.db.execute(stmt, ("id", "Control", "new", 20, 20, "id"))
        self.assertEqual(self.db.execute("SELECT collection_name,metadata_json FROM fusion_collections").fetchall(),
                         [("other", "untouched")])


if __name__ == "__main__":
    unittest.main()
