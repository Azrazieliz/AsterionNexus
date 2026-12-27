package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.asterion.nexus.NexusCloudPublication
import com.asterion.nexus.NexusComicIntake
import com.asterion.nexus.NexusLegacyBookOriginal
import com.asterion.nexus.NexusSavedOriginal
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusOriginalStore
import com.asterion.nexus.NexusPublicationFolders
import com.asterion.nexus.NexusRegistry
import com.openlocal.office.core.FgTeraboxClient
import java.io.File
import java.io.FilterInputStream
import java.util.UUID
import java.util.concurrent.CancellationException

/** ChapterQueue owns authorization and the accepted edition. Registry owns
 * verified bytes. NDU is the only uploader and the only source of a remote
 * receipt. A new title revision keeps prior receipts instead of rewriting
 * what an earlier archive consisted of or where it was sent. */
internal object ChapterPublication {
    const val KIND="downloader/comic-selection"
    private const val CATEGORY="comics"
    const val MISSING="Open Library to connect or resume uploads."
    const val STORAGE_WAIT="Waiting for original Library storage. Cached comic pages are unchanged."
    const val STORAGE_RETRY="Library storage temporarily unavailable; comic acquisition will retry."
    const val STORAGE_MAPPING="Original comic folder requires verification; cached pages are unchanged."
    class StorageIssue(message:String,cause:Throwable):java.io.IOException(message,cause)

