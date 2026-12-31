#!/usr/bin/env python3
"""Exercise the exact SQL used by the production crop gate against SQLite."""
import pathlib, re, sqlite3, unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
SOURCES = ROOT / 'app/src/main/java/com/asterion/nexus'
# Also support executing a staged isolated file set.
if not SOURCES.exists():
    SOURCES = pathlib.Path(__file__).resolve().parent
SQL = re.search(r'EXACT_MEMBER = """(.*?)"""', (SOURCES/'NexusCropPublicationAuthority.kt').read_text(), re.S)[1]

class CropCorrespondence(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(':memory:')
        self.db.executescript('''
        CREATE TABLE objects(id INTEGER, account TEXT, remote_id INTEGER, path TEXT, bytes INTEGER, checksum TEXT, sha TEXT, valid INTEGER, verified_at INTEGER);
        CREATE TABLE bindings(work_id TEXT, member_id TEXT, object_id INTEGER, verified_at INTEGER);
        CREATE TABLE works(id TEXT, source_id TEXT, module TEXT, identity TEXT, edition TEXT);
        INSERT INTO objects VALUES(1,'account',1,'/crop/portrait.png',20,'aa','a',1,10),(2,'account',2,'/full/portrait.png',80,'bb','b',1,10);
        INSERT INTO works VALUES('w1','publisher','Artworks','post1','original'),('w2','publisher','Artworks','post1','original');
        ''')
    def tearDown(self): self.db.close()
    def admitted(self): return bool(self.db.execute(SQL, ('account',1,20,'aa','a',2,80,'bb','b')).fetchone())
    def corroborate(self): self.db.executescript("INSERT INTO bindings VALUES('w1','p1',1,10),('w2','p1',2,10);")
    def test_equal_basenames_are_not_publication_proof(self): self.assertFalse(self.admitted())
    def test_independent_verified_member(self):
        self.corroborate(); self.assertTrue(self.admitted())
        self.db.execute("UPDATE objects SET path='/renamed/image.png' WHERE id=2"); self.assertTrue(self.admitted())
    def test_other_member(self):
        self.corroborate(); self.db.execute("UPDATE bindings SET member_id='p2' WHERE object_id=2"); self.assertFalse(self.admitted())
    def test_other_publication(self):
        self.corroborate(); self.db.execute("UPDATE works SET identity='post2' WHERE id='w2'"); self.assertFalse(self.admitted())
    def test_other_edition(self):
        self.corroborate(); self.db.execute("UPDATE works SET edition='variant' WHERE id='w2'"); self.assertFalse(self.admitted())
    def test_stale_survivor(self):
        self.corroborate(); self.db.execute("UPDATE objects SET sha='new' WHERE id=2"); self.assertFalse(self.admitted())
    def test_unverified_binding(self):
        self.corroborate(); self.db.execute("UPDATE bindings SET verified_at=0 WHERE object_id=2"); self.assertFalse(self.admitted())
    def test_invalid_donor(self):
        self.corroborate(); self.db.execute("UPDATE objects SET valid=0 WHERE id=1"); self.assertFalse(self.admitted())
    def test_current_proof_is_required_at_both_calls(self):
        discovery=(SOURCES/'NexusVisualDuplicateDiscovery.kt').read_text()
        cleanup=(SOURCES/'NexusVerifiedCleanup.kt').read_text()
        self.assertIn('NexusCropPublicationAuthority.proved', discovery)
        self.assertNotIn('sameName', discovery)
        self.assertNotIn('sa==sb', discovery)
        self.assertIn('NexusCropPublicationAuthority.proved', cleanup)

if __name__ == '__main__': unittest.main()
