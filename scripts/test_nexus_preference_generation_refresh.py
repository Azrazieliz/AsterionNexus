#!/usr/bin/env python3
"""Exercise the actual derivative-only generation refresh SQL and cursor rules."""
from pathlib import Path
import sqlite3
import tempfile
import unittest
import re

ROOT=Path(__file__).resolve().parents[1]
LIBRARY=(ROOT/'app/src/main/java/com/asterion/nexus/NexusLibraryPreferenceProjection.kt').read_text()
CORE=(ROOT/'fusion/src/main/java/com/ailm/android/runtime/StandaloneRuntime.kt').read_text()
CORE_SCHEMA=(ROOT/'fusion/src/main/java/com/ailm/android/runtime/CorePreferenceEvidence.kt').read_text()

def sql(source, prefix):
    found=re.search(r'"('+re.escape(prefix)+r'[^"\n]*)"',source)
    assert found, prefix
    return found[1]

class GenerationRefreshTest(unittest.TestCase):
    def test_derivative_workers_resume_without_retouching_owner_or_other_originals(self):
        with tempfile.TemporaryDirectory() as d:
            name=Path(d)/'state.db'; db=sqlite3.connect(name)
            db.executescript('''CREATE TABLE preference_library_candidates(sha TEXT PRIMARY KEY);
              CREATE TABLE preference_library_cursor(name TEXT PRIMARY KEY,cursor TEXT);
              CREATE TABLE preference_library_dirty(sha TEXT PRIMARY KEY);
              CREATE TABLE core_preference_candidates(image_id INTEGER PRIMARY KEY);
              CREATE TABLE core_preference_recompute(image_id INTEGER PRIMARY KEY);
              CREATE TABLE originals(sha TEXT PRIMARY KEY,owner_rating INTEGER);''')
            db.execute(sql(CORE_SCHEMA,'CREATE TABLE IF NOT EXISTS core_preference_model_refresh'))
            db.executemany('INSERT INTO preference_library_candidates VALUES(?)',[(f'{i:064x}',) for i in range(1,60)])
            db.executemany('INSERT INTO core_preference_candidates VALUES(?)',[(i,) for i in range(1,60)])
            db.executemany('INSERT INTO originals VALUES(?,?)',[(f'{i:064x}',i%101) for i in range(1,101)])
            db.commit()
            def library(generation):
                key='prediction-model:'+generation
                cursor=db.execute(sql(LIBRARY,'SELECT cursor FROM preference_library_cursor WHERE name=?'),(key,)).fetchone()
                after=cursor[0] if cursor else ''
                if after=='DONE':return 0
                rows=db.execute(sql(LIBRARY,'SELECT sha FROM preference_library_candidates WHERE sha>?'),(after,)).fetchall()
                for row in rows:db.execute(sql(LIBRARY,'INSERT OR IGNORE INTO preference_library_dirty(sha)'),row)
                db.execute(sql(LIBRARY,'INSERT OR REPLACE INTO preference_library_cursor(name,cursor)'),(key,rows[-1][0] if rows else 'DONE'))
                db.commit();return len(rows)
            def core(generation):
                state=db.execute(sql(CORE,'SELECT generation,last_image FROM core_preference_model_refresh'),()).fetchone()
                after=state[1] if state and state[0]==generation else 0
                if after<0:return 0
                rows=db.execute(sql(CORE,'SELECT image_id FROM core_preference_candidates WHERE image_id>?'),(after,)).fetchall()
                for row in rows:db.execute(sql(CORE,'INSERT OR IGNORE INTO core_preference_recompute(image_id)'),row)
                db.execute(sql(CORE,'INSERT OR REPLACE INTO core_preference_model_refresh'),(generation,rows[-1][0] if rows else -1))
                db.commit();return len(rows)
            self.assertEqual((24,24),(library('gen1'),core('gen1')))
            db.close();db=sqlite3.connect(name)
            self.assertEqual((24,24),(library('gen1'),core('gen1')))
            self.assertEqual((11,11),(library('gen1'),core('gen1')))
            self.assertEqual((0,0),(library('gen1'),core('gen1')))
            self.assertEqual((0,0),(library('gen1'),core('gen1')))
            self.assertEqual(59,db.execute('SELECT COUNT(*) FROM preference_library_dirty').fetchone()[0])
            self.assertEqual(59,db.execute('SELECT COUNT(*) FROM core_preference_recompute').fetchone()[0])
            self.assertEqual([(f'{i:064x}',i%101) for i in range(1,101)],db.execute('SELECT * FROM originals ORDER BY sha').fetchall())
            db.execute('DELETE FROM preference_library_dirty');db.execute('DELETE FROM core_preference_recompute')
            self.assertEqual((24,24),(library('gen2'),core('gen2')))
            self.assertEqual(24,db.execute('SELECT COUNT(*) FROM preference_library_dirty').fetchone()[0])
            self.assertEqual(24,db.execute('SELECT COUNT(*) FROM core_preference_recompute').fetchone()[0])
            db.close()

if __name__=='__main__':unittest.main()
