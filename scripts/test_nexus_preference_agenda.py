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
            db.execute("INSERT INTO progress VALUES(?,?,?,?,?)",('authority','literary',3,'family:pace',first[3]))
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
    def test_agenda_keyset_and_receipt_authority(self):
        db=sqlite3.connect(':memory:')
        db.execute(sql(AGENDA,"CREATE TABLE prepared("))
        db.executemany("INSERT INTO prepared VALUES(?,?,?,?,?)",[
            ('authority','audio','a','{}','one'),('authority','audio','b','{}','two'),
            ('authority','literary','a','{}','three'),('other','audio','a','{}','private')])
        query=sql(AGENDA,"SELECT domain,term,id FROM prepared")
        self.assertEqual(db.execute(query,('authority','','','','2')).fetchall(),[
            ('audio','a','one'),('audio','b','two')])
        self.assertEqual(db.execute(query,('authority','audio','audio','b','2')).fetchall(),[
            ('literary','a','three')])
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
