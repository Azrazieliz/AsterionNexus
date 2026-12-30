package com.asterion.nexus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import android.webkit.MimeTypeMap
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.azrael.pixivdumpsync.AppPower
import com.openlocal.office.core.FgActiveOriginalUse
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import com.openlocal.office.core.FgVideoSubtitles
import java.io.InterruptedIOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Independent cursor over the already indexed Library. Source-specific
 * metadata checks precede any original read, and a pending publication
 * rejoins its verified subtitle instead of retranscribing or redownloading.
 * No sidecar is generated merely because its folder was opened. */
internal class NexusStandaloneOvestWorker(c:Context,params:WorkerParameters):Worker(c,params){
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus_standalone_ovest.sqlite",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE frontier(scope TEXT PRIMARY KEY,generation INTEGER NOT NULL,revision INTEGER NOT NULL,path TEXT NOT NULL)")
            db.execSQL("""CREATE TABLE task(scope TEXT NOT NULL,path TEXT NOT NULL,id INTEGER NOT NULL,bytes INTEGER NOT NULL,
                modified INTEGER NOT NULL,checksum TEXT NOT NULL,name TEXT NOT NULL,state TEXT NOT NULL DEFAULT 'PENDING',
                attempt INTEGER NOT NULL DEFAULT 0,retry_at INTEGER NOT NULL DEFAULT 0,note TEXT NOT NULL DEFAULT '',
                PRIMARY KEY(scope,path))""")
            db.execSQL("CREATE INDEX ovest_due ON task(scope,state,retry_at,path)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){error("Unknown standalone subtitle schema")}
    }
    private data class Task(val scope:String,val path:String,val id:Long,val bytes:Long,val modified:Long,
                            val md5:String,val name:String,val state:String,val attempt:Int)
    private data class Frontier(val generation:Int,val revision:Long,val path:String)
    private fun active(stop:()->Boolean){if(stop())throw InterruptedIOException("Subtitle automation paused")}
    private fun capture(db:SQLiteDatabase,index:FgTeraboxSearchIndex,scope:String,stop:()->Boolean):Boolean {
        val front=index.previewFrontier()
        if(front.generation<=0)return false
        val old=db.rawQuery("SELECT generation,revision,path FROM frontier WHERE scope=?",arrayOf(scope)).use{r->
            if(r.moveToFirst())Frontier(r.getInt(0),r.getLong(1),r.getString(2))else null
        }
        val cursor=old?.takeIf{it.generation==front.generation}?:Frontier(front.generation,-1L,"")
        val page=index.galleryAssessmentMetadataPage(front.generation,cursor.revision,cursor.path,128)
        if(page.isEmpty())return false
        db.beginTransactionNonExclusive()
        try{
            for(entry in page){
                active(stop)
                val row=entry.media;if(row.kind!="video")continue
                val id=row.objectId.toLongOrNull()?:continue
                val changed="task.id<>excluded.id OR task.bytes<>excluded.bytes OR task.modified<>excluded.modified OR task.checksum<>excluded.checksum OR task.name<>excluded.name OR task.state='DEPARTED'"
                db.execSQL("""INSERT INTO task(scope,path,id,bytes,modified,checksum,name) VALUES(?,?,?,?,?,?,?)
                    ON CONFLICT(scope,path) DO UPDATE SET id=excluded.id,bytes=excluded.bytes,
                    modified=excluded.modified,checksum=excluded.checksum,name=excluded.name,
                    state=CASE WHEN $changed THEN 'PENDING' ELSE task.state END,
                    attempt=CASE WHEN $changed THEN 0 ELSE task.attempt END,
                    retry_at=CASE WHEN $changed THEN 0 ELSE task.retry_at END""",
                    arrayOf<Any>(scope,row.path,id,row.size,FgCloudRevision.canonicalMillis(row.modified),FgCloudRevision.checksum(row.checksum).orEmpty(),row.name))
            }
            val edge=page.last()
            db.execSQL("INSERT OR REPLACE INTO frontier VALUES(?,?,?,?)",arrayOf<Any>(scope,front.generation,edge.revision,edge.media.path))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }
    private fun due(db:SQLiteDatabase,scope:String,preferRetry:Boolean=false):Task? {
        fun candidate(fresh:Boolean)=db.rawQuery("""SELECT scope,path,id,bytes,modified,checksum,name,state,attempt
            FROM task WHERE scope=? AND state """+(if(fresh)"='PENDING'" else " IN ('WAIT','RETRY','EXISTING')")+
            " AND retry_at<=? ORDER BY retry_at,path COLLATE BINARY LIMIT 1",
            arrayOf(scope,System.currentTimeMillis().toString())).use{r->
            if(!r.moveToFirst())null else Task(r.getString(0),r.getString(1),r.getLong(2),r.getLong(3),r.getLong(4),r.getString(5),r.getString(6),r.getString(7),r.getInt(8))
        }
        return candidate(!preferRetry)?:candidate(preferRetry)
    }
    private fun state(db:SQLiteDatabase,t:Task,value:String,note:String,retry:Long=0,increment:Boolean=false){
        db.execSQL("""UPDATE task SET state=?,note=?,retry_at=?,attempt=? WHERE scope=? AND path=? AND id=? AND bytes=? AND modified=? AND checksum=?""",
            arrayOf<Any>(value,note.take(500),retry,if(increment)t.attempt+1 else 0,t.scope,t.path,t.id,t.bytes,t.modified,t.md5))
    }
    private fun retry(db:SQLiteDatabase,t:Task,note:String){
        val delay=(60_000L shl t.attempt.coerceAtMost(10)).coerceAtMost(24*60*60_000L)
        state(db,t,"RETRY",note,System.currentTimeMillis()+delay,true)
    }
    private fun englishEmbedded(source:NexusVideoExport.Source):Boolean{
        val supported=setOf("text/3gpp","application/x-quicktime-tx3g","application/x-subrip","text/vtt","text/x-ssa","application/ttml+xml",
            "application/pgs","application/dvbsubs","application/cea-608","application/cea-708")
        val extractor=MediaExtractor()
        try{
            extractor.setDataSource(source.file.absolutePath)
            for(i in 0 until extractor.trackCount){
                val f=extractor.getTrackFormat(i)
                if(f.getString(MediaFormat.KEY_MIME) in supported&&NexusEpisodeLanguage.declared(f.getString(MediaFormat.KEY_LANGUAGE))=="eng")return true
            }
            return false
        }finally{extractor.release()}
    }
    private fun existingEnglish(c:Context,scope:String,path:String,ignore:Set<String> = emptySet()):Boolean=
        FgVideoSubtitles.assemblyCompanions(c,scope,path).any{row->
            row.name !in ignore&&row.scope==scope&&row.size>0&&row.checksum!=null&&row.modified>0&&
                FgVideoSubtitles.englishCompanion(path,row.name)&&FgTeraboxDocumentsProvider.revisionForUri(row.uri())!=null
        }
    private fun cleanupStages(c:Context,db:SQLiteDatabase,scope:String){
        val registry=NexusRegistry(c)
        NexusStandaloneVideoStage.cleanup(c,scope){b->
            val current=db.rawQuery("""SELECT 1 FROM task WHERE scope=? AND id=? AND bytes=? AND
                (checksum=? OR checksum='') AND state IN ('PENDING','WAIT','RETRY') LIMIT 1""",
                arrayOf(scope,b.id.toString(),b.bytes.toString(),b.md5)).use{it.moveToFirst()}
            if(current)true else {
                // A verified same-object relocation may not yet have
                // reached the cursor. Preserve its temporary bytes until
                // that new exact task arrives, not if the object vanished.
                val moved=registry.remote(scope,b.id)
                moved!=null&&moved.path!=b.path&&moved.length==b.bytes&&moved.md5.equals(b.md5,true)&&
                    db.rawQuery("SELECT 1 FROM task WHERE scope=? AND path=? AND id=? AND state IN ('COMPLETE','EXISTING','DEPARTED')",
                        arrayOf(scope,moved.path,b.id.toString())).use{!it.moveToFirst()}
            }
        }
    }
    private fun process(c:Context,db:SQLiteDatabase,index:FgTeraboxSearchIndex,client:FgTeraboxClient,t:Task,stop:()->Boolean){
        active(stop)
        val front=index.previewFrontier()
        if(front.generation<=0||!index.galleryAssessmentCurrent(front.generation,t.path,t.id,t.bytes,t.modified,t.md5.ifEmpty{null})){
            if(front.complete)state(db,t,"DEPARTED","Exact original no longer present in reconciled Library")
            else retry(db,t,"Waiting for retained inventory reconciliation")
            return
        }
        require(t.id>0&&t.bytes>0&&t.modified>0){"Source exact revision unavailable"}
        if(NexusSubtitleGroupOrganization.conflicts(c,t.scope,t.path,t.id)){
            retry(db,t,"Waiting for original subtitle-group organization");return
        }
        FgActiveOriginalUse.read(c,t.scope,t.path,t.id).use{
            if(NexusSubtitleGroupOrganization.conflicts(c,t.scope,t.path,t.id)){
                retry(db,t,"Waiting for original subtitle-group organization");return
            }
            var pin=FgCloudRevision.Selection(t.path,t.id,t.bytes,t.modified,t.md5.ifEmpty{null})
            val details=client.selectedFileMetadata(t.path);pin.requireDetails(details)
            if(pin.md5==null)pin=pin.withObservedChecksum(checkNotNull(FgCloudRevision.checksum(details.optString("md5"))))
            fun release(){NexusStandaloneVideoStage.release(c,t.scope,t.id,t.bytes,pin.md5,t.path,pin.modified)}
            val registry=NexusRegistry(c)
            val previous=registry.findSourceIdentity("cloud-verified",t.scope,"terabox:${t.scope}:${t.id}")?.takeIf{item->
                registry.exactVerifiedCloudLocation(item)?.let{r->r.account==t.scope&&r.path==t.path&&r.fsId==t.id&&r.length==t.bytes&&r.md5.equals(pin.md5,true)}==true
            }
            val ownNames=previous?.let{NexusEpisodeSubtitleAssembly.standaloneNames(c,it)}.orEmpty()
            if(existingEnglish(c,t.scope,t.path,ownNames)){
                state(db,t,"EXISTING","Current matching English sidecar",System.currentTimeMillis()+RECHECK);release();return
            }
            if(previous!=null&&(NexusEpisodeSubtitleAssembly.hasStandalone(c,previous)||
                NexusEpisodeSubtitleAssembly.rebindStandalone(c,previous,t.scope,pin))){
                val complete=NexusEpisodeSubtitleAssembly.publishStandalone(c,previous,stop)
                if(complete){
                    if(NexusEpisodeSubtitleAssembly.standaloneNoSpeech(c,previous))
                        state(db,t,"COMPLETE","Actual offline inference observed no dialogue")
                    else state(db,t,"EXISTING","English sidecar publication verified",System.currentTimeMillis()+RECHECK)
                    release()
                }else state(db,t,"WAIT","English subtitle awaiting verified TeraBox publication",System.currentTimeMillis()+60_000L)
                return
            }
            // Independently verified private job stage survives Android
            // cancellation or interruption; no Gallery/offline pin.
            val ext=t.name.substringAfterLast('.',"").lowercase(Locale.ROOT)
            val mime=MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.takeIf{it.startsWith("video/")}?: "video/mp4"
            val staged=NexusStandaloneVideoStage.obtain(c,t.scope,pin,t.name,mime,stop)
            val item=staged.item;val source=NexusVideoExport.inspectSource(item,staged.file)
            active(stop);pin.requireDetails(client.selectedFileMetadata(t.path))
            if(englishEmbedded(source)){
                state(db,t,"COMPLETE","Original retains a declared compatible English subtitle");release();return
            }
            if(existingEnglish(c,t.scope,t.path)){
                state(db,t,"EXISTING","Matching English sidecar became available",System.currentTimeMillis()+RECHECK);release();return
            }
            NexusEpisodeSubtitleAssembly.prepareStandalone(c,source,t.scope,pin,stop)
            active(stop);pin.requireDetails(client.selectedFileMetadata(t.path))
            if(existingEnglish(c,t.scope,t.path)){
                state(db,t,"EXISTING","Existing English sidecar retained",System.currentTimeMillis()+RECHECK);release();return
            }
            val done=NexusEpisodeSubtitleAssembly.publishStandalone(c,item,stop)
            if(done){
                if(NexusEpisodeSubtitleAssembly.standaloneNoSpeech(c,item))
                    state(db,t,"COMPLETE","Actual offline inference observed no dialogue")
                else state(db,t,"EXISTING","English sidecar publication verified",System.currentTimeMillis()+RECHECK)
                release()
            }else state(db,t,"WAIT","English subtitle awaiting verified TeraBox publication",System.currentTimeMillis()+60_000L)
        }
    }
    override fun doWork():Result{
        val c=applicationContext
        val scope=inputData.getString("scope")?:return Result.failure()
        val power=AppPower.ticket(c)
        fun stopped()=isStopped||Thread.currentThread().isInterrupted||!AppPower.current(c,power)||NexusLibraryOrganizationAgenda.paused()
        if(stopped())return Result.success()
        if(!FgTeraboxClient.retainedScopeActive(c,scope))return Result.success()
        return try{
            val client=FgTeraboxClient.forScope(c,scope)
            FgTeraboxSearchIndex(c,client,scope,null).use{index->Store(c).use{h->
                val db=h.writableDatabase
                val until=SystemClock.elapsedRealtime()+4000L
                var more=false
                do{active(::stopped);more=capture(db,index,scope,::stopped)}while(more&&due(db,scope)==null&&SystemClock.elapsedRealtime()<until)
                val turns=c.getSharedPreferences("nexus_standalone_ovest_turns",Context.MODE_PRIVATE)
                val preferRetry=turns.getBoolean(scope,false)
                val task=due(db,scope,preferRetry)
                if(task!=null){
                    check(turns.edit().putBoolean(scope,!preferRetry).commit())
                    try{
                        setForegroundAsync(foreground(c)).get()
                        process(c,db,index,client,task,::stopped)
                    }catch(error:Exception){
                        active(::stopped);retry(db,task,error.message.orEmpty().ifBlank{error.javaClass.simpleName})
                    }
                }
                if(!stopped())cleanupStages(c,db,scope)
                if(!stopped()&&(more||due(db,scope)!=null))enqueue(c,scope,true)
                // Ordinary persisted Library organization wake checks later retry dates and newly indexed videos.
            }}
            Result.success()
        }catch(e:Exception){if(stopped())Result.success()else Result.retry()}
    }
    private fun foreground(c:Context):ForegroundInfo{
        val manager=c.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"English subtitles",NotificationManager.IMPORTANCE_LOW))
        val notification=Notification.Builder(c,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Preparing English subtitles").setOngoing(true).build()
        return ForegroundInfo(4406,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
    companion object{
        private const val CHANNEL="nexus.standalone.ovest"
        private const val RECHECK=24*60*60_000L
        private fun enqueue(c:Context,scope:String,append:Boolean,delay:Long=0L){
            val constraints=Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()
            val request=OneTimeWorkRequestBuilder<NexusStandaloneOvestWorker>().setInputData(workDataOf("scope" to scope))
                .setConstraints(constraints).setInitialDelay(delay,TimeUnit.MILLISECONDS).build()
            WorkManager.getInstance(c).enqueueUniqueWork("nexus-standalone-ovest-$scope",
                if(append)ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,request)
        }
        fun request(c:Context,scope:String){
            if(scope.isNotBlank()&&!NexusLibraryOrganizationAgenda.paused()&&FgTeraboxClient.retainedScopeActive(c,scope))
                enqueue(c,scope,false)
        }
    }
}
