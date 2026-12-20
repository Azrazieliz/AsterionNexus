"""Exercise production provenance SQL for acquisition-owned Downloaded recovery."""
from pathlib import Path
import re
import sqlite3
import unittest

APP = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
REGISTRY = (APP / "NexusRegistry.java").read_text()
POLICY = (APP / "NexusDownloadBoardPolicy.kt").read_text()
OPENER = (APP / "NexusPublicationSelection.kt").read_text()

class OriginalReceiptHandoff(unittest.TestCase):
    def test_exact_acquisition_location_not_same_name_hash_or_foreign_account(self):
        method=REGISTRY.split("Set<Long> publicationDownloadLocations(",1)[1]
        queries=re.findall(r'"([^"]*)"',method.split("args.toArray",1)[0])
        base="".join(q for q in queries if q.startswith((
            "SELECT l.id", "AND l.source_kind", "WHERE l.sha256")))
        self.assertIn("r.account_scope=?",base)
        db=sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        db.executescript("""CREATE TABLE locations(id,sha256,display_name,source_kind,account_key,origin_key);
            CREATE TABLE gallery_routes(origin_key,account_scope,category,destination);""")
        db.executemany("INSERT INTO locations VALUES(?,?,?,?,?,?)",[
            (1,"same","image.webp","downloader/images","upload-A","original"),
            (2,"same","image.webp","downloader/images","upload-B","foreign"),
            (3,"same","image.webp","downloader/images","upload-A","other-folder"),
            (4,"same","image.webp","downloader/images","upload-A","no-route"),
            (5,"same","image.webp","downloader/phone-upload","upload-A","manual"),
            (6,"same","image.webp","downloader/videos","upload-A","wrong-kind"),
            (7,"same","image-2.webp","downloader/images","upload-A","original"),
            (8,"diff","image.webp","downloader/images","upload-A","original"),
        ])
        db.executemany("INSERT INTO gallery_routes VALUES(?,?,?,?)",[
            ("original","upload-A","images","/Images"),
            ("foreign","upload-B","images","/Images"),
            ("other-folder","upload-A","images","/Other"),
            ("manual","upload-A","phone-upload","/Images"),
            ("wrong-kind","upload-A","images","/Images"),
        ])
        args=("same","images","upload-A","image.webp","/Images")
        self.assertEqual(db.execute(base,args).fetchall(),[(1,)])
        edition=next(q for q in queries if "AND l.id=?" in q)
        self.assertEqual(db.execute(base+edition,args+(1,)).fetchall(),[(1,)])
        self.assertEqual(db.execute(base+edition,args+(2,)).fetchall(),[])
        proof=OPENER.split("internal fun acquisitionLocations(",1)[1].split("internal fun resolve(",1)[0]
        self.assertLess(proof.index("registry.hasVerifiedCloudLocation"),proof.index("registry.publicationDownloadLocations"))
        self.assertIn('row.state!="VERIFIED"||!row.receiptValid',proof)
        self.assertIn('category=="phone-upload"',proof)
        self.assertIn('row.acquisitionPublication&&receipt!=null',POLICY)
        self.assertIn('"Downloaded").add(item)',POLICY)
        
if __name__=="__main__":
    unittest.main()
