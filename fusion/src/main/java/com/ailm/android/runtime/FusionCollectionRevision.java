package com.ailm.android.runtime;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

/** Local view invalidation only; canonical membership and metadata stay in
 * their existing Fusion tables and writer transactions. */
final class FusionCollectionRevision {
    static void install(SQLiteDatabase db){
        installSeries(db);
        db.execSQL("CREATE INDEX IF NOT EXISTS fusion_manual_picker ON fusion_collections(collection_name COLLATE NOCASE,collection_id) WHERE collection_kind='manual'");
        db.execSQL("CREATE TABLE IF NOT EXISTS fusion_collection_revision(id INTEGER PRIMARY KEY CHECK(id=1),epoch TEXT NOT NULL,revision INTEGER NOT NULL CHECK(typeof(revision)='integer' AND revision>=0))");
        db.execSQL("INSERT OR IGNORE INTO fusion_collection_revision VALUES(1,lower(hex(randomblob(16))),0)");
        db.execSQL("CREATE TRIGGER IF NOT EXISTS fusion_recommendation_favorite AFTER UPDATE OF favorite ON images WHEN OLD.favorite IS NOT NEW.favorite BEGIN UPDATE fusion_collection_revision SET revision=revision+1 WHERE id=1; END");
        db.execSQL("CREATE TRIGGER IF NOT EXISTS fusion_collection_view_images_folder AFTER UPDATE OF folder_uri ON images WHEN OLD.folder_uri IS NOT NEW.folder_uri BEGIN UPDATE fusion_collection_revision SET revision=revision+1 WHERE id=1; END");
        db.execSQL("CREATE TRIGGER IF NOT EXISTS fusion_search_view_metadata AFTER UPDATE OF tags_text,taxonomy_text,metadata_text,last_modified_ms,extension,width,height,orientation ON images "+
            "WHEN OLD.tags_text IS NOT NEW.tags_text OR OLD.taxonomy_text IS NOT NEW.taxonomy_text OR OLD.metadata_text IS NOT NEW.metadata_text OR OLD.last_modified_ms IS NOT NEW.last_modified_ms OR OLD.extension IS NOT NEW.extension OR OLD.width IS NOT NEW.width OR OLD.height IS NOT NEW.height OR OLD.orientation IS NOT NEW.orientation BEGIN UPDATE fusion_collection_revision SET revision=revision+1 WHERE id=1; END");
        // A no-clock legacy fingerprint/dimension is current only through
        // its saved observation time. Crossing that boundary really changes
        // the search population; repeating an ordinary scan tick does not.
        db.execSQL("CREATE TRIGGER IF NOT EXISTS fusion_search_view_legacy_scan AFTER UPDATE OF scanned_at_ms ON images "+
            "WHEN OLD.scanned_at_ms IS NOT NEW.scanned_at_ms AND EXISTS("+
                "SELECT 1 FROM fusion_image_fingerprints f WHERE f.image_id=NEW.image_id "+
                "AND length(f.sha256)=64 AND f.source_size_bytes>0 AND f.source_modified_ms IS NULL "+
                "AND (NEW.size_bytes IS NULL OR NEW.size_bytes<=0 OR f.source_size_bytes=NEW.size_bytes) "+
                "AND (f.updated_at_ms>=OLD.scanned_at_ms) IS NOT (f.updated_at_ms>=NEW.scanned_at_ms)) "+
            "BEGIN UPDATE fusion_collection_revision SET revision=revision+1 WHERE id=1; END");
        db.execSQL("CREATE TRIGGER IF NOT EXISTS fusion_search_folder_order AFTER UPDATE OF added_at_ms ON library_folders WHEN OLD.added_at_ms IS NOT NEW.added_at_ms BEGIN UPDATE fusion_collection_revision SET revision=revision+1 WHERE id=1; END");
        db.execSQL("CREATE TRIGGER IF NOT EXISTS fusion_search_view_order AFTER UPDATE OF folder_name,relative_path,imported_order ON images "+
            "WHEN OLD.folder_name IS NOT NEW.folder_name OR OLD.relative_path IS NOT NEW.relative_path OR OLD.imported_order IS NOT NEW.imported_order BEGIN UPDATE fusion_collection_revision SET revision=revision+1 WHERE id=1; END");
        for(String table:new String[]{"fusion_visual_search_index","fusion_image_fingerprints","fusion_image_subjects","fusion_characters","fusion_character_aliases","fusion_tags","fusion_tag_aliases","fusion_automation_state","images","fusion_collections","fusion_collection_images","fusion_image_profiles","fusion_image_characters","fusion_image_series","fusion_image_artists","fusion_image_canonical_tags","fusion_native_series_membership",
                "library_folders","nexus_artwork_catalog_accounts","nexus_artwork_catalog_bindings",
                "nexus_artwork_catalog_exclusions","nexus_artwork_catalog_roots"}){
            try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",new String[]{table})){if(!c.moveToFirst())continue;}
            for(String event:new String[]{"INSERT","UPDATE","DELETE"}){
                String when="";
                if(table.equals("images")&&event.equals("UPDATE"))when=" WHEN OLD.active IS NOT NEW.active OR OLD.filename IS NOT NEW.filename OR OLD.uri IS NOT NEW.uri OR OLD.size_bytes IS NOT NEW.size_bytes OR OLD.modified_at_ms IS NOT NEW.modified_at_ms OR OLD.mime_type IS NOT NEW.mime_type";
                // Invalidate keyset pages on access changes, but never on each
                // scan heartbeat, pagination cursor or seen-generation write.
                if(event.equals("UPDATE")){
                    if(table.equals("fusion_tags"))when=" WHEN OLD.tag_id IS NOT NEW.tag_id OR OLD.canonical_name IS NOT NEW.canonical_name";
                    if(table.equals("fusion_automation_state"))when=" WHEN OLD.image_id IS NOT NEW.image_id OR OLD.state IS NOT NEW.state OR OLD.pipeline_complete IS NOT NEW.pipeline_complete OR OLD.needs_review IS NOT NEW.needs_review OR OLD.source_modified_at_ms IS NOT NEW.source_modified_at_ms";
                    if(table.equals("library_folders"))when=" WHEN OLD.enabled IS NOT NEW.enabled OR OLD.folder_uri IS NOT NEW.folder_uri";
                    if(table.equals("nexus_artwork_catalog_accounts"))when=" WHEN OLD.authorized IS NOT NEW.authorized OR OLD.account IS NOT NEW.account";
                    if(table.equals("nexus_artwork_catalog_bindings"))when=" WHEN OLD.authorized IS NOT NEW.authorized OR OLD.conflicted IS NOT NEW.conflicted OR OLD.image_id IS NOT NEW.image_id OR OLD.account IS NOT NEW.account OR OLD.path IS NOT NEW.path OR OLD.remote_id IS NOT NEW.remote_id OR OLD.checksum IS NOT NEW.checksum";
                }
                db.execSQL("CREATE TRIGGER IF NOT EXISTS fusion_collection_view_"+table+"_"+event+" AFTER "+event+" ON "+table+when+
                    " BEGIN UPDATE fusion_collection_revision SET revision=revision+1 WHERE id=1; END");
            }
        }
    }
    /** A lightweight presentation revision, not a second ownership index.
     * It changes only when Series membership or a member's exact file changes. */
    static void installSeries(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS fusion_series_view_revision(id INTEGER PRIMARY KEY CHECK(id=1),revision INTEGER NOT NULL)");
        db.execSQL("INSERT OR IGNORE INTO fusion_series_view_revision VALUES(1,0)");
        for(String table:new String[]{"fusion_native_series_membership","fusion_image_subjects","fusion_image_characters","fusion_image_series","fusion_characters","fusion_character_series","fusion_series",
                "nexus_artwork_catalog_accounts","nexus_artwork_catalog_exclusions","nexus_artwork_catalog_roots","library_folders"}){
            for(String event:new String[]{"INSERT","UPDATE","DELETE"}){
                String when="";
                if(event.equals("UPDATE")){
                    if(table.equals("nexus_artwork_catalog_accounts"))when=" WHEN OLD.authorized IS NOT NEW.authorized OR OLD.account IS NOT NEW.account";
                    if(table.equals("library_folders"))when=" WHEN OLD.enabled IS NOT NEW.enabled OR OLD.folder_uri IS NOT NEW.folder_uri";
                }
                db.execSQL("CREATE TRIGGER IF NOT EXISTS fusion_series_view_"+table+"_"+event+" AFTER "+event+" ON "+table+when+
                    " BEGIN UPDATE fusion_series_view_revision SET revision=revision+1 WHERE id=1; END");
            }
        }
        db.execSQL("CREATE TRIGGER IF NOT EXISTS fusion_series_view_image_update AFTER UPDATE OF active,uri,size_bytes,modified_at_ms,last_modified_ms ON images "+
            "WHEN (OLD.active IS NOT NEW.active OR OLD.uri IS NOT NEW.uri OR OLD.size_bytes IS NOT NEW.size_bytes OR OLD.modified_at_ms IS NOT NEW.modified_at_ms OR OLD.last_modified_ms IS NOT NEW.last_modified_ms) "+
            "AND (EXISTS(SELECT 1 FROM fusion_native_series_membership n WHERE n.image_id=NEW.image_id) OR EXISTS(SELECT 1 FROM fusion_image_subjects s WHERE s.image_id=NEW.image_id) "+
            "OR EXISTS(SELECT 1 FROM fusion_image_characters c WHERE c.image_id=NEW.image_id) OR EXISTS(SELECT 1 FROM fusion_image_series s WHERE s.image_id=NEW.image_id)) "+
            "BEGIN UPDATE fusion_series_view_revision SET revision=revision+1 WHERE id=1; END");
    }
    static String seriesStamp(SQLiteDatabase db){
        try(Cursor c=db.rawQuery("SELECT revision FROM fusion_series_view_revision WHERE id=1",null)){
            if(!c.moveToFirst())throw new IllegalStateException("Series view frontier unavailable");
            return c.getString(0);
        }
    }
    static String stamp(SQLiteDatabase db){
        try(Cursor c=db.rawQuery("SELECT epoch,revision FROM fusion_collection_revision WHERE id=1",null)){
            if(!c.moveToFirst())throw new IllegalStateException("Collection view frontier unavailable");
            return c.getString(0)+":"+c.getLong(1);
        }
    }
}
