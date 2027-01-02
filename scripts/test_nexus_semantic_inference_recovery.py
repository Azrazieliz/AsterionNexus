"""Execute the current production SQLite cursor/observation SQL on a file DB.

This is a host database recovery fixture, not a claim about a phone-native
visual learner or an Android end-to-end rendering test.
"""
import re
import sqlite3
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = (ROOT / 'app/src/main/java/com/asterion/nexus/NexusE08OrdinarySemantic.kt').read_text()
CORE = (ROOT / 'fusion/src/main/java/com/ailm/android/runtime/CoreE08InferredImageObservations.kt').read_text()
STORE = (ROOT / 'app/src/main/java/com/asterion/nexus/NexusDownloadV11Store.kt').read_text()


def block(source, prefix):
    return next(sql for sql in re.findall(r'"""(.*?)"""', source, re.S) if sql.startswith(prefix))


def ident(n):
    return f'{n:064x}'


class SemanticRecovery(unittest.TestCase):
    def open(self, path):
        db = sqlite3.connect(path)
        db.execute('PRAGMA foreign_keys=ON')
        return db

    def initialize(self, db):
        db.execute('CREATE TABLE images(image_id INTEGER PRIMARY KEY)')
        db.execute('INSERT INTO images VALUES(1)')
        for prefix in (
            'CREATE TABLE IF NOT EXISTS nx_e08_semantic_inference_generation',
            'CREATE TABLE IF NOT EXISTS nx_e08_semantic_inference_cursor',
            'CREATE TABLE IF NOT EXISTS nexus_e08_inferred_image_observation(',
        ):
            db.execute(block(CORE, prefix))
        db.execute(block(APP, 'CREATE TABLE IF NOT EXISTS nx_e08_semantic_model('))
        db.execute(block(APP, 'CREATE TABLE IF NOT EXISTS nx_e08_semantic_taxonomy('))
        trigger = block(APP, 'CREATE TRIGGER IF NOT EXISTS ${table}_serving_$event')
        for table in ('nx_e08_semantic_model', 'nx_e08_semantic_taxonomy'):
            for event in ('INSERT', 'UPDATE', 'DELETE'):
                side = 'OLD' if event == 'DELETE' else 'NEW'
                db.execute(trigger.replace('${table}', table).replace('$event', event).replace('$side', side).replace('$table', table))
        for i in range(1, 10):
            db.execute('INSERT INTO nx_e08_semantic_model VALUES(?,?,?,?,?,?)',
                       ('scope', ident(42), 'term', ident(i), '{}', 0))
        db.commit()

    def generation(self, db):
        return db.execute('SELECT generation FROM nx_e08_semantic_inference_generation').fetchone()[0]

    def page(self, db, after, through, final, generation, proof, rows, commit=True):
        self.assertEqual(self.generation(db), generation)
        cursor = db.execute(block(CORE, 'SELECT after_model,finished,last_after,proof FROM nx_e08_semantic_inference_cursor'),
                            (1, 'scope', ident(42), ident(43), ident(44), generation)).fetchone()
        if final and cursor is not None and cursor == (through, 1, after, proof):
            return
        expected = cursor[0] if cursor is not None and not cursor[1] else ''
        self.assertEqual(expected, after)
        where = re.search(r'db.delete\("nexus_e08_inferred_image_observation",\s*"([^"]*model>\?[^"]*)"', CORE).group(1)
        db.execute('DELETE FROM nexus_e08_inferred_image_observation WHERE ' + where,
                   (1, ident(43), 'scope', ident(42), after, through))
        if final and not after:
            db.execute('DELETE FROM nx_e08_semantic_inference_cursor WHERE image_id=?', (1,))
        else:
            db.execute('INSERT OR REPLACE INTO nx_e08_semantic_inference_cursor VALUES(?,?,?,?,?,?,?,?,?,?)',
                       (1, 'scope', ident(42), ident(43), ident(44), generation, through, int(final), after, proof))
        for i in rows:
            self.assertTrue(after < ident(i) <= through)
            db.execute(block(CORE, 'INSERT OR REPLACE INTO nexus_e08_inferred_image_observation VALUES'),
                       (1, ident(43), proof, f'T{i}', f'N{i}', ident(i), 'scope', ident(42), 0.1, 0.2, '{}', ident(45)))
        if commit:
            db.commit()

    def observation_values(self, db):
        return db.execute('SELECT term,model,confidence,margin FROM nexus_e08_inferred_image_observation ORDER BY model').fetchall()

    def test_mid_page_death_keeps_committed_cursor_and_matches_uninterrupted(self):
        with tempfile.TemporaryDirectory() as root:
            a = self.open(Path(root) / 'continuous.db')
            b = self.open(Path(root) / 'recover.db')
            try:
                self.initialize(a)
                self.initialize(b)
                gen = self.generation(a)
                self.assertEqual(gen, self.generation(b))
                self.page(a, '', ident(9), True, gen, ident(50), [1, 3, 5, 6, 9])

                self.page(b, '', ident(3), False, gen, ident(51), [1, 3])
                self.page(b, ident(3), ident(6), False, gen, ident(52), [5, 6], commit=False)
                # Process termination before Core transaction acknowledgement.
                b.close()
                b = self.open(Path(root) / 'recover.db')
                self.assertEqual(b.execute('SELECT after_model FROM nx_e08_semantic_inference_cursor').fetchone()[0], ident(3))
                self.assertEqual([r[1] for r in self.observation_values(b)], [ident(1), ident(3)])
                self.page(b, ident(3), ident(6), False, gen, ident(52), [5, 6])
                self.page(b, ident(6), ident(9), True, gen, ident(53), [9])
                self.page(b, ident(6), ident(9), True, gen, ident(53), [9])  # final signed filing save replay
                self.assertEqual(self.observation_values(a), self.observation_values(b))
                self.assertEqual(self.generation(b), gen)  # own writes never supersede the serving generation
                self.assertEqual(b.execute('SELECT finished FROM nx_e08_semantic_inference_cursor').fetchone()[0], 1)
                b.execute("UPDATE nx_e08_semantic_model SET epoch=9 WHERE id=?", (ident(9),))
                b.commit()
                self.assertGreater(self.generation(b), gen)
            finally:
                a.close()
                b.close()

    def test_new_encoder_does_not_replace_earlier_rare_concept_or_revoke_same_taxonomy(self):
        db = sqlite3.connect(':memory:')
        db.execute(block(APP, 'CREATE TABLE IF NOT EXISTS nx_e08_semantic_model('))
        db.execute(block(APP, 'CREATE TABLE IF NOT EXISTS nx_e08_semantic_taxonomy('))
        db.execute(block(APP, 'CREATE TABLE IF NOT EXISTS nx_e08_semantic_retained_bank('))
        old, fresh, taxonomy = ident(1), ident(2), ident(3)
        db.execute('INSERT INTO nx_e08_semantic_taxonomy VALUES(?,?,?)', ('scope', old, taxonomy))
        db.execute('INSERT INTO nx_e08_semantic_retained_bank(scope,basis,concept,bank,epoch) VALUES(?,?,?,?,?)', ('scope', old, 'rare', ident(4), 1))
        for basis, concept, mode in [(old, 'common', 5), (old, 'rare', 6), (fresh, 'common', 7)]:
            db.execute('INSERT INTO nx_e08_semantic_model VALUES(?,?,?,?,?,?)', ('scope', basis, concept, ident(mode), '{}', 0))
        missing = block(APP, 'SELECT 1 FROM nx_e08_semantic_model old')
        self.assertIsNotNone(db.execute(missing, ('scope',old,fresh)).fetchone())
        db.execute(block(APP, 'UPDATE nx_e08_semantic_retained_bank SET valid=0 WHERE scope=? AND EXISTS(\n                SELECT 1 FROM nx_e08_semantic_taxonomy'), ('scope',taxonomy))
        self.assertEqual(db.execute('SELECT valid FROM nx_e08_semantic_retained_bank').fetchone()[0],1)
        db.execute('INSERT INTO nx_e08_semantic_taxonomy VALUES(?,?,?)', ('scope',fresh,taxonomy))
        db.execute('INSERT INTO nx_e08_semantic_model VALUES(?,?,?,?,?,?)', ('scope',fresh,'rare',ident(8),'{}',0))
        self.assertIsNone(db.execute(missing, ('scope',old,fresh)).fetchone())
        db.close()

    def test_broader_publication_journal_keeps_existing_rows_and_records_new_non_artwork_binding(self):
        db = sqlite3.connect(':memory:')
        db.execute('CREATE TABLE works(id TEXT, metadata TEXT, module TEXT)')
        db.execute('CREATE TABLE objects(id INTEGER PRIMARY KEY, sha TEXT, verified_at INTEGER, module TEXT)')
        db.execute('CREATE TABLE bindings(work_id TEXT, object_id INTEGER, verified_at INTEGER)')
        db.execute(block(STORE, 'CREATE TABLE IF NOT EXISTS ordinary_e08_source_changes_v1'))
        db.execute("INSERT INTO ordinary_e08_source_changes_v1(sha) VALUES(?)", (ident(1),))
        db.execute(block(STORE, 'CREATE TRIGGER IF NOT EXISTS ordinary_e08_work_metadata_v2'))
        trigger = block(STORE, 'CREATE TRIGGER IF NOT EXISTS ordinary_e08_binding_')
        for event, side in (('INSERT','NEW'),('UPDATE','NEW'),('DELETE','OLD')):
            db.execute(trigger.replace('${event.lowercase()}', event.lower()).replace('$event', event).replace('$row', side))
        db.execute("INSERT INTO works VALUES('w','{}','custom-module')")
        db.execute("INSERT INTO objects VALUES(1,?,1,'custom-module')", (ident(2),))
        db.execute("INSERT INTO bindings VALUES('w',1,1)")
        self.assertEqual([r[0] for r in db.execute('SELECT sha FROM ordinary_e08_source_changes_v1 ORDER BY seq')], [ident(1), ident(2)])
        old = db.execute('SELECT seq FROM ordinary_e08_source_changes_v1 WHERE sha=?', (ident(2),)).fetchone()[0]
        db.execute("UPDATE works SET metadata='{\"publisherTagEvidence\":{}}' WHERE id='w'")
        self.assertGreater(db.execute('SELECT seq FROM ordinary_e08_source_changes_v1 WHERE sha=?', (ident(2),)).fetchone()[0], old)
        db.close()


