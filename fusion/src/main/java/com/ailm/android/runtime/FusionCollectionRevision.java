package com.ailm.android.runtime;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

/** Local view invalidation only; canonical membership and metadata stay in
 * their existing Fusion tables and writer transactions. */
final class FusionCollectionRevision {
    static void install(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS fusion_collection_revision(id INTEGER PRIMARY KEY CHECK(id=1),epoch TEXT NOT NULL,revision INTEGER NOT NULL CHECK(typeof(revision)='integer' AND revision>=0))");
        db.execSQL("INSERT OR IGNORE INTO fusion_collection_revision VALUES(1,lower(hex(randomblob(16))),0)");
        for(String table:new String[]{"images","fusion_collections","fusion_collection_images","fusion_image_profiles","fusion_image_characters","fusion_image_series","fusion_image_artists","fusion_image_canonical_tags"}){
            try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",new String[]{table})){if(!c.moveToFirst())continue;}
            for(String event:new String[]{"INSERT","UPDATE","DELETE"}){
                String when="";
                if(table.equals("images")&&event.equals("UPDATE"))when=" WHEN OLD.active IS NOT NEW.active OR OLD.filename IS NOT NEW.filename OR OLD.uri IS NOT NEW.uri OR OLD.size_bytes IS NOT NEW.size_bytes OR OLD.modified_at_ms IS NOT NEW.modified_at_ms OR OLD.mime_type IS NOT NEW.mime_type";
                db.execSQL("CREATE TRIGGER IF NOT EXISTS fusion_collection_view_"+table+"_"+event+" AFTER "+event+" ON "+table+when+
                    " BEGIN UPDATE fusion_collection_revision SET revision=revision+1 WHERE id=1; END");
            }
        }
    }
    static String stamp(SQLiteDatabase db){
        try(Cursor c=db.rawQuery("SELECT epoch,revision FROM fusion_collection_revision WHERE id=1",null)){
            if(!c.moveToFirst())throw new IllegalStateException("Collection view frontier unavailable");
            return c.getString(0)+":"+c.getLong(1);
        }
    }
}