    private val digest=Regex("[0-9a-f]{64}")
    data class Edition(val key:String,val source:String,val scope:String,val path:String,val folder:Long,
        val sha:String,val bytes:Long,val signature:String,val name:String,val uri:String,val location:Long,
        val verified:Long)
    fun install(db:SQLiteDatabase){
        db.execSQL("ALTER TABLE tasks ADD COLUMN edition TEXT")
        db.execSQL("ALTER TABLE tasks ADD COLUMN publication_checked INTEGER NOT NULL DEFAULT 0")
        db.execSQL("""CREATE TABLE comic_editions(
            request TEXT PRIMARY KEY, task INTEGER NOT NULL, source_key TEXT NOT NULL, upload_scope TEXT,
            destination TEXT,folder_id INTEGER NOT NULL DEFAULT 0,sha TEXT,bytes INTEGER NOT NULL DEFAULT 0,
            signature TEXT,display TEXT,uri TEXT,location INTEGER NOT NULL DEFAULT 0,verified INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE INDEX comic_publication_job ON comic_editions(uri,upload_scope,display,folder_id)")
        db.execSQL("CREATE INDEX comic_publication_history ON comic_editions(task,uri,source_key)")
        db.execSQL("CREATE INDEX comic_publication_recovery ON tasks(state,publication_checked,id)")
    }

    private fun read(db:SQLiteDatabase,id:Long):Edition?=db.rawQuery("""SELECT e.request,e.source_key,
        e.upload_scope,e.destination,e.folder_id,e.sha,e.bytes,e.signature,e.display,e.uri,e.location,e.verified
        FROM tasks t JOIN comic_editions e ON e.request=t.edition AND e.task=t.id WHERE t.id=?""",
        arrayOf(id.toString())).use{c->
        if(c.moveToFirst())Edition(c.getString(0),c.getString(1),c.getString(2).orEmpty(),c.getString(3).orEmpty(),
            c.getLong(4),c.getString(5).orEmpty(),c.getLong(6),c.getString(7).orEmpty(),c.getString(8).orEmpty(),
            c.getString(9).orEmpty(),c.getLong(10),c.getLong(11))else null
    }

    /** Caller holds the queue writer. Only a fresh explicit choice or
     * manual retry can establish a previously missing upload binding. */
    fun select(app:Context,db:SQLiteDatabase,id:Long,address:String,fresh:Boolean,explicit:Boolean,
               reuseUnfinished:Boolean=false):Boolean{
        val prior=read(db,id)
        val source=NexusOriginalStore.sourceKey(address)
        check(prior==null||prior.source==source)
        val selected=if(explicit&&prior?.scope.isNullOrEmpty())NexusCloudPublication.acquisitionDestination(app,CATEGORY) else null
        if(prior!=null&&(!fresh||prior.verified==0L&&(reuseUnfinished||prior.sha.isNotBlank()))){
            if(selected!=null)db.execSQL("""UPDATE comic_editions SET upload_scope=?,destination=?
                WHERE request=? AND upload_scope IS NULL AND folder_id=0 AND sha IS NULL""",
                arrayOf(selected.first,selected.second,prior.key))
            return prior.uri.isNotBlank()&&prior.verified==0L
        }
        val key="comic-selection:"+UUID.randomUUID()
        db.insertOrThrow("comic_editions",null,ContentValues().apply{
            put("request",key);put("task",id);put("source_key",source)
            if(prior!=null&&prior.scope.isNotBlank()){
                put("upload_scope",prior.scope)
                if(prior.path.isNotBlank())put("destination",prior.path)
                put("folder_id",prior.folder)
            }else if(selected!=null){
                put("upload_scope",selected.first);put("destination",selected.second)
            }
        })
        check(db.update("tasks",ContentValues().apply{put("edition",key);put("publication_checked",0L)},
            "id=? AND url=?",arrayOf(id.toString(),address))==1)
        return false
    }

    fun target(db:ChapterQueue,task:ChapterTask):Edition {
        val e=read(db.readableDatabase,task.id)
        check(e!=null&&e.scope.isNotBlank()){MISSING}
        check(e.key==task.edition&&e.source==NexusOriginalStore.sourceKey(task.url)&&e.verified==0L&&db.stillWorking(task)){
            "Comic owner or edition changed"
        }
        return e
    }
    /** No new publisher bytes until the original authorized upload account
     * and the actual non-root folder have been rechecked. */
    fun bindDestination(app:Context,db:ChapterQueue,task:ChapterTask,e:Edition):Edition=try{
        bindExactDestination(app,db,task,e)
    }catch(error:java.util.concurrent.CancellationException){throw error}
    catch(error:InterruptedException){throw error}
    catch(error:Exception){
        val owner=com.openlocal.office.core.FgPermanentStorage.current(app)
        val message=when{
            owner==null||owner.upload!=e.scope||owner.paused||owner.expired->STORAGE_WAIT
            error is com.asterion.nexus.DestinationMappingRequired||error is IllegalStateException||error is IllegalArgumentException->STORAGE_MAPPING
            else->STORAGE_RETRY
        }
        throw StorageIssue(message,error)
    }
    private fun bindExactDestination(app:Context,db:ChapterQueue,task:ChapterTask,e:Edition):Edition{
        check(NduSettings.configured(app)){"Waiting for the original destination."}
        val account=NduSettings.uploadAccounts(app).singleOrNull{it.scope==e.scope}
            ?:error("Waiting for the original destination.")
        check(NduSettings.stillAuthorized(app,account)){"Waiting for the original destination."}
        val client=FgTeraboxClient.forScope(app,account.browserScope)
        val selected=e.path.ifBlank{NexusPublicationFolders.resolveForAccount(app,account,CATEGORY)}
        val (path,id)=NexusPublicationFolders.requireIdentity(client,account.browserScope,selected,
            e.folder.takeIf{it>0})
        check(NduSettings.stillAuthorized(app,account)){"Waiting for the original destination."}
        val sql=db.writableDatabase
        sql.beginTransactionNonExclusive()
        try{
            check(target(db,task)==e){"Comic claim changed"}
            check(sql.update("comic_editions",ContentValues().apply{
                put("destination",path);put("folder_id",id)
            },"request=? AND source_key=? AND upload_scope=? AND folder_id=? AND task=? AND verified=0",
                arrayOf(e.key,e.source,e.scope,e.folder.toString(),task.id.toString()))==1)
            sql.setTransactionSuccessful()
            return e.copy(path=path,folder=id)
        }finally{sql.endTransaction()}
    }

    fun previous(app:Context,db:ChapterQueue,task:ChapterTask):NexusRegistry.Item?{
        val uri=task.savedUri?:return null
        val sha=Uri.parse(uri).lastPathSegment?:return null
        if(!digest.matches(sha)||NexusLibraryProvider.uriFor(app,sha).toString()!=uri)return null
        val registry=NexusRegistry(app)
        val exact=db.readableDatabase.rawQuery("""SELECT location FROM comic_editions WHERE task=?
            AND uri=? AND source_key=? AND sha=? AND location>0 ORDER BY verified DESC LIMIT 1""",
            arrayOf(task.id.toString(),uri,NexusOriginalStore.sourceKey(task.url),sha)).use{
            if(it.moveToFirst())registry.findLocation(it.getLong(0),sha)else null
        }
        return (exact?:registry.findSourceIdentity("nexus-comic","owner",task.url))
            ?.takeIf{it.sha256==sha&&registry.verifyOriginal(it)}
    }

    /** Persist a complete, fsynced, format-checked candidate before intake.
     * Recovery below also covers a kill after Registry committed but before
     * ChapterQueue acquired its location ID. */
    fun seal(db:ChapterQueue,task:ChapterTask,e:Edition,file:File,sha:String,signature:String,name:String):Edition{
        require(e.folder>0&&digest.matches(sha)&&digest.matches(signature)&&file.length()>0)
        val sql=db.writableDatabase
        sql.beginTransactionNonExclusive()
        try{
            check(db.stillWorking(task))
            val saved=e.copy(sha=sha,signature=signature,bytes=file.length(),name=name)
            check(sql.update("comic_editions",ContentValues().apply{
                put("sha",sha);put("signature",signature);put("bytes",saved.bytes);put("display",name)
            },"request=? AND task=? AND folder_id=? AND location=0 AND verified=0",
                arrayOf(e.key,task.id.toString(),e.folder.toString()))==1)
            sql.setTransactionSuccessful()
            return saved
        }finally{sql.endTransaction()}
    }

    fun retained(app:Context,db:ChapterQueue,task:ChapterTask,e:Edition,legacy:File?,stop:()->Boolean):NexusRegistry.Item?{
        if(!digest.matches(e.sha)||!digest.matches(e.signature)||e.bytes<=0||e.folder<=0||e.name.isBlank())return null
        val registry=NexusRegistry(app)
        fun checkActive(){if(stop())throw CancellationException("Comic acquisition paused")}
        checkActive()
        // The queue pins the digest before any move. This also reopens
        // content-addressed bytes from a kill between move and registration.
        NexusComicIntake.adopt(app,db,task,e,stop)?.let{return it}
        // Compatibility only for pre-private-stage, already-sealed candidates.
        // They may be read and copied with both digests checked; never moved.
        val file=legacy?:return null
        if(!file.isFile||file.length()!=e.bytes||ChapterPageBinding.sha256(file,stop)!=e.sha)return null
        val original=object:FilterInputStream(file.inputStream()){
            override fun read():Int{checkActive();return super.read()}
            override fun read(buffer:ByteArray,offset:Int,length:Int):Int{
                checkActive();return super.read(buffer,offset,length)
            }
        }.use{input->registry.ingestForPublication(input,e.name,"application/vnd.comicbook+zip",KIND,e.scope,
            e.key,e.bytes,e.sha)}
        checkActive()
        check(original.sha256==e.sha&&original.length==e.bytes&&registry.verifyOriginal(original)){
            "The retained comic edition could not be reopened"
        }
        return original
    }

    fun commit(app:Context,db:ChapterQueue,task:ChapterTask,item:NexusRegistry.Item):Boolean{
        val sql=db.writableDatabase
        sql.beginTransactionNonExclusive()
        try{
            if(!db.stillWorking(task))return false
            val e=target(db,task)
            require(item.sourceKind==KIND&&item.accountKey==e.scope&&item.sha256==e.sha&&
                item.length==e.bytes&&item.displayName==e.name&&e.folder>0&&item.locationId>0)
            val uri=NexusLibraryProvider.uriFor(app,item.sha256).toString()
            check(sql.update("comic_editions",ContentValues().apply{
                put("location",item.locationId);put("uri",uri)
            },"request=? AND sha=? AND verified=0",arrayOf(e.key,e.sha))==1)
            check(sql.update("tasks",ContentValues().apply{
                put("state","publication_pending");put("progress",99);putNull("error")
                put("saved_uri",uri);put("fingerprint",e.signature)
                put("updated",System.currentTimeMillis());put("publication_checked",0L)
            },"id=? AND edition=? AND lease=? AND state='working'",
                arrayOf(task.id.toString(),e.key,task.lease.toString()))==1)
            sql.setTransactionSuccessful()
        }finally{sql.endTransaction()}
        runCatching{reconcile(app,db,task.id)}
        runCatching{NduCloudScheduler.requestImmediate(app)}
        return true
    }

    /** A check is tied to the selected completed archive, not another
     * edition of that title, or another publication of the same bytes. */
    fun evidence(app:Context,db:ChapterQueue,task:ChapterTask):NexusSavedOriginal.Evidence{
        val saved=task.savedUri?:return NexusSavedOriginal.unavailable
        if(task.state!="done"||!db.readableDatabase.rawQuery("""SELECT 1 FROM tasks
            WHERE id=? AND url=? AND state='done' AND saved_uri=? AND lease=? AND updated=?
            AND COALESCE(edition,'')=? AND COALESCE(fingerprint,'')=?""",
            arrayOf(task.id.toString(),task.url,saved,task.lease.toString(),task.updated.toString(),
                task.edition.orEmpty(),task.fingerprint.orEmpty())).use{it.moveToFirst()})
            throw NexusSavedOriginal.Changed()
        if(task.edition==null)return NexusLegacyBookOriginal.evidence(app,task.url,saved,true)
        val owner=read(db.readableDatabase,task.id)?:return NexusSavedOriginal.unavailable
        if(owner.key!=task.edition||owner.location<=0||owner.verified<=0||
            owner.uri!=saved||!digest.matches(owner.sha)||owner.signature!=task.fingerprint||
            owner.folder<=0||owner.path.isBlank()||owner.scope.isBlank()||
            owner.source!=NexusOriginalStore.sourceKey(task.url)||
            NexusLibraryProvider.uriFor(app,owner.sha).toString()!=saved)
            return NexusSavedOriginal.unavailable
        val registry=NexusRegistry(app)
        val item=registry.findSourceIdentity(KIND,owner.scope,owner.key)?.takeIf{
            it.locationId==owner.location&&it.length==owner.bytes&&it.displayName==owner.name
        }
        return NexusSavedOriginal.registered(app,registry,item,owner.sha,owner.bytes,
            NexusSavedOriginal.Reservation(owner.scope,CATEGORY,owner.path,owner.folder))
    }

    /** Anonymous matching by hash, size, filename or provider is not enough.
     * Existing non-ChapterQueue comic donors retain their own authority. */
    fun allowed(db:ChapterQueue,job:NduCloudQueue.Job):Boolean{
        val folder=job.destinationFolderId?:return true
        return db.readableDatabase.rawQuery("""SELECT e.verified,t.state,t.requested_by,t.sync_enabled,t.followed
            FROM comic_editions e LEFT JOIN tasks t ON t.id=e.task AND t.edition=e.request
            WHERE e.uri=? AND e.upload_scope=? AND e.display=? AND e.folder_id=?""",
            arrayOf(job.uri,job.accountScope,job.name,folder.toString())).use{c->
            var found=false
            while(c.moveToNext()){
                found=true
                if(c.getLong(0)>0L&&job.state=="VERIFY_PENDING"||c.getString(1)=="publication_pending"&&
                    (c.getString(2)=="user"||c.getString(2)=="watch"&&c.getInt(3)==1&&c.getInt(4)==1))
                    return@use true
            }
            !found
        }
    }
    private fun reconcile(app:Context,db:ChapterQueue,id:Long){
        val e=read(db.readableDatabase,id)?:return
        if(e.location<=0||e.folder<=0||e.path.isBlank()||e.scope.isBlank()||
            !digest.matches(e.sha)||e.verified!=0L||e.name.isBlank())return
        val uri=NexusLibraryProvider.uriFor(app,e.sha)
        check(uri.toString()==e.uri)
        val registry=NexusRegistry(app)
        val item=checkNotNull(registry.findSourceIdentity(KIND,e.scope,e.key))
        check(item.locationId==e.location&&item.sha256==e.sha&&item.sourceKind==KIND&&
            item.accountKey==e.scope&&item.displayName==e.name&&item.length==e.bytes)
        val sql=db.writableDatabase
        val condition="""id=? AND edition=? AND saved_uri=? AND state='publication_pending' AND
            (requested_by='user' OR (requested_by='watch' AND followed=1 AND sync_enabled=1))"""
        val args=arrayOf(id.toString(),e.key,e.uri)
        val selected=sql.rawQuery("SELECT url FROM tasks WHERE $condition",args).use{
            if(it.moveToFirst())it.getString(0) else null
        }?:return
        check(NexusOriginalStore.sourceKey(selected)==e.source)
        // If the previous process died just after committing a deduplicated
        // location, retire only the same private candidate, and only while
        // its separately registered original can still be verified.
        runCatching{
            val duplicate=NexusComicIntake.candidate(app,e)
            if(duplicate.isFile&&duplicate.length()==e.bytes&&registry.verifyOriginal(item))duplicate.delete()
        }
        val proof=NduCloudQueue(app).use{queue->
            queue.enqueueScoped(CATEGORY,e.name,uri,e.scope,e.path,e.folder)
            registry.confirmComicObligation(item,e.key)
            queue.receiptForPublication(e.uri,e.scope,CATEGORY,e.name,e.path,e.folder)
        }
        if(!NexusCloudPublication.publicationProven(proof,e.sha,item.length))return
        val accepted=checkNotNull(proof)
        check(accepted.verifiedAt>0&&accepted.fsId>0)
        val observed=NexusSavedOriginal.registered(app,registry,item,e.sha,e.bytes,
            NexusSavedOriginal.Reservation(e.scope,CATEGORY,e.path,e.folder),preferLocal=false)
        val row=observed.publication?:return
        if(observed.state!=NexusSavedOriginal.State.CLOUD_RECEIPT||
            row.fsId!=accepted.fsId||row.path!=accepted.path||row.verifiedAt!=accepted.verifiedAt)return
        sql.beginTransactionNonExclusive()
        try{
            val now=System.currentTimeMillis()
            if(sql.update("tasks",ContentValues().apply{
                put("state","done");put("progress",100);putNull("error");put("last_check",now);put("updated",now)
            },condition,args)!=1)return
            check(sql.update("comic_editions",ContentValues().apply{put("verified",accepted.verifiedAt)},
                "request=? AND verified=0 AND location=?",arrayOf(e.key,e.location.toString()))==1)
            sql.setTransactionSuccessful()
        }finally{sql.endTransaction()}
    }

    fun repair(app:Context,db:ChapterQueue,uri:String?=null,scope:String?=null){
        val filter=if(uri==null)"" else " AND t.saved_uri=? AND e.upload_scope=?"
        val args=if(uri==null)null else arrayOf(uri,checkNotNull(scope))
        val ids=db.readableDatabase.rawQuery("""SELECT t.id FROM tasks t JOIN comic_editions e ON
            t.edition=e.request AND e.task=t.id WHERE t.state='publication_pending'"""+filter+
            " ORDER BY t.publication_checked,t.id LIMIT 48",args).use{c->buildList{while(c.moveToNext())add(c.getLong(0))}}
        for(id in ids){
            if(Thread.currentThread().isInterrupted)return
            try{reconcile(app,db,id)}catch(_:Exception){
                if(Thread.currentThread().isInterrupted)return
            }
            db.writableDatabase.execSQL(
                "UPDATE tasks SET publication_checked=? WHERE id=? AND state='publication_pending'",
                arrayOf(System.currentTimeMillis(),id))
        }
    }
}
