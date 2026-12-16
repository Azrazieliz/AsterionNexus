package com.openlocal.office.core;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import java.io.IOException;

/** Disposable in-memory generation and interrupted folder fixture; no provider. */
public final class FgSearchFolderStageFixture {
    private static void staged(SQLiteDatabase db,String id,boolean folder){
        db.execSQL(FgSearchFolderStage.APPEND,new Object[]{"grant",-2,id,id,id,"mime","kind",folder?1:0,
            1,20,"","grant",2,id});
    }
    private static void expect(SQLiteDatabase db,String count,long expected){
        if(DatabaseUtils.longForQuery(db,count,null)!=expected)throw new AssertionError(count);
    }
    public static void verify()throws IOException {
        try(SQLiteDatabase db=SQLiteDatabase.create(null)){
            db.execSQL("CREATE TABLE roots(root TEXT PRIMARY KEY,active INTEGER,building INTEGER,seen INTEGER,error TEXT)");
            db.execSQL("CREATE TABLE pending(root TEXT,generation INTEGER,doc TEXT,path TEXT,PRIMARY KEY(root,generation,doc))");
            db.execSQL("CREATE TABLE files(root TEXT,generation INTEGER,doc TEXT,name TEXT,lookup TEXT,mime TEXT,kind TEXT,"+
                "folder INTEGER,size INTEGER,modified INTEGER,parent_path TEXT,PRIMARY KEY(root,generation,doc))");
            db.execSQL("INSERT INTO roots VALUES('grant',1,2,0,NULL)");
            db.execSQL("INSERT INTO pending VALUES('grant',2,'root','')");
            db.execSQL("INSERT INTO files(root,generation,doc) VALUES('grant',1,'prior')");
            FgSearchFolderStage.addAtomicMarker(db);
            expect(db,"SELECT folder_atomic FROM roots",0);
            expect(db,"SELECT count(*) FROM files WHERE generation=1",1);
            db.beginTransaction();
            try{
                try{
                    FgSearchFolderStage.active(db,"grant",2);
                    throw new AssertionError("Unfinished legacy cursor accepted");
                }catch(IOException expected){}
            }finally{db.endTransaction();}
            db.execSQL("UPDATE roots SET folder_atomic=1 WHERE root='grant'");
            staged(db,"interrupted",true);
            expect(db,"SELECT count(*) FROM files WHERE generation>0",1);
            db.beginTransaction();
            try{
                FgSearchFolderStage.restart(db,"grant",2);
                staged(db,"a",true);staged(db,"a",true);
                FgSearchFolderStage.publish(db,"grant",2,"root");
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            expect(db,"SELECT count(*) FROM pending WHERE doc='a'",1);
            expect(db,"SELECT count(*) FROM files WHERE doc='interrupted'",0);
            expect(db,"SELECT seen FROM roots",1);
            staged(db,"a",true); // a cycle must never enqueue this directory again
            staged(db,"book",false);
            db.beginTransaction();
            try{FgSearchFolderStage.publish(db,"grant",2,"a");}
            finally{db.endTransaction();} // simulate interruption during handoff
            expect(db,"SELECT count(*) FROM pending WHERE doc='a'",1);
            expect(db,"SELECT count(*) FROM files WHERE doc='book' AND generation=2",0);
            db.beginTransaction();
            try{
                FgSearchFolderStage.restart(db,"grant",2);
                staged(db,"a",true);staged(db,"book",false);
                FgSearchFolderStage.publish(db,"grant",2,"a");
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            expect(db,"SELECT count(*) FROM pending",0);
            expect(db,"SELECT count(*) FROM files WHERE generation=1",1);
            expect(db,"SELECT count(*) FROM files WHERE generation=2",2);
            expect(db,"SELECT seen FROM roots",2);
        }
    }
}
