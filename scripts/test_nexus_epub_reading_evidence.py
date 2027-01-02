#!/usr/bin/env python3
"""Exercise the exact non-destructive EPUB reading-evidence migration and seed fence."""
import re, sqlite3, unittest
from pathlib import Path
SOURCE=(Path(__file__).resolve().parents[1]/'app/src/main/java/com/asterion/nexus/NexusBookIndex.java').read_text()
MIGRATION=SOURCE.split('private void addEpubReadingEvidence(SQLiteDatabase db){',1)[1].split('private void addWordProjection',1)[0]
SQL=re.findall(r'db\.execSQL\("([^"\n]+)"\)',MIGRATION)
SEED=re.search(r'rawQuery\("(SELECT sha,mime,declared_languages,source_location,title,reading_metadata_sample FROM books[^"\n]+)"',SOURCE).group(1)
class ReadingEvidence(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(':memory:')
        self.db.executescript('''CREATE TABLE books(sha TEXT PRIMARY KEY,mime TEXT,state TEXT,translation_checked INT,chapter_count INT,updated INT,declared_languages TEXT,source_location INT,title TEXT);
        CREATE TABLE chapters(sha TEXT,chapter INT,cjk_ready INT,script_sample TEXT,PRIMARY KEY(sha,chapter));
        INSERT INTO books VALUES('old','application/epub+zip','complete',1,2,1,'[]',10,'Old exact edition'),
        ('body','application/epub+zip','partial',1,1,2,'[]',11,'Body'),
        ('pause','application/epub+zip','paused',1,1,3,'[]',12,'Deliberate pause'),
        ('txt','text/plain','complete',0,1,4,'[]',13,'Plain');
        INSERT INTO chapters VALUES('old',0,1,''),('old',1,1,''),('body',0,1,'あ'),('pause',0,1,''),('txt',0,1,'한');''')
        self.db.executescript(';'.join(SQL)+';')
    def eligible(self):return {r[0] for r in self.db.execute(SEED)}
    def test_existing_index_and_owner_state_preserved(self):
        self.assertEqual(self.db.execute("SELECT title,state,translation_checked FROM books WHERE sha='old'").fetchone(),('Old exact edition','complete',0))
        self.assertEqual(self.db.execute("SELECT state,translation_checked FROM books WHERE sha='pause'").fetchone(),('paused',1))
        self.assertEqual(self.db.execute("SELECT count(*) FROM chapters WHERE script_sample IS NOT NULL").fetchone()[0],5)
        self.assertEqual(self.eligible(),{'txt'})
    def test_empty_positive_witness_distinct_from_uninspected_and_out_of_roster(self):
        self.db.execute("UPDATE chapters SET reading_script_sample='' WHERE sha='old' AND chapter=0")
        self.db.execute("INSERT INTO chapters VALUES('old',2,1,'','漢')")
        self.assertEqual(self.eligible(),{'txt'})
        self.db.execute("UPDATE chapters SET reading_script_sample='あ' WHERE sha='old' AND chapter=1")
        self.assertEqual(self.eligible(),{'txt'})
        self.db.execute("UPDATE books SET reading_metadata_sample='' WHERE sha='old'")
        self.assertEqual(self.eligible(),{'old','txt'})
        self.db.execute("UPDATE chapters SET reading_script_sample='' WHERE sha='body'")
        self.db.execute("UPDATE books SET reading_metadata_sample='あ' WHERE sha='body'")
        self.assertEqual(self.eligible(),{'old','body','txt'})
        self.db.execute("UPDATE chapters SET cjk_ready=0 WHERE sha='body'")
        self.assertEqual(self.eligible(),{'old','txt'})
if __name__=='__main__':unittest.main()
