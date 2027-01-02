"""Actual production exposure-table SQL, durable rejected-fit custody, indexed lookup."""
import re
import sqlite3
import tempfile
import unittest
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
EXPOSURE=(ROOT/'app/src/main/java/com/asterion/nexus/NexusE08HeldExposure.kt').read_text()
SEMANTIC=(ROOT/'app/src/main/java/com/asterion/nexus/NexusE08OrdinarySemantic.kt').read_text()
def block(source,prefix):
    return next(v for v in re.findall(r'"""(.*?)"""',source,re.S) if v.startswith(prefix))
def sql(source,prefix):
    return next(v for v in re.findall(r'"([^"\n]*?)"',source) if v.startswith(prefix))
class ExposureRecovery(unittest.TestCase):
    def open(self,path):
        return sqlite3.connect(path)
    def initialize(self,db):
        for table in ('nx_e08_semantic_exposed_key','nx_e08_semantic_exposed_fingerprint','nx_e08_semantic_exposure_seed'):
            db.execute(block(EXPOSURE,'CREATE TABLE IF NOT EXISTS '+table+'('))
        db.execute(block(SEMANTIC,'CREATE TABLE IF NOT EXISTS nx_e08_semantic_candidate('))
        db.execute(block(SEMANTIC,'CREATE TABLE IF NOT EXISTS nx_e08_semantic_retained_mode('))
        for index in ('nx_e08_semantic_candidate_exposure','nx_e08_semantic_retained_exposure'):
            db.execute(sql(EXPOSURE,'CREATE INDEX IF NOT EXISTS '+index))
        db.commit()
    def test_completed_rejected_exposure_survives_candidate_overwrite_and_new_basis(self):
        with tempfile.TemporaryDirectory() as root:
            path=Path(root)/'e.db';db=self.open(path);self.initialize(db)
            remember=sql(EXPOSURE,'INSERT OR IGNORE INTO nx_e08_semantic_exposed_key')
            candidate=sql(SEMANTIC,'INSERT OR REPLACE INTO nx_e08_semantic_candidate')
            db.execute(remember,('scope','concept','source-family-a'))
            db.execute(candidate,('scope','basis-a','concept',1,'rejected-first-fit'))
            db.commit()
            db.execute(remember,('scope','concept','source-family-b'))
            db.execute(candidate,('scope','basis-a','concept',2,'rejected-second-fit'))
            db.close() # death before commit, neither result nor exposure published
            db=self.open(path)
            self.assertEqual(db.execute('SELECT key FROM nx_e08_semantic_exposed_key').fetchall(),[('source-family-a',)])
            self.assertEqual(db.execute('SELECT diagnostics FROM nx_e08_semantic_candidate').fetchall(),[('rejected-first-fit',)])
            db.execute(remember,('scope','concept','source-family-b'))
            db.execute(candidate,('scope','basis-a','concept',2,'rejected-second-fit'))
            db.execute(candidate,('scope','basis-b','concept',3,'new-encoder-candidate'))
            db.commit();db.close()
            db=self.open(path)
            self.assertEqual(db.execute('SELECT key FROM nx_e08_semantic_exposed_key ORDER BY key').fetchall(),
                             [('source-family-a',),('source-family-b',)])
            self.assertIsNone(db.execute('SELECT 1 FROM nx_e08_semantic_exposed_key WHERE scope=? AND concept=? AND key=?',
                                         ('scope','other-concept','source-family-a')).fetchone())
            db.close()
    def test_fingerprint_ledger_uses_index_not_prior_population_scan(self):
        with sqlite3.connect(':memory:') as db:
            self.initialize(db)
            insert=sql(EXPOSURE,'INSERT OR IGNORE INTO nx_e08_semantic_exposed_fingerprint')
            db.executemany(insert,(('scope','concept',f'32:{i%5}:bucket-{i}',f'{i:032x}') for i in range(50_000)))
            query=sql(EXPOSURE,'SELECT hash FROM nx_e08_semantic_exposed_fingerprint WHERE scope=? AND concept=? AND band IN (')+'?)'
            args=('scope','concept','32:0:bucket-20000')
            plan=str(db.execute('EXPLAIN QUERY PLAN '+query,args).fetchall()).upper()
            self.assertIn('SEARCH NX_E08_SEMANTIC_EXPOSED_FINGERPRINT USING PRIMARY KEY',plan)
            self.assertEqual(db.execute(query,args).fetchall(),[(f'{20000:032x}',)])
if __name__=='__main__':unittest.main()
