package com.asterion.nexus

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.InterruptedIOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * An explicitly scoped, bounded traversal of the live TeraBox provider.
 * This is a disposable acquisition journal, not a second media library.
 * Unknown SHA-256 values remain null. Only the existing verification
 * engine can promote an original into the authoritative Nexus registry.
 */
internal object NexusCorpusInventory{
    private val P=NexusCorpusProtocol
    private const val JOB=0x4e435032
    private const val MAX_ENTRIES=1_000_000L
    private const val MAX_FOLDERS=100_000L
    private const val MAX_JOURNALS=8
    private const val PROVIDER_PAGE=100
    private val worker=AtomicBoolean(false)
    private class Journal(c:Context):SQLiteOpenHelper(c,"nexus_corpus_inventory_v1.sqlite",null,3){
        override fun onConfigure(db:SQLiteDatabase){db.setForeignKeyConstraintsEnabled(true)}
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE inventory(id TEXT PRIMARY KEY,pkg TEXT NOT NULL,signer TEXT NOT NULL,collection_id TEXT NOT NULL,purpose TEXT NOT NULL,operation_key TEXT NOT NULL,secret TEXT NOT NULL,created INTEGER NOT NULL,expires INTEGER NOT NULL,state TEXT NOT NULL,error TEXT NOT NULL DEFAULT '',next_ordinal INTEGER NOT NULL DEFAULT 0,UNIQUE(pkg,signer,operation_key))")
            db.execSQL("CREATE TABLE folders(id INTEGER PRIMARY KEY AUTOINCREMENT,inventory_id TEXT NOT NULL REFERENCES inventory(id) ON DELETE CASCADE,path TEXT NOT NULL,page INTEGER NOT NULL DEFAULT 1,complete INTEGER NOT NULL DEFAULT 0,boundary TEXT NOT NULL DEFAULT '',UNIQUE(inventory_id,path))")
            db.execSQL("CREATE INDEX folders_work ON folders(inventory_id,complete,id)")
            db.execSQL("CREATE TABLE inventory_entries(inventory_id TEXT NOT NULL REFERENCES inventory(id) ON DELETE CASCADE,ordinal INTEGER NOT NULL,asset_id TEXT NOT NULL,fs_id INTEGER NOT NULL,path TEXT NOT NULL,bytes INTEGER NOT NULL,md5 TEXT NOT NULL,mime TEXT NOT NULL,revision TEXT NOT NULL,display_name TEXT NOT NULL DEFAULT '',modified INTEGER NOT NULL DEFAULT -1,PRIMARY KEY(inventory_id,ordinal),UNIQUE(inventory_id,asset_id),UNIQUE(inventory_id,path))")
            db.execSQL("CREATE TABLE verification(id TEXT PRIMARY KEY,inventory_id TEXT NOT NULL REFERENCES inventory(id) ON DELETE CASCADE,ordinal INTEGER NOT NULL,state TEXT NOT NULL,sha TEXT,error TEXT NOT NULL DEFAULT '',updated INTEGER NOT NULL,UNIQUE(inventory_id,ordinal),FOREIGN KEY(inventory_id,ordinal) REFERENCES inventory_entries(inventory_id,ordinal) ON DELETE CASCADE)")
            db.execSQL("CREATE INDEX verification_work ON verification(state,updated)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            check(oldVersion in 1..2&&newVersion==3)
            if(oldVersion<2){
                db.execSQL("ALTER TABLE inventory_entries ADD COLUMN display_name TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE inventory_entries ADD COLUMN modified INTEGER NOT NULL DEFAULT -1")
            }
            db.execSQL("ALTER TABLE folders ADD COLUMN boundary TEXT NOT NULL DEFAULT ''")
            // Existing partial offsets have no observed boundary receipt.
            // Retain them as failed history rather than silently skip entries.
            db.execSQL("UPDATE inventory SET state='FAILED',error='STALE' WHERE state IN ('PENDING','SCANNING') AND EXISTS(SELECT 1 FROM folders WHERE inventory_id=inventory.id AND complete=0 AND page>1)")
        }
    }
    private data class Inventory(val id:String,val pkg:String,val signer:String,val collection:String,val purpose:String,
        val operationKey:String,val secret:String,val expires:Long,val state:String,val error:String,val count:Long)
    private data class Folder(val id:Long,val path:String,val page:Int,val boundary:String)
    internal data class Entry(val ordinal:Long,val id:String,val fsId:Long,val path:String,val bytes:Long,
        val md5:String,val mime:String,val revision:String,val name:String,val modified:Long)
    private fun inventory(row:Cursor)=Inventory(row.getString(0),row.getString(1),row.getString(2),row.getString(3),
        row.getString(4),row.getString(5),row.getString(6),row.getLong(7),row.getString(8),row.getString(9),row.getLong(10))
    private fun entry(row:Cursor)=Entry(row.getLong(0),row.getString(1),row.getLong(2),row.getString(3),
        row.getLong(4),row.getString(5),row.getString(6),row.getString(7),row.getString(8),row.getLong(9))
    private const val COLUMNS="id,pkg,signer,collection_id,purpose,operation_key,secret,expires,state,error,next_ordinal"
    private const val ENTRY_COLUMNS="ordinal,asset_id,fs_id,path,bytes,md5,mime,revision,display_name,modified"
    private fun get(db:SQLiteDatabase,id:String):Inventory{
        P.require(P.uuid.matches(id),"SCHEMA","Invalid inventory ID")
        return db.rawQuery("SELECT "+COLUMNS+" FROM inventory WHERE id=?",arrayOf(id)).use{
            P.require(it.moveToFirst(),"UNAVAILABLE","Inventory no longer retained");inventory(it)
        }
    }
    private fun scope(c:Context,p:NexusPartnerBridge.Partner,i:Inventory):NexusCorpusConsent.Scope{
        P.require(i.pkg==p.pkg&&i.signer==p.signer,"PERMISSION","Inventory belongs to another partner")
        NexusPartnerBridge.requireCorpusApproval(c,p)
        val s=NexusCorpusConsent.requireScope(c,p,i.collection)
        P.require(s.kind in setOf("terabox","device-tree")&&s.allowsPurpose(i.purpose)&&i.expires>System.currentTimeMillis()&&
            i.state!="CANCELLED","REVOKED","Inventory authorization ended")
        return s
    }
    private fun partner(i:Inventory)=NexusPartnerBridge.Partner(i.pkg,i.pkg,i.signer,true)
    private fun summary(i:Inventory)=JSONObject().put("inventoryId",i.id).put("collectionId",i.collection)
        .put("purpose",i.purpose).put("state",i.state).put("errorCode",i.error).put("observedAssetCount",i.count)
        .put("expiresAtEpochMs",i.expires).put("consistency","observed-provider-traversal-not-atomic-provider-revision")
    private fun schedule(c:Context){
        val scheduler=c.getSystemService(JobScheduler::class.java)
        if(scheduler.getPendingJob(JOB)!=null)return
        val job=JobInfo.Builder(JOB,ComponentName(c,NexusCorpusInventoryJob::class.java))
            .setPersisted(true)
            .setRequiresStorageNotLow(true).setBackoffCriteria(30_000,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build()
        P.require(scheduler.schedule(job)==JobScheduler.RESULT_SUCCESS,"RESOURCE","Inventory worker could not be scheduled")
    }
    @Synchronized fun begin(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject):JSONObject{
        val s=NexusCorpusConsent.requireScope(c,p,P.text(b,"collectionId",64))
        val purpose=P.purposes(JSONArray().put(P.text(b,"purpose",80))).single()
        P.require(s.kind in setOf("terabox","device-tree")&&s.allowsPurpose(purpose),"PERMISSION","Authorize an exact provider folder and purpose")
        val key=P.text(b,"inventoryKey",128)
        P.require(key.matches(Regex("^[A-Za-z0-9._:-]+$")),"SCHEMA","Invalid inventory key")
        val i=Journal(c).use{h->
            val db=h.writableDatabase;db.beginTransaction()
            try{
                db.delete("inventory","expires<=?",arrayOf(System.currentTimeMillis().toString()))
                val existing=db.rawQuery("SELECT "+COLUMNS+" FROM inventory WHERE pkg=? AND signer=? AND operation_key=?",
                    arrayOf(p.pkg,p.signer,key)).use{if(it.moveToFirst())inventory(it)else null}
                if(existing!=null){
                    P.require(existing.collection==s.id&&existing.purpose==purpose,"STALE","Inventory key already binds another scope")
                    scope(c,p,existing);db.setTransactionSuccessful();existing
                }else{
                    val count=db.rawQuery("SELECT COUNT(*) FROM inventory WHERE state!='CANCELLED'",null).use{it.moveToFirst();it.getLong(0)}
                    P.require(count<MAX_JOURNALS,"RESOURCE","Cancel an older inventory before starting another")
                    val now=System.currentTimeMillis();val id=UUID.randomUUID().toString()
                    db.execSQL("INSERT INTO inventory(id,pkg,signer,collection_id,purpose,operation_key,secret,created,expires,state) VALUES(?,?,?,?,?,?,?,?,?,'PENDING')",
                        arrayOf(id,p.pkg,p.signer,s.id,purpose,key,UUID.randomUUID().toString()+UUID.randomUUID().toString(),now,minOf(s.expires,now+P.RETENTION)))
                    db.execSQL("INSERT INTO folders(inventory_id,path) VALUES(?,?)",arrayOf(id,if(s.kind=="device-tree")NexusCorpusDevice.root(c,s.root) else s.root))
                    val created=get(db,id);db.setTransactionSuccessful();created
                }
            }finally{db.endTransaction()}
        }
        if(i.state in setOf("PENDING","SCANNING"))schedule(c)
        return JSONObject().put("inventory",summary(i))
    }
    fun status(c:Context,p:NexusPartnerBridge.Partner,id:String):JSONObject=Journal(c).use{h->
        val i=get(h.readableDatabase,id);scope(c,p,i)
        val pending=h.readableDatabase.rawQuery("SELECT 1 FROM verification WHERE inventory_id=? AND state IN ('PENDING','VERIFYING') LIMIT 1",arrayOf(id)).use{it.moveToFirst()}
        if(i.state in setOf("PENDING","SCANNING")||pending)schedule(c)
        JSONObject().put("inventory",summary(i))
    }
    @Synchronized fun resume(c:Context,p:NexusPartnerBridge.Partner,id:String):JSONObject{
        val result=Journal(c).use{h->
            val db=h.writableDatabase;val i=get(db,id);scope(c,p,i)
            P.require(i.state=="FAILED"&&i.error in setOf("UNAVAILABLE","RESOURCE"),"STALE","Only a transient failed inventory may resume its retained checkpoint")
            db.execSQL("UPDATE inventory SET state='PENDING',error='' WHERE id=?",arrayOf(id))
            JSONObject().put("inventory",summary(get(db,id)))
        }
        schedule(c);return result
    }
    @Synchronized fun cancel(c:Context,p:NexusPartnerBridge.Partner,id:String):JSONObject=Journal(c).use{h->
        val db=h.writableDatabase;val i=get(db,id);scope(c,p,i)
        db.beginTransaction()
        try{
            db.execSQL("UPDATE inventory SET state='CANCELLED' WHERE id=?",arrayOf(id))
            db.delete("verification","inventory_id=?",arrayOf(id))
            db.delete("inventory_entries","inventory_id=?",arrayOf(id))
            db.delete("folders","inventory_id=?",arrayOf(id))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        JSONObject().put("inventoryId",id).put("state","CANCELLED")
    }
    private fun cursor(i:Inventory,ordinal:Long)=ordinal.toString()+"."+P.signature(i.secret,i.id+":inventory:"+ordinal)
    private fun position(i:Inventory,raw:Any?):Long{
        if(raw==null||raw==JSONObject.NULL)return 0
        P.require(raw is String,"CURSOR","Invalid inventory cursor")
        val s=raw as String
        val ordinal=s.substringBefore('.').toLongOrNull()?:throw NexusCorpusProtocol.Denied("CURSOR","Invalid inventory ordinal")
        P.require(ordinal in 0..i.count&&P.equalSecret(s,cursor(i,ordinal)),"CURSOR","Cursor does not bind this retained inventory")
        return ordinal
    }
    internal fun asset(e:Entry,s:NexusCorpusConsent.Scope)=JSONObject().put("assetId",e.id).put("sourceRevision",e.revision)
        .put("providerIdentity",if(s.kind=="device-tree")e.path else e.fsId.toString())
        .put("displayName",e.name.ifBlank{e.path.substringAfterLast('/')})
        .put("relativePath",if(s.kind=="device-tree")JSONObject.NULL else e.path.removePrefix(s.root).trimStart('/'))
        .put("modified",if(e.modified>0)e.modified else JSONObject.NULL)
        .put("originalBytes",if(e.bytes>=0)e.bytes else JSONObject.NULL).put("providerMd5",if(e.md5.isEmpty())JSONObject.NULL else e.md5)
        .put("mime",e.mime).put("originalSha256",JSONObject.NULL).put("verificationStatus","not-verified-by-this-inventory")
    fun page(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject,budget:Int):JSONObject=Journal(c).use{h->
        val db=h.readableDatabase;val i=get(db,P.text(b,"inventoryId",64));val s=scope(c,p,i)
        P.require(i.state in setOf("PENDING","SCANNING","READY","FAILED"),"STATE","Inventory is unavailable")
        if(i.state in setOf("PENDING","SCANNING"))schedule(c)
        val first=position(i,b.opt("cursor"));val limit=P.integer(b,"limit",1,P.MAX_PAGE.toLong()).toInt()
        val rows=JSONArray();var used=2048
        db.rawQuery("SELECT "+ENTRY_COLUMNS+" FROM inventory_entries WHERE inventory_id=? AND ordinal>=? AND ordinal<? ORDER BY ordinal LIMIT ?",
            arrayOf(i.id,first.toString(),i.count.toString(),limit.toString())).use{r->
            while(r.moveToNext()){
                val e=entry(r);P.require(e.ordinal==first+rows.length(),"INTEGRITY","Inventory ordinal gap")
                val a=asset(e,s)
                val size=P.utf8(a.toString()).size+1;if(used+size>budget)break
                rows.put(a);used+=size
            }
        }
        val next=first+rows.length()
        P.require(next<=i.count&&(next==i.count||rows.length()>0),"RESOURCE","Reply cannot hold next complete inventory entry")
        scope(c,p,get(db,i.id))
        JSONObject().put("inventory",summary(i)).put("first",first).put("assets",rows)
            .put("next",if(next==i.count&&i.state=="READY")JSONObject.NULL else cursor(i,next))
            .put("complete",next==i.count&&i.state=="READY")
            .put("awaitingMore",next==i.count&&i.state in setOf("PENDING","SCANNING"))
    }
    private fun entryById(db:SQLiteDatabase,i:Inventory,id:String):Entry=
        db.rawQuery("SELECT "+ENTRY_COLUMNS+" FROM inventory_entries WHERE inventory_id=? AND asset_id=?",arrayOf(i.id,id)).use{
            P.require(it.moveToFirst(),"PERMISSION","Asset is not in this inventory");entry(it)
        }
    /** Original reads do not depend on verification or a completed scan.
     * The issued token identifies an observed entry, not a byte digest. */
    data class Observed(val inventoryId:String,val entry:Entry,val scope:NexusCorpusConsent.Scope,val expires:Long)
    private fun readToken(i:Inventory,e:Entry,expires:Long)=P.signature(i.secret,
        "observed:"+i.id+":"+e.ordinal+":"+e.revision+":"+expires)
    private fun observed(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject):Observed=Journal(c).use{h->
        val db=h.readableDatabase;val i=get(db,P.text(b,"inventoryId",64));val s=scope(c,p,i)
        val e=entryById(db,i,P.text(b,"assetId",256))
        P.require(e.revision==P.text(b,"sourceRevision",64),"STALE","Observed source changed")
        Observed(i.id,e,s,minOf(i.expires,System.currentTimeMillis()+P.LEASE))
    }
    fun original(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject):JSONObject{
        val selected=observed(c,p,b)
        NexusObservedLibrary.check(c,selected)
        return Journal(c).use{h->
            val i=get(h.readableDatabase,selected.inventoryId);scope(c,p,i)
            val e=selected.entry
            val uri=android.net.Uri.Builder().scheme("content").authority(c.packageName+".corpus")
                .appendPath("observed").appendPath(i.id).appendPath(e.ordinal.toString())
                .appendPath(selected.expires.toString()).appendPath(readToken(i,e,selected.expires)).build()
            JSONObject().put("original",asset(e,selected.scope).put("uri",uri.toString())
                .put("expiresAtEpochMs",selected.expires).put("readOnly",true)
                .put("contentDigestVerified",false))
        }
    }
    fun resolveOriginal(c:Context,p:NexusPartnerBridge.Partner,uri:android.net.Uri):Observed=Journal(c).use{h->
        val parts=uri.pathSegments
        P.require(uri.scheme=="content"&&uri.authority==c.packageName+".corpus"&&uri.query==null&&uri.fragment==null&&
            parts.size==5&&parts[0]=="observed","PERMISSION","Invalid observed original descriptor")
        val db=h.readableDatabase;val i=get(db,parts[1]);val s=scope(c,p,i)
        val ordinal=parts[2].toLongOrNull()?:-1L
        val expires=parts[3].toLongOrNull()?:-1L
        P.require(ordinal in 0 until i.count&&expires>System.currentTimeMillis()&&expires<=i.expires,"EXPIRED","Renew the observed original descriptor")
        val e=db.rawQuery("SELECT "+ENTRY_COLUMNS+" FROM inventory_entries WHERE inventory_id=? AND ordinal=?",
            arrayOf(i.id,ordinal.toString())).use{
            P.require(it.moveToFirst(),"UNAVAILABLE","Observed original no longer retained");entry(it)
        }
        P.require(P.equalSecret(parts[4],readToken(i,e,expires)),"PERMISSION","Observed original descriptor was altered")
        Observed(i.id,e,s,expires)
    }
    fun metadata(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject):JSONObject{
        val selected=observed(c,p,b)
        val result=NexusObservedLibrary.metadata(c,selected,b.optBoolean("resolveContentRating",false))
        // Recheck the live library source before returning any result.
        observed(c,p,b)
        return JSONObject().put("asset",result)
    }
    /** Read actual retained transient failures for an explicitly resumed
     * preparation. The native store remains the verification authority for
     * its observed selection; this only identifies retryable provider rows. */
    fun retryableAssets(c:Context,p:NexusPartnerBridge.Partner,id:String,limit:Int):List<String> = Journal(c).use{h->
        val db=h.readableDatabase
        val inventory=get(db,id);scope(c,p,inventory)
        val rows=ArrayList<String>()
        db.rawQuery("""SELECT e.asset_id FROM verification v
            JOIN inventory_entries e ON e.inventory_id=v.inventory_id AND e.ordinal=v.ordinal
            WHERE v.inventory_id=? AND v.state='FAILED' AND v.error IN ('UNAVAILABLE','RESOURCE')
            ORDER BY v.updated,v.ordinal LIMIT ?""".trimIndent(),
            arrayOf(id,limit.coerceIn(1,64).toString())).use{r->while(r.moveToNext())rows.add(r.getString(0))}
        scope(c,p,get(db,id))
        rows
    }
    private fun requireVerificationCapacity(db:SQLiteDatabase){
        val pending=db.rawQuery("SELECT COUNT(*) FROM verification WHERE state IN ('PENDING','VERIFYING')",null)
            .use{it.moveToFirst();it.getLong(0)}
        P.require(pending<64,"RESOURCE","Verification queue is full")
    }
    @Synchronized fun verify(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject):JSONObject{
        val result=Journal(c).use{h->
            val db=h.writableDatabase;val i=get(db,P.text(b,"inventoryId",64));val s=scope(c,p,i)
            P.require(i.state in setOf("PENDING","SCANNING","READY","FAILED"),"STATE","Inventory is unavailable")
            val e=entryById(db,i,P.text(b,"assetId",256))
            P.require(e.revision==P.text(b,"sourceRevision",64),"STALE","Selected provider revision changed")
            P.require(e.bytes>0&&(if(s.kind=="device-tree")e.modified>0 else e.md5.matches(Regex("^[0-9a-f]{32}$"))),"UNAVAILABLE","Provider lacks a stable original extent and revision")
            db.beginTransaction()
            try{
                val existing=db.rawQuery("SELECT id,state,sha,error FROM verification WHERE inventory_id=? AND ordinal=?",
                    arrayOf(i.id,e.ordinal.toString())).use{v->
                    if(!v.moveToFirst())null else JSONObject().put("verificationId",v.getString(0)).put("state",v.getString(1))
                        .put("originalSha256",if(v.isNull(2))JSONObject.NULL else v.getString(2)).put("errorCode",v.getString(3))
                }
                val v=if(existing!=null){
                    if(existing.getString("state")=="FAILED"&&b.optBoolean("retry")){
                        P.require(existing.getString("errorCode") in setOf("UNAVAILABLE","RESOURCE"),
                            "STALE","Only a transient failed original may retry the retained revision")
                        requireVerificationCapacity(db)
                        db.execSQL("UPDATE verification SET state='PENDING',error='',updated=? WHERE id=?",arrayOf(System.currentTimeMillis(),existing.getString("verificationId")))
                        existing.put("state","PENDING").put("errorCode","")
                    }
                    existing
                }else{
                    val id=UUID.randomUUID().toString()
                    requireVerificationCapacity(db)
                    db.execSQL("INSERT INTO verification(id,inventory_id,ordinal,state,updated) VALUES(?,?,?,'PENDING',?)",
                        arrayOf(id,i.id,e.ordinal,System.currentTimeMillis()))
                    JSONObject().put("verificationId",id).put("state","PENDING").put("originalSha256",JSONObject.NULL)
                }
                db.setTransactionSuccessful();v.put("assetId",e.id).put("sourceRevision",e.revision)
            }finally{db.endTransaction()}
        }
        if(result.getString("state") in setOf("PENDING","VERIFYING"))schedule(c)
        return JSONObject().put("verification",result)
    }
    /** One provider page and its next-folder position commit together. On
     * interruption, the uncommitted page is read again, never skipped. */
    private fun cloudBoundary(folder:String,rows:JSONArray):String{
        val basic=NexusCloudPlaybackCursor.providerFingerprint(folder,rows)
        val checksums=JSONArray()
        for(n in 0 until rows.length())checksums.put(rows.getJSONObject(n).optString("md5"))
        return P.digest(basic+":"+P.canonical(checksums))
    }
    private fun deviceBoundary(page:NexusCorpusDevice.Page):String=P.digest(P.canonical(JSONArray(page.entries.map{
        JSONArray().put(it.id).put(it.name).put(it.mime).put(it.bytes).put(it.modified)
    })))
    private fun scanPage(c:Context,db:SQLiteDatabase,i:Inventory,stop:()->Boolean):Boolean{
        val p=partner(i);val s=scope(c,p,i)
        val folder=db.rawQuery("SELECT id,path,page,boundary FROM folders WHERE inventory_id=? AND complete=0 ORDER BY id LIMIT 1",arrayOf(i.id)).use{
            if(!it.moveToFirst())null else Folder(it.getLong(0),it.getString(1),it.getInt(2),it.getString(3))
        }
        if(folder==null){
            db.execSQL("UPDATE inventory SET state='READY',error='' WHERE id=? AND state IN ('PENDING','SCANNING')",arrayOf(i.id));return false
        }
        if(s.kind=="device-tree")return scanDevicePage(c,db,i,s,folder,stop)
        P.require(folder.page in 1..100000&&P.inside(s.root,folder.path),"INTEGRITY","Invalid provider traversal continuation")
        val client=FgTeraboxClient.forScope(c,s.account);client.requireScope(s.account)
        if(folder.page>1){
            P.require(P.sha.matches(folder.boundary),"STALE","Retained traversal has no previous page receipt")
            val previous=client.listPage(folder.path,folder.page-1)
            P.require(cloudBoundary(folder.path,previous)==folder.boundary,"STALE","Cloud directory changed at the retained traversal boundary; begin a new inventory")
        }
        val rows=client.listPage(folder.path,folder.page)
        val boundary=cloudBoundary(folder.path,rows)
        P.require(rows.length()==0||boundary!=folder.boundary,"STALE","Provider repeated the previous directory page")
        client.requireScope(s.account)
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException()
        P.require(rows.length()<=PROVIDER_PAGE,"INTEGRITY","Provider returned an oversized directory page")
        db.beginTransaction()
        try{
            val current=get(db,i.id);scope(c,p,current)
            P.require(current.state in setOf("PENDING","SCANNING"),"REVOKED","Inventory cancelled")
            var ordinal=current.count
            var folderCount=db.rawQuery("SELECT COUNT(*) FROM folders WHERE inventory_id=?",arrayOf(i.id)).use{it.moveToFirst();it.getLong(0)}
            for(n in 0 until rows.length()){
                if(stop())throw InterruptedIOException()
                val raw=rows.getJSONObject(n);val path=P.root(raw.getString("path"))
                P.require(P.inside(s.root,path)&&path.substringBeforeLast('/').ifEmpty{"/"}==folder.path,"INTEGRITY","Provider returned an out-of-scope directory entry")
                if(raw.optInt("isdir")!=0){
                    P.require(folderCount++<MAX_FOLDERS,"RESOURCE","Folder budget exceeded")
                    // Repeated paths indicate page drift or provider loops;
                    // fail explicitly rather than falsely finish a collection.
                    db.execSQL("INSERT INTO folders(inventory_id,path) VALUES(?,?)",arrayOf(i.id,path))
                }else{
                    P.require(ordinal<MAX_ENTRIES,"RESOURCE","Inventory entry budget exceeded")
                    val fsId=raw.optLong("fs_id",-1);val bytes=raw.optLong("size",-1)
                    P.require(fsId>0&&bytes>=0,"INTEGRITY","Provider entry lacks stable identity or extent")
                    val md5=raw.optString("md5").lowercase(java.util.Locale.ROOT).takeIf{it.matches(Regex("^[0-9a-f]{32}$"))}.orEmpty()
                    val mime=NexusRegistry.canonicalComicMime(path.substringAfterLast('/'),FgTeraboxClient.mime(path))
                    val id="terabox:"+P.digest(s.account)+":"+fsId
                    val revision=P.digest(id+":"+bytes+":"+md5+":"+raw.optLong("server_mtime",-1)+":"+path)
                    db.execSQL("INSERT INTO inventory_entries VALUES(?,?,?,?,?,?,?,?,?,?,?)",arrayOf(i.id,ordinal,id,fsId,path,bytes,md5,mime,revision,path.substringAfterLast('/'),raw.optLong("server_mtime",-1)))
                    ordinal++
                }
            }
            P.require(c.filesDir.usableSpace>64L*1024*1024,"RESOURCE","Inventory storage budget exhausted")
            db.execSQL("UPDATE folders SET page=?,complete=?,boundary=? WHERE id=? AND inventory_id=?",arrayOf(folder.page+1,if(rows.length()<PROVIDER_PAGE)1 else 0,boundary,folder.id,i.id))
            db.execSQL("UPDATE inventory SET state='SCANNING',next_ordinal=?,error='' WHERE id=?",arrayOf(ordinal,i.id))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }
    private fun scanDevicePage(c:Context,db:SQLiteDatabase,i:Inventory,s:NexusCorpusConsent.Scope,
                               folder:Folder,stop:()->Boolean):Boolean{
        if(folder.page>1){
            P.require(P.sha.matches(folder.boundary),"STALE","Retained traversal has no previous page receipt")
            val previous=NexusCorpusDevice.children(c,s.root,folder.path,folder.page-1,PROVIDER_PAGE,stop)
            P.require(deviceBoundary(previous)==folder.boundary,"STALE","Device directory changed at the retained traversal boundary; begin a new inventory")
        }
        val page=NexusCorpusDevice.children(c,s.root,folder.path,folder.page,PROVIDER_PAGE,stop)
        val boundary=deviceBoundary(page)
        P.require(page.entries.isEmpty()||boundary!=folder.boundary,"STALE","Device provider repeated the previous directory page")
        db.beginTransaction()
        try{
            val current=get(db,i.id);scope(c,partner(i),current)
            P.require(current.state in setOf("PENDING","SCANNING"),"REVOKED","Inventory cancelled")
            var ordinal=current.count
            var folderCount=db.rawQuery("SELECT COUNT(*) FROM folders WHERE inventory_id=?",arrayOf(i.id)).use{it.moveToFirst();it.getLong(0)}
            for(e in page.entries){
                if(stop())throw InterruptedIOException()
                if(e.directory){
                    P.require(folderCount++<MAX_FOLDERS,"RESOURCE","Folder budget exceeded")
                    db.execSQL("INSERT INTO folders(inventory_id,path) VALUES(?,?)",arrayOf(i.id,e.id))
                }else{
                    P.require(ordinal<MAX_ENTRIES,"RESOURCE","Inventory entry budget exceeded")
                    db.execSQL("INSERT INTO inventory_entries VALUES(?,?,?,?,?,?,?,?,?,?,?)",arrayOf(i.id,ordinal,
                        NexusCorpusDevice.assetId(s.root,e.id),0L,e.id,e.bytes,"",e.mime,
                        NexusCorpusDevice.revision(s.root,e),e.name,e.modified))
                    ordinal++
                }
            }
            P.require(c.filesDir.usableSpace>64L*1024*1024,"RESOURCE","Inventory storage budget exhausted")
            db.execSQL("UPDATE folders SET page=?,complete=?,boundary=? WHERE id=? AND inventory_id=?",arrayOf(folder.page+1,if(page.more)0 else 1,boundary,folder.id,i.id))
            db.execSQL("UPDATE inventory SET state='SCANNING',next_ordinal=?,error='' WHERE id=?",arrayOf(ordinal,i.id))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }
    private fun verifyOne(c:Context,db:SQLiteDatabase,stop:()->Boolean):Boolean{
        val pending=db.rawQuery("SELECT id,inventory_id,ordinal FROM verification WHERE state IN ('PENDING','VERIFYING') ORDER BY updated,id LIMIT 1",null).use{
            if(!it.moveToFirst())null else Triple(it.getString(0),it.getString(1),it.getLong(2))
        }?:return false
        try{
            val i=get(db,pending.second);val p=partner(i);val s=scope(c,p,i)
            val e=db.rawQuery("SELECT "+ENTRY_COLUMNS+" FROM inventory_entries WHERE inventory_id=? AND ordinal=?",arrayOf(i.id,pending.third.toString())).use{
                P.require(it.moveToFirst(),"UNAVAILABLE","Selected inventory original no longer retained");entry(it)
            }
            db.execSQL("UPDATE verification SET state='VERIFYING',updated=? WHERE id=?",arrayOf(System.currentTimeMillis(),pending.first))
            var lastCheck=0L
            val stopped={
                if(stop()||Thread.currentThread().isInterrupted)true
                else if(System.currentTimeMillis()-lastCheck>=500){
                    lastCheck=System.currentTimeMillis()
                    runCatching{scope(c,p,get(db,i.id))}.isFailure
                }else false
            }
            val sha=if(s.kind=="device-tree"){
                NexusCorpusDevice.verify(c,s.root,e.path,e.revision,stopped)
            }else{
                val remote=NexusCloudOperations.inspect(c,s.account,e.path)
                P.require(P.inside(s.root,e.path)&&remote.fsId==e.fsId&&remote.bytes==e.bytes&&remote.md5==e.md5,
                    "STALE","Original changed since provider enumeration")
                val uri=FgTeraboxDocumentsProvider.uriForAccount(s.account,e.path,e.bytes)
                val registry=NexusRegistry(c)
                val binding=registry.remote(s.account,e.fsId)
                val existing=if(binding!=null&&binding.path==e.path&&binding.length==e.bytes&&binding.md5==e.md5&&
                    registry.verifiedCloudLocations(binding.sha256).any{it.account==s.account&&it.fsId==e.fsId})binding.sha256 else null
                existing?:NexusCloudIdentity.verifySelected(c,uri,e.path.substringAfterLast('/'),e.mime,remote,stopped){_,_->}.sha256
            }
            scope(c,p,get(db,i.id));P.require(!stop(),"REVOKED","Verification interrupted")
            db.execSQL("UPDATE verification SET state='READY',sha=?,error='',updated=? WHERE id=?",arrayOf(sha,System.currentTimeMillis(),pending.first))
        }catch(e:Exception){
            val interrupted=e is InterruptedIOException||stop()
            db.execSQL("UPDATE verification SET state=?,error=?,updated=? WHERE id=?",
                arrayOf(if(interrupted)"PENDING" else "FAILED",if(e is NexusCorpusProtocol.Denied)e.code else "UNAVAILABLE",System.currentTimeMillis(),pending.first))
            if(interrupted)return true
        }
        return true
    }
    fun drain(c:Context,stop:()->Boolean):Boolean{
        if(!worker.compareAndSet(false,true))return true
        try{return Journal(c).use{h->
            val db=h.writableDatabase
            db.delete("inventory","expires<=?",arrayOf(System.currentTimeMillis().toString()))
            // Bound each OS invocation; selected verification has precedence
            // over further folder enumeration and never copies a cloud file.
            repeat(32){
                if(stop())return@use true
                if(verifyOne(c,db,stop))return@repeat
                val i=db.rawQuery("SELECT "+COLUMNS+" FROM inventory WHERE state IN ('PENDING','SCANNING') ORDER BY created,id LIMIT 1",null).use{
                    if(it.moveToFirst())inventory(it)else null
                }?:return@use false
                try{scanPage(c,db,i,stop)}catch(e:Exception){
                    if(e is InterruptedIOException||stop())return@use true
                    db.execSQL("UPDATE inventory SET state='FAILED',error=? WHERE id=? AND state IN ('PENDING','SCANNING')",
                        arrayOf(if(e is NexusCorpusProtocol.Denied)e.code else if(e is android.database.sqlite.SQLiteConstraintException)"INTEGRITY" else "UNAVAILABLE",i.id))
                }
            }
            true
        }}finally{worker.set(false)}
    }
}
