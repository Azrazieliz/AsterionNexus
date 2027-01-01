package com.asterion.nexus;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import com.ailm.android.runtime.PersonalRating;
import com.openlocal.office.core.FgFilenameSearch;
import com.openlocal.office.core.FgTeraboxClient;
import com.openlocal.office.core.FgTeraboxDocumentsProvider;
import java.io.*;
import java.util.*;

/** Canonical local-original registry. Physical bytes are never overwritten or moved from donors. */
public final class NexusRegistry {
    private final Context app;
    private final File privateRoot;
    private static final String DB_NAME="nexus_registry_v1.sqlite";
    private static final Set<String> CLOUD_OUTPUTS=Set.of("nexus-artwork","nexus-animation","nexus-sound",
        "nexus-geometry","nexus-writing","nexus-assembly","nexus-video-edit","nexus-derivative","office-edit","pdf-edit");
    private static final String CLOUD_OUTPUT_SQL="'nexus-artwork','nexus-animation','nexus-sound','nexus-geometry','nexus-writing',"+
        "'nexus-assembly','nexus-video-edit','nexus-derivative','office-edit','pdf-edit'";
    public static boolean cloudOutputKind(String kind){return CLOUD_OUTPUTS.contains(kind);}

    private static final class Database extends SQLiteOpenHelper {
        Database(Context app){super(app,DB_NAME,null,31);setWriteAheadLoggingEnabled(true);}
        @Override public void onConfigure(SQLiteDatabase db){
            super.onConfigure(db);db.setForeignKeyConstraintsEnabled(true);
            db.setCustomScalarFunction("nexus_fold_name",FgFilenameSearch::fold);
        }
        @Override public void onOpen(SQLiteDatabase db){
            super.onOpen(db);
            boolean sourceLinks=false;
            try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='acquisition_sources'",null)){
                sourceLinks=c.moveToFirst();
            }
            if(!db.isReadOnly()&&!sourceLinks)db.execSQL("CREATE TABLE IF NOT EXISTS acquisition_sources(source_key TEXT NOT NULL CHECK(length(source_key)=64),location_id INTEGER NOT NULL REFERENCES locations(id) ON DELETE CASCADE,sha256 TEXT NOT NULL CHECK(length(sha256)=64),PRIMARY KEY(source_key,location_id))");
            if(!db.isReadOnly())db.execSQL("CREATE TABLE IF NOT EXISTS cloud_object_ratings(account TEXT NOT NULL,fs_id INTEGER NOT NULL,bytes INTEGER NOT NULL,modified INTEGER NOT NULL,md5 TEXT NOT NULL,score INTEGER NOT NULL CHECK(score BETWEEN -101 AND 100),updated_at INTEGER NOT NULL,PRIMARY KEY(account,fs_id,bytes,modified,md5))");
            if(!db.isReadOnly()){createPreferenceEvidence(db);createCloudRatingPolicyDirty(db);createShaRatingPolicyDirty(db);}
            if(!db.isReadOnly()&&!NexusCollectionRevision.installed(db)){
                db.beginTransactionNonExclusive();
                try{
                    if(!NexusCollectionRevision.installed(db)){
                        ensureHistoryMetadata(db);
                        NexusCollectionRevision.install(db);
                    }
                    db.setTransactionSuccessful();
                }finally{db.endTransaction();}
            }
        }
        private void ensureHistoryMetadata(SQLiteDatabase db){
            // Same-version recovery must retain usable Library access even
            // when an older interrupted installation omitted history artifacts.
            createCloudProgress(db);createDeviceProgress(db);
            // Preserve historical hash-only offsets without assigning a source
            // that the previous application never recorded.
            for(String table:new String[]{"playback_progress","reading_progress"}){
                java.util.Set<String> columns=new java.util.HashSet<>();
                try(Cursor c=db.rawQuery("PRAGMA table_info("+table+")",null)){while(c.moveToNext())columns.add(c.getString(1));}
                if(!columns.contains("selected_location"))db.execSQL("ALTER TABLE "+table+" ADD COLUMN selected_location INTEGER CHECK(selected_location IS NULL OR selected_location>0)");
                if(!columns.contains("local_pin"))db.execSQL("ALTER TABLE "+table+" ADD COLUMN local_pin INTEGER NOT NULL DEFAULT 0 CHECK(local_pin IN (0,1) AND (local_pin=0 OR selected_location IS NOT NULL))");
                if(!columns.contains("local_receipt"))db.execSQL("ALTER TABLE "+table+" ADD COLUMN local_receipt INTEGER NOT NULL DEFAULT 0 CHECK(local_receipt IN (0,1) AND (local_receipt=0 OR (selected_location IS NOT NULL AND local_pin=0)))");
                // Preserve the original page and chapter counts. Earlier
                // readers did not record how much of the last page remained.
                if(table.equals("reading_progress")&&!columns.contains("remaining_scroll"))
                    db.execSQL("ALTER TABLE reading_progress ADD COLUMN remaining_scroll INTEGER NOT NULL DEFAULT 0 CHECK(remaining_scroll IN (0,1))");
            }
            for(String table:new String[]{"cloud_progress","device_progress"}){
                java.util.Set<String> columns=new java.util.HashSet<>();
                try(Cursor c=db.rawQuery("PRAGMA table_info("+table+")",null)){while(c.moveToNext())columns.add(c.getString(1));}
                if(!columns.contains("source_bytes"))db.execSQL("ALTER TABLE "+table+" ADD COLUMN source_bytes INTEGER");
                if(!columns.contains("source_modified"))db.execSQL("ALTER TABLE "+table+" ADD COLUMN source_modified INTEGER");
                if(!columns.contains("remaining_scroll"))
                    db.execSQL("ALTER TABLE "+table+" ADD COLUMN remaining_scroll INTEGER NOT NULL DEFAULT 0 CHECK(remaining_scroll IN (0,1))");
            }
        }
        @Override public void onCreate(SQLiteDatabase db){
            db.execSQL("CREATE TABLE originals(sha256 TEXT PRIMARY KEY,byte_length INTEGER NOT NULL CHECK(byte_length>0),mime TEXT NOT NULL,verified_at INTEGER NOT NULL)");
            db.execSQL("CREATE TABLE locations(id INTEGER PRIMARY KEY AUTOINCREMENT,sha256 TEXT NOT NULL REFERENCES originals(sha256),source_kind TEXT NOT NULL,account_key TEXT NOT NULL,origin_key TEXT NOT NULL,display_name TEXT NOT NULL,created_at INTEGER NOT NULL,UNIQUE(sha256,source_kind,account_key,origin_key))");
            db.execSQL("CREATE INDEX idx_nexus_library_names ON locations(display_name COLLATE NOCASE)");
            db.execSQL("CREATE INDEX idx_nexus_library_sources ON locations(source_kind,account_key)");
            db.execSQL("CREATE TABLE jobs(job_key TEXT PRIMARY KEY,stage TEXT NOT NULL,received INTEGER NOT NULL DEFAULT 0,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,error_code TEXT)");
            createFileRatings(db);createRemoteLocations(db);createCollections(db);createEvictions(db);createPlayback(db);createBookmarks(db);createCloudProofs(db);createPublicationStaging(db);createCloudProgress(db);createOrganizationReview(db);createCleanupAttempts(db);createGalleryRoutes(db);createDeviceProgress(db);createDeviceContentProofs(db);createPreferenceEvidence(db);createPdfSourceReceipts(db);NexusRelationRevision.install(db);NexusRegistryInventoryRevision.install(db);NexusCorpusProofRevision.install(db);createRecognitionReviews(db);createCloudRatingPolicyDirty(db);createShaRatingPolicyDirty(db);
        }
        private void createRecognitionReviews(SQLiteDatabase db){
            // Owner observations only, never a new taxonomy, canonical
            // writer, rating, tag or implied learning authorization.
            db.execSQL("CREATE TABLE IF NOT EXISTS native_recognition_reviews(id INTEGER PRIMARY KEY AUTOINCREMENT,event_id TEXT NOT NULL UNIQUE,source_key TEXT NOT NULL CHECK(length(source_key)=64),source_sha TEXT NOT NULL CHECK(length(source_sha)=64),source_bytes INTEGER NOT NULL CHECK(source_bytes>0),source_revision TEXT NOT NULL DEFAULT '',record_json TEXT NOT NULL,created_at INTEGER NOT NULL)");
            // Preserve any intermediate review history. A historical hash
            // cannot be rebound to a different source or a new revision.
            boolean revision=false;
            try(Cursor c=db.rawQuery("PRAGMA table_info(native_recognition_reviews)",null)){
                while(c.moveToNext())if("source_revision".equals(c.getString(1)))revision=true;
            }
            if(!revision)db.execSQL("ALTER TABLE native_recognition_reviews ADD COLUMN source_revision TEXT NOT NULL DEFAULT ''");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_native_recognition_reviews_source ON native_recognition_reviews(source_key,source_sha,source_bytes,id)");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_native_recognition_review_revision ON native_recognition_reviews(source_key,source_revision,source_bytes,source_sha)");
            // Locators only. Native durable journal owns execution state.
            db.execSQL("CREATE TABLE IF NOT EXISTS native_reinspection_links(task_id TEXT PRIMARY KEY,source_key TEXT NOT NULL,source_sha TEXT NOT NULL,source_bytes INTEGER NOT NULL CHECK(source_bytes>0),namespace TEXT NOT NULL,revision TEXT NOT NULL,receipt_json TEXT NOT NULL,created_at INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_native_reinspection_source ON native_reinspection_links(source_key,source_sha,source_bytes,namespace,revision,created_at)");
        }
        private void createOrganizationReview(SQLiteDatabase db){
            db.execSQL("CREATE TABLE IF NOT EXISTS organization_review(account TEXT NOT NULL,path TEXT NOT NULL,fs_id INTEGER NOT NULL,bytes INTEGER NOT NULL,reason TEXT NOT NULL,proposed_folder TEXT NOT NULL,state TEXT NOT NULL DEFAULT 'pending',updated_at INTEGER NOT NULL,PRIMARY KEY(account,path))");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_organization_review_pending ON organization_review(state,updated_at,account)");
        }
        private void createPreferenceEvidence(SQLiteDatabase db){
            boolean schema=false;
            try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='preference_schema_state'",null)){schema=c.moveToFirst();}
            if(schema){try(Cursor c=db.rawQuery("SELECT 1 FROM preference_schema_state WHERE version=8",null)){if(c.moveToFirst())return;}}
            else db.execSQL("CREATE TABLE IF NOT EXISTS preference_schema_state(version INTEGER PRIMARY KEY)");
            createDeviceContentProofs(db);
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_owner_events(id INTEGER PRIMARY KEY AUTOINCREMENT,sha256 TEXT NOT NULL,score INTEGER NOT NULL CHECK(score BETWEEN -101 AND 100),observed_at INTEGER NOT NULL,retry_after INTEGER NOT NULL DEFAULT 0,UNIQUE(sha256,observed_at,score))");
            boolean retry=false;
            try(Cursor c=db.rawQuery("PRAGMA table_info(preference_owner_events)",null)){
                while(c.moveToNext())if("retry_after".equals(c.getString(1)))retry=true;
            }
            if(!retry)db.execSQL("ALTER TABLE preference_owner_events ADD COLUMN retry_after INTEGER NOT NULL DEFAULT 0");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_rating_clock(sha256 TEXT PRIMARY KEY,score INTEGER NOT NULL,observed_at INTEGER NOT NULL)");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_nonmedia_ratings(sha256 TEXT PRIMARY KEY)");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_rating_ingress_state(name TEXT PRIMARY KEY,cursor TEXT NOT NULL)");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_unresolved_ratings(sha256 TEXT PRIMARY KEY,score INTEGER NOT NULL,observed_at INTEGER NOT NULL,retry_after INTEGER NOT NULL DEFAULT 0)");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_library_candidates(sha TEXT PRIMARY KEY,domain TEXT NOT NULL,descriptor TEXT NOT NULL,dependency_revision INTEGER NOT NULL,score INTEGER,estimate_json TEXT,uncertain INTEGER NOT NULL DEFAULT 1)");
            boolean uncertainty=false;
            try(Cursor c=db.rawQuery("PRAGMA table_info(preference_library_candidates)",null)){
                while(c.moveToNext())if("uncertain".equals(c.getString(1)))uncertainty=true;
            }
            if(!uncertainty)db.execSQL("ALTER TABLE preference_library_candidates ADD COLUMN uncertain INTEGER NOT NULL DEFAULT 1");
            db.execSQL("CREATE INDEX IF NOT EXISTS preference_library_uncertainty ON preference_library_candidates(domain,uncertain,sha)");
            db.execSQL("CREATE INDEX IF NOT EXISTS preference_library_score ON preference_library_candidates(domain,score,sha)");
            db.execSQL("CREATE INDEX IF NOT EXISTS preference_library_domains ON preference_library_candidates(domain)");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_library_terms(sha TEXT NOT NULL,domain TEXT NOT NULL,term TEXT NOT NULL,PRIMARY KEY(sha,domain,term))");
            db.execSQL("CREATE INDEX IF NOT EXISTS preference_library_dependency ON preference_library_terms(domain,term,sha)");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_library_dirty(revision INTEGER PRIMARY KEY AUTOINCREMENT,sha TEXT NOT NULL UNIQUE,retry_after INTEGER NOT NULL DEFAULT 0)");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_library_cursor(name TEXT PRIMARY KEY,cursor TEXT NOT NULL)");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_library_change_cursor(domain TEXT PRIMARY KEY,completed INTEGER NOT NULL,target INTEGER NOT NULL,after_term TEXT NOT NULL)");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_library_fanout(domain TEXT NOT NULL,term TEXT NOT NULL,revision INTEGER NOT NULL,last_sha TEXT NOT NULL,pending_revision INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(domain,term))");
            boolean pendingFanout=false;
            try(Cursor c=db.rawQuery("PRAGMA table_info(preference_library_fanout)",null)){
                while(c.moveToNext())if("pending_revision".equals(c.getString(1)))pendingFanout=true;
            }
            if(!pendingFanout)db.execSQL("ALTER TABLE preference_library_fanout ADD COLUMN pending_revision INTEGER NOT NULL DEFAULT 0");
            for(String table:new String[]{"originals","device_content_proofs"}){
                db.execSQL("CREATE TRIGGER IF NOT EXISTS pref_library_"+table+"_insert AFTER INSERT ON "+table+
                    " WHEN NEW.mime NOT LIKE 'image/%' BEGIN INSERT OR REPLACE INTO preference_library_dirty(sha) VALUES(NEW.sha256); END");
                db.execSQL("CREATE TRIGGER IF NOT EXISTS pref_library_"+table+"_update AFTER UPDATE OF sha256,mime ON "+table+
                    " WHEN OLD.sha256 IS NOT NEW.sha256 OR OLD.mime IS NOT NEW.mime BEGIN "+
                    "INSERT OR REPLACE INTO preference_library_dirty(sha) VALUES(OLD.sha256);"+
                    "INSERT OR REPLACE INTO preference_library_dirty(sha) VALUES(NEW.sha256); END");
                db.execSQL("CREATE TRIGGER IF NOT EXISTS pref_library_"+table+"_delete AFTER DELETE ON "+table+
                    " BEGIN INSERT OR REPLACE INTO preference_library_dirty(sha) VALUES(OLD.sha256); END");
            }
            // A verified remote move/path reclassification can change a
            // previously rated nonvisual work's factual domain. Track the
            // affected originals, not every file in every destination.
            // The ordinary registration uses INSERT OR REPLACE. Inspect the
            // predecessor before replacement so re-verifying the same path
            // does not generate another entire descriptor projection.
            db.execSQL("CREATE TRIGGER IF NOT EXISTS pref_library_location_insert BEFORE INSERT ON remote_locations "+
                "WHEN NEW.verified_at>0 AND NOT EXISTS(SELECT 1 FROM remote_locations r WHERE r.account=NEW.account "+
                "AND r.fs_id=NEW.fs_id AND r.sha256=NEW.sha256 AND r.path=NEW.path AND r.verified_at>0) "+
                "BEGIN INSERT OR REPLACE INTO preference_library_dirty(sha) SELECT sha256 FROM remote_locations WHERE account=NEW.account AND fs_id=NEW.fs_id AND sha256<>NEW.sha256 AND verified_at>0; "+
                "INSERT OR REPLACE INTO preference_library_dirty(sha) VALUES(NEW.sha256); END");
            db.execSQL("CREATE TRIGGER IF NOT EXISTS pref_library_location_update AFTER UPDATE OF sha256,account,path,verified_at ON remote_locations "+
                "WHEN OLD.sha256 IS NOT NEW.sha256 OR OLD.account IS NOT NEW.account OR OLD.path IS NOT NEW.path OR (OLD.verified_at>0) IS NOT (NEW.verified_at>0) "+
                "BEGIN INSERT OR REPLACE INTO preference_library_dirty(sha) VALUES(OLD.sha256); "+
                "INSERT OR REPLACE INTO preference_library_dirty(sha) VALUES(NEW.sha256); END");
            db.execSQL("CREATE TRIGGER IF NOT EXISTS pref_library_location_delete AFTER DELETE ON remote_locations "+
                "WHEN OLD.verified_at>0 BEGIN INSERT OR REPLACE INTO preference_library_dirty(sha) VALUES(OLD.sha256); END");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_acoustic_pending(sha TEXT PRIMARY KEY,observed_at INTEGER NOT NULL,retry_after INTEGER NOT NULL DEFAULT 0)");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_cloud_owner_events(id INTEGER PRIMARY KEY AUTOINCREMENT,source_key TEXT NOT NULL,score INTEGER NOT NULL CHECK(score BETWEEN -101 AND 100),observed_at INTEGER NOT NULL,retry_after INTEGER NOT NULL DEFAULT 0,UNIQUE(source_key,score,observed_at))");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_cloud_aliases(source_key TEXT PRIMARY KEY,event_id TEXT NOT NULL,observed_at INTEGER NOT NULL)");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_cloud_resolutions(source_key TEXT PRIMARY KEY,sha TEXT NOT NULL)");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_cloud_history_cursor(singleton INTEGER PRIMARY KEY CHECK(singleton=1),account TEXT NOT NULL,fs_id INTEGER NOT NULL,bytes INTEGER NOT NULL,modified INTEGER NOT NULL,md5 TEXT NOT NULL,done INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX IF NOT EXISTS preference_cloud_resolved_sha ON preference_cloud_resolutions(sha,source_key)");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_migrated_exact_events(sha TEXT NOT NULL,score INTEGER NOT NULL,observed_at INTEGER NOT NULL,PRIMARY KEY(sha,score,observed_at))");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_library_study_cursor(domain TEXT PRIMARY KEY,cursor TEXT NOT NULL)");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_rating_source_mime(sha TEXT NOT NULL,mime TEXT NOT NULL,PRIMARY KEY(sha,mime))");
            // Exact availability is an observation about custody, not taste. A
            // separate revision token survives a racing projection or restart.
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_original_available(revision INTEGER PRIMARY KEY AUTOINCREMENT,sha TEXT NOT NULL UNIQUE,retry_after INTEGER NOT NULL DEFAULT 0)");
            db.execSQL("INSERT OR REPLACE INTO preference_schema_state(version) VALUES(8)");
        }
        private void createFileRatings(SQLiteDatabase db){
            db.execSQL("CREATE TABLE IF NOT EXISTS file_ratings(sha256 TEXT PRIMARY KEY CHECK(length(sha256)=64),score INTEGER NOT NULL CHECK(score BETWEEN -100 AND 100),updated_at INTEGER NOT NULL)");
        }
        private void createRemoteLocations(SQLiteDatabase db){
            db.execSQL("CREATE TABLE IF NOT EXISTS remote_locations(account TEXT NOT NULL,fs_id INTEGER NOT NULL CHECK(fs_id>0),path TEXT NOT NULL,bytes INTEGER NOT NULL CHECK(bytes>0),remote_md5 TEXT NOT NULL DEFAULT '',sha256 TEXT NOT NULL REFERENCES originals(sha256),pinned INTEGER NOT NULL DEFAULT 0 CHECK(pinned IN (0,1)),verified_at INTEGER NOT NULL,PRIMARY KEY(account,fs_id))");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_nexus_remote_sha ON remote_locations(sha256,account)");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_nexus_remote_path ON remote_locations(account,path)");
            db.execSQL("CREATE TABLE IF NOT EXISTS content_relations(output_sha TEXT NOT NULL REFERENCES originals(sha256),source_sha TEXT NOT NULL REFERENCES originals(sha256),kind TEXT NOT NULL,operation TEXT NOT NULL,created_at INTEGER NOT NULL,PRIMARY KEY(output_sha,source_sha,kind,operation))");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_content_relation_source ON content_relations(source_sha,output_sha)");
        }
        private void createCollections(SQLiteDatabase db){
            // Collection definitions remain in Fusion. This extension holds
            // only non-Fusion content membership and SHA-based progress.
            db.execSQL("CREATE TABLE IF NOT EXISTS collection_members(collection_id TEXT NOT NULL,sha256 TEXT NOT NULL REFERENCES originals(sha256),added_at INTEGER NOT NULL,selected_location INTEGER CHECK(selected_location IS NULL OR selected_location>0),PRIMARY KEY(collection_id,sha256))");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_collection_member_sha ON collection_members(sha256,collection_id)");
            db.execSQL("CREATE TABLE IF NOT EXISTS reading_progress(sha256 TEXT PRIMARY KEY REFERENCES originals(sha256),position INTEGER NOT NULL,total INTEGER NOT NULL,updated_at INTEGER NOT NULL,CHECK(position>=0 AND total>0 AND position<total))");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_reading_progress_recent ON reading_progress(updated_at DESC)");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_nexus_rating_score ON file_ratings(score,sha256)");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_nexus_locations_sha ON locations(sha256,id)");
        }
        private void createEvictions(SQLiteDatabase db){
            db.execSQL("CREATE TABLE IF NOT EXISTS local_evictions(sha256 TEXT PRIMARY KEY REFERENCES originals(sha256),account TEXT NOT NULL,fs_id INTEGER NOT NULL,remote_md5 TEXT NOT NULL,bytes INTEGER NOT NULL,verified_at INTEGER NOT NULL,state TEXT NOT NULL CHECK(state IN ('PREPARED','EVICTED')))");
        }
        @Override public void onUpgrade(SQLiteDatabase db,int old,int current){
            if(old<1||current!=31||old>=current)throw new IllegalStateException("Unsupported Nexus registry migration");
            if(old==30){createShaRatingPolicyDirty(db);return;}
            if(old==29){createCloudRatingPolicyDirty(db);createShaRatingPolicyDirty(db);return;}
            if(old==28){resetObsoleteRatings(db);createCloudRatingPolicyDirty(db);createShaRatingPolicyDirty(db);return;}
            if(old==1)createFileRatings(db);
            if(old<3)createRemoteLocations(db);
            else db.execSQL("CREATE INDEX IF NOT EXISTS idx_content_relation_source ON content_relations(source_sha,output_sha)");
            if(old<4)createCollections(db);
            createEvictions(db);createPlayback(db);createBookmarks(db);createCloudProofs(db);createPublicationStaging(db);createCloudProgress(db);createOrganizationReview(db);createCleanupAttempts(db);createGalleryRoutes(db);createDeviceProgress(db);createDeviceContentProofs(db);createPdfSourceReceipts(db);NexusRelationRevision.install(db);NexusRegistryInventoryRevision.install(db);NexusCorpusProofRevision.install(db);createRecognitionReviews(db);
            // Old automatic Library derivatives were not explicitly pinned.
            // Classify only exclusive automatic output custody; preserve all
            // independently imported/device-owned or explicitly pinned bytes.
            db.execSQL("INSERT OR IGNORE INTO publication_staging(sha256) SELECT DISTINCT l.sha256 FROM locations l "+
                "WHERE l.source_kind IN ("+CLOUD_OUTPUT_SQL+") "+
                "AND NOT EXISTS(SELECT 1 FROM locations independent WHERE independent.sha256=l.sha256 "+
                "AND independent.source_kind NOT IN ('cloud-verified',"+CLOUD_OUTPUT_SQL+")) "+
                "AND NOT EXISTS(SELECT 1 FROM remote_locations r WHERE r.sha256=l.sha256 AND r.pinned=1)");
            db.execSQL("INSERT OR IGNORE INTO gallery_route_outbox(location_id,queued_at) SELECT l.id,0 FROM locations l "+
                "JOIN publication_staging s ON s.sha256=l.sha256 WHERE l.source_kind IN ("+CLOUD_OUTPUT_SQL+") "+
                "AND NOT EXISTS(SELECT 1 FROM local_evictions e WHERE e.sha256=l.sha256 AND e.state='EVICTED')");
            resetObsoleteRatings(db);
            createCloudRatingPolicyDirty(db);createShaRatingPolicyDirty(db);
        }
        /** One versioned, transactional reset: no old label is reinterpreted
         * as a signed appreciation. Preserve exact originals, memberships,
         * reading progress and other factual evidence. */
        private void resetObsoleteRatings(SQLiteDatabase db){
            // Any incomplete additive policy ledger from a previously
            // interrupted legacy upgrade cannot become signed evidence.
            for(String trigger:new String[]{"cloud_rating_policy_proof_insert","cloud_rating_policy_proof_update","cloud_rating_policy_rating_insert","cloud_rating_policy_rating_update","cloud_rating_policy_rating_delete"})
                db.execSQL("DROP TRIGGER IF EXISTS "+trigger);
            db.execSQL("DROP TABLE IF EXISTS cloud_rating_policy_dirty");
            for(String table:new String[]{"file_ratings","cloud_object_ratings","preference_owner_events","preference_cloud_owner_events"})
                db.execSQL("DROP TABLE IF EXISTS "+table);
            createFileRatings(db);
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_nexus_rating_score ON file_ratings(score,sha256)");
            db.execSQL("CREATE TABLE IF NOT EXISTS cloud_object_ratings(account TEXT NOT NULL,fs_id INTEGER NOT NULL,bytes INTEGER NOT NULL,modified INTEGER NOT NULL,md5 TEXT NOT NULL,score INTEGER NOT NULL CHECK(score BETWEEN -101 AND 100),updated_at INTEGER NOT NULL,PRIMARY KEY(account,fs_id,bytes,modified,md5))");
            db.execSQL("CREATE TABLE IF NOT EXISTS preference_schema_state(version INTEGER PRIMARY KEY)");
            db.execSQL("DELETE FROM preference_schema_state WHERE version=8");
            createPreferenceEvidence(db);
            for(String table:new String[]{"preference_rating_clock","preference_nonmedia_ratings","preference_rating_ingress_state",
                "preference_unresolved_ratings","preference_cloud_aliases","preference_cloud_history_cursor",
                "preference_migrated_exact_events","preference_library_change_cursor","preference_library_fanout",
                "preference_library_study_cursor","preference_acoustic_pending"})
                db.execSQL("DELETE FROM "+table);
            // Retain descriptors/dependency edges; withdraw only forecasts.
            db.execSQL("UPDATE preference_library_candidates SET score=NULL,estimate_json=NULL,uncertain=1,dependency_revision=-1");
            NexusCollectionRevision.install(db);
            db.execSQL("UPDATE collection_view_revision SET revision=revision+1 WHERE id=1");
        }
        /** Exact pre-SHA rating changes are transactional work, not a
         * reason to rescan the entire historical rating table. A later
         * event replaces only the same five-field revision with a new
         * sequence; a racing old acknowledgement cannot consume it.
         * Initial policy/migration coverage remains the worker's keyset. */
        private void createCloudRatingPolicyDirty(SQLiteDatabase db){
            db.execSQL("CREATE TABLE IF NOT EXISTS cloud_object_ratings(account TEXT NOT NULL,fs_id INTEGER NOT NULL,bytes INTEGER NOT NULL,modified INTEGER NOT NULL,md5 TEXT NOT NULL,score INTEGER NOT NULL CHECK(score BETWEEN -101 AND 100),updated_at INTEGER NOT NULL,PRIMARY KEY(account,fs_id,bytes,modified,md5))");
            db.execSQL("CREATE TABLE IF NOT EXISTS cloud_rating_policy_dirty(sequence INTEGER PRIMARY KEY AUTOINCREMENT,account TEXT NOT NULL,fs_id INTEGER NOT NULL CHECK(fs_id>0),bytes INTEGER NOT NULL CHECK(bytes>0),modified INTEGER NOT NULL CHECK(modified>0),md5 TEXT NOT NULL,retry_after INTEGER NOT NULL DEFAULT 0,UNIQUE(account,fs_id,bytes,modified,md5))");
            db.execSQL("CREATE INDEX IF NOT EXISTS cloud_rating_policy_due ON cloud_rating_policy_dirty(retry_after,sequence)");
            String fields="account,fs_id,bytes,modified,md5";
            String oldKey="account=OLD.account AND fs_id=OLD.fs_id AND bytes=OLD.bytes AND modified=OLD.modified AND md5=OLD.md5";
            String newKey="account=NEW.account AND fs_id=NEW.fs_id AND bytes=NEW.bytes AND modified=NEW.modified AND md5=NEW.md5";
            String oldValues="OLD.account,OLD.fs_id,OLD.bytes,OLD.modified,OLD.md5";
            String newValues="NEW.account,NEW.fs_id,NEW.bytes,NEW.modified,NEW.md5";
            String same="OLD.account IS NEW.account AND OLD.fs_id IS NEW.fs_id AND OLD.bytes IS NEW.bytes AND OLD.modified IS NEW.modified AND OLD.md5 IS NEW.md5";
            db.execSQL("CREATE TRIGGER IF NOT EXISTS cloud_rating_policy_rating_insert AFTER INSERT ON cloud_object_ratings BEGIN "+
                "DELETE FROM cloud_rating_policy_dirty WHERE "+newKey+"; INSERT INTO cloud_rating_policy_dirty("+fields+") VALUES("+newValues+"); END");
            db.execSQL("CREATE TRIGGER IF NOT EXISTS cloud_rating_policy_rating_update AFTER UPDATE ON cloud_object_ratings "+
                "WHEN NOT ("+same+") OR OLD.score IS NOT NEW.score OR OLD.updated_at IS NOT NEW.updated_at BEGIN "+
                "DELETE FROM cloud_rating_policy_dirty WHERE "+oldKey+"; INSERT INTO cloud_rating_policy_dirty("+fields+") VALUES("+oldValues+"); "+
                "DELETE FROM cloud_rating_policy_dirty WHERE "+newKey+"; INSERT INTO cloud_rating_policy_dirty("+fields+") VALUES("+newValues+"); END");
            db.execSQL("CREATE TRIGGER IF NOT EXISTS cloud_rating_policy_rating_delete AFTER DELETE ON cloud_object_ratings BEGIN "+
                "DELETE FROM cloud_rating_policy_dirty WHERE "+oldKey+"; INSERT INTO cloud_rating_policy_dirty("+fields+") VALUES("+oldValues+"); END");
            // A proof arrival can enable resolution of an already rated
            // exact revision. The proof table has no modification clock;
            // nominate only existing rated matching content revisions for
            // subsequent exact live revalidation, never manufacture a pin.
            // Identical re-verification is not another dirty event.
            String proofMatch="account=NEW.account AND fs_id=NEW.fs_id AND bytes=NEW.bytes AND md5=NEW.md5";
            String affected="DELETE FROM cloud_rating_policy_dirty WHERE "+proofMatch+
                " AND EXISTS(SELECT 1 FROM cloud_object_ratings r WHERE r.account=cloud_rating_policy_dirty.account AND r.fs_id=cloud_rating_policy_dirty.fs_id "+
                "AND r.bytes=cloud_rating_policy_dirty.bytes AND r.modified=cloud_rating_policy_dirty.modified AND r.md5=cloud_rating_policy_dirty.md5); "+
                "INSERT INTO cloud_rating_policy_dirty("+fields+") SELECT "+fields+" FROM cloud_object_ratings WHERE "+proofMatch+";";
            db.execSQL("CREATE TRIGGER IF NOT EXISTS cloud_rating_policy_proof_insert BEFORE INSERT ON remote_content_proofs "+
                "WHEN NOT EXISTS(SELECT 1 FROM remote_content_proofs p WHERE p.account=NEW.account AND p.fs_id=NEW.fs_id AND p.bytes=NEW.bytes "+
                "AND p.sha256=NEW.sha256 AND p.md5=NEW.md5 AND (p.verified_at>0 OR NEW.verified_at=0)) BEGIN "+affected+" END");
            db.execSQL("CREATE TRIGGER IF NOT EXISTS cloud_rating_policy_proof_update AFTER UPDATE OF sha256,bytes,md5,verified_at ON remote_content_proofs "+
                "WHEN OLD.sha256 IS NOT NEW.sha256 OR OLD.bytes IS NOT NEW.bytes OR OLD.md5 IS NOT NEW.md5 OR (OLD.verified_at=0 AND NEW.verified_at>0) "+
                "BEGIN "+affected+" END");
        }
        /** Exact SHA forecast and whole-work rating changes enter policy
         * discovery in the same transaction as the genuine source change.
         * A crash after projection commit must not strand a newly low
         * suggestion until a global calibration/threshold sweep. */
        private void createShaRatingPolicyDirty(SQLiteDatabase db){
            db.execSQL("CREATE TABLE IF NOT EXISTS sha_rating_policy_dirty(sequence INTEGER PRIMARY KEY AUTOINCREMENT,sha TEXT NOT NULL UNIQUE CHECK(length(sha)=64),retry_after INTEGER NOT NULL DEFAULT 0)");
            db.execSQL("CREATE INDEX IF NOT EXISTS sha_rating_policy_due ON sha_rating_policy_dirty(retry_after,sequence)");
            String forecastSame="p.domain IS NEW.domain AND p.descriptor IS NEW.descriptor AND p.dependency_revision IS NEW.dependency_revision AND p.score IS NEW.score AND p.estimate_json IS NEW.estimate_json";
            String changed="OLD.domain IS NOT NEW.domain OR OLD.descriptor IS NOT NEW.descriptor OR OLD.dependency_revision IS NOT NEW.dependency_revision OR OLD.score IS NOT NEW.score OR OLD.estimate_json IS NOT NEW.estimate_json";
            String queueNew="DELETE FROM sha_rating_policy_dirty WHERE sha=NEW.sha; INSERT INTO sha_rating_policy_dirty(sha) VALUES(NEW.sha);";
            // INSERT OR REPLACE is used by ordinary projection. Compare the
            // predecessor before SQLite's replacement, not in AFTER INSERT.
            db.execSQL("CREATE TRIGGER IF NOT EXISTS sha_rating_policy_forecast_insert BEFORE INSERT ON preference_library_candidates "+
                "WHEN NEW.score BETWEEN -100 AND 99 AND NOT EXISTS(SELECT 1 FROM preference_library_candidates p WHERE p.sha=NEW.sha AND "+forecastSame+") BEGIN "+queueNew+" END");
            db.execSQL("CREATE TRIGGER IF NOT EXISTS sha_rating_policy_forecast_update AFTER UPDATE ON preference_library_candidates "+
                "WHEN NEW.score BETWEEN -100 AND 99 AND ("+changed+") BEGIN "+queueNew+" END");
            // The ordinary direct SHA-rating ingress has the same commit /
            // enqueue boundary. A clear can reveal a previously low forecast.
            for(String table:new String[]{"file_ratings","preference_rating_clock"}){
                String time=table.equals("file_ratings")?"updated_at":"observed_at";
                String queue="DELETE FROM sha_rating_policy_dirty WHERE sha=NEW.sha256; INSERT INTO sha_rating_policy_dirty(sha) VALUES(NEW.sha256);";
                db.execSQL("CREATE TRIGGER IF NOT EXISTS sha_rating_policy_"+table+"_insert BEFORE INSERT ON "+table+
                    " WHEN NOT EXISTS(SELECT 1 FROM "+table+" p WHERE p.sha256=NEW.sha256 AND p.score IS NEW.score AND p."+time+" IS NEW."+time+") BEGIN "+queue+" END");
                db.execSQL("CREATE TRIGGER IF NOT EXISTS sha_rating_policy_"+table+"_update AFTER UPDATE ON "+table+
                    " WHEN OLD.score IS NOT NEW.score OR OLD."+time+" IS NOT NEW."+time+" BEGIN "+queue+" END");
            }
        }
        private void createPdfSourceReceipts(SQLiteDatabase db){
            // A converted edition does not invent a registered local copy
            // of the downloaded PDF. Its actual original hash and extent
            // are retained separately, even if the temporary input is gone.
            db.execSQL("CREATE TABLE IF NOT EXISTS pdf_source_receipts(output_sha TEXT NOT NULL REFERENCES originals(sha256),source_sha TEXT NOT NULL CHECK(length(source_sha)=64),source_bytes INTEGER NOT NULL CHECK(source_bytes>0),format TEXT NOT NULL CHECK(format IN ('EPUB','ZIP')),created_at INTEGER NOT NULL,PRIMARY KEY(output_sha,source_sha,source_bytes,format))");
            db.execSQL("CREATE INDEX IF NOT EXISTS pdf_source_input ON pdf_source_receipts(source_sha,output_sha)");
        }
        private void createDeviceContentProofs(SQLiteDatabase db){
            // Source receipts only: no location row pretending a SAF document is a copied local original.
            db.execSQL("CREATE TABLE IF NOT EXISTS device_content_proofs(tree_uri TEXT NOT NULL,document_id TEXT NOT NULL,sha256 TEXT NOT NULL,bytes INTEGER NOT NULL CHECK(bytes>0),modified INTEGER NOT NULL CHECK(modified>0),mime TEXT NOT NULL,display_name TEXT NOT NULL,verified_at INTEGER NOT NULL,PRIMARY KEY(tree_uri,document_id))");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_device_content_sha ON device_content_proofs(sha256)");
        }
        private void createDeviceProgress(SQLiteDatabase db){
            db.execSQL("CREATE TABLE IF NOT EXISTS device_progress(uri TEXT NOT NULL,kind TEXT NOT NULL,identity TEXT NOT NULL,mime TEXT NOT NULL,name TEXT NOT NULL,position INTEGER NOT NULL,total INTEGER NOT NULL,updated_at INTEGER NOT NULL,PRIMARY KEY(uri,kind),CHECK(position>=0 AND position<total))");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_device_progress_recent ON device_progress(kind,updated_at DESC,uri)");
        }
        private void createGalleryRoutes(SQLiteDatabase db){
            db.execSQL("CREATE TABLE IF NOT EXISTS gallery_routes(origin_key TEXT PRIMARY KEY,category TEXT NOT NULL,account_scope TEXT NOT NULL,destination TEXT NOT NULL)");
            // A manually selected destination has an ID before intake. Never
            // promote a historical path-only route to a phone upload.
            db.execSQL("CREATE TABLE IF NOT EXISTS phone_upload_folders(origin_key TEXT PRIMARY KEY REFERENCES gallery_routes(origin_key) ON DELETE CASCADE,browser_scope TEXT NOT NULL,folder_id INTEGER NOT NULL CHECK(folder_id>0))");
            boolean folderColumn=false;
            try(Cursor c=db.rawQuery("PRAGMA table_info(gallery_routes)",null)){
                while(c.moveToNext())if("folder_object".equals(c.getString(1)))folderColumn=true;
            }
            if(!folderColumn)db.execSQL("ALTER TABLE gallery_routes ADD COLUMN folder_object INTEGER CHECK(folder_object IS NULL OR folder_object>0)");
            db.execSQL("CREATE TABLE IF NOT EXISTS adaptive_gallery_folders(origin_key TEXT PRIMARY KEY REFERENCES gallery_routes(origin_key) ON DELETE CASCADE,browser_scope TEXT NOT NULL CHECK(length(browser_scope)=36))");
            db.execSQL("CREATE TABLE IF NOT EXISTS shared_public_video(plan_key TEXT PRIMARY KEY NOT NULL CHECK(length(plan_key)=64),job TEXT UNIQUE NOT NULL,origin_key TEXT UNIQUE NOT NULL REFERENCES gallery_routes(origin_key),seal TEXT NOT NULL,stamp INTEGER NOT NULL CHECK(stamp>0),phase INTEGER NOT NULL DEFAULT 0 CHECK(phase IN(0,1,2)))");
            db.execSQL("CREATE TABLE IF NOT EXISTS video_selection_destinations(location_id INTEGER PRIMARY KEY REFERENCES locations(id) ON DELETE CASCADE,browser_scope TEXT NOT NULL CHECK(length(browser_scope)=36),destination TEXT NOT NULL,folder_object INTEGER NOT NULL CHECK(folder_object>0))");
            db.execSQL("CREATE TABLE IF NOT EXISTS gallery_route_outbox(location_id INTEGER PRIMARY KEY REFERENCES locations(id) ON DELETE CASCADE,queued_at INTEGER NOT NULL DEFAULT 0)");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_gallery_route_outbox_due ON gallery_route_outbox(queued_at,location_id)");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_gallery_route_location ON locations(origin_key,source_kind,account_key,id)");
        }
        private void createCleanupAttempts(SQLiteDatabase db){
            db.execSQL("CREATE TABLE IF NOT EXISTS staging_cleanup(sha256 TEXT PRIMARY KEY REFERENCES originals(sha256),account TEXT NOT NULL,fs_id INTEGER NOT NULL,attempts INTEGER NOT NULL DEFAULT 0,last_error TEXT NOT NULL,updated_at INTEGER NOT NULL,retry_after INTEGER NOT NULL DEFAULT 0)");
        }
        private void createCloudProgress(SQLiteDatabase db){
            db.execSQL("CREATE TABLE IF NOT EXISTS cloud_progress(scope TEXT NOT NULL,kind TEXT NOT NULL,identity TEXT NOT NULL,uri TEXT NOT NULL,mime TEXT NOT NULL,name TEXT NOT NULL,position INTEGER NOT NULL,total INTEGER NOT NULL,updated_at INTEGER NOT NULL,PRIMARY KEY(scope,kind,identity),UNIQUE(scope,kind,uri),CHECK(position>=0 AND position<total))");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_cloud_progress_recent ON cloud_progress(kind,scope,updated_at DESC)");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_playback_progress_recent ON playback_progress(updated_at DESC)");
        }
        private void createPublicationStaging(SQLiteDatabase db){
            db.execSQL("CREATE TABLE IF NOT EXISTS publication_staging(sha256 TEXT PRIMARY KEY REFERENCES originals(sha256))");
        }
        private void createCloudProofs(SQLiteDatabase db){
            db.execSQL("CREATE TABLE IF NOT EXISTS remote_content_proofs(account TEXT NOT NULL,fs_id INTEGER NOT NULL,sha256 TEXT NOT NULL REFERENCES originals(sha256),bytes INTEGER NOT NULL,md5 TEXT NOT NULL,verified_at INTEGER NOT NULL,PRIMARY KEY(account,fs_id))");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_remote_content_sha ON remote_content_proofs(sha256,verified_at)");
        }
        private void createBookmarks(SQLiteDatabase db){
            db.execSQL("CREATE TABLE IF NOT EXISTS reader_bookmarks(sha256 TEXT PRIMARY KEY REFERENCES originals(sha256),chapter INTEGER NOT NULL CHECK(chapter>=0),fraction REAL NOT NULL CHECK(fraction>=0 AND fraction<=1),updated_at INTEGER NOT NULL,legacy_export TEXT,legacy_key TEXT,UNIQUE(legacy_export,legacy_key))");
        }
        private void createPlayback(SQLiteDatabase db){
            db.execSQL("CREATE TABLE IF NOT EXISTS playback_progress(sha256 TEXT PRIMARY KEY REFERENCES originals(sha256),position_ms INTEGER NOT NULL,duration_ms INTEGER NOT NULL,updated_at INTEGER NOT NULL,CHECK(position_ms>=0 AND duration_ms>0 AND position_ms<duration_ms))");
        }
    }
    public static final class Item {
        public final long locationId;
        public final String sha256,displayName,mime,sourceKind,accountKey;
        public final long length;
        // Set by a manual collection page only. Not a media creation/capture date.
        final long membershipAddedAt;
        final boolean boundMembership;
        // The metadata as well as the bytes must still describe the file
        // that was long-pressed. This is a UI selection, not read authority.
        private static final String SELECTION_PREFIX="registered:2:";
        private volatile String selection;
        String registeredSelectionKey(){
            String key=selection;
            if(key==null){
                StringBuilder facts=new StringBuilder().append(length).append(':');
                for(String part:new String[]{sha256,displayName,mime,sourceKind,accountKey})
                    facts.append(part.length()).append(':').append(part);
                selection=key=SELECTION_PREFIX+locationId+":"+NexusOriginalStore.sourceKey(facts.toString());
            }
            return key;
        }
        static long selectionLocation(String key){
            int end=key.lastIndexOf(':');
            int start=SELECTION_PREFIX.length();
            if(!key.startsWith(SELECTION_PREFIX)||end<=start||end-start>19||key.length()!=end+65)
                throw new IllegalArgumentException("Invalid device selection");
            for(int i=end+1;i<key.length();i++){
                char ch=key.charAt(i);
                if(!(ch>='0'&&ch<='9'||ch>='a'&&ch<='f'))
                    throw new IllegalArgumentException("Invalid device selection digest");
            }
            long id=Long.parseLong(key.substring(start,end));
            if(id<=0||!Long.toString(id).equals(key.substring(start,end)))
                throw new IllegalArgumentException("Invalid device selection");
            return id;
        }
        Item(long id,String sha,String name,String mime,String source,String account,long length){
            this(id,sha,name,mime,source,account,length,0L,false);
        }
        Item(long id,String sha,String name,String mime,String source,String account,long length,long addedAt,boolean bound){
            membershipAddedAt=addedAt;boundMembership=bound;
            locationId=id;sha256=sha;displayName=name;this.mime=mime;
            sourceKind=source;accountKey=account;this.length=length;
        }
    }
    public NexusRegistry(Context context){
        app=context.getApplicationContext();
        privateRoot=new File(app.getFilesDir(),"nexus-library");
    }
    /** Navigation locators for generated work belong to this Library.
     * They are NOT originals, corpus permissions, or transferred ownership. */
    SQLiteOpenHelper retainedResultIndex(){return new Database(app);}
    /** Read the installed registry without SQLiteOpenHelper's implicit
     * create/upgrade/onOpen path. An as-yet unused registry has no rows:
     * use its existing schema in transient memory only, never create a second
     * persisted source or claim that a missing installed database was migrated.
     * API 35+ supports transactions on a physically read-only connection.
     * Older Android needs an existing read/write handle for a snapshot read
     * transaction; no CREATE flag or registry mutation is issued here. */
    SQLiteDatabase corpusReadDatabase(){
        File path=app.getDatabasePath(DB_NAME);
        if(!path.isFile()){
            SQLiteDatabase empty=SQLiteDatabase.create(null);
            try{
                Database schema=new Database(app);
                try{schema.onCreate(empty);}finally{schema.close();}
                return empty;
            }catch(RuntimeException failure){empty.close();throw failure;}
        }
        int mode=android.os.Build.VERSION.SDK_INT>=35?SQLiteDatabase.OPEN_READONLY:SQLiteDatabase.OPEN_READWRITE;
        return SQLiteDatabase.openDatabase(path.getPath(),null,mode|SQLiteDatabase.NO_LOCALIZED_COLLATORS);
    }
    static boolean signedRatings(SQLiteDatabase db){return db.getVersion()>=29;}
    /** Reuse already stored exact content for the independently pinned cloud
     * source. No media import, fallback source substitution or new location. */
    File corpusLocalContent(String sha,long extent){
        if(sha==null||!sha.matches("[0-9a-f]{64}")||extent<=0)return null;
        try(SQLiteDatabase db=corpusReadDatabase();Cursor c=db.rawQuery(
            "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE o.sha256=? AND o.byte_length=? AND l.source_kind<>'cloud-verified' AND NOT EXISTS(SELECT 1 FROM publication_staging p WHERE p.sha256=l.sha256) LIMIT 1",
            new String[]{sha,Long.toString(extent)})){
            if(!c.moveToFirst())return null;
            Item item=item(c);
            if(!localPresent(item))return null;
            File file=original(item);
            return file.isFile()&&file.length()==extent?file:null;
        }catch(Exception unavailable){return null;}
    }
    List<String> corpusCollectionIds(){
        try(SQLiteDatabase db=corpusReadDatabase();Cursor c=db.rawQuery(
                "SELECT DISTINCT collection_id FROM collection_members ORDER BY collection_id",null)){
            List<String> ids=new ArrayList<>();
            while(c.moveToNext())ids.add(c.getString(0));
            return ids;
        }
    }
    Item corpusFindLocation(long id,String sha){
        if(id<=0||sha==null||!sha.matches("[0-9a-f]{64}"))return null;
        try(SQLiteDatabase db=corpusReadDatabase();Cursor c=db.rawQuery(
            "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l JOIN originals o ON l.sha256=o.sha256 "+
            "WHERE l.id=? AND l.sha256=? AND l.source_kind<>'cloud-verified' "+
            "AND NOT EXISTS(SELECT 1 FROM publication_staging p WHERE p.sha256=l.sha256)",
            new String[]{Long.toString(id),sha})){
            return c.moveToFirst()?item(c):null;
        }
    }

    /** Exact existing eviction receipt for read-only native corpus access.
     * Do not enter the ordinary registry helper (which can upgrade the
     * database), select a coincidental equal-hash location, or recreate local
     * media. Cloud originals without this backing remain independently
     * accessible through their actual TeraBox collection. */
    RemoteLocation corpusEvictedLocation(Item item){
        if(item==null||localPresent(item))return null;
        try(SQLiteDatabase db=corpusReadDatabase()){return corpusEvictedLocation(db,item);}
    }
    RemoteLocation corpusEvictedLocation(SQLiteDatabase db,Item item){
        if(item==null||localPresent(item))return null;
        return recordedEvictionReadSurvivor(db,item);
    }

    /** Ordinary original reads may follow the already certified eviction
     * survivor even if an interrupted or stale local file still exists.
     * This is not a request to restore, replace, delete or select another
     * equal-hash cloud object. Local-only grants retain their own rules. */
    RemoteLocation recordedEvictionReadSurvivor(Item item){
        if(item==null||"cloud-verified".equals(item.sourceKind)||NexusDeviceEpisodes.KIND.equals(item.sourceKind))return null;
        try(SQLiteDatabase db=corpusReadDatabase()){return recordedEvictionReadSurvivor(db,item);}
    }
    private RemoteLocation recordedEvictionReadSurvivor(SQLiteDatabase db,Item item){
        try(Cursor c=db.rawQuery(
            "SELECT r.account,r.fs_id,r.path,r.bytes,r.remote_md5,r.sha256,r.pinned,r.verified_at "+
            "FROM local_evictions e JOIN remote_locations r ON r.account=e.account AND r.fs_id=e.fs_id "+
            "AND r.sha256=e.sha256 AND r.bytes=e.bytes AND r.remote_md5=e.remote_md5 "+
            "JOIN remote_content_proofs p ON p.account=r.account AND p.fs_id=r.fs_id AND p.sha256=r.sha256 "+
            "AND p.bytes=r.bytes AND p.md5=r.remote_md5 "+
            "WHERE e.sha256=? AND e.bytes=? AND e.state IN ('PREPARED','EVICTED')",
            new String[]{item.sha256,Long.toString(item.length)})){
            if(!c.moveToFirst())return null;
            RemoteLocation survivor=new RemoteLocation(c);
            return c.moveToNext()?null:survivor;
        }
    }

    /** Only the completed scoped streaming verifier may register this proof.
     * Original bytes remain in the granted Android document provider. */
    void registerVerifiedDevice(String tree,String document,String sha,long bytes,long modified,String mime,String name){
        requireRatingIdentity(sha);
        if(tree==null||tree.length()>4096||document==null||document.isEmpty()||document.length()>4096||bytes<=0||modified<=0)
            throw new IllegalArgumentException("Invalid device source receipt");
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            db.beginTransaction();
            try{
                ContentValues row=new ContentValues();
                row.put("tree_uri",tree);row.put("document_id",document);row.put("sha256",sha);
                row.put("bytes",bytes);row.put("modified",modified);
                row.put("mime",canonicalComicMime(name,mime));row.put("display_name",label(name,"Document"));
                row.put("verified_at",System.currentTimeMillis());
                if(db.insertWithOnConflict("device_content_proofs",null,row,SQLiteDatabase.CONFLICT_REPLACE)<0)
                    throw new IllegalStateException("Device receipt was not stored");
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }

    /** Append an explicitly reviewed, exact-source-bound observation.
     * Retries with the same event ID may not replace prior evidence. */
    long appendNativeRecognitionReview(String event,String source,String sha,long bytes,
            String kind,String scope,String identity,String sourceRevision,String record){
        requireRatingIdentity(source);requireRatingIdentity(sha);
        if(event==null||!event.matches("[0-9a-f-]{36}")||bytes<=0||record==null||record.length()>131072||
            !source.equals(NexusNativeReviewEvidence.key(kind,scope,identity))||sourceRevision==null||
            (!sourceRevision.isEmpty()&&!sourceRevision.matches("[0-9a-f]{64}")))
            throw new IllegalArgumentException("Invalid recognition review receipt");
        // Validate the receipt binding as well as the indexed columns.
        try{
            org.json.JSONObject receipt=new org.json.JSONObject(record);
            if(!"nexus.native-recognition-owner-review/1".equals(receipt.getString("schema"))||
                !event.equals(receipt.getString("event"))||!source.equals(receipt.getString("sourceKey"))||
                !sha.equals(receipt.getString("sha256"))||bytes!=receipt.getLong("bytes")||
                !(sourceRevision.isEmpty()?receipt.isNull("sourceRevision"):sourceRevision.equals(receipt.getString("sourceRevision")))||
                !java.util.Set.of("confirm-observation","reject","abstain","propose-candidate","propose-protected-correction","reject-protected-correction","abstain-protected-correction").contains(receipt.getString("choice"))||
                !Boolean.FALSE.equals(receipt.get("canonicalWrite"))||!Boolean.FALSE.equals(receipt.get("independentAcceptance"))||
                !Boolean.FALSE.equals(receipt.get("learningAuthorized")))
                throw new IllegalArgumentException("Invalid noncanonical review receipt binding");
        }catch(org.json.JSONException e){throw new IllegalArgumentException("Invalid recognition review receipt",e);}
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();db.beginTransaction();
            try{
                ContentValues row=new ContentValues();
                row.put("event_id",event);row.put("source_key",source);row.put("source_sha",sha);
                row.put("source_bytes",bytes);row.put("source_revision",sourceRevision);row.put("record_json",record);row.put("created_at",System.currentTimeMillis());
                long inserted=db.insertWithOnConflict("native_recognition_reviews",null,row,SQLiteDatabase.CONFLICT_IGNORE);
                long id;
                try(Cursor c=db.rawQuery("SELECT id,source_key,source_sha,source_bytes,record_json,source_revision FROM native_recognition_reviews WHERE event_id=?",new String[]{event})){
                    if(!c.moveToFirst()||!source.equals(c.getString(1))||!sha.equals(c.getString(2))||bytes!=c.getLong(3)||!record.equals(c.getString(4))||!sourceRevision.equals(c.getString(5)))
                        throw new IllegalStateException("Recognition review event conflict");
                    id=c.getLong(0);
                }
                if(inserted>=0)NexusCorpusProofRevision.noteReview(db,kind,scope,identity,sha);
                db.setTransactionSuccessful();return id;
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }
    /** Preserve the exact locator returned by native reinspection. The
     * host never mirrors status, checkpoint state, or an execution receipt. */
    void retainNativeReinspection(String record){
        try{
            org.json.JSONObject receipt=new org.json.JSONObject(record);
            String task=receipt.getString("task"),source=receipt.getString("sourceKey"),sha=receipt.getString("sha256"),
                namespace=receipt.getString("namespace"),revision=receipt.getString("revision");
            long bytes=receipt.getLong("bytes");
            requireRatingIdentity(source);requireRatingIdentity(sha);
            if(!"nexus.native-reinspection-link/1".equals(receipt.getString("schema"))||
                task.isBlank()||task.length()>256||namespace.isBlank()||!revision.matches("[0-9a-f]{64}")||bytes<=0||
                record.length()>65536||!Boolean.FALSE.equals(receipt.get("canonicalWrite"))||
                !Boolean.FALSE.equals(receipt.get("learningAuthorized")))throw new IllegalArgumentException("Invalid native reinspection locator");
            Database helper=new Database(app);
            try{
                SQLiteDatabase db=helper.getWritableDatabase();db.beginTransaction();
                try{
                    ContentValues row=new ContentValues();
                    row.put("task_id",task);row.put("source_key",source);row.put("source_sha",sha);row.put("source_bytes",bytes);
                    row.put("namespace",namespace);row.put("revision",revision);row.put("receipt_json",record);row.put("created_at",System.currentTimeMillis());
                    db.insertWithOnConflict("native_reinspection_links",null,row,SQLiteDatabase.CONFLICT_IGNORE);
                    try(Cursor c=db.rawQuery("SELECT receipt_json FROM native_reinspection_links WHERE task_id=?",new String[]{task})){
                        if(!c.moveToFirst()||!record.equals(c.getString(0)))throw new IllegalStateException("Native task locator conflict");
                    }
                    db.setTransactionSuccessful();
                }finally{db.endTransaction();}
            }finally{helper.close();}
        }catch(org.json.JSONException e){throw new IllegalArgumentException("Invalid native reinspection locator",e);}
    }
    List<String> nativeReinspectionLinks(String source,String sha,long bytes,String namespace,String revision,String after,int limit){
        requireRatingIdentity(source);requireRatingIdentity(sha);
        if(bytes<=0||limit<1||limit>32||after==null)throw new IllegalArgumentException("Invalid reinspection page");
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery("SELECT receipt_json FROM native_reinspection_links WHERE source_key=? AND source_sha=? AND source_bytes=? AND namespace=? AND revision=? AND task_id>? ORDER BY task_id LIMIT ?",
                new String[]{source,sha,Long.toString(bytes),namespace,revision,after,Integer.toString(limit)})){
            List<String> rows=new ArrayList<>();while(c.moveToNext())rows.add(c.getString(0));return rows;
        }finally{helper.close();}
    }
    List<String> nativeRecognitionReviews(String source,String legacy,String sha,long bytes,long before,int limit){
        requireRatingIdentity(source);requireRatingIdentity(legacy);requireRatingIdentity(sha);
        if(bytes<=0||before<=0||limit<1||limit>32)throw new IllegalArgumentException("Invalid review page");
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery("SELECT id,record_json FROM native_recognition_reviews WHERE source_key IN (?,?) AND source_sha=? AND source_bytes=? AND id<? ORDER BY id DESC LIMIT ?",
                new String[]{source,legacy,sha,Long.toString(bytes),Long.toString(before),Integer.toString(limit)})){
            List<String> result=new ArrayList<>();
            while(c.moveToNext()){
                try{result.add(new org.json.JSONObject(c.getString(1)).put("localEventRow",c.getLong(0)).toString());}
                catch(org.json.JSONException e){throw new IllegalStateException("Retained recognition review damaged",e);}
            }
            return result;
        }finally{helper.close();}
    }

    // Control intake must not use the ordinary deduplicating ingest: that
    // path can adopt another origin or remove its pending publication marker.
    // The local Control writer uses the same schema and triggers but inserts
    // the original, location, collection member and receipt in one transaction.
    SQLiteOpenHelper controlArtifactWriter(){return new Database(app);}
    private static String label(String input,String fallback){
        if(input==null)return fallback;
        String clean=input.replaceAll("[\\p{Cntrl}]+"," ").trim();
        return clean.isEmpty()?fallback:clean.substring(0,Math.min(256,clean.length()));
    }
    public Item ingest(InputStream input,String displayName,String mime,String sourceKind,
                       String accountKey,String sourceIdentifier,long expectedLength,String expectedSha)
                       throws IOException {
        // The signed donor archive engine has an existing ingest entry point.
        // Apply Nexus storage policy without altering its verified page retrieval.
        return ingest(input,displayName,mime,sourceKind,accountKey,sourceIdentifier,expectedLength,expectedSha,
            "nexus-comic".equals(sourceKind)||cloudOutputKind(sourceKind));
    }

    public Item ingestForPublication(InputStream input,String displayName,String mime,String sourceKind,
                       String accountKey,String sourceIdentifier,long expectedLength,String expectedSha)
                       throws IOException {
        return ingest(input,displayName,mime,sourceKind,accountKey,sourceIdentifier,expectedLength,expectedSha,true);
    }

    private Item ingest(InputStream input,String displayName,String mime,String sourceKind,
                       String accountKey,String sourceIdentifier,long expectedLength,String expectedSha,
                       boolean staging) throws IOException {
        if(sourceIdentifier==null||sourceIdentifier.isBlank())
            throw new IllegalArgumentException("Selected source identity required");
        String kind=label(sourceKind,"local").toLowerCase(Locale.ROOT);
        if(kind.equals("nexus-comic-release")||kind.equals("nexus-translation"))
            throw new IOException("Reviewed books require a verified edition handoff");
        String account=label(accountKey,"device");
        String origin=NexusOriginalStore.sourceKey(sourceIdentifier);
        String type=registeredMime(displayName,mime);
        boolean recoverableArtwork=staging&&type.startsWith("image/")&&
            (kind.equals("downloader/x")||kind.equals("downloader/kuroha"));
        if(recoverableArtwork){
            // Preserve historic keyed prefix and storage reservations until
            // their own exact transfer ledger completes this acquisition.
            return NexusPublicationLock.withLock(app.getFilesDir(),()->ingestLocked(input,displayName,mime,
                sourceKind,accountKey,sourceIdentifier,expectedLength,expectedSha,staging));
        }
        NexusOriginalStore.ContentVerifier verifier=kind.equals("asterion-package")?NexusAsterionPackage::validateImport:null;
        // Independent source copy, decoding/validation and complete hash
        // readback are not a global publication critical section. Retain the
        // existing lock around final file adoption plus registered outbox.
        try(NexusOriginalStore.PreparedOriginal prepared=
                 NexusOriginalStore.prepare(input,privateRoot,expectedLength,expectedSha,verifier)){
            return NexusPublicationLock.withLock(app.getFilesDir(),()->{
                NexusOriginalStore.VerifiedFile bytes=prepared.publish();
                return registerVerified(bytes,displayName,type,kind,account,origin,staging,null,null,null);
            });
        }
    }
    private static String registeredMime(String displayName,String mime){
        String type=label(mime,"application/octet-stream").toLowerCase(Locale.ROOT);
        if(!type.matches("[a-z0-9][a-z0-9.+-]*/[a-z0-9][a-z0-9.+-]*"))
            type="application/octet-stream";
        if(type.equals("application/octet-stream")){
            String filename=label(displayName,"").toLowerCase(Locale.ROOT);
            if(filename.endsWith(".epub"))type="application/epub+zip";
            else if(filename.endsWith(".docx"))
                type="application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            else if(filename.endsWith(".cbz"))
                type="application/vnd.comicbook+zip";
            else if(filename.endsWith(".pdf"))type="application/pdf";
            else if(filename.endsWith(".xlsx"))type=NexusSpreadsheet.XLSX;
            else if(filename.endsWith(".csv"))type="text/csv";
            else if(filename.endsWith(".obj"))type="model/obj";
            else if(filename.endsWith(".stl"))type="model/stl";
            else if(filename.endsWith(".glb"))type="model/gltf-binary";
            else if(filename.endsWith(".gltf"))type="model/gltf+json";
            else if(filename.endsWith(".cbr"))type="application/vnd.comicbook-rar";
        }
        return canonicalComicMime(displayName,type);
    }

    private Item ingestLocked(InputStream input,String displayName,String mime,String sourceKind,
                       String accountKey,String sourceIdentifier,long expectedLength,String expectedSha,
                       boolean staging) throws IOException {
        if(sourceIdentifier==null||sourceIdentifier.isBlank())
            throw new IllegalArgumentException("Selected source identity required");
        String kind=label(sourceKind,"local").toLowerCase(Locale.ROOT);
        if(kind.equals("nexus-comic-release")||kind.equals("nexus-translation"))
            throw new IOException("Reviewed books require a verified edition handoff");
        String account=label(accountKey,"device");
        String origin=NexusOriginalStore.sourceKey(sourceIdentifier);
        String type=registeredMime(displayName,mime);
        boolean artwork=staging&&type.startsWith("image/")&&
                (kind.equals("downloader/x")||kind.equals("downloader/kuroha"));
        String intake=artwork?NexusOriginalStore.sourceKey(kind+"\n"+account+"\n"+origin):null;
        NexusOriginalStore.VerifiedFile bytes;
        if(artwork){
            long[] usage=artworkStagingUsage();
            boolean recovering=NexusOriginalStore.hasRecoverable(privateRoot,intake);
            if((usage[0]>=32&&!recovering)||usage[1]>128L*1024*1024)
                throw new IOException("Artwork waiting for temporary storage capacity");
            bytes=NexusOriginalStore.ingestRecoverable(input,privateRoot,expectedLength,expectedSha,
                    intake,128L*1024*1024-usage[1]);
        }else if(kind.equals("asterion-package")){
            bytes=NexusOriginalStore.ingest(input,privateRoot,expectedLength,expectedSha,NexusAsterionPackage::validateImport);
        }else bytes=NexusOriginalStore.ingest(input,privateRoot,expectedLength,expectedSha);
        return registerVerified(bytes,displayName,type,kind,account,origin,staging,intake,null,null);
    }

    /** Recovery hint only. The adopted original must still pass complete
     * hash readback under the publication lock before it is registered. */
    boolean hasMovedVideo(NexusMediaOutputProof.Proof proof){
        File file=new File(new File(privateRoot,"originals"),proof.sha256());
        return java.nio.file.Files.isRegularFile(file.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)
            && file.length()==proof.bytes();
    }

    /** For a VERIFIED remux or transcode only. Never invoked on a partial
     * codec receipt. Atomic move and recovery share the edition store. */
    Item adoptVideo(String identity,boolean edit,String name,NexusMediaOutputProof.Proof proof,
                    java.util.function.BooleanSupplier stopped)throws IOException{
        if(name==null||!name.endsWith(".mp4")||name.contains("/")||name.contains("\\")||proof==null)
            throw new IOException("Invalid MP4 edition");
        return NexusPublicationLock.withLock(app.getFilesDir(),()->{
            NexusOriginalStore.VerifiedFile bytes=NexusOriginalStore.adoptVideo(
                privateRoot,identity,edit,proof.bytes(),proof.sha256(),stopped);
            if(stopped.getAsBoolean())throw new InterruptedIOException("Video registration paused");
            return registerVerified(bytes,name,"video/mp4",edit?"nexus-video-edit":"nexus-assembly","device",
                NexusOriginalStore.sourceKey(identity),true,null,null,null);
        });
    }

    /** Exact verified private audio extraction only. The operation's
     * derived path and full digest are rechecked beneath the existing
     * publication lock; originals cannot be substituted as stages. */
    Item adoptAudio(String identity,String extension,String name,String mime,NexusMediaOutputProof.Proof proof,
                    java.util.function.BooleanSupplier stopped)throws IOException{
        String expected=switch(extension){case "m4a","mp4"->"audio/mp4";case "ogg"->"audio/ogg";case "webm"->"audio/webm";default->"";};
        if(name==null||!name.endsWith("."+extension)||name.contains("/")||name.contains("\\")||!expected.equals(mime)||expected.isEmpty()||proof==null)
            throw new IOException("Invalid verified audio edition");
        return NexusPublicationLock.withLock(app.getFilesDir(),()->{
            NexusOriginalStore.VerifiedFile bytes=NexusOriginalStore.adoptAudio(privateRoot,identity,extension,proof.bytes(),proof.sha256(),stopped);
            if(stopped.getAsBoolean())throw new InterruptedIOException("Audio registration paused");
            return registerVerified(bytes,name,mime,"nexus-derivative","device",NexusOriginalStore.sourceKey(identity),true,null,null,null);
        });
    }

    /** The caller supplies no file or URI. Only the translation worker's
     * private scratch name for this exact source, revision and format is
     * eligible for a zero-copy transfer. Other intake paths still copy. */
    Item adoptTranslation(Item source,String revision,String title,String mime,long length,String digest,
                          java.util.function.BooleanSupplier stopped) throws IOException {
        if(source==null||!source.sha256.matches("[a-f0-9]{64}")||source.sha256.equals(digest)||
                revision==null||revision.isBlank()||source.sourceKind.equals("nexus-translation")||
                source.sourceKind.equals("nexus-comic-release"))
            throw new IOException("Invalid translation source");
        String ext=switch(mime){
            case "text/plain" -> "txt";
            case "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx";
            case "application/epub+zip" -> "epub";
            case "application/vnd.comicbook+zip" -> "cbz";
            default -> throw new IOException("Unsupported derivative type");
        };
        File area=new File(app.getNoBackupFilesDir().getCanonicalFile(),"nexus-translations");
        File work=new File(new File(area,source.sha256),NexusOriginalStore.sourceKey(revision));
        File staged=new File(work,"edition."+ext);
        return NexusPublicationLock.withLock(app.getFilesDir(),()->{
            NexusOriginalStore.VerifiedFile bytes=NexusOriginalStore.adoptDraft(privateRoot,staged,length,digest,stopped);
            if(stopped.getAsBoolean())throw new InterruptedIOException("Translation paused before registration");
            return registerVerified(bytes,title,mime,"nexus-translation","device",
                NexusOriginalStore.sourceKey(source.sha256+":"+revision+":draft-v2"),
                !"application/vnd.comicbook+zip".equals(mime),null,source,revision,true);
        });
    }

    /** Direct independently certified illustrated ZIP: the acquisition
     * staging engine already reopened its complete clean image roster, so
     * no synthetic CBZ review archive or owner acceptance is constructed.
     * Publication authority is still issued separately by the queue's
     * exact reading-readiness transaction. */
    static String certifiedComicIdentity(String source,String revision){
        if(source==null||!source.matches("[0-9a-f]{64}")||revision==null||
                !revision.startsWith("mixed-certified-v1:")||!revision.contains(":comic-authority-v1:"))
            throw new IllegalArgumentException("Invalid certified illustrated source identity");
        return "comic-auto-release-v1:"+NexusOriginalStore.sourceKey(source+":"+revision+":direct-certified-reading");
    }
    Item adoptCertifiedComic(Item source,String revision,String title,long length,String digest,
                             java.util.function.BooleanSupplier stopped)throws IOException{
        if(source==null||source.sha256.equals(digest)||source.sourceKind.equals("nexus-translation")||
                source.sourceKind.equals("nexus-comic-release")||!Set.of("application/vnd.comicbook+zip","application/x-cbz",
                "application/zip","application/x-zip-compressed").contains(source.mime)||title==null||!title.endsWith(".zip")||
                !title.equals(label(title,""))||title.contains("/")||title.contains("\\"))
            throw new IOException("Invalid direct certified illustrated edition");
        String identity=certifiedComicIdentity(source.sha256,revision);
        String kind="nexus-comic-release";
        return NexusPublicationLock.withLock(app.getFilesDir(),()->{
            Item previous=findSourceIdentity(kind,"device",identity);
            if(previous!=null&&(!previous.sha256.equals(digest)||previous.length!=length||
                    !translationSourceMatches(previous.sha256,source.sha256,revision)))
                throw new IOException("The exact certified illustrated edition changed");
            NexusOriginalStore.VerifiedFile bytes=NexusOriginalStore.adoptComicReadingRelease(privateRoot,app.getNoBackupFilesDir(),identity,true,length,digest,stopped);
            if(stopped.getAsBoolean())throw new InterruptedIOException("Certified comic registration paused");
            return registerVerified(bytes,title,"application/zip",kind,"device",NexusOriginalStore.sourceKey(identity),true,null,source,revision,true);
        });
    }

    /** A separate private, image-only edition. Neither the review archive
     * nor an arbitrary selected URI is a possible handoff path. Preserve
     * the exact origin and source edge in one Registry transaction. */
    Item adoptComicRelease(Item draft,String identity,String title,long length,String digest,
                           java.util.function.BooleanSupplier stopped) throws IOException {
        boolean automatic=identity!=null&&identity.startsWith("comic-auto-release-v1:");
        boolean ordinary=title!=null&&title.endsWith(".zip");
        String extension=ordinary?".zip":".cbz";
        String mime=ordinary?"application/zip":"application/vnd.comicbook+zip";
        String kind="nexus-comic-release";
        if(draft==null||!"nexus-translation".equals(draft.sourceKind)||!"device".equals(draft.accountKey)||
           !"application/vnd.comicbook+zip".equals(draft.mime)||draft.sha256.equals(digest)||identity==null||
           !identity.matches("comic-(?:auto-)?release-v1:[0-9a-f]{64}")||title==null||automatic&&!ordinary||
           !title.endsWith(extension)||!title.equals(label(title,""))||title.contains("/")||title.contains("\\"))
            throw new IOException("Invalid independently prepared comic release");
        String key=NexusOriginalStore.sourceKey(identity);
        return NexusPublicationLock.withLock(app.getFilesDir(),()->{
            Item previous=findSourceIdentity(kind,"device",identity);
            if(previous!=null&&(!previous.sha256.equals(digest)||previous.length!=length))
                throw new IOException("The accepted image-only edition changed");
            NexusOriginalStore.VerifiedFile bytes=NexusOriginalStore.adoptComicReadingRelease(privateRoot,app.getNoBackupFilesDir(),identity,ordinary,length,digest,stopped);
            if(stopped.getAsBoolean())throw new InterruptedIOException("Comic release registration paused");
            // This is an independently sealed clean reading output, not
            // the editable lettering archive or an imported owner original.
            return registerVerified(bytes,title,mime,kind,"device",key,true,null,draft,identity,true);
        });
    }

    /** Called only after ChapterQueue seals its exact native CBZ manifest.
     * Neither this handoff nor its recovery authorizes a cloud transfer. */
    Item adoptComic(String request,String scope,String name,long length,String sha,
                    java.util.function.BooleanSupplier stopped) throws IOException{
        if(scope==null||!scope.matches("[0-9a-f-]{36}")||sha==null||!sha.matches("[0-9a-f]{64}")||
                name==null||!name.endsWith("-"+sha.substring(0,12)+".cbz")||
                !name.equals(label(name,""))||name.contains("/")||name.contains("\\")||name.contains(".."))
            throw new IOException("Invalid comic edition identity");
        return NexusPublicationLock.withLock(app.getFilesDir(),()->{
            if(stopped.getAsBoolean())throw new InterruptedIOException("Comic acquisition paused");
            String kind="downloader/comic-selection";
            Item current=findSourceIdentity(kind,scope,request);
            if(current!=null&&(!current.sha256.equals(sha)||current.length!=length||!current.displayName.equals(name)))
                throw new IOException("The selected archive changed before registration");
            File base=app.getNoBackupFilesDir();
            File staged=NexusOriginalStore.comicCandidate(base,request);
            File published=new File(new File(privateRoot,"originals"),sha);
            if(current==null&&java.nio.file.Files.notExists(staged.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)&&
                    java.nio.file.Files.notExists(published.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS))return null;
            NexusOriginalStore.VerifiedFile bytes=NexusOriginalStore.adoptComic(privateRoot,base,request,length,sha,stopped);
            if(stopped.getAsBoolean())throw new InterruptedIOException("Comic acquisition paused");
            return registerVerified(bytes,name,"application/vnd.comicbook+zip",kind,scope,
                NexusOriginalStore.sourceKey(request),true,null,null,null);
        });
    }

    /** Only the exact private job stage may enter this route. A null SHA
     * asks whether playback acceptance was already sealed before a stop.
     * The same atomic location and publication obligations as ordinary
     * ingest apply, without duplicating a multi-gigabyte private video. */
    public Item adoptDirect(String request,String address,String destination,long length,String sha,
                            java.util.function.BooleanSupplier stopped)throws IOException{
        return adoptDirect(request,address,destination,length,sha,stopped,null);
    }

    /** Existing atomic native intake, with a pre-scheduler, exact folder
     * reservation installed instead of the legacy scope-only obligation. */
    public Item adoptDirect(String request,String address,String destination,long length,String sha,
                            java.util.function.BooleanSupplier stopped,GalleryRoute exactFolder)throws IOException{
        if(stopped.getAsBoolean())throw new InterruptedIOException("Direct acquisition paused");
        NexusOriginalStore.DirectVideo video=NexusOriginalStore.directVideo(
            app.getNoBackupFilesDir(),request,address,destination,length,sha);
        if(video==null)return null;
        return NexusPublicationLock.withLock(app.getFilesDir(),()->{
            String kind=destination==null?"device-direct":exactFolder==null?"downloader-direct":"downloader/videos";
            String account=destination==null?"device":destination;
            if(exactFolder!=null){
                GalleryRoute currentRoute=galleryRoute(request);
                if(currentRoute==null||!currentRoute.category.equals("videos")||!currentRoute.accountScope.equals(account)||
                        !currentRoute.originKey.equals(exactFolder.originKey)||!currentRoute.destination.equals(exactFolder.destination)||
                        currentRoute.folderObject==null||!currentRoute.folderObject.equals(exactFolder.folderObject))
                    throw new IOException("Direct video folder changed");
            }
            Item current=findSourceIdentity(kind,account,request);
            if(current!=null&&(!current.sha256.equals(video.sha)||current.length!=video.length))
                throw new IOException("Direct intake revision changed");
            NexusOriginalStore.VerifiedFile bytes=NexusOriginalStore.adoptDirect(privateRoot,video,stopped);
            if(stopped.getAsBoolean())throw new InterruptedIOException("Direct acquisition paused");
            // Only a sealed recovery with the candidate consumed by the
            // atomic move can claim an interrupted installation. A normal
            // equal-SHA hit leaves its candidate intact.
            boolean recoveredMove=sha==null&&!bytes.created&&java.nio.file.Files.notExists(
                video.staged.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS);
            return registerVerified(bytes,video.name,video.mime,kind,account,
                NexusOriginalStore.sourceKey(request),destination!=null,null,null,null,recoveredMove);
        });
    }

    /** Only the transfer journal's sealed, non-writable alias is eligible.
     * Its exact publisher selection and dest can be recovered after a crash
     * without streaming a second entire device copy. No unsealed stage,
     * external path, translation, or independently retained file is admitted. */
    Item adoptSealedGallery(String source,GalleryRoute expected,String selection,String binding,
                            String name,String mime,long length,String sha,
                            java.util.function.BooleanSupplier stopped)throws IOException {
        if(source==null||expected==null||stopped==null||binding==null||!binding.matches("[a-f0-9]{64}")||
                length<=0||sha==null||!sha.matches("[a-f0-9]{64}")||
                !Set.of("kyora","images","videos","originals","books","comics","assets","games","audio").contains(expected.category))
            throw new IOException("Invalid sealed Gallery acquisition");
        return NexusPublicationLock.withLock(app.getFilesDir(),()->{
            GalleryRoute route=galleryRoute(source);
            if(route==null||!route.originKey.equals(expected.originKey)||!route.category.equals(expected.category)||
                    !route.accountScope.equals(expected.accountScope)||!route.destination.equals(expected.destination)||
                    !Objects.equals(route.folderObject,expected.folderObject))
                throw new IOException("Gallery download destination changed");
            File ready=NexusOriginalStore.galleryCandidate(app.getNoBackupFilesDir(),selection);
            File journal=new File(ready.getParentFile(),"verified.json").getAbsoluteFile();
            if(!journal.equals(journal.getCanonicalFile()))throw new IOException("Invalid Gallery proof path");
            String intake=NexusOriginalStore.galleryIntakeBinding(route.originKey,route.category,route.accountScope,route.destination,route.folderObject);
            try(InputStream sealed=new android.util.AtomicFile(journal).openRead()){
                byte[] extent=sealed.readNBytes(8193);
                if(extent.length>8192)throw new IOException("Invalid Gallery proof extent");
                org.json.JSONObject receipt=new org.json.JSONObject(new String(extent,java.nio.charset.StandardCharsets.UTF_8));
                if(!binding.equals(receipt.optString("binding"))||!intake.equals(receipt.optString("intake"))||
                        !name.equals(receipt.optString("name"))||!mime.equals(receipt.optString("mime"))||
                        length!=receipt.optLong("bytes",-1)||!sha.equals(receipt.optString("sha")))
                    throw new IOException("Sealed Gallery proof does not match the selected original");
            }catch(org.json.JSONException malformed){throw new IOException("Invalid sealed Gallery proof",malformed);}
            java.util.function.BooleanSupplier inactive=()->stopped.getAsBoolean()||Thread.currentThread().isInterrupted();
            if(inactive.getAsBoolean())throw new InterruptedIOException("Gallery handoff paused");
            NexusOriginalStore.VerifiedFile bytes=NexusOriginalStore.linkGallery(privateRoot,app.getNoBackupFilesDir(),
                    selection,length,sha,inactive);
            if(bytes==null){
                // If links are unavailable, the copy is safe only when the
                // device can hold the remaining output plus the usual reserve.
                if(length>privateRoot.getUsableSpace()-512L*1024*1024)
                    throw new IOException("Insufficient temporary storage to register the verified download; original retained");
                try(InputStream input=new FilterInputStream(new FileInputStream(ready)){
                    private void active()throws IOException {
                        if(inactive.getAsBoolean())throw new InterruptedIOException("Gallery handoff paused");
                        if(privateRoot.getUsableSpace()<512L*1024*1024)
                            throw new IOException("Insufficient temporary storage; verified download retained");
                    }
                    @Override public int read()throws IOException {active();return super.read();}
                    @Override public int read(byte[] b,int at,int limit)throws IOException {active();return super.read(b,at,limit);}
                }){
                    bytes=NexusOriginalStore.ingest(input,privateRoot,length,sha);
                }
            }
            if(inactive.getAsBoolean())throw new InterruptedIOException("Gallery registration paused; verified download retained");
            return registerVerified(bytes,name,registeredMime(name,mime),"downloader/"+route.category,
                    route.accountScope,route.originKey,true,null,null,null,true);
        });
    }

    private Item registerVerified(NexusOriginalStore.VerifiedFile bytes,String displayName,String type,
                         String kind,String account,String origin,boolean staging,String intake,
                         Item translationSource,String revision) throws IOException {
        return registerVerified(bytes,displayName,type,kind,account,origin,staging,intake,translationSource,revision,false);
    }

    private Item registerVerified(NexusOriginalStore.VerifiedFile bytes,String displayName,String type,
                         String kind,String account,String origin,boolean staging,String intake,
                         Item translationSource,String revision,boolean admittedPrivateAcquisition) throws IOException {
        return registerVerified(bytes,displayName,type,kind,account,origin,staging,intake,translationSource,revision,admittedPrivateAcquisition,null);
    }

    private Item registerVerified(NexusOriginalStore.VerifiedFile bytes,String displayName,String type,
                         String kind,String account,String origin,boolean staging,String intake,
                         Item translationSource,String revision,boolean admittedPrivateAcquisition,NexusOfflinePins.Approval pin) throws IOException {
        long now=System.currentTimeMillis();
        Database helper=new Database(app);
        try {
            SQLiteDatabase db=helper.getWritableDatabase();
            db.beginTransaction();
            try {
                ContentValues original=new ContentValues();
                original.put("sha256",bytes.sha256);original.put("byte_length",bytes.length);
                original.put("mime",type);original.put("verified_at",now);
                long inserted=db.insertWithOnConflict("originals",null,original,SQLiteDatabase.CONFLICT_IGNORE);
                if(!bytes.file.isFile())throw new IOException("Original staging was released during intake");
                // An interrupted private move may have installed the bytes
                // immediately before process death, with no row yet. Never
                // convert a pre-existing independently retained local copy.
                boolean recoveredNewAcquisition=inserted!=-1 &&
                    (kind.equals("downloader/comic-selection")||admittedPrivateAcquisition&&
                        (kind.equals("downloader-direct")||kind.startsWith("downloader/")||kind.equals("nexus-translation")||kind.equals("nexus-comic-release")));
                if(staging && (bytes.created||recoveredNewAcquisition) && (inserted!=-1 || !hasDeviceLocation(db,bytes.sha256))){
                    db.execSQL("INSERT OR IGNORE INTO publication_staging(sha256) VALUES(?)",new Object[]{bytes.sha256});
                }else if(!staging&&!kind.equals("nexus-translation")&&!kind.equals("nexus-comic-release")){
                    // Private review and independently owned aliases do not
                    // clear an existing stage through special edition admission.
                    db.delete("publication_staging","sha256=?",new String[]{bytes.sha256});
                }
                ContentValues location=new ContentValues();
                location.put("sha256",bytes.sha256);
                location.put("source_kind",kind);location.put("account_key",account);
                location.put("origin_key",origin);
                location.put("display_name",label(displayName,bytes.sha256));
                location.put("created_at",now);
                db.insertWithOnConflict("locations",null,location,SQLiteDatabase.CONFLICT_IGNORE);
                if(translationSource!=null){
                    // Cloud recovery must never observe a newly registered
                    // derivative without its exact, immutable source edge.
                    try(Cursor c=db.rawQuery("SELECT 1 FROM locations s JOIN originals a ON s.sha256=a.sha256 "+
                            "JOIN originals b ON b.sha256=? WHERE s.id=? AND s.sha256=? AND s.source_kind=? "+
                            "AND s.account_key=? AND a.byte_length=? AND b.byte_length=? AND b.mime=?",
                            new String[]{bytes.sha256,Long.toString(translationSource.locationId),translationSource.sha256,
                                translationSource.sourceKind,translationSource.accountKey,Long.toString(translationSource.length),
                                Long.toString(bytes.length),type})){
                        if(!c.moveToFirst())throw new IOException("Translation source location or draft format changed");
                    }
                    db.execSQL("INSERT OR IGNORE INTO content_relations(output_sha,source_sha,kind,operation,created_at) "+
                        "VALUES(?,?,'translated_from',?,?)",new Object[]{bytes.sha256,translationSource.sha256,
                            NexusOriginalStore.sourceKey(revision),now});
                }
                // Admission to the outbox recovery ledger is part of the
                // same transaction as the verified location. This also
                // covers deduplicated bytes with a new publication identity.
                if(staging && kind.startsWith("downloader/")){
                    db.execSQL("INSERT OR IGNORE INTO gallery_route_outbox(location_id,queued_at) "+
                        "SELECT l.id,0 FROM locations l JOIN gallery_routes r ON l.origin_key=r.origin_key "+
                        "AND l.source_kind='downloader/'||r.category AND l.account_key=r.account_scope "+
                        "WHERE l.sha256=? AND l.source_kind=? AND l.account_key=? AND l.origin_key=?",
                        new Object[]{bytes.sha256,kind,account,origin});
                }
                // A video, comic or EPUB owner can be killed after intake but before its
                // claim CAS installs an exact NDU obligation. Do not release
                // shared bytes on another account or folder's receipt.
                // Direct intake has the same gap between the verified location
                // and exact queue reservation. Another same-SHA upload may not
                // release these bytes while this acquisition is interrupted.
                if(staging && (kind.equals("downloader/video-selection")||kind.equals("downloader/comic-selection")||
                        kind.equals("downloader/novel-selection")||kind.equals("downloader-direct")||cloudOutputKind(kind))){
                    db.execSQL("INSERT OR IGNORE INTO gallery_route_outbox(location_id,queued_at) "+
                        "SELECT id,0 FROM locations WHERE sha256=? AND source_kind=? AND account_key=? AND origin_key=?",
                        new Object[]{bytes.sha256,kind,account,origin});
                }
                if(new File(new File(privateRoot,"originals"),bytes.sha256).isFile())
                    db.delete("local_evictions","sha256=?",new String[]{bytes.sha256});
                if(pin!=null)pin.record(db,bytes);
                // Deduplicated intake can restore bytes without a new
                // originals row or a changed MIME. Record this in the same
                // transaction; never depend on an after-commit callback alone.
                if(!staging)notePreferenceOriginalAvailable(db,bytes.sha256);
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            try(Cursor c=db.rawQuery("SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l JOIN originals o ON l.sha256=o.sha256 WHERE l.sha256=? AND l.source_kind=? AND l.account_key=? AND l.origin_key=? LIMIT 1",new String[]{bytes.sha256,kind,account,origin})){
                if(!c.moveToFirst())throw new IOException("Verified original not indexed");
                Item verified=item(c);
                if(intake!=null)NexusOriginalStore.completeRecoverable(privateRoot,intake);
                // Index only supported original book text after byte verification.
                // Search-index scheduling is best effort; never invalidate the saved original.
                try{new NexusBookIndex(app).enqueueAutomatic(verified);}
                catch(RuntimeException ignored){}
                if(!staging&&preferenceLocalMedia(verified.mime))NexusPreferenceEvidence.nudge(app);
                return verified;
            }
        }finally{helper.close();}
    }
    public List<Item> search(String query,int limit){
        return searchPage(query,0,limit);
    }
    /** Bounded, stable, non-destructive paging over 300k+ metadata rows. */
    public List<Item> searchPage(String query,int offset,int limit){
        return searchPage(query,offset,limit,"All");
    }

    /**
     * Filter before pagination, never after returning the first batch. This
     * ensures media tabs work correctly for large multi-format libraries.
     * The owner-facing category maps to fixed SQL predicates only.
     */
    public List<Item> searchPage(String query,int offset,int limit,String category){
        return searchPage(query,offset,limit,category,false);
    }

    public List<Item> searchDevicePage(String query,int offset,int limit,String category){
        return searchDevicePage(query,(long)offset,limit,category);
    }
    public List<Item> searchDevicePage(String query,long offset,int limit,String category){
        return searchPage(query,offset,limit,category,true);
    }

    /** A forward-only private Creator source viewport. Unlike the
     * legacy offset API, later pages have no million-row cutoff and need
     * not discard all earlier rows. Rank is computed from exactly the
     * same registered-filename matching semantics as ordinary browsing. */
    public static final class CreatorAnchor{
        public final int rank;
        public final long created,id;
        CreatorAnchor(int rank,long created,long id){this.rank=rank;this.created=created;this.id=id;}
    }
    public static final class CreatorPage{
        public final List<Item> items;
        public final CreatorAnchor next;
        CreatorPage(List<Item> items,CreatorAnchor next){this.items=items;this.next=next;}
    }
    public CreatorPage creatorDevicePage(String query,CreatorAnchor after,int pageSize){
        if(pageSize<1||pageSize>200||after!=null&&(after.rank<0||after.rank>3||after.id<=0))
            throw new IllegalArgumentException("Invalid Creator source viewport");
        String needle=FgFilenameSearch.needle(query);
        FgFilenameSearch.Field name=FgFilenameSearch.Field.REGISTERED;
        ArrayList<String> parameters=new ArrayList<>();
        String ranking=name.relevance(needle,parameters);
        String rank=ranking.isEmpty()?"0":ranking.substring(0,ranking.length()-1);
        String match=needle.isEmpty()?"1":name.match(needle,parameters);
        String cursor="";
        if(after!=null){
            // Rank asc, then creation/id desc: use a tuple with descending
            // clocks represented explicitly rather than negating integers.
            cursor=" WHERE relevance>CAST(? AS INTEGER) OR (relevance=CAST(? AS INTEGER) AND (created_at<CAST(? AS INTEGER) OR (created_at=CAST(? AS INTEGER) AND id<CAST(? AS INTEGER))))";
            Collections.addAll(parameters,Integer.toString(after.rank),Integer.toString(after.rank),
                Long.toString(after.created),Long.toString(after.created),Long.toString(after.id));
        }
        parameters.add(Integer.toString(pageSize+1));
        ArrayList<Item> rows=new ArrayList<>();
        CreatorAnchor last=null,next=null;
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "WITH candidates AS (SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length,l.created_at,"+rank+" AS relevance "+
            "FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE "+match+" AND l.source_kind<>'cloud-verified' "+
            "AND NOT EXISTS (SELECT 1 FROM publication_staging s WHERE s.sha256=o.sha256) "+
            "AND NOT EXISTS (SELECT 1 FROM local_evictions e WHERE e.sha256=o.sha256)) "+
            "SELECT id,sha256,display_name,mime,source_kind,account_key,byte_length,created_at,relevance FROM candidates"+cursor+
            " ORDER BY relevance ASC,created_at DESC,id DESC LIMIT ?",parameters.toArray(new String[0]))){
            while(c.moveToNext()){
                if(rows.size()==pageSize){next=last;break;}
                rows.add(item(c));
                last=new CreatorAnchor(c.getInt(8),c.getLong(7),c.getLong(0));
            }
        }finally{helper.close();}
        return new CreatorPage(rows,next);
    }

    private List<Item> searchPage(String query,long offset,int limit,String category,boolean deviceOnly){
        return searchPage(query,offset,limit,category,deviceOnly,"Relevance","",null,null);
    }
    public List<Item> searchDevicePage(String query,int offset,int limit,String category,String order,String literalName,Long minimum,Long maximum){
        return searchDevicePage(query,(long)offset,limit,category,order,literalName,minimum,maximum);
    }
    public List<Item> searchDevicePage(String query,long offset,int limit,String category,String order,String literalName,Long minimum,Long maximum){
        return searchPage(query,offset,limit,category,true,order,literalName,minimum,maximum);
    }
    String searchViewStamp(){
        Database helper=new Database(app);
        try{return NexusCorpusProofRevision.stamp(helper.getReadableDatabase());}finally{helper.close();}
    }
    File searchDatabase(){
        // Initialize only the actual canonical registry, including additive
        // migrations, before an indexed text query joins its metadata.
        searchViewStamp();return app.getDatabasePath(DB_NAME);
    }
    private List<String> connectedHistoryScopes(){
        return FgTeraboxClient.accounts(app).stream().map(a->a.scope).distinct().sorted().collect(java.util.stream.Collectors.toList());
    }
    String historyViewStamp(){return collectionViewStamp();}
    String collectionViewStamp(){
        Database helper=new Database(app);
        try{return NexusCollectionRevision.stamp(helper.getReadableDatabase())+":"+String.join(",",connectedHistoryScopes());}
        finally{helper.close();}
    }
    private List<Item> searchPage(String query,long offset,int limit,String category,boolean deviceOnly,String order,String literalName,Long minimum,Long maximum){
        if(!order.equals("Relevance")&&(!com.openlocal.office.core.FgDirectoryOrder.ORDERS.contains(order)||order.equals("Folder order")))
            throw new IllegalArgumentException("Unsupported registered-original search order");
        if(literalName==null||literalName.length()>256||literalName.indexOf(0)>=0||minimum!=null&&minimum<0||maximum!=null&&maximum<0||
            minimum!=null&&maximum!=null&&minimum>maximum)throw new IllegalArgumentException("Invalid registered-original search filter");
        if(limit<1||limit>200||offset<0)
            throw new IllegalArgumentException("Invalid library page");
        String needle=FgFilenameSearch.needle(query);
        FgFilenameSearch.Field name=FgFilenameSearch.Field.REGISTERED;
        ArrayList<String> arguments=new ArrayList<>();
        String search=needle.isEmpty()?"":" AND "+name.match(needle,arguments);
        if(!literalName.isEmpty())search+=" AND "+name.literal(literalName,arguments);
        if(minimum!=null){search+=" AND o.byte_length>=CAST(? AS INTEGER)";arguments.add(minimum.toString());}
        if(maximum!=null){search+=" AND o.byte_length<=CAST(? AS INTEGER)";arguments.add(maximum.toString());}
        String ranking=order.equals("Relevance")?name.relevance(needle,arguments):"";
        arguments.add(Integer.toString(limit));
        arguments.add(Long.toString(offset));
        String book="(o.mime LIKE '%pdf%' OR o.mime LIKE '%epub%' OR "+
                "o.mime LIKE '%comic%' OR o.mime='application/x-cbz' OR o.mime='application/x-cbr' OR LOWER(l.display_name) LIKE '%.cbr' OR o.mime LIKE '%wordprocessingml%' OR o.mime='text/plain')";
        String restriction;
        switch(category==null?"All":category){
            // Same wire candidates as NexusAsterionPackage.supports. Filter
            // before LIMIT so an unrelated media page cannot hide documents.
            case "Asterion":restriction=" AND (o.mime='application/x-asterion' OR "+
                    "LOWER(l.display_name) LIKE '%.asterion' OR LOWER(l.display_name) LIKE '%.astk' OR "+
                    "LOWER(l.display_name) LIKE '%.asta' OR LOWER(l.display_name) LIKE '%.astmodel' OR "+
                    "LOWER(l.display_name) LIKE '%.aststate')";break;
            case "Images":restriction=" AND o.mime LIKE 'image/%'";break;
            case "Videos":restriction=" AND o.mime LIKE 'video/%'";break;
            case "Audio":restriction=" AND o.mime LIKE 'audio/%'";break;
            case "Books":restriction=" AND "+book;break;
            case "Assets":restriction=" AND NOT (o.mime LIKE 'image/%' OR "+
                    "o.mime LIKE 'video/%' OR "+book+")";break;
            case "Other":restriction=" AND NOT (o.mime LIKE 'image/%' OR "+
                    "o.mime LIKE 'video/%' OR o.mime LIKE 'audio/%' OR "+
                    book+")";break;
            default:restriction="";
        }
        ArrayList<Item> found=new ArrayList<>();
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "+
            "FROM locations l JOIN originals o ON l.sha256=o.sha256 "+
            "WHERE 1=1"+search+restriction+
            (deviceOnly?" AND l.source_kind<>'cloud-verified' AND NOT EXISTS (SELECT 1 FROM publication_staging s WHERE s.sha256=o.sha256)"+
            " AND NOT EXISTS (SELECT 1 FROM local_evictions e WHERE e.sha256=o.sha256)":"")+
            " ORDER BY "+(order.equals("Relevance")?ranking+"l.created_at DESC,l.id DESC":
                com.openlocal.office.core.FgDirectoryOrder.files(order,"l.display_name","o.byte_length","NULL","l.id"))+" LIMIT ? OFFSET ?",
            arguments.toArray(new String[0]))){
            while(c.moveToNext())found.add(item(c));
        }finally{helper.close();}
        return found;
    }
    /** Positive anchors walk to older locations; negative anchors walk back.
     * Do not collapse two sources of an episode before the owner can choose. */
    List<Item> episodeSelectionPage(String query,long anchor,int limit){
        if(query==null||query.length()>256||query.indexOf(0)>=0||anchor==Long.MIN_VALUE||limit<1||limit>101)
            throw new IllegalArgumentException("Invalid episode page");
        ArrayList<String> args=new ArrayList<>();
        String filter="";
        if(anchor!=0){filter=anchor<0?" AND l.id>?":" AND l.id<?";args.add(Long.toString(Math.abs(anchor)));}
        filter+=" AND "+FgFilenameSearch.Field.REGISTERED.match(query,args);
        return episodeRows(filter,args,anchor<0,limit);
    }

    Map<String,Item> episodeSelections(Map<String,Long> selected){
        NexusEpisodeResources.rows(selected.size(),768L,"Selected episode location lookup");
        Map<String,Item> found=new HashMap<>();
        ArrayList<String> args=new ArrayList<>();
        // SQLite host-parameter limits bound each query window, not the
        // complete selection. Keep exact SHA/location checks in every page.
        for(Long location:selected.values()){
            if(location==null||location<=0)continue;
            args.add(location.toString());
            if(args.size()==100){
                String where=" AND l.id IN ("+String.join(",",Collections.nCopies(args.size(),"?"))+")";
                for(Item item:episodeRows(where,args,false,args.size()))
                    if(Long.valueOf(item.locationId).equals(selected.get(item.sha256)))found.put(item.sha256,item);
                args=new ArrayList<>();
            }
        }
        if(!args.isEmpty()){
            String where=" AND l.id IN ("+String.join(",",Collections.nCopies(args.size(),"?"))+")";
            for(Item item:episodeRows(where,args,false,args.size()))
                if(Long.valueOf(item.locationId).equals(selected.get(item.sha256)))found.put(item.sha256,item);
        }
        return found;
    }

    private List<Item> episodeRows(String filter,ArrayList<String> args,boolean newer,int limit){
        String visible=NexusCollectionAlias.forAssembly(connectedHistoryScopes(),args);
        args.add(Integer.toString(limit));
        ArrayList<Item> found=new ArrayList<>();
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            db.setCustomScalarFunction("nexus_collection_origin",NexusOriginalStore::sourceKey);
            try(Cursor c=db.rawQuery("SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "+
                "FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE o.mime LIKE 'video/%' AND o.byte_length>0"+
                filter+" AND "+visible+" ORDER BY l.id "+(newer?"ASC":"DESC")+" LIMIT ?",args.toArray(new String[0]))){
                while(c.moveToNext())found.add(item(c));
            }
        }finally{helper.close();}
        return found;
    }

    /** An explicit reader/series selection is a location, not just a title or a
     * digest. Filter by the requested format before paging; keep distinct
     * copies and walk their durable row ids in either direction. */
    List<Item> bookSelectionPage(String query,String format,long boundary,boolean newer,int limit,String cloudAccount,String requiredSha){
        if(query==null||query.length()>180||query.indexOf(0)>=0||limit<1||limit>100||boundary<0||
           cloudAccount==null||(!"EPUB".equals(format)&&!"ZIP".equals(format)))
            throw new IllegalArgumentException("Invalid book selection");
        String kinds="EPUB".equals(format)?"o.mime='application/epub+zip'":
            "o.mime IN ('application/vnd.comicbook+zip','application/x-cbz','application/zip')";
        ArrayList<String> args=new ArrayList<>();
        String filter="";
        if(!query.isBlank())filter+=" AND "+FgFilenameSearch.Field.REGISTERED.literal(query.trim(),args);
        if(requiredSha!=null){requireRatingIdentity(requiredSha);filter+=" AND l.sha256=?";args.add(requiredSha);}
        if(boundary!=0){filter+=newer?" AND l.id>?":" AND l.id<?";args.add(Long.toString(boundary));}
        args.add(cloudAccount);args.add(Integer.toString(limit));
        ArrayList<Item> found=new ArrayList<>();
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "+
            "FROM locations l JOIN originals o ON l.sha256=o.sha256 WHERE "+kinds+filter+
            " AND o.byte_length>0 AND (l.source_kind<>'cloud-verified' OR l.account_key=?) "+
            "ORDER BY l.id "+(newer?"ASC":"DESC")+" LIMIT ?",args.toArray(new String[0]))){
            while(c.moveToNext())found.add(item(c));
        }finally{helper.close();}
        return found;
    }

    /** A finite high-water fence for a recovery pass. A location committed
     * during this pass belongs to its own enqueue or the following pass. */
    public long publicationCeiling(boolean gallery){
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(gallery?
                "SELECT max(location_id) FROM gallery_route_outbox WHERE queued_at=0":
                "SELECT max(id) FROM locations",null)){
            return c.moveToFirst()?c.getLong(0):0L;
        }finally{helper.close();}
    }

    /** The direct owner writes INDEXED only after validating the exact
     * original. A job name reused for two distinct locations is not a grant. */
    private static final String DIRECT_INDEX_RECEIPT=
        "EXISTS (SELECT 1 FROM jobs j WHERE j.job_key=l.origin_key "+
        "AND j.stage='INDEXED' AND j.received=o.byte_length) AND NOT EXISTS (SELECT 1 FROM locations x "+
        "WHERE x.origin_key=l.origin_key AND x.source_kind IN ('downloader-direct','device-direct') AND x.id<>l.id)";

    private static final String DIRECT_READY="l.source_kind='downloader-direct' AND "+DIRECT_INDEX_RECEIPT;

    /** Only independent, already local originals can be manually sent
     * from this sheet. Never turn a pin, pending acquisition, imported
     * learning package or partner-owned record into another account's source. */
    boolean phoneUploadSource(Item item){
        if(item==null||!"device".equals(item.accountKey)||!localPresent(item))return false;
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT 1 FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE "+
            "l.id=? AND l.account_key='device' AND l.sha256=? AND o.byte_length=? AND l.display_name=? AND l.source_kind=? "+
            "AND (l.source_kind IN ('document','torrent-local') OR (l.source_kind='device-direct' AND "+DIRECT_INDEX_RECEIPT+")) "+
            "AND NOT EXISTS (SELECT 1 FROM publication_staging s WHERE s.sha256=l.sha256)",
            new String[]{Long.toString(item.locationId),item.sha256,Long.toString(item.length),item.displayName,item.sourceKind})){
            return c.moveToFirst();
        }finally{helper.close();}
    }

    boolean directReady(Item item){
        if(item==null||!"downloader-direct".equals(item.sourceKind))return false;
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT 1 FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE "+
            "l.id=? AND l.account_key=? AND l.sha256=? AND o.byte_length=? AND "+DIRECT_READY,
            new String[]{Long.toString(item.locationId),item.accountKey,item.sha256,Long.toString(item.length)})){
            return c.moveToFirst();
        }finally{helper.close();}
    }

    /** Called under the publication lock after the exact NDU obligation
     * exists. Older approvals may predate the staging hold; no new hold
     * is manufactured for them. */
    void confirmDirectObligation(Item item){
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            db.beginTransactionNonExclusive();
            try{
                try(Cursor c=db.rawQuery("SELECT 1 FROM locations l JOIN originals o ON o.sha256=l.sha256 "+
                        "WHERE l.id=? AND l.account_key=? AND l.sha256=? AND o.byte_length=? AND "+DIRECT_READY,
                        new String[]{Long.toString(item.locationId),item.accountKey,item.sha256,Long.toString(item.length)})){
                    if(!c.moveToFirst())throw new IllegalStateException("Direct selection no longer ready");
                }
                db.execSQL("UPDATE gallery_route_outbox SET queued_at=? WHERE location_id=? AND queued_at=0",
                    new Object[]{System.currentTimeMillis(),item.locationId});
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }

    void confirmOutputObligation(Item item){
        if(!cloudOutputKind(item.sourceKind))return;
        Database helper=new Database(app);
        try{
            helper.getWritableDatabase().execSQL(
                "UPDATE gallery_route_outbox SET queued_at=? WHERE location_id=? AND queued_at=0 "+
                "AND EXISTS(SELECT 1 FROM locations l WHERE l.id=? AND l.sha256=? AND l.source_kind=? AND l.account_key=?)",
                new Object[]{System.currentTimeMillis(),item.locationId,item.locationId,item.sha256,item.sourceKind,item.accountKey});
        }finally{helper.close();}
    }

    /** Existing delivery may now be cloud-only. Never confuse intentionally
     * released staging with a failed generation or materialize it again. */
    boolean retainedOutput(Item item)throws IOException{
        if(item==null||!cloudOutputKind(item.sourceKind))return false;
        if(localPresent(item))return verifyOriginal(item);
        RemoteLocation remote=evictedLocation(item);
        return remote!=null&&remote.sha256.equals(item.sha256)&&remote.length==item.length&&hasVerifiedCloudLocation(remote);
    }

    public List<Item> pendingAcquisitions(long after,long ceiling,int limit){
        if(after<0||ceiling<after||limit<1||limit>200)throw new IllegalArgumentException("Invalid staged page");
        ArrayList<Item> rows=new ArrayList<>();Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "+
            "FROM locations l JOIN originals o ON l.sha256=o.sha256 "+
            "LEFT JOIN gallery_route_outbox q ON q.location_id=l.id WHERE l.id>? AND l.id<=? AND ("+
            "((q.location_id IS NULL OR q.queued_at=0) AND "+DIRECT_READY+") OR "+
            "((q.location_id IS NULL OR q.queued_at=0) AND l.source_kind IN ("+CLOUD_OUTPUT_SQL+")) OR "+
            "(q.location_id IS NULL AND (l.source_kind IN ('nexus-assembly','nexus-video-edit',"+
            "'nexus-derivative','nexus-translation') OR (l.account_key='device' AND l.source_kind IN ("+
            "'nexus-artwork','nexus-animation','nexus-sound','nexus-geometry','nexus-writing')) OR "+
            "((l.source_kind IN ('nexus-extraction','office-edit','pdf-edit','nexus-comic-release') OR "+
            "(l.source_kind LIKE 'downloader/%' AND l.source_kind NOT IN ('downloader/video-selection','downloader/comic-selection','downloader/novel-selection'))) "+
            "AND EXISTS (SELECT 1 FROM publication_staging s WHERE s.sha256=o.sha256))))) "+
            "ORDER BY l.id LIMIT ?",
            new String[]{Long.toString(after),Long.toString(ceiling),Integer.toString(limit)})){
            while(c.moveToNext())rows.add(item(c));
        }finally{helper.close();}
        return rows;
    }

    public long[] artworkStagingUsage(){
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT COUNT(*),COALESCE(SUM(o.byte_length),0) FROM publication_staging s JOIN originals o ON o.sha256=s.sha256 WHERE o.mime LIKE 'image/%' AND NOT EXISTS (SELECT 1 FROM local_evictions e WHERE e.sha256=s.sha256 AND e.state='EVICTED')",null)){
            long[] usage=c.moveToFirst()?new long[]{c.getLong(0),c.getLong(1)}:new long[]{0,0};
            Set<String> registered=new HashSet<>();
            // Only inspect physical files. A large cloud catalogue must not
            // allocate every recorded hash or repeatedly scan its metadata.
            String[] physical=new File(privateRoot,"originals").list();
            if(physical!=null)for(int start=0;start<physical.length;start+=200){
                String[] page=Arrays.copyOfRange(physical,start,Math.min(start+200,physical.length));
                String placeholders=String.join(",",Collections.nCopies(page.length,"?"));
                try(Cursor all=helper.getReadableDatabase().rawQuery("SELECT sha256 FROM originals WHERE sha256 IN ("+placeholders+")",page)){
                    while(all.moveToNext())registered.add(all.getString(0));
                }
            }
            try{
                long[] retained=NexusOriginalStore.additionalStagingUsage(privateRoot,registered);
                usage[0]=Math.addExact(usage[0],retained[0]);usage[1]=Math.addExact(usage[1],retained[1]);
            }catch(IOException|ArithmeticException unknown){
                // A failed accounting scan must never grant fresh capacity.
                return new long[]{Long.MAX_VALUE,Long.MAX_VALUE};
            }
            return usage;
        }finally{helper.close();}
    }

    public boolean hasArtworkIntake(String category,String scope,String source){
        if(source==null||scope==null)return false;
        Item existing=findSourceIdentity("downloader/"+category,scope,source);
        return (existing!=null&&localPresent(existing))||NexusOriginalStore.hasRecoverable(privateRoot,NexusOriginalStore.sourceKey(
                "downloader/"+category+"\n"+scope+"\n"+NexusOriginalStore.sourceKey(source)));
    }
    public boolean hasReadyArtworkIntake(String category,String scope,String source){
        if(source==null||scope==null)return false;
        return NexusOriginalStore.hasReadyRecoverable(privateRoot,NexusOriginalStore.sourceKey(
                "downloader/"+category+"\n"+scope+"\n"+NexusOriginalStore.sourceKey(source)));
    }
    public static final class GalleryRoute {
        public final String originKey,category,accountScope,destination;
        public final Long folderObject;
        GalleryRoute(Cursor c){this(c,0);}
        private GalleryRoute(Cursor c,int start){
            originKey=c.getString(start);category=c.getString(start+1);accountScope=c.getString(start+2);destination=c.getString(start+3);
            folderObject=c.isNull(start+4)?null:c.getLong(start+4);
        }
    }
    public record GalleryOwner(GalleryRoute route,Item item){}
    /** One helper per visible page, one owner-bound statement per cover.
     * Read the frozen route and its latest exact source location together:
     * a missing routed copy cannot fall through to a legacy device location.
     * No open transaction or cached authority is kept across calls. */
    public final class GalleryOwners implements AutoCloseable {
        private final Database helper=new Database(app);
        public GalleryOwner find(String source){
            String origin=NexusOriginalStore.sourceKey(source);
            try(Cursor c=helper.getReadableDatabase().rawQuery(
                "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length,"+
                "r.origin_key,r.category,r.account_scope,r.destination,r.folder_object FROM (SELECT ? AS origin_key) s "+
                "LEFT JOIN gallery_routes r ON r.origin_key=s.origin_key "+
                "LEFT JOIN locations l ON l.origin_key=s.origin_key AND l.source_kind='downloader/'||coalesce(r.category,'kyora') "+
                "AND l.account_key=coalesce(r.account_scope,'device') LEFT JOIN originals o ON o.sha256=l.sha256 "+
                "ORDER BY l.id DESC LIMIT 1",new String[]{origin})){
                if(!c.moveToFirst())throw new IllegalStateException("Gallery identity unavailable");
                return new GalleryOwner(c.isNull(7)?null:new GalleryRoute(c,7),c.isNull(0)||c.isNull(6)?null:item(c));
            }
        }
        @Override public void close(){helper.close();}
    }
    public GalleryOwners galleryOwners(){return new GalleryOwners();}
    public GalleryRoute galleryRoute(String source){
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT origin_key,category,account_scope,destination,folder_object FROM gallery_routes WHERE origin_key=?",
            new String[]{NexusOriginalStore.sourceKey(source)})){
            return c.moveToFirst()?new GalleryRoute(c):null;
        }finally{helper.close();}
    }
    public record SharedPublicVideo(String key,String job,String originKey,String seal,long stamp,int phase){}
    private SharedPublicVideo sharedPublicVideo(SQLiteDatabase db,String column,String identity){
        try(Cursor c=db.rawQuery("SELECT plan_key,job,origin_key,seal,stamp,phase FROM shared_public_video WHERE "+column+"=?",new String[]{identity})){
            return c.moveToFirst()?new SharedPublicVideo(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getLong(4),c.getInt(5)):null;
        }
    }
    public SharedPublicVideo sharedPublicVideo(String job){
        try(Database helper=new Database(app)){
            return sharedPublicVideo(helper.getReadableDatabase(),"job",job);
        }
    }
    public SharedPublicVideo sharedPublicVideoForPlan(String key){
        try(Database helper=new Database(app)){
            return sharedPublicVideo(helper.getReadableDatabase(),"plan_key",key);
        }
    }
    /** The encrypted plan, scheduler UUID and folder object become visible
     * together. A historical path-only route can never acquire this slot. */
    public SharedPublicVideo reserveSharedPublicVideo(String key,String job,String source,String sealed,long stamp,
                                                      String scope,String path,long folder){
        if(!key.matches("[a-f0-9]{64}")||!UUID.fromString(job).toString().equals(job)||
                !source.startsWith("nexus-direct-job:"+job+"\n")||!scope.matches("[0-9a-f-]{36}")||
                folder<=0||path.length()<2||!path.startsWith("/")||sealed.isBlank()||sealed.length()>8192)
            throw new IllegalArgumentException("Invalid direct video reservation");
        String origin=NexusOriginalStore.sourceKey(source);
        try(Database helper=new Database(app)){
            SQLiteDatabase db=helper.getWritableDatabase();
            db.beginTransactionNonExclusive();
            try{
                SharedPublicVideo existing=sharedPublicVideo(db,"plan_key",key);
                if(existing==null){
                    db.execSQL("INSERT INTO gallery_routes(origin_key,category,account_scope,destination,folder_object) VALUES(?,'videos',?,?,?)",
                        new Object[]{origin,scope,path,folder});
                    db.execSQL("INSERT INTO shared_public_video(plan_key,job,origin_key,seal,stamp) VALUES(?,?,?,?,?)",
                        new Object[]{key,job,origin,sealed,stamp});
                    existing=sharedPublicVideo(db,"plan_key",key);
                    if(existing==null)throw new IllegalStateException("Public video was not retained");
                }
                db.setTransactionSuccessful();
                return existing;
            }finally{db.endTransaction();}
        }
    }
    public boolean advanceSharedPublicVideo(String key,String job,int before){
        if(before<0||before>1)throw new IllegalArgumentException("Invalid direct video phase");
        try(Database helper=new Database(app)){
            ContentValues row=new ContentValues();
            row.put("phase",before+1);
            return helper.getWritableDatabase().update("shared_public_video",row,"plan_key=? AND job=? AND phase=?",
                new String[]{key,job,Integer.toString(before)})==1;
        }
    }
    public void forgetSharedPublicVideo(String job)throws IOException{
        NexusPublicationLock.withLock(app.getFilesDir(),()->{
            try(Database helper=new Database(app)){
                SQLiteDatabase db=helper.getWritableDatabase();
                db.beginTransactionNonExclusive();
                try{
                    SharedPublicVideo found=sharedPublicVideo(db,"job",job);
                    if(found!=null){
                        db.delete("shared_public_video","job=?",new String[]{job});
                        // Remove only the abandoned empty reservation. A
                        // verified Library location and its independent
                        // exact outbox survive explicit activity removal.
                        db.execSQL("DELETE FROM gallery_routes WHERE origin_key=? AND category='videos' AND folder_object>0 "+
                            "AND NOT EXISTS (SELECT 1 FROM locations l WHERE l.origin_key=gallery_routes.origin_key "+
                            "AND l.source_kind='downloader/videos' AND l.account_key=gallery_routes.account_scope)",
                            new Object[]{found.originKey()});
                    }
                    db.setTransactionSuccessful();
                }finally{db.endTransaction();}
                return null;
            }
        });
    }

    /** First reservation wins, even when two workers finish mapping concurrently.
     * A later account selection or folder mapping cannot redirect this item. */
    public GalleryRoute reserveGalleryRoute(String source,String category,String scope,String destination){
        if(source==null||source.isBlank()||!scope.matches("[0-9a-f-]{36}")||destination==null||!destination.startsWith("/")||
                !(Set.of("kyora","images","videos","originals","books","comics","assets","games","audio").contains(category)||
                  (source.matches("managed:[0-9a-f-]{36}:[0-9a-f]{64}")&&
                   Set.of("creators","koikatsu","torrents","x","kuroha").contains(category))))
            throw new IllegalArgumentException("Invalid gallery publication route");
        String origin=NexusOriginalStore.sourceKey(source);
        Database helper=new Database(app);
        try{
            ContentValues row=new ContentValues();
            row.put("origin_key",origin);row.put("category",category);
            row.put("account_scope",scope);row.put("destination",destination);
            helper.getWritableDatabase().insertWithOnConflict("gallery_routes",null,row,SQLiteDatabase.CONFLICT_IGNORE);
            GalleryRoute result=galleryRoute(source);
            if(result==null)throw new IllegalStateException("Gallery route was not retained");
            return result;
        }finally{helper.close();}
    }
    /** New adaptive image/video originals carry the selected folder object.
     * First writer wins; legacy rows never acquire or change a folder pin. */
    public GalleryRoute reserveAdaptiveGalleryMember(String source,String category,String scope,String path,long folder,String browser){
        if(!source.startsWith("adaptive:")||!Set.of("images","videos").contains(category)||
                !scope.matches("[0-9a-f-]{36}")||!browser.matches("[0-9a-f-]{36}")||folder<=0||path.length()<2||!path.startsWith("/"))
            throw new IllegalArgumentException("Invalid selected media destination");
        String origin=NexusOriginalStore.sourceKey(source);
        try(Database helper=new Database(app)){
            SQLiteDatabase db=helper.getWritableDatabase();
            db.beginTransactionNonExclusive();
            try{
                try(android.database.sqlite.SQLiteStatement create=db.compileStatement(
                        "INSERT OR IGNORE INTO gallery_routes(origin_key,category,account_scope,destination,folder_object) VALUES(?,?,?,?,?)")){
                    create.bindString(1,origin);create.bindString(2,category);create.bindString(3,scope);
                    create.bindString(4,path);create.bindLong(5,folder);
                    if(create.executeInsert()!=-1)db.execSQL("INSERT INTO adaptive_gallery_folders(origin_key,browser_scope) VALUES(?,?)",
                        new Object[]{origin,browser});
                }
                try(Cursor c=db.rawQuery("SELECT origin_key,category,account_scope,destination,folder_object FROM gallery_routes WHERE origin_key=?",
                        new String[]{origin})){
                    if(!c.moveToFirst())throw new IllegalStateException("Selected media route was not retained");
                    GalleryRoute route=new GalleryRoute(c);
                    db.setTransactionSuccessful();
                    return route;
                }
            }finally{db.endTransaction();}
        }
    }
    public String adaptiveGalleryBrowser(String origin){
        try(Database helper=new Database(app); Cursor c=helper.getReadableDatabase().rawQuery(
                "SELECT browser_scope FROM adaptive_gallery_folders WHERE origin_key=?",new String[]{origin})){
            return c.moveToFirst()?c.getString(0):null;
        }
    }
    /** Pin the reviewed folder in the same store as the immutable route.
     * Without a verified location this record has no worker or upload rights.
     * registerVerified installs the matching recovery hold in its own transaction. */
    void reservePhoneUpload(String source,String browser,String upload,String path,long folder){
        if(!browser.matches("[0-9a-f-]{36}")||!upload.matches("[0-9a-f-]{36}")||folder<=0||
            !path.startsWith("/")||path.length()<2||!source.startsWith("phone-upload/v1\n"))
            throw new IllegalArgumentException("Invalid phone upload destination");
        String key=NexusOriginalStore.sourceKey(source);
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            db.beginTransactionNonExclusive();
            try{
                db.execSQL("INSERT OR IGNORE INTO gallery_routes(origin_key,category,account_scope,destination) VALUES(?,'phone-upload',?,?)",
                    new Object[]{key,upload,path});
                db.execSQL("INSERT OR IGNORE INTO phone_upload_folders(origin_key,browser_scope,folder_id) VALUES(?,?,?)",
                    new Object[]{key,browser,folder});
                if(phoneUploadFolder(db,key,browser,upload,path)!=folder)throw new IllegalStateException("Reservation mismatch");
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }
    /** A size match only permits hashing a large selection above the
     * scratch allowance. It is not proof of bytes, ownership or consent. */
    boolean phoneStageSizeHint(String browser,String upload,long length){
        if(length<=0L)return false;
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT 1 FROM publication_staging s JOIN originals o ON s.sha256=o.sha256 "+
            "JOIN locations l ON l.sha256=s.sha256 JOIN phone_upload_folders f ON f.origin_key=l.origin_key "+
            "JOIN gallery_route_outbox q ON q.location_id=l.id AND q.queued_at>0 "+
            "WHERE o.byte_length=? AND f.browser_scope=? AND l.account_key=? "+
            "AND l.source_kind='downloader/phone-upload' LIMIT 1",
            new String[]{Long.toString(length),browser,upload})){
            return c.moveToFirst();
        }finally{helper.close();}
    }
    /** Only already queued private phone bytes under this sole account
     * can avoid another full-size scratch allocation. Never turn a pin,
     * Library original, derivative or unresolved eviction into scratch. */
    boolean reusablePhoneStage(String browser,String upload,String sha,long length){
        requireRatingIdentity(sha);
        File file=new File(new File(privateRoot,"originals"),sha);
        if(length<=0L||!java.nio.file.Files.isRegularFile(file.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)||
                file.length()!=length)return false;
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            if(!phoneOwnedStage(db,sha,browser,upload)||publicationEdition(db,sha)!=0)return false;
            try(Cursor c=db.rawQuery("SELECT 1 FROM originals o WHERE o.sha256=? AND o.byte_length=? "+
                    "AND NOT EXISTS(SELECT 1 FROM local_evictions e WHERE e.sha256=o.sha256) "+
                    "AND NOT EXISTS(SELECT 1 FROM locations l LEFT JOIN phone_upload_folders f ON f.origin_key=l.origin_key "+
                    "LEFT JOIN gallery_routes g ON g.origin_key=f.origin_key AND g.account_scope=l.account_key AND g.category='phone-upload' "+
                    "LEFT JOIN gallery_route_outbox q ON q.location_id=l.id AND q.queued_at>0 "+
                    "WHERE l.sha256=o.sha256 AND ((l.source_kind='cloud-verified' AND l.account_key<>?) OR "+
                    "(l.source_kind='downloader/phone-upload' AND (l.account_key<>? OR f.browser_scope IS NULL OR f.browser_scope<>? "+
                    "OR g.origin_key IS NULL OR q.location_id IS NULL)))) "+
                    "AND NOT EXISTS(SELECT 1 FROM remote_locations r WHERE r.sha256=o.sha256 AND "+
                    "(r.account<>? OR r.pinned<>0))",new String[]{sha,Long.toString(length),browser,upload,browser,browser})){
                return c.moveToFirst();
            }
        }finally{helper.close();}
    }
    /** The caller independently re-read the owner's selected input to EOF.
     * Reopen the private file too, under the same lock as publication and
     * eviction. Register a separate route and recovery hold, not a second
     * physical file, a copied approval or a borrowed receipt. */
    Item reusePhoneStage(String browser,String upload,String path,long folder,
                         String name,String mime,long length,String sha,Runnable authorize,
                         java.util.function.LongConsumer progress)
            throws IOException {
        return NexusPublicationLock.withLock(app.getFilesDir(),()->{
            String key=NexusOriginalStore.sourceKey(NexusPhoneUpload.source(browser,upload,path,folder,name,length,sha));
            Database helper=new Database(app);
            try{
                if(phoneUploadFolder(helper.getReadableDatabase(),key,browser,upload,path)!=folder)
                    throw new IOException("Phone upload destination changed");
            }finally{helper.close();}
            if(!reusablePhoneStage(browser,upload,sha,length))
                throw new IOException("Phone upload copy unavailable");
            File file=new File(new File(privateRoot,"originals"),sha);
            if(!NexusOriginalStore.matches(file,length,sha,read->{if(read<length)progress.accept(read);})||
                    !reusablePhoneStage(browser,upload,sha,length))
                throw new IOException("Phone upload copy changed");
            progress.accept(length);
            // No old receipt or outstanding intake is reauthorized by the
            // byte lookup. A fresh grant belongs only to the new route,
            // after both full reads and before this route can be recovered.
            authorize.run();
            return registerVerified(new NexusOriginalStore.VerifiedFile(sha,length,file,false),name,registeredMime(name,mime),
                "downloader/phone-upload",upload,key,true,null,null,null);
        });
    }
    private static long phoneUploadFolder(SQLiteDatabase db,String key,String browser,String upload,String path){
        try(Cursor c=db.rawQuery("SELECT f.folder_id FROM phone_upload_folders f JOIN gallery_routes r ON r.origin_key=f.origin_key "+
            "WHERE r.origin_key=? AND f.browser_scope=? AND r.category='phone-upload' AND r.account_scope=? AND r.destination=?",
            new String[]{key,browser,upload,path})){
            if(!c.moveToFirst()||c.getLong(0)<=0)throw new IllegalStateException("Missing phone upload reservation");
            return c.getLong(0);
        }
    }
    long phoneUploadFolder(GalleryRoute route,String browser){
        Database helper=new Database(app);
        try{return phoneUploadFolder(helper.getReadableDatabase(),route.originKey,browser,route.accountScope,route.destination);}
        finally{helper.close();}
    }
    public GalleryRoute galleryRouteForLocation(long id){
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT r.origin_key,r.category,r.account_scope,r.destination,r.folder_object FROM gallery_routes r JOIN locations l ON "+
            "l.origin_key=r.origin_key AND l.source_kind='downloader/'||r.category AND l.account_key=r.account_scope WHERE l.id=?",
            new String[]{Long.toString(id)})){
            return c.moveToFirst()?new GalleryRoute(c):null;
        }finally{helper.close();}
    }
    Set<Long> publicationDownloadLocations(String sha,String category,String upload,String name,String destination,
                                           Long editionLocation){
        ArrayList<String> args=new ArrayList<>(List.of(sha,category,upload,name,destination));
        String edition="";
        if(editionLocation!=null){edition=" AND l.id=?";args.add(editionLocation.toString());}
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT l.id FROM locations l JOIN gallery_routes r ON r.origin_key=l.origin_key "+
            "AND l.source_kind='downloader/'||r.category AND l.account_key=r.account_scope "+
            "WHERE l.sha256=? AND r.category=? AND r.account_scope=? AND l.display_name=? AND r.destination=?"+
            edition+" ORDER BY l.id LIMIT 65",args.toArray(new String[0]))){
            Set<Long> locations=new HashSet<>();
            while(c.moveToNext())locations.add(c.getLong(0));
            return locations.size()>64?Set.of():Set.copyOf(locations);
        }finally{helper.close();}
    }
    /** A digest alone cannot identify whose permission a queued upload
     * uses. Stream only the matching source routes, not the whole catalogue. */
    public String firstGalleryOwner(String sha,String category,String scope,String name,
                                    java.util.function.Function<GalleryRoute,String> owner){
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT r.origin_key,r.category,r.account_scope,r.destination,r.folder_object FROM locations l JOIN gallery_routes r "+
            "ON l.origin_key=r.origin_key AND l.source_kind='downloader/'||r.category AND l.account_key=r.account_scope "+
            "WHERE l.sha256=? AND l.source_kind=? AND l.account_key=? AND l.display_name=? ORDER BY l.id",
            new String[]{sha,"downloader/"+category,scope,name})){
            while(c.moveToNext()){
                String grant=owner.apply(new GalleryRoute(c));
                if(grant!=null)return grant;
            }
            return null;
        }finally{helper.close();}
    }
    public void markGalleryRouteQueued(GalleryRoute route,long locationId){
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            ContentValues accepted=new ContentValues();
            accepted.put("queued_at",System.currentTimeMillis());
            ArrayList<String> args=new ArrayList<>(List.of(Long.toString(locationId),route.originKey,route.category,
                route.accountScope,route.destination));
            if(route.folderObject!=null)args.add(route.folderObject.toString());
            int changed=db.update("gallery_route_outbox",accepted,
                "location_id=? AND EXISTS (SELECT 1 FROM locations l JOIN gallery_routes r ON l.origin_key=r.origin_key "+
                "AND l.source_kind='downloader/'||r.category AND l.account_key=r.account_scope "+
                "WHERE l.id=gallery_route_outbox.location_id AND r.origin_key=? AND r.category=? AND r.account_scope=? AND r.destination=?"+
                (route.folderObject==null?" AND r.folder_object IS NULL)":" AND r.folder_object=?)"),args.toArray(new String[0]));
            if(changed!=1)throw new IllegalStateException("Gallery outbox acknowledgement does not match the stored reservation");
        }finally{helper.close();}
    }
    /** New VideoFlow requests pin one exact Registry location. Historical
     * digest-only NDU rows are never assigned a location by migration. */
    public record VideoSelectionDestination(String originKey,String scope,String browser,String path,long folder){}
    private VideoSelectionDestination videoSelectionDestination(SQLiteDatabase db,long location,String sha){
        try(Cursor c=db.rawQuery("SELECT l.origin_key,l.account_key,v.browser_scope,v.destination,v.folder_object "+
            "FROM video_selection_destinations v JOIN locations l ON l.id=v.location_id "+
            "WHERE l.id=? AND l.sha256=? AND l.source_kind='downloader/video-selection'",
            new String[]{Long.toString(location),sha})){
            return c.moveToFirst()?new VideoSelectionDestination(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getLong(4)):null;
        }
    }
    public VideoSelectionDestination videoSelectionDestination(Item item){
        if(!"downloader/video-selection".equals(item.sourceKind))return null;
        Database helper=new Database(app);
        try{return videoSelectionDestination(helper.getReadableDatabase(),item.locationId,item.sha256);}
        finally{helper.close();}
    }
    public void pinVideoSelectionDestination(Item item,String request,String browser,String path,long folder){
        if(!"downloader/video-selection".equals(item.sourceKind)||request.isBlank()||
            !item.accountKey.matches("[0-9a-f-]{36}")||!browser.matches("[0-9a-f-]{36}")||path.isBlank()||folder<=0L)
            throw new IllegalArgumentException("Invalid video selection destination");
        String origin=NexusOriginalStore.sourceKey(request);
        VideoSelectionDestination expected=new VideoSelectionDestination(origin,item.accountKey,browser,path,folder);
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            db.beginTransactionNonExclusive();
            try{
                db.execSQL("INSERT OR IGNORE INTO video_selection_destinations(location_id,browser_scope,destination,folder_object) "+
                    "SELECT id,?,?,? FROM locations WHERE id=? AND sha256=? AND source_kind='downloader/video-selection' "+
                    "AND account_key=? AND origin_key=? AND display_name=?",
                    new Object[]{browser,path,folder,item.locationId,item.sha256,item.accountKey,origin,item.displayName});
                if(!expected.equals(videoSelectionDestination(db,item.locationId,item.sha256)))
                    throw new IllegalStateException("Video selection destination changed");
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }
    /** Only the originating video or comic owner repairs these reservations. The NDU ledger must
     * have accepted this exact source before its temporary hold is lifted. */
    public void confirmVideoObligation(Item item,String request){
        confirmSelectionObligation(item,request,"downloader/video-selection");
    }
    public void confirmNovelObligation(Item item,String request){
        confirmSelectionObligation(item,request,"downloader/novel-selection");
    }
    public void confirmComicObligation(Item item,String request){
        confirmSelectionObligation(item,request,"downloader/comic-selection");
    }
    private void confirmSelectionObligation(Item item,String request,String kind){
        if(item==null||!kind.equals(item.sourceKind)||request==null||request.isBlank())
            throw new IllegalArgumentException("Missing verified selection");
        Database helper=new Database(app);
        try{
            ContentValues accepted=new ContentValues();
            accepted.put("queued_at",System.currentTimeMillis());
            int updated=helper.getWritableDatabase().update("gallery_route_outbox",accepted,
                "location_id=? AND EXISTS (SELECT 1 FROM locations WHERE id=gallery_route_outbox.location_id "+
                "AND source_kind=? AND account_key=? AND sha256=? AND origin_key=?)",
                new String[]{Long.toString(item.locationId),item.sourceKind,item.accountKey,item.sha256,
                    NexusOriginalStore.sourceKey(request)});
            if(updated!=1)throw new IllegalStateException("Selection obligation changed");
        }finally{helper.close();}
    }

    /** Recover the crash window between committing bytes and the outbox
     * insertion, including bytes deduplicated against an existing library file. */
    public List<Item> pendingGalleryPublications(long afterId,int limit){
        return pendingGalleryPublications(afterId,Long.MAX_VALUE,limit);
    }
    public List<Item> pendingGalleryPublications(long afterId,long ceiling,int limit){
        return pendingGalleryPublications(afterId,ceiling,limit,false);
    }
    List<Item> pendingGalleryPublications(long afterId,long ceiling,int limit,boolean phoneOnly){
        return pendingGalleryPublications(afterId,ceiling,limit,phoneOnly,null,null);
    }
    List<Item> pendingPhoneIntakes(String upload,String browser,long afterId,long ceiling,int limit){
        if(upload==null||browser==null||!upload.matches("[0-9a-f-]{36}")||!browser.matches("[0-9a-f-]{36}"))
            throw new IllegalArgumentException("Invalid phone intake scope");
        return pendingGalleryPublications(afterId,ceiling,limit,true,upload,browser);
    }
    private List<Item> pendingGalleryPublications(long afterId,long ceiling,int limit,boolean phoneOnly,String upload,String browser){
        if(afterId<0||ceiling<afterId||limit<1||limit>200)throw new IllegalArgumentException("Invalid recovery page");
        ArrayList<Item> rows=new ArrayList<>();Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "+
            "FROM gallery_route_outbox q JOIN locations l ON l.id=q.location_id JOIN originals o ON o.sha256=l.sha256 "+
            "WHERE q.queued_at=0 AND l.source_kind NOT IN ('downloader/video-selection','downloader/comic-selection','downloader/novel-selection','downloader-direct') "+
            (phoneOnly?"AND l.source_kind='downloader/phone-upload' ":"")+
            "AND q.location_id>? AND q.location_id<=? "+
            (upload==null?"":"AND l.account_key=? AND EXISTS (SELECT 1 FROM phone_upload_folders f "+
                "WHERE f.origin_key=l.origin_key AND f.browser_scope=?) ")+
            "ORDER BY q.location_id LIMIT ?",
            upload==null?new String[]{Long.toString(afterId),Long.toString(ceiling),Integer.toString(limit)}:
                new String[]{Long.toString(afterId),Long.toString(ceiling),upload,browser,Integer.toString(limit)})){
            while(c.moveToNext())rows.add(item(c));
        }finally{helper.close();}
        return rows;
    }
    public Item findSourceIdentity(String kind,String account,String source){
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery("SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.source_kind=? AND l.account_key=? AND l.origin_key=? ORDER BY l.id DESC LIMIT 1",
                new String[]{kind,account,NexusOriginalStore.sourceKey(source)})){
            return c.moveToFirst()?item(c):null;
        }finally{helper.close();}
    }

    /** Reopen the recorded digest of this exact source, not a newer revision
     * or an account/location that happens to contain the same bytes. */
    public Item findSourceRevision(String kind,String account,String source,String sha){
        requireRatingIdentity(sha);
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "+
            "FROM locations l JOIN originals o ON o.sha256=l.sha256 "+
            "WHERE l.sha256=? AND l.source_kind=? AND l.account_key=? AND l.origin_key=?",
            new String[]{sha,kind,account,NexusOriginalStore.sourceKey(source)})){
            return c.moveToFirst()?item(c):null;
        }finally{helper.close();}
    }

    public static final class CleanupFailure {
        public final String sha256,account,error;
        public final long fsId,retryAfter;
        CleanupFailure(String sha,String account,long fsId,String error,long retryAfter){
            sha256=sha;this.account=account;this.fsId=fsId;this.error=error;this.retryAfter=retryAfter;
        }
    }
    public List<CleanupFailure> cleanupFailures(){
        ArrayList<CleanupFailure> rows=new ArrayList<>();Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery("SELECT sha256,account,fs_id,last_error,retry_after FROM staging_cleanup ORDER BY updated_at DESC LIMIT 100",null)){
            while(c.moveToNext())rows.add(new CleanupFailure(c.getString(0),c.getString(1),c.getLong(2),c.getString(3),c.getLong(4)));
        }finally{helper.close();}
        return rows;
    }
    /** Exact failures for a bounded board/archive window, including rows
     * outside the recent cleanup list. Never match an account by SHA alone. */
    public List<CleanupFailure> publicationCleanups(Collection<String> hashes){
        LinkedHashSet<String> unique=new LinkedHashSet<>(hashes);
        if(unique.isEmpty())return Collections.emptyList();
        if(unique.size()>500)throw new IllegalArgumentException("Publication window required");
        for(String sha:unique)requireRatingIdentity(sha);
        String marks=String.join(",",Collections.nCopies(unique.size(),"?"));
        ArrayList<CleanupFailure> rows=new ArrayList<>();Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT sha256,account,fs_id,last_error,retry_after FROM staging_cleanup WHERE sha256 IN ("+marks+")",
            unique.toArray(new String[0]))){
            while(c.moveToNext())rows.add(new CleanupFailure(c.getString(0),c.getString(1),c.getLong(2),c.getString(3),c.getLong(4)));
        }finally{helper.close();}
        return rows;
    }
    public int cleanupOutstanding(String account){
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT count(*) FROM staging_cleanup c JOIN publication_staging s ON c.sha256=s.sha256 "+
            "WHERE c.account=? AND NOT EXISTS(SELECT 1 FROM locations held WHERE held.sha256=c.sha256 AND held.source_kind IN ('nexus-translation','nexus-comic-release')) "+
            "AND NOT EXISTS(SELECT 1 FROM local_evictions e WHERE e.sha256=c.sha256 AND e.state='EVICTED')",
            new String[]{account})){
            return c.moveToFirst()?c.getInt(0):0;
        }finally{helper.close();}
    }
    public long cleanupRetryAt(String sha){
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery("SELECT retry_after FROM staging_cleanup WHERE sha256=?",new String[]{sha})){
            return c.moveToFirst()?c.getLong(0):0L;
        }finally{helper.close();}
    }
    public boolean retryCleanup(CleanupFailure shown){
        requireRatingIdentity(shown.sha256);
        Database helper=new Database(app);
        ContentValues values=new ContentValues();values.put("retry_after",0L);
        try{return helper.getWritableDatabase().update("staging_cleanup",values,
            "sha256=? AND account=? AND fs_id=? AND retry_after=? AND last_error=?",
            new String[]{shown.sha256,shown.account,Long.toString(shown.fsId),Long.toString(shown.retryAfter),shown.error})==1;}
        finally{helper.close();}
    }
    public void cleanupFailed(RemoteLocation remote,String error){
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();db.beginTransaction();
            try{
                int attempts=0;
                try(Cursor c=db.rawQuery("SELECT attempts FROM staging_cleanup WHERE sha256=?",new String[]{remote.sha256})){
                    if(c.moveToFirst())attempts=c.getInt(0);
                }
                long now=System.currentTimeMillis();ContentValues row=new ContentValues();
                row.put("sha256",remote.sha256);row.put("account",remote.account);row.put("fs_id",remote.fsId);
                row.put("attempts",Math.min(attempts+1,1000));row.put("last_error",label(error,"Temporary cleanup failed"));
                row.put("updated_at",now);row.put("retry_after",now+Math.min(3600000L,30000L<<Math.min(attempts,7)));
                db.insertWithOnConflict("staging_cleanup",null,row,SQLiteDatabase.CONFLICT_REPLACE);
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }

    public List<Item> publicationStaging(int limit){
        if(limit<1||limit>200)throw new IllegalArgumentException("Invalid staged page limit");
        ArrayList<Item> rows=new ArrayList<>();
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "+
            "FROM publication_staging s JOIN originals o ON o.sha256=s.sha256 "+
            "JOIN locations l ON l.id=(SELECT MIN(p.id) FROM locations p WHERE p.sha256=s.sha256 "+
            "AND p.source_kind<>'cloud-verified' AND (p.source_kind<>'nexus-translation' OR EXISTS (SELECT 1 FROM content_relations c WHERE c.output_sha=p.sha256 AND c.kind='translated_from'))) "+
            "WHERE NOT EXISTS (SELECT 1 FROM local_evictions e WHERE e.sha256=s.sha256) "+
            "AND NOT EXISTS (SELECT 1 FROM locations held WHERE held.sha256=s.sha256 AND held.source_kind IN ('nexus-translation','nexus-comic-release')) "+
            "ORDER BY l.id DESC LIMIT ?",new String[]{Integer.toString(limit)})){
            while(c.moveToNext())rows.add(item(c));
        }finally{helper.close();}
        return rows;
    }

    public static final class RemoteLocation {
        public final String account,path,md5,sha256;
        public final long fsId,length,verifiedAt;
        public final boolean pinned;
        RemoteLocation(Cursor c){
            account=c.getString(0);fsId=c.getLong(1);path=c.getString(2);length=c.getLong(3);
            md5=c.getString(4);sha256=c.getString(5);pinned=c.getInt(6)!=0;verifiedAt=c.getLong(7);
        }
    }
    private static void remoteIdentity(String account,long fsId,String path,long bytes,String md5){
        if(account==null||!account.matches("[0-9a-f-]{36}")||fsId<=0||path==null||!path.startsWith("/")||
            path.length()>4096||bytes<=0||md5==null||(!md5.isEmpty()&&!md5.matches("[0-9a-f]{32}")))
            throw new IllegalArgumentException("Invalid remote location identity");
    }
    public RemoteLocation remote(String account,long fsId){
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery("SELECT account,fs_id,path,bytes,remote_md5,sha256,pinned,verified_at FROM remote_locations WHERE account=? AND fs_id=?",
            new String[]{account,Long.toString(fsId)})){
            return c.moveToFirst()?new RemoteLocation(c):null;
        }finally{helper.close();}
    }
    /** Called only after a complete remote stream is independently SHA-256
     * and MD5 verified against a freshly revalidated scoped object. No bytes
     * are fabricated or removed; the original is registered as cloud-only. */
    Item registerVerifiedRemote(String sha,String account,long fsId,String path,long bytes,String md5,String mime,String displayName)throws IOException{
        return registerVerifiedRemoteFromReadback(sha,account,fsId,path,bytes,md5,mime,displayName,System.currentTimeMillis());
    }
    /** A caller with an exact retained full-byte receipt may transfer its
     * actual readback time (zero for an older exact receipt that did not
     * record it), without pretending today was another independent read. The caller must first
     * revalidate the same current provider revision and all content evidence. */
    Item registerVerifiedRemoteFromReadback(String sha,String account,long fsId,String path,long bytes,String md5,
                                          String mime,String displayName,long proofAt)throws IOException{
        requireRatingIdentity(sha);remoteIdentity(account,fsId,path,bytes,md5);
        if(!md5.matches("[0-9a-f]{32}"))throw new IOException("Verified cloud checksum required");
        String type=canonicalComicMime(displayName,label(mime,"application/octet-stream").toLowerCase(Locale.ROOT));
        if(!type.matches("[a-z0-9][a-z0-9.+-]*/[a-z0-9][a-z0-9.+-]*"))type="application/octet-stream";
        Database helper=new Database(app);
        SQLiteDatabase db=helper.getWritableDatabase();
        long now=System.currentTimeMillis();
        if(proofAt<0||proofAt>now){helper.close();throw new IOException("Invalid complete-readback time");}
        boolean newProof=false;
        db.beginTransaction();
        try{
            try(Cursor c=db.rawQuery("SELECT byte_length FROM originals WHERE sha256=?",new String[]{sha})){
                if(c.moveToFirst()&&c.getLong(0)!=bytes)throw new IOException("Canonical length conflict");
            }
            boolean pinned=false;
            try(Cursor c=db.rawQuery("SELECT sha256,bytes,remote_md5,pinned FROM remote_locations WHERE account=? AND fs_id=?",new String[]{account,Long.toString(fsId)})){
                if(c.moveToFirst()){
                    if(!sha.equals(c.getString(0))||c.getLong(1)!=bytes||(!c.getString(2).isEmpty()&&!md5.equals(c.getString(2))))
                        throw new IOException("Cloud identity conflicts with an existing binding");
                    pinned=c.getInt(3)!=0;
                }
            }
            ContentValues original=new ContentValues();
            original.put("sha256",sha);original.put("byte_length",bytes);original.put("mime",type);original.put("verified_at",now);
            db.insertWithOnConflict("originals",null,original,SQLiteDatabase.CONFLICT_IGNORE);
            ContentValues location=new ContentValues();
            location.put("sha256",sha);location.put("source_kind","cloud-verified");location.put("account_key",account);
            location.put("origin_key",NexusOriginalStore.sourceKey("terabox:"+account+":"+fsId));
            location.put("display_name",label(displayName,sha));location.put("created_at",now);
            db.insertWithOnConflict("locations",null,location,SQLiteDatabase.CONFLICT_IGNORE);
            ContentValues remote=new ContentValues();
            remote.put("account",account);remote.put("fs_id",fsId);remote.put("path",path);remote.put("bytes",bytes);
            remote.put("remote_md5",md5);remote.put("sha256",sha);remote.put("pinned",pinned?1:0);remote.put("verified_at",now);
            if(db.insertWithOnConflict("remote_locations",null,remote,SQLiteDatabase.CONFLICT_REPLACE)<0)throw new IOException("Cloud location not stored");
            try(Cursor c=db.rawQuery("SELECT verified_at FROM remote_content_proofs WHERE account=? AND fs_id=? AND sha256=? AND bytes=? AND md5=?",
                new String[]{account,Long.toString(fsId),sha,Long.toString(bytes),md5})){
                if(c.moveToFirst())proofAt=Math.max(proofAt,c.getLong(0));
                else newProof=true;
            }
            ContentValues proof=new ContentValues();
            proof.put("account",account);proof.put("fs_id",fsId);proof.put("sha256",sha);proof.put("bytes",bytes);proof.put("md5",md5);proof.put("verified_at",proofAt);
            if(db.insertWithOnConflict("remote_content_proofs",null,proof,SQLiteDatabase.CONFLICT_REPLACE)<0)throw new IOException("Cloud proof not stored");
            db.setTransactionSuccessful();
        }finally{db.endTransaction();helper.close();}
        Item item=findSourceIdentity("cloud-verified",account,"terabox:"+account+":"+fsId);
        if(item==null||!sha.equals(item.sha256))throw new IOException("Cloud original not indexed at its selected location");
        // A verified cloud book has the same indexing/translation eligibility as
        // a staged original. Registration itself never creates a local copy.
        if(NexusBookIndex.privateTextSupported(item.mime,item.displayName)){
            try{new NexusBookIndex(app).enqueueAutomatic(item);}
            catch(RuntimeException failure){
                android.util.Log.w("NexusRegistry","Verified cloud book indexing could not be scheduled",failure);
            }
        }
        if(newProof)try{NexusAutomaticRatingDeletion.sourceProofAvailable(app,sha);}
        catch(RuntimeException failure){android.util.Log.w("NexusRegistry","New exact rating source scheduling unavailable",failure);}
        return item;
    }
    /** Proof lookup for one selected upload/original, never a paged list
     * of recent locations sharing this SHA. Match the same binding again
     * inside the query in case publication or a move raced the initial read. */
    boolean hasVerifiedCloudLocation(RemoteLocation selected){
        return selected!=null&&hasVerifiedCloudLocation(selected.account,selected.fsId,selected.path,selected.length,
            selected.md5,selected.sha256);
    }
    public boolean hasVerifiedCloudLocation(String account,long fsId,String path,long bytes,String md5,String sha){
        if(md5==null||!md5.matches("[0-9a-f]{32}"))return false;
        requireRatingIdentity(sha);
        remoteIdentity(account,fsId,path,bytes,md5);
        Database helper=new Database(app);
        try{return verifiedLocation(helper.getReadableDatabase(),account,fsId,path,bytes,md5,sha,false);}
        finally{helper.close();}
    }
    /** Timestamp of the complete exact-content readback, not the mutable
     * metadata binding's refreshed clock. A duplicate study must not reuse
     * a proof older than its observed current provider modification. */
    long verifiedCloudReadbackAt(String account,long fsId,String path,long bytes,String md5,String sha){
        if(md5==null||!md5.matches("[0-9a-f]{32}"))return 0L;
        requireRatingIdentity(sha);remoteIdentity(account,fsId,path,bytes,md5);
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT p.verified_at FROM remote_locations r JOIN remote_content_proofs p ON p.account=r.account AND p.fs_id=r.fs_id "+
            "AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5 "+
            "WHERE r.account=? AND r.fs_id=? AND r.path=? AND r.bytes=? AND r.remote_md5=? AND r.sha256=?",
            new String[]{account,Long.toString(fsId),path,Long.toString(bytes),md5,sha})){
            return c.moveToFirst()?c.getLong(0):0L;
        }finally{helper.close();}
    }
    private static boolean verifiedLocation(SQLiteDatabase db,String account,long fsId,String path,
            long bytes,String md5,String sha,boolean staging){
        try(Cursor c=db.rawQuery(
            "SELECT 1 FROM remote_locations r JOIN remote_content_proofs p ON p.account=r.account AND p.fs_id=r.fs_id "+
            "AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5 "+
            "WHERE r.account=? AND r.fs_id=? AND r.path=? AND r.bytes=? AND r.remote_md5=? AND r.sha256=?"+
            (staging?" AND r.pinned=0 AND p.verified_at>0":"")+" LIMIT 1",
            new String[]{account,Long.toString(fsId),path,Long.toString(bytes),md5,sha})){
            return c.moveToFirst();
        }
    }
    /** Find an already verified independent copy in the intended destination.
     * Both content proofs must match their exact registered object revisions;
     * matching provider MD5 or filenames alone are never SHA-256 evidence.
     * A caller must still check the candidate against the live cloud object. */
    RemoteLocation verifiedDuplicateAtDestination(String account,long fsId,String path,long bytes,String md5,String destination){
        remoteIdentity(account,fsId,path,bytes,md5);
        if(!md5.matches("[0-9a-f]{32}")||destination==null||!destination.startsWith("/"))return null;
        String prefix=destination.equals("/")?"/":destination+"/";
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT r.account,r.fs_id,r.path,r.bytes,r.remote_md5,r.sha256,r.pinned,r.verified_at "+
            "FROM remote_locations src JOIN remote_content_proofs sp ON sp.account=src.account AND sp.fs_id=src.fs_id "+
            "AND sp.sha256=src.sha256 AND sp.bytes=src.bytes AND sp.md5=src.remote_md5 "+
            "JOIN remote_locations r ON r.account=src.account AND r.sha256=src.sha256 AND r.bytes=src.bytes AND r.remote_md5=src.remote_md5 "+
            "JOIN remote_content_proofs rp ON rp.account=r.account AND rp.fs_id=r.fs_id AND rp.sha256=r.sha256 AND rp.bytes=r.bytes AND rp.md5=r.remote_md5 "+
            "WHERE src.account=? AND src.fs_id=? AND src.path=? AND src.bytes=? AND src.remote_md5=? "+
            "AND r.fs_id<>src.fs_id AND r.path<>src.path AND substr(r.path,1,length(?))=? "+
            "AND instr(substr(r.path,length(?)+1),'/')=0 AND length(r.path)>length(?) "+
            "ORDER BY rp.verified_at DESC,r.fs_id LIMIT 1",
            new String[]{account,Long.toString(fsId),path,Long.toString(bytes),md5,prefix,prefix,prefix,prefix})){
            return c.moveToFirst()?new RemoteLocation(c):null;
        }finally{helper.close();}
    }
    public List<RemoteLocation> verifiedCloudLocations(String sha){
        requireRatingIdentity(sha);
        ArrayList<RemoteLocation> rows=new ArrayList<>();
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT r.account,r.fs_id,r.path,r.bytes,r.remote_md5,r.sha256,r.pinned,r.verified_at FROM remote_locations r JOIN remote_content_proofs p ON p.account=r.account AND p.fs_id=r.fs_id AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5 WHERE r.sha256=? ORDER BY p.verified_at DESC LIMIT 100",new String[]{sha})){
            while(c.moveToNext())rows.add(new RemoteLocation(c));
        }finally{helper.close();}
        return rows;
    }
    // Only the explicit offline approval path can add a pin. Readback and
    // publication may preserve a pin but cannot create one.
    /** Only callers that read and verified every final remote byte against
     * the registered original use this path. Preserve the existing location
     * and commit its exact-content proof with the binding in one transaction. */
    void bindReadbackRemote(Item item,String account,long fsId,String path,long bytes,String md5,long verifiedAt)throws IOException{
        if(md5==null||!md5.matches("[0-9a-f]{32}")||verifiedAt<=0||Math.abs(System.currentTimeMillis()-verifiedAt)>300000L)
            throw new IOException("Fresh complete cloud readback required");
        bindRemote(item,account,fsId,path,bytes,md5,verifiedAt,null);
    }
    /** An authenticated local digest witness can resume a publication after
     * interruption, without converting its original readback timestamp into
     * a fictional new verification. Caller freshly confirmed the exact
     * checksum-qualified same account/object/path/revision immediately before
     * this admission. Never callable for a metadata-only provider receipt. */
    void bindRevalidatedReadbackRemote(Item item,String account,long fsId,String path,long bytes,String md5,
            long readbackAt,long metadataVerifiedAt)throws IOException{
        bindRevalidatedReadbackRemote(item,account,fsId,path,bytes,md5,readbackAt,metadataVerifiedAt,null);
    }
    void bindRevalidatedReadbackRemote(Item item,String account,long fsId,String path,long bytes,String md5,
            long readbackAt,long metadataVerifiedAt,NexusLocalPublicationProof.Witness localProof)throws IOException{
        long now=System.currentTimeMillis();
        if(md5==null||!md5.matches("[0-9a-f]{32}")||readbackAt<=0||readbackAt>metadataVerifiedAt||
            metadataVerifiedAt<=0||Math.abs(now-metadataVerifiedAt)>300000L)
            throw new IOException("Fresh exact original revision confirmation required");
        bindRemote(item,account,fsId,path,bytes,md5,readbackAt,localProof);
    }
    private void bindRemote(Item item,String account,long fsId,String path,long bytes,String md5,long readbackAt,
            NexusLocalPublicationProof.Witness localProof)throws IOException{
        boolean pinned=false;
        remoteIdentity(account,fsId,path,bytes,md5);
        if(item==null||item.length!=bytes)throw new IOException("Verified content required for remote binding");
        Database helper=new Database(app);
        SQLiteDatabase db=helper.getWritableDatabase();
        db.beginTransaction();
        try{
            boolean absent;
            if(localProof!=null){
                // Complete local bytes were verified outside this write
                // transaction. Only the exact selected row and unchanged
                // descriptor/path identity can reuse that evidence.
                try(Cursor c=db.rawQuery("SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "+
                    "FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.id=? AND l.sha256=?",
                    new String[]{Long.toString(item.locationId),item.sha256})){
                    if(!c.moveToFirst()||!item.registeredSelectionKey().equals(item(c).registeredSelectionKey()))
                        throw new IOException("Selected registered original changed before publication admission");
                }
                File local=new File(new File(privateRoot,"originals"),item.sha256);
                localProof.requireCurrent(item,local,md5);
                absent=localProof.getAbsent();
            }else{
                absent=!verifyOriginal(item);
                if(absent&&(readbackAt<=0||localPresent(item)))
                    throw new IOException("Verified content required for remote binding");
            }
            if(absent){
                // Only conclusively absent local staging can recover via
                // complete exact remote readback; damaged present bytes
                // are not absence and never grant publication.
                if(readbackAt<=0)throw new IOException("Verified content required for remote binding");
                try(Cursor c=db.rawQuery("SELECT byte_length FROM originals WHERE sha256=?",
                    new String[]{item.sha256})){
                    if(!c.moveToFirst()||c.getLong(0)!=bytes)
                        throw new IOException("Registered original identity unavailable");
                }
            }
            try(Cursor c=db.rawQuery("SELECT sha256,bytes,remote_md5,pinned FROM remote_locations WHERE account=? AND fs_id=?",
                new String[]{account,Long.toString(fsId)})){
                if(c.moveToFirst()){
                    if(!item.sha256.equals(c.getString(0))||bytes!=c.getLong(1)||
                        (!md5.isEmpty()&&!c.getString(2).isEmpty()&&!md5.equals(c.getString(2))))
                        throw new IOException("Remote object identity changed; existing binding retained");
                    pinned=pinned||c.getInt(3)!=0;
                    if(md5.isEmpty())md5=c.getString(2);
                }
            }
            ContentValues row=new ContentValues();
            row.put("account",account);row.put("fs_id",fsId);row.put("path",path);row.put("bytes",bytes);
            row.put("remote_md5",md5);row.put("sha256",item.sha256);row.put("pinned",pinned?1:0);
            row.put("verified_at",System.currentTimeMillis());
            if(db.insertWithOnConflict("remote_locations",null,row,SQLiteDatabase.CONFLICT_REPLACE)<0)
                throw new IOException("Remote location not recorded");
            if(readbackAt>0){
                ContentValues proof=new ContentValues();
                proof.put("account",account);proof.put("fs_id",fsId);proof.put("sha256",item.sha256);
                proof.put("bytes",bytes);proof.put("md5",md5);proof.put("verified_at",readbackAt);
                if(db.insertWithOnConflict("remote_content_proofs",null,proof,SQLiteDatabase.CONFLICT_REPLACE)<0)
                    throw new IOException("Cloud readback proof not stored");
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();helper.close();}
    }
    public void noteRemoteMove(String account,long fsId,String oldPath,String newPath,long bytes,String md5){
        remoteIdentity(account,fsId,newPath,bytes,md5);
        Database helper=new Database(app);
        try{
            helper.getWritableDatabase().execSQL("UPDATE remote_locations SET path=?,verified_at=? WHERE account=? AND fs_id=? AND bytes=? AND path=? AND (remote_md5='' OR ?='' OR remote_md5=?)",
                new Object[]{newPath,System.currentTimeMillis(),account,fsId,bytes,oldPath,md5,md5});
        }finally{helper.close();}
    }
    /** Reconcile a freshly live-confirmed, unique indexed location of the
     * same SHA-certified provider object. A path move does not constitute
     * another full byte readback. Keep both original proof and metadata
     * verification timestamps unchanged, and never retire an absent row. */
    boolean rebindVerifiedRemotePath(RemoteLocation old,String newPath){
        if(old==null||old.md5==null||!old.md5.matches("[0-9a-f]{32}")||old.path.equals(newPath))return false;
        requireRatingIdentity(old.sha256);remoteIdentity(old.account,old.fsId,newPath,old.length,old.md5);
        Database helper=new Database(app);
        SQLiteDatabase db=helper.getWritableDatabase();db.beginTransactionNonExclusive();
        try{
            if(!verifiedLocation(db,old.account,old.fsId,old.path,old.length,old.md5,old.sha256,false))return false;
            // Immutable publication/eviction custody receipts bind the
            // original path independently. Do not rewrite those bindings
            // through this ordinary registered-original recovery; their
            // explicit receipt-aware reconciliation remains separate.
            if(exists(db,"SELECT 1 FROM local_evictions WHERE sha256=? AND account=? AND fs_id=?",old.sha256,old.account,Long.toString(old.fsId))||
                exists(db,"SELECT 1 FROM locations WHERE sha256=? AND source_kind<>'cloud-verified'",old.sha256))return false;
            if(!exists(db,"SELECT 1 FROM locations WHERE source_kind='cloud-verified' AND account_key=? AND sha256=? AND origin_key=?",
                old.account,old.sha256,NexusOriginalStore.sourceKey("terabox:"+old.account+":"+old.fsId)))return false;
            // Do not overwrite a competing provider identity at this path.
            if(exists(db,"SELECT 1 FROM remote_locations WHERE account=? AND path=? AND fs_id<>?",old.account,newPath,Long.toString(old.fsId)))return false;
            ContentValues changed=new ContentValues();changed.put("path",newPath);
            if(db.update("remote_locations",changed,"account=? AND fs_id=? AND path=? AND bytes=? AND remote_md5=? AND sha256=? AND verified_at=?",
                new String[]{old.account,Long.toString(old.fsId),old.path,Long.toString(old.length),old.md5,old.sha256,Long.toString(old.verifiedAt)})!=1)return false;
            // Deliberately preserve the registered name as well: it is
            // part of the retained Reader selection key. Provider Gallery
            // already displays the current path's actual filename.
            db.setTransactionSuccessful();return true;
        }finally{db.endTransaction();helper.close();}
    }
    private static final String RELOCATION_ELIGIBLE=" FROM remote_locations r JOIN remote_content_proofs p ON "+
        "p.account=r.account AND p.fs_id=r.fs_id AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5 "+
        "WHERE r.account=? AND p.verified_at>0 AND length(r.remote_md5)=32 "+
        "AND NOT EXISTS(SELECT 1 FROM locations other WHERE other.sha256=r.sha256 AND other.source_kind<>'cloud-verified') "+
        "AND EXISTS(SELECT 1 FROM locations l WHERE l.sha256=r.sha256 AND l.account_key=r.account AND l.source_kind='cloud-verified') "+
        "AND NOT EXISTS(SELECT 1 FROM local_evictions e WHERE e.sha256=r.sha256 AND e.account=r.account AND e.fs_id=r.fs_id)";
    private static final String RELOCATION_COLUMNS="SELECT r.account,r.fs_id,r.path,r.bytes,r.remote_md5,r.sha256,r.pinned,r.verified_at";
    long relocationCeiling(String account){
        Database h=new Database(app);
        try(Cursor row=h.getReadableDatabase().rawQuery("SELECT COALESCE(MAX(fs_id),0) FROM remote_locations WHERE account=?",new String[]{account})){
            if(!row.moveToFirst())throw new IllegalStateException("Registry frontier unavailable");return row.getLong(0);
        }finally{h.close();}
    }
    java.util.List<RemoteLocation> relocationBaseline(String account,long after,long ceiling,int limit){
        Database h=new Database(app);java.util.ArrayList<RemoteLocation> found=new java.util.ArrayList<>();
        try(Cursor row=h.getReadableDatabase().rawQuery(RELOCATION_COLUMNS+RELOCATION_ELIGIBLE+
            " AND r.fs_id>? AND r.fs_id<=? ORDER BY r.fs_id LIMIT ?",
            new String[]{account,Long.toString(after),Long.toString(ceiling),Integer.toString(Math.max(1,Math.min(128,limit)))})){
            while(row.moveToNext())found.add(new RemoteLocation(row));return found;
        }finally{h.close();}
    }
    /** One indexed Registry join per catalogue page, not one helper/DB
     * open per Library object. IDs remain provider-account scoped. */
    java.util.List<RemoteLocation> relocationCandidates(String account,long[] ids){
        if(ids==null||ids.length==0)return java.util.Collections.emptyList();
        if(ids.length>256)throw new IllegalArgumentException("Relocation page too large");
        String[] args=new String[ids.length+1];args[0]=account;
        for(int i=0;i<ids.length;i++)args[i+1]=Long.toString(ids[i]);
        Database h=new Database(app);java.util.ArrayList<RemoteLocation> found=new java.util.ArrayList<>();
        SQLiteDatabase db=h.getReadableDatabase();
        try(Cursor row=db.rawQuery(RELOCATION_COLUMNS+RELOCATION_ELIGIBLE+
            " AND r.fs_id IN ("+String.join(",",java.util.Collections.nCopies(ids.length,"?"))+")",args)){
            while(row.moveToNext()){
                RemoteLocation remote=new RemoteLocation(row);
                if(exists(db,"SELECT 1 FROM locations WHERE sha256=? AND account_key=? AND source_kind='cloud-verified' AND origin_key=?",
                    remote.sha256,remote.account,NexusOriginalStore.sourceKey("terabox:"+remote.account+":"+remote.fsId)))found.add(remote);
            }
            return found;
        }finally{h.close();}
    }
    File offlineCandidate()throws IOException{return NexusOriginalStore.pinCandidate(privateRoot);}

    // The folder and scratch locks are held until this call returns. All
    // expensive readback finishes before opening the writable transaction.
    Item adoptOfflinePin(String name,String mime,long length,String sha,NexusOfflinePins.Approval approval,
                         java.util.function.BooleanSupplier ready)throws IOException{
        remoteIdentity(approval.account,approval.fsId,approval.path,length,approval.md5);
        return NexusPublicationLock.withLock(app.getFilesDir(),()->{
            if(!ready.getAsBoolean())throw new InterruptedIOException("Offline selection changed");
            NexusOriginalStore.VerifiedFile file=NexusOriginalStore.adoptPin(privateRoot,length,sha,approval.stopped);
            if(approval.stopped.getAsBoolean())throw new InterruptedIOException("Offline pin stopped");
            return registerVerified(file,name,registeredMime(name,mime),"terabox",approval.account,
                    NexusOfflinePins.origin(approval.account,approval.fsId),false,null,null,null,false,approval);
        });
    }

    RemoteLocation exactOfflinePin(Item item){
        if(item==null)return null;
        if("cloud-verified".equals(item.sourceKind)){
            RemoteLocation exact=exactVerifiedCloudLocation(item);
            return exact!=null&&exact.pinned?exact:null;
        }
        if(!"terabox".equals(item.sourceKind))return null;
        Database helper=new Database(app);
        try{return NexusOfflinePins.exactDownload(helper.getReadableDatabase(),item);}
        finally{helper.close();}
    }

    Item pinnedOriginal(RemoteLocation selected){
        if(selected==null||!selected.pinned)return null;
        String source="terabox:"+selected.account+":"+selected.fsId;
        for(String kind:new String[]{"terabox","cloud-verified"}){
            Item item=findSourceIdentity(kind,selected.account,source);
            if(item!=null&&NexusOfflinePins.same(selected,exactOfflinePin(item))&&localPresent(item))return item;
        }
        return null;
    }

    /** Unpin is an exact compare-and-set. It does not remove any bytes. */
    boolean unpin(RemoteLocation selected){
        Database helper=new Database(app);
        try{return NexusOfflinePins.unpin(helper.getWritableDatabase(),selected);}
        finally{helper.close();}
    }

    NexusOfflinePins.Page pinned(String query,RemoteLocation edge,boolean before){
        Database helper=new Database(app);
        try{return NexusOfflinePins.page(helper.getReadableDatabase(),query,edge,before,64);}
        finally{helper.close();}
    }
    public void recordDerivedPdfReceipt(String output,String source,long bytes,String format){
        if(output==null||source==null||!output.matches("[0-9a-f]{64}")||!source.matches("[0-9a-f]{64}")||
            bytes<=0||!Set.of("EPUB","ZIP").contains(format))throw new IllegalArgumentException("Invalid PDF conversion receipt");
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            db.beginTransactionNonExclusive();
            try{
                db.execSQL("INSERT OR IGNORE INTO pdf_source_receipts(output_sha,source_sha,source_bytes,format,created_at) VALUES(?,?,?,?,?)",
                    new Object[]{output,source,bytes,format,System.currentTimeMillis()});
                // If the original is independently registered, preserve the
                // ordinary relationship too. Otherwise the receipt is not a
                // fake original row or a second editable catalogue.
                db.execSQL("INSERT OR IGNORE INTO content_relations(output_sha,source_sha,kind,operation,created_at) "+
                    "SELECT ?,sha256,'derived_from',?,? FROM originals WHERE sha256=?",
                    new Object[]{output,NexusOriginalStore.sourceKey("pdf-edition-v1:"+format),System.currentTimeMillis(),source});
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }
    public boolean hasDerivedPdfReceipt(String output,String source,Long bytes,String format){
        Database helper=new Database(app);
        try{
            ArrayList<String> args=new ArrayList<>(Arrays.asList(output,format));
            String sql="SELECT 1 FROM pdf_source_receipts WHERE output_sha=? AND format=?";
            if(source!=null){sql+=" AND source_sha=?";args.add(source);}
            if(bytes!=null){sql+=" AND source_bytes=?";args.add(Long.toString(bytes));}
            try(Cursor c=helper.getReadableDatabase().rawQuery(sql+" LIMIT 1",args.toArray(new String[0]))){return c.moveToFirst();}
        }finally{helper.close();}
    }
    public void linkDerivative(String output,String source,String kind,String operation){
        if(output==null||source==null||!output.matches("[0-9a-f]{64}")||!source.matches("[0-9a-f]{64}")||
            !Set.of("derived_from","translated_from","extracted_from","assembled_from").contains(kind)||operation==null||operation.isBlank())
            throw new IllegalArgumentException("Invalid content relation");
        if(output.equals(source))return;
        Database helper=new Database(app);
        try{
            helper.getWritableDatabase().execSQL("INSERT OR IGNORE INTO content_relations(output_sha,source_sha,kind,operation,created_at) VALUES(?,?,?,?,?)",
                new Object[]{output,source,kind,NexusOriginalStore.sourceKey(operation),System.currentTimeMillis()});
        }finally{helper.close();}
    }
    /** A derived draft may be published only after it has a recorded source.
     * Account scope follows that source rather than whichever account was
     * selected in the UI when background translation happened to finish. */
    public boolean hasTranslationSource(String sha){
        requireRatingIdentity(sha);
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT 1 FROM content_relations WHERE output_sha=? AND kind='translated_from' LIMIT 1",
            new String[]{sha})){
            return c.moveToFirst();
        }finally{helper.close();}
    }
    /** Exact immutable derivative relationship, including the actual
     * translation revision; a filename or generic relation is insufficient. */
    public boolean translationSourceMatches(String output,String source,String revision){
        requireRatingIdentity(output);requireRatingIdentity(source);
        if(revision==null||revision.isBlank())return false;
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT 1 FROM content_relations WHERE output_sha=? AND source_sha=? AND kind='translated_from' AND operation=? LIMIT 1",
            new String[]{output,source,NexusOriginalStore.sourceKey(revision)})){
            return c.moveToFirst();
        }finally{helper.close();}
    }
    /** SHA-only publication history can safely resolve a restricted edition
     * only when there is exactly one such location. Zero means no edition;
     * negative means ambiguous or relation-only and is never ordinary data. */
    static long publicationEdition(SQLiteDatabase db,String sha){
        try(Cursor c=db.rawQuery("SELECT id FROM locations WHERE sha256=? AND source_kind IN ('nexus-translation','nexus-comic-release') LIMIT 2",new String[]{sha})){
            if(c.moveToFirst()){
                long first=c.getLong(0);
                return c.moveToNext()?-1L:first;
            }
        }
        // A missing location does not make a surviving same-digest alias or
        // a previously issued direct job ordinary unreviewed content.
        try(Cursor c=db.rawQuery("SELECT 1 FROM content_relations WHERE output_sha=? AND kind='translated_from' LIMIT 1",new String[]{sha})){
            return c.moveToFirst()?-1L:0L;
        }
    }
    long publicationEdition(String sha){
        requireRatingIdentity(sha);
        Database helper=new Database(app);
        try{return publicationEdition(helper.getReadableDatabase(),sha);}
        finally{helper.close();}
    }
    public Set<String> translationSourceAccounts(String sha){
        requireRatingIdentity(sha);
        java.util.HashSet<String> accounts=new java.util.HashSet<>();
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT DISTINCT r.account FROM content_relations c JOIN remote_locations r ON r.sha256=c.source_sha WHERE c.output_sha=? AND c.kind='translated_from'",
            new String[]{sha})){
            while(c.moveToNext())accounts.add(c.getString(0));
        }finally{helper.close();}
        return accounts;
    }
    public List<Item> related(String sha,int limit){
        return relatedWindow(sha,0L,false,limit,null);
    }

    /** Page after choosing the same representative location for every
     * related digest. Moving the bound into the grouped subquery would
     * resurrect a second alias when walking in the opposite direction. */
    List<Item> relatedWindow(String sha,long anchor,boolean previous,int limit,android.os.CancellationSignal stop){
        requireRatingIdentity(sha);
        if(limit<1||limit>100||anchor<0||(anchor==0&&previous))
            throw new IllegalArgumentException("Invalid related page");
        String comparison=anchor==0?"":previous?" AND l.id>?":" AND l.id<?";
        String[] args=anchor==0?new String[]{sha,sha,Integer.toString(limit)}:
            new String[]{sha,sha,Long.toString(anchor),Integer.toString(limit)};
        String sql="SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "+
            "FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.id IN "+
            "(SELECT MIN(l2.id) FROM locations l2 WHERE l2.sha256 IN "+
            "(SELECT output_sha FROM content_relations WHERE source_sha=? UNION "+
            "SELECT source_sha FROM content_relations WHERE output_sha=?) GROUP BY l2.sha256)"+
            comparison+" ORDER BY l.id "+(previous?"ASC":"DESC")+" LIMIT ?";
        Database helper=new Database(app);ArrayList<Item> rows=new ArrayList<>();
        try(Cursor c=helper.getReadableDatabase().rawQuery(sql,args,stop)){
            while(c.moveToNext()){
                if(stop!=null)stop.throwIfCanceled();
                rows.add(item(c));
            }
        }finally{helper.close();}
        return rows;
    }

    /** A displayed name or an equal digest elsewhere is never a selection.
     * Rejoin this edge and this representative in a single read. */
    Item relatedSelection(String sha,Item shown,android.os.CancellationSignal stop){
        requireRatingIdentity(sha);
        requireRatingIdentity(shown.sha256);
        String sql="SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "+
            "FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.id=? AND l.sha256=? "+
            "AND l.id=(SELECT MIN(loc.id) FROM locations loc WHERE loc.sha256=l.sha256) "+
            "AND EXISTS(SELECT 1 FROM content_relations c WHERE "+
            "(c.source_sha=? AND c.output_sha=l.sha256) OR (c.output_sha=? AND c.source_sha=l.sha256))";
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(sql,
                new String[]{Long.toString(shown.locationId),shown.sha256,sha,sha},stop)){
            if(!c.moveToFirst())return null;
            Item fresh=item(c);
            return shown.registeredSelectionKey().equals(fresh.registeredSelectionKey())?fresh:null;
        }finally{helper.close();}
    }

    public boolean localPresent(Item item){
        if(item==null||!item.sha256.matches("[0-9a-f]{64}"))return false;
        return java.nio.file.Files.exists(new File(new File(privateRoot,"originals"),item.sha256).toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }
    private boolean hasDeviceLocation(SQLiteDatabase db,String sha){
        try(Cursor c=db.rawQuery("SELECT 1 FROM locations WHERE sha256=? AND source_kind<>'cloud-verified' LIMIT 1",new String[]{sha})){
            return c.moveToFirst();
        }
    }
    /** A manual upload of an existing edition is an extra copy, not a
     * cleanup grant over its original staging record. Restrict phone-ledger
     * cleanup to temporary bytes owned exclusively by phone intake. */
    public boolean phoneOwnedStage(String sha,String browser,String upload){
        requireRatingIdentity(sha);
        Database helper=new Database(app);
        try{return phoneOwnedStage(helper.getReadableDatabase(),sha,browser,upload);}
        finally{helper.close();}
    }
    private boolean phoneOwnedStage(SQLiteDatabase db,String sha,String browser,String upload){
        try(Cursor c=db.rawQuery(
            "SELECT 1 FROM publication_staging s JOIN locations l ON l.sha256=s.sha256 "+
            "JOIN gallery_routes r ON r.origin_key=l.origin_key AND r.account_scope=l.account_key "+
            "JOIN phone_upload_folders f ON f.origin_key=r.origin_key "+
            "JOIN gallery_route_outbox q ON q.location_id=l.id AND q.queued_at>0 "+
            "WHERE s.sha256=? AND l.source_kind='downloader/phone-upload' AND r.category='phone-upload' "+
            "AND f.browser_scope=? AND r.account_scope=? AND NOT EXISTS (SELECT 1 FROM locations other "+
            "WHERE other.sha256=s.sha256 AND other.source_kind NOT IN ('cloud-verified','downloader/phone-upload')) LIMIT 1",
            new String[]{sha,browser,upload})){
            return c.moveToFirst();
        }
    }
    /** Publication account bindings are independent of byte deduplication. */
    public Set<String> recordedPublicationAccounts(String sha){
        Database helper=new Database(app);
        try{return recordedPublicationAccounts(helper.getReadableDatabase(),sha);}
        finally{helper.close();}
    }
    private Set<String> recordedPublicationAccounts(SQLiteDatabase db,String sha){
        Set<String> out=new java.util.HashSet<>();
        try(Cursor c=db.rawQuery(
            "SELECT DISTINCT account_key FROM locations WHERE sha256=? AND (source_kind LIKE 'downloader/%' OR source_kind='downloader-direct')",
            new String[]{sha})){
            while(c.moveToNext()){
                String account=c.getString(0);
                if(account!=null&&account.matches("[0-9a-f-]{36}"))out.add(account);
            }
        }
        return out;
    }
    public record SharedVideoStaging(long location,String scope,String name,String destination,long folder,String category,String browser){}
    private record StagingRequirements(Set<String> legacy,List<SharedVideoStaging> shared){}
    private StagingRequirements stagingRequirements(SQLiteDatabase db,String sha){
        Set<String> legacy=new HashSet<>();
        List<SharedVideoStaging> shared=new ArrayList<>();
        // Same bytes do not merge legacy/modern obligations, even if both
        // use the same upload account. A completed activity may be removed
        // without deleting this exact Library-to-folder registration.
        try(Cursor c=db.rawQuery(
            "SELECT l.id,l.account_key,l.display_name,COALESCE(v.destination,r.destination),"+
            "COALESCE(v.folder_object,r.folder_object),CASE WHEN v.location_id IS NOT NULL THEN 'videos' ELSE r.category END,"+
            "COALESCE(v.browser_scope,b.browser_scope) FROM locations l "+
            "LEFT JOIN gallery_routes r ON r.origin_key=l.origin_key AND r.account_scope=l.account_key "+
            "AND r.category IN ('images','videos') AND l.source_kind='downloader/'||r.category AND r.folder_object>0 "+
            "LEFT JOIN adaptive_gallery_folders b ON b.origin_key=r.origin_key "+
            "LEFT JOIN video_selection_destinations v ON v.location_id=l.id AND l.source_kind='downloader/video-selection' "+
            "WHERE l.sha256=? AND (l.source_kind LIKE 'downloader/%' OR l.source_kind='downloader-direct')",
            new String[]{sha})){
            while(c.moveToNext()){
                String scope=c.getString(1);
                if(scope==null||!scope.matches("[0-9a-f-]{36}"))continue;
                if(c.isNull(4))legacy.add(scope);
                else shared.add(new SharedVideoStaging(c.getLong(0),scope,c.getString(2),c.getString(3),c.getLong(4),c.getString(5),c.getString(6)));
            }
        }
        return new StagingRequirements(legacy,shared);
    }
    /** The outbox gate may read only its own ledger and local settings. All
     * Registry facts are projected/checked on this connection, never by
     * reopening Registry while an eviction writer owns its transaction. */
    @FunctionalInterface public interface StagingCloudProof {
        boolean matches(String browser,long fsId,String path,long bytes,String md5);
    }
    @FunctionalInterface public interface ExactStagingGate {
        boolean allows(boolean phoneOwned,Set<String> legacy,List<SharedVideoStaging> shared,StagingCloudProof proof);
    }
    @FunctionalInterface public interface StagingGate {
        boolean allows(boolean phoneOwned,Set<String> requiredAccounts);
        default boolean allowsExact(boolean phoneOwned,Set<String> legacy,List<SharedVideoStaging> shared,StagingCloudProof proof){
            return shared.isEmpty()&&allows(phoneOwned,legacy);
        }
        default boolean allowsReadingEdition(long location,StagingCloudProof proof){return false;}
    }
    public record StagingAuthorization(RemoteLocation selected,String uploadScope,StagingGate gate){
        public StagingAuthorization{
            if(selected==null||uploadScope==null||!uploadScope.matches("[0-9a-f-]{36}")||gate==null)
                throw new IllegalArgumentException("Missing exact staging authorization");
        }
        public static StagingAuthorization withExact(RemoteLocation selected,String uploadScope,ExactStagingGate gate){
            Objects.requireNonNull(gate);
            return new StagingAuthorization(selected,uploadScope,new StagingGate(){
                @Override public boolean allows(boolean phoneOwned,Set<String> legacy){return false;}
                @Override public boolean allowsExact(boolean phoneOwned,Set<String> legacy,List<SharedVideoStaging> shared,StagingCloudProof proof){
                    return gate.allows(phoneOwned,legacy,shared,proof);
                }
            });
        }
        public static StagingAuthorization withReadingEdition(RemoteLocation selected,String uploadScope,long location,
                java.util.function.Predicate<StagingCloudProof> gate){
            if(location<=0)throw new IllegalArgumentException("Exact reading edition required");
            Objects.requireNonNull(gate);
            return new StagingAuthorization(selected,uploadScope,new StagingGate(){
                @Override public boolean allows(boolean phoneOwned,Set<String> required){return false;}
                @Override public boolean allowsReadingEdition(long current,StagingCloudProof proof){return location==current&&gate.test(proof);}
            });
        }
    }
    public boolean canReleaseStaging(RemoteLocation remote,StagingAuthorization approval){
        Database helper=new Database(app);
        try{return canReleaseStaging(helper.getReadableDatabase(),remote,approval);}
        finally{helper.close();}
    }
    /** Stage marker established only by the actual private verified
     * translation/release handoff. No historical manual edition is promoted
     * from its name, a matching SHA, or unknown local ownership. */
    public long readingStageLocation(String sha){
        requireRatingIdentity(sha);
        Database helper=new Database(app);
        try{return readingStageLocation(helper.getReadableDatabase(),sha);}
        finally{helper.close();}
    }
    private long readingStageLocation(SQLiteDatabase db,String sha){
        if(!isPublicationStaging(db,sha))return 0L;
        try(Cursor c=db.rawQuery(
            "SELECT l.id FROM locations l JOIN originals o ON o.sha256=l.sha256 "+
            "WHERE l.sha256=? AND l.account_key='device' AND "+
            "((l.source_kind='nexus-translation' AND o.mime IN ('text/plain','application/epub+zip','application/vnd.openxmlformats-officedocument.wordprocessingml.document') "+
            "AND EXISTS(SELECT 1 FROM content_relations x JOIN locations src ON src.sha256=x.source_sha WHERE x.output_sha=l.sha256 "+
            "AND x.kind='translated_from' AND src.source_kind NOT IN ('nexus-translation','nexus-comic-release'))) OR "+
            "(l.source_kind='nexus-comic-release' AND o.mime IN ('application/zip','application/vnd.comicbook+zip') "+
            "AND EXISTS(SELECT 1 FROM content_relations x JOIN locations src ON src.sha256=x.source_sha JOIN originals draft ON draft.sha256=src.sha256 "+
            "WHERE x.output_sha=l.sha256 AND x.kind='translated_from' AND x.operation=l.origin_key AND src.source_kind='nexus-translation' "+
            "AND src.account_key='device' AND draft.mime='application/vnd.comicbook+zip'))) "+
            "AND (SELECT COUNT(*) FROM content_relations x WHERE x.output_sha=l.sha256 AND x.kind='translated_from')=1 "+
            "AND NOT EXISTS(SELECT 1 FROM locations alias WHERE alias.sha256=l.sha256 AND alias.id<>l.id AND alias.source_kind<>'cloud-verified') "+
            "AND NOT EXISTS(SELECT 1 FROM remote_locations pin WHERE pin.sha256=l.sha256 AND pin.pinned=1) "+
            "AND NOT EXISTS(SELECT 1 FROM content_relations child WHERE child.source_sha=l.sha256) "+
            "AND NOT EXISTS(SELECT 1 FROM locations src JOIN gallery_route_outbox q ON q.location_id=src.id WHERE src.sha256=l.sha256 AND q.queued_at=0) LIMIT 2",
            new String[]{sha})){
            if(!c.moveToFirst())return 0L;
            long location=c.getLong(0);return c.moveToNext()?0L:location;
        }
    }
    private boolean releasableStage(SQLiteDatabase db,String sha){
        return isPublicationStaging(db,sha)&&(publicationEdition(db,sha)==0L||readingStageLocation(db,sha)>0L);
    }
    private boolean canReleaseStaging(SQLiteDatabase db,RemoteLocation remote,StagingAuthorization approval){
        RemoteLocation selected=approval.selected();
        if(!(selected.fsId==remote.fsId&&selected.length==remote.length&&selected.account.equals(remote.account)&&
            selected.path.equals(remote.path)&&selected.md5.equals(remote.md5)&&selected.sha256.equals(remote.sha256)&&
            !selected.pinned&&!remote.pinned&&releasableStage(db,remote.sha256)&&
            verifiedLocation(db,remote.account,remote.fsId,remote.path,remote.length,remote.md5,remote.sha256,true)))return false;
        StagingCloudProof proof=(browser,id,path,bytes,md5)->
            bytes==remote.length&&verifiedLocation(db,browser,id,path,bytes,md5,remote.sha256,true);
        long reading=readingStageLocation(db,remote.sha256);
        if(reading>0L)return !NexusReaderActivity.bookReaderActive()&&!NexusProseReviewDialog.activeReview()&&approval.gate().allowsReadingEdition(reading,proof);
        StagingRequirements required=stagingRequirements(db,remote.sha256);
        return approval.gate().allowsExact(phoneOwnedStage(db,remote.sha256,remote.account,approval.uploadScope()),
            required.legacy(),required.shared(),proof);
    }
    public boolean isPublicationStaging(String sha){
        Database helper=new Database(app);
        try{return isPublicationStaging(helper.getReadableDatabase(),sha);}
        finally{helper.close();}
    }
    private boolean isPublicationStaging(SQLiteDatabase db,String sha){
        try(Cursor c=db.rawQuery("SELECT 1 FROM publication_staging WHERE sha256=?",new String[]{sha})){
            return c.moveToFirst();
        }
    }
    public long stagingCeiling(String account){
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT max(fs_id) FROM remote_locations WHERE account=?",new String[]{account})){
            return c.moveToFirst()?c.getLong(0):0L;
        }finally{helper.close();}
    }
    /** Only exact readback-bound copies are candidates. A prepared unlink
     * reopens on its original object, never a different equal-hash copy. */
    public List<RemoteLocation> stagedLocations(String account,long after,long ceiling,int limit){
        if(after<0||ceiling<after||limit<1||limit>200)throw new IllegalArgumentException("Invalid staged location range");
        ArrayList<RemoteLocation> rows=new ArrayList<>();
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT r.account,r.fs_id,r.path,r.bytes,r.remote_md5,r.sha256,r.pinned,r.verified_at "+
            "FROM remote_locations r JOIN publication_staging s ON r.sha256=s.sha256 JOIN originals o ON o.sha256=r.sha256 "+
            "JOIN remote_content_proofs p ON p.account=r.account AND p.fs_id=r.fs_id AND p.sha256=r.sha256 "+
            "AND p.bytes=r.bytes AND p.md5=r.remote_md5 AND p.verified_at>0 "+
            "WHERE r.account=? AND r.fs_id>? AND r.fs_id<=? AND r.pinned=0 AND length(r.remote_md5)=32 AND o.byte_length=r.bytes "+
            "AND NOT EXISTS (SELECT 1 FROM remote_locations pin WHERE pin.sha256=r.sha256 AND pin.pinned=1) "+
            "AND NOT EXISTS (SELECT 1 FROM staging_cleanup c WHERE c.sha256=r.sha256 AND c.retry_after>?) "+
            "AND NOT EXISTS (SELECT 1 FROM locations held WHERE held.sha256=r.sha256 AND held.source_kind='nexus-translation' "+
            "AND o.mime NOT IN ('text/plain','application/epub+zip','application/vnd.openxmlformats-officedocument.wordprocessingml.document')) "+
            "AND NOT EXISTS (SELECT 1 FROM locations l JOIN gallery_route_outbox q ON l.id=q.location_id WHERE l.sha256=r.sha256 AND q.queued_at=0) "+
            "AND NOT EXISTS (SELECT 1 FROM local_evictions e WHERE e.sha256=r.sha256 AND "+
            "(e.state<>'PREPARED' OR e.account<>r.account OR e.fs_id<>r.fs_id OR e.bytes<>r.bytes OR e.remote_md5<>r.remote_md5)) "+
            "ORDER BY r.fs_id ASC LIMIT ?",new String[]{account,Long.toString(after),Long.toString(ceiling),
                Long.toString(System.currentTimeMillis()),Integer.toString(limit)})){
            while(c.moveToNext())rows.add(new RemoteLocation(c));
        }finally{helper.close();}
        return rows;
    }
    private boolean eligibleForEviction(SQLiteDatabase db,String sha){
        try(Cursor c=db.rawQuery("SELECT 1 FROM locations l JOIN gallery_route_outbox q ON l.id=q.location_id WHERE l.sha256=? AND q.queued_at=0 LIMIT 1",new String[]{sha})){
            if(c.moveToFirst())return false;
        }
        if(isPublicationStaging(db,sha)){
            // An edition sharing acquisition bytes must keep its veto in
            // the manual chooser as well as the scheduled staging sweep.
            if(publicationEdition(db,sha)!=0L)return false;
        }else{
            try(Cursor c=db.rawQuery("SELECT 1 FROM locations WHERE sha256=? AND source_kind NOT IN ('downloader-direct','nexus-comic','nexus-novel','nexus-assembly','nexus-video-edit','nexus-derivative','nexus-translation') LIMIT 1",new String[]{sha})){
                if(c.moveToFirst())return false;
            }
        }
        try(Cursor c=db.rawQuery("SELECT 1 FROM remote_locations WHERE sha256=? AND pinned=1 LIMIT 1",new String[]{sha})){
            return !c.moveToFirst();
        }
    }
    /** Exact recheck is independent of the size/order of the chooser. */
    RemoteLocation cleanupCandidate(String sha,String account,long fsId){
        requireRatingIdentity(sha);
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            if(!eligibleForEviction(db,sha))return null;
            try(Cursor c=db.rawQuery("SELECT account,fs_id,path,bytes,remote_md5,sha256,pinned,verified_at "+
                "FROM remote_locations WHERE account=? AND fs_id=? AND sha256=? AND pinned=0 AND length(remote_md5)=32",
                new String[]{account,Long.toString(fsId),sha})){
                return c.moveToFirst()?new RemoteLocation(c):null;
            }
        }finally{helper.close();}
    }
    /** Page only the owner's currently authorized accounts, before LIMIT.
     * Release candidates need a new full readback; restoring an absent local
     * copy requires an earlier exact proof or the recorded eviction survivor. */
    List<RemoteLocation> storageChoices(Item item,Set<String> accounts,boolean release,
            RemoteLocation anchor,boolean backwards,int limit){
        requireRatingIdentity(item.sha256);
        if("cloud-verified".equals(item.sourceKind))throw new IllegalArgumentException("Exact cloud selection required");
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            if(release&&!eligibleForEviction(db,item.sha256))return Collections.emptyList();
            return storageChoices(db,item.sha256,item.length,accounts,release,anchor,backwards,limit);
        }finally{helper.close();}
    }
    static List<RemoteLocation> storageChoices(SQLiteDatabase db,String sha,long bytes,Set<String> accounts,
            boolean release,RemoteLocation anchor,boolean backwards,int limit){
        if(limit<1||limit>101||bytes<=0||(backwards&&anchor==null))
            throw new IllegalArgumentException("Invalid storage page");
        List<String> scopes=new ArrayList<>(accounts);
        Collections.sort(scopes);
        if(backwards)Collections.reverse(scopes);
        String condition=release?"r.pinned=0":
            "(EXISTS(SELECT 1 FROM remote_content_proofs p WHERE p.account=r.account AND p.fs_id=r.fs_id "+
            "AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5) OR "+
            "EXISTS(SELECT 1 FROM local_evictions e WHERE e.sha256=r.sha256 AND e.account=r.account AND e.fs_id=r.fs_id "+
            "AND e.bytes=r.bytes AND e.remote_md5=r.remote_md5 AND e.state IN ('PREPARED','EVICTED')))";
        ArrayList<RemoteLocation> result=new ArrayList<>();
        for(String scope:scopes){
            if(anchor!=null&&(backwards?scope.compareTo(anchor.account)>0:scope.compareTo(anchor.account)<0))continue;
            boolean resume=anchor!=null&&scope.equals(anchor.account);
            String suffix=resume?(backwards?" AND r.fs_id<?":" AND r.fs_id>?"):"";
            String remaining=Integer.toString(limit-result.size());
            String[] args=resume?new String[]{scope,sha,Long.toString(bytes),Long.toString(anchor.fsId),remaining}:
                new String[]{scope,sha,Long.toString(bytes),remaining};
            try(Cursor c=db.rawQuery("SELECT r.account,r.fs_id,r.path,r.bytes,r.remote_md5,r.sha256,r.pinned,r.verified_at "+
                "FROM remote_locations r WHERE r.account=? AND r.sha256=? AND r.bytes=? "+
                "AND length(r.remote_md5)=32 AND r.remote_md5 NOT GLOB '*[^a-f0-9]*' AND "+condition+suffix+
                " ORDER BY r.fs_id "+(backwards?"DESC":"ASC")+" LIMIT ?",args)){
                while(c.moveToNext())result.add(new RemoteLocation(c));
            }
            if(result.size()==limit)break;
        }
        return result;
    }
    public RemoteLocation evictedLocation(Item item){
        if(item==null||localPresent(item))return null;
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT r.account,r.fs_id,r.path,r.bytes,r.remote_md5,r.sha256,r.pinned,r.verified_at FROM local_evictions e JOIN remote_locations r ON r.account=e.account AND r.fs_id=e.fs_id AND r.sha256=e.sha256 AND r.bytes=e.bytes AND r.remote_md5=e.remote_md5 WHERE e.sha256=? AND e.state IN ('PREPARED','EVICTED')",
            new String[]{item.sha256})){
            return c.moveToFirst()?new RemoteLocation(c):null;
        }finally{helper.close();}
    }
    private void checkEviction(SQLiteDatabase db,Item item,RemoteLocation remote,StagingAuthorization approval)throws IOException{
        if(!eligibleForEviction(db,item.sha256)&&!(approval!=null&&readingStageLocation(db,item.sha256)>0&&canReleaseStaging(db,remote,approval)))
            throw new IOException("Pinned or non-acquisition source must be retained");
        try(Cursor c=db.rawQuery("SELECT bytes,remote_md5,path FROM remote_locations WHERE account=? AND fs_id=? AND sha256=? AND pinned=0",new String[]{remote.account,Long.toString(remote.fsId),item.sha256})){
            if(!c.moveToFirst()||c.getLong(0)!=item.length||!remote.md5.equals(c.getString(1))||!remote.path.equals(c.getString(2)))
                throw new IOException("Remote binding changed");
        }
    }
    /** The caller independently read back the complete remote SHA-256.
     * Prepare is committed before unlink so crash recovery can reopen the
     * known surviving remote identity. No physical donor file is touched. */
    private void requireEvictionIdentity(Item item,RemoteLocation remote,long verifiedAt)throws IOException{
        if(item==null||remote==null||!item.sha256.equals(remote.sha256)||remote.length!=item.length||
            !remote.md5.matches("[0-9a-f]{32}")||verifiedAt<=0||Math.abs(System.currentTimeMillis()-verifiedAt)>300000L)
            throw new IOException("Fresh complete cloud readback required");
    }
    private boolean canFinishEviction(SQLiteDatabase db,RemoteLocation remote,long verifiedAt,
            StagingAuthorization approval,java.util.function.BooleanSupplier active){
        return !Thread.currentThread().isInterrupted()&&active.getAsBoolean()&&
            (approval==null||canReleaseStaging(db,remote,approval))&&
            Math.abs(System.currentTimeMillis()-verifiedAt)<=300000L&&active.getAsBoolean();
    }
    void evictAfterReadback(Item item,RemoteLocation remote,long verifiedAt,StagingAuthorization approval,
                            java.util.function.BooleanSupplier active)throws IOException{
        requireEvictionIdentity(item,remote,verifiedAt);
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            db.beginTransaction();
            try{
                checkEviction(db,item,remote,approval);
                if(!canFinishEviction(db,remote,verifiedAt,approval,active))
                    throw new java.io.InterruptedIOException("Cleanup authorization changed; original kept");
                if(!verifyOriginal(item))throw new IOException("Local bytes failed verification");
                ContentValues row=new ContentValues();
                row.put("sha256",item.sha256);row.put("account",remote.account);row.put("fs_id",remote.fsId);
                row.put("remote_md5",remote.md5);row.put("bytes",item.length);row.put("verified_at",verifiedAt);row.put("state","PREPARED");
                if(db.insertWithOnConflict("local_evictions",null,row,SQLiteDatabase.CONFLICT_REPLACE)<0)throw new IOException("Cleanup journal failed");
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            db.beginTransaction();
            try{
                if(approval!=null&&!releasableStage(db,item.sha256))throw new IOException("Device copy must be retained");
                checkEviction(db,item,remote,approval);
                // Between the two transactions a restore or a replacement
                // can invalidate PREPARED. Do not remove bytes unless the
                // journal is still the exact one we could recover after death.
                String prepared="sha256=? AND account=? AND fs_id=? AND state='PREPARED' AND bytes=? AND remote_md5=? AND verified_at=?";
                String[] args={item.sha256,remote.account,Long.toString(remote.fsId),Long.toString(item.length),
                    remote.md5,Long.toString(verifiedAt)};
                try(Cursor c=db.rawQuery("SELECT 1 FROM local_evictions WHERE "+prepared,args)){
                    if(!c.moveToFirst())throw new IOException("Cleanup journal changed; original kept");
                }
                if(!NexusOriginalStore.evictVerified(privateRoot,item.length,item.sha256,
                    ()->canFinishEviction(db,remote,verifiedAt,approval,active)))
                    throw new IOException("Local original disappeared");
                ContentValues completed=new ContentValues();
                completed.put("state","EVICTED");
                if(db.update("local_evictions",completed,prepared,args)!=1)throw new IOException("Cleanup journal changed");
                db.delete("staging_cleanup","sha256=?",new String[]{item.sha256});
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }
    /** Complete a PREPARED journal after a process died between unlink and
     * the final SQLite commit. The caller has freshly read back the remote
     * bytes and rechecked every applicable publication obligation. */
    void completeInterruptedEviction(Item item,RemoteLocation remote,long verifiedAt,StagingAuthorization approval,
                                     java.util.function.BooleanSupplier active)throws IOException{
        requireEvictionIdentity(item,remote,verifiedAt);
        if(approval==null)throw new IOException("Exact cleanup authorization required");
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();db.beginTransaction();
            try{
                if(localPresent(item)||!isPublicationStaging(db,item.sha256))throw new IOException("Cleanup recovery eligibility changed");
                checkEviction(db,item,remote,approval);
                ContentValues row=new ContentValues();row.put("state","EVICTED");row.put("verified_at",verifiedAt);
                if(!canFinishEviction(db,remote,verifiedAt,approval,active))
                    throw new java.io.InterruptedIOException("Cleanup authorization changed; receipt retained");
                int changed=db.update("local_evictions",row,"sha256=? AND account=? AND fs_id=? AND state='PREPARED' AND bytes=? AND remote_md5=?",
                        new String[]{item.sha256,remote.account,Long.toString(remote.fsId),Long.toString(item.length),remote.md5});
                if(changed!=1)throw new IOException("No matching interrupted cleanup journal");
                db.delete("staging_cleanup","sha256=?",new String[]{item.sha256});
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }
    public void addCollectionMember(String collection,String sha){addCollectionMember(collection,sha,0L);}
    void addCollectionMember(String collection,String sha,long location){
        requireRatingIdentity(sha);
        if(collection==null||collection.isBlank()||collection.length()>256||location<0)throw new IllegalArgumentException("Invalid collection");
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            db.setCustomScalarFunction("nexus_collection_origin",NexusOriginalStore::sourceKey);
            List<String> scopes=connectedHistoryScopes();
            db.beginTransactionNonExclusive();
            try{
                insertCollectionMember(db,collection,sha,location,scopes);
                if(location>0&&!scopes.equals(connectedHistoryScopes()))
                    throw new IllegalStateException("Selected location or access changed. Reopen the original.");
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }
    private static boolean insertCollectionMember(SQLiteDatabase db,String collection,String sha,long location,List<String> scopes){
        ContentValues row=new ContentValues();
        row.put("collection_id",collection);row.put("sha256",sha);row.put("added_at",System.currentTimeMillis());
        if(location>0)row.put("selected_location",location);
        boolean inserted=db.insertWithOnConflict("collection_members",null,row,SQLiteDatabase.CONFLICT_IGNORE)!=-1;
        try(Cursor cursor=db.rawQuery("SELECT selected_location FROM collection_members WHERE collection_id=? AND sha256=?",new String[]{collection,sha})){
            if(!cursor.moveToFirst())throw new IllegalStateException("Membership not saved.");
            if(location>0&&(cursor.isNull(0)||cursor.getLong(0)!=location))
                throw new IllegalStateException("The same content is already linked to a different source. Its existing membership was preserved.");
        }
        if(location>0){
            CollectionPopulation population=new CollectionPopulation("manual",collection,
                new com.ailm.android.runtime.FusionCollectionOrder.View(),false,scopes);
            population.args.add(sha);population.args.add(Long.toString(location));
            try(Cursor current=db.rawQuery("SELECT 1"+population.from+" AND i.sha256=? AND i.image_id=CAST(? AS INTEGER)",
                population.args.toArray(new String[0]))){
                if(!current.moveToFirst())throw new IllegalStateException("Selected location or access changed. Reopen the original.");
            }
        }
        return inserted;
    }

    /** Registered, device-only selections. No fallback to a remote or a
     * byte-identical alias. The caller holds the selected manual definition;
     * the registry admits the entire set in one transaction or none of it. */
    int addDeviceCollectionMembers(String collection,List<Item> items,java.util.function.BooleanSupplier stopped,
                                   java.util.function.IntConsumer progress){
        if(collection==null||collection.isBlank()||collection.length()>256||items.isEmpty())
            throw new IllegalArgumentException("Invalid collection selection");
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            db.setCustomScalarFunction("nexus_collection_origin",NexusOriginalStore::sourceKey);
            db.beginTransactionNonExclusive();
            try{
                int inserted=0,checked=0;
                for(Item selected:items){
                    if(stopped.getAsBoolean())throw new java.util.concurrent.CancellationException();
                    requireRatingIdentity(selected.sha256);
                    try(Cursor cursor=db.rawQuery(
                        "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "+
                        "FROM locations l JOIN originals o ON o.sha256=l.sha256 "+
                        "WHERE l.id=CAST(? AS INTEGER) AND l.sha256=? AND l.source_kind<>'cloud-verified' "+
                        "AND NOT EXISTS(SELECT 1 FROM publication_staging s WHERE s.sha256=o.sha256) "+
                        "AND NOT EXISTS(SELECT 1 FROM local_evictions e WHERE e.sha256=o.sha256)",
                        new String[]{Long.toString(selected.locationId),selected.sha256})){
                        if(!cursor.moveToFirst()||!sameDeviceChoice(selected,item(cursor)))
                            throw new IllegalStateException("A selected original changed. Refresh the folder and choose it again.");
                    }
                    File file=new File(new File(privateRoot,"originals"),selected.sha256);
                    if(!java.nio.file.Files.isRegularFile(file.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)||file.length()!=selected.length)
                        throw new IllegalStateException("A selected original is no longer available on this device.");
                    if(insertCollectionMember(db,collection,selected.sha256,selected.locationId,Collections.emptyList()))inserted++;
                    progress.accept(++checked);
                }
                if(stopped.getAsBoolean())throw new java.util.concurrent.CancellationException();
                db.setTransactionSuccessful();
                return inserted;
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }
    static boolean sameDeviceChoice(Item selected,Item current){
        return selected.locationId>0&&selected.locationId==current.locationId&&selected.sha256.equals(current.sha256)&&
            selected.length==current.length&&selected.displayName.equals(current.displayName)&&selected.mime.equals(current.mime)&&
            selected.sourceKind.equals(current.sourceKind)&&!"cloud-verified".equals(current.sourceKind)&&
            selected.accountKey.equals(current.accountKey);
    }
    /** Rejoin only saved selections, not every intervening gallery page.
     * The saved set is bound to the exact search/category/filter. Its keys
     * also commit every field that can affect those filters. The consuming
     * command must still revalidate original and access at its own boundary. */
    List<Item> recoverDeviceSelection(List<String> selected,android.os.CancellationSignal stop){
        ArrayList<Item> result=new ArrayList<>(selected.size());
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            final int batch=200;
            for(int start=0;start<selected.size();start+=batch){
                stop.throwIfCanceled();
                List<String> keys=selected.subList(start,Math.min(start+batch,selected.size()));
                String[] ids=new String[keys.size()];
                for(int i=0;i<ids.length;i++)ids[i]=Long.toString(Item.selectionLocation(keys.get(i)));
                HashMap<String,Item> matched=new HashMap<>();
                try(Cursor c=db.rawQuery(
                    "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "+
                    "FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.id IN ("+
                    String.join(",",Collections.nCopies(ids.length,"?"))+") AND l.source_kind<>'cloud-verified' "+
                    "AND NOT EXISTS(SELECT 1 FROM publication_staging s WHERE s.sha256=o.sha256) "+
                    "AND NOT EXISTS(SELECT 1 FROM local_evictions e WHERE e.sha256=o.sha256)",ids,stop)){
                    while(c.moveToNext()){
                        stop.throwIfCanceled();
                        Item current=item(c);
                        matched.put(current.registeredSelectionKey(),current);
                    }
                }
                // SQL IN order is unrelated to the owner's episode order.
                for(String key:keys){
                    Item match=matched.remove(key);
                    if(match!=null)result.add(match);
                }
            }
            stop.throwIfCanceled();
            return result;
        }finally{helper.close();}
    }
    public void removeCollectionMember(String collection,String sha){
        removeCollectionMemberCount(collection,sha);
    }
    public int removeCollectionMemberCount(String collection,String sha){
        requireRatingIdentity(sha);
        Database helper=new Database(app);
        try{return helper.getWritableDatabase().delete("collection_members","collection_id=? AND sha256=?",new String[]{collection,sha});}
        finally{helper.close();}
    }
    /** A collection card is not continuing authority to remove a later
     * membership, even if it has the same SHA. Check the exact frontier
     * under the same writer reservation as the deletion, including a
     * no-op when this card exists in Fusion only. */
    String removeCurrentCollectionMember(String collection,String sha,String expected,boolean required,long location){
        String scope=":"+String.join(",",connectedHistoryScopes());
        if(expected==null||!expected.endsWith(scope))throw new IllegalStateException("Collection access changed.");
        String frontier=expected.substring(0,expected.length()-scope.length());
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            db.beginTransactionNonExclusive();
            try{
                String after=removeCurrentCollectionMember(db,collection,sha,frontier,required,location);
                if(!scope.equals(":"+String.join(",",connectedHistoryScopes())))throw new IllegalStateException("Collection access changed.");
                db.setTransactionSuccessful();
                return after+scope;
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }
    static String removeCurrentCollectionMember(SQLiteDatabase db,String collection,String sha,String expected,boolean required){
        return removeCurrentCollectionMember(db,collection,sha,expected,required,0L);
    }
    static String removeCurrentCollectionMember(SQLiteDatabase db,String collection,String sha,String expected,boolean required,long location){
        if(location<0)throw new IllegalArgumentException("Invalid collection location");
        if(sha!=null)requireRatingIdentity(sha);
        if(collection==null||collection.isBlank()||collection.length()>256||required&&sha==null)
            throw new IllegalArgumentException("Invalid collection member");
        db.beginTransactionNonExclusive();
        try{
            String before=NexusCollectionRevision.stamp(db);
            if(!before.equals(expected))throw new IllegalStateException("Collection changed. Refresh the collection.");
            int removed=sha==null?0:db.delete("collection_members","collection_id=? AND sha256=? AND COALESCE(selected_location,0)=CAST(? AS INTEGER)",
                new String[]{collection,sha,Long.toString(location)});
            String after=NexusCollectionRevision.stamp(db);
            if((required&&removed!=1)||removed>1||!NexusCollectionEdit.INSTANCE.canRebase(expected,before,after,removed))
                throw new IllegalStateException("Collection membership changed. Refresh the collection.");
            db.setTransactionSuccessful();
            return after;
        }finally{db.endTransaction();}
    }

    /** Offsets remain content-keyed; the card that reopens them follows the
     * exact last selection. A local-pin URI never becomes permission for a
     * network read, even when another account has the same bytes. */
    private void progressSource(ContentValues row,String sha,Uri source){
        if(source==null)return;
        if(!sha.equals(NexusPlaybackHistory.retainedSha(app,source)))
            throw new IllegalArgumentException("The selected original changed");
        if(source.getQueryParameter("location")==null&&source.getQueryParameter("localPin")==null)return;
        Item exact=NexusLibraryProvider.selectedOriginal(app,source);
        row.put("selected_location",exact.locationId);
        boolean pin=NexusLibraryProvider.retainedPin(app,source);
        row.put("local_pin",pin?1:0);
        row.put("local_receipt",!pin&&NexusLibraryProvider.localOnly(app,source)?1:0);
    }
    public void notePlaybackProgress(String sha,long position,long duration,Uri source){
        requireRatingIdentity(sha);
        if(duration<=0||position<0||position>=duration)throw new IllegalArgumentException("Invalid playback progress");
        Database helper=new Database(app);
        boolean committed;
        try{
            ContentValues row=new ContentValues();row.put("sha256",sha);row.put("position_ms",position);row.put("duration_ms",duration);row.put("updated_at",System.currentTimeMillis());
            progressSource(row,sha,source);
            committed=helper.getWritableDatabase().insertWithOnConflict("playback_progress",null,row,SQLiteDatabase.CONFLICT_REPLACE)!=-1L;
        }finally{helper.close();}
        if(committed)publishHistoryChange(true);
    }
    public void notePlaybackProgress(String sha,long position,long duration){
        notePlaybackProgress(sha,position,duration,null);
    }
    // Cross-process invalidation only: never put a URI, title, account or progress value
    // on the notification. Home always re-reads current, authorized registry rows.
    Uri historyChanges(boolean watching){
        return Uri.parse("content://"+app.getPackageName()+".download-events/continue-"+(watching?"watch":"read"));
    }
    private void publishHistoryChange(boolean watching){
        try{app.getContentResolver().notifyChange(historyChanges(watching),null,false);}
        catch(RuntimeException ignored){/* A notification failure is not a failed save. */}
    }
    public long playbackPosition(String sha){
        requireRatingIdentity(sha);
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery("SELECT position_ms FROM playback_progress WHERE sha256=?",new String[]{sha})){
            return c.moveToFirst()?c.getLong(0):-1L;
        }finally{helper.close();}
    }
    public record Continuation(Uri uri,String mime,String name,String identity,long position,long updatedAt,long total,long originalBytes,long originalModified) {
        public Continuation(Uri uri,String mime,String name,String identity,long position,long updatedAt,long total){this(uri,mime,name,identity,position,updatedAt,total,-1,0);}
        public Continuation(Uri uri,String mime,String name,String identity,long position,long updatedAt){this(uri,mime,name,identity,position,updatedAt,0);}
    }

    /** Direct TeraBox browsing has scoped original IDs even before a SHA is registered. */
    public void noteCloudProgress(Uri uri,String mime,String name,String identity,boolean video,long position,long total,boolean more){
        String scope=cloudScope(uri);
        if(scope==null||position<0||position>=total||identity==null||identity.isEmpty())return;
        Database helper=new Database(app);
        boolean committed;
        try{
            ContentValues row=new ContentValues();
            row.put("scope",scope);row.put("kind",video?"watch":"read");row.put("identity",identity);
            row.put("uri",uri.toString());row.put("mime",mime!=null?mime:"application/octet-stream");row.put("name",label(name,"File"));
            row.put("position",position);row.put("total",total);row.put("updated_at",System.currentTimeMillis());
            row.put("remaining_scroll",!video&&more&&position==total-1?1:0);
            long bytes=FgTeraboxDocumentsProvider.sizeHint(uri);if(bytes>=0)row.put("source_bytes",bytes);
            try{com.openlocal.office.core.FgCloudRevision.Selection revision=FgTeraboxDocumentsProvider.revisionForUri(uri);if(revision!=null)row.put("source_modified",revision.modified);}catch(IOException|IllegalArgumentException unavailable){}
            committed=helper.getWritableDatabase().insertWithOnConflict("cloud_progress",null,row,SQLiteDatabase.CONFLICT_REPLACE)!=-1L;
        }finally{helper.close();}
        if(committed)publishHistoryChange(video);
    }
    public void noteCloudProgress(Uri uri,String mime,String name,String identity,boolean video,long position,long total){
        noteCloudProgress(uri,mime,name,identity,video,position,total,false);
    }
    public long cloudPlaybackPosition(Uri uri,String identity){return cloudPosition(uri,identity,true);}
    public long cloudPosition(Uri uri,String identity,boolean video){
        String scope=cloudScope(uri);
        if(scope==null)return -1L;
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT position FROM cloud_progress WHERE scope=? AND kind=? AND identity=?",new String[]{scope,video?"watch":"read",identity})){
            return c.moveToFirst()?c.getLong(0):-1L;
        }finally{helper.close();}
    }
    private static String cloudScope(Uri uri){
        try{return FgTeraboxDocumentsProvider.scopedFile(uri).scope;}
        catch(IOException|IllegalArgumentException invalid){return null;}
    }

    public record ContinuationPage(List<Continuation> items,long nextUpdatedAt,String nextKey,boolean hasMore) {}
    public record ContinuationViewPage(List<Continuation> items,String nextCursor,boolean hasMore) {}
    /** Sorted, filtered source history. The cursor holds observed metadata,
     * never a capability to write, train or reopen an ungranted original. */
    public ContinuationViewPage continuationViewPage(boolean watching,com.ailm.android.runtime.FusionCollectionOrder.View view,String after,int limit)throws IOException{
        if(limit<1||limit>100||after==null||after.length()>65536)throw new IllegalArgumentException("Invalid history view cursor");
        List<String> scopes=connectedHistoryScopes();
        org.json.JSONObject selection=new org.json.JSONObject();
        try{
            selection.put("current_alias",1).put("watching",watching).put("order",view.order).put("name",view.name)
                .put("minimum",view.minimum==null?org.json.JSONObject.NULL:view.minimum)
                .put("maximum",view.maximum==null?org.json.JSONObject.NULL:view.maximum).put("scopes",new org.json.JSONArray(scopes));
            String pin=NexusCorpusProtocol.INSTANCE.digest(selection);
            NexusContinuationOrder.Anchor anchor=null;
            if(!after.isEmpty()){
                org.json.JSONObject cursor=new org.json.JSONObject(after);
                if(!pin.equals(cursor.getString("view")))throw new IOException("History view changed; refresh the collection");
                anchor=new NexusContinuationOrder.Anchor(cursor.getString("key"),cursor.getString("name"),cursor.getLong("size"),cursor.getLong("modified"));
            }
            NexusContinuationOrder.Plan plan=new NexusContinuationOrder.Plan(watching,view,scopes);
            ArrayList<Continuation> result=new ArrayList<>(limit);
            NexusContinuationOrder.Anchor last=null;
            boolean more=false,finished=false;
            Database helper=new Database(app);
            try{
                SQLiteDatabase db=helper.getReadableDatabase();
                db.setCustomScalarFunction("nexus_collection_origin",NexusOriginalStore::sourceKey);
                String historyStamp=NexusCollectionRevision.stamp(db);
                while(!finished){
                    if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("History query stopped");
                    NexusContinuationOrder.Query q=plan.page(anchor,limit+1);int seen=0;
                    try(Cursor c=db.rawQuery(q.sql,q.args)){
                        while(c.moveToNext()){
                            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("History query stopped");
                            seen++;
                            NexusContinuationOrder.Anchor observed=new NexusContinuationOrder.Anchor(c.getString(10),c.getString(2),c.getLong(8),c.getLong(11));
                            anchor=observed;
                            String source=c.getString(0);Uri uri;String identity=c.getString(4);
                            if(source.equals("local")){
                                uri=NexusLibraryProvider.uriForContinuation(app,c.getString(1),c.getLong(12),c.getInt(13));
                                identity=uri.toString();
                            }
                            else{
                                uri=Uri.parse(c.getString(1));
                                if(source.equals("device")){
                                    NexusDeviceRevision current=NexusDeviceRevision.read(app,uri);
                                    if(current==null||!current.identity().equals(identity))continue;
                                }else{
                                    String actualScope=cloudScope(uri);
                                    if(actualScope==null||!scopes.contains(actualScope)||!identity.startsWith(actualScope+":"))continue;
                                }
                            }
                            if(result.size()==limit){more=true;finished=true;break;}
                            result.add(new Continuation(uri,c.getString(3),c.getString(2),identity,c.getLong(5),c.getLong(7),c.getLong(6),c.getLong(8),c.getLong(9)));
                            last=observed;
                        }
                    }
                    if(seen<limit+1)finished=true;
                }
                if(!historyStamp.equals(NexusCollectionRevision.stamp(db)))throw new IOException("History changed during query; refresh the collection");
            }finally{helper.close();}
            if(!scopes.equals(connectedHistoryScopes()))
                throw new IOException("Connected history sources changed; refresh the collection");
            String next="";
            if(more&&last!=null)next=new org.json.JSONObject().put("view",pin).put("key",last.key).put("name",last.name)
                .put("size",last.size).put("modified",last.modified).toString();
            return new ContinuationViewPage(result,next,more);
        }catch(org.json.JSONException invalid){throw new IOException("Invalid history view",invalid);}
    }
    private static String continuationKey(Continuation item){
        if(cloudScope(item.uri())!=null)return "cloud:"+item.uri();
        if(item.identity().startsWith("device-revision:"))return "device:"+item.uri();
        return "local:"+item.uri().getLastPathSegment();
    }

    /** Persist only a previously opened, still-authorized document with the
     * same provider revision; this is reading history, not a local library. */
    public void noteDeviceProgress(Uri uri,String mime,String name,String identity,boolean video,long position,long total,boolean more){
        if(position<0||position>=total||identity==null||!identity.startsWith("device-revision:"))return;
        NexusDeviceRevision actual=NexusDeviceRevision.read(app,uri);
        if(actual==null||!identity.equals(actual.identity()))return;
        Database helper=new Database(app);
        boolean committed;
        try{
            ContentValues row=new ContentValues();
            row.put("uri",uri.toString());row.put("kind",video?"watch":"read");row.put("identity",identity);
            row.put("mime",mime==null?"application/octet-stream":mime);row.put("name",label(name,"File"));
            row.put("position",position);row.put("total",total);row.put("updated_at",System.currentTimeMillis());
            row.put("remaining_scroll",!video&&more&&position==total-1?1:0);
            row.put("source_bytes",actual.size());row.put("source_modified",actual.modified());
            committed=helper.getWritableDatabase().insertWithOnConflict("device_progress",null,row,SQLiteDatabase.CONFLICT_REPLACE)!=-1L;
        }finally{helper.close();}
        if(committed)publishHistoryChange(video);
    }

    public void noteDeviceProgress(Uri uri,String mime,String name,String identity,boolean video,long position,long total){
        noteDeviceProgress(uri,mime,name,identity,video,position,total,false);
    }
    public long devicePosition(Uri uri,String identity,boolean video){
        if(identity==null||!identity.startsWith("device-revision:"))return -1L;
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT position FROM device_progress WHERE uri=? AND identity=? AND kind=?",
            new String[]{uri.toString(),identity,video?"watch":"read"})){
            return c.moveToFirst()?c.getLong(0):-1L;
        }finally{helper.close();}
    }

    /** Bounded keyset paging across registered originals and every connected cloud account.
     * A direct-cloud original need not have been downloaded or hashed to appear here. */
    public ContinuationPage continuationPage(boolean watching,long afterUpdatedAt,String afterKey,int limit){
        if(limit<1||limit>100||afterUpdatedAt<0||afterKey==null||afterKey.length()>8192)
            throw new IllegalArgumentException("Invalid continuation cursor");
        ArrayList<Continuation> result=new ArrayList<>();
        String table=watching?"playback_progress":"reading_progress";
        String position=watching?"position_ms":"position";
        String total=watching?"duration_ms":"total";
        String filter=watching?"o.mime LIKE 'video/%' AND p.position_ms>0":"(p.position<p.total-1 OR p.remaining_scroll=1)";
        String time=Long.toString(afterUpdatedAt),size=Integer.toString(limit+1);
        List<String> scopes=connectedHistoryScopes();
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            db.setCustomScalarFunction("nexus_collection_origin",NexusOriginalStore::sourceKey);
            String historyStamp=NexusCollectionRevision.stamp(db);
            List<String> args=new ArrayList<>();
            String selected=NexusCollectionAlias.history(scopes,com.ailm.android.runtime.FusionCollectionOrder.filter(
                new com.ailm.android.runtime.FusionCollectionOrder.View()),args);
            Collections.addAll(args,time,time,afterKey,size);
            try(Cursor c=db.rawQuery("SELECT p.sha256,o.mime,l.display_name,p."+position+",p.updated_at,p."+total+",o.byte_length,l.id,"+
                NexusCollectionAlias.historyReadMode()+" FROM "+table+
                " p JOIN originals o ON o.sha256=p.sha256 JOIN locations l ON l.sha256=p.sha256 AND "+selected+
                " WHERE "+filter+" AND (p.updated_at<? OR (p.updated_at=? AND ('local:'||p.sha256)>?))"+
                " ORDER BY p.updated_at DESC,p.sha256 ASC LIMIT ?",args.toArray(new String[0]))){
                while(c.moveToNext()){
                    Uri uri=NexusLibraryProvider.uriForContinuation(app,c.getString(0),c.getLong(7),c.getInt(8));
                    result.add(new Continuation(uri,c.getString(1),c.getString(2),uri.toString(),c.getLong(3),c.getLong(4),c.getLong(5),c.getLong(6),0));
                }
            }
            // No new provider scan: inspect the small retained continuation
            // list, and omit revoked grants or changed device originals.
            String deviceFilter=watching?"mime LIKE 'video/%' AND position>0":"(position<total-1 OR remaining_scroll=1)";
            try(Cursor c=db.rawQuery("SELECT uri,mime,name,identity,position,updated_at,total FROM device_progress WHERE kind=? AND "+
                deviceFilter+" AND (updated_at<? OR (updated_at=? AND ('device:'||uri)>?))"+
                " ORDER BY updated_at DESC,uri ASC",new String[]{watching?"watch":"read",time,time,afterKey})){
                int admitted=0;
                while(admitted<=limit&&c.moveToNext()){
                    Uri uri=Uri.parse(c.getString(0));
                    NexusDeviceRevision revision=NexusDeviceRevision.read(app,uri);
                    if(revision==null||!revision.identity().equals(c.getString(3)))continue;
                    result.add(new Continuation(uri,c.getString(1),c.getString(2),c.getString(3),c.getLong(4),c.getLong(5),c.getLong(6),revision.size(),revision.modified()));
                    admitted++;
                }
            }
            for(String scope:scopes){
                String cloudFilter=(watching?"p.mime LIKE 'video/%' AND p.position>0":"(p.position<p.total-1 OR p.remaining_scroll=1)")+
                    " AND substr(p.identity,1,length(p.scope)+1)=p.scope||':'";
                String scanTime=time,scanKey=afterKey;
                int admitted=0;
                while(admitted<=limit){
                    int seen=0;
                    try(Cursor c=db.rawQuery("SELECT p.uri,p.mime,p.name,p.identity,p.position,p.updated_at,p.total,COALESCE(p.source_bytes,-1),COALESCE(p.source_modified,0) FROM cloud_progress p"+
                        " WHERE p.kind=? AND p.scope=? AND "+cloudFilter+
                        " AND (p.updated_at<? OR (p.updated_at=? AND ('cloud:'||p.uri)>?))"+
                        " AND NOT EXISTS (SELECT 1 FROM cloud_progress newer WHERE newer.scope=p.scope AND newer.kind=p.kind AND newer.uri=p.uri"+
                        " AND substr(newer.identity,1,length(newer.scope)+1)=newer.scope||':'"+
                        " AND (newer.updated_at>p.updated_at OR (newer.updated_at=p.updated_at AND newer.rowid>p.rowid)))"+
                        " ORDER BY p.updated_at DESC,p.uri ASC LIMIT ?",
                        new String[]{watching?"watch":"read",scope,scanTime,scanTime,scanKey,size})){
                        while(admitted<=limit&&c.moveToNext()){
                            if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();
                            seen++;
                            Uri uri=Uri.parse(c.getString(0));
                            scanTime=Long.toString(c.getLong(5));scanKey="cloud:"+uri;
                            if(!scope.equals(cloudScope(uri)))continue;
                            result.add(new Continuation(uri,c.getString(1),c.getString(2),c.getString(3),c.getLong(4),c.getLong(5),c.getLong(6),c.getLong(7),c.getLong(8)));
                            admitted++;
                        }
                    }
                    if(seen<limit+1)break;
                }
            }
            if(!historyStamp.equals(NexusCollectionRevision.stamp(db))||!scopes.equals(connectedHistoryScopes()))
                throw new IllegalStateException("History sources changed; refresh the collection");
        }finally{helper.close();}
        result.sort(Comparator.comparingLong(Continuation::updatedAt).reversed().thenComparing(NexusRegistry::continuationKey));
        HashSet<Uri> seen=new HashSet<>();
        ArrayList<Continuation> page=new ArrayList<>(limit);
        boolean more=false;
        for(Continuation entry:result){
            if(!seen.add(entry.uri()))continue;
            if(page.size()==limit){more=true;break;}
            page.add(entry);
        }
        Continuation last=page.isEmpty()?null:page.get(page.size()-1);
        return new ContinuationPage(page,last==null?0:last.updatedAt(),last==null?"":continuationKey(last),more);
    }
    /** Display recent originals without scanning or fetching media. */
    public List<Continuation> recentContinuation(boolean watching,int limit){
        return continuationPage(watching,Long.MAX_VALUE,"",limit).items();
    }
    public static final class Bookmark{
        public final int chapter;public final double fraction;
        final int mode,layout,anchor;
        Bookmark(int chapter,double fraction){this(chapter,fraction,-1,-1,chapter);}
        Bookmark(int chapter,double fraction,int mode,int layout,int anchor){
            if(chapter<0||!Double.isFinite(fraction)||fraction<0||fraction>1||
                anchor<0||anchor>chapter||mode< -1||mode>6||mode==5||
                (mode<0?layout!=-1:layout<0||layout>2)||
                ((layout<=0||mode==0||mode==4)&&anchor!=chapter)||
                (layout>0&&mode!=0&&mode!=1&&mode!=2&&mode!=4&&mode!=6))
                throw new IllegalArgumentException("Invalid bookmark viewport");
            this.chapter=chapter;this.fraction=fraction;
            this.mode=mode;this.layout=layout;this.anchor=anchor;
        }
        boolean available(int reader,int count){return (mode<0||mode==reader)&&chapter<count;}
    }
    public Bookmark bookmark(String sha){
        requireRatingIdentity(sha);
        return bookmark(sha,null);
    }
    Bookmark bookmark(String sha,String revisionKey){
        Database helper=new Database(app);
        try{return readBookmark(helper.getReadableDatabase(),sha,revisionKey);}
        finally{helper.close();}
    }
    // Historical edition bookmarks and their import links are content-keyed.
    // The verified Reader copy uses a digest of its admitted selection/revision;
    // a bare URI can never address the exact bookmark.
    private static String bookmarkKey(String sha,String revisionKey){
        if(sha!=null){requireRatingIdentity(sha);return "book:"+sha;}
        requireRatingIdentity(revisionKey);
        return "revision:"+revisionKey;
    }
    static Bookmark readBookmark(SQLiteDatabase db,String sha,String revisionKey){
        String key=bookmarkKey(sha,revisionKey);
        boolean hasViewports;
        try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='reader_bookmark_viewports'",null)){
            hasViewports=c.moveToFirst();
        }
        if(!hasViewports&&sha==null)return null;
        String sql=sha==null?
            "SELECT chapter,fraction,mode,layout,anchor FROM reader_bookmark_viewports WHERE view_key=? AND sha256 IS NULL":
            hasViewports?
            "SELECT b.chapter,b.fraction,v.mode,v.layout,v.anchor FROM reader_bookmarks b "+
            "LEFT JOIN reader_bookmark_viewports v ON v.sha256=b.sha256 AND v.updated_at=b.updated_at "+
            "AND v.chapter=b.chapter AND v.fraction=b.fraction WHERE b.sha256=?":
            "SELECT chapter,fraction,NULL,NULL,NULL FROM reader_bookmarks WHERE sha256=?";
        try(Cursor c=db.rawQuery(sql,new String[]{sha==null?key:sha})){
            if(!c.moveToFirst())return null;
            return c.isNull(2)?new Bookmark(c.getInt(0),c.getDouble(1)):
                new Bookmark(c.getInt(0),c.getDouble(1),c.getInt(2),c.getInt(3),c.getInt(4));
        }
    }
    private static void validateBookmark(int chapter,double fraction){
        if(chapter<0||chapter>1000000||!Double.isFinite(fraction)||fraction<0||fraction>1)
            throw new IllegalArgumentException("Invalid reader bookmark");
    }
    public void saveBookmark(String sha,int chapter,double fraction){
        requireRatingIdentity(sha);validateBookmark(chapter,fraction);
        saveBookmark(sha,null,new Bookmark(chapter,fraction));
    }
    void saveBookmark(String sha,String revisionKey,Bookmark mark){
        Database helper=new Database(app);
        try{writeBookmark(helper.getWritableDatabase(),sha,revisionKey,mark);}
        finally{helper.close();}
    }
    static void writeBookmark(SQLiteDatabase db,String sha,String revisionKey,Bookmark mark){
        String key=bookmarkKey(sha,revisionKey);
        if(sha==null&&mark.mode<0)throw new IllegalArgumentException("Missing reader mode");
        ContentValues row=new ContentValues();
        row.put("chapter",mark.chapter);row.put("fraction",mark.fraction);row.put("updated_at",System.currentTimeMillis());
        db.beginTransactionNonExclusive();
        try{
            db.execSQL("CREATE TABLE IF NOT EXISTS reader_bookmark_viewports(view_key TEXT PRIMARY KEY,"+
                "sha256 TEXT UNIQUE REFERENCES reader_bookmarks(sha256) ON DELETE CASCADE,"+
                "chapter INTEGER NOT NULL,fraction REAL NOT NULL,updated_at INTEGER NOT NULL,"+
                "mode INTEGER NOT NULL,layout INTEGER NOT NULL,anchor INTEGER NOT NULL)");
            if(sha!=null){
                if(db.update("reader_bookmarks",row,"sha256=?",new String[]{sha})==0){
                    row.put("sha256",sha);db.insertOrThrow("reader_bookmarks",null,row);
                }
            }
            db.delete("reader_bookmark_viewports","view_key=?",new String[]{key});
            if(mark.mode>=0){
                row.put("sha256",sha);row.put("view_key",key);
                row.put("mode",mark.mode);row.put("layout",mark.layout);row.put("anchor",mark.anchor);
                db.insertOrThrow("reader_bookmark_viewports",null,row);
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    /** The bookmark remains content-keyed. The separate exact location is
     * only a reopening receipt. Changing it cannot overwrite reading progress,
     * adopt a different edition or choose the first same-name result. */
    void bindRounderBookmark(String exportSha,String key,String sha,int chapter,double fraction,long location,
                             String selection,boolean alreadyBound,String previousSelection){
        requireRatingIdentity(exportSha);requireRatingIdentity(sha);validateBookmark(chapter,fraction);
        if(key==null||key.length()>1024||!key.startsWith("fg.book.preferences.v2.")||!key.endsWith(".position")||
           location<=0||selection==null||selection.isEmpty()||selection.length()>65536||(!alreadyBound&&previousSelection!=null))
            throw new IllegalArgumentException("Invalid legacy bookmark link");
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            db.beginTransaction();
            try{
                db.execSQL("CREATE TABLE IF NOT EXISTS rounder_bookmark_sources("+
                    "sha256 TEXT PRIMARY KEY REFERENCES reader_bookmarks(sha256) ON DELETE CASCADE,selection TEXT NOT NULL)");
                try(Cursor c=db.rawQuery("SELECT 1 FROM locations l JOIN originals o ON o.sha256=l.sha256 "+
                        "WHERE l.id=? AND l.sha256=? AND o.mime='application/epub+zip'",
                        new String[]{Long.toString(location),sha})){
                    if(!c.moveToFirst())throw new IllegalStateException("Selected EPUB changed");
                }
                if(alreadyBound){
                    try(Cursor c=db.rawQuery("SELECT b.sha256,s.selection FROM reader_bookmarks b "+
                            "LEFT JOIN rounder_bookmark_sources s ON s.sha256=b.sha256 WHERE b.legacy_export=? AND b.legacy_key=?",
                            new String[]{exportSha,key})){
                        if(!c.moveToFirst()||!sha.equals(c.getString(0))||!Objects.equals(previousSelection,c.getString(1)))
                            throw new IllegalStateException("Bookmark selection changed");
                    }
                }else{
                    ContentValues row=new ContentValues();
                    row.put("sha256",sha);row.put("chapter",chapter);row.put("fraction",fraction);
                    row.put("legacy_export",exportSha);row.put("legacy_key",key);row.put("updated_at",System.currentTimeMillis());
                    // Never overwrite any existing bookmark or bound historical key.
                    db.insertOrThrow("reader_bookmarks",null,row);
                }
                db.execSQL("INSERT OR REPLACE INTO rounder_bookmark_sources(sha256,selection) VALUES(?,?)",
                           new Object[]{sha,selection});
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }
    Bookmark boundRounderBookmark(String sha,String selection){
        requireRatingIdentity(sha);
        if(Item.selectionLocation(selection)<=0)throw new IllegalArgumentException("Invalid Reader location");
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='rounder_bookmark_sources'",null)){
                if(!c.moveToFirst())return null;
            }
            // A moved import is eligible only for its currently bound copy.
            try(Cursor c=db.rawQuery("SELECT b.chapter,b.fraction FROM reader_bookmarks b JOIN rounder_bookmark_sources s "+
                "ON s.sha256=b.sha256 WHERE b.sha256=? AND s.selection=? AND b.legacy_export IS NOT NULL "+
                "AND b.legacy_key IS NOT NULL",new String[]{sha,selection})){
                return c.moveToFirst()?new Bookmark(c.getInt(0),c.getDouble(1)):null;
            }
        }finally{helper.close();}
    }

    static final class RounderBinding {
        final String sha,selection;
        RounderBinding(String sha,String selection){this.sha=sha;this.selection=selection;}
    }
    /** One bound page, not one registry open per legacy key. A database
     * predating the location receipt exposes the binding but no guessed locator. */
    Map<String,RounderBinding> rounderBindings(String exportSha,List<String> keys){
        requireRatingIdentity(exportSha);
        if(keys.size()>48)throw new IllegalArgumentException("Invalid bookmark page");
        Map<String,RounderBinding> values=new LinkedHashMap<>();
        if(keys.isEmpty())return values;
        ArrayList<String> args=new ArrayList<>();args.add(exportSha);args.addAll(keys);
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            boolean sources;
            try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='rounder_bookmark_sources'",null)){
                sources=c.moveToFirst();
            }
            String selection=sources?"s.selection":"NULL";
            String join=sources?" LEFT JOIN rounder_bookmark_sources s ON s.sha256=b.sha256 ":" ";
            String filter=String.join(",",Collections.nCopies(keys.size(),"?"));
            try(Cursor c=db.rawQuery("SELECT b.legacy_key,b.sha256,"+selection+" FROM reader_bookmarks b"+join+
                    "WHERE b.legacy_export=? AND b.legacy_key IN ("+filter+")",args.toArray(new String[0]))){
                while(c.moveToNext())values.put(c.getString(0),new RounderBinding(c.getString(1),c.getString(2)));
            }
            return values;
        }finally{helper.close();}
    }
    public boolean hasRounderBindings(String exportSha){
        requireRatingIdentity(exportSha);
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery("SELECT 1 FROM reader_bookmarks WHERE legacy_export=? LIMIT 1",new String[]{exportSha})){
            return c.moveToFirst();
        }finally{helper.close();}
    }
    public void noteReadingProgress(String sha,int position,int total,Uri source,boolean more){
        requireRatingIdentity(sha);
        if(position<0||total<1||position>=total)throw new IllegalArgumentException("Invalid reading progress");
        Database helper=new Database(app);
        boolean committed;
        try{
            ContentValues row=new ContentValues();
            row.put("sha256",sha);row.put("position",position);row.put("total",total);row.put("updated_at",System.currentTimeMillis());
            row.put("remaining_scroll",more&&position==total-1?1:0);
            progressSource(row,sha,source);
            committed=helper.getWritableDatabase().insertWithOnConflict("reading_progress",null,row,SQLiteDatabase.CONFLICT_REPLACE)!=-1L;
        }finally{helper.close();}
        if(committed)publishHistoryChange(false);
    }
    public void noteReadingProgress(String sha,int position,int total,Uri source){
        noteReadingProgress(sha,position,total,source,false);
    }
    public void noteReadingProgress(String sha,int position,int total){
        noteReadingProgress(sha,position,total,null);
    }
    public int readingPosition(String sha){
        requireRatingIdentity(sha);
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery("SELECT position FROM reading_progress WHERE sha256=?",new String[]{sha})){
            return c.moveToFirst()?c.getInt(0):-1;
        }finally{helper.close();}
    }
    int readingPositionForSelection(String sha,long location){
        requireRatingIdentity(sha);
        if(location<=0)throw new IllegalArgumentException("Invalid Reader location");
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT position FROM reading_progress WHERE sha256=? AND selected_location=?",
            new String[]{sha,Long.toString(location)})){
            return c.moveToFirst()?c.getInt(0):-1;
        }finally{helper.close();}
    }
    static final class RatingDecision {
        final int score; final long observedAt;
        RatingDecision(int score,long observedAt){
            if(!PersonalRating.isInput(score))throw new IllegalStateException("Invalid signed rating decision");
            this.score=score;this.observedAt=observedAt;
        }
    }
    private static RatingDecision readRating(SQLiteDatabase db,String sql,String...args){
        try(Cursor row=db.rawQuery(sql,args)){return row.moveToFirst()?new RatingDecision(row.getInt(0),row.getLong(1)):null;}
    }
    private static RatingDecision latestRating(RatingDecision a,RatingDecision b){
        if(a==null)return b;if(b==null)return a;
        if(a.observedAt==b.observedAt&&a.score!=b.score)throw new IllegalStateException("Conflicting simultaneous owner ratings");
        return a.observedAt>=b.observedAt?a:b;
    }
    /** Read actual signed value/withdrawal from the existing authority. A
     * deleted row is unknown unless an explicit clear clock still exists. */
    static RatingDecision signedRatingDecision(SQLiteDatabase db,String sha){
        if(!signedRatings(db))return null;
        return latestRating(readRating(db,"SELECT score,updated_at FROM file_ratings WHERE sha256=?",sha),
            readRating(db,"SELECT score,observed_at FROM preference_rating_clock WHERE sha256=?",sha));
    }
    /** A caller has already certified the exact same-member/edition route.
     * Preserve its prior owner decision (including negative and clear) with
     * its original timestamp, never create a new owner evidence event.
     * A differing independent decision on the destination blocks inheritance. */
    static boolean preserveExactRating(SQLiteDatabase db,String oldSha,String newSha,String[] rated,String[] newRated){
        if(!db.inTransaction()||!signedRatings(db))return false;
        final String cloud="SELECT score,updated_at FROM cloud_object_ratings WHERE account=? AND fs_id=? AND bytes=? AND modified=? AND md5=?";
        try{
            if(exists(db,"SELECT 1 FROM cloud_object_ratings WHERE account=? AND fs_id=? AND NOT (bytes=? AND modified=? AND md5=?)",rated)||
                exists(db,"SELECT 1 FROM cloud_object_ratings WHERE account=? AND fs_id=? AND NOT (bytes=? AND modified=? AND md5=?)",newRated))return false;
            RatingDecision prior=latestRating(signedRatingDecision(db,oldSha),readRating(db,cloud,rated));
            RatingDecision current=latestRating(signedRatingDecision(db,newSha),readRating(db,cloud,newRated));
            if(prior==null)return true;
            if(current!=null)return current.score==prior.score;
            if(PersonalRating.isScore(prior.score))db.execSQL("INSERT OR IGNORE INTO file_ratings(sha256,score,updated_at) VALUES(?,?,?)",new Object[]{newSha,prior.score,prior.observedAt});
            else db.execSQL("INSERT OR IGNORE INTO preference_rating_clock(sha256,score,observed_at) VALUES(?,?,?)",new Object[]{newSha,PersonalRating.UNRATED,prior.observedAt});
            return true;
        }catch(IllegalStateException conflict){return false;}
    }

    /** Both selected originals have already been independently verified and
     * the actual Reader's old sequence/resources have an exact retained mapping. Never
     * overwrite divergent user history or remap an unrelated legacy link. */
    boolean preserveBookAppendState(String account,long oldId,long newId,String oldSha,String newSha,
            com.openlocal.office.core.FgCloudRevision.Selection oldRev,com.openlocal.office.core.FgCloudRevision.Selection newRev,
            int oldCount,int newCount,int mode,String operation,int[] positions){
        requireRatingIdentity(oldSha);requireRatingIdentity(newSha);requireRatingIdentity(operation);
        if(oldSha.equals(newSha)||oldId==newId||oldCount<=0||newCount<=oldCount||(mode!=0&&mode!=2)||positions==null||positions.length!=oldCount)return false;
        int previous=-1;for(int mapped:positions){if(mapped<=previous||mapped>=newCount)return false;previous=mapped;}
        RemoteLocation oldRemote=remote(account,oldId),newRemote=remote(account,newId);
        if(oldRemote==null||newRemote==null||oldRemote.pinned||!hasVerifiedCloudLocation(oldRemote)||!hasVerifiedCloudLocation(newRemote)||
                !oldSha.equals(oldRemote.sha256)||!newSha.equals(newRemote.sha256)||oldRev.objectId!=oldId||newRev.objectId!=newId)return false;
        Item before=findSourceIdentity("cloud-verified",account,"terabox:"+account+":"+oldId);
        Item after=findSourceIdentity("cloud-verified",account,"terabox:"+account+":"+newId);
        if(before==null||after==null)return false;
        String oldSelection=NexusOriginalStore.sourceKey("reader-revision:"+before.registeredSelectionKey());
        String newSelection=NexusOriginalStore.sourceKey("reader-revision:"+after.registeredSelectionKey());
        String oldCloud=NexusPlaybackHistory.cloudIdentity(account,Long.toString(oldId),oldRev.size,oldRev.modified/1000L);
        String newCloud=NexusPlaybackHistory.cloudIdentity(account,Long.toString(newId),newRev.size,newRev.modified/1000L);
        if(oldCloud==null||newCloud==null)return false;
        String oldCloudKey=NexusOriginalStore.sourceKey("reader-revision:"+oldCloud),newCloudKey=NexusOriginalStore.sourceKey("reader-revision:"+newCloud);
        String oldUri=com.openlocal.office.core.FgTeraboxDocumentsProvider.uriForAccountSelection(account,oldRev).toString();
        String newUri=com.openlocal.office.core.FgTeraboxDocumentsProvider.uriForAccountSelection(account,newRev).toString();
        Database helper=new Database(app);SQLiteDatabase db=helper.getWritableDatabase();
        db.beginTransaction();
        try{
            // Legacy Rounder links, manual membership or other source-bound
            // owners are not silently redirected by an append operation.
            if(exists(db,"SELECT 1 FROM reader_bookmarks WHERE sha256=? AND (legacy_export IS NOT NULL OR legacy_key IS NOT NULL)",oldSha)||
                exists(db,"SELECT 1 FROM collection_members WHERE sha256=?",oldSha)||
                exists(db,"SELECT 1 FROM locations WHERE sha256=? AND NOT (id=?)",oldSha,Long.toString(before.locationId))||
                exists(db,"SELECT 1 FROM content_relations WHERE source_sha=? AND kind<>'book_append_supersedes'",oldSha))return false;
            // Preserve a rating's unambiguous exact cloud observation and
            // existing SHA rating; conflicting user values require review.
            String[] rated={account,Long.toString(oldId),Long.toString(oldRev.size),Long.toString(oldRev.modified),oldRemote.md5};
            String[] newRated={account,Long.toString(newId),Long.toString(newRev.size),Long.toString(newRev.modified),newRemote.md5};
            if(!preserveExactRating(db,oldSha,newSha,rated,newRated))return false;
            Long oldPos=null;
            try(Cursor c=db.rawQuery("SELECT position,total,selected_location,local_pin,local_receipt FROM reading_progress WHERE sha256=?",new String[]{oldSha})){
                if(c.moveToFirst()){
                    if(c.getInt(1)!=oldCount||c.getInt(0)<0||c.getInt(0)>=oldCount||c.getInt(3)!=0||c.getInt(4)!=0||(!c.isNull(2)&&c.getLong(2)!=before.locationId))return false;
                    oldPos=(long)positions[c.getInt(0)];
                }
            }
            if(oldPos!=null){
                if(exists(db,"SELECT 1 FROM reading_progress WHERE sha256=? AND (position<>? OR total<>? OR (selected_location IS NOT NULL AND selected_location<>?))",newSha,Long.toString(oldPos),Integer.toString(newCount),Long.toString(after.locationId)))return false;
                db.execSQL("INSERT OR IGNORE INTO reading_progress(sha256,position,total,updated_at,selected_location,local_pin,local_receipt,remaining_scroll) SELECT ?,?,?,updated_at,?,0,0,CASE WHEN ?=?-1 THEN remaining_scroll ELSE 0 END FROM reading_progress WHERE sha256=?",new Object[]{newSha,oldPos,newCount,after.locationId,oldPos,newCount,oldSha});
            }
            try(Cursor c=db.rawQuery("SELECT identity,position,total FROM cloud_progress WHERE scope=? AND kind='read' AND identity LIKE ?",new String[]{account,account+":"+oldId+":%"})){
                while(c.moveToNext()){
                    if(!NexusPlaybackHistory.sameCloudRevision(c.getString(0),oldCloud)||c.getLong(2)!=oldCount||c.getLong(1)<0||c.getLong(1)>=oldCount)return false;
                    int newPosition=positions[c.getInt(1)];
                    if(exists(db,"SELECT 1 FROM cloud_progress WHERE scope=? AND kind='read' AND identity=? AND (position<>? OR total<>?)",account,newCloud,Integer.toString(newPosition),Integer.toString(newCount)))return false;
                    db.execSQL("INSERT OR IGNORE INTO cloud_progress(scope,kind,identity,uri,mime,name,position,total,updated_at,source_bytes,source_modified,remaining_scroll) SELECT scope,kind,?,?,mime,?,?,?,updated_at,?,?,CASE WHEN ?=?-1 THEN remaining_scroll ELSE 0 END FROM cloud_progress WHERE scope=? AND kind='read' AND identity=?",new Object[]{newCloud,newUri,after.displayName,newPosition,newCount,newRev.size,newRev.modified,newPosition,newCount,account,c.getString(0)});
                }
            }
            Bookmark bookmark=readBookmark(db,oldSha,null),other=readBookmark(db,newSha,null);
            if(bookmark!=null){
                if(!bookmark.available(mode,oldCount))return false;
                Bookmark remapped=new Bookmark(positions[bookmark.chapter],bookmark.fraction,bookmark.mode,bookmark.layout,positions[bookmark.anchor]);
                if(other!=null&&!sameBookBookmark(remapped,other))return false;
                db.execSQL("INSERT OR IGNORE INTO reader_bookmarks(sha256,chapter,fraction,updated_at) SELECT ?,?,fraction,updated_at FROM reader_bookmarks WHERE sha256=?",new Object[]{newSha,remapped.chapter,oldSha});
            }
            boolean viewports=exists(db,"SELECT 1 FROM sqlite_master WHERE type='table' AND name='reader_bookmark_viewports'");
            if(viewports){
                for(String[] pair:new String[][]{{"book:"+oldSha,"book:"+newSha},{"revision:"+oldSelection,"revision:"+newSelection},{"revision:"+oldCloudKey,"revision:"+newCloudKey}}){
                    try(Cursor c=db.rawQuery("SELECT chapter,fraction,mode,layout,anchor FROM reader_bookmark_viewports WHERE view_key=?",new String[]{pair[0]})){
                        if(!c.moveToFirst())continue;
                        Bookmark mark=new Bookmark(c.getInt(0),c.getDouble(1),c.getInt(2),c.getInt(3),c.getInt(4));
                        if(!mark.available(mode,oldCount))return false;
                        mark=new Bookmark(positions[mark.chapter],mark.fraction,mark.mode,mark.layout,positions[mark.anchor]);
                        try(Cursor target=db.rawQuery("SELECT chapter,fraction,mode,layout,anchor FROM reader_bookmark_viewports WHERE view_key=?",new String[]{pair[1]})){
                            if(target.moveToFirst()&&!sameBookBookmark(mark,new Bookmark(target.getInt(0),target.getDouble(1),target.getInt(2),target.getInt(3),target.getInt(4))))return false;
                        }
                        db.execSQL("INSERT OR IGNORE INTO reader_bookmark_viewports(view_key,sha256,chapter,fraction,updated_at,mode,layout,anchor) SELECT ?,?,?,fraction,updated_at,mode,layout,? FROM reader_bookmark_viewports WHERE view_key=?",new Object[]{pair[1],pair[1].startsWith("book:")?newSha:null,mark.chapter,mark.anchor,pair[0]});
                    }
                }
            }
            // Retain original attribution and all old history. The new
            // package's lineage points to the exact predecessor SHA.
            db.execSQL("INSERT OR IGNORE INTO content_relations(output_sha,source_sha,kind,operation,created_at) VALUES(?,?,?,?,?)",new Object[]{newSha,oldSha,"book_append_supersedes",operation,System.currentTimeMillis()});
            if(!copyBookPreferences(oldSelection,newSelection,oldCount,mode,positions)||!copyBookPreferences(oldCloudKey,newCloudKey,oldCount,mode,positions))return false;
            db.setTransactionSuccessful();return true;
        }finally{db.endTransaction();helper.close();}
    }
    /** Withdraw only the exact previously reconciled location, not a moved
     * or replaced object that happens to retain the same provider ID. */
    boolean retireBookAppendLocation(String account,long oldId,String oldSha,long bytes,String md5,String newSha,String operation,String expectedPath,long absentObservedAt){
        return retireVerifiedEditionLocation(account,oldId,oldSha,bytes,md5,newSha,operation,expectedPath,absentObservedAt,false);
    }
    /** Exact same-member raster improvement. The owner-visible rating,
     * review or progress must not be silently lost or manufactured. The
     * exact rating transfer preserves original clocks without creating
     * owner events; conflicting or nontransferable state holds the original. */
    boolean preserveRasterEditionState(String account,long oldId,long newId,String oldSha,String newSha,
            com.openlocal.office.core.FgCloudRevision.Selection oldRev,com.openlocal.office.core.FgCloudRevision.Selection newRev,String operation){
        return preserveRasterEditionState(account,oldId,newId,oldSha,newSha,oldRev,newRev,operation,false);
    }
    boolean preserveRasterEditionState(String account,long oldId,long newId,String oldSha,String newSha,
            com.openlocal.office.core.FgCloudRevision.Selection oldRev,com.openlocal.office.core.FgCloudRevision.Selection newRev,String operation,boolean exactPngWebp){
        return preserveRasterEditionState(account,oldId,newId,oldSha,newSha,oldRev,newRev,operation,exactPngWebp,false,"","");
    }
    boolean preserveRasterEditionState(String account,long oldId,long newId,String oldSha,String newSha,
            com.openlocal.office.core.FgCloudRevision.Selection oldRev,com.openlocal.office.core.FgCloudRevision.Selection newRev,String operation,
            boolean exactPngWebp,boolean exactDecodedRaster,String priorMime,String nextMime){
        return preserveRasterEditionState(account,oldId,newId,oldSha,newSha,oldRev,newRev,operation,
            exactPngWebp,exactDecodedRaster,priorMime,nextMime,false);
    }
    boolean preserveRasterEditionState(String account,long oldId,long newId,String oldSha,String newSha,
            com.openlocal.office.core.FgCloudRevision.Selection oldRev,com.openlocal.office.core.FgCloudRevision.Selection newRev,String operation,
            boolean exactPngWebp,boolean exactDecodedRaster,String priorMime,String nextMime,boolean exactGif){
        return preserveRasterEditionState(account,oldId,newId,oldSha,newSha,oldRev,newRev,operation,
            exactPngWebp,exactDecodedRaster,priorMime,nextMime,exactGif,false);
    }
    boolean preserveRasterEditionState(String account,long oldId,long newId,String oldSha,String newSha,
            com.openlocal.office.core.FgCloudRevision.Selection oldRev,com.openlocal.office.core.FgCloudRevision.Selection newRev,String operation,
            boolean exactPngWebp,boolean exactDecodedRaster,String priorMime,String nextMime,boolean exactGif,boolean exactUgoira){
        return preserveRasterEditionState(account,oldId,newId,oldSha,newSha,oldRev,newRev,operation,
            exactPngWebp,exactDecodedRaster,priorMime,nextMime,exactGif,exactUgoira,false);
    }
    boolean preserveRasterEditionState(String account,long oldId,long newId,String oldSha,String newSha,
            com.openlocal.office.core.FgCloudRevision.Selection oldRev,com.openlocal.office.core.FgCloudRevision.Selection newRev,String operation,
            boolean exactPngWebp,boolean exactDecodedRaster,String priorMime,String nextMime,boolean exactGif,boolean exactUgoira,boolean exactApng){
        return preserveRasterEditionState(account,oldId,newId,oldSha,newSha,oldRev,newRev,operation,
            exactPngWebp,exactDecodedRaster,priorMime,nextMime,exactGif,exactUgoira,exactApng,false);
    }
    boolean preserveRasterEditionState(String account,long oldId,long newId,String oldSha,String newSha,
            com.openlocal.office.core.FgCloudRevision.Selection oldRev,com.openlocal.office.core.FgCloudRevision.Selection newRev,String operation,
            boolean exactPngWebp,boolean exactDecodedRaster,String priorMime,String nextMime,boolean exactGif,boolean exactUgoira,boolean exactApng,boolean exactDecodedSpatial){
        if((exactPngWebp?1:0)+(exactDecodedRaster?1:0)+(exactGif?1:0)+(exactUgoira?1:0)+(exactApng?1:0)+(exactDecodedSpatial?1:0)>1)return false;
        requireRatingIdentity(oldSha);requireRatingIdentity(newSha);requireRatingIdentity(operation);
        if(oldSha.equals(newSha)||oldId==newId)return false;
        RemoteLocation oldRemote=remote(account,oldId),newRemote=remote(account,newId);
        if(oldRemote==null||newRemote==null||oldRemote.pinned||!hasVerifiedCloudLocation(oldRemote)||!hasVerifiedCloudLocation(newRemote)||
            !oldSha.equals(oldRemote.sha256)||!newSha.equals(newRemote.sha256)||oldRev.objectId!=oldId||newRev.objectId!=newId||
            oldRev.md5==null||newRev.md5==null||!oldRev.md5.equals(oldRemote.md5)||!newRev.md5.equals(newRemote.md5)||
            !oldRemote.path.equals(oldRev.path)||!newRemote.path.equals(newRev.path)||oldRev.size!=oldRemote.length||newRev.size!=newRemote.length)return false;
        Item before=findSourceIdentity("cloud-verified",account,"terabox:"+account+":"+oldId);
        Item after=findSourceIdentity("cloud-verified",account,"terabox:"+account+":"+newId);
        if(before==null||after==null)return false;
        if(exactUgoira){
            if(!"application/zip".equals(priorMime)||!"application/zip".equals(nextMime)||!priorMime.equals(before.mime)||
                !nextMime.equals(after.mime)||!oldRev.path.toLowerCase(java.util.Locale.ROOT).endsWith(".ugoira.zip")||
                !newRev.path.toLowerCase(java.util.Locale.ROOT).endsWith(".ugoira.zip")||newRev.size>=oldRev.size)return false;
        }else if(exactApng){
            if(!java.util.Set.of("image/png","image/apng").contains(priorMime)||!java.util.Set.of("image/png","image/apng").contains(nextMime)||
                !priorMime.equals(before.mime)||!nextMime.equals(after.mime)||newRev.size>=oldRev.size)return false;
        }else if(exactGif){
            if(!"image/gif".equals(priorMime)||!"image/gif".equals(nextMime)||!priorMime.equals(before.mime)||
                !nextMime.equals(after.mime)||newRev.size>=oldRev.size)return false;
        }else if(exactDecodedSpatial){
            // Higher resolution is independently proved by complete decoded
            // block coverage, not by a storage reduction. Do not waive the
            // original metadata/relationship/rating preservation gates.
            if(!java.util.Set.of("image/jpeg","image/png","image/webp").contains(priorMime)||
                !java.util.Set.of("image/png","image/webp").contains(nextMime)||
                !priorMime.equals(before.mime)||!nextMime.equals(after.mime))return false;
        }else if(exactDecodedRaster){
            boolean supported="image/jpeg".equals(priorMime)&&java.util.Set.of("image/jpeg","image/png","image/webp").contains(nextMime)||
                "image/webp".equals(priorMime)&&java.util.Set.of("image/png","image/webp").contains(nextMime);
            if(!supported||!priorMime.equals(before.mime)||!nextMime.equals(after.mime)||newRev.size>=oldRev.size)return false;
        }else if(!"image/png".equals(before.mime)||!(exactPngWebp?"image/webp":"image/png").equals(after.mime)||
            exactPngWebp&&newRev.size>=oldRev.size)return false;
        Database helper=new Database(app);SQLiteDatabase db=helper.getWritableDatabase();db.beginTransaction();
        try{
            if(exists(db,"SELECT 1 FROM collection_members WHERE sha256=?",oldSha)||
                exists(db,"SELECT 1 FROM locations WHERE sha256=? AND id<>?",oldSha,Long.toString(before.locationId))||
                exists(db,"SELECT 1 FROM content_relations WHERE source_sha=? AND kind<>'media_edition_supersedes'",oldSha)||
                exists(db,"SELECT 1 FROM native_recognition_reviews WHERE source_sha=?",oldSha)||
                exists(db,"SELECT 1 FROM playback_progress WHERE sha256=?",oldSha)||
                exists(db,"SELECT 1 FROM reading_progress WHERE sha256=?",oldSha)||
                exists(db,"SELECT 1 FROM cloud_progress WHERE scope=? AND identity LIKE ?",account,account+":"+oldId+":%"))return false;
            String[] rated={account,Long.toString(oldId),Long.toString(oldRev.size),Long.toString(oldRev.modified),oldRemote.md5};
            String[] newRated={account,Long.toString(newId),Long.toString(newRev.size),Long.toString(newRev.modified),newRemote.md5};
            if(!preserveExactRating(db,oldSha,newSha,rated,newRated))return false;
            db.execSQL("INSERT OR IGNORE INTO content_relations(output_sha,source_sha,kind,operation,created_at) VALUES(?,?,?,?,?)",
                new Object[]{newSha,oldSha,"media_edition_supersedes",operation,System.currentTimeMillis()});
            db.setTransactionSuccessful();return true;
        }finally{db.endTransaction();helper.close();}
    }
    /** Same exact A/V samples and presentation timeline, verified additional
     * track only. Keep the old recording lineage and migrate unambiguous
     * rating/playback state without manufacturing a new user observation. */
    boolean preserveMediaEditionState(String account,long oldId,long newId,String oldSha,String newSha,
            com.openlocal.office.core.FgCloudRevision.Selection oldRev,com.openlocal.office.core.FgCloudRevision.Selection newRev,
            long durationUs,String operation){
        return preserveMediaEditionState(account,oldId,newId,oldSha,newSha,oldRev,newRev,durationUs,operation,false);
    }
    boolean preserveMediaEditionState(String account,long oldId,long newId,String oldSha,String newSha,
            com.openlocal.office.core.FgCloudRevision.Selection oldRev,com.openlocal.office.core.FgCloudRevision.Selection newRev,
            long durationUs,String operation,boolean exactLosslessAudio){
        return preserveMediaEditionState(account,oldId,newId,oldSha,newSha,oldRev,newRev,durationUs,operation,exactLosslessAudio,false);
    }
    boolean preserveMediaEditionState(String account,long oldId,long newId,String oldSha,String newSha,
            com.openlocal.office.core.FgCloudRevision.Selection oldRev,com.openlocal.office.core.FgCloudRevision.Selection newRev,
            long durationUs,String operation,boolean exactLosslessAudio,boolean exactWaveFlac){
        return preserveMediaEditionState(account,oldId,newId,oldSha,newSha,oldRev,newRev,durationUs,operation,exactLosslessAudio,exactWaveFlac,false);
    }
    boolean preserveMediaEditionState(String account,long oldId,long newId,String oldSha,String newSha,
            com.openlocal.office.core.FgCloudRevision.Selection oldRev,com.openlocal.office.core.FgCloudRevision.Selection newRev,
            long durationUs,String operation,boolean exactLosslessAudio,boolean exactWaveFlac,boolean exactPacketAudio){
        return preserveMediaEditionState(account,oldId,newId,oldSha,newSha,oldRev,newRev,durationUs,operation,
            exactLosslessAudio,exactWaveFlac,exactPacketAudio,false);
    }
    boolean preserveMediaEditionState(String account,long oldId,long newId,String oldSha,String newSha,
            com.openlocal.office.core.FgCloudRevision.Selection oldRev,com.openlocal.office.core.FgCloudRevision.Selection newRev,
            long durationUs,String operation,boolean exactLosslessAudio,boolean exactWaveFlac,boolean exactPacketAudio,boolean retainedMp3Metadata){
        if(exactWaveFlac&&!exactLosslessAudio||exactPacketAudio&&exactLosslessAudio||retainedMp3Metadata&&!exactPacketAudio)return false;
        requireRatingIdentity(oldSha);requireRatingIdentity(newSha);requireRatingIdentity(operation);
        if(oldSha.equals(newSha)||oldId==newId||durationUs<=0)return false;
        RemoteLocation oldRemote=remote(account,oldId),newRemote=remote(account,newId);
        if(oldRemote==null||newRemote==null||oldRemote.pinned||!hasVerifiedCloudLocation(oldRemote)||!hasVerifiedCloudLocation(newRemote)||
            !oldSha.equals(oldRemote.sha256)||!newSha.equals(newRemote.sha256)||oldRev.objectId!=oldId||newRev.objectId!=newId||
            !oldRemote.path.equals(oldRev.path)||!newRemote.path.equals(newRev.path)||oldRev.size!=oldRemote.length||newRev.size!=newRemote.length||
            !oldRemote.md5.equals(oldRev.md5)||!newRemote.md5.equals(newRev.md5))return false;
        Item before=findSourceIdentity("cloud-verified",account,"terabox:"+account+":"+oldId);
        Item after=findSourceIdentity("cloud-verified",account,"terabox:"+account+":"+newId);
        if(before==null||after==null)return false;
        if(exactLosslessAudio){
            if(!(exactWaveFlac?java.util.Set.of("audio/wav","audio/x-wav","audio/wave","audio/vnd.wave"):
                 java.util.Set.of("audio/flac","audio/x-flac")).contains(before.mime)||
               !java.util.Set.of("audio/flac","audio/x-flac").contains(after.mime))return false;
        }else if(exactPacketAudio){
            if(retainedMp3Metadata){
                // The exact elementary-stream witness already proves every
                // authored predecessor tag retained; richer metadata can
                // legitimately make the survivor larger than the donor.
                java.util.Set<String> supported=java.util.Set.of("audio/mpeg","audio/mp3","audio/x-mp3");
                if(!supported.contains(before.mime)||!supported.contains(after.mime))return false;
            }else{
                java.util.Set<String> supported=java.util.Set.of("audio/mp4","audio/x-m4a","audio/m4a");
                if(!supported.contains(before.mime)||!supported.contains(after.mime)||newRemote.length>=oldRemote.length)return false;
            }
        }else if(!before.mime.startsWith("video/")||!after.mime.startsWith("video/"))return false;
        String oldCloud=NexusPlaybackHistory.cloudIdentity(account,Long.toString(oldId),oldRev.size,oldRev.modified/1000L);
        String newCloud=NexusPlaybackHistory.cloudIdentity(account,Long.toString(newId),newRev.size,newRev.modified/1000L);
        if(oldCloud==null||newCloud==null)return false;
        String newUri=com.openlocal.office.core.FgTeraboxDocumentsProvider.uriForAccountSelection(account,newRev).toString();
        Database helper=new Database(app);SQLiteDatabase db=helper.getWritableDatabase();db.beginTransaction();
        try{
            if(exists(db,"SELECT 1 FROM collection_members WHERE sha256=?",oldSha)||
                exists(db,"SELECT 1 FROM locations WHERE sha256=? AND id<>?",oldSha,Long.toString(before.locationId))||
                exists(db,"SELECT 1 FROM content_relations WHERE source_sha=? AND kind<>'media_edition_supersedes'",oldSha)||
                (exactLosslessAudio||exactPacketAudio)&&exists(db,"SELECT 1 FROM native_recognition_reviews WHERE source_sha=?",oldSha)||
                exists(db,"SELECT 1 FROM reading_progress WHERE sha256=?",oldSha)||
                exists(db,"SELECT 1 FROM reader_bookmarks WHERE sha256=?",oldSha)||
                exists(db,"SELECT 1 FROM cloud_progress WHERE scope=? AND kind<>'watch' AND identity LIKE ?",account,account+":"+oldId+":%"))return false;
            // Old provider ratings that cannot be bound to the exact
            // selected revision do not authorize a silent migration.
            String[] rated={account,Long.toString(oldId),Long.toString(oldRev.size),Long.toString(oldRev.modified),oldRemote.md5};
            if(exists(db,"SELECT 1 FROM cloud_object_ratings WHERE account=? AND fs_id=? AND NOT (bytes=? AND modified=? AND md5=?)",rated))return false;
            String[] newRated={account,Long.toString(newId),Long.toString(newRev.size),Long.toString(newRev.modified),newRemote.md5};
            if(!preserveExactRating(db,oldSha,newSha,rated,newRated))return false;
            try(Cursor c=db.rawQuery("SELECT position_ms,duration_ms,selected_location,local_pin,local_receipt FROM playback_progress WHERE sha256=?",new String[]{oldSha})){
                if(c.moveToFirst()){
                    long pos=c.getLong(0),duration=c.getLong(1);
                    if(Math.abs(duration-durationUs/1000L)>1L||pos>=duration||c.getInt(3)!=0||c.getInt(4)!=0||(!c.isNull(2)&&c.getLong(2)!=before.locationId))return false;
                    if(exists(db,"SELECT 1 FROM playback_progress WHERE sha256=? AND (position_ms<>? OR duration_ms<>? OR (selected_location IS NOT NULL AND selected_location<>?))",newSha,Long.toString(pos),Long.toString(duration),Long.toString(after.locationId)))return false;
                    db.execSQL("INSERT OR IGNORE INTO playback_progress(sha256,position_ms,duration_ms,updated_at,selected_location,local_pin,local_receipt) SELECT ?,position_ms,duration_ms,updated_at,?,0,0 FROM playback_progress WHERE sha256=?",new Object[]{newSha,after.locationId,oldSha});
                }
            }
            try(Cursor c=db.rawQuery("SELECT identity,position,total FROM cloud_progress WHERE scope=? AND kind='watch' AND identity LIKE ?",new String[]{account,account+":"+oldId+":%"})){
                while(c.moveToNext()){
                    if(!NexusPlaybackHistory.sameCloudRevision(c.getString(0),oldCloud)||Math.abs(c.getLong(2)-durationUs/1000L)>1L)return false;
                    if(exists(db,"SELECT 1 FROM cloud_progress WHERE scope=? AND kind='watch' AND identity=? AND (position<>? OR total<>?)",account,newCloud,Long.toString(c.getLong(1)),Long.toString(c.getLong(2))))return false;
                    db.execSQL("INSERT OR IGNORE INTO cloud_progress(scope,kind,identity,uri,mime,name,position,total,updated_at,source_bytes,source_modified,remaining_scroll) SELECT scope,kind,?,?,?,?,position,total,updated_at,?,?,0 FROM cloud_progress WHERE scope=? AND kind='watch' AND identity=?",new Object[]{newCloud,newUri,after.mime,after.displayName,newRev.size,newRev.modified,account,c.getString(0)});
                }
            }
            // Media3 track-choice fingerprints include runtime group labels.
            // An explicit choice cannot be transported purely from MP4 track
            // IDs. Retain the old original in that case, rather than reset it.
            if(hasExplicitMediaTrackChoice(oldSha,account,oldRev))return false;
            db.execSQL("INSERT OR IGNORE INTO content_relations(output_sha,source_sha,kind,operation,created_at) VALUES(?,?,?,?,?)",new Object[]{newSha,oldSha,"media_edition_supersedes",operation,System.currentTimeMillis()});
            db.setTransactionSuccessful();return true;
        }finally{db.endTransaction();helper.close();}
    }
    boolean hasExplicitCleanupTrackChoice(String sha,String account,com.openlocal.office.core.FgCloudRevision.Selection revision){
        return hasExplicitMediaTrackChoice(sha,account,revision);
    }
    private boolean hasExplicitMediaTrackChoice(String sha,String account,com.openlocal.office.core.FgCloudRevision.Selection revision){
        String cloudKey;
        try{
            java.security.MessageDigest d=java.security.MessageDigest.getInstance("SHA-256");
            for(String value:new String[]{account,revision.path,revision.suffix()}){
                d.update(Integer.toString(value.length()).getBytes(java.nio.charset.StandardCharsets.US_ASCII));d.update((byte)':');
                d.update(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            StringBuilder result=new StringBuilder("tb-v1:");for(byte b:d.digest()){result.append(Character.forDigit((b&255)>>>4,16));result.append(Character.forDigit(b&15,16));}
            cloudKey=result.toString();
        }catch(java.security.NoSuchAlgorithmException e){return true;}
        var all=app.getSharedPreferences("nexus_video_tracks",Context.MODE_PRIVATE).getAll();
        for(String key:all.keySet())if(key.startsWith(sha+":")||key.startsWith(cloudKey+":"))return true;
        // Earlier selections may have omitted the already observed MD5 in
        // the URI suffix. Such exact historical preferences also own state.
        if(revision.md5!=null)return hasExplicitMediaTrackChoice(sha,account,new com.openlocal.office.core.FgCloudRevision.Selection(revision.path,revision.objectId,revision.size,revision.modified));
        return false;
    }
    boolean retireMediaEditionLocation(String account,long oldId,String oldSha,long bytes,String md5,String newSha,String operation,String expectedPath,long absentObservedAt){
        return retireVerifiedEditionLocation(account,oldId,oldSha,bytes,md5,newSha,operation,expectedPath,absentObservedAt,true);
    }
    private boolean retireVerifiedEditionLocation(String account,long oldId,String oldSha,long bytes,String md5,String newSha,String operation,String expectedPath,long absentObservedAt,boolean media){
        requireRatingIdentity(oldSha);requireRatingIdentity(newSha);requireRatingIdentity(operation);
        if(expectedPath==null||!expectedPath.startsWith("/")||absentObservedAt<=0)return false;
        String kind=media?"media_edition_supersedes":"book_append_supersedes";
        String progress=media?"watch":"read",archive=media?"media_retired_cloud_progress":"book_retired_cloud_progress";
        Database helper=new Database(app);SQLiteDatabase db=helper.getWritableDatabase();db.beginTransaction();
        try{
            String[] exact={account,Long.toString(oldId),oldSha,Long.toString(bytes),md5};
            if(!exists(db,"SELECT 1 FROM content_relations WHERE output_sha=? AND source_sha=? AND kind=? AND operation=?",newSha,oldSha,kind,operation))
                throw new IllegalStateException("Retired original no longer matches its verified replacement lineage");
            // A moved, newly pinned or replaced old ID can still represent
            // a real original at another path. Do not remove its current
            // proof or current history merely because the requested path
            // was observed absent. An absent row/proof is idempotent cleanup.
            if(exists(db,"SELECT 1 FROM remote_locations WHERE account=? AND fs_id=?",account,Long.toString(oldId))&&
                !exists(db,"SELECT 1 FROM remote_locations WHERE account=? AND fs_id=? AND sha256=? AND bytes=? AND remote_md5=? AND pinned=0 AND path=?",account,Long.toString(oldId),oldSha,Long.toString(bytes),md5,expectedPath))return false;
            if(exists(db,"SELECT 1 FROM remote_content_proofs WHERE account=? AND fs_id=? AND NOT (sha256=? AND bytes=? AND md5=?)",exact))return false;
            // A fresh exact readback after the old absence may mean the
            // owner restored the prior copy. Preserve that new proof and
            // do not remove its current catalogue entry on stale evidence.
            if(exists(db,"SELECT 1 FROM remote_content_proofs WHERE account=? AND fs_id=? AND verified_at>?",account,Long.toString(oldId),Long.toString(absentObservedAt)))return false;
            db.execSQL("CREATE TABLE IF NOT EXISTS "+archive+" AS SELECT * FROM cloud_progress WHERE 0");
            db.execSQL("INSERT INTO "+archive+" SELECT * FROM cloud_progress WHERE scope=? AND kind=? AND identity LIKE ?",new Object[]{account,progress,account+":"+oldId+":%"});
            db.delete("cloud_progress","scope=? AND kind=? AND identity LIKE ?",new String[]{account,progress,account+":"+oldId+":%"});
            db.delete("remote_content_proofs","account=? AND fs_id=? AND sha256=? AND bytes=? AND md5=?",exact);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();helper.close();}
        publishHistoryChange(media);return true;
    }
    /** Preserve each selected original's individual state; the fused
     * video's score is not an average or a new user observation. The source
     * SHA and exact original location remain in the episode membership. */
    boolean preserveEpisodeRetirement(Item source,Item output,RemoteLocation old,RemoteLocation replacement,
            com.openlocal.office.core.FgCloudRevision.Selection revision,com.openlocal.office.core.FgCloudRevision.Selection outputRevision,String certificate,String incorporation){
        requireRatingIdentity(certificate);requireRatingIdentity(source.sha256);requireRatingIdentity(output.sha256);
        if(old.pinned||!hasVerifiedCloudLocation(old)||!hasVerifiedCloudLocation(replacement)||old.fsId!=revision.objectId||
            !source.sha256.equals(old.sha256)||!output.sha256.equals(replacement.sha256)||old.fsId==replacement.fsId)return false;
        RemoteLocation selected=exactVerifiedCloudLocation(source);
        if(selected==null||selected.fsId!=old.fsId||!selected.account.equals(old.account)||!selected.path.equals(old.path))return false;
        Database helper=new Database(app);SQLiteDatabase db=helper.getWritableDatabase();db.beginTransaction();
        try{
            if(!exists(db,"SELECT 1 FROM content_relations WHERE output_sha=? AND source_sha=? AND kind='assembled_from'",output.sha256,source.sha256))return false;
            // A distinct derivative that may need the actual original is
            // not automatically made dependent on a fused episode alias.
            if(exists(db,"SELECT 1 FROM content_relations WHERE source_sha=? AND output_sha<>? AND kind NOT IN ('assembled_from','episode_source_incorporated')",source.sha256,output.sha256))return false;
            org.json.JSONObject snapshot=new org.json.JSONObject();
            try{
                snapshot.put("sourceSha",source.sha256).put("sourceLocation",source.locationId).put("name",source.displayName).put("mime",source.mime)
                    .put("account",old.account).put("object",old.fsId).put("path",old.path).put("bytes",old.length).put("md5",old.md5)
                    .put("selectedModified",revision.modified).put("outputSha",output.sha256).put("outputLocation",output.locationId)
                    .put("incorporation",new org.json.JSONObject(incorporation));
                Integer rating=singleInt(db,"SELECT score FROM file_ratings WHERE sha256=?",source.sha256);
                Integer scoped=singleInt(db,"SELECT score FROM cloud_object_ratings WHERE account=? AND fs_id=? AND bytes=? AND modified=? AND md5=?",old.account,Long.toString(old.fsId),Long.toString(old.length),Long.toString(revision.modified),old.md5);
                if(rating!=null)snapshot.put("contentRating",rating);if(scoped!=null)snapshot.put("selectedCloudRating",scoped);
                try(Cursor c=db.rawQuery("SELECT position_ms,duration_ms,updated_at,selected_location FROM playback_progress WHERE sha256=?",new String[]{source.sha256})){
                    if(c.moveToFirst())snapshot.put("contentProgress",new org.json.JSONObject().put("position",c.getLong(0)).put("total",c.getLong(1)).put("updated",c.getLong(2)).put("location",c.isNull(3)?org.json.JSONObject.NULL:c.getLong(3)));
                }
                org.json.JSONArray cloud=new org.json.JSONArray();
                try(Cursor c=db.rawQuery("SELECT identity,position,total,updated_at,uri FROM cloud_progress WHERE scope=? AND kind='watch' AND identity LIKE ?",new String[]{old.account,old.account+":"+old.fsId+":%"})){
                    while(c.moveToNext())cloud.put(new org.json.JSONObject().put("identity",c.getString(0)).put("position",c.getLong(1)).put("total",c.getLong(2)).put("updated",c.getLong(3)).put("uri",c.getString(4)));
                }
                snapshot.put("cloudProgress",cloud);
                db.execSQL("CREATE TABLE IF NOT EXISTS episode_retirement_history(certificate TEXT NOT NULL,source_location INTEGER NOT NULL,source_sha TEXT NOT NULL,output_sha TEXT NOT NULL,metadata TEXT NOT NULL,PRIMARY KEY(certificate,source_location))");
                db.execSQL("INSERT OR IGNORE INTO episode_retirement_history(certificate,source_location,source_sha,output_sha,metadata) VALUES(?,?,?,?,?)",new Object[]{certificate,source.locationId,source.sha256,output.sha256,snapshot.toString()});
                if(!exists(db,"SELECT 1 FROM episode_retirement_history WHERE certificate=? AND source_location=? AND source_sha=? AND output_sha=?",certificate,Long.toString(source.locationId),source.sha256,output.sha256))return false;
                db.execSQL("INSERT OR IGNORE INTO content_relations(output_sha,source_sha,kind,operation,created_at) VALUES(?,?,?,?,?)",new Object[]{output.sha256,source.sha256,"episode_source_incorporated",certificate,System.currentTimeMillis()});
                mapEpisodeResume(db,snapshot,source,output,old,replacement,revision,outputRevision,new org.json.JSONObject(incorporation));
            }catch(org.json.JSONException invalid){throw new IllegalStateException("Episode history could not be preserved",invalid);}
            db.setTransactionSuccessful();return true;
        }finally{db.endTransaction();helper.close();}
    }
    /** Translate only an exactly affine retained interval or a certified
     * packet-repeat witness. An ambiguous position stays in source history;
     * zero may mean either unwatched or finished in the existing player. */
    private static Long episodeMappedPosition(org.json.JSONObject incorporation,long position,long duration)throws org.json.JSONException{
        long sourceUs=incorporation.getLong("durationUs"),outputUs=incorporation.getLong("outputDurationUs");
        if(position<=0||position>=duration||Math.abs(duration-sourceUs/1000L)>1L)return null;
        long pos=Math.multiplyExact(position,1000L);Long mapped=null;
        org.json.JSONArray spans=incorporation.getJSONArray("spans");
        for(int i=0;i<spans.length();i++){
            var r=spans.getJSONObject(i);long from=r.getLong("fromUs"),until=r.isNull("untilUs")?sourceUs:r.getLong("untilUs"),out=r.getLong("outputFromUs"),end=r.getLong("outputUntilUs");
            if(pos>=from&&pos<until&&until-from==end-out){long candidate=out+pos-from;if(mapped!=null&&mapped!=candidate)return null;mapped=candidate;}
        }
        if(mapped==null){org.json.JSONArray witnesses=incorporation.optJSONArray("exactWitnessResume");
            if(witnesses!=null)for(int i=0;i<witnesses.length();i++){
                var r=witnesses.getJSONObject(i);long from=r.getLong("fromUs"),until=r.getLong("untilUs");
                if(pos>=from&&pos<until){long candidate=r.getLong("outputFromUs")+pos-from;if(mapped!=null&&mapped!=candidate)return null;mapped=candidate;}
            }
        }
        return mapped!=null&&mapped>=0&&mapped<outputUs&&mapped%1000L==0L&&mapped/1000L<outputUs/1000L?mapped/1000L:null;
    }
    private void mapEpisodeResume(SQLiteDatabase db,org.json.JSONObject snapshot,Item source,Item output,RemoteLocation old,RemoteLocation replacement,
            com.openlocal.office.core.FgCloudRevision.Selection revision,com.openlocal.office.core.FgCloudRevision.Selection outputRevision,
            org.json.JSONObject incorporation)throws org.json.JSONException{
        long latest=0L;Long mapped=null;var local=snapshot.optJSONObject("contentProgress");
        if(local!=null&&!local.isNull("location")&&local.getLong("location")==source.locationId){
            Long value=episodeMappedPosition(incorporation,local.getLong("position"),local.getLong("total"));
            if(value!=null){latest=local.getLong("updated");mapped=value;}
        }
        String oldIdentity=NexusPlaybackHistory.cloudIdentity(old.account,Long.toString(old.fsId),old.length,revision.modified/1000L);
        String admitted=NexusPlaybackHistory.cloudIdentity(old.account,Long.toString(old.fsId),old.length,incorporation.optLong("admittedModified",revision.modified)/1000L);
        org.json.JSONArray cloud=snapshot.getJSONArray("cloudProgress");for(int i=0;i<cloud.length();i++){
            var p=cloud.getJSONObject(i);if(p.getLong("updated")<=latest||!(NexusPlaybackHistory.sameCloudRevision(oldIdentity,p.getString("identity"))||NexusPlaybackHistory.sameCloudRevision(admitted,p.getString("identity"))))continue;
            Long value=episodeMappedPosition(incorporation,p.getLong("position"),p.getLong("total"));if(value!=null){latest=p.getLong("updated");mapped=value;}
        }
        if(mapped==null||latest<=0)return;
        // Never replace a newer genuine progress record for the combined
        // video, whether it was watched through Library or a cloud URI.
        if(exists(db,"SELECT 1 FROM playback_progress WHERE sha256=? AND updated_at>=?",output.sha256,Long.toString(latest))||
            exists(db,"SELECT 1 FROM cloud_progress WHERE scope=? AND kind='watch' AND identity LIKE ? AND updated_at>=?",replacement.account,replacement.account+":"+replacement.fsId+":%",Long.toString(latest)))return;
        long total=incorporation.getLong("outputDurationUs")/1000L;if(mapped>=total)return;
        String identity=NexusPlaybackHistory.cloudIdentity(replacement.account,Long.toString(replacement.fsId),replacement.length,outputRevision.modified/1000L);
        if(identity==null)return;
        // Existing exact direct-cloud history stays in its own mode; don't
        // create a second canonical Continue entry alongside it.
        if(exists(db,"SELECT 1 FROM cloud_progress WHERE scope=? AND kind='watch' AND identity=?",replacement.account,identity)){
            db.execSQL("UPDATE cloud_progress SET position=?,total=?,updated_at=?,source_bytes=?,source_modified=? WHERE scope=? AND kind='watch' AND identity=? AND updated_at<?",new Object[]{mapped,total,latest,replacement.length,outputRevision.modified,replacement.account,identity,latest});
        }else{
            long selection;
            try(Cursor c=db.rawQuery("SELECT id FROM locations WHERE sha256=? AND source_kind='cloud-verified' AND account_key=? AND origin_key=?",new String[]{output.sha256,replacement.account,NexusOriginalStore.sourceKey("terabox:"+replacement.account+":"+replacement.fsId)})){
                if(!c.moveToFirst())return;selection=c.getLong(0);if(c.moveToNext())return;
            }
            db.execSQL("INSERT OR IGNORE INTO playback_progress(sha256,position_ms,duration_ms,updated_at,selected_location,local_pin,local_receipt) VALUES(?,?,?,?,?,0,0)",new Object[]{output.sha256,mapped,total,latest,selection});
            db.execSQL("UPDATE playback_progress SET position_ms=?,duration_ms=?,updated_at=?,selected_location=?,local_pin=0,local_receipt=0 WHERE sha256=? AND updated_at<?",new Object[]{mapped,total,latest,selection,output.sha256,latest});
        }
    }
    /** Exact confirmed policy departure removes only active content custody,
     * never the immutable original, owner ratings, history, local pins or
     * other aliases. A newer independent proof or changed binding wins.
     * Zero the location's availability marker instead of erasing provenance. */
    boolean retireRatingPolicyRemoteProof(String account,long id,String path,long bytes,String md5,String sha,long absentAt){
        remoteIdentity(account,id,path,bytes,md5);
        if(absentAt<=0||!md5.matches("[0-9a-f]{32}"))return false;
        if(sha!=null)requireRatingIdentity(sha);
        Database helper=new Database(app);SQLiteDatabase db=helper.getWritableDatabase();db.beginTransaction();
        try{
            String[] key={account,Long.toString(id)};
            try(Cursor c=db.rawQuery("SELECT path,bytes,remote_md5,sha256,pinned,verified_at FROM remote_locations WHERE account=? AND fs_id=?",key)){
                if(!c.moveToFirst()){
                    if(exists(db,"SELECT 1 FROM remote_content_proofs WHERE account=? AND fs_id=?",key))return false;
                    db.setTransactionSuccessful();return true;
                }
                if(!path.equals(c.getString(0))||c.getLong(1)!=bytes||!md5.equals(c.getString(2))||
                    sha==null||!sha.equals(c.getString(3))||c.getInt(4)!=0||c.getLong(5)>absentAt)return false;
            }
            String[] exact={account,Long.toString(id),sha,Long.toString(bytes),md5};
            if(exists(db,"SELECT 1 FROM remote_content_proofs WHERE account=? AND fs_id=? AND NOT (sha256=? AND bytes=? AND md5=?)",exact)||
                exists(db,"SELECT 1 FROM remote_content_proofs WHERE account=? AND fs_id=? AND verified_at>?",account,Long.toString(id),Long.toString(absentAt)))return false;
            db.delete("remote_content_proofs","account=? AND fs_id=? AND sha256=? AND bytes=? AND md5=?",exact);
            db.execSQL("UPDATE remote_locations SET verified_at=0 WHERE account=? AND fs_id=? AND sha256=? AND bytes=? AND remote_md5=? AND path=? AND pinned=0",
                new Object[]{account,id,sha,bytes,md5,path});
            db.setTransactionSuccessful();return true;
        }finally{db.endTransaction();helper.close();}
    }
    /** Local-only after exact location absence, preserving historical source
     * ratings/progress and all other independent cloud aliases. */
    boolean retireEpisodeSourceLocation(String account,long id,String sha,long bytes,String md5,String output,String certificate,String path,long absentAt){
        requireRatingIdentity(sha);requireRatingIdentity(output);requireRatingIdentity(certificate);
        Database helper=new Database(app);SQLiteDatabase db=helper.getWritableDatabase();db.beginTransaction();
        try{
            if(!exists(db,"SELECT 1 FROM content_relations WHERE output_sha=? AND source_sha=? AND kind='episode_source_incorporated' AND operation=?",output,sha,certificate))throw new IllegalStateException("Missing exact episode incorporation lineage");
            String[] exact={account,Long.toString(id),sha,Long.toString(bytes),md5};
            if(exists(db,"SELECT 1 FROM remote_locations WHERE account=? AND fs_id=?",account,Long.toString(id))&&
                !exists(db,"SELECT 1 FROM remote_locations WHERE account=? AND fs_id=? AND sha256=? AND bytes=? AND remote_md5=? AND pinned=0 AND path=?",account,Long.toString(id),sha,Long.toString(bytes),md5,path))return false;
            if(exists(db,"SELECT 1 FROM remote_content_proofs WHERE account=? AND fs_id=? AND NOT (sha256=? AND bytes=? AND md5=?)",exact)||
                exists(db,"SELECT 1 FROM remote_content_proofs WHERE account=? AND fs_id=? AND verified_at>?",account,Long.toString(id),Long.toString(absentAt)))return false;
            db.execSQL("CREATE TABLE IF NOT EXISTS episode_retired_cloud_progress AS SELECT * FROM cloud_progress WHERE 0");
            db.execSQL("INSERT INTO episode_retired_cloud_progress SELECT * FROM cloud_progress WHERE scope=? AND kind='watch' AND identity LIKE ?",new Object[]{account,account+":"+id+":%"});
            db.delete("cloud_progress","scope=? AND kind='watch' AND identity LIKE ?",new String[]{account,account+":"+id+":%"});
            db.delete("remote_content_proofs","account=? AND fs_id=? AND sha256=? AND bytes=? AND md5=?",exact);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();helper.close();}
        publishHistoryChange(true);return true;
    }
    private static boolean exists(SQLiteDatabase db,String sql,String...args){try(Cursor c=db.rawQuery(sql,args)){return c.moveToFirst();}}
    private static Integer singleInt(SQLiteDatabase db,String sql,String...args){try(Cursor c=db.rawQuery(sql,args)){return c.moveToFirst()?c.getInt(0):null;}}
    private static boolean sameBookBookmark(Bookmark a,Bookmark b){return a.chapter==b.chapter&&a.fraction==b.fraction&&a.mode==b.mode&&a.layout==b.layout&&a.anchor==b.anchor;}
    private boolean copyBookPreferences(String from,String to,int oldCount,int mode,int[] positions){
        String className=NexusReaderActivity.class.getName();String pkg=app.getPackageName();
        String name=className.startsWith(pkg+".")?className.substring(pkg.length()+1):className;
        android.content.SharedPreferences prefs=app.getSharedPreferences(name,Context.MODE_PRIVATE);
        java.util.Map<String,?> all=prefs.getAll();android.content.SharedPreferences.Editor editor=prefs.edit();
        for(String suffix:new String[]{"",":layout",":text-scale",":scroll-page",":scroll-layout",":scroll-mode",":scroll-fraction",":raster-fraction",":scroll-offset",":scroll-anchor"}){
            Object a=all.get(from+suffix),b=all.get(to+suffix);if(a==null)continue;
            if(suffix.isEmpty()||suffix.equals(":scroll-page")||suffix.equals(":scroll-anchor")){
                if(!(a instanceof Integer)||(Integer)a<0||(Integer)a>=oldCount)return false;
                a=positions[(Integer)a];
            }
            if(b!=null&&!a.equals(b))return false;
            if(suffix.equals(":scroll-mode")&&(!(a instanceof Integer)||(Integer)a!=mode))return false;
            if(a instanceof Integer)editor.putInt(to+suffix,(Integer)a);else if(a instanceof Float)editor.putFloat(to+suffix,(Float)a);else return false;
        }
        return editor.commit();
    }

    /** Membership is computed on demand over canonical SHA identities.
     * Each result is one content item irrespective of multiple proven locations. */
    public List<Item> collectionPage(String kind,String value,long after,int limit){
        return collectionPage(kind,value,after,limit,new com.ailm.android.runtime.FusionCollectionOrder.View());
    }
    public List<Item> collectionPage(String kind,String value,long after,int limit,com.ailm.android.runtime.FusionCollectionOrder.View view){
        return collectionPage(kind,value,after,limit,view,false);
    }
    List<Item> collectionEpisodePage(String kind,String value,long after,int limit,com.ailm.android.runtime.FusionCollectionOrder.View view){
        return collectionPage(kind,value,after,limit,view,true);
    }
    /** A page and its count must query the identical eligible population. */
    private static final class CollectionPopulation {
        final boolean membershipOrder;
        final ArrayList<String> args=new ArrayList<>();
        final String from;
        CollectionPopulation(String kind,String value,com.ailm.android.runtime.FusionCollectionOrder.View view,
                             boolean videosOnly,List<String> scopes){
            boolean manual="manual".equals(kind);
            String history="";
            membershipOrder=manual&&view.order.equals("Collection order");
            String filter;
            switch(kind){
                case "manual":
                    filter="cm.collection_id=?";args.add(value);break;
                case "local_rating":
                    int score=Integer.parseInt(value);
                    if(!PersonalRating.isScore(score))throw new IllegalArgumentException("Invalid rating");
                    filter="EXISTS(SELECT 1 FROM file_ratings r WHERE r.sha256=o.sha256 AND r.score>=?)";args.add(value);break;
                case "offline_pin":
                    filter="EXISTS(SELECT 1 FROM remote_locations r WHERE r.sha256=o.sha256 AND r.pinned=1)";break;
                case "continue_watching":
                    history="JOIN playback_progress p ON p.sha256=o.sha256 ";
                    filter="o.mime LIKE 'video/%' AND p.position_ms>0";break;
                case "continue_reading":
                    history="JOIN reading_progress p ON p.sha256=o.sha256 ";
                    filter="(p.position<p.total-1 OR p.remaining_scroll=1)";break;
                case "related_output":
                    filter="EXISTS(SELECT 1 FROM content_relations r WHERE r.output_sha=o.sha256)";break;
                case "media_type":
                    switch(value){
                        case "image":filter="o.mime LIKE 'image/%'";break;
                        case "video":filter="o.mime LIKE 'video/%'";break;
                        case "audio":filter="o.mime LIKE 'audio/%'";break;
                        case "books":filter="(o.mime IN ('application/pdf','text/plain','application/epub+zip','application/x-cbz','application/x-cbr') OR o.mime LIKE '%comic%' OR o.mime LIKE '%wordprocessingml%')";break;
                        case "assets":filter="(o.mime NOT LIKE 'image/%' AND o.mime NOT LIKE 'video/%' AND o.mime NOT LIKE 'audio/%' AND o.mime NOT IN ('application/pdf','text/plain','application/epub+zip','application/x-cbz','application/x-cbr') AND o.mime NOT LIKE '%comic%' AND o.mime NOT LIKE '%wordprocessingml%')";break;
                        default:throw new IllegalArgumentException("Invalid media rule");
                    }break;
                default:throw new IllegalArgumentException("Unsupported content collection");
            }
            if(videosOnly)filter="("+filter+") AND o.mime LIKE 'video/%'";
            com.ailm.android.runtime.FusionCollectionOrder.Predicate metadata=com.ailm.android.runtime.FusionCollectionOrder.filter(view);
            String population="SELECT l.id AS image_id,l.sha256,l.display_name AS filename,o.mime AS mime_type,l.source_kind,l.account_key,o.byte_length AS size_bytes,NULL AS modified_at_ms,"+
                (manual?"cm.added_at":"0")+" AS membership_added_at,"+(manual?"cm.selected_location":"NULL")+" AS selected_location"+
                (videosOnly?","+NexusCollectionAlias.retainedPin()+" AS retained_pin":"")+" FROM locations l JOIN originals o ON o.sha256=l.sha256 "+
                (manual?"JOIN collection_members cm ON cm.sha256=o.sha256 ":history)+"WHERE ("+filter+") AND "+
                (history.isEmpty()?NexusCollectionAlias.eligible(scopes,metadata,args,manual):NexusCollectionAlias.history(scopes,metadata,args));
            from=" FROM ("+population+") i WHERE 1=1";
        }
    }
    /** An exact cover is an eligible collection row, not a lookup by SHA.
     * For mixed collections a bounded fallback can skip a long prefix of
     * non-visual assets without decoding or retaining that prefix. */
    List<Item> collectionCovers(String kind,String value,long location){
        if(location<0 || (location!=0&&!"manual".equals(kind)))throw new IllegalArgumentException("Invalid cover");
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            db.setCustomScalarFunction("nexus_collection_origin",NexusOriginalStore::sourceKey);
            List<String> scopes=connectedHistoryScopes();
            String before=NexusCollectionRevision.stamp(db);
            CollectionPopulation plan=new CollectionPopulation(kind,value,new com.ailm.android.runtime.FusionCollectionOrder.View(),false,scopes);
            String where;
            if(location!=0){
                where=" AND i.image_id=? LIMIT 1";
                plan.args.add(Long.toString(location));
            }else{
                where=" AND (i.mime_type LIKE 'image/%' OR i.mime_type LIKE 'video/%' OR i.mime_type LIKE 'audio/%'"+
                    " OR i.mime_type LIKE '%comic%' OR i.mime_type IN ('application/pdf','application/epub+zip','application/x-cbz','application/x-cbr'))"+
                    " ORDER BY i.image_id ASC LIMIT 4";
            }
            List<Item> rows=new ArrayList<>();
            try(Cursor c=db.rawQuery("SELECT i.image_id,i.sha256,i.filename,i.mime_type,i.source_kind,i.account_key,i.size_bytes,i.membership_added_at,i.selected_location"+
                plan.from+where,plan.args.toArray(new String[0]))){
                while(c.moveToNext())rows.add(item(c,c.getLong(7),!c.isNull(8)));
            }
            if(!before.equals(NexusCollectionRevision.stamp(db))||!scopes.equals(connectedHistoryScopes()))
                throw new IllegalStateException("Collection changed while choosing a cover");
            return rows;
        }finally{helper.close();}
    }
    long collectionCount(String kind,String value,com.ailm.android.runtime.FusionCollectionOrder.View view,List<String> only){
        if(only!=null){
            if(only.size()>100)throw new IllegalArgumentException("Invalid collection overlap page");
            if(only.isEmpty())return 0L;
            for(String sha:only)requireRatingIdentity(sha);
        }
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            db.setCustomScalarFunction("nexus_collection_origin",NexusOriginalStore::sourceKey);
            List<String> scopes=connectedHistoryScopes();
            CollectionPopulation plan=new CollectionPopulation(kind,value,view,false,scopes);
            String predicate="";
            if(only!=null){
                predicate=" AND i.selected_location IS NULL AND i.sha256 IN ("+String.join(",",Collections.nCopies(only.size(),"?"))+")";
                plan.args.addAll(only);
            }
            String before=NexusCollectionRevision.stamp(db);
            long count;
            try(Cursor rows=db.rawQuery("SELECT COUNT(*)"+plan.from+predicate,plan.args.toArray(new String[0]))){
                if(!rows.moveToFirst())throw new IllegalStateException("Collection count unavailable");
                count=rows.getLong(0);
            }
            if(!before.equals(NexusCollectionRevision.stamp(db))||!scopes.equals(connectedHistoryScopes()))
                throw new IllegalStateException("Collection changed while counting");
            return count;
        }finally{helper.close();}
    }
    private List<Item> collectionPage(String kind,String value,long after,int limit,com.ailm.android.runtime.FusionCollectionOrder.View view,boolean videosOnly){
        if(after<0||limit<1||limit>100)throw new IllegalArgumentException("Invalid collection page");
        ArrayList<Item> rows=new ArrayList<>();
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            db.setCustomScalarFunction("nexus_collection_origin",NexusOriginalStore::sourceKey);
            List<String> scopes=connectedHistoryScopes();
            CollectionPopulation plan=new CollectionPopulation(kind,value,view,videosOnly,scopes);
            boolean membershipOrder=plan.membershipOrder;
            ArrayList<String> args=plan.args;
            String from=plan.from;
            // BEGIN IMMEDIATE reserves the single WAL writer, even for a SELECT.
            // Compare the trigger-backed frontier on both sides instead.
            String before=NexusCollectionRevision.stamp(db);
            com.ailm.android.runtime.FusionCollectionOrder.Anchor anchor=null;
            long added=0L;
            String sha=null;
            if(after>0&&(membershipOrder||!view.order.equals("Collection order"))){
                ArrayList<String> bound=new ArrayList<>(args);bound.add(Long.toString(after));
                try(Cursor c=db.rawQuery("SELECT i.image_id,i.filename,i.size_bytes,COALESCE(i.modified_at_ms,0),i.membership_added_at,i.sha256"+from+" AND i.image_id=?",bound.toArray(new String[0]))){
                    if(!c.moveToFirst())throw new IllegalStateException("Collection membership or metadata changed; refresh the view");
                    added=c.getLong(4);sha=c.getString(5);
                    anchor=new com.ailm.android.runtime.FusionCollectionOrder.Anchor(c.getLong(0),c.getString(1),c.getLong(2),c.getLong(3));
                }
            }
            String continuation;
            if(membershipOrder&&after>0){
                continuation="(i.membership_added_at>CAST(? AS INTEGER) OR (i.membership_added_at=CAST(? AS INTEGER) AND i.sha256>?))";
                args.add(Long.toString(added));args.add(Long.toString(added));args.add(sha);
            }else{
                com.ailm.android.runtime.FusionCollectionOrder.Predicate tail=com.ailm.android.runtime.FusionCollectionOrder.after(view,after,anchor);
                continuation=tail.sql;args.addAll(tail.args);
            }
            String order=membershipOrder?"i.membership_added_at ASC,i.sha256 ASC":com.ailm.android.runtime.FusionCollectionOrder.orderBy(view);
            args.add(Integer.toString(limit));
            try(Cursor c=db.rawQuery("SELECT i.image_id,i.sha256,i.filename,i.mime_type,i.source_kind,i.account_key,i.size_bytes,i.membership_added_at,i.selected_location"+from+
                " AND ("+continuation+") ORDER BY "+order+" LIMIT ?",args.toArray(new String[0]))){
                while(c.moveToNext())rows.add(item(c,c.getLong(7),!c.isNull(8)));
            }
            if(!before.equals(NexusCollectionRevision.stamp(db))||!scopes.equals(connectedHistoryScopes()))
                throw new IllegalStateException("Collection changed during query; refresh the view");
        }finally{helper.close();}
        return rows;
    }
    /** Stream just the authorized, filtered videos into the player's normal
     * private snapshot, including entries outside the current pager window.
     * The selected row must resolve to the same URI, title, type and digest.
     * Never put the playlist in an Activity extra or fetch any media bytes. */
    String collectionVideoQueue(String kind,String value,com.ailm.android.runtime.FusionCollectionOrder.View view,
                                String expected,NexusFileOpen.PlaybackItem selected) throws Exception {
        if(kind.startsWith("continue_")||!selected.mime().startsWith("video/"))
            throw new IllegalArgumentException("Expected a collection video");
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            db.setCustomScalarFunction("nexus_collection_origin",NexusOriginalStore::sourceKey);
            List<String> scopes=connectedHistoryScopes();
            String before=NexusCollectionRevision.stamp(db);
            if(!(before+":"+String.join(",",scopes)).equals(expected))
                throw new IllegalStateException("Collection changed before playback.");
            CollectionPopulation plan=new CollectionPopulation(kind,value,view,true,scopes);
            String order=plan.membershipOrder?"i.membership_added_at ASC,i.sha256 ASC":
                com.ailm.android.runtime.FusionCollectionOrder.orderBy(view);
            String token;
            try(Cursor c=db.rawQuery("SELECT i.image_id,i.sha256,i.filename,i.mime_type,i.retained_pin"+
                    plan.from+" ORDER BY "+order,plan.args.toArray(new String[0]))){
                int count=c.getCount();
                List<NexusFileOpen.PlaybackItem> queue=new AbstractList<>(){
                    @Override public int size(){return count;}
                    @Override public NexusFileOpen.PlaybackItem get(int index){
                        if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();
                        if(!c.moveToPosition(index))throw new IllegalStateException("Collection video changed.");
                        Uri uri=NexusLibraryProvider.uriForCollection(app,c.getString(1),c.getLong(0),c.getInt(4)==1);
                        return new NexusFileOpen.PlaybackItem(uri,c.getString(3),c.getString(2),uri.toString());
                    }
                };
                int index=-1;
                String id=selected.uri().getQueryParameter("location");
                while(c.moveToNext()){
                    if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();
                    if(c.getString(0).equals(id)){index=c.getPosition();break;}
                }
                if(index<0||!selected.equals(queue.get(index)))
                    throw new IllegalStateException("Selected collection video changed.");
                token=count==1?null:NexusPlaybackQueueStore.writeSnapshot(app,queue,index,null);
            }
            if(!before.equals(NexusCollectionRevision.stamp(db))||!scopes.equals(connectedHistoryScopes()))
                throw new IllegalStateException("Collection changed while preparing playback.");
            return token;
        }finally{helper.close();}
    }
    public static final class BookSeedPage {
        public final List<Item> items;
        public final long cursor;
        public final boolean more;
        BookSeedPage(List<Item> items,long cursor,boolean more){this.items=items;this.cursor=cursor;this.more=more;}
    }
    /** Capture the high-water mark before scanning so concurrent imports
     * cannot be skipped. Historical books are seeded without rewriting data. */
    public BookSeedPage bookCandidatesAfter(long after,int limit){
        if(after<0||limit<1||limit>200)throw new IllegalArgumentException("Invalid seed cursor");
        ArrayList<Item> items=new ArrayList<>();
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            long ceiling=after;
            try(Cursor c=db.rawQuery("SELECT COALESCE(MAX(id),0) FROM locations",null)){
                if(c.moveToFirst())ceiling=Math.max(after,c.getLong(0));
            }
            long cursor=after;
            try(Cursor c=db.rawQuery("SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l JOIN originals o ON l.sha256=o.sha256 WHERE l.id>? AND l.id<=? AND (o.mime IN ('application/pdf','text/plain','application/epub+zip','application/vnd.openxmlformats-officedocument.wordprocessingml.document','application/vnd.comicbook+zip','application/x-cbz','application/vnd.comicbook-rar','application/x-cbr') OR LOWER(l.display_name) LIKE '%.cbr' OR LOWER(l.display_name) LIKE '%.docx' OR LOWER(l.display_name) LIKE '%.xlsx' OR LOWER(l.display_name) LIKE '%.pptx' OR LOWER(l.display_name) LIKE '%.odt' OR LOWER(l.display_name) LIKE '%.ods' OR LOWER(l.display_name) LIKE '%.odp' OR LOWER(l.display_name) LIKE '%.odg' OR LOWER(l.display_name) LIKE '%.ora' OR LOWER(l.display_name) LIKE '%.kra' OR LOWER(l.display_name) LIKE '%.obj' OR LOWER(l.display_name) LIKE '%.stl' OR LOWER(l.display_name) LIKE '%.glb' OR LOWER(l.display_name) LIKE '%.gltf' OR LOWER(l.display_name) LIKE '%.pmx' OR LOWER(l.display_name) LIKE '%.pmd' OR LOWER(l.display_name) LIKE '%.glb.zip' OR LOWER(l.display_name) LIKE '%.gltf.zip' OR LOWER(l.display_name) LIKE '%.pmx.zip' OR LOWER(l.display_name) LIKE '%.pmd.zip' OR LOWER(l.display_name) LIKE '%.obj.zip') ORDER BY l.id LIMIT ?",
                new String[]{Long.toString(after),Long.toString(ceiling),Integer.toString(limit)})){
                while(c.moveToNext()){Item row=item(c);items.add(row);cursor=row.locationId;}
            }
            boolean more=items.size()==limit&&cursor<ceiling;
            return new BookSeedPage(items,more?cursor:ceiling,more);
        }finally{helper.close();}
    }
    /** One additional metadata-only frontier for newly supported private
     * document text. Existing book/index cursors remain undisturbed. */
    public BookSeedPage documentTextCandidatesAfter(long after,int limit){
        if(after<0||limit<1||limit>200)throw new IllegalArgumentException("Invalid document seed cursor");
        ArrayList<Item> items=new ArrayList<>();
        try(Database helper=new Database(app)){
            SQLiteDatabase db=helper.getReadableDatabase();long ceiling=after;
            try(Cursor c=db.rawQuery("SELECT COALESCE(MAX(id),0) FROM locations",null)){if(c.moveToFirst())ceiling=Math.max(after,c.getLong(0));}
            long cursor=after;
            String candidate="(o.mime IN ('application/msword','application/vnd.ms-excel','application/vnd.openxmlformats-officedocument.presentationml.presentation',"+
                "'application/vnd.oasis.opendocument.text','application/vnd.oasis.opendocument.spreadsheet','application/vnd.oasis.opendocument.presentation',"+
                "'application/x-sdocx','application/rtf','text/rtf','text/html','application/xhtml+xml','text/markdown') OR "+
                "(o.mime IN ('application/octet-stream','text/plain','application/zip','application/x-zip-compressed','*/*') AND "+
                "(LOWER(l.display_name) LIKE '%.doc' OR LOWER(l.display_name) LIKE '%.xls' OR LOWER(l.display_name) LIKE '%.pptx' OR "+
                "LOWER(l.display_name) LIKE '%.odt' OR LOWER(l.display_name) LIKE '%.ods' OR LOWER(l.display_name) LIKE '%.odp' OR "+
                "LOWER(l.display_name) LIKE '%.sdocx' OR LOWER(l.display_name) LIKE '%.rtf' OR LOWER(l.display_name) LIKE '%.html' OR "+
                "LOWER(l.display_name) LIKE '%.htm' OR LOWER(l.display_name) LIKE '%.xhtml' OR "+
                "LOWER(l.display_name) LIKE '%.md' OR LOWER(l.display_name) LIKE '%.markdown' OR LOWER(l.display_name) LIKE '%.txt')))";
            try(Cursor c=db.rawQuery("SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l "+
                "JOIN originals o ON l.sha256=o.sha256 WHERE l.id>? AND l.id<=? AND "+candidate+" ORDER BY l.id LIMIT ?",
                new String[]{Long.toString(after),Long.toString(ceiling),Integer.toString(limit)})){
                while(c.moveToNext()){Item row=item(c);items.add(row);cursor=row.locationId;}
            }
            boolean more=items.size()==limit&&cursor<ceiling;
            return new BookSeedPage(items,more?cursor:ceiling,more);
        }
    }
    /** Newly supported FictionBook originals have their own durable
     * metadata frontier, not a restart of the existing Library indexes. */
    public BookSeedPage fictionBookCandidatesAfter(long after,int limit){
        if(after<0||limit<1||limit>200)throw new IllegalArgumentException("Invalid FictionBook seed cursor");
        ArrayList<Item> items=new ArrayList<>();
        try(Database helper=new Database(app)){
            SQLiteDatabase db=helper.getReadableDatabase();long ceiling=after;
            try(Cursor c=db.rawQuery("SELECT COALESCE(MAX(id),0) FROM locations",null)){if(c.moveToFirst())ceiling=Math.max(after,c.getLong(0));}
            long cursor=after;
            String candidate="(o.mime IN ('application/x-fictionbook+xml','application/x-fictionbook','application/fb2+xml') OR "+
                "(o.mime IN ('application/octet-stream','text/plain','application/xml','text/xml','*/*') AND LOWER(l.display_name) LIKE '%.fb2'))";
            try(Cursor c=db.rawQuery("SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l "+
                "JOIN originals o ON l.sha256=o.sha256 WHERE l.id>? AND l.id<=? AND "+candidate+" ORDER BY l.id LIMIT ?",
                new String[]{Long.toString(after),Long.toString(ceiling),Integer.toString(limit)})){
                while(c.moveToNext()){Item row=item(c);items.add(row);cursor=row.locationId;}
            }
            boolean more=items.size()==limit&&cursor<ceiling;
            return new BookSeedPage(items,more?cursor:ceiling,more);
        }
    }
    public BookSeedPage mobiCandidatesAfter(long after,int limit){
        if(after<0||limit<1||limit>200)throw new IllegalArgumentException("Invalid Mobipocket seed cursor");
        ArrayList<Item> items=new ArrayList<>();
        try(Database helper=new Database(app)){
            SQLiteDatabase db=helper.getReadableDatabase();long ceiling=after;
            try(Cursor c=db.rawQuery("SELECT COALESCE(MAX(id),0) FROM locations",null)){if(c.moveToFirst())ceiling=Math.max(after,c.getLong(0));}
            long cursor=after;
            String candidate="(o.mime IN ('application/x-mobipocket-ebook','application/x-mobi','application/vnd.amazon.ebook') OR "+
                "(o.mime IN ('application/octet-stream','text/plain','*/*') AND (LOWER(l.display_name) LIKE '%.mobi' OR LOWER(l.display_name) LIKE '%.azw' OR LOWER(l.display_name) LIKE '%.azw3')))";
            try(Cursor c=db.rawQuery("SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l "+
                "JOIN originals o ON l.sha256=o.sha256 WHERE l.id>? AND l.id<=? AND "+candidate+" ORDER BY l.id LIMIT ?",
                new String[]{Long.toString(after),Long.toString(ceiling),Integer.toString(limit)})){
                while(c.moveToNext()){Item row=item(c);items.add(row);cursor=row.locationId;}
            }
            boolean more=items.size()==limit&&cursor<ceiling;
            return new BookSeedPage(items,more?cursor:ceiling,more);
        }
    }
    /** Separate metadata-only one-time catch-up for grid formats. This
     * does not revisit the already indexed ordinary document populations. */
    public BookSeedPage gridTextCandidatesAfter(long after,int limit){
        if(after<0||limit<1||limit>200)throw new IllegalArgumentException("Invalid spreadsheet text seed cursor");
        ArrayList<Item> items=new ArrayList<>();
        try(Database helper=new Database(app)){
            SQLiteDatabase db=helper.getReadableDatabase();long ceiling=after;
            try(Cursor c=db.rawQuery("SELECT COALESCE(MAX(id),0) FROM locations",null)){if(c.moveToFirst())ceiling=Math.max(after,c.getLong(0));}
            long cursor=after;
            String candidate="(o.mime IN ('application/vnd.openxmlformats-officedocument.spreadsheetml.sheet','text/csv') OR "+
                "(o.mime IN ('application/octet-stream','text/plain','application/zip','application/x-zip-compressed','*/*','application/vnd.ms-excel') "+
                "AND (LOWER(l.display_name) LIKE '%.xlsx' OR LOWER(l.display_name) LIKE '%.csv')))";
            try(Cursor c=db.rawQuery("SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l "+
                "JOIN originals o ON l.sha256=o.sha256 WHERE l.id>? AND l.id<=? AND "+candidate+" ORDER BY l.id LIMIT ?",
                new String[]{Long.toString(after),Long.toString(ceiling),Integer.toString(limit)})){
                while(c.moveToNext()){Item row=item(c);items.add(row);cursor=row.locationId;}
            }
            boolean more=items.size()==limit&&cursor<ceiling;
            return new BookSeedPage(items,more?cursor:ceiling,more);
        }
    }
    // Prior preview frontier omitted the already supported local model and
    // art-package producers. Keep this exact subset separate for one-time
    // historical catch-up; do not revisit the entire retained Library.
    private static final String BOOK_PREVIEW_ADDED="(LOWER(l.display_name) LIKE '%.cbz' OR (l.source_kind='nexus-comic-release' AND LOWER(l.display_name) LIKE '%.zip'))";
    private static final String ANIMATION_PREVIEW_ADDED="(o.mime='image/x-ugoira' OR LOWER(l.display_name) LIKE '%.ugoira.zip' OR LOWER(l.display_name) LIKE '%.ugoira')";
    private static final String LEGACY_GRID_PREVIEW_ADDED="(LOWER(l.display_name) LIKE '%.xls' OR (o.mime='application/vnd.ms-excel' AND LOWER(l.display_name) NOT LIKE '%.csv' AND LOWER(l.display_name) NOT LIKE '%.xlsx'))";
    private static final String ADDED_PREVIEW_FORMATS=BOOK_PREVIEW_ADDED+" OR "+ANIMATION_PREVIEW_ADDED+" OR "+LEGACY_GRID_PREVIEW_ADDED+" OR LOWER(l.display_name) LIKE '%.obj' OR LOWER(l.display_name) LIKE '%.stl' OR LOWER(l.display_name) LIKE '%.glb' OR LOWER(l.display_name) LIKE '%.gltf' OR LOWER(l.display_name) LIKE '%.pmx' OR LOWER(l.display_name) LIKE '%.pmd' OR LOWER(l.display_name) LIKE '%.glb.zip' OR LOWER(l.display_name) LIKE '%.gltf.zip' OR LOWER(l.display_name) LIKE '%.pmx.zip' OR LOWER(l.display_name) LIKE '%.pmd.zip' OR LOWER(l.display_name) LIKE '%.obj.zip' OR LOWER(l.display_name) LIKE '%.odg' OR LOWER(l.display_name) LIKE '%.ora' OR LOWER(l.display_name) LIKE '%.kra' OR LOWER(l.display_name) LIKE '%.fb2' OR LOWER(l.display_name) LIKE '%.mobi' OR LOWER(l.display_name) LIKE '%.azw' OR LOWER(l.display_name) LIKE '%.azw3'";
    private static final String ORIGINAL_PREVIEW_FORMATS="o.mime LIKE 'image/%' OR o.mime LIKE 'video/%' OR o.mime LIKE 'audio/%' OR o.mime LIKE '%pdf%' OR o.mime LIKE '%epub%' OR o.mime LIKE '%comic%' OR o.mime IN ('application/x-cbz','application/x-cbr','application/vnd.rar') OR LOWER(l.display_name) LIKE '%.cbr' OR LOWER(l.display_name) LIKE '%.txt' OR LOWER(l.display_name) LIKE '%.md' OR LOWER(l.display_name) LIKE '%.docx' OR LOWER(l.display_name) LIKE '%.doc' OR LOWER(l.display_name) LIKE '%.rtf' OR LOWER(l.display_name) LIKE '%.html' OR LOWER(l.display_name) LIKE '%.htm' OR LOWER(l.display_name) LIKE '%.pptx' OR LOWER(l.display_name) LIKE '%.odt' OR LOWER(l.display_name) LIKE '%.ods' OR LOWER(l.display_name) LIKE '%.odp' OR LOWER(l.display_name) LIKE '%.sdocx' OR LOWER(l.display_name) LIKE '%.csv' OR LOWER(l.display_name) LIKE '%.xlsx'";
    /** Metadata-only incremental coverage of registered preview-bearing originals. */
    public BookSeedPage previewCandidatesAfter(long after,int limit){
        return previewCandidates(after,Long.MAX_VALUE,limit,false);
    }
    /** Bounded replay of historically traversed registered preview sources.
     * The repair worker checks existing metadata-keyed pixels without
     * reopening originals and queues only the unresolved location. */
    public BookSeedPage previewCandidatesThrough(long after,long ceiling,int limit){
        BookSeedPage page=previewCandidates(after,ceiling,limit,false);
        return page.more?page:new BookSeedPage(page.items,ceiling,false);
    }
    public BookSeedPage previewAdditionalCandidatesAfter(long after,long ceiling,int limit){
        return previewCandidates(after,ceiling,limit,true);
    }
    /** Target only newly covered trustworthy illustrated ZIP/CBZ locations
     * already behind the retained preview frontier, not unrelated media. */
    public BookSeedPage previewNewBookCandidatesThrough(long after,long ceiling,int limit){
        BookSeedPage page=previewCandidates(after,ceiling,limit,BOOK_PREVIEW_ADDED+" AND NOT ("+ORIGINAL_PREVIEW_FORMATS+")",true);
        return page.more?page:new BookSeedPage(page.items,ceiling,false);
    }
    /** A historical timed animation could have a generic ZIP MIME or an
     * interrupted ordinary-image preview. Revisit only that exact subset. */
    public BookSeedPage previewAnimationCandidatesThrough(long after,long ceiling,int limit){
        BookSeedPage page=previewCandidates(after,ceiling,limit,ANIMATION_PREVIEW_ADDED,true);
        return page.more?page:new BookSeedPage(page.items,ceiling,false);
    }
    public BookSeedPage previewLegacyGridCandidatesThrough(long after,long ceiling,int limit){
        BookSeedPage page=previewCandidates(after,ceiling,limit,LEGACY_GRID_PREVIEW_ADDED,true);
        return page.more?page:new BookSeedPage(page.items,ceiling,false);
    }
    public BookSeedPage legacyGridTextCandidatesAfter(long after,int limit){
        return previewCandidates(after,Long.MAX_VALUE,limit,LEGACY_GRID_PREVIEW_ADDED,false);
    }
    private BookSeedPage previewCandidates(long after,long maximum,int limit,boolean addedOnly){
        String predicate=addedOnly?"("+ADDED_PREVIEW_FORMATS+") AND NOT ("+ORIGINAL_PREVIEW_FORMATS+")":
            "("+ORIGINAL_PREVIEW_FORMATS+" OR "+ADDED_PREVIEW_FORMATS+")";
        return previewCandidates(after,maximum,limit,predicate,addedOnly);
    }
    private BookSeedPage previewCandidates(long after,long maximum,int limit,String predicate,boolean addedOnly){
        if(after<0||maximum<after||limit<1||limit>200)throw new IllegalArgumentException("Invalid preview seed cursor");
        ArrayList<Item> items=new ArrayList<>();
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            long ceiling=after;
            try(Cursor c=db.rawQuery("SELECT COALESCE(MAX(id),0) FROM locations",null)){
                if(c.moveToFirst())ceiling=Math.min(maximum,Math.max(after,c.getLong(0)));
            }
            long cursor=after;
            try(Cursor c=db.rawQuery("SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l JOIN originals o ON l.sha256=o.sha256 WHERE l.id>? AND l.id<=? AND "+predicate+" ORDER BY l.id LIMIT ?",
                new String[]{Long.toString(after),Long.toString(ceiling),Integer.toString(limit)})){
                while(c.moveToNext()){Item row=item(c);items.add(row);cursor=row.locationId;}
            }
            boolean more=items.size()==limit&&cursor<ceiling;
            return new BookSeedPage(items,more?cursor:addedOnly?maximum:ceiling,more);
        }finally{helper.close();}
    }
    /** Keyset scan of existing video custody for native Motion learning.
     * Metadata only; no provider acquisition, user-visible navigation, or
     * media mutation. Later location IDs are visible on the next slice. */
    public BookSeedPage videoMotionCandidatesAfter(long after,int limit){
        if(after<0||limit<1||limit>200)throw new IllegalArgumentException("Invalid Motion seed cursor");
        ArrayList<Item> items=new ArrayList<>();
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            long ceiling=after;
            try(Cursor c=db.rawQuery("SELECT COALESCE(MAX(id),0) FROM locations",null)){
                if(c.moveToFirst())ceiling=Math.max(after,c.getLong(0));
            }
            long cursor=after;
            try(Cursor c=db.rawQuery("SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.id>? AND l.id<=? AND o.mime LIKE 'video/%' ORDER BY l.id LIMIT ?",
                new String[]{Long.toString(after),Long.toString(ceiling),Integer.toString(limit)})){
                while(c.moveToNext()){Item row=item(c);items.add(row);cursor=row.locationId;}
            }
            boolean more=items.size()==limit&&cursor<ceiling;
            return new BookSeedPage(items,more?cursor:ceiling,more);
        }finally{helper.close();}
    }
    /** One independent, local incremental cursor for previously omitted
     * ZIP candidates. It never resets the ordinary book seed or reads a
     * cloud folder. The book index admits only a recognised book context. */
    public BookSeedPage zipBookCandidatesAfter(long after,int limit){
        if(after<0||limit<1||limit>200)throw new IllegalArgumentException("Invalid ZIP seed cursor");
        ArrayList<Item> items=new ArrayList<>();
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();
            long ceiling=after;
            try(Cursor c=db.rawQuery("SELECT COALESCE(MAX(id),0) FROM locations",null)){
                if(c.moveToFirst())ceiling=Math.max(after,c.getLong(0));
            }
            long cursor=after;
            try(Cursor c=db.rawQuery("SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "+
                "FROM locations l JOIN originals o ON l.sha256=o.sha256 "+
                "WHERE l.id>? AND l.id<=? AND (o.mime IN ('application/zip','application/x-zip-compressed') "+
                "OR (o.mime='application/octet-stream' AND lower(l.display_name) LIKE '%.zip')) ORDER BY l.id LIMIT ?",
                new String[]{Long.toString(after),Long.toString(ceiling),Integer.toString(limit)})){
                while(c.moveToNext()){Item row=item(c);items.add(row);cursor=row.locationId;}
            }
            boolean more=items.size()==limit&&cursor<ceiling;
            return new BookSeedPage(items,more?cursor:ceiling,more);
        }finally{helper.close();}
    }
    public Item find(String sha){
        if(sha==null||!sha.matches("[0-9a-f]{64}"))return null;
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l JOIN originals o ON l.sha256=o.sha256 WHERE l.sha256=? LIMIT 1",
            new String[]{sha})){
            return c.moveToFirst()?item(c):null;
        }finally{helper.close();}
    }

    /** E06 automatic study discovery walks only registered structured
     * documents, by primary-key continuation rather than reindexing media.
     * Metadata alone never grants training authority. */
    public List<Item> voiceStudyDocuments(String account,long after,int limit){
        if(account==null||after<0||limit<1||limit>64)throw new IllegalArgumentException("Invalid Voice study page");
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l JOIN originals o ON l.sha256=o.sha256 WHERE l.id>? AND o.byte_length<=4194304 AND (lower(o.mime) IN ('application/json','text/json') OR lower(l.display_name) LIKE '%.json') AND (l.source_kind<>'cloud-verified' OR l.account_key=?) ORDER BY l.id LIMIT ?",
            new String[]{Long.toString(after),account,Integer.toString(limit)})){
            List<Item> result=new ArrayList<>();while(c.moveToNext())result.add(item(c));return result;
        }finally{helper.close();}
    }
    /** Resolve an exact enrolled recording hash, never a similar title,
     * another cloud account, or an unverified catalogue-only object. */
    public List<Item> voiceStudySources(String sha,String account){
        if(sha==null||!sha.matches("[0-9a-f]{64}")||account==null)throw new IllegalArgumentException("Invalid Voice source pin");
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l JOIN originals o ON l.sha256=o.sha256 WHERE l.sha256=? AND (l.source_kind<>'cloud-verified' OR l.account_key=?) ORDER BY CASE WHEN l.source_kind='cloud-verified' THEN 1 ELSE 0 END,l.id",
            new String[]{sha,account})){
            List<Item> result=new ArrayList<>();while(c.moveToNext())result.add(item(c));return result;
        }finally{helper.close();}
    }

    /** A catalogue row is a location, not merely a content hash. */
    public Item findLocation(long id,String sha){
        if(id<=0||sha==null||!sha.matches("[0-9a-f]{64}"))return null;
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.id=? AND l.sha256=?",
            new String[]{Long.toString(id),sha})){
            return c.moveToFirst()?item(c):null;
        }finally{helper.close();}
    }

    /** Resolve the exact registered TeraBox object, including its original
     * account and origin key. Never substitute another equal-hash location. */
    public RemoteLocation exactVerifiedCloudLocation(Item item){
        if(item==null||!"cloud-verified".equals(item.sourceKind))return null;
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT r.account,r.fs_id,r.path,r.bytes,r.remote_md5,r.sha256,r.pinned,r.verified_at,l.origin_key "+
            "FROM locations l JOIN remote_locations r ON r.account=l.account_key AND r.sha256=l.sha256 "+
            "JOIN remote_content_proofs p ON p.account=r.account AND p.fs_id=r.fs_id AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5 "+
            "WHERE l.id=? AND l.sha256=? AND l.account_key=? AND l.source_kind='cloud-verified' AND r.bytes=?",
            new String[]{Long.toString(item.locationId),item.sha256,item.accountKey,Long.toString(item.length)})){
            while(c.moveToNext()){
                RemoteLocation remote=new RemoteLocation(c);
                if(NexusOriginalStore.sourceKey("terabox:"+remote.account+":"+remote.fsId).equals(c.getString(8)))
                    return remote;
            }
            return null;
        }finally{helper.close();}
    }

    public Item findSourceFileScoped(String sourceKind,String displayName,String account){
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.source_kind=? AND l.display_name=? AND l.account_key=? ORDER BY l.id DESC LIMIT 1",
            new String[]{sourceKind,displayName,account})){
            return c.moveToFirst()?item(c):null;
        }finally{helper.close();}
    }
    public Item findSourceFile(String sourceKind,String displayName){
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "+
            "FROM locations l JOIN originals o ON o.sha256=l.sha256 "+
            "WHERE l.source_kind=? AND l.display_name=? ORDER BY l.id DESC LIMIT 1",
            new String[]{sourceKind,displayName})){
            return c.moveToFirst()?item(c):null;
        }finally{helper.close();}
    }
    static String canonicalComicMime(String name,String mime){
        String lower=name==null?"":name.toLowerCase(Locale.ROOT);
        if(lower.endsWith(".cbr")&&Set.of("application/octet-stream","application/x-rar-compressed","application/vnd.rar","application/x-cbr").contains(mime))
            return "application/vnd.comicbook-rar";
        if(lower.endsWith(".cbz")&&Set.of("application/octet-stream","application/zip","application/x-cbz","application/x-zip-compressed").contains(mime))
            return "application/vnd.comicbook+zip";
        if(lower.endsWith(".zip")&&Set.of("application/octet-stream","application/x-zip-compressed").contains(mime))
            return "application/zip";
        return mime;
    }
    private static Item item(Cursor c){return item(c,0L,false);}
    private static Item item(Cursor c,long membershipAddedAt,boolean bound){
        return new Item(c.getLong(0),c.getString(1),c.getString(2),canonicalComicMime(c.getString(2),c.getString(3)),
                c.getString(4),c.getString(5),c.getLong(6),membershipAddedAt,bound);
    }
    private static void requireRatingIdentity(String sha){
        if(sha==null||!sha.matches("[0-9a-f]{64}"))throw new IllegalArgumentException("Verified content identity required");
    }
    /** Bounded exact policy work page. The score itself must always be
     * resolved against current authority, not inferred from this locator. */
    public static final class CloudRatingPolicyDirty{
        public final long sequence,fsId,bytes,modified,retryAfter;
        public final String account,md5;
        CloudRatingPolicyDirty(Cursor c){
            sequence=c.getLong(0);account=c.getString(1);fsId=c.getLong(2);bytes=c.getLong(3);
            modified=c.getLong(4);md5=c.getString(5);retryAfter=c.getLong(6);
        }
    }
    public List<CloudRatingPolicyDirty> dueCloudRatingPolicyDirty(long now,int limit){
        if(now<0||limit<=0)throw new IllegalArgumentException("Invalid rating policy work page");
        Database helper=new Database(app);List<CloudRatingPolicyDirty> rows=new ArrayList<>();
        try(Cursor c=helper.getReadableDatabase().rawQuery("SELECT sequence,account,fs_id,bytes,modified,md5,retry_after "+
            "FROM cloud_rating_policy_dirty WHERE retry_after<=? ORDER BY retry_after,sequence LIMIT ?",new String[]{Long.toString(now),Integer.toString(limit)})){
            while(c.moveToNext())rows.add(new CloudRatingPolicyDirty(c));return rows;
        }finally{helper.close();}
    }
    /** Only this captured work sequence can be acknowledged or deferred. */
    public boolean ackCloudRatingPolicyDirty(long sequence){
        if(sequence<=0)throw new IllegalArgumentException("Invalid rating policy event");
        Database helper=new Database(app);
        try{return helper.getWritableDatabase().delete("cloud_rating_policy_dirty","sequence=?",new String[]{Long.toString(sequence)})==1;}
        finally{helper.close();}
    }
    public boolean deferCloudRatingPolicyDirty(long sequence,long retryAfter){
        if(sequence<=0||retryAfter<0)throw new IllegalArgumentException("Invalid rating policy retry");
        Database helper=new Database(app);
        try{
            ContentValues values=new ContentValues();values.put("retry_after",retryAfter);
            return helper.getWritableDatabase().update("cloud_rating_policy_dirty",values,"sequence=?",new String[]{Long.toString(sequence)})==1;
        }finally{helper.close();}
    }
    public Long nextCloudRatingPolicyDirtyAt(){
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery("SELECT MIN(retry_after) FROM cloud_rating_policy_dirty",null)){
            return c.moveToFirst()&&!c.isNull(0)?c.getLong(0):null;
        }finally{helper.close();}
    }

    public static final class ShaRatingPolicyDirty{
        public final long sequence;
        public final String sha;
        ShaRatingPolicyDirty(Cursor c){sequence=c.getLong(0);sha=c.getString(1);}
    }
    public List<ShaRatingPolicyDirty> dueShaRatingPolicyDirty(long now,int limit){
        if(now<0||limit<=0)throw new IllegalArgumentException("Invalid SHA rating policy page");
        Database helper=new Database(app);List<ShaRatingPolicyDirty> rows=new ArrayList<>();
        try(Cursor c=helper.getReadableDatabase().rawQuery("SELECT sequence,sha FROM sha_rating_policy_dirty WHERE retry_after<=? ORDER BY retry_after,sequence LIMIT ?",new String[]{Long.toString(now),Integer.toString(limit)})){
            while(c.moveToNext())rows.add(new ShaRatingPolicyDirty(c));return rows;
        }finally{helper.close();}
    }
    public boolean ackShaRatingPolicyDirty(long sequence){
        if(sequence<=0)throw new IllegalArgumentException("Invalid SHA rating policy sequence");
        Database helper=new Database(app);
        try{return helper.getWritableDatabase().delete("sha_rating_policy_dirty","sequence=?",new String[]{Long.toString(sequence)})==1;}
        finally{helper.close();}
    }
    public boolean deferShaRatingPolicyDirty(long sequence,long retryAfter){
        if(sequence<=0||retryAfter<0)throw new IllegalArgumentException("Invalid SHA rating policy retry");
        Database helper=new Database(app);
        try{
            ContentValues values=new ContentValues();values.put("retry_after",retryAfter);
            return helper.getWritableDatabase().update("sha_rating_policy_dirty",values,"sequence=?",new String[]{Long.toString(sequence)})==1;
        }finally{helper.close();}
    }

    /** A personal rating belongs to the exact observed cloud revision even
     * before its bytes have been acquired. It is not a content-digest proof. */
    Integer cloudObjectRating(String account,long fsId,long bytes,long modified,String md5){
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT score FROM cloud_object_ratings WHERE account=? AND fs_id=? AND bytes=? AND modified=? AND md5=?",
            new String[]{account,Long.toString(fsId),Long.toString(bytes),Long.toString(modified),md5})){
            return c.moveToFirst()?c.getInt(0):null;
        }finally{helper.close();}
    }
    /** Read the latest signed explicit decision from the exact selected
     * cloud revision and/or verified byte identity, without altering either. */
    List<RatingDecision> selectedRatingDecisions(String sha,String account,long fsId,long bytes,long modified,String md5){
        return selectedRatingDecisions(sha,account,fsId,bytes,modified,md5,false);
    }
    /** Same-edition inherited display value is not a new owner observation
     * and cannot independently authorize the ordinary low-rating policy. */
    List<RatingDecision> galleryRatingDecisions(String sha,String account,long fsId,long bytes,long modified,String md5){
        return selectedRatingDecisions(sha,account,fsId,bytes,modified,md5,true);
    }
    private List<RatingDecision> selectedRatingDecisions(String sha,String account,long fsId,long bytes,long modified,String md5,boolean galleryDisplay){
        if(sha!=null)requireRatingIdentity(sha);
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getReadableDatabase();if(!signedRatings(db))return Collections.emptyList();
            List<RatingDecision> result=new ArrayList<>();
            if(sha!=null){
                RatingDecision file=readRating(db,"SELECT f.score,f.updated_at FROM file_ratings f WHERE f.sha256=? AND NOT EXISTS(SELECT 1 FROM preference_nonmedia_ratings n WHERE n.sha256=f.sha256) "+(galleryDisplay?"":" AND NOT EXISTS(SELECT 1 FROM content_relations r WHERE r.output_sha=f.sha256 AND r.kind IN ('book_append_supersedes','media_edition_supersedes'))"),sha);
                RatingDecision clock=readRating(db,"SELECT score,observed_at FROM preference_rating_clock WHERE sha256=?",sha);
                if(file!=null)result.add(file);if(clock!=null)result.add(clock);
            }
            if(account!=null){
                RatingDecision remote=readRating(db,"SELECT score,updated_at FROM cloud_object_ratings WHERE account=? AND fs_id=? AND bytes=? AND modified=? AND md5=?",
                    account,Long.toString(fsId),Long.toString(bytes),Long.toString(modified),md5);
                if(remote!=null)result.add(remote);
            }
            return result;
        }finally{helper.close();}
    }
    /** A provider-selected revision's opaque local identity is not a
     * verified content digest. Use it only until ordinary original proof
     * binds the same revision to a SHA; do not fetch bytes for rating. */
    static String cloudPreferenceKey(String account,long fsId,long bytes,long modified,String md5){
        return NexusOriginalStore.sourceKey("preference-cloud-revision-v1\n"+account+"\n"+fsId+"\n"+bytes+"\n"+modified+"\n"+md5);
    }
    void setCloudObjectRating(String account,long fsId,long bytes,long modified,String md5,int score){
        if(account==null||account.isEmpty()||fsId<=0||bytes<=0||modified<=0||md5==null||
            (!md5.isEmpty()&&!md5.matches("[0-9a-f]{32}"))||!PersonalRating.isInput(score))
            throw new IllegalArgumentException("Invalid selected cloud rating");
        Database helper=new Database(app);SQLiteDatabase db=helper.getWritableDatabase();
        db.beginTransactionNonExclusive();
        try{
            long stamp=System.currentTimeMillis();
            ContentValues row=new ContentValues();
            row.put("account",account);row.put("fs_id",fsId);row.put("bytes",bytes);
            row.put("modified",modified);row.put("md5",md5);row.put("score",score);
            row.put("updated_at",stamp);
            if(db.insertWithOnConflict("cloud_object_ratings",null,row,SQLiteDatabase.CONFLICT_REPLACE)<0)
                throw new IllegalStateException("File rating was not stored");
            db.execSQL("INSERT OR IGNORE INTO preference_cloud_owner_events(source_key,score,observed_at) VALUES(?,?,?)",
                new Object[]{cloudPreferenceKey(account,fsId,bytes,modified,md5),score,stamp});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();helper.close();}
        NexusPreferenceEvidence.nudge(app);
        NexusAutomaticRatingDeletion.nudge(app);
    }
    /** Only an independently verified digest can join this metadata to the
     * existing content rating. Preserve a newer rating of an identical copy. */
    void resolveCloudObjectRating(String account,long fsId,long bytes,long modified,String md5,String sha){
        requireRatingIdentity(sha);
        Database helper=new Database(app);
        SQLiteDatabase db=helper.getWritableDatabase();
        db.beginTransaction();
        try{
            String[] args={account,Long.toString(fsId),Long.toString(bytes),Long.toString(modified),md5};
            try(Cursor c=db.rawQuery("SELECT score,updated_at FROM cloud_object_ratings WHERE account=? AND fs_id=? AND bytes=? AND modified=? AND md5=?",args)){
                if(c.moveToFirst()){
                    int score=c.getInt(0);long stamp=c.getLong(1);
                    String key=cloudPreferenceKey(account,fsId,bytes,modified,md5);
                    String bound=null;
                    try(Cursor binding=db.rawQuery("SELECT sha FROM preference_cloud_resolutions WHERE source_key=?",new String[]{key})){if(binding.moveToFirst())bound=binding.getString(0);}
                    if(bound!=null&&!bound.equals(sha))throw new IllegalStateException("Selected rating revision has conflicting content proof");
                    db.execSQL("INSERT OR IGNORE INTO preference_cloud_resolutions(source_key,sha) VALUES(?,?)",new Object[]{key,sha});
                    db.execSQL("INSERT OR IGNORE INTO preference_cloud_owner_events(source_key,score,observed_at) VALUES(?,?,?)",
                        new Object[]{key,score,stamp});
                    RatingDecision file=readRating(db,"SELECT score,updated_at FROM file_ratings WHERE sha256=?",sha);
                    RatingDecision clock=readRating(db,"SELECT score,observed_at FROM preference_rating_clock WHERE sha256=?",sha);
                    boolean newer=(file!=null&&file.observedAt>stamp)||(clock!=null&&clock.observedAt>stamp);
                    boolean conflicting=(file!=null&&file.observedAt==stamp&&file.score!=score)||(clock!=null&&clock.observedAt==stamp&&clock.score!=score);
                    boolean current=!newer&&!conflicting;
                    if(current&&score==PersonalRating.UNRATED)db.delete("file_ratings","sha256=? AND updated_at<=?",new String[]{sha,Long.toString(stamp)});
                    else if(current){
                        db.execSQL("INSERT OR IGNORE INTO file_ratings(sha256,score,updated_at) VALUES(?,?,?)",new Object[]{sha,score,stamp});
                        db.execSQL("UPDATE file_ratings SET score=?,updated_at=? WHERE sha256=? AND updated_at<=?",new Object[]{score,stamp,sha,stamp});
                    }
                    if(current)db.execSQL("INSERT OR REPLACE INTO preference_rating_clock(sha256,score,observed_at) VALUES(?,?,?)",new Object[]{sha,score,stamp});
                    // Preserve genuinely simultaneous contradictory decisions until
                    // a later explicit choice. Older evidence remains journaled,
                    // not allowed to resurrect a previously cleared rating.
                    if(!conflicting||newer)db.delete("cloud_object_ratings","account=? AND fs_id=? AND bytes=? AND modified=? AND md5=? AND updated_at=?",
                        new String[]{args[0],args[1],args[2],args[3],args[4],Long.toString(stamp)});
                }
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();helper.close();}
        NexusPreferenceEvidence.nudge(app);
    }
    public int fileRating(String sha){
        requireRatingIdentity(sha);
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT score FROM file_ratings WHERE sha256=?",new String[]{sha})){
            return c.moveToFirst()?c.getInt(0):PersonalRating.UNRATED;
        }finally{helper.close();}
    }
    public Long fileRatingObservedAt(String sha,int score){
        requireRatingIdentity(sha);
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery("SELECT updated_at FROM file_ratings WHERE sha256=? AND score=?",
            new String[]{sha,Integer.toString(score)})){return c.moveToFirst()?c.getLong(0):null;}finally{helper.close();}
    }
    public boolean clearFileRatingIf(String sha,int expected,long observedAt){
        requireRatingIdentity(sha);
        if(!PersonalRating.isScore(expected)||observedAt<0)return false;
        Database helper=new Database(app);
        try{
            // Equal score is not equal judgement: a later owner's same-score
            // response must not be removed by an earlier Core adoption.
            return helper.getWritableDatabase().delete("file_ratings","sha256=? AND score=? AND updated_at=?",
                new String[]{sha,Integer.toString(expected),Long.toString(observedAt)})==1;
        }finally{helper.close();}
    }
    /** Only explicit owner writes and independently resolved exact cloud
     * owner ratings use this journal. Publication inheritance and technical
     * metadata updates intentionally do not. */
    private static void enqueuePreferenceRating(SQLiteDatabase db,String sha,int score,long stamp){
        db.execSQL("INSERT OR IGNORE INTO preference_owner_events(sha256,score,observed_at) VALUES(?,?,?)",
            new Object[]{sha,score,stamp});
    }
    public void setFileRating(String sha,int score){setFileRating(sha,score,true,null);}
    public void setKnowledgeRating(String sha,int score){setFileRating(sha,score,false,null);}
    /** Exact selected local content hash + actually reported source MIME,
     * not a title or a media-classification vote. */
    void setObservedFileRating(String sha,int score,String mime){setFileRating(sha,score,true,mime);}
    private void setFileRating(String sha,int score,boolean mediaPreference,String observedMime){
        requireRatingIdentity(sha);
        if(!PersonalRating.isInput(score))throw new IllegalArgumentException("Invalid manual rating");
        Database helper=new Database(app);
        SQLiteDatabase db=helper.getWritableDatabase();
        db.beginTransactionNonExclusive();
        try{
            long stamp=System.currentTimeMillis();
            if(score==PersonalRating.UNRATED)db.delete("file_ratings","sha256=?",new String[]{sha});
            else{
                ContentValues row=new ContentValues();
                row.put("sha256",sha);row.put("score",score);row.put("updated_at",stamp);
                if(db.insertWithOnConflict("file_ratings",null,row,SQLiteDatabase.CONFLICT_REPLACE)<0)
                    throw new IllegalStateException("File rating was not stored");
            }
            if(mediaPreference){
                db.execSQL("INSERT OR REPLACE INTO preference_rating_clock(sha256,score,observed_at) VALUES(?,?,?)",new Object[]{sha,score,stamp});
                db.delete("preference_nonmedia_ratings","sha256=?",new String[]{sha});
                if(observedMime!=null){
                    String type=observedMime.trim().toLowerCase(Locale.ROOT);
                    if(type.matches("[a-z0-9][a-z0-9.+-]*/[a-z0-9][a-z0-9.+-]*"))
                        db.execSQL("INSERT OR IGNORE INTO preference_rating_source_mime(sha,mime) VALUES(?,?)",new Object[]{sha,type});
                }
                enqueuePreferenceRating(db,sha,score,stamp);
            }else db.execSQL("INSERT OR IGNORE INTO preference_nonmedia_ratings(sha256) VALUES(?)",new Object[]{sha});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();helper.close();}
        if(mediaPreference){
            NexusPreferenceEvidence.nudge(app);
            try{NexusAutomaticRatingDeletion.enqueue(app,sha);}
            catch(RuntimeException failure){android.util.Log.w("NexusRegistry","Exact rating removal scheduling retained for recovery",failure);}
        }
    }
    public File original(Item item) throws IOException{
        if(item==null||!item.sha256.matches("[0-9a-f]{64}"))
            throw new IOException("Invalid library identity");
        File file=new File(new File(privateRoot,"originals"),item.sha256);
        if(!java.nio.file.Files.isRegularFile(file.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)||file.length()!=item.length)
            throw new IOException("Verified original unavailable or modified");
        return file;
    }
    public boolean verifyOriginal(Item item)throws IOException{
        if(item==null||!item.sha256.matches("[0-9a-f]{64}"))throw new IOException("Invalid original identity");
        return NexusOriginalStore.matches(new File(new File(privateRoot,"originals"),item.sha256),item.length,item.sha256);
    }
    /** With no explicit location, allow repair only for one registered row.
     * A same-hash location or account is not proof of the selected copy. */
    Item uniqueRecoveryLocation(String sha)throws IOException{
        if(sha==null||!sha.matches("[0-9a-f]{64}"))throw new IOException("Unknown recorded original");
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "+
            "FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.sha256=? LIMIT 2",new String[]{sha})){
            if(!c.moveToFirst())throw new IOException("Unknown recorded original");
            Item item=item(c);
            if(c.moveToNext())throw new IOException("Open the exact Library location before recovering this file");
            return item;
        }finally{helper.close();}
    }
    private void requireLocalRecoveryRow(SQLiteDatabase db,Item selected)throws IOException{
        if(selected==null||selected.locationId<=0)throw new IOException("Open the exact Library location");
        try(Cursor c=db.rawQuery(
            "SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length "+
            "FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.id=? AND l.sha256=? "+
            "AND l.source_kind<>'cloud-verified' "+
            "AND NOT EXISTS(SELECT 1 FROM publication_staging s WHERE s.sha256=o.sha256) "+
            "AND NOT EXISTS(SELECT 1 FROM local_evictions e WHERE e.sha256=o.sha256)",
            new String[]{Long.toString(selected.locationId),selected.sha256})){
            if(!c.moveToFirst()||!sameDeviceChoice(selected,item(c)))
                throw new IOException("This exact local record changed or is no longer available for local repair. Reopen its Library location.");
        }
    }
    void requireLocalRecoveryRow(Item selected)throws IOException{
        Database helper=new Database(app);
        try{requireLocalRecoveryRow(helper.getReadableDatabase(),selected);}finally{helper.close();}
    }
    boolean verifySelectedLocalOriginal(Item selected)throws IOException{
        requireLocalRecoveryRow(selected);
        boolean valid=verifyOriginal(selected);
        requireLocalRecoveryRow(selected);
        return valid;
    }
    NexusOriginalStore.Recovery recoverSelectedLocalOriginal(Item selected,InputStream replacement,
                         java.util.function.BooleanSupplier active)throws IOException{
        requireLocalRecoveryRow(selected);
        if(Thread.currentThread().isInterrupted()||!active.getAsBoolean())
            throw new java.io.InterruptedIOException("Recovery permission changed; original retained");
        NexusOriginalStore.Recovery restored=NexusOriginalStore.recoverExact(replacement,privateRoot,selected.length,selected.sha256,commit->{
            Database helper=new Database(app);
            try{
                SQLiteDatabase db=helper.getWritableDatabase();
                // Lock order matches verified eviction: registry transaction
                // before the per-original file lock. No provider IO here.
                db.beginTransaction();
                try{
                    requireLocalRecoveryRow(db,selected);
                    NexusOriginalStore.Recovery result=commit.run(active);
                    notePreferenceOriginalAvailable(db,selected.sha256);
                    db.setTransactionSuccessful();
                    return result;
                }finally{db.endTransaction();}
            }finally{helper.close();}
        });
        if(preferenceLocalMedia(selected.mime))NexusPreferenceEvidence.nudge(app);
        return restored;
    }
    /** Availability wake for an exact, already verified original. SQL
     * resolves the currently registered MIME and publication state; a
     * temporary upload hold is not a permanent Library study source. */
    private static boolean preferenceLocalMedia(String mime){
        return mime!=null&&(mime.startsWith("audio/")||mime.startsWith("video/")||"model/gltf-binary".equals(mime));
    }
    private static void notePreferenceOriginalAvailable(SQLiteDatabase db,String sha){
        db.execSQL("INSERT OR REPLACE INTO preference_original_available(sha) SELECT o.sha256 FROM originals o "+
            "WHERE o.sha256=? AND (o.mime LIKE 'audio/%' OR o.mime LIKE 'video/%' OR o.mime='model/gltf-binary') "+
            "AND NOT EXISTS(SELECT 1 FROM publication_staging s WHERE s.sha256=o.sha256)",new Object[]{sha});
    }
    boolean preferenceLocalOriginalAvailable(Item item){
        if(!localPresent(item))return false;
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery("SELECT 1 FROM originals o JOIN locations l ON l.sha256=o.sha256 "+
            "WHERE o.sha256=? AND o.byte_length=? AND o.mime=? AND l.id=? "+
            "AND NOT EXISTS(SELECT 1 FROM publication_staging s WHERE s.sha256=o.sha256) "+
            "AND NOT EXISTS(SELECT 1 FROM local_evictions e WHERE e.sha256=o.sha256)",
            new String[]{item.sha256,Long.toString(item.length),item.mime,Long.toString(item.locationId)})){
            return c.moveToFirst();
        }finally{helper.close();}
    }
    public NexusOriginalStore.Recovery recoverOriginal(Item item,InputStream replacement)throws IOException{
        if(item==null)throw new IOException("Unknown verified original");
        Item recorded=find(item.sha256);
        if(recorded==null||recorded.length!=item.length)throw new IOException("Original identity no longer recorded");
        NexusOriginalStore.Recovery result=NexusOriginalStore.recoverExact(replacement,privateRoot,recorded.length,recorded.sha256);
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            db.beginTransaction();
            try{
                if(localPresent(recorded)){
                    db.delete("local_evictions","sha256=?",new String[]{recorded.sha256});
                    notePreferenceOriginalAvailable(db,recorded.sha256);
                }
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }finally{helper.close();}
        if(preferenceLocalMedia(recorded.mime)&&localPresent(recorded))NexusPreferenceEvidence.nudge(app);
        return result;
    }
    public record OrganizationReview(String account,String path,long fsId,long bytes,String reason,String proposedFolder,long updatedAt) {}
    /** Exact account/path exceptions; repeated scans never inflate the queue.
     * A dismissal applies only to the same identity and reason. */
    public void noteOrganizationReview(String account,String path,long fsId,long bytes,String reason,String proposedFolder){
        if(account==null||account.isBlank()||path==null||!path.startsWith("/")||
            fsId<=0||bytes<0||reason==null||reason.isBlank())return;
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            db.beginTransaction();
            try{
                ContentValues row=new ContentValues();
                row.put("account",account);row.put("path",path);row.put("fs_id",fsId);row.put("bytes",bytes);
                row.put("reason",reason);row.put("proposed_folder",proposedFolder==null?"":proposedFolder);
                row.put("updated_at",System.currentTimeMillis());row.put("state","pending");
                boolean same=false;
                try(Cursor c=db.rawQuery("SELECT fs_id,bytes,reason,proposed_folder FROM organization_review WHERE account=? AND path=?",new String[]{account,path})){
                    same=c.moveToFirst()&&c.getLong(0)==fsId&&c.getLong(1)==bytes&&reason.equals(c.getString(2))&&row.getAsString("proposed_folder").equals(c.getString(3));
                }
                if(!same)db.insertWithOnConflict("organization_review",null,row,SQLiteDatabase.CONFLICT_REPLACE);
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }
    /** Duplicate evidence does not displace a different active or dismissed
     * organization case. A dismissal is retained for the exact same pair. */
    boolean noteVerifiedDuplicateReview(String account,String path,long fsId,long bytes,String md5,String sha,
            String peerPath,long peerId,String peerMd5,String reason,java.util.function.BooleanSupplier current){
        if(reason==null||!reason.startsWith("Verified exact duplicate:"))throw new IllegalArgumentException("Invalid duplicate evidence");
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();db.beginTransaction();
            try{
                if(fsId==peerId||path.equals(peerPath)||!current.getAsBoolean()||
                    !verifiedLocation(db,account,fsId,path,bytes,md5,sha,false)||
                    !verifiedLocation(db,account,peerId,peerPath,bytes,peerMd5,sha,false))return false;
                try(Cursor c=db.rawQuery("SELECT fs_id,bytes,reason,state,proposed_folder FROM organization_review WHERE account=? AND path=?",new String[]{account,path})){
                    if(c.moveToFirst()){
                        String previous=c.getString(2);
                        // Only an earlier derived suggestion that was
                        // positively superseded may reopen for a new exact
                        // verified pair. An actual dismissal never reopens.
                        if("superseded".equals(c.getString(3))&&"".equals(c.getString(4))&&previous!=null&&previous.startsWith("Verified exact duplicate:")){
                            ContentValues renewed=new ContentValues();renewed.put("fs_id",fsId);renewed.put("bytes",bytes);
                            renewed.put("reason",reason);renewed.put("state","pending");renewed.put("updated_at",System.currentTimeMillis());
                            int changed=db.update("organization_review",renewed,"account=? AND path=? AND state='superseded' AND proposed_folder='' AND reason=?",
                                new String[]{account,path,previous});
                            db.setTransactionSuccessful();return changed==1;
                        }
                        boolean same=c.getLong(0)==fsId&&c.getLong(1)==bytes&&reason.equals(previous);
                        db.setTransactionSuccessful();return same;
                    }
                }
                ContentValues row=new ContentValues();
                row.put("account",account);row.put("path",path);row.put("fs_id",fsId);row.put("bytes",bytes);
                row.put("reason",reason);row.put("proposed_folder","");row.put("updated_at",System.currentTimeMillis());row.put("state","pending");
                boolean stored=db.insertOrThrow("organization_review",null,row)>0;
                db.setTransactionSuccessful();return stored;
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }
    /** Only a still-pending derived duplicate suggestion can be refreshed.
     * No other organization case, confirmed user dismissal, or physical
     * original is affected by this read-only exact reason lookup. */
    String pendingExactDuplicateReason(String account,String path,long fsId,long bytes){
        Database helper=new Database(app);
        try(Cursor row=helper.getReadableDatabase().rawQuery(
            "SELECT reason FROM organization_review WHERE account=? AND path=? AND fs_id=? AND bytes=? AND state='pending' AND proposed_folder=''",
            new String[]{account,path,Long.toString(fsId),Long.toString(bytes)})){
            if(!row.moveToFirst())return null;
            String reason=row.getString(0);
            return reason!=null&&reason.startsWith("Verified exact duplicate:")?reason:null;
        }finally{helper.close();}
    }

    /** Refresh the exact previously retained pending suggestion only after
     * the caller has reauthenticated its old typed pair and observed
     * positive catalogue supersession of its former survivor. Recheck the
     * new independent full-content pair in this same transaction. */
    boolean refreshVerifiedDuplicateReview(String account,String path,long fsId,long bytes,String md5,String sha,
            String peerPath,long peerId,String peerMd5,String formerReason,String replacementReason,
            java.util.function.BooleanSupplier current){
        if(formerReason==null||replacementReason==null||!formerReason.startsWith("Verified exact duplicate:")||
            !replacementReason.startsWith("Verified exact duplicate:")||formerReason.equals(replacementReason))
            throw new IllegalArgumentException("Invalid exact duplicate refresh");
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();db.beginTransaction();
            try{
                if(fsId==peerId||path.equals(peerPath)||!current.getAsBoolean()||
                    !verifiedLocation(db,account,fsId,path,bytes,md5,sha,false)||
                    !verifiedLocation(db,account,peerId,peerPath,bytes,peerMd5,sha,false))return false;
                ContentValues values=new ContentValues();values.put("reason",replacementReason);
                values.put("updated_at",System.currentTimeMillis());
                int changed=db.update("organization_review",values,
                    "account=? AND path=? AND fs_id=? AND bytes=? AND state='pending' AND proposed_folder='' AND reason=?",
                    new String[]{account,path,Long.toString(fsId),Long.toString(bytes),formerReason});
                db.setTransactionSuccessful();return changed==1;
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }

    /** Supersede a stale derived duplicate suggestion, not a user
     * dismissal, original, rating, or other pending organization case.
     * The caller reauthenticates the typed former pair and positively
     * established exact catalogue supersession immediately before commit. */
    boolean supersedePendingExactDuplicateReview(String account,String path,long fsId,long bytes,String reason,
            java.util.function.BooleanSupplier current){
        if(reason==null||!reason.startsWith("Verified exact duplicate:"))throw new IllegalArgumentException("Invalid duplicate review");
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();db.beginTransaction();
            try{
                if(!current.getAsBoolean())return false;
                ContentValues row=new ContentValues();row.put("state","superseded");row.put("updated_at",System.currentTimeMillis());
                int changed=db.update("organization_review",row,
                    "account=? AND path=? AND fs_id=? AND bytes=? AND reason=? AND proposed_folder='' AND state='pending'",
                    new String[]{account,path,Long.toString(fsId),Long.toString(bytes),reason});
                db.setTransactionSuccessful();return changed==1;
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }

    /** New agenda does not override duplicate, rating, or independent
     * recognition decisions held in the existing Review ledger. */
    public void noteAgendaOrganizationReview(String account,String path,long fsId,long bytes,String reason,String destination,String previousReason){
        if(reason==null||reason.isBlank()||fsId<=0||bytes<0)return;
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();db.beginTransaction();
            try{
                boolean write=true;
                try(Cursor c=db.rawQuery("SELECT fs_id,bytes,reason,proposed_folder FROM organization_review WHERE account=? AND path=?",new String[]{account,path})){
                    if(c.moveToFirst()&&c.getLong(0)==fsId&&c.getLong(1)==bytes){
                        String old=c.getString(2);
                        if(old.equals(reason)&&java.util.Objects.equals(c.getString(3),destination))write=false;
                        else if(!old.equals(previousReason)&&!isTechnicalOrganizationReason(old))write=false;
                    }
                }
                if(write){
                    ContentValues row=new ContentValues();
                    row.put("account",account);row.put("path",path);row.put("fs_id",fsId);row.put("bytes",bytes);
                    row.put("reason",reason);row.put("proposed_folder",destination==null?"":destination);
                    row.put("updated_at",System.currentTimeMillis());row.put("state","pending");
                    db.insertWithOnConflict("organization_review",null,row,SQLiteDatabase.CONFLICT_REPLACE);
                }
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }finally{helper.close();}
    }
    public void resolveOrganizationReviewReason(String account,String path,long fsId,String reason){
        Database helper=new Database(app);
        try{helper.getWritableDatabase().delete("organization_review","account=? AND path=? AND fs_id=? AND reason=?",
            new String[]{account,path,Long.toString(fsId),reason});}finally{helper.close();}
    }
    private static boolean isTechnicalOrganizationReason(String reason){
        return reason.startsWith("Organization incomplete:")||java.util.Set.of(
            "Listed source changed before organization","Previous move needs reconciliation","Original checksum unavailable",
            "Exact source revision unavailable","Existing destination unavailable","Native container evidence unavailable; original preserved",
            "Exact source changed before organization","Move authorization changed before dispatch","Move outcome requires reconciliation",
            "No established destination","Source folder changed · verify it in Manage sources").contains(reason);
    }
    private static final String VISIBLE_ORGANIZATION_REVIEW="state='pending' AND reason NOT LIKE 'Organization incomplete:%' AND reason NOT IN ('Listed source changed before organization','Previous move needs reconciliation','Original checksum unavailable','Exact source revision unavailable','Existing destination unavailable','Native container evidence unavailable; original preserved','Exact source changed before organization','Move authorization changed before dispatch','Move outcome requires reconciliation','No established destination','Source folder changed · verify it in Manage sources')";
    private static String organizationCategory(String category){
        return switch(category){
            case "all" -> "1";
            case "duplicates" -> "reason LIKE 'Verified exact duplicate:%'";
            case "identification" -> "reason IN ('Cosplayer identity is unresolved','Cosplay character is unresolved','Model subject or transformation identity is unresolved','Actual series and episode number are unresolved','Current acquisition sources disagree about the participant identities','Several incompatible acquired identities refer to this original')";
            case "other" -> "reason NOT LIKE 'Verified exact duplicate:%' AND NOT ("+organizationCategory("identification")+")";
            default -> throw new IllegalArgumentException("Invalid organization review category");
        };
    }
    public long organizationReviewCount(Set<String> accounts,String category){
        if(accounts.isEmpty())return 0;
        Database helper=new Database(app);
        try(Cursor row=helper.getReadableDatabase().rawQuery(
            "SELECT COUNT(*) FROM organization_review WHERE "+VISIBLE_ORGANIZATION_REVIEW+
            " AND "+organizationCategory(category)+" AND account IN ("+String.join(",",Collections.nCopies(accounts.size(),"?"))+")",
            accounts.toArray(new String[0]))){return row.moveToFirst()?row.getLong(0):0;}finally{helper.close();}
    }
    public OrganizationReview organizationReviewAnchor(Set<String> accounts,String category,String account,long fsId){
        if(!accounts.contains(account)||fsId<=0)return null;
        Database helper=new Database(app);
        try(Cursor row=helper.getReadableDatabase().rawQuery(
            "SELECT account,path,fs_id,bytes,reason,proposed_folder,updated_at FROM organization_review WHERE "+
            VISIBLE_ORGANIZATION_REVIEW+" AND "+organizationCategory(category)+" AND account=? AND fs_id=?",
            new String[]{account,Long.toString(fsId)})){
            if(!row.moveToFirst())return null;
            OrganizationReview result=new OrganizationReview(row.getString(0),row.getString(1),row.getLong(2),row.getLong(3),
                row.getString(4),row.getString(5),row.getLong(6));
            return row.moveToNext()?null:result;
        }finally{helper.close();}
    }
    public long organizationReviewPosition(Set<String> accounts,String category,OrganizationReview row){
        if(!accounts.contains(row.account()))return -1L;
        Database helper=new Database(app);
        ArrayList<String> parameters=new ArrayList<>(accounts);
        parameters.add(Long.toString(row.updatedAt()));parameters.add(Long.toString(row.updatedAt()));
        parameters.add(row.account());parameters.add(row.account());parameters.add(row.path());
        try(Cursor q=helper.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM organization_review WHERE "+
            VISIBLE_ORGANIZATION_REVIEW+" AND "+organizationCategory(category)+
            " AND account IN ("+String.join(",",Collections.nCopies(accounts.size(),"?"))+")"+
            " AND (updated_at>? OR (updated_at=? AND (account<? OR (account=? AND path<?))))",
            parameters.toArray(new String[0]))){return q.moveToFirst()?q.getLong(0):-1L;}finally{helper.close();}
    }

    public List<OrganizationReview> organizationReviews(Set<String> accounts,int limit,int offset){
        return organizationReviews(accounts,limit,offset,"all");
    }
    public List<OrganizationReview> organizationReviews(Set<String> accounts,int limit,long offset,String category){
        if(limit<1||limit>200||offset<0)throw new IllegalArgumentException("Invalid review page");
        if(accounts.isEmpty())return Collections.emptyList();
        ArrayList<String> parameters=new ArrayList<>(accounts);
        parameters.add(Integer.toString(limit));
        parameters.add(Long.toString(offset));
        ArrayList<OrganizationReview> rows=new ArrayList<>();
        Database helper=new Database(app);
        try(Cursor c=helper.getReadableDatabase().rawQuery(
            "SELECT account,path,fs_id,bytes,reason,proposed_folder,updated_at FROM organization_review WHERE "+VISIBLE_ORGANIZATION_REVIEW+
            " AND account IN ("+String.join(",",Collections.nCopies(accounts.size(),"?"))+")"+
            " AND "+organizationCategory(category)+
            " ORDER BY updated_at DESC,account,path LIMIT ? OFFSET ?",parameters.toArray(new String[0]))){
            while(c.moveToNext())rows.add(new OrganizationReview(c.getString(0),c.getString(1),c.getLong(2),c.getLong(3),c.getString(4),c.getString(5),c.getLong(6)));
        }finally{helper.close();}
        return rows;
    }
    public void dismissOrganizationReview(OrganizationReview row){decideOrganizationReview(row,"dismissed");}
    /** Exact pending row only. A stale or unsuccessful decision must not
     * cause the immersive Review queue to advance or overwrite another case. */
    public boolean decideOrganizationReview(OrganizationReview row,String decision){
        if(!Set.of("dismissed","approved").contains(decision))throw new IllegalArgumentException("Invalid decision");
        Database helper=new Database(app);
        try{
            ContentValues values=new ContentValues();values.put("state",decision);
            return helper.getWritableDatabase().update("organization_review",values,
                "account=? AND path=? AND fs_id=? AND bytes=? AND reason=? AND proposed_folder=? AND updated_at=? AND state='pending'",
                new String[]{row.account(),row.path(),Long.toString(row.fsId()),Long.toString(row.bytes()),row.reason(),row.proposedFolder(),Long.toString(row.updatedAt())})==1;
        }finally{helper.close();}
    }
    public record OrganizationReviewDecision(OrganizationReview row,String decision){}
    public List<OrganizationReviewDecision> organizationReviewDecisions(Set<String> accounts,int limit){
        if(limit<1||limit>200)throw new IllegalArgumentException("Invalid review history page");
        if(accounts.isEmpty())return Collections.emptyList();
        ArrayList<OrganizationReviewDecision> result=new ArrayList<>();
        ArrayList<String> args=new ArrayList<>(accounts);args.add(Integer.toString(limit));
        Database helper=new Database(app);
        try(Cursor row=helper.getReadableDatabase().rawQuery(
            "SELECT account,path,fs_id,bytes,reason,proposed_folder,updated_at,state FROM organization_review WHERE state IN ('approved','dismissed')"+
            " AND account IN ("+String.join(",",Collections.nCopies(accounts.size(),"?"))+") ORDER BY updated_at DESC,account,path LIMIT ?",
            args.toArray(new String[0]))){
            while(row.moveToNext())result.add(new OrganizationReviewDecision(new OrganizationReview(row.getString(0),row.getString(1),
                row.getLong(2),row.getLong(3),row.getString(4),row.getString(5),row.getLong(6)),row.getString(7)));
        }finally{helper.close();}
        return result;
    }
    public boolean reopenOrganizationReview(OrganizationReviewDecision decision){
        OrganizationReview row=decision.row();
        if(!Set.of("approved","dismissed").contains(decision.decision()))return false;
        Database helper=new Database(app);
        try{
            ContentValues values=new ContentValues();values.put("state","pending");values.put("updated_at",System.currentTimeMillis());
            return helper.getWritableDatabase().update("organization_review",values,
                "account=? AND path=? AND fs_id=? AND bytes=? AND reason=? AND proposed_folder=? AND updated_at=? AND state=?",
                new String[]{row.account(),row.path(),Long.toString(row.fsId()),Long.toString(row.bytes()),row.reason(),row.proposedFolder(),
                    Long.toString(row.updatedAt()),decision.decision()})==1;
        }finally{helper.close();}
    }
    public boolean keptOrganizationDuplicate(String account,String path,long fsId,long bytes,String reason){
        Database helper=new Database(app);
        try(Cursor row=helper.getReadableDatabase().rawQuery(
            "SELECT 1 FROM organization_review WHERE account=? AND path=? AND fs_id=? AND bytes=? AND state='dismissed' AND reason=?",
            new String[]{account,path,Long.toString(fsId),Long.toString(bytes),reason})){
            return row.moveToFirst();
        }finally{helper.close();}
    }
    public boolean pendingOrganizationReview(OrganizationReview row){
        Database helper=new Database(app);
        try(Cursor q=helper.getReadableDatabase().rawQuery("SELECT 1 FROM organization_review WHERE account=? AND path=? AND fs_id=? AND bytes=? AND reason=? AND proposed_folder=? AND updated_at=? AND state='pending'",
            new String[]{row.account(),row.path(),Long.toString(row.fsId()),Long.toString(row.bytes()),row.reason(),row.proposedFolder(),Long.toString(row.updatedAt())})){
            return q.moveToFirst();
        }finally{helper.close();}
    }
    public void resolveOrganizationReview(String account,String path,long fsId){
        Database helper=new Database(app);
        try{helper.getWritableDatabase().delete("organization_review","account=? AND path=? AND fs_id=?",
            new String[]{account,path,Long.toString(fsId)});}finally{helper.close();}
    }

    public void job(String sourceIdentifier,String stage,long received,String errorCode){
        if(!Set.of("QUEUED","RECEIVING","BYTES_COMPLETE","VERIFIED","INDEXED","FAILED","CANCELLED")
            .contains(stage))throw new IllegalArgumentException("Unknown job stage");
        if(received<0)throw new IllegalArgumentException("Negative byte count");
        long now=System.currentTimeMillis();
        ContentValues row=new ContentValues();
        row.put("job_key",NexusOriginalStore.sourceKey(sourceIdentifier));
        row.put("stage",stage);row.put("received",received);
        row.put("created_at",now);row.put("updated_at",now);
        row.put("error_code",label(errorCode,""));
        Database helper=new Database(app);
        try{
            SQLiteDatabase db=helper.getWritableDatabase();
            db.execSQL("INSERT OR IGNORE INTO jobs(job_key,stage,received,created_at,updated_at,error_code) VALUES(?,?,?,?,?,?)",
                new Object[]{row.getAsString("job_key"),"QUEUED",0,now,now,""});
            db.execSQL("UPDATE jobs SET stage=?,received=?,updated_at=?,error_code=? WHERE job_key=?",
                new Object[]{stage,received,now,row.getAsString("error_code"),row.getAsString("job_key")});
        }finally{helper.close();}
    }
}
