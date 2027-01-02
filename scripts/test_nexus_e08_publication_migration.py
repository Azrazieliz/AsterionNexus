"""Exact compact custody keyset/queue statements, restart and quiet prefix."""
import json,re,sqlite3,tempfile,unittest
from pathlib import Path
src=(Path(__file__).resolve().parents[1]/'app/src/main/java/com/asterion/nexus/NexusE08OrdinarySemantic.kt').read_text()
def sql(prefix):
 return next(s for s in re.findall(r'"""(.*?)"""|"([^"\n]*?)"',src,re.S) for s in s if s.startswith(prefix))
class CustodyMigration(unittest.TestCase):
 def test_quiet_prefix_and_reopen(self):
  self.assertIn('return fitOne()||publicationMigrationAdvanced',src)
  with tempfile.TemporaryDirectory() as d:
   path=Path(d)/'db';db=sqlite3.connect(path)
   for name in ['source','pending','publication_migration']:db.execute(sql('CREATE TABLE IF NOT EXISTS nx_e08_semantic_'+name+'('))
   db.execute(sql('INSERT OR IGNORE INTO nx_e08_semantic_publication_migration(scope,basis)'),('s','b'))
   for image in range(1,140):
    ev={'support':[{'publication':'a'}],'artistGroup':'known'}
    if image in (90,139):ev={'support':[{'publication':'a'},{'publication':'z'}]}
    db.execute('INSERT INTO nx_e08_semantic_source VALUES(?,?,?,?,?,?,?)',('s','b',image,'{}','digest',json.dumps(ev),'study'))
   db.commit()
   def advance(db):
    at=db.execute(sql('SELECT after_image FROM nx_e08_semantic_publication_migration'),('s','b')).fetchone()[0]
    if at<0:return False
    rows=db.execute(sql('SELECT image,evidence FROM nx_e08_semantic_source'),('s','b',at)).fetchall()
    for image,raw in rows:
     ev=json.loads(raw);support=ev.get('support',[])
     if 'publicationGroups' not in ev and support and (len(support)>1 or 'artistGroup' not in ev):
      db.execute(sql('INSERT OR IGNORE INTO nx_e08_semantic_pending(scope,basis,image)'),('s','b',image))
    db.execute(sql('UPDATE nx_e08_semantic_publication_migration SET after_image'),(rows[-1][0] if rows else -1,'s','b'));db.commit();return bool(rows)
   self.assertTrue(advance(db));self.assertEqual(db.execute('SELECT count(*) FROM nx_e08_semantic_pending').fetchone()[0],0)
   db.close();db=sqlite3.connect(path)
   self.assertTrue(advance(db));self.assertTrue(advance(db));self.assertFalse(advance(db));self.assertFalse(advance(db))
   self.assertEqual(db.execute('SELECT image FROM nx_e08_semantic_pending ORDER BY image').fetchall(),[(90,),(139,)])
   self.assertEqual(db.execute('SELECT count(*) FROM nx_e08_semantic_source').fetchone()[0],139)
   db.close()
if __name__=='__main__':unittest.main()
