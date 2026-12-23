from pathlib import Path
import tempfile
import unittest
from asterion.store import *
from asterion.migrate import migrate

class Storage(unittest.TestCase):
    def setUp(self):
        d=tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.root=Path(d.name)
        self.p=Package(self.root/"p.astmodel",create=True)
        self.addCleanup(self.p.close)
    def test_revision_and_conflict(self):
        p=self.p
        first=p.commit(expected=None,package_id="State",profile="model",resources={"x":b"a"*(CHUNK+7)})
        p.branch("research",first)
        second=p.commit(expected=first,branch="research",resources={"clone":b"a"*(CHUNK+7)})
        self.assertEqual(p.db.execute("SELECT COUNT(*) FROM blocks").fetchone()[0],2)
        self.assertEqual(b"".join(p.stream("x",first,CHUNK-2,CHUNK+2)),b"aaaa")
        with self.assertRaisesRegex(Fault,"Branch changed"):
            p.commit(expected=first,branch="research")
        p.restore("research",second,first)
        self.assertEqual(p.head("research"),first)
        self.assertEqual(p.head(),first)
        self.assertIn("clone",p.manifest(second)["resources"])
    def test_atomic_failure(self):
        with self.assertRaises(Fault):
            self.p.commit(expected=None,package_id="Invalid",profile="state",resources={"r":b"abc"})
        self.assertIsNone(self.p.head())
        self.assertEqual(self.p.db.execute("SELECT count(*) FROM blocks").fetchone(),(0,))
    def test_corruption(self):
        self.p.commit(expected=None,package_id="K",profile="knowledge",resources={"r":b"right"})
        self.p.db.execute("UPDATE blocks SET payload=x'00'")
        with self.assertRaisesRegex(Fault,"digest"):
            self.p.verify()
    def test_migration(self):
        paths=list(Path("examples/kinetic").glob("*"))
        revs=migrate(paths,self.root)
        with Package(self.root/"MigratedAssets.astk") as p:
            self.assertEqual(p.manifest()["embedded"]["Palette"],revs["Palette"])
            self.assertEqual(p.object("surface",revs["Palette"])["type"],"core:data")
            self.assertEqual(p.verify(),2)
