package com.openlocal.office.core;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/** A linked preview is not an alias of the main object's checksum. Its
 * complete relative resource roster is admitted against the same catalogue
 * transaction and is invalidated by changes to any observed location. */
public final class FgModelPreviewDependencies {
    private FgModelPreviewDependencies(){}
    static void create(SQLiteDatabase db){
        db.execSQL("CREATE TABLE model_preview_rosters(scope TEXT NOT NULL,model TEXT NOT NULL,token TEXT NOT NULL,dirty INTEGER NOT NULL DEFAULT 0,pin_count INTEGER NOT NULL,invalidate_epoch INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,model))");
        db.execSQL("CREATE TABLE model_preview_resources(scope TEXT NOT NULL,model TEXT NOT NULL,path TEXT NOT NULL,fs_id INTEGER NOT NULL,size INTEGER NOT NULL,modified INTEGER NOT NULL,checksum TEXT NOT NULL,PRIMARY KEY(scope,model,path))");
        db.execSQL("CREATE INDEX model_preview_reverse ON model_preview_resources(scope,path,model)");
        db.execSQL("CREATE INDEX model_preview_pending ON model_preview_rosters(scope,dirty,model)");
        db.execSQL("CREATE INDEX model_preview_origin ON model_preview_resources(scope,fs_id,size,checksum,model,path)");
        objectTriggers(db);
        reconciliationTriggers(db);
    }
    private static void reconciliationTriggers(SQLiteDatabase db){
        for(String event:new String[]{"INSERT","DELETE"}){
            String row=event.equals("DELETE")?"OLD":"NEW";
            db.execSQL("CREATE TRIGGER model_preview_suspect_"+event.toLowerCase(java.util.Locale.ROOT)+" AFTER "+event+" ON suspect_locations BEGIN "+
                "UPDATE model_preview_rosters SET dirty=1,invalidate_epoch=invalidate_epoch+1 WHERE scope="+row+".scope AND model IN (SELECT model FROM model_preview_resources WHERE scope="+row+".scope AND path="+row+".path); END");
        }
        db.execSQL("CREATE TRIGGER model_preview_generation AFTER UPDATE OF active,building ON accounts WHEN (CASE WHEN OLD.active>0 THEN OLD.active ELSE OLD.building END)<>(CASE WHEN NEW.active>0 THEN NEW.active ELSE NEW.building END) BEGIN UPDATE model_preview_rosters SET dirty=1,invalidate_epoch=invalidate_epoch+1 WHERE scope=NEW.scope; END");
    }
    private static void objectTriggers(SQLiteDatabase db){
        for(String event:new String[]{"INSERT","DELETE","UPDATE"}){
            String row=event.equals("DELETE")?"OLD":"NEW";
            String eventClause=event.equals("UPDATE")?"UPDATE OF scope,generation,path,folder,size,modified,fs_id,checksum":event;
            String when=event.equals("UPDATE")?" WHEN OLD.scope IS NOT NEW.scope OR OLD.generation IS NOT NEW.generation OR OLD.path IS NOT NEW.path OR OLD.folder IS NOT NEW.folder OR OLD.size IS NOT NEW.size OR OLD.modified IS NOT NEW.modified OR OLD.fs_id IS NOT NEW.fs_id OR OLD.checksum IS NOT NEW.checksum":"";
            String old=event.equals("UPDATE")?"UPDATE model_preview_rosters SET dirty=1,invalidate_epoch=invalidate_epoch+1 WHERE scope=OLD.scope AND model IN (SELECT model FROM model_preview_resources WHERE scope=OLD.scope AND path=OLD.path); ":"";
            // A path-changing UPDATE must invalidate the old path's reverse
            // consumers as well as the new path. Exact no-op metadata edits
            // do not cause another expensive parent preparation.
            db.execSQL("CREATE TRIGGER model_preview_object_"+event.toLowerCase(java.util.Locale.ROOT)+" AFTER "+eventClause+" ON objects"+when+" BEGIN "+old+
                "UPDATE model_preview_rosters SET dirty=1,invalidate_epoch=invalidate_epoch+1 WHERE scope="+row+".scope AND model IN (SELECT model FROM model_preview_resources WHERE scope="+row+".scope AND path="+row+".path); END");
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
        boolean epoch=false;try(Cursor columns=db.rawQuery("PRAGMA table_info(model_preview_rosters)",null)){
            while(columns.moveToNext())if("invalidate_epoch".equals(columns.getString(1)))epoch=true;
        }
        if(!epoch)db.execSQL("ALTER TABLE model_preview_rosters ADD COLUMN invalidate_epoch INTEGER NOT NULL DEFAULT 0");
        db.execSQL("CREATE INDEX IF NOT EXISTS model_preview_origin ON model_preview_resources(scope,fs_id,size,checksum,model,path)");
        for(String trigger:new String[]{"insert","delete","update"})db.execSQL("DROP TRIGGER IF EXISTS model_preview_object_"+trigger);
        for(String trigger:new String[]{"insert","delete"})db.execSQL("DROP TRIGGER IF EXISTS model_preview_suspect_"+trigger);
        db.execSQL("DROP TRIGGER IF EXISTS model_preview_generation");
        objectTriggers(db);
        reconciliationTriggers(db);
        // Legacy acknowledged dirt could have lost its worker retry on a
        // generation switch. Requeue only those known stale rosters once,
        // without resetting the catalogue or discarding any cached image.
        db.execSQL("UPDATE model_preview_rosters SET dirty=1,invalidate_epoch=invalidate_epoch+1 WHERE dirty=2");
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
            writeRoster(db,scope,model,token,pins.size());
            for(FgCloudRevision.Selection p:pins){
                if(p.md5==null)throw new java.io.IOException("Missing resource checksum");
                db.execSQL("INSERT INTO model_preview_resources VALUES(?,?,?,?,?,?,?)",new Object[]{scope,model,p.path,p.objectId,p.size,p.modified,p.md5});
            }
            if(!current(db,scope,model,token))throw new java.io.IOException("Linked resource not yet exactly indexed");
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    private static void writeRoster(SQLiteDatabase db,String scope,String model,String token,long count){
        db.execSQL("INSERT OR IGNORE INTO model_preview_rosters(scope,model,token,dirty,pin_count) VALUES(?,?,?,0,?)",
            new Object[]{scope,model,token,count});
        db.execSQL("UPDATE model_preview_rosters SET token=?,dirty=0,pin_count=?,invalidate_epoch=invalidate_epoch+1 WHERE scope=? AND model=?",
            new Object[]{token,count,scope,model});
    }

    /** A relocated exact main object may reuse its actual linked preview
     * only after every old observed relative dependency resolves at its
     * corresponding new path to the same provider identity and bytes.
     * Modified times may legitimately change on a move; the new roster
     * records current times rather than retaining stale location claims. */
    private static final class Candidate {
        final String oldModel,token,signature;
        final long count;
        Candidate(String oldModel,String token,long count,String signature){
            this.oldModel=oldModel;this.token=token;this.count=count;this.signature=signature;
        }
    }
    private static String parent(String path){return path.substring(0,path.lastIndexOf('/')+1);}
    private static String extension(String path){
        int dot=path.lastIndexOf('.');
        return dot>path.lastIndexOf('/')?path.substring(dot).toLowerCase(java.util.Locale.ROOT):"";
    }
    private static final String REJOIN=
        " FROM model_preview_resources d JOIN model_preview_rosters r ON r.scope=d.scope AND r.model=d.model "+
        "JOIN accounts a ON a.scope=d.scope JOIN objects o ON o.scope=d.scope "+
        "AND o.generation=CASE WHEN a.active>0 THEN a.active ELSE a.building END "+
        "AND o.path=CASE WHEN d.path=? THEN ? WHEN substr(d.path,1,?)=? THEN ?||substr(d.path,?) ELSE NULL END "+
        "WHERE d.scope=? AND r.model=? AND r.token=? AND r.pin_count=? AND r.pin_count>=2 "+
        "AND r.pin_count=(SELECT count(*) FROM model_preview_resources n WHERE n.scope=r.scope AND n.model=r.model) "+
        "AND o.folder=0 AND o.fs_id=d.fs_id AND o.fs_id>0 AND o.size=d.size AND o.size>0 "+
        "AND o.checksum=d.checksum AND length(o.checksum)=32 AND o.modified>0 "+
        "AND (d.path<>r.model OR (o.fs_id=? AND o.size=? AND o.modified=? AND o.checksum=?)) "+
        "AND NOT EXISTS(SELECT 1 FROM suspect_locations s WHERE s.scope=o.scope AND s.generation=o.generation AND s.path=o.path) "+
        // A half-reconciled duplicate current location is not a relocation.
        "AND NOT EXISTS(SELECT 1 FROM objects q WHERE q.scope=o.scope AND q.generation=o.generation AND q.fs_id=o.fs_id AND q.path<>o.path "+
        "AND NOT EXISTS(SELECT 1 FROM suspect_locations sq WHERE sq.scope=q.scope AND sq.generation=q.generation AND sq.path=q.path))";
    private static String[] rejoinArgs(String scope,String oldModel,String model,String token,long count,
                                       String id,long size,long modified,String md5){
        String from=parent(oldModel),to=parent(model);
        int prefix=from.codePointCount(0,from.length());
        return new String[]{oldModel,model,Integer.toString(prefix),from,to,Integer.toString(prefix+1),
            scope,oldModel,token,Long.toString(count),id,Long.toString(size),Long.toString(modified),md5};
    }
    private static String signature(SQLiteDatabase db,String scope,String oldModel,String model,String token,long count,
                                    String id,long size,long modified,String md5)throws Exception{
        if(!extension(oldModel).equals(extension(model)))return null;
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        String previous=null;long seen=0;boolean main=false;
        try(Cursor rows=db.rawQuery("SELECT o.path,o.fs_id,o.size,o.modified,o.checksum"+REJOIN+" ORDER BY o.path COLLATE BINARY",rejoinArgs(scope,oldModel,model,token,count,id,size,modified,md5))){
            while(rows.moveToNext()){
                if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Linked preview reconciliation stopped");
                String path=rows.getString(0);
                if(path.equals(previous))return null; // Mapped resource collision.
                previous=path;main|=path.equals(model);seen++;
                for(int i=0;i<5;i++){
                    byte[] field=rows.getString(i).getBytes(StandardCharsets.UTF_8);
                    digest.update(new byte[]{(byte)(field.length>>>24),(byte)(field.length>>>16),(byte)(field.length>>>8),(byte)field.length});
                    digest.update(field);
                }
            }
        }
        if(!main||seen!=count)return null;
        StringBuilder hex=new StringBuilder(64);
        for(byte b:digest.digest())hex.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
        return hex.toString();
    }
    private static Candidate relocation(Context c,SQLiteDatabase db,String scope,String model,String id,long size,long modified,String md5,
                                        String requiredToken)throws Exception{
        if(size<=0||modified<=0||md5==null||!md5.matches("[0-9a-f]{32}"))return null;
        Candidate chosen=null;String complete=null;
        try(Cursor rows=db.rawQuery("SELECT r.model,r.token,r.pin_count FROM model_preview_resources m "+
            "JOIN model_preview_rosters r ON r.scope=m.scope AND r.model=m.model AND m.path=r.model "+
            "WHERE m.scope=? AND m.fs_id=? AND m.size=? AND m.checksum=? AND r.pin_count>=2 ORDER BY (r.model=?) DESC,r.model COLLATE BINARY",
            new String[]{scope,id,Long.toString(size),md5,model})){
            while(rows.moveToNext()){
                String old=rows.getString(0),token=rows.getString(1);long count=rows.getLong(2);
                String sig=signature(db,scope,old,model,token,count,id,size,modified,md5);
                if(sig==null)continue;
                // Several old path aliases can have the same exact roster.
                // Conflicting complete rosters are not interchangeable.
                if(complete!=null&&!complete.equals(sig))return null;
                complete=sig;
                if((requiredToken==null||requiredToken.equals(token))&&
                    (chosen==null||!FgDerivedPreviewCache.hasCached(c,chosen.token)&&FgDerivedPreviewCache.hasCached(c,token)))
                    chosen=new Candidate(old,token,count,sig);
            }
        }
        return chosen;
    }

    /** Re-admit a fully durable cached image against current exact resource
     * metadata. No source original is opened; no preview payload is copied
     * or discarded. The old alias remains evidence for later relocation.
     * Recheck the whole roster inside the write transaction. */
    private static boolean selected(SQLiteDatabase db,String scope,String model,String token,String id,long size,long modified,String md5){
        try(Cursor row=db.rawQuery("SELECT 1 FROM model_preview_rosters r JOIN model_preview_resources d ON d.scope=r.scope AND d.model=r.model AND d.path=r.model "+
            "WHERE r.scope=? AND r.model=? AND r.token=? AND d.fs_id=? AND d.size=? AND d.modified=? AND d.checksum=?",
            new String[]{scope,model,token,id,Long.toString(size),Long.toString(modified),md5})){
            return row.moveToFirst();
        }
    }
    static boolean rebind(Context c,SQLiteDatabase db,String scope,String model,String id,long size,long modified,String md5,
                          String token)throws IOException{
        if(md5==null)return false;
        if(selected(db,scope,model,token,id,size,modified,md5)&&current(db,scope,model,token))return true;
        try{
            Candidate candidate=relocation(c,db,scope,model,id,size,modified,md5,token);
            if(candidate==null||!FgDerivedPreviewCache.hasVerifiedDurable(c,token))return false;
            db.beginTransactionNonExclusive();
            try{
                if(!candidate.signature.equals(signature(db,scope,candidate.oldModel,model,token,candidate.count,id,size,modified,md5)))return false;
                if(candidate.oldModel.equals(model)){
                    // Same paths, same bytes; only metadata timestamps and
                    // invalidation state need the new exact observation.
                    db.execSQL("UPDATE model_preview_resources SET modified=(SELECT o.modified FROM objects o JOIN accounts a ON a.scope=o.scope "+
                        "WHERE o.scope=model_preview_resources.scope AND o.path=model_preview_resources.path "+
                        "AND o.generation=CASE WHEN a.active>0 THEN a.active ELSE a.building END) WHERE scope=? AND model=?",new Object[]{scope,model});
                }else{
                    db.execSQL("DELETE FROM model_preview_resources WHERE scope=? AND model=?",new Object[]{scope,model});
                    String[] bound=rejoinArgs(scope,candidate.oldModel,model,token,candidate.count,id,size,modified,md5);
                    Object[] insert=new Object[bound.length+1];insert[0]=model;System.arraycopy(bound,0,insert,1,bound.length);
                    db.execSQL("INSERT INTO model_preview_resources(scope,model,path,fs_id,size,modified,checksum) "+
                        "SELECT o.scope,?,o.path,o.fs_id,o.size,o.modified,o.checksum"+REJOIN,insert);
                }
                writeRoster(db,scope,model,token,candidate.count);
                if(!selected(db,scope,model,token,id,size,modified,md5)||!current(db,scope,model,token))return false;
                db.setTransactionSuccessful();
                return true;
            }finally{db.endTransaction();}
        }catch(IOException stopped){throw stopped;}
        catch(Exception failure){throw new IOException("Linked preview relocation could not be verified",failure);}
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
            if(token!=null&&current(db,scope,model,token)&&FgTeraboxClient.retainedScopeActive(c,scope))return token;
            long when=FgCloudRevision.canonicalMillis(modified);
            Candidate moved=relocation(c,db,scope,model,id,size,when,md5,null);
            return moved!=null&&moved.signature.equals(signature(db,scope,moved.oldModel,model,moved.token,moved.count,id,size,when,md5))&&
                FgTeraboxClient.retainedScopeActive(c,scope)?moved.token:null;
        }catch(Exception unavailable){return null;}
    }
    public static final class Dirty {
        public final String model;
        public final long epoch;
        Dirty(String model,long epoch){this.model=model;this.epoch=epoch;}
    }
    static List<Dirty> dirty(SQLiteDatabase db,String scope,int limit){
        List<Dirty> result=new ArrayList<>();
        try(Cursor row=db.rawQuery("SELECT model,invalidate_epoch FROM model_preview_rosters WHERE scope=? AND dirty=1 ORDER BY model LIMIT ?",new String[]{scope,Integer.toString(limit)})){
            while(row.moveToNext())result.add(new Dirty(row.getString(0),row.getLong(1)));
        }
        return result;
    }
    static boolean acknowledge(SQLiteDatabase db,String scope,Dirty observed){
        android.content.ContentValues values=new android.content.ContentValues();
        values.put("dirty",2);
        return db.update("model_preview_rosters",values,"scope=? AND model=? AND dirty=1 AND invalidate_epoch=?",
            new String[]{scope,observed.model,Long.toString(observed.epoch)})==1;
    }
}
