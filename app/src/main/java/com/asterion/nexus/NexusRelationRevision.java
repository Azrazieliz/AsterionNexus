package com.asterion.nexus;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Exact revision of the derivative evidence graph. Metadata-only read paths
 * never create or migrate the installed registry. Older registries are pinned
 * by an ordered, framed digest until their normal writer upgrades the schema. */
final class NexusRelationRevision {
    private NexusRelationRevision() {}
    private static final String[] TABLES = {"content_relations", "pdf_source_receipts"};

    static void install(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS corpus_relation_revision(id INTEGER PRIMARY KEY CHECK(id=1),epoch TEXT NOT NULL,revision INTEGER NOT NULL CHECK(typeof(revision)='integer' AND revision>=0))");
        db.execSQL("INSERT OR IGNORE INTO corpus_relation_revision VALUES(1,lower(hex(randomblob(16))),0)");
        for (String table : TABLES) {
            for (String event : new String[]{"INSERT","UPDATE","DELETE"}) {
                db.execSQL("CREATE TRIGGER IF NOT EXISTS corpus_revision_"+table+"_"+event+
                        " AFTER "+event+" ON "+table+
                        " BEGIN UPDATE corpus_relation_revision SET revision=revision+1 WHERE id=1; END");
            }
        }
    }

    private static boolean table(SQLiteDatabase db,String name) {
        try(Cursor row=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",new String[]{name})) {
            return row.moveToFirst();
        }
    }

    static String stamp(SQLiteDatabase db) {
        // A non-existent on-disk registry is represented by a fresh empty
        // in-memory database each read. Its transient epoch is not an identity.
        if (!":memory:".equals(db.getPath()) && table(db,"corpus_relation_revision")) {
            try(Cursor row=db.rawQuery("SELECT epoch,revision FROM corpus_relation_revision WHERE id=1",null)) {
                if(!row.moveToFirst()) throw new IllegalStateException("Missing derivative graph revision");
                return "epoch-v1:"+row.getString(0)+":"+row.getLong(1);
            }
        }
        MessageDigest digest;
        try { digest=MessageDigest.getInstance("SHA-256"); }
        catch(NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        frame(digest,"NEXUS/derivative-graph/1");
        rows(db,digest,"content_relations",
                "SELECT output_sha,source_sha,kind,operation,created_at FROM content_relations ORDER BY output_sha,source_sha,kind,operation,created_at");
        rows(db,digest,"pdf_source_receipts",
                "SELECT output_sha,source_sha,source_bytes,format,created_at FROM pdf_source_receipts ORDER BY output_sha,source_sha,source_bytes,format,created_at");
        byte[] bytes=digest.digest();
        StringBuilder out=new StringBuilder("legacy-v1:");
        char[] hex="0123456789abcdef".toCharArray();
        for(byte b:bytes){int v=b&255;out.append(hex[v>>>4]).append(hex[v&15]);}
        return out.toString();
    }

    private static void rows(SQLiteDatabase db,MessageDigest digest,String name,String query) {
        frame(digest,name);
        if(!table(db,name)){
            if("content_relations".equals(name))throw new IllegalStateException("Derivative graph table unavailable");
            frame(digest,"absent");return;
        }
        frame(digest,"present");
        try(Cursor row=db.rawQuery(query,null)){
            while(row.moveToNext()){
                digest.update((byte)1);
                for(int i=0;i<row.getColumnCount();i++)frame(digest,row.getString(i));
            }
        }
        digest.update((byte)0);
    }

    private static void frame(MessageDigest digest,String value){
        byte[] bytes=value.getBytes(StandardCharsets.UTF_8);
        int n=bytes.length;
        digest.update((byte)(n>>>24));digest.update((byte)(n>>>16));
        digest.update((byte)(n>>>8));digest.update((byte)n);
        digest.update(bytes);
    }
}
