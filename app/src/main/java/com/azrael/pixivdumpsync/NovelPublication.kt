package com.azrael.pixivdumpsync

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.asterion.nexus.NexusCloudPublication
import com.asterion.nexus.NexusLegacyBookOriginal
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusOriginalStore
import com.asterion.nexus.NexusPublicationFolders
import com.asterion.nexus.NexusRegistry
import com.asterion.nexus.NexusSavedOriginal
import com.asterion.nexus.NexusSavedOriginalAccess
import com.openlocal.office.core.FgTeraboxClient
import java.io.File
import java.io.FilterInputStream
import java.util.concurrent.CancellationException

/** An admission is a particular choice of series and destination. A later
 * reconnect, settings change, matching title or digest is not a new grant.
 * A Sync revision replaces the saved reference only after its own readback. */
internal object NovelPublication {
    const val LOCAL="device-novel"
    const val KIND="downloader/novel-selection"
    const val MIME="application/epub+zip"
    private const val CATEGORY="books"
    private val digest=Regex("[0-9a-f]{64}")

    fun install(db:SQLiteDatabase){
        db.execSQL("ALTER TABLE novels ADD COLUMN selection TEXT")
        db.execSQL("ALTER TABLE novels ADD COLUMN upload_scope TEXT")
        db.execSQL("ALTER TABLE novels ADD COLUMN destination TEXT")
        db.execSQL("ALTER TABLE novels ADD COLUMN folder_id INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE novels ADD COLUMN pending TEXT")
        db.execSQL("""CREATE TABLE novel_publications(
            origin TEXT PRIMARY KEY, selection TEXT NOT NULL, source_key TEXT NOT NULL,
            signature TEXT NOT NULL, upload_scope TEXT NOT NULL, destination TEXT NOT NULL,
            folder_id INTEGER NOT NULL, uri TEXT NOT NULL, selected TEXT NOT NULL, name TEXT NOT NULL,
            bytes INTEGER NOT NULL, checked INTEGER NOT NULL DEFAULT 0, verified INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE INDEX novel_pending ON novels(state,pending)")
        db.execSQL("CREATE INDEX novel_job ON novel_publications(uri,upload_scope,name,folder_id)")
    }

    /** New downloads bind the one saved owner immediately. The actual
     * Books folder is discovered by the worker when no explicit mapping
     * exists; an unspecified folder must not silently produce a local-only
     * book on a connected installation. Local-only historic tasks survive. */
    fun destination(app:Context):Pair<String,String?>?{
        val owner=com.openlocal.office.core.FgPermanentStorage.checked(app)?:return null
        val path=NexusPublicationFolders.configured(app,owner.browser,CATEGORY)
        return owner.upload to path?.let(NduSettings::validateDirectory)
    }

    class DestinationIssue(val retryAt:Long?=null,cause:Throwable?=null):java.io.IOException(
        if(retryAt!=null)"Storage temporarily unavailable; the original Books destination will retry."
        else "Waiting for the original Books destination. Saved chapters are unchanged.",cause)

    class Binding(val task:NovelEpubTask,private val account:NduSettings.UploadAccount?,private val epoch:Long){
        fun requireCurrent(app:Context){
            if(account==null){
                check(task.scope==null&&task.destination==null&&task.folder==0L)
                return
            }
            if(!NduSettings.enabled(app)||NduSettings.policyEpoch(app)!=epoch||
                account.scope!=task.scope||!NduSettings.stillAuthorized(app,account))throw DestinationIssue()
        }
    }

    /** Resolve the selected path once to a provider identity. Subsequent
     * retries and revisions cannot silently use a replacement folder. */
    fun bind(app:Context,db:NovelEpubQueue,task:NovelEpubTask,stop:()->Boolean):Binding{
        // Historic unassigned unfinished tasks have no contrary destination
        // or saved edition. Bind them once to the sole owner when available;
        // never turn a missing account into a local download.
        val bound=if(task.scope==null){
            val target=destination(app)?:throw DestinationIssue()
            val updated=db.writableDatabase.update("novels",ContentValues().apply{
                put("upload_scope",target.first);put("destination",target.second)
            },"url=? AND selection=? AND claim=? AND state='WORKING' AND upload_scope IS NULL AND destination IS NULL "+
                "AND folder_id=0 AND pending IS NULL AND saved_uri IS NULL",arrayOf(task.url,task.selection,task.claim))
            if(updated!=1)throw DestinationIssue()
            task.copy(scope=target.first,destination=target.second)
        }else task
        val scope=checkNotNull(bound.scope)
        return try{bindSelected(app,db,bound,stop,scope)}
        catch(stopped:CancellationException){throw stopped}
        catch(stopped:InterruptedException){throw stopped}
        catch(error:Exception){
            val owner=com.openlocal.office.core.FgPermanentStorage.current(app)
            val hold=owner==null||owner.upload!=scope||owner.paused||owner.expired||
                error is com.asterion.nexus.DestinationMappingRequired||error is IllegalStateException||error is IllegalArgumentException
            val retry=if(hold)null else (error as? com.openlocal.office.core.FgProviderRateGate.RateLimitedException)?.retryAtMs
                ?:System.currentTimeMillis()+60_000L
            throw DestinationIssue(retry,error)
        }
    }
    private fun bindSelected(app:Context,db:NovelEpubQueue,task:NovelEpubTask,stop:()->Boolean,scope:String):Binding{
        val epoch=NduSettings.policyEpoch(app)
        fun active()= !stop()&&NduSettings.enabled(app)&&NduSettings.policyEpoch(app)==epoch
        check(active()){"Resume TeraBox saving to use the selected Books folder."}
        val account=NduSettings.uploadAccounts(app).singleOrNull{it.scope==scope}
            ?:error("Waiting for the original destination.")
        check(NduSettings.stillAuthorized(app,account)){"Waiting for the original destination."}
        val cloud=FgTeraboxClient.forScope(app,account.browserScope)
        if(task.folder>0L)check(!task.destination.isNullOrBlank()){ "Pinned Books destination is incomplete" }
        val selected=task.destination?:NexusPublicationFolders.resolveForAccount(app,account,CATEGORY)
        val (path,folder)=NexusPublicationFolders.requireIdentity(cloud,account.browserScope,selected,task.folder.takeIf{it>0L})
        check(active()&&(task.destination==null||path==task.destination)&&NduSettings.stillAuthorized(app,account)){
            "Restore the selected Books folder and retry. No other destination was used."
        }
        val where="url=? AND selection=? AND claim=? AND state='WORKING' AND upload_scope=? AND folder_id=? AND "+
            (if(task.destination==null)"destination IS NULL" else "destination=?")
        val args=arrayOf(task.url,task.selection,task.claim,scope,task.folder.toString())+
            listOfNotNull(task.destination)
        check(db.writableDatabase.update("novels",ContentValues().apply{put("destination",path);put("folder_id",folder)},where,args)==1)
        return Binding(task.copy(destination=path,folder=folder),account,epoch).also{it.requireCurrent(app)}
    }

    private fun origin(url:String,selection:String,signature:String):String{
        require(selection.isNotBlank()&&digest.matches(signature))
        return "novel-selection:"+selection+":"+NexusOriginalStore.sourceKey(url)+":"+signature
    }
    private fun fileName(title:String,sha:String):String{
        val suffix="-"+sha.take(12)+".epub"
        val safe=title.replace(Regex("[^\\p{L}\\p{N} _-]")," ").trim().ifBlank{"Novel"}
        val stem=StringBuilder()
        var used=suffix.length
        var i=0
        while(i<safe.length){
            val point=safe.codePointAt(i)
            used+=when{point<128->1;point<2048->2;point<65536->3;else->4}
            if(used>180)break
            stem.appendCodePoint(point)
            i+=Character.charCount(point)
        }
        return NduTeraboxClient.safeFileName(stem.toString().trimEnd()+suffix)
    }

    /** Independent archive pass, followed by the Registry's full extent and
     * SHA check. The bridge never accepts a path-only or digest-only result. */
    fun retain(app:Context,task:NovelEpubTask,file:File,title:String,signature:String,
               chapters:Int,stop:()->Boolean):NexusRegistry.Item{
        val key=origin(task.url,task.selection,signature)
        val scope=task.scope
        fun active(){if(stop())throw CancellationException("EPUB acquisition stopped")}
        fun stream()=object:FilterInputStream(file.inputStream()){
            override fun read():Int{active();return super.read()}
            override fun read(buffer:ByteArray,offset:Int,length:Int):Int{
                active();return super.read(buffer,offset,length)
            }
        }
        active()
        val length=file.length()
        check(chapters>0&&length>0)
        val contents=stream().use{ArchiveIntegrity.inspect(it,"EPUB")}
        check(contents.xhtml==chapters+1&&contents.entries==chapters+4){"Incomplete EPUB chapter set"}
        val sha=ChapterPageBinding.sha256(file,stop)
        val registry=NexusRegistry(app)
        val name=fileName(title,sha)
        val item=stream().use{input->
            if(scope==null)registry.ingest(input,name,MIME,LOCAL,"device",key,length,sha)
            else{
                check(task.folder>0L&&!task.destination.isNullOrBlank())
                registry.ingestForPublication(input,name,MIME,KIND,scope,key,length,sha)
            }
        }
        active()
        check(item.sha256==sha&&item.length==length&&item.displayName==name&&item.mime==MIME&&
            registry.verifyOriginal(item)){"The EPUB could not be reopened after saving"}
        return item
    }

    /** Commit the accepted location before touching NDU. A stopped or
     * replaced claim cannot authorize publication through generic recovery. */
    fun commit(app:Context,db:NovelEpubQueue,task:NovelEpubTask,signature:String,item:NexusRegistry.Item):Boolean{
        val key=origin(task.url,task.selection,signature)
        val scope=task.scope
        val kind=if(scope==null)LOCAL else KIND
        val registry=NexusRegistry(app)
        check(item.sourceKind==kind&&item.accountKey==(scope?:"device")&&item.mime==MIME&&item.length>0&&
            registry.findSourceIdentity(kind,item.accountKey,key)?.locationId==item.locationId)
        val exact=NexusLibraryProvider.uriForItem(app,item).toString()
        if(scope==null)return db.completed(task,exact,signature)
        val path=checkNotNull(task.destination)
        check(task.folder>0L)
        val sql=db.writableDatabase
        sql.beginTransactionNonExclusive()
        try{
            if(sql.update("novels",ContentValues().apply{
                put("state","PUBLISHING");putNull("claim");putNull("last_error")
                put("pending",key);put("retry_after",0L);put("last_update",System.currentTimeMillis())
            },"""url=? AND selection=? AND state='WORKING' AND claim=? AND upload_scope=?
                AND destination=? AND folder_id=? AND (automatic=0 OR sync_enabled=1)""",
                arrayOf(task.url,task.selection,task.claim,scope,path,task.folder.toString()))!=1)return false
            val row=ContentValues().apply{
                put("origin",key);put("selection",task.selection);put("source_key",NexusOriginalStore.sourceKey(task.url))
                put("signature",signature);put("upload_scope",scope);put("destination",path);put("folder_id",task.folder)
                put("uri",NexusLibraryProvider.uriFor(app,item.sha256).toString());put("selected",exact)
                put("name",item.displayName);put("bytes",item.length)
            }
            // Rechecking an unchanged selection after an interrupted automatic
            // refresh may rejoin only the very same unverified reservation.
            if(sql.insertWithOnConflict("novel_publications",null,row,SQLiteDatabase.CONFLICT_IGNORE)<0L)
                check(sql.rawQuery("""SELECT 1 FROM novel_publications WHERE origin=? AND selection=? AND
                    upload_scope=? AND destination=? AND folder_id=? AND selected=? AND name=? AND bytes=?""",
                    arrayOf(key,task.selection,scope,path,task.folder.toString(),exact,item.displayName,
                        item.length.toString())).use{it.moveToFirst()})
            sql.setTransactionSuccessful()
        }finally{sql.endTransaction()}
        return true
    }

    fun retained(app:Context,task:NovelEpubTask,signature:String):NexusRegistry.Item?{
        val registry=NexusRegistry(app)
        val kind=if(task.scope==null)LOCAL else KIND
        val item=registry.findSourceIdentity(kind,task.scope?:"device",
            origin(task.url,task.selection,signature))?:return null
        if(!registry.localPresent(item))return null
        check(item.mime==MIME&&item.length>0&&registry.verifyOriginal(item)){"The retained EPUB changed."}
        return item
    }

    private const val ACTIVE="""n.state='PUBLISHING' AND n.pending=p.origin AND n.selection=p.selection
        AND n.upload_scope=p.upload_scope AND n.destination=p.destination AND n.folder_id=p.folder_id
        AND (n.automatic=0 OR n.sync_enabled=1)"""
    private data class Edition(val url:String,val key:String,val selection:String,val signature:String,
        val scope:String,val destination:String,val folder:Long,val uri:String,val selected:String,
        val name:String,val bytes:Long)
    private fun pending(db:NovelEpubQueue,key:String):Edition?=db.readableDatabase.rawQuery("""
        SELECT n.url,p.selection,p.source_key,p.signature,p.upload_scope,p.destination,p.folder_id,
               p.uri,p.selected,p.name,p.bytes FROM novels n JOIN novel_publications p ON $ACTIVE
        WHERE p.origin=?""",arrayOf(key)).use{c->
        if(!c.moveToFirst())return@use null
        val url=c.getString(0)
        check(NexusOriginalStore.sourceKey(url)==c.getString(2)&&origin(url,c.getString(1),c.getString(3))==key)
        Edition(url,key,c.getString(1),c.getString(3),c.getString(4),c.getString(5),c.getLong(6),
            c.getString(7),c.getString(8),c.getString(9),c.getLong(10))
    }

    /** Other Books donors (including reviewed translations) keep their own
     * authority. A paused, cancelled or superseded novel cannot be revived. */
    fun allowed(db:NovelEpubQueue,job:NduCloudQueue.Job):Boolean{
        val folder=job.destinationFolderId?:return true
        return db.readableDatabase.rawQuery("""SELECT p.verified,n.url FROM novel_publications p
            LEFT JOIN novels n ON $ACTIVE
            WHERE p.uri=? AND p.upload_scope=? AND p.name=? AND p.folder_id=?""",
            arrayOf(job.uri,job.accountScope,job.name,folder.toString())).use{rows->
            var matched=false
            while(rows.moveToNext()){
                matched=true
                if(!rows.isNull(1)||rows.getLong(0)>0L&&job.state=="VERIFY_PENDING")return@use true
            }
            !matched
        }
    }

    /** Recovery and normal completion share the exact same outbox checks.
     * There is no second acquisition if an uploader is offline or held. */
    private fun reconcile(app:Context,db:NovelEpubQueue,key:String){
        val p=pending(db,key)?:return
        val registry=NexusRegistry(app)
        val item=checkNotNull(registry.findSourceIdentity(KIND,p.scope,p.key))
        val uri=NexusLibraryProvider.uriFor(app,item.sha256)
        check(item.length==p.bytes&&item.displayName==p.name&&item.mime==MIME&&
            uri.toString()==p.uri&&NexusLibraryProvider.uriForItem(app,item).toString()==p.selected)
        NduCloudQueue(app).use{outbox->
            if(pending(db,key)!=p)return
            outbox.enqueueScoped(CATEGORY,p.name,uri,p.scope,p.destination,p.folder)
            check(outbox.hasPublicationObligation(p.uri,p.scope,CATEGORY,p.name,p.destination,p.folder))
            registry.confirmNovelObligation(item,p.key)
        }
        val evidence=NexusSavedOriginal.registered(app,registry,item,item.sha256,p.bytes,
            NexusSavedOriginal.Reservation(p.scope,CATEGORY,p.destination,p.folder),preferLocal=false)
        if(evidence.state!=NexusSavedOriginal.State.CLOUD_RECEIPT)return
        val saved=checkNotNull(evidence.publication)
        check(saved.verifiedAt>0L&&saved.folderId==p.folder)
        val sql=db.writableDatabase
        sql.beginTransactionNonExclusive()
        try{
            if(pending(db,key)!=p)return
            val now=System.currentTimeMillis()
            check(sql.update("novels",ContentValues().apply{
                put("state","DONE");put("saved_uri",p.selected);put("fingerprint",p.signature)
                put("attempts",0);put("automatic",0);putNull("pending");putNull("last_error")
                put("last_check",now);put("last_update",now)
            },"url=? AND pending=? AND state='PUBLISHING'",arrayOf(p.url,p.key))==1)
            check(sql.update("novel_publications",ContentValues().apply{put("verified",saved.verifiedAt)},
                "origin=? AND selected=?",arrayOf(key,p.selected))==1)
            sql.setTransactionSuccessful()
        }finally{sql.endTransaction()}
    }

    fun repair(app:Context,db:NovelEpubQueue,uri:String?=null,scope:String?=null){
        val filter=if(uri==null)"" else " AND p.uri=? AND p.upload_scope=?"
        val args=if(uri==null)null else arrayOf(uri,checkNotNull(scope))
        val keys=db.readableDatabase.rawQuery("""SELECT p.origin FROM novels n JOIN novel_publications p
            ON $ACTIVE WHERE 1=1$filter ORDER BY p.checked,p.origin LIMIT 48""",args).use{c->
            buildList{while(c.moveToNext())add(c.getString(0))}
        }
        for(key in keys){
            if(Thread.currentThread().isInterrupted)return
            try{reconcile(app,db,key)}catch(_:Exception){
                if(Thread.currentThread().isInterrupted)return
            }
            db.writableDatabase.execSQL("UPDATE novel_publications SET checked=? WHERE origin=?",
                arrayOf(System.currentTimeMillis(),key))
        }
    }

    /** Local evidence never follows an identically named cloud alias.
     * Re-read the selected result on explicit Open and after byte access. */
    fun evidence(app:Context,db:NovelEpubQueue,row:NovelArchiveStatus):NexusSavedOriginal.Evidence{
        val saved=row.savedUri?:return NexusSavedOriginal.unavailable
        if(row.state!="DONE"||!db.readableDatabase.rawQuery("""SELECT 1 FROM novels
            WHERE url=? AND state='DONE' AND saved_uri=? AND last_update=? AND COALESCE(selection,'')=?
            AND COALESCE(fingerprint,'')=? AND COALESCE(upload_scope,'')=? AND
            COALESCE(destination,'')=? AND folder_id=?""",
            arrayOf(row.url,saved,row.updated.toString(),row.selection.orEmpty(),row.signature.orEmpty(),
                row.scope.orEmpty(),row.destination.orEmpty(),row.folder.toString())).use{it.moveToFirst()})
            throw NexusSavedOriginal.Changed()
        val uri=Uri.parse(saved)
        if(uri.authority!=app.packageName+".library"||uri.getQueryParameter("location")==null)
            return if(row.scope==null)NexusLegacyBookOriginal.evidence(app,row.url,saved,false)
                else NexusSavedOriginal.unavailable
        val registry=NexusRegistry(app)
        val key=origin(row.url,checkNotNull(row.selection),checkNotNull(row.signature))
        val item=registry.findSourceIdentity(if(row.scope==null)LOCAL else KIND,row.scope?:"device",key)
            ?.takeIf{it.mime==MIME&&it.length>0&&NexusLibraryProvider.uriForItem(app,it)==uri}
            ?:return NexusSavedOriginal.unavailable
        if(row.scope==null)return NexusLegacyBookOriginal.device(app,registry,item)
        if(row.destination.isNullOrBlank()||row.folder<=0L)return NexusSavedOriginal.unavailable
        if(!db.readableDatabase.rawQuery("""SELECT 1 FROM novel_publications WHERE origin=? AND selected=?
            AND upload_scope=? AND destination=? AND folder_id=? AND bytes=? AND name=? AND verified>0""",
            arrayOf(key,saved,row.scope,row.destination,row.folder.toString(),item.length.toString(),
                item.displayName)).use{it.moveToFirst()})return NexusSavedOriginal.unavailable
        return NexusSavedOriginal.registered(app,registry,item,item.sha256,item.length,
            NexusSavedOriginal.Reservation(row.scope,CATEGORY,row.destination,row.folder))
    }

    fun open(activity:Activity,row:NovelArchiveStatus){
        val app=activity.applicationContext
        NexusSavedOriginalAccess.show(activity,row.title+".epub",MIME){
            NovelEpubQueue(app).use{evidence(app,it,row)}
        }
    }
}
