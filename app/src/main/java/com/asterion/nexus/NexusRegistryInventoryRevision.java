package com.asterion.nexus;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

/** Metadata-only change frontier of the actual registry, in the same writer
 * transaction as the locations, original records and staging visibility.
 * A tombstone is a location ID, not permission to delete content. */
final class NexusRegistryInventoryRevision {
    private NexusRegistryInventoryRevision(){}
    static final class Stamp {
        final String epoch;
        final long revision;
        Stamp(String epoch,long revision){this.epoch=epoch;this.revision=revision;}
    }
    static void install(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS corpus_registry_revision(id INTEGER PRIMARY KEY CHECK(id=1),epoch TEXT NOT NULL,revision INTEGER NOT NULL CHECK(revision>=0))");
        db.execSQL("INSERT OR IGNORE INTO corpus_registry_revision VALUES(1,lower(hex(randomblob(16))),0)");
        db.execSQL("CREATE TABLE IF NOT EXISTS corpus_registry_changes(location_id INTEGER PRIMARY KEY,revision INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS corpus_registry_change_revision ON corpus_registry_changes(revision,location_id)");
        for(String table:new String[]{"locations","originals","publication_staging"}){
            for(String event:new String[]{"INSERT","UPDATE","DELETE"}){
                String field=table.equals("locations")?"id":"sha256";
                String keys=event.equals("INSERT")?"SELECT NEW."+field:event.equals("DELETE")?"SELECT OLD."+field:"SELECT OLD."+field+" UNION SELECT NEW."+field;
                String ids=table.equals("locations")?keys:"SELECT id FROM locations WHERE sha256 IN ("+keys+")";
                db.execSQL("CREATE TRIGGER IF NOT EXISTS corpus_registry_"+table+"_"+event.toLowerCase(java.util.Locale.ROOT)+
                    " AFTER "+event+" ON "+table+" BEGIN "+
                    "UPDATE corpus_registry_revision SET revision=revision+1 WHERE id=1; "+
                    "INSERT OR IGNORE INTO corpus_registry_changes(location_id,revision) SELECT q.id,r.revision FROM ("+
                    "SELECT "+(table.equals("locations")?(event.equals("INSERT")?"NEW.id AS id":event.equals("DELETE")?"OLD.id AS id":"OLD.id AS id UNION SELECT NEW.id"):"id FROM locations WHERE sha256 IN ("+keys+")")+
                    ") q CROSS JOIN corpus_registry_revision r WHERE r.id=1; "+
                    "UPDATE corpus_registry_changes SET revision=(SELECT revision FROM corpus_registry_revision WHERE id=1) WHERE location_id IN ("+ids+"); END");
            }
        }
    }
    static Stamp stamp(SQLiteDatabase db){
        if(":memory:".equals(db.getPath()))return null;
        try(Cursor t=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='corpus_registry_revision'",null)){
            if(!t.moveToFirst())return null;
        }
        try(Cursor c=db.rawQuery("SELECT epoch,revision FROM corpus_registry_revision WHERE id=1",null)){
            if(!c.moveToFirst())throw new IllegalStateException("Missing registry inventory stamp");
            return new Stamp(c.getString(0),c.getLong(1));
        }
    }
    /** One row per touched location, including currently invisible and
     * removed locations. Caller must hold the same registry read transaction
     * as the stamp. Never substitutes a content hash for a location ID. */
    static Cursor changes(SQLiteDatabase db,long after,long through){
        if(after<0||through<after)throw new IllegalArgumentException("Invalid registry revision interval");
        return db.rawQuery("SELECT c.location_id,l.id,l.sha256,l.display_name,o.mime,o.byte_length,o.verified_at,l.source_kind "+
            "FROM corpus_registry_changes c LEFT JOIN locations l ON l.id=c.location_id AND l.source_kind NOT IN ('cloud-verified','nexus-neutral-visual-laboratory','nexus-neutral-sound-laboratory','nexus-neutral-public-geometry','nexus-neutral-public-animation') "+
            "AND NOT EXISTS(SELECT 1 FROM publication_staging p WHERE p.sha256=l.sha256) "+
            "LEFT JOIN originals o ON o.sha256=l.sha256 WHERE c.revision>? AND c.revision<=? ORDER BY c.location_id",
            new String[]{Long.toString(after),Long.toString(through)});
    }
}
