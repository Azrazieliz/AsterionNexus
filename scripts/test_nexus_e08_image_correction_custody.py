"""Execute actual reviewed teaching joins and exact correction replacement SQL."""
import re,sqlite3,unittest
from pathlib import Path
S=(Path(__file__).resolve().parents[1]/'fusion/src/main/java/com/ailm/android/runtime/CoreOwnerArtworkEvidence.kt').read_text()
def block(prefix):return next(v for v in re.findall(r'"""(.*?)"""',S,re.S) if v.lstrip().startswith(prefix))
class CorrectionCustody(unittest.TestCase):
 def test_exact_review_pin_no_self_generated_evidence_and_correction_replaces(self):
  db=sqlite3.connect(':memory:');db.execute('CREATE TABLE images(image_id INTEGER PRIMARY KEY)');db.executemany('INSERT INTO images VALUES(?)',[(1,),(2,)])
  for name in ['fusion_e08_concept_review','fusion_e08_image_review_bags','fusion_e08_region_teaching','nexus_e08_owner_field_decisions']:
   db.execute(block('CREATE TABLE IF NOT EXISTS '+name))
  # Whole image owner learning retains existing exact embedding; only the
  # same observed source/proof/term may recover a historical signed pin.
  for term,proof in [('BG1','old'),('BG2','old'),('BG3','other')]:db.execute('INSERT INTO fusion_e08_concept_review VALUES(?,?,?,?,?,?,?,?,?,?)',('ed',1,'src','image',term,'[0.1,0.2]',1,proof,'null',''))
  def decision(image,term,proof,pin):db.execute('INSERT INTO nexus_e08_owner_field_decisions VALUES(?,?,?,?,?,?,?,?,?)',(image,'src',proof,'',term,'illustration','field',0,pin))
  decision(1,'BG1','old','{"scope":"image","pin":"exact"}');decision(1,'BG2','wrong','{"scope":"image"}')
  decision(1,'BG3','other','{"pin":"a"}');decision(2,'BG3','other','{"pin":"b"}')
  query=block('SELECT r.source_sha,r.scope,r.term,r.embedding,r.positive')
  rows={r[2]:r for r in db.execute(query,('ed','1','ed','1'))}
  self.assertEqual(rows['BG1'][6],'{"scope":"image","pin":"exact"}');self.assertEqual(rows['BG2'][6],'null');self.assertEqual(rows['BG3'][6],'{}')
  update=block('UPDATE fusion_e08_concept_review SET positive=?,label_proof=?,taxonomy_pin_json=?')
  db.execute(update,(0,'new','{"pin":"new"}','ed',1,'src','BG1'))
  rows={r[2]:r for r in db.execute(query,('ed','1','ed','1'))}
  self.assertEqual((rows['BG1'][3],rows['BG1'][4],rows['BG1'][6],rows['BG1'][8]),('[0.1,0.2]',0,'{"pin":"new"}','old'))
  self.assertEqual(db.execute("SELECT label_proof FROM fusion_e08_concept_review WHERE term='BG1'").fetchone()[0],'new')
  self.assertEqual(rows['BG2'][4],1);self.assertEqual(len(rows),3)
  db.close()
if __name__=='__main__':unittest.main()
