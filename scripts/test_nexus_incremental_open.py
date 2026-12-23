"""Focused source/SQL checks for persistent catalogues and preview lookup."""
import re
import sqlite3
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
INDEX = (ROOT / "rounder/src/main/java/com/openlocal/office/core/FgTeraboxSearchIndex.java").read_text()
PANE = (ROOT / "app/src/main/java/com/asterion/nexus/NexusCloudMediaPane.kt").read_text()
PREVIEWS = (ROOT / "rounder/src/main/java/com/openlocal/office/core/FgDerivedPreviewCache.java").read_text()
INVENTORY = (ROOT / "app/src/main/java/com/asterion/nexus/NexusLibraryInventory.kt").read_text()

class IncrementalOpen(unittest.TestCase):
    def test_existing_baseline_migrates_without_new_generation_or_pending_full_scan(self):
        db = sqlite3.connect(":memory:")
        db.execute("CREATE TABLE directory_checks(scope TEXT,path TEXT,checked_at INTEGER,PRIMARY KEY(scope,path))")
        db.execute("INSERT INTO directory_checks VALUES ('owner','/Fate',100000)")
        block = INDEX.split("private static void createIncomingCatalogue(",1)[1].split("private static void createIncrementalTables(",1)[0]
        for sql in re.findall(r'db\.execSQL\("([^"]+)"\);',block):
            db.execute(sql)
        self.assertEqual(db.execute("SELECT scope,path,checked_at,delta_at,delta_watermark FROM directory_checks").fetchone(),
                         ("owner","/Fate",100000,100000,-1))
        self.assertEqual(db.execute("SELECT COUNT(*) FROM incoming_catalogue").fetchone()[0],0)
        # A deferred folder has its own persistent checkpoint and cannot
        # block an unrelated eligible folder.
        db.execute("INSERT INTO incoming_catalogue(scope,generation,path,floor,page,epoch,retry_at) VALUES ('owner',1,'/Fate',40,8,2,500)")
        db.execute("INSERT INTO incoming_catalogue(scope,generation,path,floor,page,epoch,retry_at) VALUES ('owner',1,'/Other',20,3,7,0)")
        db.commit()
        self.assertEqual(db.execute("SELECT path,page FROM incoming_catalogue WHERE scope='owner' ORDER BY retry_at,path LIMIT 1").fetchone(),("/Other",3))
        self.assertEqual(db.execute("SELECT floor,page FROM incoming_catalogue WHERE scope='owner' AND path='/Fate'").fetchone(),(40,8))
        self.assertNotIn("queueRetainedDirectoryRefresh",PANE)
        self.assertIn("replaceIndexed(id,replacement)",PANE)
        self.assertNotIn('client.cachedDirectoryPage(path,1,false)==null',PANE)

    def test_normal_maintenance_does_not_create_a_second_inventory(self):
        body=INVENTORY.split("internal fun maintain(",1)[1].split("fun observeDevice(",1)[0]
        self.assertIn('if(!run.optBoolean("explicitRetainedCatalogues"))continue',body)
        self.assertNotIn('initial.put("maintainRetainedCatalogues",true)',body)
        self.assertLess(body.index('index.prepareArtworkCatalogSlice'), body.index('if(!run.optBoolean("explicitRetainedCatalogues"))continue'))

    def test_cached_preview_uses_exact_key_before_legacy_bucket_scan(self):
        body=PREVIEWS.split("private static Entry find(Context",1)[1].split("private static android.util.AtomicFile usageFile",1)[0]
        self.assertLess(body.index("indexedName("),body.index("directory.listFiles("))
        self.assertIn("verifyEntry(direct,extension)",body)
        self.assertIn('rememberName(context,targetDir,key,".webp",entry)',PREVIEWS)
        self.assertNotIn("onCreate(SQLiteDatabase db){db.delete",PREVIEWS)

if __name__=="__main__": unittest.main()
