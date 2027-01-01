package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase

/** A tiny transactional invalidation ledger for the derived Activity
 * counters. Each physical object has only its latest dirty key; source
 * state, original bytes and processing authority stay in their own tables.
 * Sequence changes only when source/count-relevant fields really change. */
internal object NexusAutomationProgressDirty {
    fun install(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_activity_dirty(
            seq INTEGER PRIMARY KEY AUTOINCREMENT,account TEXT NOT NULL,remote_id INTEGER NOT NULL,
            UNIQUE(account,remote_id))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nexus_activity_dirty_scope ON nexus_activity_dirty(account,seq)")
        fun source(alias:String)="INSERT INTO nexus_activity_dirty(account,remote_id) SELECT account,remote_id FROM nexus_artwork_catalog_bindings WHERE image_id=$alias.image_id AND remote_id>0 ON CONFLICT(account,remote_id) DO UPDATE SET seq=excluded.seq;"
        fun binding(alias:String)="INSERT INTO nexus_activity_dirty(account,remote_id) SELECT $alias.account,$alias.remote_id WHERE $alias.remote_id>0 ON CONFLICT(account,remote_id) DO UPDATE SET seq=excluded.seq;"
        db.execSQL("CREATE TRIGGER IF NOT EXISTS nexus_activity_state_insert AFTER INSERT ON fusion_automation_state BEGIN "+source("NEW")+" END")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS nexus_activity_state_update AFTER UPDATE OF state,pipeline_complete,source_modified_at_ms ON fusion_automation_state WHEN OLD.state IS NOT NEW.state OR OLD.pipeline_complete IS NOT NEW.pipeline_complete OR OLD.source_modified_at_ms IS NOT NEW.source_modified_at_ms BEGIN "+source("NEW")+" END")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS nexus_activity_state_delete AFTER DELETE ON fusion_automation_state BEGIN "+source("OLD")+" END")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS nexus_activity_review_insert AFTER INSERT ON review_items BEGIN "+source("NEW")+" END")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS nexus_activity_review_update AFTER UPDATE OF status,image_uri,image_id,review_type ON review_items WHEN OLD.status IS NOT NEW.status OR OLD.image_uri IS NOT NEW.image_uri OR OLD.image_id IS NOT NEW.image_id OR OLD.review_type IS NOT NEW.review_type BEGIN "+source("OLD")+source("NEW")+" END")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS nexus_activity_review_delete AFTER DELETE ON review_items BEGIN "+source("OLD")+" END")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS nexus_activity_source_update AFTER UPDATE OF active,size_bytes,last_modified_ms,modified_at_ms ON images WHEN OLD.active IS NOT NEW.active OR OLD.size_bytes IS NOT NEW.size_bytes OR OLD.modified_at_ms IS NOT NEW.modified_at_ms OR OLD.last_modified_ms IS NOT NEW.last_modified_ms BEGIN "+source("NEW")+" END")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS nexus_activity_binding_insert AFTER INSERT ON nexus_artwork_catalog_bindings BEGIN "+binding("NEW")+" END")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS nexus_activity_binding_change AFTER UPDATE OF account,path,remote_id,checksum,authorized,conflicted ON nexus_artwork_catalog_bindings WHEN OLD.account IS NOT NEW.account OR OLD.path IS NOT NEW.path OR OLD.remote_id IS NOT NEW.remote_id OR OLD.checksum IS NOT NEW.checksum OR OLD.authorized IS NOT NEW.authorized OR OLD.conflicted IS NOT NEW.conflicted BEGIN "+binding("OLD")+binding("NEW")+" END")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS nexus_activity_binding_remove AFTER DELETE ON nexus_artwork_catalog_bindings BEGIN "+binding("OLD")+" END")
    }
}
