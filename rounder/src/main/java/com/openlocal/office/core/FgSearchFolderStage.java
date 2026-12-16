package com.openlocal.office.core;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.IOException;

/** One in-flight folder under the existing per-tree scanner lease. A negative
 * generation is scratch in the existing index, never a searchable generation.
 * Committed folders remain visible through retry and process interruption. */
final class FgSearchFolderStage {
    private FgSearchFolderStage(){}
    static final String APPEND="INSERT OR IGNORE INTO files(root,generation,doc,name,lookup,mime,kind,folder,size,modified,parent_path) "+
        "SELECT ?,?,?,?,?,?,?,?,?,?,? WHERE NOT EXISTS "+
        "(SELECT 1 FROM files WHERE root=? AND generation=? AND doc=?)";

    /** Version 1 exposed in-flight batches. Adding a default value is
     * independent of the number of indexed files. On first authorised use,
     * only an unfinished old generation is replaced; its complete predecessor
     * remains readable throughout. Never walk SAF or rewrite rows at upgrade. */
    static void addAtomicMarker(SQLiteDatabase db){
        db.execSQL("ALTER TABLE roots ADD COLUMN folder_atomic INTEGER NOT NULL DEFAULT 0");
    }

    static void active(SQLiteDatabase db,String root,int generation)throws IOException{
        if(generation<=0||!db.inTransaction())throw new IOException("Missing folder transaction");
        try(Cursor c=db.rawQuery("SELECT 1 FROM roots WHERE root=? AND building=? AND folder_atomic=1",
                new String[]{root,Integer.toString(generation)})){
            if(!c.moveToFirst())throw new IOException("Folder index was replaced");
        }
    }

    /** Reset a failed or incomplete provider cursor only. Nothing from an
     * interrupted folder can schedule children, inflate the total or replace
     * the prior completed catalogue. */
    static void restart(SQLiteDatabase db,String root,int generation)throws IOException{
        active(db,root,generation);
        db.delete("files","root=? AND generation=?",new String[]{root,Integer.toString(-generation)});
        db.execSQL("UPDATE roots SET error=NULL WHERE root=?",
            new Object[]{root});
    }

    static void publish(SQLiteDatabase db,String root,int generation,String parent)throws IOException{
        active(db,root,generation);
        if(db.delete("pending","root=? AND generation=? AND doc=?",
                new String[]{root,Integer.toString(generation),parent})!=1)
            throw new IOException("Folder scan no longer pending");
        // The first complete encounter with a document owns its location.
        // Revisiting a directory through a second parent must not enqueue it
        // again (including ancestor cycles). APPEND excluded positive IDs.
        db.execSQL("INSERT INTO pending(root,generation,doc,path) "+
            "SELECT root,?,doc,CASE WHEN parent_path='' THEN name ELSE parent_path||'/'||name END "+
            "FROM files WHERE root=? AND generation=? AND folder=1",
            new Object[]{generation,root,-generation});
        db.execSQL("UPDATE roots SET seen=seen+(SELECT count(*) FROM files WHERE root=? AND generation=?) WHERE root=?",
            new Object[]{root,-generation,root});
        db.execSQL("UPDATE files SET generation=? WHERE root=? AND generation=?",
            new Object[]{generation,root,-generation});
    }
}
