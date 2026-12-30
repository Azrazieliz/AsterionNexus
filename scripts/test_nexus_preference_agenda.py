#!/usr/bin/env python3
"""Exercise the actual prepared-question keyset and receipt migration SQL."""
import pathlib
import re
import sqlite3
import tempfile
import unittest

ROOT=pathlib.Path(__file__).resolve().parents[1]
MODEL=(ROOT/'app/src/main/java/com/asterion/nexus/NexusPersonalUnderstanding.kt').read_text()
AGENDA=(ROOT/'app/src/main/java/com/asterion/nexus/NexusPreferenceCalibrationAgenda.kt').read_text()
PEER=(ROOT/'app/src/main/java/com/asterion/nexus/NexusPreferencePeer.kt').read_text()

def sql(source, prefix):
    for match in re.finditer(r'"""(.*?)"""|"([^"\n]*)"',source,re.S):
        value=(match[1] or match[2]).strip()
        if value.startswith(prefix):
            return value
    raise AssertionError(prefix)

class PreferenceAgendaTest(unittest.TestCase):
    def test_sibling_changes_and_resume_without_gallery_scan(self):
        with tempfile.TemporaryDirectory() as work:
            path=pathlib.Path(work)/'agenda.db'
            db=sqlite3.connect(path)
            db.execute(sql(MODEL,"CREATE TABLE changed("))
            db.execute(sql(MODEL,"CREATE TABLE knowledge_terms("))
            db.execute(sql(AGENDA,"CREATE TABLE progress("))
            db.execute(sql(AGENDA,"CREATE TABLE prepared("))
            db.execute(sql(AGENDA,"CREATE TABLE turn("))
            db.executemany("INSERT INTO knowledge_terms VALUES (?,?,?,?)",[
                ('literary','term'+str(i),'family:pace',3) for i in range(10)
            ]+[('literary','other','family:style',3),('audio','sound','family:vocal',1)])
            db.executemany("INSERT INTO changed VALUES(?,?,?)",[
                ('literary','family:pace',3),('literary','family:style',3),('audio','family:vocal',1)])
            db.commit()
            fam=sql(MODEL,"SELECT revision,term FROM changed\n                WHERE domain=? AND term LIKE 'family:%'")
            terms=sql(MODEL,"SELECT term FROM knowledge_terms WHERE domain=? AND family=? AND term>?")
            def next_family(revision, family):
                return db.execute(fam,('literary',str(revision),str(revision),family)).fetchone()
            def page(family,after,limit):
                return [r[0] for r in db.execute(terms,('literary',family,after,str(limit+1)))]
            self.assertEqual(next_family(0,''),(3,'family:pace'))
            first=page('family:pace','',4)
            self.assertEqual(first,['term0','term1','term2','term3','term4'])
            db.execute("INSERT INTO progress VALUES(?,?,?,?,?,?,?,?)",('authority','literary','{}',3,'family:pace',first[3],-1,0))
            db.commit();db.close()
            db=sqlite3.connect(path)
            rev,family,after=db.execute("SELECT revision,family,after_term FROM progress").fetchone()
            self.assertEqual(page(family,after,4),['term4','term5','term6','term7','term8'])
            self.assertEqual(page(family,'term7',4),['term8','term9'])
            self.assertEqual(next_family(rev,family),(3,'family:style'))
            # A correction to just one value invalidates all siblings even
            # when their individual knowledge_terms revisions stay old.
            db.execute("UPDATE changed SET revision=7 WHERE domain='literary' AND term='family:pace'")
            self.assertEqual(next_family(3,'family:style'),(7,'family:pace'))
            self.assertEqual(page('family:pace','',4),first)
            db.close()
    def test_corrected_evidence_scope_ties_and_unrated_exclusion(self):
        db=sqlite3.connect(':memory:')
        for prefix in ("CREATE TABLE works(","CREATE TABLE events(","CREATE TABLE comparison_works("):
            db.execute(sql(MODEL,prefix))
        db.executemany("INSERT INTO works VALUES(?,?,?,?,?,?,?)",[
            ('a','books','a','{}','{}',9,1),('b','books','b','{}','{}',9,2),
            ('c','books','c','{}','{}',9,3),('d','books','d','{}','{}',1,1),
            ('other','audio','other','{}','{}',10,1)])
        db.executemany("INSERT INTO events VALUES(?,?,?,?,?,?,?,?,?,?)",[
            ('rating-a',2,1,'rating','a','books','a',35,'{}',1),
            ('rating-b',3,2,'rating','b','books','b',40,'{}',1),
            ('comparison',4,3,'comparison','d','books','d',None,'{}',1),
            ('withdrawn',5,4,'rating','c','books','c',90,'{}',0),
            ('foreign',6,5,'rating','other','audio','other',10,'{}',1)])
        db.executemany("INSERT INTO comparison_works VALUES(?,?)",[('d','comparison'),('a','comparison')])
        query=sql(MODEL,"WITH affected(id) AS (")
        def page(after,edge,limit):
            args=('books',str(after),'books',str(after),'books',str(after),'books','0','10',str(after),str(after),
                  '1' if edge else '0',edge or '',str(limit))
            return [(r[0],r[4]) for r in db.execute(query,args)]
        self.assertEqual(page(5,None,1),[(9,'comparison')])
        self.assertEqual(page(9,'comparison',1),[(9,'rating-a')])
        self.assertEqual(page(9,'rating-a',1),[(9,'rating-b')])
        self.assertEqual(page(9,None,10),[])
    def test_scoped_agenda_migrates_existing_pending_progress(self):
        db=sqlite3.connect(':memory:')
        db.execute("CREATE TABLE progress(authority TEXT NOT NULL,domain TEXT NOT NULL,revision INTEGER NOT NULL,family TEXT NOT NULL,after_term TEXT,PRIMARY KEY(authority,domain))")
        db.execute("CREATE TABLE prepared(authority TEXT NOT NULL,domain TEXT NOT NULL,term TEXT NOT NULL,candidate TEXT NOT NULL,id TEXT NOT NULL,PRIMARY KEY(authority,domain,term))")
        db.execute("CREATE TABLE turn(authority TEXT PRIMARY KEY,domain TEXT NOT NULL)")
        db.execute("INSERT INTO progress VALUES('auth','books',8,'family:pacing','t1')")
        db.execute("INSERT INTO prepared VALUES('auth','books','t1','{}','candidate')")
        db.execute("INSERT INTO turn VALUES('auth','books')")
        for prefix in ("ALTER TABLE progress RENAME TO prior_progress","ALTER TABLE prepared RENAME TO prior_prepared",
                       "CREATE TABLE progress(","CREATE TABLE prepared(","CREATE INDEX agenda_due_scope",
                       "CREATE TABLE scope_frontier(","INSERT INTO progress SELECT","INSERT INTO prepared SELECT",
                       "DROP TABLE prior_progress","DROP TABLE prior_prepared"):
            db.execute(sql(AGENDA,prefix))
        self.assertEqual(db.execute("SELECT authority,domain,scope,revision,family,after_term,complete_dependency FROM progress").fetchone(),
                         ('auth','books','{}',8,'family:pacing','t1',-1))
        self.assertEqual(db.execute("SELECT authority,domain,scope,term,id FROM prepared").fetchone(),
                         ('auth','books','{}','t1','candidate'))
        self.assertEqual(db.execute("SELECT * FROM turn").fetchone(),('auth','books'))
    def test_agenda_keyset_and_receipt_authority(self):
        db=sqlite3.connect(':memory:')
        db.execute(sql(AGENDA,"CREATE TABLE prepared("))
        db.executemany("INSERT INTO prepared VALUES(?,?,?,?,?,?)",[
            ('authority','audio','{}','a','{}','one'),('authority','audio','{}','b','{}','two'),
            ('authority','literary','{}','a','{}','three'),('other','audio','{}','a','{}','private'),
            ('authority','audio','{"context":"evening"}','b','{}','scoped')])
        query=sql(AGENDA,"SELECT domain,scope,term,id FROM prepared")
        self.assertEqual(db.execute(query,('authority','','','','','','2')).fetchall(),[
            ('audio','{"context":"evening"}','b','scoped'),('audio','{}','a','one')])
        self.assertEqual(db.execute(query,('authority','audio','audio','{}','{}','b','2')).fetchall(),[
            ('literary','{}','a','three')])
        # Exact preexisting receipt migration retains old suppression but
        # new authority-scoped receipts may share a candidate without conflict.
        db.execute("CREATE TABLE receipt(candidate TEXT PRIMARY KEY,scope TEXT NOT NULL,disposition TEXT NOT NULL,observed INTEGER NOT NULL)")
        db.execute("INSERT INTO receipt VALUES('candidate','old','dismissed',1)")
        db.execute(sql(PEER,"ALTER TABLE receipt RENAME TO prior_receipt"))
        db.execute(sql(PEER,"CREATE TABLE receipt(candidate TEXT NOT NULL"))
        db.execute(sql(PEER,"INSERT INTO receipt SELECT candidate,scope,disposition,observed FROM prior_receipt"))
        db.execute(sql(PEER,"DROP TABLE prior_receipt"))
        db.execute("INSERT INTO receipt VALUES('candidate','new','presented',2)")
        self.assertEqual(db.execute("SELECT scope,disposition FROM receipt ORDER BY scope").fetchall(),
                         [('new','presented'),('old','dismissed')])

if __name__=='__main__':unittest.main()
