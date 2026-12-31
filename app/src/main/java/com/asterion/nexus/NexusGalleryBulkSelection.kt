package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.File
import java.io.InterruptedIOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Durable leaf-only selection over an issued Gallery projection. Original
 * media is never stored here. Every mutation is fenced by one existing
 * exact per-item organization receipt, allocated before dispatch. */
internal object NexusGalleryBulkSelection{
    data class Ref(val id:String,val scope:String,val folder:String,val selectionKey:String,
                   val snapshot:String,val count:Long,val mode:String?,val state:String,val verified:Long)
    data class Entry(val ordinal:Long,val scope:String,val path:String,val id:Long,val bytes:Long,
                     val modified:Long,val checksum:String?,val receipt:String,val target:String?,val verifiedMd5:String?){
        fun pick()=NexusCloudTreeOrganization.Pick(scope,path,id,false,bytes,modified,checksum)
        fun uri(md5:String?=checksum):Uri=FgTeraboxDocumentsProvider.uriForAccountVersion(scope,path,bytes,id.toString(),modified,md5)
    }
    data class Result(val verified:Long,val total:Long,val state:String,val note:String?)
    private val locks=ConcurrentHashMap<String,Any>()
    private val activeStops=ConcurrentHashMap<String,AtomicBoolean>()
    fun requestStop(id:String){activeStops[id]?.set(true)}
    private fun lock(id:String)=locks.computeIfAbsent(id){Any()}
    private fun dir(c:Context)=File(c.filesDir,"gallery-bulk-selections").apply{check(isDirectory||mkdirs()||isDirectory)}
    private fun file(c:Context,id:String):File{
        require(UUID.fromString(id).toString()==id)
        return File(dir(c),"$id.sqlite")
    }
    private fun db(c:Context,id:String)=SQLiteDatabase.openDatabase(file(c,id).path,null,SQLiteDatabase.OPEN_READWRITE)
    private fun active(stop:AtomicBoolean?=null){
        if(stop?.get()==true||Thread.currentThread().isInterrupted)throw InterruptedIOException("Bulk selection stopped")
    }
    private fun prefs(c:Context)=c.getSharedPreferences("nexus_gallery_bulk_selection",Context.MODE_PRIVATE)
    fun activeId(c:Context,selectionKey:String)=prefs(c).getString(selectionKey,null)
    private fun pendingKey(scope:String,folder:String)="pending:"+NexusCorpusProtocol.digest(scope+"\u0000"+folder)
    fun pendingId(c:Context,scope:String,folder:String)=prefs(c).getString(pendingKey(scope,folder),null)
    fun activate(c:Context,ref:Ref){check(prefs(c).edit().putString(ref.selectionKey,ref.id).commit())}
    private fun read(db:SQLiteDatabase,id:String):Ref=db.rawQuery(
        "SELECT scope,folder,selection_key,snapshot,count,mode,state,verified FROM binding",null).use{
        check(it.moveToFirst());Ref(id,it.getString(0),it.getString(1),it.getString(2),it.getString(3),
            it.getLong(4),it.getString(5),it.getString(6),it.getLong(7))
    }
    fun resume(c:Context,id:String,scope:String,folder:String,selectionKey:String):Ref?=try{
        db(c,id).use{read(it,id).takeIf{r->r.scope==scope&&r.folder==folder&&r.selectionKey==selectionKey}}
    }catch(_:Exception){null}
    fun resumePending(c:Context,id:String,scope:String,folder:String):Ref?=try{
        db(c,id).use{db->
            val ref=read(db,id)
            if(ref.scope!=scope||ref.folder!=folder)return@use null
            if(ref.state in setOf("AUTHORIZED","RUNNING","PAUSED","COMPLETE"))ref
            else{
                // Crash between saving the pending route and recording
                // authorization: no remote request was sent.
                if(pendingId(c,scope,folder)==id)prefs(c).edit().remove(pendingKey(scope,folder)).commit()
                null
            }
        }
    }catch(_:Exception){null}
    class MixedFolder:IllegalStateException("Selected inventory also contains physical folders")
    fun create(c:Context,scope:String,folder:String,selectionKey:String,snapshot:String,filename:String,requireLeafOnly:Boolean=false,
               readPage:((String)->Pair<List<com.openlocal.office.core.FgTeraboxSearchIndex.HomeMedia>,String?>)?=null):Ref{
        val id=UUID.randomUUID().toString();val target=file(c,id)
        try{
            SQLiteDatabase.openOrCreateDatabase(target,null).use{db->
                db.execSQL("CREATE TABLE binding(scope TEXT NOT NULL,folder TEXT NOT NULL,selection_key TEXT NOT NULL,snapshot TEXT NOT NULL,count INTEGER NOT NULL,mode TEXT,destination TEXT,destination_id INTEGER,state TEXT NOT NULL,verified INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE items(ordinal INTEGER PRIMARY KEY,path TEXT NOT NULL UNIQUE,object_id INTEGER NOT NULL UNIQUE,bytes INTEGER NOT NULL,modified INTEGER NOT NULL,checksum TEXT,version TEXT NOT NULL UNIQUE,receipt TEXT NOT NULL UNIQUE,selected INTEGER NOT NULL DEFAULT 1,target TEXT,target_fold TEXT UNIQUE,verified_md5 TEXT,done INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE INDEX pending ON items(selected,done,ordinal)")
                db.execSQL("INSERT INTO binding VALUES(?,?,?,?,0,NULL,NULL,NULL,'BUILDING',0)",arrayOf(scope,folder,selectionKey,snapshot))
                val query=NexusCloudFilenameQuery(filename)
                var cursor:String?=snapshot;var count=0L
                do{
                    active();val currentCursor=checkNotNull(cursor)
                    val page=readPage?.invoke(currentCursor)?:NexusGalleryProjection.read(c,scope,folder,currentCursor,256).let{it.rows to it.nextAfter}
                    db.beginTransaction()
                    try{
                        for(row in page.first){
                            if(!query.matches(row.name))continue
                            if(row.kind=="folder"){
                                if(requireLeafOnly)throw MixedFolder()
                                continue
                            }
                            val fsId=row.objectId.toLongOrNull()?.takeIf{it>0}?:error("Index is missing an exact selected object identity")
                            require(row.size>=0&&row.modified>0&&row.scope==scope){"Index is missing an exact selected original revision"}
                            val checksum=row.checksum?.takeIf{it.matches(Regex("[0-9a-f]{32}"))}
                            check(row.checksum.isNullOrEmpty()||checksum!=null)
                            val version="$scope:${row.path}:${row.objectId}:${row.size}:${row.modified}"+(checksum?.let{":$it"}?:"")
                            db.execSQL("INSERT INTO items(path,object_id,bytes,modified,checksum,version,receipt) VALUES(?,?,?,?,?,?,?)",
                                arrayOf(row.path,fsId,row.size,row.modified,checksum,version,UUID.randomUUID().toString()))
                            count=Math.addExact(count,1)
                        }
                        db.setTransactionSuccessful()
                    }finally{db.endTransaction()}
                    cursor=page.second
                }while(cursor!=null)
                check(count>0){"No matching original files"}
                db.execSQL("UPDATE binding SET count=?,state='SELECTED'",arrayOf(count))
                return read(db,id)
            }
        }catch(e:Throwable){SQLiteDatabase.deleteDatabase(target);throw e}
    }
    fun current(c:Context,ref:Ref):Ref=db(c,ref.id).use{read(it,ref.id)}
    fun selectedVisible(c:Context,ref:Ref,versions:List<String>):Set<String>{
        if(versions.isEmpty())return emptySet()
        return db(c,ref.id).use{db->
            buildSet{
                for(batch in versions.chunked(256))db.rawQuery("SELECT version FROM items WHERE selected=1 AND version IN ("+
                    batch.joinToString(","){"?"}+")",batch.toTypedArray()).use{r->while(r.moveToNext())add(r.getString(0))}
            }
        }
    }
    fun toggle(c:Context,ref:Ref,version:String):Ref=synchronized(lock(ref.id)){
        db(c,ref.id).use{db->
            db.beginTransaction()
            try{
                check(read(db,ref.id).state=="SELECTED"){"An authorized operation cannot change its selection"}
                val selected=db.rawQuery("SELECT selected FROM items WHERE version=?",arrayOf(version)).use{
                    check(it.moveToFirst()){"Original is not part of this issued selection"};it.getInt(0)==1
                }
                db.execSQL("UPDATE items SET selected=? WHERE version=?",arrayOf(if(selected)0 else 1,version))
                db.execSQL("UPDATE binding SET count=count+?",arrayOf(if(selected)-1 else 1))
                val result=read(db,ref.id);db.setTransactionSuccessful();result
            }finally{db.endTransaction()}
        }
    }
    fun clear(c:Context,ref:Ref)=synchronized(lock(ref.id)){
        val current=db(c,ref.id).use{read(it,ref.id)}
        if(current.state in setOf("AUTHORIZED","RUNNING","PAUSED"))return@synchronized
        val prefs=prefs(c);val editor=prefs.edit()
        if(prefs.getString(ref.selectionKey,null)==ref.id)editor.remove(ref.selectionKey)
        if(pendingId(c,ref.scope,ref.folder)==ref.id)editor.remove(pendingKey(ref.scope,ref.folder))
        editor.commit()
        SQLiteDatabase.deleteDatabase(file(c,ref.id))
    }
    private fun row(r:android.database.Cursor,scope:String)=Entry(r.getLong(0),scope,r.getString(1),r.getLong(2),
        r.getLong(3),r.getLong(4),r.getString(5),r.getString(6),r.getString(7),r.getString(8))
    private fun rows(db:SQLiteDatabase,scope:String,after:Long,limit:Int,pendingOnly:Boolean=false):List<Entry> =
        db.rawQuery("SELECT ordinal,path,object_id,bytes,modified,checksum,receipt,target,verified_md5 FROM items WHERE selected=1 AND ordinal>? "+
            (if(pendingOnly)"AND done=0 "else "")+"ORDER BY ordinal LIMIT ?",arrayOf(after.toString(),limit.toString())).use{r->
            buildList{while(r.moveToNext())add(row(r,scope))}
        }
    /** Preflight every target or exact Delete original in bounded pages
     * before presenting the final confirmation. Folded target uniqueness
     * is enforced by SQLite, not a process-wide HashSet. */
    fun prepare(c:Context,ref:Ref,mode:String,destination:String?,stop:AtomicBoolean,progress:(String)->Unit):Ref=synchronized(lock(ref.id)){
        require(mode in setOf("Copy","Move","Delete"))
        db(c,ref.id).use{db->
            val current=read(db,ref.id)
            check(current.state in setOf("SELECTED","PREPARING","PREPARED")&&current.count>0)
            val client=FgTeraboxClient.forScope(c,current.scope)
            val destinationId=if(mode=="Delete")null else client.directoryIdentity(current.scope,checkNotNull(destination))
            db.execSQL("UPDATE binding SET mode=?,destination=?,destination_id=?,state='PREPARING',verified=0",arrayOf(mode,destination,destinationId))
            db.execSQL("UPDATE items SET target=NULL,target_fold=NULL,verified_md5=NULL,done=0")
            try{
            var after=0L;var count=0L
            while(true){
                active(stop)
                val page=rows(db,current.scope,after,256)
                if(page.isEmpty())break
                val checks=page.map{item->
                    active(stop)
                    if(mode=="Delete"){
                        val verified=NexusCloudOperations.inspectSelected(c,item.uri())
                        check(verified.fsId==item.id&&verified.bytes==item.bytes&&verified.path==item.path&&
                            verified.md5.isNotEmpty()&&(item.checksum==null||item.checksum==verified.md5)){"Selected original changed"}
                        verified.md5
                    }else NexusCloudTreeOrganization.targets(listOf(item.pick()),checkNotNull(destination),null).single()
                }
                active(stop)
                db.beginTransaction()
                try{
                    for((index,item) in page.withIndex()){
                        val proof=checks[index]
                        if(mode=="Delete")db.execSQL("UPDATE items SET verified_md5=? WHERE ordinal=?",arrayOf(proof,item.ordinal))
                        else try{db.execSQL("UPDATE items SET target=?,target_fold=? WHERE ordinal=?",
                            arrayOf(proof,NexusCloudTreeOrganization.fold(proof),item.ordinal))}
                        catch(_:android.database.sqlite.SQLiteConstraintException){error("Selected filenames collide in the destination")}
                    }
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
                after=page.last().ordinal;count+=page.size
                progress("Checked $count / ${current.count} selected originals")
            }
            check(count==current.count)
            if(mode!="Delete"){
                NexusOrganizationListing.walk(c,client,current.scope,checkNotNull(destination),stop::get,
                    destinationId,refresh=true){_,child->
                    check(!db.rawQuery("SELECT 1 FROM items WHERE selected=1 AND target_fold=? LIMIT 1",
                        arrayOf(NexusCloudTreeOrganization.fold(child.path))).use{it.moveToFirst()}){"Destination already contains a selected filename"}
                }
            }
            db.execSQL("UPDATE binding SET state='PREPARED'")
            read(db,ref.id)
            }catch(failure:Throwable){
                db.execSQL("UPDATE binding SET state='SELECTED',mode=NULL,destination=NULL,destination_id=NULL")
                throw failure
            }
        }
    }
    fun cancelPreparation(c:Context,ref:Ref):Ref=synchronized(lock(ref.id)){
        db(c,ref.id).use{db->
            if(read(db,ref.id).state=="PREPARED")
                db.execSQL("UPDATE binding SET state='SELECTED',mode=NULL,destination=NULL,destination_id=NULL")
            read(db,ref.id)
        }
    }
    fun authorize(c:Context,ref:Ref):Ref=synchronized(lock(ref.id)){
        db(c,ref.id).use{db->
            check(read(db,ref.id).state=="PREPARED")
            val previous=pendingId(c,ref.scope,ref.folder)
            check(previous==null||previous==ref.id){"Resume the earlier authorized operation first"}
            check(prefs(c).edit().putString(pendingKey(ref.scope,ref.folder),ref.id).commit())
            db.execSQL("UPDATE binding SET state='AUTHORIZED'")
            read(db,ref.id)
        }
    }
    /** Stop only the unsent remainder. Independent exact receipts for
     * already submitted items remain intact and reconcile normally. */
    fun cancelRemaining(c:Context,ref:Ref):Ref=synchronized(lock(ref.id)){
        db(c,ref.id).use{db->
            val current=read(db,ref.id)
            if(current.state!="COMPLETE"){
                check(current.state in setOf("AUTHORIZED","RUNNING","PAUSED"))
                db.execSQL("UPDATE binding SET state='CANCELLED'")
            }
            val result=read(db,ref.id)
            val prefs=prefs(c);val editor=prefs.edit()
            if(prefs.getString(ref.selectionKey,null)==ref.id)editor.remove(ref.selectionKey)
            if(pendingId(c,ref.scope,ref.folder)==ref.id)editor.remove(pendingKey(ref.scope,ref.folder))
            editor.commit()
            result
        }
    }

    fun execute(c:Context,ref:Ref,stop:AtomicBoolean,progress:(String)->Unit):Result=synchronized(lock(ref.id)){
        activeStops[ref.id]=stop
        try{
        db(c,ref.id).use{db->
            val current=read(db,ref.id)
            check(current.state in setOf("AUTHORIZED","RUNNING","PAUSED","COMPLETE"))
            if(current.state=="COMPLETE")return@synchronized Result(current.verified,current.count,current.state,null)
            val mode=checkNotNull(current.mode)
            val destinationId=db.rawQuery("SELECT destination_id FROM binding",null).use{
                check(it.moveToFirst());if(it.isNull(0))null else it.getLong(0)
            }
            db.execSQL("UPDATE binding SET state='RUNNING'")
            var verified=current.verified
            var note:String?=null
            while(!stop.get()){
                val item=rows(db,current.scope,0,1,true).singleOrNull()?:break
                progress("Verified $verified / ${current.count}\nChecking "+item.path)
                try{
                    val complete=if(mode=="Delete"){
                        val md5=checkNotNull(item.verifiedMd5)
                        NexusCloudOperations.deleteSelected(c,item.uri(md5),
                            NexusCloudOperations.Remote(item.scope,item.id,item.path,item.bytes,md5),item.receipt).state=="DELETED"
                    }else NexusCloudTreeOrganization.perform(c,item.pick(),checkNotNull(item.target),mode=="Copy",stop,
                        item.receipt,destinationId).getString("state")=="COMPLETED"
                    if(!complete){note="Operation outcome is unresolved or not applied; later originals were not submitted.";break}
                    db.beginTransaction()
                    try{
                        db.execSQL("UPDATE items SET done=1 WHERE ordinal=? AND done=0",arrayOf(item.ordinal))
                        db.execSQL("UPDATE binding SET verified=verified+1")
                        db.setTransactionSuccessful()
                    }finally{db.endTransaction()}
                    verified++
                }catch(e:Exception){note=if(stop.get())"Paused before the next original" else e.message?:"Operation incomplete";break}
            }
            val state=if(verified==current.count)"COMPLETE" else "PAUSED"
            db.execSQL("UPDATE binding SET state=?",arrayOf(state))
            Result(verified,current.count,state,note)
        }
        }finally{activeStops.remove(ref.id,stop)}
    }
}