class QualifiedFamilyRecovery(unittest.TestCase):
    def test_exact_active_receipt_restore_is_idempotent_and_does_not_change_cursor(self):
        with tempfile.TemporaryDirectory() as f:
            path=Path(f)/'family.sqlite';db=sqlite3.connect(path)
            db.execute('CREATE TABLE images(image_id INTEGER PRIMARY KEY)');db.execute('INSERT INTO images VALUES(1)')
            for table in ('nx_e08_semantic_inference_cursor(', 'nexus_e08_inferred_image_observation(', 'nexus_e08_inferred_subject_observation('):
                db.execute(block(CORE,'CREATE TABLE IF NOT EXISTS '+table))
            db.execute(block(APP,'CREATE TABLE IF NOT EXISTS nx_e08_semantic_model('))
            db.execute(block(APP,'CREATE TABLE IF NOT EXISTS nx_e08_semantic_taxonomy('))
            active=block(CORE,'SELECT 1 FROM nx_e08_semantic_model m JOIN nx_e08_semantic_taxonomy t')
            insert=block(CORE,'INSERT OR IGNORE INTO nexus_e08_inferred_image_observation VALUES')
            subject=block(CORE,'INSERT OR IGNORE INTO nexus_e08_inferred_subject_observation VALUES')
            original,model,basis,taxonomy=ident(4),ident(5),ident(6),ident(7)
            db.execute('INSERT INTO nx_e08_semantic_model VALUES(?,?,?,?,?,?)',('scope',basis,'BG001',model,'{}',0))
            db.execute('INSERT INTO nx_e08_semantic_taxonomy VALUES(?,?,?)',('scope',basis,taxonomy))
            self.assertTrue(db.execute(active,(taxonomy,'scope',basis,'BG001',model)).fetchone())
            self.assertFalse(db.execute(active,(ident(8),'scope',basis,'BG001',model)).fetchone())
            self.assertFalse(db.execute(active,(taxonomy,'scope',basis,'BG001',ident(9))).fetchone())
            db.execute('INSERT INTO nx_e08_semantic_inference_cursor VALUES(?,?,?,?,?,?,?,?,?,?)',(1,'scope',basis,original,ident(10),1,ident(11),0,'',ident(12)))
            image=(1,original,ident(13),'BG001','term',model,'scope',basis,.1,.2,'{}',taxonomy)
            db.execute(insert,image);db.execute(insert,(1,original,ident(14),*image[3:]))
            values=(1,original,ident(13),0,'group','BG001','term',model,'scope',basis,.1,.2,'{}',taxonomy)
            db.execute(subject,values);db.execute(subject,(1,original,ident(14),*values[3:]))
            db.commit();db.close();db=sqlite3.connect(path)
            self.assertEqual(db.execute('SELECT proof FROM nexus_e08_inferred_image_observation').fetchall(),[(ident(13),)])
            self.assertEqual(db.execute('SELECT proof FROM nexus_e08_inferred_subject_observation').fetchall(),[(ident(13),)])
            self.assertEqual(db.execute('SELECT after_model,finished,proof FROM nx_e08_semantic_inference_cursor').fetchall(),[(ident(11),0,ident(12))])
            db.close()

if __name__ == '__main__':
    unittest.main()
