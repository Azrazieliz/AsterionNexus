#!/usr/bin/env python3
"""Exercise production Character dependency triggers on SQLite, without gallery media."""
import pathlib, re, sqlite3, unittest

ROOT=pathlib.Path(__file__).resolve().parents[1]
PATH=ROOT/'fusion/src/main/java/com/ailm/android/runtime/NexusCharacterNeeds.kt'
if not PATH.exists(): PATH=pathlib.Path(__file__).resolve().parent/'NexusCharacterNeeds.kt'
SOURCE=PATH.read_text()
SECTION=SOURCE.split('private fun ensureAlternativeDependencies()',1)[1].split('/** Actual recognition',1)[0]
FAMILY=re.search(r'val family="([^"\n]+)"',SECTION)[1]
INCOMING=re.search(r'val incoming="([^"\n]+)"',SECTION)[1]
AFFECTED=re.search(r'val affected="([^"\n]+)"',SECTION)[1].replace('$family',FAMILY).replace('$incoming',INCOMING)
CHANGED=re.search(r'val changed=if\(event=="INSERT"\)"" else "([^"\n]+)"',SECTION)[1]
TEMPLATE=re.search(r'db.execSQL\("""(CREATE TRIGGER IF NOT EXISTS nx_chr_control_\$event.*?)"""\)',SECTION,re.S)[1]

class CharacterControlWake(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(':memory:')
        self.db.executescript('''
        CREATE TABLE fusion_native_series_membership(image_id INTEGER PRIMARY KEY, series_code TEXT, character_id TEXT, source_sha TEXT, proof TEXT, owner_confirmed INTEGER);
        CREATE TABLE nexus_character_knowledge_task(series TEXT,character TEXT, state TEXT,next_attempt INTEGER,namespace TEXT,PRIMARY KEY(series,character));
        CREATE TABLE nexus_character_need(sequence INTEGER PRIMARY KEY AUTOINCREMENT,series TEXT,character TEXT,UNIQUE(series,character));
        INSERT INTO nexus_character_knowledge_task VALUES('SE1','CH1','waiting-alternative-evidence',500,'a'),('SE1','CH2','study-searching',500,'b'),('SE1','CH3-1','waiting-alternative-evidence',500,'c'),('SE2','CH1','waiting-alternative-evidence',500,'d'),('SE1','CH4','existing',500,'e');
        INSERT INTO nexus_character_need(series,character) VALUES('SE1','CH2');
        ''')
        for event in ('INSERT','UPDATE'):
            self.db.executescript(TEMPLATE.replace('$event',event).replace('$changed','' if event=='INSERT' else CHANGED).replace('$affected',AFFECTED))
    def tearDown(self): self.db.close()
    def pending(self):return self.db.execute('SELECT series,character FROM nexus_character_need ORDER BY series,character').fetchall()
    def test_confirmed_different_family_wakes_stalled_studies(self):
        self.db.execute("INSERT INTO fusion_native_series_membership VALUES(1,'SE1','CH3','sha','proof',1)")
        self.assertEqual(self.pending(),[('SE1','CH1'),('SE1','CH2')]); self.assertEqual(self.db.execute("SELECT next_attempt FROM nexus_character_knowledge_task WHERE character='CH1' AND series='SE1'").fetchone()[0],0)
        self.assertGreater(self.db.execute("SELECT sequence FROM nexus_character_need WHERE character='CH2'").fetchone()[0],1)
    def test_unconfirmed_is_not_evidence(self):
        self.db.execute("INSERT INTO fusion_native_series_membership VALUES(1,'SE1','CH3','sha','proof',0)")
        self.assertEqual(self.pending(),[('SE1','CH2')])
    def test_actual_confirmation_update_wakes(self):
        self.db.execute("INSERT INTO fusion_native_series_membership VALUES(1,'SE1','CH3','sha','proof',0)")
        self.db.execute("UPDATE fusion_native_series_membership SET owner_confirmed=1")
        self.assertEqual(self.pending(),[('SE1','CH1'),('SE1','CH2')])
    def test_noop_update_does_not_wake_again(self):
        self.db.execute("INSERT INTO fusion_native_series_membership VALUES(1,'SE1','CH3','sha','proof',1)")
        prior=self.db.execute('SELECT sequence FROM nexus_character_need ORDER BY sequence').fetchall()
        self.db.execute('UPDATE fusion_native_series_membership SET proof=proof')
        self.assertEqual(self.db.execute('SELECT sequence FROM nexus_character_need ORDER BY sequence').fetchall(),prior)
    def test_outer_insert_replace_does_not_lose_trigger_rows(self):
        self.db.execute("INSERT OR REPLACE INTO fusion_native_series_membership VALUES(1,'SE1','CH3','sha','proof',1)")
        self.db.execute("INSERT OR REPLACE INTO fusion_native_series_membership VALUES(1,'SE1','CH3','sha2','proof2',1)")
        self.assertEqual(self.pending(),[('SE1','CH1'),('SE1','CH2')])

if __name__=='__main__': unittest.main()
