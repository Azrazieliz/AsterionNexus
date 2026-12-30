"""Exercise production Core identity and manual-rating SQL (not a device test)."""
import pathlib
import re
import sqlite3
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
SRC = (ROOT / "fusion/src/main/java/com/ailm/android/runtime/NexusArtworkCatalogStore.kt").read_text()
SCOPE = re.search(r'const val ELIGIBLE_SCOPE = """(.*?)"""', SRC, re.S).group(1)
def query(name):
    body = SRC.split("fun " + name + "(", 1)[1]
    return body.split('"""', 2)[1].replace("$ELIGIBLE_SCOPE", SCOPE)

RUNTIME = (ROOT / "fusion/src/main/java/com/ailm/android/runtime/StandaloneRuntime.kt").read_text()
ORDER = (ROOT / "fusion/src/main/java/com/ailm/android/runtime/FusionArtworkOrder.kt").read_text()
OBSERVED = re.search(r'const val observed="(.*?)"', ORDER).group(1)
CURRENT = re.search(r'const val currentFingerprint="""(.*?)"""', ORDER, re.S).group(1).replace("$observed", OBSERVED)
REVIEWED = re.search(r'const val reviewedOriginal="""(.*?)"""', ORDER, re.S).group(1).replace(
    "$currentFingerprint", CURRENT)
def rating_sql(statement):
    return statement.replace("${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}", SCOPE).replace(
        "${FusionArtworkOrder.currentFingerprint}", CURRENT).replace(
        "${FusionArtworkOrder.reviewedOriginal}", REVIEWED)

def runtime_query(name):
    body = RUNTIME.split("fun " + name + "(", 1)[1]
    return rating_sql(body.split('"""', 2)[1])

PIN = runtime_query("nexusRatingSource")
MANUAL = runtime_query("manualArtworkRating")
FINGERPRINT = runtime_query("nexusArtworkFingerprintMatches")
READ = query("storedSelection")
MATCH = query("matchesVerifiedBoundOriginal")
CANON = "content://provider/document/scoped.128"
GALLERY = CANON + "~44~1760000000000"
CHECKSUM = "ab" * 16
IDENTITY = ("a", "/image", "44", CHECKSUM)

class RatingSourceTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = pathlib.Path(directory.name) / "art.sqlite"
        self.db = sqlite3.connect(self.path)
        self.addCleanup(lambda: self.db.close())
        self.db.executescript("""
            CREATE TABLE images(image_id INTEGER PRIMARY KEY,uri TEXT,active INTEGER,size_bytes INTEGER,folder_uri TEXT);
            CREATE TABLE library_folders(folder_uri TEXT, enabled INTEGER);
            CREATE TABLE fusion_image_profiles(image_id INTEGER PRIMARY KEY,rating INTEGER,metadata_json TEXT,source_uri TEXT);
        """)
        for schema in re.findall(r'db.execSQL\("""(CREATE TABLE .*?)"""\)', SRC, re.S):
            self.db.execute(schema)
        self.db.execute("INSERT INTO images VALUES(7,?,1,128,'root')", (CANON,))
        self.db.execute("INSERT INTO nexus_artwork_catalog_accounts(account,authorized) VALUES ('a',1)")
        self.db.execute("INSERT INTO nexus_artwork_catalog_bindings(image_id,account,path,remote_id,checksum) VALUES(7,?,?,?,?)", IDENTITY)

    def read(self, identity=IDENTITY, size="128"):
        return self.db.execute(READ, (GALLERY,CANON,*identity,size,GALLERY,CANON)).fetchone()

    def test_versioned_selection_uses_canonical_binding_after_reopen(self):
        self.assertEqual(self.read(), (7,CANON,None,None,0))
        self.assertIsNotNone(self.db.execute(MATCH,("7",CANON,"128",*IDENTITY)).fetchone())
        self.assertIsNone(self.db.execute(MATCH,("7",GALLERY,"128",*IDENTITY)).fetchone())
        manual = '{"precision_overall_set":true,"aesthetic_score":0.99}'
        self.db.execute("INSERT INTO fusion_image_profiles(image_id,rating,metadata_json) VALUES(7,63,?)",(manual,))
        self.db.commit()
        self.db.close()
        self.db = sqlite3.connect(self.path)
        self.assertEqual(self.read(), (7,CANON,63,manual,0))
        self.db.execute("INSERT INTO images VALUES(8,?,1,128,'root')",(GALLERY,))
        self.assertEqual(self.read()[-1],1)  # conflict, never silently merge

    def test_exact_cloud_proof_outside_recent_page_and_replacement(self):
        registry = (ROOT / "app/src/main/java/com/asterion/nexus/NexusRegistry.java").read_text()
        body = registry.split("private static boolean verifiedLocation(",1)[1].split("public List<RemoteLocation>",1)[0]
        ordinary = body.split("(staging?",1)[0].split("db.rawQuery(",1)[1]
        exact = "".join(re.findall(r'"([^"]+)"', ordinary)) + " LIMIT 1"
        self.db.executescript("""
            CREATE TABLE remote_locations(account TEXT,fs_id INTEGER,path TEXT,bytes INTEGER,
                remote_md5 TEXT,sha256 TEXT,PRIMARY KEY(account,fs_id));
            CREATE TABLE remote_content_proofs(account TEXT,fs_id INTEGER,sha256 TEXT,bytes INTEGER,
                md5 TEXT,verified_at INTEGER,PRIMARY KEY(account,fs_id));
        """)
        sha = "cd" * 32
        scope = "10000000-0000-4000-8000-000000000001"
        for n in range(1,103):
            self.db.execute("INSERT INTO remote_locations VALUES(?,?,?,?,?,?)",
                            (scope,n,"/original-"+str(n),128,CHECKSUM,sha))
            self.db.execute("INSERT INTO remote_content_proofs VALUES(?,?,?,?,?,?)",
                            (scope,n,sha,128,CHECKSUM,n))
        selection = (scope,"1","/original-1","128",CHECKSUM,sha)
        self.assertEqual(self.db.execute(exact,selection).fetchone(),(1,))
        for i, bad in enumerate(("other","2","/moved","127","ef"*16,"fe"*32)):
            changed = list(selection)
            changed[i] = bad
            self.assertIsNone(self.db.execute(exact,changed).fetchone())
        self.db.execute("UPDATE remote_content_proofs SET md5=? WHERE fs_id=1",("ef"*16,))
        self.assertIsNone(self.db.execute(exact,selection).fetchone())

    def test_suggestion_requires_current_scoped_metadata_without_mutating_owner_score(self):
        # The old display-only technical rating SQL was retired. Exercise
        # the actual source pin and exact personal learner input queried by
        # the typed Gallery suggestion; neither technical preview quality nor
        # an unqualified residual replaces the shared authority.
        source = RUNTIME.split("fun nexusRetainedRatingAssessment(", 1)[1].split("private data class PersonalInput",1)[0]
        estimator = RUNTIME.split("private fun currentPreferenceSuggestion(",1)[1].split("private data class PreferenceEstimate",1)[0]
        sql = runtime_query("personalInput")
        sha = self.rating_revision()
        self.db.executescript("""
            UPDATE images SET modified_at_ms=41;
            CREATE TABLE fusion_automation_state(image_id INTEGER PRIMARY KEY, source_modified_at_ms INTEGER,
                state TEXT,pipeline_complete INTEGER,needs_review INTEGER);
            INSERT INTO fusion_automation_state VALUES (7,41,'complete',1,0);
        """)
        record = '{"precision_overall_set":true,"precision_overall_scale":"asterion.personal-rating.signed/1","aesthetic_score":7.8}'
        self.db.execute("INSERT INTO fusion_image_profiles VALUES(7,-99,?,?)", (record,CANON))
        def read(uri=CANON):
            return self.db.execute(sql, ("7", uri, sha)).fetchone()
        def pin():
            return self.db.execute(PIN,("7",)).fetchone()
        original = (-99,record,"[]",1)
        self.assertEqual(read(), original)
        for incomplete in ("UPDATE fusion_automation_state SET needs_review=1",
                           "UPDATE fusion_automation_state SET pipeline_complete=0",
                           "UPDATE fusion_automation_state SET state='review_pending'",
                           "DELETE FROM fusion_automation_state"):
            self.db.execute("SAVEPOINT proof")
            self.db.execute(incomplete)
            self.assertEqual(read(),original[:-1]+(0,))
            self.db.execute("ROLLBACK TO proof")
            self.db.execute("RELEASE proof")
        for changed in ("DELETE FROM fusion_image_fingerprints",
                        "UPDATE fusion_image_fingerprints SET sha256='"+"ef"*32+"'",
                        "UPDATE fusion_image_fingerprints SET source_modified_ms=-1",
                        "UPDATE images SET modified_at_ms=42", "UPDATE images SET active=0",
                        "UPDATE nexus_artwork_catalog_accounts SET authorized=0",
                        "UPDATE nexus_artwork_catalog_bindings SET conflicted=1",
                        "INSERT INTO library_folders VALUES('root',0)"):
            self.db.execute("SAVEPOINT prior")
            self.db.execute(changed)
            self.assertIsNone(read(),changed)
            self.db.execute("ROLLBACK TO prior")
            self.db.execute("RELEASE prior")
        self.assertIsNone(read(GALLERY))
        # A profile saved for another source cannot provide a manual label
        # even if exact current pixels are independently retained.
        self.db.execute("UPDATE fusion_image_profiles SET source_uri=?",(GALLERY,))
        self.assertEqual(read()[:2],(None,None))
        self.db.execute("UPDATE fusion_image_profiles SET source_uri=?",(CANON,))
        self.db.commit()
        old_pin=pin(); other=sqlite3.connect(self.path); self.addCleanup(other.close)
        other.execute("UPDATE nexus_artwork_catalog_bindings SET remote_id=45");other.commit()
        self.assertEqual(read(),original) # unchanged profile is not proof of unchanged binding
        self.assertNotEqual(pin(),old_pin)
        self.assertIn("readNexusRatingSource(db,imageId)==original",source)
        self.assertIn("retainedOwnerArtworkRating(db,imageId,sourceUri)==owner",source)
        self.assertIn("preferenceWork(db,imageId,uri)==work",estimator)
        self.assertIn("predictionDisplay(work)",estimator)
        self.assertIn("it.prediction(work)",estimator)
        self.assertIn("if(estimate.provisional||estimate.displayedConfidence !in 0.5..1.0)return null",estimator)
        self.assertNotIn("personalEstimate(context,db,imageId,uri)",estimator)
        self.assertNotIn("automaticScore(",estimator)
        self.assertEqual(self.db.execute("SELECT rating FROM fusion_image_profiles").fetchone(), (-99,))
        self.assertNotIn("writableDatabase",source)
        self.assertNotIn("ensureArtworkRatingProfile",source)

    def test_core_metadata_admits_learned_evidence_only_for_the_exact_reviewed_original(self):
        self.rating_revision()
        self.db.executescript("""
            UPDATE images SET modified_at_ms=41;
            CREATE TABLE fusion_automation_state(image_id INTEGER PRIMARY KEY, source_modified_at_ms INTEGER,
                state TEXT,pipeline_complete INTEGER,needs_review INTEGER);
            INSERT INTO fusion_automation_state VALUES (7,41,'complete',1,0);
        """)
        sql = runtime_query("artworkRating")
        saved = '{"precision_overall_set":true,"aesthetic_score":7.8,"aesthetic_model_source":"asterion_art_technical_v1"}'
        self.db.execute("INSERT INTO fusion_image_profiles VALUES(7,99,?,?)", (saved,CANON))
        def row(uri=CANON):
            return self.db.execute(sql, ("7",uri)).fetchone()
        self.assertEqual(row(), (99,saved,1))
        self.assertIsNone(row(GALLERY))
        for change in (
                "UPDATE fusion_automation_state SET needs_review=1",
                "UPDATE fusion_automation_state SET state='pending'",
                "UPDATE fusion_automation_state SET pipeline_complete=0",
                "UPDATE fusion_image_fingerprints SET source_modified_ms=40",
                "UPDATE fusion_image_fingerprints SET sha256='"+"x"*64+"'",
                "UPDATE images SET size_bytes=129"):
            self.db.execute("SAVEPOINT proof")
            self.db.execute(change)
            self.assertEqual(row(), (99,saved,0))
            self.db.execute("ROLLBACK TO proof")
            self.db.execute("RELEASE proof")
        for change in (
                "UPDATE nexus_artwork_catalog_accounts SET authorized=0",
                "UPDATE nexus_artwork_catalog_bindings SET conflicted=1",
                "UPDATE fusion_image_profiles SET source_uri='content://provider/document/replaced'"):
            self.db.execute("SAVEPOINT binding")
            self.db.execute(change)
            self.assertIsNone(row())
            self.db.execute("ROLLBACK TO binding")
            self.db.execute("RELEASE binding")

    def test_preference_writes_require_current_reviewed_scope_not_just_a_rating_profile(self):
        self.rating_revision()
        self.db.executescript("""
            UPDATE images SET modified_at_ms=41;
            CREATE TABLE fusion_automation_state(image_id INTEGER PRIMARY KEY, source_modified_at_ms INTEGER,
                state TEXT,pipeline_complete INTEGER,needs_review INTEGER);
            INSERT INTO fusion_automation_state VALUES (7,41,'complete',1,0);
        """)
        source = (ROOT / "fusion/src/main/java/com/ailm/android/runtime/ArtworkPreferenceTraining.kt").read_text()
        authority = re.search(r'const val AUTHORITY = "(.*?)"', SRC).group(1)
        binding = re.search(r'const val VISUAL_BINDING = """(.*?)"""', SRC, re.S).group(1).replace("$AUTHORITY", authority)
        sql = rating_sql(re.search(r'const val REVIEWED_LABEL_SQL="""(.*?)"""', source, re.S).group(1)).replace(
            "${NexusArtworkCatalogStore.VISUAL_BINDING}", binding)
        cloud = f"content://{authority}/document/approved"
        saved = '{"precision_overall_set":true,"precision_overall_score":0,"aesthetic_score":5.2,"aesthetic_model_source":"asterion_art_technical_v1"}'
        self.db.execute("UPDATE images SET uri=? WHERE image_id=7", (cloud,))
        self.db.execute("INSERT INTO fusion_image_profiles VALUES(7,0,?,?)", (saved,cloud))
        sample = lambda: self.db.execute(sql, ("7",)).fetchone()
        self.assertEqual(sample(), (0,saved))
        self.db.execute("UPDATE fusion_automation_state SET state='waiting_for_knowledge'")
        self.assertEqual(sample(), (0,saved))
        for mutation in (
                "UPDATE images SET modified_at_ms=42", "UPDATE images SET size_bytes=129",
                "UPDATE fusion_image_fingerprints SET source_modified_ms=NULL",
                "UPDATE fusion_image_fingerprints SET source_modified_ms=40",
                "UPDATE fusion_image_fingerprints SET sha256='"+"x"*64+"'",
                "UPDATE fusion_automation_state SET needs_review=1",
                "UPDATE fusion_automation_state SET pipeline_complete=0",
                "UPDATE fusion_automation_state SET state='review_pending'",
                "UPDATE fusion_automation_state SET source_modified_at_ms=40",
                "UPDATE fusion_image_profiles SET source_uri='content://provider/document/replaced'",
                "UPDATE fusion_image_profiles SET rating=13.7",
                "UPDATE nexus_artwork_catalog_accounts SET authorized=0",
                "UPDATE nexus_artwork_catalog_bindings SET conflicted=1",
                "UPDATE nexus_artwork_catalog_bindings SET remote_id=0",
                "DELETE FROM nexus_artwork_catalog_bindings",
                "INSERT INTO library_folders VALUES('root',0)"):
            self.db.execute("SAVEPOINT reviewed_guard")
            self.db.execute(mutation)
            self.assertIsNone(sample(), mutation)
            self.db.execute("ROLLBACK TO reviewed_guard")
            self.db.execute("RELEASE reviewed_guard")
        self.assertEqual(sample(), (0,saved))

    def test_preference_training_can_only_consume_the_committed_reviewed_manual_revision(self):
        writer = RUNTIME.split("private fun refreshArtworkPreference(", 1)[1].split("fun setArtworkRating(", 1)[0]
        self.assertIn("database.writableDatabase.transaction", writer)
        self.assertIn("sample?.manual!=null", writer)
        self.assertIn("sample.source==original", writer)
        self.assertIn("personalInput(this,imageId,original.uri)==sample", writer)
        self.assertIn("personal.revise(imageId,sample.manual", writer)
        self.assertIn("observed.choice==selection", writer)
        self.assertIn("retainedOwnerArtworkRating(this,imageId,original.uri)==observed", writer)
        self.assertIn("readNexusRatingSource(this,imageId)==original", writer)
        self.assertIn("native.revise(imageId,manual,0,tags", writer)
        self.assertNotIn("ArtworkPreferenceTraining", RUNTIME)
        self.assertNotIn("automaticScore(", writer)
        edit = RUNTIME.split("private fun setArtworkRatingChecked(", 1)[1].split("private fun updateRatingMetadata(", 1)[0]
        self.assertLess(edit.index("db.beginTransaction()"), edit.index("sourceCheck!=null&&!sourceCheck()"))
        self.assertLess(edit.index("CorePreferenceEvidence.capture("), edit.index("db.setTransactionSuccessful()"))
        self.assertLess(edit.index("db.setTransactionSuccessful()"), edit.index("db.endTransaction()"))
        self.assertLess(edit.index("db.endTransaction()"), edit.index("refreshArtworkPreference("))
        self.assertNotIn(".revise(", edit)
        self.assertIn("PersonalRating.isScore(score)", edit)
        self.assertIn('json.put("precision_overall_scale",PersonalRating.SCHEMA)', edit)

    def test_low_rating_review_proof_is_current_and_does_not_remove_manual_rows(self):
        self.rating_revision()
        self.db.executescript("""
            ALTER TABLE images ADD COLUMN filename TEXT DEFAULT 'reviewable.jpg';
            UPDATE images SET modified_at_ms=41;
            CREATE TABLE fusion_automation_state(image_id INTEGER PRIMARY KEY, source_modified_at_ms INTEGER,
                state TEXT,pipeline_complete INTEGER,needs_review INTEGER);
            INSERT INTO fusion_automation_state VALUES (7,41,'complete',1,0);
            CREATE TABLE fusion_low_rating_kept(image_id INTEGER PRIMARY KEY,rating_source TEXT,
                score INTEGER,source_key TEXT);
        """)
        source = (ROOT / "fusion/src/main/java/com/ailm/android/runtime/FusionPreferenceReview.kt").read_text()
        authority = re.search(r'const val AUTHORITY = "(.*?)"', SRC).group(1)
        visual = re.search(r'const val VISUAL_BINDING = """(.*?)"""', SRC, re.S).group(1).replace(
            "$AUTHORITY", authority)
        sql = rating_sql('SELECT i.image_id,i.uri,i.filename,' + source.split('db.rawQuery("""SELECT i.image_id,i.uri,i.filename,',1)[1].split('"""',1)[0]).replace(
            "${NexusArtworkCatalogStore.VISUAL_BINDING}", visual).replace("$selection","i.image_id=?").replace(
            "$retained","").replace("$indexed","")
        # A local Library original does not require independent cloud proof.
        self.db.execute("DELETE FROM nexus_artwork_catalog_bindings")
        self.db.execute("INSERT INTO fusion_image_profiles VALUES(7,0,?,?)",
                        ('{"precision_overall_set":true}', CANON))
        def row():
            return self.db.execute(sql, ("7","2")).fetchone()
        self.assertEqual(row()[-1],1)
        self.db.execute("UPDATE fusion_automation_state SET state='waiting_for_knowledge'")
        self.assertEqual(row()[-1],1)
        for incomplete in ("UPDATE fusion_automation_state SET needs_review=1",
                           "UPDATE fusion_automation_state SET pipeline_complete=0",
                           "UPDATE fusion_automation_state SET state='review_pending'",
                           "UPDATE fusion_automation_state SET source_modified_at_ms=40",
                           "DELETE FROM fusion_automation_state",
                           "DELETE FROM fusion_image_fingerprints",
                           "UPDATE fusion_image_fingerprints SET sha256='"+"x"*64+"'"):
            self.db.execute("SAVEPOINT proof")
            self.db.execute(incomplete)
            fallback=row()
            self.assertEqual(fallback[4],0)   # owner's zero remains eligible for manual review
            self.assertEqual(fallback[-1],0)  # cannot use as automatic evidence
            self.db.execute("ROLLBACK TO proof")
            self.db.execute("RELEASE proof")
        self.db.execute("UPDATE fusion_image_fingerprints SET source_modified_ms=40")
        self.assertIsNone(row())  # existing stale-fingerprint guard is stronger

    def test_suggestion_terms_cannot_read_owner_rating_from_a_different_profile_source(self):
        self.rating_revision()
        self.db.executescript("""
            ALTER TABLE images ADD COLUMN favorite INTEGER DEFAULT 0;
            ALTER TABLE images ADD COLUMN filename TEXT DEFAULT 'original.jpg';
            UPDATE images SET modified_at_ms=41;
            CREATE TABLE fusion_automation_state(image_id INTEGER PRIMARY KEY, source_modified_at_ms INTEGER,
                state TEXT, pipeline_complete INTEGER, needs_review INTEGER);
            INSERT INTO fusion_automation_state VALUES (7,41,'complete',1,0);
        """)
        recommendation=RUNTIME.split("fun nexusRecommendationTerms(",1)[1].split("fun setArtworkFavorite(",1)[0]
        reviewed=re.search(r'val reviewed="""(.*?)"""',recommendation,re.S).group(1)
        sql=rating_sql('SELECT i.image_id,p.metadata_json,p.rating,$reviewed'+recommendation.split('db.rawQuery("""SELECT i.image_id,p.metadata_json,p.rating,$reviewed',1)[1].split('"""',1)[0]).replace('$reviewed',reviewed)
        metadata = '{"precision_overall_set":true,"precision_overall_scale":"asterion.personal-rating.signed/1","precision_overall_score":93}'
        self.db.execute("INSERT INTO fusion_image_profiles VALUES(7,93,?,?)", (metadata,CANON))
        self.assertEqual(self.db.execute(sql).fetchall(), [(7,metadata,93,1)])
        self.db.execute("UPDATE fusion_image_profiles SET source_uri=?", (GALLERY,))
        self.assertEqual(self.db.execute(sql).fetchall(), [])
        self.db.execute("UPDATE images SET favorite=1")
        # External favorites are explicitly excluded from owner preference
        # evidence, even if an old profile belongs to a different source.
        self.assertEqual(self.db.execute(sql).fetchall(), [])
        self.assertEqual(self.db.execute("SELECT rating,metadata_json FROM fusion_image_profiles").fetchone(), (93,metadata))
        self.db.execute("UPDATE fusion_image_profiles SET source_uri=?,rating=-93",(CANON,))
        self.assertEqual(self.db.execute(sql).fetchall(), [])
        self.db.execute("UPDATE fusion_image_profiles SET rating=0")
        self.assertEqual(self.db.execute(sql).fetchall(), [])
        self.assertIn("ArtworkAutomaticEvidence.currentOwnerScore",recommendation)
        self.assertNotIn("i.favorite",recommendation)

    def rating_revision(self):
        self.db.executescript("""
            ALTER TABLE images ADD COLUMN modified_at_ms INTEGER;
            ALTER TABLE images ADD COLUMN last_modified_ms INTEGER;
            ALTER TABLE images ADD COLUMN scanned_at_ms INTEGER DEFAULT 100;
            UPDATE images SET last_modified_ms=41;
            CREATE TABLE fusion_image_fingerprints(image_id INTEGER PRIMARY KEY, sha256 TEXT,
                source_size_bytes INTEGER, source_modified_ms INTEGER, updated_at_ms INTEGER,personal_visual_json TEXT DEFAULT '[]');
        """)
        sha = "cd" * 32
        self.db.execute("INSERT INTO fusion_image_fingerprints(image_id,sha256,source_size_bytes,source_modified_ms,updated_at_ms) VALUES(7,?,128,41,100)",(sha,))
        return sha

    def test_equal_length_replacement_and_stale_legacy_clock_are_not_fingerprints(self):
        sha=self.rating_revision()
        def exact():
            return self.db.execute(FINGERPRINT,("7",CANON,sha)).fetchone()
        self.assertEqual(exact(),(1,))
        self.db.execute("UPDATE images SET last_modified_ms=40")
        self.assertIsNone(exact())
        self.assertIsNone(self.db.execute(PIN,("7",)).fetchone()[3])
        self.db.execute("UPDATE fusion_image_fingerprints SET source_modified_ms=NULL,updated_at_ms=99")
        self.assertIsNone(exact())
        self.db.execute("UPDATE fusion_image_fingerprints SET updated_at_ms=100")
        self.assertEqual(exact(),(1,))

    def test_rating_selection_pins_uri_revision_fingerprint_and_cloud_object(self):
        sha = self.rating_revision()
        def pin():
            return self.db.execute(PIN,("7",)).fetchone()
        initial = pin()
        self.assertEqual(initial,(CANON,128,41,sha,"a","/image",44,CHECKSUM))
        for change in ("UPDATE images SET uri='other'",
                       "UPDATE images SET modified_at_ms=42", "UPDATE images SET last_modified_ms=42",
                       "UPDATE images SET size_bytes=129",
                       "UPDATE fusion_image_fingerprints SET sha256='other'",
                       "UPDATE fusion_image_fingerprints SET source_size_bytes=129",
                       "UPDATE nexus_artwork_catalog_bindings SET remote_id=45",
                       "UPDATE nexus_artwork_catalog_bindings SET path='/moved'",
                       "UPDATE nexus_artwork_catalog_bindings SET checksum='other'",
                       "DELETE FROM nexus_artwork_catalog_bindings"):
            self.db.execute("SAVEPOINT old")
            self.db.execute(change)
            self.assertNotEqual(pin(),initial,change)
            self.db.execute("ROLLBACK TO old")
            self.db.execute("RELEASE old")

    def test_no_profile_and_real_zero_are_not_loss_of_access(self):
        sha = self.rating_revision()
        def manual():
            return self.db.execute(MANUAL, ("7",)).fetchone()
        def fingerprint():
            return self.db.execute(FINGERPRINT, ("7",CANON,sha)).fetchone()
        self.assertEqual(manual(),(None,None))
        record = '{"precision_overall_set":true,"precision_overall_score":0}'
        self.db.execute("INSERT INTO fusion_image_profiles(image_id,rating,metadata_json) VALUES(7,0,?)",(record,))
        self.assertEqual(manual(),(0,record))
        self.assertEqual(fingerprint(),(1,))
        self.db.execute("INSERT INTO nexus_artwork_catalog_roots VALUES('ancestor','a','/')")
        for change in ("UPDATE nexus_artwork_catalog_accounts SET authorized=0",
                       "UPDATE nexus_artwork_catalog_bindings SET authorized=0",
                       "UPDATE nexus_artwork_catalog_bindings SET conflicted=1",
                       "UPDATE images SET active=0", "INSERT INTO library_folders VALUES('root',0)",
                       "INSERT INTO library_folders VALUES('ancestor',0)"):
            self.db.execute("SAVEPOINT access")
            self.db.execute(change)
            self.assertIsNone(self.db.execute(PIN,("7",)).fetchone(),change)
            self.assertIsNone(manual(),change)
            self.assertIsNone(fingerprint(),change)
            self.db.execute("ROLLBACK TO access")
            self.db.execute("RELEASE access")
        self.assertEqual(manual(),(0,record))

    def test_dimension_and_preview_cannot_overwrite_a_newer_profile(self):
        body = RUNTIME.split("private fun updateRatingMetadata(",1)[1].split("fun setImageTags(",1)[0]
        where = re.search(r'"(image_id=\? AND COALESCE\(metadata_json,.*?\)=\?)"',body).group(1)
        update = "UPDATE fusion_image_profiles SET metadata_json=? WHERE " + where
        original = '{"precision_overall_set":true}'
        fresh = '{"precision_overall_set":true,"recognition":"current"}'
        edit = '{"precision_overall_set":true,"recognition":"current","rating_dimensions_v2":{"impact":0}}'
        self.db.execute("INSERT INTO fusion_image_profiles(image_id,rating,metadata_json) VALUES(7,92,?)",(original,))
        self.db.commit()
        # The refresh commits on a different connection after the editor took its snapshot.
        other = sqlite3.connect(self.path)
        self.addCleanup(other.close)
        other.execute("UPDATE fusion_image_profiles SET metadata_json=? WHERE image_id=7",(fresh,))
        other.commit()
        self.assertEqual(self.db.execute(update,(edit,"7",original)).rowcount,0)
        self.assertEqual(self.db.execute(MANUAL,("7",)).fetchone(),(92,fresh))
        self.assertEqual(self.db.execute(update,(edit,"7",fresh)).rowcount,1)
        self.db.commit()
        self.assertEqual(other.execute(MANUAL,("7",)).fetchone(),(92,edit))
        self.assertIn("updateRatingMetadata(imageId,expected,previous,json,true,key,score)",body)
        full_read=RUNTIME.split("fun artworkRating(",1)[1].split("fun lowRatingDeletionSuggestions(",1)[0]
        self.assertIn("check(profile()==snapshot)",full_read)
        self.assertIn("updateRatingMetadata(imageId,pinned,snapshot.metadata,json,false)",full_read)
        self.assertLess(body.index("db.beginTransaction()"),body.index("nexusRatingSource(imageId)!=expected"))
        self.assertLess(body.index("nexusRatingSource(imageId)!=expected"),body.index("db.update("))

    def test_stale_or_out_of_scope_cannot_read_or_confirm_write(self):
        for field, changed in enumerate(("other","/other","45","cd"*16)):
            identity=list(IDENTITY)
            identity[field]=changed
            self.assertIsNone(self.read(identity))
            self.assertIsNone(self.db.execute(MATCH,("7",CANON,"128",*identity)).fetchone())
        self.assertIsNone(self.read(size="127"))
        for sql in ("UPDATE nexus_artwork_catalog_accounts SET authorized=0",
                    "UPDATE nexus_artwork_catalog_bindings SET conflicted=1",
                    "UPDATE images SET active=0", "INSERT INTO library_folders VALUES('root',0)"):
            self.db.execute("SAVEPOINT revoked")
            self.db.execute(sql)
            self.assertIsNone(self.read())
            self.assertIsNone(self.db.execute(MATCH,("7",CANON,"128",*IDENTITY)).fetchone())
            self.db.execute("ROLLBACK TO revoked")
            self.db.execute("RELEASE revoked")

if __name__ == "__main__":
    unittest.main()
