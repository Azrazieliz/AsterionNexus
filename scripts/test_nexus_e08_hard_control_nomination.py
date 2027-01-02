"""Execute exact retained E08 locality selection/custody SQL on disposable SQLite.
No external source, original retrieval, prediction label, or acquisition rule.
"""
from pathlib import Path
import re
import sqlite3
import tempfile
import unittest

ROOT=Path(__file__).resolve().parents[1]
APP=(ROOT/'app/src/main/java/com/asterion/nexus/NexusE08OrdinarySemantic.kt').read_text()
RAW=(ROOT/'app/src/main/java/com/asterion/nexus/NexusRawOrdinaryE08Motifs.kt').read_text()

def block(source,prefix):
    return next(sql for sql in re.findall(r'"""(.*?)"""',source,re.S) if sql.startswith(prefix))

BUCKET=block(APP,'SELECT image FROM nx_e08_raw_motif_source_band')
ELIGIBLE=block(APP,'SELECT 1 FROM nx_e08_semantic_source s')
MEMBERS=block(APP,'SELECT m.image,m.digest,m.bytes,EXISTS')

class HardControl(unittest.TestCase):
    def initialize(self,db):
        for table in ('nx_e08_semantic_source(', 'nx_e08_semantic_topic(', 'nx_e08_semantic_cohort_member(',
                      'nx_e08_semantic_cohort_lane(', 'nx_e08_semantic_hard_seed('):
            db.execute(block(APP,'CREATE TABLE IF NOT EXISTS '+table))
        db.execute(block(RAW,'CREATE TABLE IF NOT EXISTS nx_e08_raw_motif_source_band('))
        db.execute('CREATE INDEX nx_e08_semantic_topic_image ON nx_e08_semantic_topic(scope,basis,image,concept)')
        db.execute('CREATE INDEX nx_e08_semantic_hard_member ON nx_e08_semantic_hard_seed(scope,basis,concept,member)')
        db.execute('CREATE INDEX nx_e08_raw_motif_source_image ON nx_e08_raw_motif_source_band(scope,basis,image)')
        # Large unrelated locality index; no unbounded bucket scan or
        # catalogue-wide sorting is needed to retrieve the next 16 pins.
        db.executemany('INSERT INTO nx_e08_raw_motif_source_band VALUES(?,?,?,?,?,?)',
                       (('scope','basis','study',i%8,i%251,i+10000) for i in range(250000)))
        # IDs: target-positive, raw held but semantic study, held despite
        # raw study, unlabelled metadata, unrelated but tagged study.
        for image,raw,semantic,topics in [
            (1,'study','study',['target']), (2,'held','study',['other']),
            (3,'study','held',['other']), (4,'study','study',[]),
            (5,'study','study',['unrelated']), (6,'study','study',['target','other'])]:
            db.execute('INSERT INTO nx_e08_raw_motif_source_band VALUES(?,?,?,?,?,?)',('scope','basis',raw,3,200,image))
            db.execute('INSERT INTO nx_e08_semantic_source VALUES(?,?,?,?,?,?,?)',('scope','basis',image,'{}',str(image),'{}',semantic))
            db.executemany('INSERT INTO nx_e08_semantic_topic VALUES(?,?,?,?)',(('scope','basis',topic,image) for topic in topics))
        db.commit()
    def test_bounded_index_pages_and_live_publisher_scope(self):
        with tempfile.TemporaryDirectory() as f:
            path=Path(f)/'test.sqlite'
            db=sqlite3.connect(path);self.initialize(db)
            primary=('scope','basis','study',3,200,0,2)
            self.assertEqual(db.execute(BUCKET,primary).fetchall(),[(1,),(3,)])
            query=' '.join(row[-1] for row in db.execute('EXPLAIN QUERY PLAN '+BUCKET,primary))
            self.assertIn('SEARCH nx_e08_raw_motif_source_band USING PRIMARY KEY',query)
            self.assertNotIn('TEMP B-TREE',query)
            db.close();db=sqlite3.connect(path)
            self.assertEqual(db.execute(BUCKET,('scope','basis','study',3,200,3,2)).fetchall(),[(4,),(5,)])
            eligible=lambda i:bool(db.execute(ELIGIBLE,('scope','basis',i,'target')).fetchone())
            self.assertEqual([i for i in range(1,7) if eligible(i)],[2,5])
            # Raw locality partition is not actual semantic artist-aware
            # partition: the latter alone controls study eligibility.
            self.assertEqual(db.execute(BUCKET,('scope','basis','held',3,200,0,16)).fetchall(),[(2,)])
            db.close()
    def test_companion_reopen_and_rollback_do_not_advance_four_lane_positions(self):
        with tempfile.TemporaryDirectory() as f:
            path=Path(f)/'test.sqlite';db=sqlite3.connect(path);self.initialize(db)
            for lane in range(4):db.execute('INSERT INTO nx_e08_semantic_cohort_lane VALUES(?,?,?,?,?,?)',('scope','basis','target',lane,17+lane,0))
            db.execute('INSERT INTO nx_e08_semantic_cohort_member VALUES(?,?,?,?,?,?)',('scope','basis','target',1,'a',2048))
            db.execute('INSERT INTO nx_e08_semantic_hard_seed(scope,basis,concept,seed) VALUES(?,?,?,?)',('scope','basis','target',1))
            db.commit()
            db.execute('INSERT INTO nx_e08_semantic_cohort_member VALUES(?,?,?,?,?,?)',('scope','basis','target',5,'z',2048))
            db.execute('UPDATE nx_e08_semantic_hard_seed SET member=5,finished=1 WHERE scope=? AND basis=? AND concept=? AND seed=?',('scope','basis','target',1))
            db.rollback()
            self.assertEqual(db.execute(MEMBERS,('scope','basis','target')).fetchall(),[(1,'a',2048,0)])
            db.execute('INSERT INTO nx_e08_semantic_cohort_member VALUES(?,?,?,?,?,?)',('scope','basis','target',5,'z',2048))
            db.execute('UPDATE nx_e08_semantic_hard_seed SET member=5,finished=1 WHERE scope=? AND basis=? AND concept=? AND seed=?',('scope','basis','target',1))
            db.commit();db.close();db=sqlite3.connect(path)
            self.assertEqual(db.execute(MEMBERS,('scope','basis','target')).fetchall(),[(1,'a',2048,0),(5,'z',2048,1)])
            self.assertEqual(db.execute('SELECT after_image FROM nx_e08_semantic_cohort_lane ORDER BY lane').fetchall(),[(17,),(18,),(19,),(20,)])
            # A normal later encounter can absorb the one hard member
            # without a duplicate row or independent additional vote.
            db.execute('UPDATE nx_e08_semantic_hard_seed SET member=0 WHERE member=5');db.commit()
            self.assertEqual(db.execute(MEMBERS,('scope','basis','target')).fetchall(),[(1,'a',2048,0),(5,'z',2048,0)])
            db.close()

if __name__=='__main__':unittest.main()
