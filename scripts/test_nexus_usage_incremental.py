#!/usr/bin/env python3
"""Exercise the actual usage queue SQL, not owner judgments or media."""
from pathlib import Path
import re, sqlite3, unittest
ROOT=Path(__file__).resolve().parents[1]
SRC=(ROOT/'app/src/main/java/com/asterion/nexus/NexusUsageEvidence.kt').read_text()
def sql(prefix):
    for match in re.finditer(r'"""(.*?)"""|"([^"\n]*)"',SRC,re.S):
        value=(match[1] or match[2]).strip()
        if value.startswith(prefix): return value
    raise AssertionError(prefix)
class UsageIncremental(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(':memory:')
        for prefix in ('CREATE TABLE source(','CREATE TABLE visit(','CREATE TABLE frontier(','CREATE TABLE IF NOT EXISTS candidate(','CREATE TABLE IF NOT EXISTS prepare_dirty(','CREATE INDEX IF NOT EXISTS prepare_dirty_due'):
            self.db.execute(sql(prefix))
    def mark(self,sha,token,when):
        self.db.execute(sql('INSERT OR REPLACE INTO prepare_dirty VALUES'),(sha,token,when))
    def seed(self):
        after=''
        while True:
            rows=self.db.execute(sql('SELECT sha FROM ('),(after,after)).fetchall()
            for (sha,) in rows:self.db.execute(sql('INSERT OR IGNORE INTO prepare_dirty VALUES'),(sha,'seed-'+sha))
            if len(rows)<96:break
            after=rows[-1][0]
        self.db.execute(sql("INSERT OR REPLACE INTO frontier VALUES('prepare-seed'"),('DONE',))
    def claim(self):
        return self.db.execute(sql('SELECT sha,token FROM prepare_dirty WHERE due<=?'),('1000',)).fetchall()
    def finish(self,sha,token):
        # The actual token fence protects the candidate write/ack transaction.
        current=self.db.execute(sql('SELECT 1 FROM prepare_dirty WHERE sha=? AND token=?'),(sha,token)).fetchone()
        if current:
            self.db.execute(sql('INSERT OR REPLACE INTO candidate VALUES'),(sha,'books',3,2,100))
            self.db.execute('DELETE FROM prepare_dirty WHERE sha=? AND token=?',(sha,token))
        return current is not None
    def test_one_new_interaction_does_not_rewalk_prepared_history(self):
        shas=[f'{i:064x}' for i in range(400)]
        for sha in shas:
            self.db.execute('INSERT INTO source VALUES(?,?,NULL,0,0,0,NULL,NULL)',('sha:'+sha,sha))
        self.seed()
        while self.claim():
            for sha,token in self.claim(): self.assertTrue(self.finish(sha,token))
        self.assertEqual(self.db.execute('SELECT COUNT(*) FROM candidate').fetchone()[0],400)
        self.assertEqual(self.db.execute("SELECT after_key FROM frontier WHERE slot='prepare-seed'").fetchone()[0],'DONE')
        target=shas[200]
        self.mark(target,'new-visit',100)
        self.assertEqual(self.claim(),[(target,'new-visit')])
        self.assertTrue(self.finish(target,'new-visit'));self.assertEqual(self.claim(),[])
    def test_concurrent_revision_cannot_be_acknowledged_and_due_is_preserved(self):
        sha='a'*64
        self.mark(sha,'old',1)
        self.assertEqual(self.claim(),[(sha,'old')])
        self.mark(sha,'corrected',2)
        self.assertFalse(self.finish(sha,'old'))
        self.assertEqual(self.claim(),[(sha,'corrected')])
        self.db.execute(sql('UPDATE prepare_dirty SET due=?'),(2000,sha,'old'))
        self.assertEqual(self.claim(),[(sha,'corrected')])
        self.db.execute(sql('UPDATE prepare_dirty SET due=?'),(2000,sha,'corrected'))
        self.assertEqual(self.claim(),[])
        self.mark(sha,'new-authority',3)
        self.assertEqual(self.claim(),[(sha,'new-authority')])
if __name__=='__main__':unittest.main()
