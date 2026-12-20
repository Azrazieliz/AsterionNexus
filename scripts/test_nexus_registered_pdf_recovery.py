"""SQLite host fixture for exact legacy registered PDF card recovery."""
from pathlib import Path
import re
import sqlite3
import unittest

PACKAGE = Path(__file__).resolve().parents[1] / "app/src/main/java/com/azrael/pixivdumpsync"
SRC = (PACKAGE / "SourceIndex.kt").read_text(encoding="utf-8")
DOWNLOADER = (PACKAGE / "AuthenticatedItemDownloader.kt").read_text(encoding="utf-8")

def source_sql(body):
    return "".join(re.findall(r'"([^"]+)"',body))

SCHEMA = re.findall(r'db\.execSQL\("""(CREATE TABLE (?:sources|entries)\(.*?)"""\)',SRC,re.S)
UPDATE = SRC.split("if(SourceIndexParser.selectablePublisherPdf(item)){",1)[1].split("arrayOf(item.url,item.source,item.area,",1)[0].split('},"url=',1)[1]
UPDATE_WHERE = source_sql('"url='+UPDATE)
VERIFY = SRC.split("internal fun retainedPublisherPdf",1)[1].split("arrayOf(item.url,item.source,item.area,",1)[0].split("rawQuery(",1)[1]
VERIFY_SQL = source_sql(VERIFY)

class RegisteredPdfRecovery(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        for sql in SCHEMA: self.db.execute(sql)
        self.source = "https://publisher.example.org/series"
        self.other = "https://publisher.example.org/sibling"
        self.address = "https://publisher.example.org/Volume%20One.PDF?edition=2&edition=1"
        for src in (self.source,self.other):
            self.db.execute("INSERT INTO sources(url,name,area,history_epoch,cursor) VALUES (?,'Registered','BOOKS',7,'page-3')",(src,))
        self.db.execute("""
            INSERT INTO entries (url,source,title,preview,area,kind,discovered_at,detail_attempts,detail_retry_after,detail_error)
            VALUES (?,?,'Full edition','preview','BOOKS','books',605,2,9800,'Expected HTML')
        """, (self.address,self.source))

    def repair(self,scope=None):
        return self.db.execute(
            "UPDATE entries SET kind='pdf',detail_checked=1,detail_attempts=0,detail_retry_after=0,detail_error=NULL WHERE "+UPDATE_WHERE,
            (self.address,scope or self.source,"BOOKS","books"),
        ).rowcount

    def current(self,stamp,scope=None):
        return self.db.execute(VERIFY_SQL,(self.address,scope or self.source,"BOOKS",stamp)).fetchone() is not None

    def test_explicit_control_refresh_recovers_the_same_old_card(self):
        self.assertIn("it.retainedPublisherPdf(item)", DOWNLOADER)
        self.assertFalse(self.current(605))
        self.assertEqual(self.repair(self.other),0)
        self.assertEqual(self.repair(),1)
        self.assertEqual(self.repair(),0)
        self.assertTrue(self.current(605))
        self.assertFalse(self.current(607))
        self.assertFalse(self.current(605,self.other))
        self.assertEqual(self.db.execute(
            "SELECT kind,queued,detail_checked,detail_attempts,detail_retry_after,detail_error,source,discovered_at,preview FROM entries"
        ).fetchone(),("pdf",0,1,0,0,None,self.source,605,"preview"))
        self.assertEqual(self.db.execute("SELECT history_epoch,cursor FROM sources WHERE url=?",(self.source,)).fetchone(),(7,"page-3"))
        self.db.execute("UPDATE sources SET adapter='adaptive' WHERE url=?",(self.source,))
        self.assertFalse(self.current(605))

    def test_refresh_never_rebinds_queued_or_claimed_or_opaque_rows(self):
        for blocked in ("queued=1","dispatch_claim='prior'","publisher_file='Exact.epub'","source='"+self.other+"'"):
            self.db.execute("UPDATE entries SET queued=0,dispatch_claim=NULL,publisher_file=NULL,source=?",(self.source,))
            self.db.execute("UPDATE entries SET "+blocked)
            before=self.db.execute("SELECT * FROM entries").fetchall()
            self.assertEqual(self.repair(),0)
            self.assertEqual(self.db.execute("SELECT * FROM entries").fetchall(),before)

if __name__=="__main__":
    unittest.main()
