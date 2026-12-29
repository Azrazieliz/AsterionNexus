package com.openlocal.office.core;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** A linked preview is not an alias of the main object's checksum. Its
 * complete relative resource roster is admitted against the same catalogue
 * transaction and is invalidated by changes to any observed location. */
public final class FgModelPreviewDependencies {
    private FgModelPreviewDependencies(){}
    static void create(SQLiteDatabase db){
        db.execSQL("CREATE TABLE model_preview_rosters(scope TEXT NOT NULL,model TEXT NOT NULL,token TEXT NOT NULL,dirty INTEGER NOT NULL DEFAULT 0,pin_count INTEGER NOT NULL,PRIMARY KEY(scope,model))");
        db.execSQL("CREATE TABLE model_preview_resources(scope TEXT NOT NULL,model TEXT NOT NULL,path TEXT NOT NULL,fs_id INTEGER NOT NULL,size INTEGER NOT NULL,modified INTEGER NOT NULL,checksum TEXT NOT NULL,PRIMARY KEY(scope,model,path))");
        db.execSQL("CREATE INDEX model_preview_reverse ON model_preview_resources(scope,path,model)");
        db.execSQL("CREATE INDEX model_preview_pending ON model_preview_rosters(scope,dirty,model)");
        objectTriggers(db);
        for(String event:new String[]{"INSERT","DELETE"}){
            String row=event.equals("DELETE")?"OLD":"NEW";
            db.execSQL("CREATE TRIGGER model_preview_suspect_"+event.toLowerCase(java.util.Locale.ROOT)+" AFTER "+event+" ON suspect_locations BEGIN "+
                "UPDATE model_preview_rosters SET dirty=1 WHERE scope="+row+".scope AND model IN (SELECT model FROM model_preview_resources WHERE scope="+row+".scope AND path="+row+".path); END");
        }
        db.execSQL("CREATE TRIGGER model_preview_generation AFTER UPDATE OF active,building ON accounts WHEN (CASE WHEN OLD.active>0 THEN OLD.active ELSE OLD.building END)<>(CASE WHEN NEW.active>0 THEN NEW.active ELSE NEW.building END) BEGIN UPDATE model_preview_rosters SET dirty=1 WHERE scope=NEW.scope; END");
    }
    private static void objectTriggers(SQLiteDatabase db){
        for(String event:new String[]{"INSERT","DELETE","UPDATE"}){
            String row=event.equals("DELETE")?"OLD":"NEW";
            String eventClause=event.equals("UPDATE")?"UPDATE OF scope,generation,path,folder,size,modified,fs_id,checksum":event;
            String when=event.equals("UPDATE")?" WHEN OLD.scope IS NOT NEW.scope OR OLD.generation IS NOT NEW.generation OR OLD.path IS NOT NEW.path OR OLD.folder IS NOT NEW.folder OR OLD.size IS NOT NEW.size OR OLD.modified IS NOT NEW.modified OR OLD.fs_id IS NOT NEW.fs_id OR OLD.checksum IS NOT NEW.checksum":"";
            String old=event.equals("UPDATE")?"UPDATE model_preview_rosters SET dirty=1 WHERE scope=OLD.scope AND model IN (SELECT model FROM model_preview_resources WHERE scope=OLD.scope AND path=OLD.path); ":"";
            // A path-changing UPDATE must invalidate the old path's reverse
            // consumers as well as the new path. Exact no-op metadata edits
            // do not cause another expensive parent preparation.
            db.execSQL("CREATE TRIGGER model_preview_object_"+event.toLowerCase(java.util.Locale.ROOT)+" AFTER "+eventClause+" ON objects"+when+" BEGIN "+old+
                "UPDATE model_preview_rosters SET dirty=1 WHERE scope="+row+".scope AND model IN (SELECT model FROM model_preview_resources WHERE scope="+row+".scope AND path="+row+".path); END");
        }
    }
    static void upgrade(SQLiteDatabase db){
        boolean count=false;try(Cursor columns=db.rawQuery("PRAGMA table_info(model_preview_rosters)",null)){
            while(columns.moveToNext())if("pin_count".equals(columns.getString(1)))count=true;
        }
        if(!count){
            // Old source checkpoints did not independently bind roster size.
            // Re-admit those linked resources from exact current metadata;
            // don't certify a partially retained roster or delete cached bytes.
            db.execSQL("ALTER TABLE model_preview_rosters ADD COLUMN pin_count INTEGER NOT NULL DEFAULT 0");
            db.execSQL("UPDATE model_preview_rosters SET dirty=1");
        }
        for(String trigger:new String[]{"insert","delete","update"})db.execSQL("DROP TRIGGER IF EXISTS model_preview_object_"+trigger);
        objectTriggers(db);
    }
    private static boolean current(SQLiteDatabase db,String scope,String model,String token){
        try(Cursor row=db.rawQuery("SELECT 1 FROM model_preview_rosters r WHERE r.scope=? AND r.model=? AND r.token=? AND r.dirty=0 AND r.pin_count>=2 AND r.pin_count=(SELECT count(*) FROM model_preview_resources n WHERE n.scope=r.scope AND n.model=r.model) AND NOT EXISTS(SELECT 1 FROM model_preview_resources d WHERE d.scope=r.scope AND d.model=r.model AND NOT EXISTS(SELECT 1 FROM objects o JOIN accounts a ON a.scope=o.scope WHERE o.scope=d.scope AND o.path=d.path AND o.generation=CASE WHEN a.active>0 THEN a.active ELSE a.building END AND o.folder=0 AND o.fs_id=d.fs_id AND o.size=d.size AND o.modified=d.modified AND o.checksum=d.checksum AND NOT EXISTS(SELECT 1 FROM suspect_locations s WHERE s.scope=o.scope AND s.generation=o.generation AND s.path=o.path)))",new String[]{scope,model,token})){
            return row.moveToFirst();
        }
    }
    static void admit(SQLiteDatabase db,String scope,String model,String token,List<FgCloudRevision.Selection> pins)throws java.io.IOException{
        if(pins.size()<2||pins.stream().noneMatch(p->model.equals(p.path)))throw new java.io.IOException("Linked roster incomplete");
        db.beginTransactionNonExclusive();
        try{
            db.execSQL("DELETE FROM model_preview_resources WHERE scope=? AND model=?",new Object[]{scope,model});
            db.execSQL("INSERT OR REPLACE INTO model_preview_rosters(scope,model,token,dirty,pin_count) VALUES(?,?,?,0,?)",new Object[]{scope,model,token,pins.size()});
            for(FgCloudRevision.Selection p:pins){
                if(p.md5==null)throw new java.io.IOException("Missing resource checksum");
                db.execSQL("INSERT INTO model_preview_resources VALUES(?,?,?,?,?,?,?)",new Object[]{scope,model,p.path,p.objectId,p.size,p.modified,p.md5});
            }
            if(!current(db,scope,model,token))throw new java.io.IOException("Linked resource not yet exactly indexed");
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    public static String cached(Context c,String scope,String model,String id,long size,long modified,String md5){
        if(!FgTeraboxClient.retainedScopeActive(c,scope)||md5==null)return null;
        File file=c.getDatabasePath("rounder-terabox-search-v1.db");
        if(!file.isFile())return null;
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY)){
            String token=null;
            try(Cursor row=db.rawQuery("SELECT r.token FROM model_preview_rosters r JOIN model_preview_resources d ON d.scope=r.scope AND d.model=r.model AND d.path=r.model WHERE r.scope=? AND r.model=? AND d.fs_id=? AND d.size=? AND d.modified=? AND d.checksum=?",new String[]{scope,model,id,Long.toString(size),Long.toString(FgCloudRevision.canonicalMillis(modified)),md5})){
                if(row.moveToFirst())token=row.getString(0);
            }
            return token!=null&&current(db,scope,model,token)&&FgTeraboxClient.retainedScopeActive(c,scope)?token:null;
        }catch(android.database.SQLException unavailable){return null;}
    }
    static List<String> dirty(SQLiteDatabase db,String scope,int limit){
        List<String> result=new ArrayList<>();
        try(Cursor row=db.rawQuery("SELECT model FROM model_preview_rosters WHERE scope=? AND dirty=1 ORDER BY model LIMIT ?",new String[]{scope,Integer.toString(limit)})){
            while(row.moveToNext())result.add(row.getString(0));
        }
        return result;
    }
    static void acknowledge(SQLiteDatabase db,String scope,String model){
        db.execSQL("UPDATE model_preview_rosters SET dirty=2 WHERE scope=? AND model=? AND dirty=1",new Object[]{scope,model});
    }
}
