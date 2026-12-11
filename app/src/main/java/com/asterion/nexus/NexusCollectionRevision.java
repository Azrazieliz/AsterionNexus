package com.asterion.nexus;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

/** Collection view invalidation in the existing registry, independent of
 * native source proof and learning authority. No content or membership copy. */
final class NexusCollectionRevision {
    static void install(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS collection_view_revision(id INTEGER PRIMARY KEY CHECK(id=1),epoch TEXT NOT NULL,revision INTEGER NOT NULL CHECK(typeof(revision)='integer' AND revision>=0))");
        db.execSQL("INSERT OR IGNORE INTO collection_view_revision VALUES(1,lower(hex(randomblob(16))),0)");
        for(String table:new String[]{"locations","originals","collection_members","file_ratings","remote_locations","playback_progress","reading_progress","cloud_progress","device_progress","content_relations","local_evictions","publication_staging"}){
            try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",new String[]{table})){if(!c.moveToFirst())continue;}
            for(String event:new String[]{"INSERT","UPDATE","DELETE"})
                db.execSQL("CREATE TRIGGER IF NOT EXISTS collection_view_"+table+"_"+event+" AFTER "+event+" ON "+table+
                    " BEGIN UPDATE collection_view_revision SET revision=revision+1 WHERE id=1; END");
        }
    }
    static String stamp(SQLiteDatabase db){
        try(Cursor c=db.rawQuery("SELECT epoch,revision FROM collection_view_revision WHERE id=1",null)){
            if(!c.moveToFirst())throw new IllegalStateException("Collection view frontier unavailable");
            return c.getString(0)+":"+c.getLong(1);
        }
    }
}
