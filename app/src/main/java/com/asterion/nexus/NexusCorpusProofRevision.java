package com.asterion.nexus;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

/** Metadata-only proof change frontier. Keys refer to the real donor
 * locations, never an inferred semantic identity or a new content store.
 * A change is committed or rolled back with the original registry write. */
final class NexusCorpusProofRevision {
    private NexusCorpusProofRevision() {}
    static final String EMPTY = "empty";
    static final String UNTRACKED = "untracked";

    static void install(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS corpus_proof_revision(id INTEGER PRIMARY KEY CHECK(id=1),epoch TEXT NOT NULL,revision INTEGER NOT NULL CHECK(typeof(revision)='integer' AND revision>=0))");
        db.execSQL("INSERT OR IGNORE INTO corpus_proof_revision VALUES(1,lower(hex(randomblob(16))),0)");
        db.execSQL("CREATE TABLE IF NOT EXISTS corpus_proof_changes(kind TEXT NOT NULL,scope_key TEXT NOT NULL,source_key TEXT NOT NULL,revision INTEGER NOT NULL,PRIMARY KEY(kind,scope_key,source_key))");
        db.execSQL("CREATE INDEX IF NOT EXISTS corpus_proof_changes_revision ON corpus_proof_changes(kind,scope_key,revision,source_key)");
        for(String table:new String[]{"device_content_proofs","remote_content_proofs","remote_locations","local_evictions","locations","originals","publication_staging"}){
            for(String event:new String[]{"INSERT","UPDATE","DELETE"}){
                StringBuilder body=new StringBuilder("UPDATE corpus_proof_revision SET revision=revision+1 WHERE id=1;");
                if(!"INSERT".equals(event))add(body,table,"OLD");
                if(!"DELETE".equals(event))add(body,table,"NEW");
                db.execSQL("CREATE TRIGGER IF NOT EXISTS corpus_proof_"+table+"_"+event+" AFTER "+event+" ON "+table+" BEGIN "+body+" END");
            }
        }
    }
    private static void add(StringBuilder sql,String table,String row){
        if("device_content_proofs".equals(table)){
            mark(sql,"'device-tree'",row+".tree_uri",row+".document_id");
            return;
        }
        if("remote_locations".equals(table)||"remote_content_proofs".equals(table))
            mark(sql,"'terabox'",row+".account","CAST("+row+".fs_id AS TEXT)");
        // Retained registered rows can share a verified hash, but each
        // location is reassessed separately when its backing proof changes.
        mark(sql,"'registry-all'","''",row+".sha256");
    }
    private static void mark(StringBuilder sql,String kind,String scope,String key){
        String where="kind="+kind+" AND scope_key="+scope+" AND source_key="+key;
        // A conflict policy on the outer writer (including REPLACE) must not
        // suppress a frontier update or delete an unrelated key.
        sql.append("INSERT INTO corpus_proof_changes(kind,scope_key,source_key,revision) SELECT ")
            .append(kind).append(',').append(scope).append(',').append(key)
            .append(",revision FROM corpus_proof_revision WHERE id=1 AND NOT EXISTS(SELECT 1 FROM corpus_proof_changes WHERE ")
            .append(where).append(");UPDATE corpus_proof_changes SET revision=(SELECT revision FROM corpus_proof_revision WHERE id=1) WHERE ")
            .append(where).append(';');
    }
    /** Review metadata and its exact original proof share one registry
     * transaction. The retained inventory worker reassesses only affected
     * source keys. Direct documents without an inherited scope remain local. */
    static void noteReview(SQLiteDatabase db,String kind,String scope,String identity,String sha){
        if("direct".equals(kind))return;
        if(!"registry-all".equals(kind)&&!"terabox".equals(kind)&&!"device-tree".equals(kind))
            throw new IllegalArgumentException("Invalid owner review source kind");
        String key="registry-all".equals(kind)?sha:identity;
        db.execSQL("UPDATE corpus_proof_revision SET revision=revision+1 WHERE id=1");
        db.execSQL("INSERT OR REPLACE INTO corpus_proof_changes(kind,scope_key,source_key,revision) SELECT ?,?,?,revision FROM corpus_proof_revision WHERE id=1",
            new Object[]{kind,scope,key});
    }
    static String stamp(SQLiteDatabase db){
        if(":memory:".equals(db.getPath()))return EMPTY;
        try(Cursor row=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='corpus_proof_revision'",null)){
            if(!row.moveToFirst())return UNTRACKED;
        }
        try(Cursor row=db.rawQuery("SELECT epoch,revision FROM corpus_proof_revision WHERE id=1",null)){
            if(!row.moveToFirst())throw new IllegalStateException("Missing proof frontier");
            return row.getString(0)+":"+row.getLong(1);
        }
    }
    static boolean tracked(String stamp){return stamp!=null&&stamp.matches("[0-9a-f]{32}:[0-9]+");}
    static Cursor changed(SQLiteDatabase db,String kind,String scope,long after,long through,String key,int limit){
        if(after<0||through<after||limit<=0)throw new IllegalArgumentException("Invalid proof change interval");
        // A key changed again after 'through' is intentionally picked up in
        // the next interval. No earlier receipt is fabricated for that key.
        return db.rawQuery("SELECT source_key FROM corpus_proof_changes WHERE kind=? AND scope_key=? AND revision>? AND revision<=? AND source_key>? ORDER BY source_key LIMIT ?",
            new String[]{kind,scope,Long.toString(after),Long.toString(through),key,Integer.toString(limit)});
    }
}
