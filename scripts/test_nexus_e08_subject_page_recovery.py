"""Exercise actual staged subject SQL and its exact final receipt/restart boundaries."""
import re,sqlite3,tempfile,unittest
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
CORE=(ROOT/'fusion/src/main/java/com/ailm/android/runtime/CoreE08InferredImageObservations.kt').read_text()
RUNTIME=(ROOT/'fusion/src/main/java/com/ailm/android/runtime/StandaloneRuntime.kt').read_text()
def sql(prefix):
 return next(s for pair in re.findall(r'"""(.*?)"""|"([^"\n]*?)"',CORE,re.S) for s in pair if s.startswith(prefix))
class SubjectPages(unittest.TestCase):
 def test_partial_restart_and_final_replay(self):
  self.assertIn('CoreE08InferredImageObservations.stageSubjects(this,imageId,sha,checkNotNull(semanticReceipt))',RUNTIME)
  self.assertIn('CoreE08InferredImageObservations.restartSubjectWindow(this,imageId)',RUNTIME)
  self.assertIn('parse(one,source,receipt).forEach(::insert)',CORE)
  with tempfile.TemporaryDirectory() as d:
   path=Path(d)/'db';db=sqlite3.connect(path);db.execute('PRAGMA foreign_keys=ON')
   db.execute('CREATE TABLE images(image_id INTEGER PRIMARY KEY)');db.execute('INSERT INTO images VALUES(1)')
   for name in ['nx_e08_inferred_subject_stage_head','nx_e08_inferred_subject_stage','nexus_e08_inferred_subject_observation','nx_e08_semantic_inference_cursor']:
    db.execute(sql('CREATE TABLE IF NOT EXISTS '+name+'('))
   previous=(1,'s','old-proof',0,'old-group','old','old','old-model','bank','basis',.7,.1,'{}','tax')
   db.execute(sql('INSERT OR REPLACE INTO nexus_e08_inferred_subject_observation VALUES'),previous);db.commit()
   head=(1,'s','bank','basis',1,'query','signed-binding')
   savehead=sql('INSERT OR REPLACE INTO nx_e08_inferred_subject_stage_head VALUES')
   savestage=sql('INSERT OR REPLACE INTO nx_e08_inferred_subject_stage VALUES')
   db.execute(savehead,head);db.execute(savestage,(1,0,'term-a','m1','first'));db.commit()
   db.execute(savestage,(1,1,'term-b','m2','second uncommitted'));db.close()
   db=sqlite3.connect(path)
   self.assertEqual(db.execute('SELECT term FROM nexus_e08_inferred_subject_observation').fetchall(),[('old',)])
   match=sql('SELECT 1 FROM nx_e08_inferred_subject_stage_head WHERE image_id=')
   self.assertEqual(db.execute(match,head).fetchone(),(1,));self.assertIsNone(db.execute(match,head[:-1]+('corrected',)).fetchone())
   self.assertEqual(db.execute(sql('SELECT evidence FROM nx_e08_inferred_subject_stage WHERE'),(1,'m2')).fetchall(),[('first',)])
   # Final receipt may publish the staged earlier window and newest candidate
   # only after the actual source/task binding and revalidation checks.
   db.execute('DELETE FROM nexus_e08_inferred_subject_observation WHERE image_id=?',(1,))
   insert=sql('INSERT OR REPLACE INTO nexus_e08_inferred_subject_observation VALUES')
   for i,term,model in [(0,'term-a','m1'),(1,'term-b','m2')]:db.execute(insert,(1,'s','final-proof',i,'group',term,term,model,'bank','basis',.7,.1,'{}','tax'))
   db.execute('DELETE FROM nx_e08_inferred_subject_stage WHERE image_id=?',(1,));db.execute('DELETE FROM nx_e08_inferred_subject_stage_head WHERE image_id=?',(1,));db.commit()
   self.assertEqual(db.execute('SELECT term FROM nexus_e08_inferred_subject_observation ORDER BY term').fetchall(),[('term-a',),('term-b',)])
   self.assertEqual(db.execute(sql('SELECT 1 FROM nexus_e08_inferred_subject_observation WHERE image_id=? AND source_sha=? AND proof=?'),(1,'s','final-proof')).fetchone(),(1,))
   # Restarting a changed signed correspondence discards only staged data.
   db.execute(savehead,head);db.execute(savestage,(1,0,'term-c','m1','stale'))
   db.execute('DELETE FROM nx_e08_inferred_subject_stage WHERE image_id=?',(1,));db.execute('DELETE FROM nx_e08_inferred_subject_stage_head WHERE image_id=?',(1,));db.execute('DELETE FROM nx_e08_semantic_inference_cursor WHERE image_id=?',(1,));db.commit()
   self.assertEqual(db.execute('SELECT count(*) FROM nexus_e08_inferred_subject_observation').fetchone()[0],2)
   self.assertEqual(db.execute('SELECT count(*) FROM nx_e08_inferred_subject_stage').fetchone()[0],0)
   db.close()
if __name__=='__main__':unittest.main()
