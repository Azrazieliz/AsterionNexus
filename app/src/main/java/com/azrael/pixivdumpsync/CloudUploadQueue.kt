package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** The original Open Platform outbox. Local owner files and old receipts survive
 * migration; an unknown old target never becomes the currently connected account. */
class CloudUploadQueue(context:Context):SQLiteOpenHelper(context.applicationContext,"kuroha_cloud_uploads.db",null,3){
    private val app=context.applicationContext
    data class Pending(val filename:String,val attempts:Int,val lastAttempt:Long,val state:String,
                       val remotePath:String?,val accountScope:String="",val destination:String="",
                       val error:String?=null,val receiptValid:Boolean=false)
    data class Summary(val pending:Int,val uploaded:Int,val lastError:String?)

    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE uploads(
            filename TEXT NOT NULL,state TEXT NOT NULL DEFAULT 'PENDING',remote_path TEXT,
            remote_size INTEGER,remote_fs_id INTEGER,remote_md5 TEXT,verified_at INTEGER,
            attempts INTEGER NOT NULL DEFAULT 0,last_attempt INTEGER NOT NULL DEFAULT 0,last_error TEXT,
            account_scope TEXT NOT NULL DEFAULT '',destination_folder TEXT NOT NULL DEFAULT '',
            source_authorization TEXT NOT NULL DEFAULT 'LEGACY_UNKNOWN',
            PRIMARY KEY(filename,account_scope,destination_folder))""")
        db.execSQL("CREATE TABLE authorization(id INTEGER PRIMARY KEY CHECK(id=1),account_scope TEXT NOT NULL,destination TEXT NOT NULL,enabled INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX open_platform_due ON uploads(account_scope,destination_folder,state,last_attempt)")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        check(oldVersion in 1..2&&newVersion==3)
        if(oldVersion<2){
            db.execSQL("ALTER TABLE uploads ADD COLUMN remote_size INTEGER")
            db.execSQL("ALTER TABLE uploads ADD COLUMN remote_fs_id INTEGER")
            db.execSQL("ALTER TABLE uploads ADD COLUMN remote_md5 TEXT")
            db.execSQL("ALTER TABLE uploads ADD COLUMN verified_at INTEGER")
            db.execSQL("UPDATE uploads SET state='VERIFY_PENDING' WHERE state='UPLOADED'")
        }
        db.execSQL("ALTER TABLE uploads RENAME TO uploads_legacy")
        onCreate(db)
        val fields="filename,state,remote_path,remote_size,remote_fs_id,remote_md5,verified_at,attempts,last_attempt,last_error"
        db.execSQL("INSERT INTO uploads("+fields+") SELECT "+fields+" FROM uploads_legacy")
        db.execSQL("DROP TABLE uploads_legacy")
    }
    internal fun changeAuthorization(change:()->Unit){
        val db=writableDatabase;db.beginTransactionNonExclusive()
        try{change();db.setTransactionSuccessful()}finally{db.endTransaction()}
    }
    internal fun recordAuthorization(scope:String,destination:String,enabled:Boolean,onlyIfAbsent:Boolean=false){
        writableDatabase.insertWithOnConflict("authorization",null,ContentValues().apply{
            put("id",1);put("account_scope",scope);put("destination",destination)
            put("enabled",if(enabled)1 else 0)
        },if(onlyIfAbsent)SQLiteDatabase.CONFLICT_IGNORE else SQLiteDatabase.CONFLICT_REPLACE)
    }
    internal fun authorized(scope:String,destination:String):Boolean=scope.isNotBlank()&&readableDatabase.rawQuery(
        "SELECT 1 FROM authorization WHERE id=1 AND account_scope=? AND destination=? AND enabled=1",
        arrayOf(scope,destination)).use{it.moveToFirst()}

    internal fun enqueueAuthorized(filename:String,scope:String,destination:String){
        require(filename.matches(Regex("[0-9]+_p[0-9]+\\.(jpg|jpeg|png|gif|webp)"))){"Not a Kuroha artwork page"}
        require(TeraboxSettings.validDirectory(destination))
        val db=writableDatabase;db.beginTransactionNonExclusive()
        try{
            check(authorized(scope,destination)){"Open Platform target authorization changed"}
            val previous=db.rawQuery("SELECT remote_path FROM uploads WHERE filename=? AND account_scope='' AND remote_path=? LIMIT 1",
                arrayOf(filename,destination+"/"+filename)).use{if(it.moveToFirst())it.getString(0)else null}
            db.insertWithOnConflict("uploads",null,ContentValues().apply{
                put("filename",filename);put("account_scope",scope);put("destination_folder",destination)
                put("source_authorization","OWNER_REQUEST")
                put("state",if(previous==null)"PENDING" else "VERIFY_PENDING")
                if(previous!=null)put("remote_path",previous)
            },SQLiteDatabase.CONFLICT_IGNORE)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private fun args(item:Pending)=arrayOf(item.filename,item.accountScope,item.destination)
    private val identity="filename=? AND account_scope=? AND destination_folder=?"
    private val validReceipt="account_scope<>'' AND source_authorization='OWNER_REQUEST' AND remote_path=destination_folder||'/'||filename AND remote_size>0 AND remote_fs_id>0 AND verified_at>0 AND length(remote_md5)=32 AND remote_md5 NOT GLOB '*[^0-9a-fA-F]*'"
    private val visible="NOT (account_scope='' AND EXISTS (SELECT 1 FROM uploads assigned WHERE assigned.filename=uploads.filename AND assigned.account_scope<>''))"
    internal fun isRunnable(item:Pending):Boolean=authorized(item.accountScope,item.destination)&&readableDatabase.rawQuery(
        "SELECT 1 FROM uploads WHERE "+identity+" AND source_authorization='OWNER_REQUEST' AND state IN ('PENDING','VERIFY_PENDING')",args(item)).use{it.moveToFirst()}
    internal fun hasDue(target:TeraboxSettings.Target,now:Long):Boolean=
        authorized(target.scope,target.directory)&&readableDatabase.rawQuery(
            "SELECT 1 FROM uploads WHERE account_scope=? AND destination_folder=? AND source_authorization='OWNER_REQUEST' "+
            "AND state IN ('PENDING','VERIFY_PENDING') AND (last_attempt=0 OR last_attempt<=?) LIMIT 1",
            arrayOf(target.scope,target.directory,(now-30*60_000L).toString())).use{it.moveToFirst()}
    internal fun nextBatch(limit:Int,nowMillis:Long,session:TeraboxSettings.Session):List<Pending>{
        if(!authorized(session.scope,session.directory))return emptyList()
        return readRows("account_scope=? AND destination_folder=? AND source_authorization='OWNER_REQUEST' AND state IN ('PENDING','VERIFY_PENDING') AND (last_attempt=0 OR last_attempt<=?)",
            arrayOf(session.scope,session.directory,(nowMillis-30*60_000L).toString()),limit)
    }
    private fun readRows(where:String,arguments:Array<String>,limit:Int):List<Pending>{
        val rows=mutableListOf<Pending>()
        readableDatabase.rawQuery("SELECT filename,attempts,last_attempt,state,remote_path,account_scope,destination_folder,last_error,CASE WHEN "+validReceipt+" THEN 1 ELSE 0 END FROM uploads WHERE "+where+" ORDER BY CASE WHEN state='VERIFIED' THEN 1 ELSE 0 END,last_attempt ASC,filename ASC LIMIT "+limit.coerceIn(1,10000),arguments).use{c->
            while(c.moveToNext())rows+=Pending(c.getString(0),c.getInt(1),c.getLong(2),c.getString(3),
                c.getString(4),c.getString(5),c.getString(6),c.getString(7),c.getInt(8)==1)
        }
        return rows
    }
    internal fun visibleRows(limit:Int=200):List<Pending> = readRows(
        visible,emptyArray(),limit)
    @Synchronized internal fun uploaded(item:Pending,proof:NduRemoteReceipt){
        require(proof.path==item.destination+"/"+item.filename&&proof.size>0&&proof.fsId>0&&proof.verifiedAt>0&&proof.hashVerified){"Open Platform receipt does not match the authorized destination"}
        val db=writableDatabase;db.beginTransactionNonExclusive()
        try{
            check(isRunnable(item)){"Open Platform upload was held or its target changed"}
            check(db.update("uploads",ContentValues().apply{
                put("state","VERIFIED");put("remote_path",proof.path);put("remote_size",proof.size)
                put("remote_fs_id",proof.fsId);put("remote_md5",proof.remoteMd5);put("verified_at",proof.verifiedAt)
                putNull("last_error");put("last_attempt",System.currentTimeMillis())
            },identity,args(item))==1)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    @Synchronized internal fun failed(item:Pending,message:String){
        writableDatabase.execSQL("UPDATE uploads SET attempts=attempts+1,last_attempt=?,last_error=? WHERE "+identity+" AND state IN ('PENDING','VERIFY_PENDING')",
            arrayOf(System.currentTimeMillis(),message.take(180),item.filename,item.accountScope,item.destination))
    }
    internal fun cancel(item:Pending){
        writableDatabase.execSQL("UPDATE uploads SET state='CANCELLED',last_error='Upload cancelled; local owner file preserved' WHERE "+identity+" AND NOT (state='VERIFIED' AND COALESCE(("+validReceipt+"),0))",args(item))
    }
    internal fun retry(item:Pending){
        writableDatabase.execSQL("UPDATE uploads SET last_attempt=0,last_error=NULL WHERE "+identity+" AND state IN ('PENDING','VERIFY_PENDING')",args(item))
    }
    fun summary():Summary{
        var pending=0;var completed=0
        readableDatabase.rawQuery("SELECT SUM(CASE WHEN state='VERIFIED' AND ("+validReceipt+") THEN 1 ELSE 0 END),SUM(CASE WHEN state='CANCELLED' OR (state='VERIFIED' AND ("+validReceipt+")) THEN 0 ELSE 1 END) FROM uploads WHERE "+visible,null).use{c->
            if(c.moveToFirst()){completed=c.getInt(0);pending=c.getInt(1)}
        }
        val error=readableDatabase.rawQuery("SELECT last_error FROM uploads WHERE "+visible+" AND last_error IS NOT NULL ORDER BY last_attempt DESC LIMIT 1",null).use{if(it.moveToFirst())it.getString(0)else null}
        val held=readableDatabase.rawQuery("SELECT 1 FROM uploads WHERE "+visible+" AND state<>'CANCELLED' AND NOT (state='VERIFIED' AND COALESCE(("+validReceipt+"),0)) AND NOT EXISTS (SELECT 1 FROM authorization current WHERE current.account_scope=uploads.account_scope AND current.destination=uploads.destination_folder AND current.enabled=1) LIMIT 1",null).use{it.moveToFirst()}
        return Summary(pending,completed,error
            ?:if(held)"Held uploads need an explicit Open Platform target. Use Upload existing to authorize the connected account and folder." else null)
    }
}
