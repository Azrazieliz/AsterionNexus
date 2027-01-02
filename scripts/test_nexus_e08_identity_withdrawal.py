"""Execute exact owner identity withdrawal SQL. No media or inferred labels."""
import re,sqlite3,unittest
from pathlib import Path
S=(Path(__file__).resolve().parents[1]/'fusion/src/main/java/com/ailm/android/runtime/CoreOwnerArtworkEvidence.kt').read_text()
R=(Path(__file__).resolve().parents[1]/'fusion/src/main/java/com/ailm/android/runtime/StandaloneRuntime.kt').read_text()
def blocks(prefix):return [v for v in re.findall(r'"""(.*?)"""',S,re.S) if v.lstrip().startswith(prefix)]
def block(prefix):return blocks(prefix)[0]
class IdentityWithdrawal(unittest.TestCase):
 def setup(self):
  db=sqlite3.connect(':memory:')
  for name in ['fusion_e08_concept_review','fusion_e08_region_teaching','fusion_e08_identity_withdrawn']:db.execute(block('CREATE TABLE IF NOT EXISTS '+name))
  for src,group,term,positive in [('src','group','CH1',1),('src','group','CH2',0),('src','peer','CH3',1),('other','group','CH4',1),('src','group','HC1',1),('src','group','CH7x',1)]:
   db.execute('INSERT INTO fusion_e08_region_teaching VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)',('ed',1,src,group,'subject',term,'[0.1,0.2]',positive,'feature-proof','owner-correction','{"support":"exact"}','null','old-label-proof'))
  for term,positive,scope in [('CH5',1,'subject'),('CH6',0,'subject'),('BG1',1,'image')]:db.execute('INSERT INTO fusion_e08_concept_review VALUES(?,?,?,?,?,?,?,?,?,?)',('ed',1,'src',scope,term,'[0.2,0.3]',positive,'legacy-feature','null','legacy-label'))
  return db
 def test_original_withdrawal_preserves_full_history_and_does_not_make_negative(self):
  self.assertIn('withdrawOriginalIdentityLearning(db,source.sha256!!,slotRows[0].getString("group"),retained.proof)',R)
  db=self.setup();archive=blocks('INSERT OR IGNORE INTO fusion_e08_identity_withdrawn')
  region_where=re.search(r'db.delete\("fusion_e08_region_teaching","""(.*?)"""',S,re.S).group(1)
  legacy_where=re.search(r'db.delete\("fusion_e08_concept_review","""(.*?)"""',S,re.S).group(1)
  for _ in range(2):
   db.execute(archive[0],('withdraw','src','group'));db.execute('DELETE FROM fusion_e08_region_teaching WHERE '+region_where,('src','group','withdraw'))
   db.execute(archive[1],('withdraw','src'));db.execute('DELETE FROM fusion_e08_concept_review WHERE '+legacy_where,('src','withdraw'))
  self.assertEqual(db.execute('SELECT term,positive,embedding,proof,label_proof,withdrawal_proof FROM fusion_e08_identity_withdrawn ORDER BY term').fetchall(),[
   ('CH1',1,'[0.1,0.2]','feature-proof','old-label-proof','withdraw'),('CH5',1,'[0.2,0.3]','legacy-feature','legacy-label','withdraw')])
  self.assertEqual(db.execute("SELECT term,positive FROM fusion_e08_region_teaching ORDER BY term").fetchall(),[('CH2',0),('CH3',1),('CH4',1),('CH7x',1),('HC1',1)])
  self.assertEqual(db.execute('SELECT term,positive FROM fusion_e08_concept_review ORDER BY term').fetchall(),[('BG1',1),('CH6',0)])
  db.close()
 def test_explicit_rejection_replaces_label_not_feature_origin(self):
  db=self.setup();update=block('UPDATE fusion_e08_region_teaching SET positive=?,label_proof=?')
  db.execute(update,(0,'new-verdict','ed',1,'src','group','CH1'))
  self.assertEqual(db.execute("SELECT positive,proof,label_proof,embedding FROM fusion_e08_region_teaching WHERE term='CH1'").fetchone(),(0,'feature-proof','new-verdict','[0.1,0.2]'))
  self.assertEqual(db.execute("SELECT positive FROM fusion_e08_region_teaching WHERE term='CH3'").fetchone(),(1,))
  self.assertEqual(db.execute("SELECT count(*) FROM fusion_e08_region_teaching").fetchone()[0],6)
  self.assertEqual(db.execute("SELECT count(*) FROM fusion_e08_identity_withdrawn").fetchone()[0],0)
  db.close()
 def test_archive_collision_cannot_erase_different_actual_evidence(self):
  db=self.setup();archive=blocks('INSERT OR IGNORE INTO fusion_e08_identity_withdrawn')[0]
  where=re.search(r'db.delete\("fusion_e08_region_teaching","""(.*?)"""',S,re.S).group(1)
  db.execute(archive,('withdraw','src','group'));db.execute("UPDATE fusion_e08_identity_withdrawn SET embedding='different' WHERE term='CH1'")
  db.execute(archive,('withdraw','src','group'));db.execute('DELETE FROM fusion_e08_region_teaching WHERE '+where,('src','group','withdraw'))
  self.assertEqual(db.execute("SELECT embedding FROM fusion_e08_region_teaching WHERE term='CH1'").fetchone()[0],'[0.1,0.2]')
  self.assertIn('Identity withdrawal archive could not preserve every exact region row',S)
  db.close()
if __name__=='__main__':unittest.main()
