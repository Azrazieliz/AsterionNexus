package com.asterion.nexus;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

/** Collection view invalidation in the existing registry, independent of
 * native source proof and learning authority. No content or membership copy. */
final class NexusCollectionRevision {
    private static final String[] TABLES={"locations","originals","collection_members","file_ratings","remote_locations","remote_content_proofs","playback_progress","reading_progress","cloud_progress","device_progress","content_relations","local_evictions","publication_staging"};
    private static final String[] EVENTS={"INSERT","UPDATE","DELETE"};

    /** SQLiteOpenHelper calls onOpen even for a read-only query on a writable file.
     * Inspect the real schema, not a process flag: a restored or interrupted
     * same-version file must still get its history columns and triggers back. */
    static boolean installed(SQLiteDatabase db){
        java.util.Set<String> required=new java.util.HashSet<>();
        required.add("table:collection_view_revision");
        required.add("index:idx_cloud_progress_recent");
        required.add("index:idx_device_progress_recent");
        required.add("index:idx_playback_progress_recent");
        required.add("index:idx_nexus_collection_time");
        for(String table:TABLES)for(String event:EVENTS)required.add("trigger:collection_view_"+table+"_"+event);
        try(Cursor c=db.rawQuery("SELECT type,name FROM sqlite_master WHERE name GLOB 'collection_view_*' OR name IN ('idx_cloud_progress_recent','idx_device_progress_recent','idx_playback_progress_recent','idx_nexus_collection_time')",null)){
            while(c.moveToNext())required.remove(c.getString(0)+":"+c.getString(1));
        }
        if(!required.isEmpty()||!hasSelectedLocation(db))return false;
        for(String table:new String[]{"playback_progress","reading_progress"}){
            boolean selected=false,pin=false,receipt=false,remaining=table.equals("playback_progress");
            try(Cursor c=db.rawQuery("PRAGMA table_info("+table+")",null)){
                while(c.moveToNext()){
                    selected|="selected_location".equals(c.getString(1));
                    pin|="local_pin".equals(c.getString(1));
                        receipt|="local_receipt".equals(c.getString(1));
                    remaining|="remaining_scroll".equals(c.getString(1));
                }
            }
            if(!selected||!pin||!receipt||!remaining)return false;
        }
        for(String table:new String[]{"cloud_progress","device_progress"}){
            boolean bytes=false,modified=false,remaining=false;
            try(Cursor c=db.rawQuery("PRAGMA table_info("+table+")",null)){
                while(c.moveToNext()){
                    bytes|="source_bytes".equals(c.getString(1));
                    modified|="source_modified".equals(c.getString(1));
                    remaining|="remaining_scroll".equals(c.getString(1));
                }
            }
            if(!bytes||!modified||!remaining)return false;
        }
        try(Cursor c=db.rawQuery("SELECT 1 FROM collection_view_revision WHERE id=1",null)){
            return c.moveToFirst();
        }
    }

    static void install(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS collection_view_revision(id INTEGER PRIMARY KEY CHECK(id=1),epoch TEXT NOT NULL,revision INTEGER NOT NULL CHECK(typeof(revision)='integer' AND revision>=0))");
        db.execSQL("INSERT OR IGNORE INTO collection_view_revision VALUES(1,lower(hex(randomblob(16))),0)");
        for(String table:TABLES){
            try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",new String[]{table})){if(!c.moveToFirst())continue;}
            if("collection_members".equals(table)){
                // Legacy hash-only memberships stay hash-only. Do not guess
                // a historical owner intent from today's first catalogue alias.
                if(!hasSelectedLocation(db))db.execSQL("ALTER TABLE collection_members ADD COLUMN selected_location INTEGER CHECK(selected_location IS NULL OR selected_location>0)");
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_nexus_collection_time ON collection_members(collection_id,added_at,sha256)");
            }
            for(String event:EVENTS)
                db.execSQL("CREATE TRIGGER IF NOT EXISTS collection_view_"+table+"_"+event+" AFTER "+event+" ON "+table+
                    " BEGIN UPDATE collection_view_revision SET revision=revision+1 WHERE id=1; END");
        }
    }
    static boolean hasSelectedLocation(SQLiteDatabase db){
        try(Cursor columns=db.rawQuery("PRAGMA table_info(collection_members)",null)){
            while(columns.moveToNext())if("selected_location".equals(columns.getString(1)))return true;
        }
        return false;
    }
    static String stamp(SQLiteDatabase db){
        try(Cursor c=db.rawQuery("SELECT epoch,revision FROM collection_view_revision WHERE id=1",null)){
            if(!c.moveToFirst())throw new IllegalStateException("Collection view frontier unavailable");
            return c.getString(0)+":"+c.getLong(1);
        }
    }
}
