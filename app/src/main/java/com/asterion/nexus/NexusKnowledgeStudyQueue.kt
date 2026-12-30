package com.asterion.nexus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Exact owner-selected evidence arrives in a file's durable ordinary
 * learning inbox. Intake seals the exact selected bytes, not a mutable
 * provider URI. The native learner reopens that immutable private source;
 * a replay after publication rejoins the same signed revision. */
internal object NexusKnowledgeStudyQueue{
    private val p=NexusCorpusProtocol
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"independent-knowledge-study").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdir()||it.isDirectory))
    }
    private fun path(c:Context,id:String):File{
        require(p.sha.matches(id));return File(root(c),"$id.json").also{require(it.canonicalFile==it)}
    }
    private fun name(id:String)="nexus-independent-study:$id"
    private fun lock(c:Context,id:String):File{
        require(p.sha.matches(id));return File(root(c),"capture-$id.lock").also{require(it.canonicalFile==it)}
    }
    private val activeStates=setOf("queued","running","retrying")
    private val terminalStates=setOf("complete","comparison-retained","failed")
    /** Derived discovery index only. The immutable hashed base and sidecar
     * remain authoritative for opening or running any study. Persist cheap
     * file witnesses to avoid reparsing thousands of completed manifests
     * during ordinary startup and active-work selection. */
    private class Index(c:Context):SQLiteOpenHelper(c,"nexus-independent-study-index.db",null,1){
        data class Candidate(val id:String,val updated:Long)
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE study_jobs(id TEXT PRIMARY KEY,namespace TEXT NOT NULL,state TEXT NOT NULL,
                updated INTEGER NOT NULL,stamp TEXT NOT NULL)""")
            db.execSQL("CREATE INDEX study_active ON study_jobs(namespace,state,updated DESC,id)")
            db.execSQL("CREATE TABLE study_index_status(slot INTEGER PRIMARY KEY CHECK(slot=1),complete INTEGER NOT NULL)")
            db.execSQL("INSERT INTO study_index_status VALUES(1,0)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unexpected study index migration")
        fun complete()=readableDatabase.rawQuery("SELECT complete FROM study_index_status WHERE slot=1",null).use{it.moveToFirst()&&it.getInt(0)!=0}
        fun completed(value:Boolean){writableDatabase.execSQL("UPDATE study_index_status SET complete=? WHERE slot=1",arrayOf(if(value)1 else 0))}
        fun state(id:String,stamp:String):String?=readableDatabase.rawQuery("SELECT state FROM study_jobs WHERE id=? AND stamp=?",
            arrayOf(id,stamp)).use{if(it.moveToFirst())it.getString(0)else null}
        fun put(id:String,row:JSONObject,stamp:String){
            val current=state(id,stamp)
            if(current==row.getString("state"))return
            writableDatabase.insertWithOnConflict("study_jobs",null,ContentValues().apply{
                put("id",id);put("namespace",row.getString("namespace"));put("state",row.getString("state"))
                put("updated",row.optLong("updated",row.optLong("created")));put("stamp",stamp)
            },SQLiteDatabase.CONFLICT_REPLACE)
        }
        fun update(id:String,row:JSONObject,stamp:String)=writableDatabase.update("study_jobs",ContentValues().apply{
            put("state",row.getString("state"));put("updated",row.getLong("updated"));put("stamp",stamp)
        },"id=?",arrayOf(id))>0
        fun forget(id:String){writableDatabase.delete("study_jobs","id=?",arrayOf(id))}
        fun active(namespace:String,after:Candidate?):List<Candidate>{
            val sql="""SELECT id,updated FROM study_jobs WHERE namespace=? AND state IN ('queued','running','retrying')"""
            val boundary=if(after==null)"" else " AND (updated<? OR (updated=? AND id>?))"
            val args=if(after==null)arrayOf(namespace)else arrayOf(namespace,after.updated.toString(),after.updated.toString(),after.id)
            return readableDatabase.rawQuery(sql+boundary+" ORDER BY updated DESC,id LIMIT 32",args).use{r->
                buildList{while(r.moveToNext())add(Candidate(r.getString(0),r.getLong(1)))}
            }
        }
    }
    private fun stamp(c:Context,id:String):String=buildString{
        // Metadata is only an index-invalidating witness, not integrity
        // evidence for source bytes or the signed file itself.
        for(file in listOf(path(c,id),statusPath(c,id))){
            for(candidate in listOf(file,File(file.path+".bak")))
                append(candidate.lastModified()).append(':').append(candidate.length()).append(':')
        }
    }
    private inline fun visit(c:Context,block:(String)->Unit){
        java.nio.file.Files.newDirectoryStream(root(c).toPath()).use{paths->
            for(entry in paths){
                val name=entry.fileName.toString()
                val id=when{ name.endsWith(".json.bak")->name.removeSuffix(".json.bak").takeIf{!File(root(c),"$it.json").exists()}
                    name.endsWith(".json")->name.removeSuffix(".json")
                    else->null }
                if(id!=null&&p.sha.matches(id))block(id)
            }
        }
    }
    private fun indexed(c:Context,id:String,row:JSONObject){
        runCatching{Index(c).use{index->index.put(id,row,stamp(c,id))}}
    }
    private fun sourceDir(c:Context,id:String,create:Boolean=false):File{
        require(p.sha.matches(id))
        return File(root(c),"source-$id").also{require(it.canonicalFile==it&&(!create||it.isDirectory||it.mkdir()))}
    }
    private fun sourcePath(c:Context,id:String,sha:String):File{
        require(p.sha.matches(sha));return File(sourceDir(c,id),"$sha.source").also{require(it.canonicalFile==it)}
    }
    internal fun source(c:Context,id:String,row:JSONObject,signal:CancellationSignal):Uri{
        val file=sourcePath(c,id,row.getString("sha256"))
        return Uri.fromFile(NexusKnowledgeSourcePin.verify(file,row.getString("sha256"),row.getLong("bytes"),signal::throwIfCanceled))
    }
    private fun capture(c:Context,id:String,uri:Uri,remaining:Long,signal:CancellationSignal):JSONObject{
        val dir=sourceDir(c,id,true)
        val ceiling=minOf(remaining,NexusPhoneBudget.spendable(dir))
        require(ceiling>0){"Storage or source extent exhausted while retaining Knowledge evidence"}
        val stage=File.createTempFile("source-",".pending",dir)
        try{
            val sha=if(uri.authority==com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY){
                require(stage.delete());NexusCloudOriginals.stage(c,uri,stage,ceiling){signal.isCanceled}
            }else{
                val digest=MessageDigest.getInstance("SHA-256")
                FileOutputStream(stage).use{out->
                    checkNotNull(c.contentResolver.openAssetFileDescriptor(uri,"r",signal)).use{fd->
                        val expected=fd.length;require(expected<=ceiling)
                        fd.createInputStream().use{input->
                            val block=ByteArray(128*1024);var bytes=0L
                            while(true){
                                signal.throwIfCanceled();val n=input.read(block);if(n<0)break
                                require(n>0&&n.toLong()<=ceiling-bytes)
                                digest.update(block,0,n);out.write(block,0,n);bytes+=n
                            }
                            require(bytes>0&&(expected<0||expected==bytes))
                        }
                    }
                    out.fd.sync()
                }
                p.hex(digest.digest())
            }
            signal.throwIfCanceled()
            require(stage.isFile&&stage.length() in 1..ceiling&&p.sha.matches(sha))
            val file=sourcePath(c,id,sha)
            if(!file.exists())require(stage.renameTo(file)&&file.setReadOnly()){"Could not seal exact source evidence"}
            NexusKnowledgeSourcePin.verify(file,sha,file.length(),signal::throwIfCanceled)
            val fd=android.system.Os.open(dir.path,android.system.OsConstants.O_RDONLY,0)
            try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
            return JSONObject().put("sha256",sha).put("bytes",file.length())
        }finally{stage.delete()}
    }
    private fun dispatch(c:Context,id:String,wait:Boolean=true){
        val constraints=Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()
        val request=OneTimeWorkRequestBuilder<NexusKnowledgeStudyWorker>().setInputData(workDataOf("id" to id))
            .setConstraints(constraints).build()
        val operation=WorkManager.getInstance(c).enqueueUniqueWork(name(id),ExistingWorkPolicy.KEEP,request)
        if(wait)operation.result.get(30,TimeUnit.SECONDS)
    }
    fun recover(c:Context){
        // Scheduling the same id again is idempotent when its WorkManager
        // job is still queued/running. This closes the crash window between
        // durable source admission and scheduler submission.
        Index(c).use{index->
            var complete=true
            visit(c){id->
                val observed=index.state(id,stamp(c,id))
                if(observed in terminalStates){if(sourceDir(c,id).isDirectory)release(c,id);return@visit}
                val row=runCatching{read(c,id)}.getOrNull()
                if(row==null){complete=false;return@visit}
                index.put(id,row,stamp(c,id))
                if(row.optString("state") in activeStates)runCatching{dispatch(c,id,wait=false)}
                else if(row.optString("state") in terminalStates)release(c,id)
            }
            index.completed(complete)
        }
        // Interrupted source capture never authorizes learning. Reclaim
        // only an orphaned private batch with no durable admission, and
        // never race a live capture.
        java.nio.file.Files.newDirectoryStream(root(c).toPath(),"source-*").use{paths->
            for(entry in paths){
                val id=entry.fileName.toString().removePrefix("source-")
                if(!p.sha.matches(id)||path(c,id).exists()||File(path(c,id).path+".bak").exists())continue
                runCatching{RandomAccessFile(lock(c,id),"rw").use{file->
                    file.channel.tryLock()?.use{if(!path(c,id).exists()&&!File(path(c,id).path+".bak").exists())release(c,id)}
                }}
            }
        }
    }
    fun release(c:Context,id:String){
        val dir=sourceDir(c,id)
        if(!dir.isDirectory)return
        // Only this batch's disposable, verified private evidence copies.
        // Never remove the original provider item or a signed Knowledge.
        dir.listFiles()?.forEach{file->
            if(file.canonicalFile==file&&file.isFile&&(p.sha.matches(file.name.removeSuffix(".source"))||file.name.endsWith(".pending")))
                file.delete()
        }
        dir.delete()
    }
    private const val schema="nexus.independent-study-batch/1"
    private const val statusSchema="nexus.independent-study-status/1"
    private fun statusPath(c:Context,id:String):File{
        require(p.sha.matches(id))
        return File(root(c),"$id.status").also{require(it.canonicalFile==it)}
    }
    private fun readWire(file:File):Pair<String,JSONObject>?{
        if(!file.exists()&&!File(file.path+".bak").exists())return null
        return try{
            val wire=AtomicFile(file).openRead().use{
                val size=it.channel.size()
                require(size>=66L&&NexusJournalWire.admitLocal(size)){"Insufficient working memory for this exact Knowledge journal"}
                it.readBytes().toString(Charsets.UTF_8)
            }
            val digest=wire.substringBefore('\n');val body=wire.substringAfter('\n')
            require(p.sha.matches(digest)&&p.digest(body)==digest)
            digest to JSONObject(body)
        }catch(e:Exception){throw IllegalStateException("Retained Knowledge evidence batch unavailable",e)}
    }
    private fun writeWire(file:File,row:JSONObject):String{
        val body=row.toString()
        val raw=p.utf8(body)
        require(NexusJournalWire.admitLocal(raw.size.toLong())&&raw.size.toLong()+65<=NexusPhoneBudget.spendable(checkNotNull(file.parentFile)))
        val digest=p.digest(body)
        val atom=AtomicFile(file);val out=atom.startWrite()
        try{
            out.write(p.utf8("$digest\n"));out.write(raw)
            atom.finishWrite(out)
        }catch(e:Throwable){atom.failWrite(out);throw e}
        return digest
    }
    private fun status(id:String,base:String,row:JSONObject)=JSONObject().put("schema",statusSchema).put("id",id)
        .put("base",base).put("state",row.getString("state")).put("detail",row.getString("detail"))
        .put("updated",row.optLong("updated",row.optLong("created"))).apply{
            if(row.has("resultRevision"))put("resultRevision",row.getString("resultRevision"))
        }
    private fun checkedStatus(id:String,row:JSONObject):JSONObject{
        require(row.getString("schema")==statusSchema&&row.getString("id")==id&&p.sha.matches(row.getString("base")))
        return row
    }
    @Synchronized fun read(c:Context,id:String):JSONObject?{
        val (digest,row)=readWire(path(c,id))?:return null
        require(row.getString("schema")==schema&&row.getString("id")==id)
        // The large input manifest is immutable. Every small lifecycle
        // advance is bound to the exact original manifest rather than
        // rewriting its full purpose and source roster on every callback.
        readWire(statusPath(c,id))?.second?.let{change->
            checkedStatus(id,change)
            require(change.getString("base")==digest){"Knowledge input manifest changed"}
            for(key in listOf("state","detail","updated","resultRevision"))if(change.has(key))row.put(key,change.get(key))
        }
        indexed(c,id,row)
        return row
    }
    @Synchronized private fun save(c:Context,id:String,row:JSONObject){
        require(readWire(path(c,id))==null)
        val digest=writeWire(path(c,id),row)
        // A crash before this optional sidecar write leaves the intact
        // queued base and is recovered by the existing startup handoff.
        // The base is the commit boundary. A missing sidecar is equivalent
        // to its initial status and may be recreated on the first update.
        runCatching{writeWire(statusPath(c,id),status(id,digest,row))}
        indexed(c,id,row)
    }
    fun active(c:Context,namespace:String):String?{
        Index(c).use{index->
            // Finish legacy index discovery on first use if startup has
            // not completed it. Only missing/changed receipts are parsed.
            if(!index.complete()){
                var complete=true
                visit(c){id->
                    if(index.state(id,stamp(c,id))!=null)return@visit
                    val row=runCatching{read(c,id)}.getOrNull()
                    if(row==null)complete=false else index.put(id,row,stamp(c,id))
                }
                index.completed(complete)
            }
            var after:Index.Candidate?=null
            while(true){
                val page=index.active(namespace,after)
                if(page.isEmpty())return null
                for(candidate in page){
                    val row=runCatching{read(c,candidate.id)}.getOrNull()
                    if(row==null){index.forget(candidate.id);continue}
                    if(row.optString("namespace")!=namespace||row.optString("state") !in activeStates)continue
                    if(row.optString("state")=="queued")runCatching{dispatch(c,candidate.id,wait=false)}
                    return candidate.id
                }
                after=page.last()
            }
        }
    }
    fun enqueue(c:Context,row:JSONObject,purpose:String,originals:List<Uri>,documents:List<Uri>,shapes:List<Uri>,
                fps:Int,artist:String,project:String?,signal:CancellationSignal,libraryProof:JSONArray?=null):String{
        val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
        require(pin.kind=="knowledge"&&NexusKnowledgeFiles.canEvolveLocally(c,row))
        NexusKnowledgeIntake.problem(pin.profile,purpose,row,originals.size,documents.size,shapes.size,0,artist,fps)
            ?.let{throw IllegalArgumentException(it)}
        val id=if(libraryProof==null)p.digest(UUID.randomUUID().toString()+":"+pin.namespace)
            else p.digest(JSONObject().put("parent",pin.sha).put("proof",libraryProof))
        if(libraryProof!=null){
            require(pin.profile=="K01"&&libraryProof.length()==originals.size)
            NexusKnowledgeAutonomy.checkEvidence(c,libraryProof,signal)
            read(c,id)?.let{previous->
                require(p.same(JSONObject().put("proof",previous.getJSONArray("libraryProof")),JSONObject().put("proof",libraryProof)))
                if(previous.optString("state") in setOf("queued","running","retrying"))runCatching{dispatch(c,id)}
                return id
            }
        }
        val admission=NexusKnowledgeFiles.studyEvolutionAdmission(c,pin)
        var remaining=NexusNativeTaskOptions.positiveInteger(admission.resources,"read_bytes")
        val sealed=linkedMapOf<Uri,JSONObject>()
        fun exact(items:List<Uri>):JSONArray=JSONArray(items.map{uri->
            signal.throwIfCanceled()
            sealed[uri]?:capture(c,id,uri,remaining,signal).also{source->
                remaining=Math.subtractExact(remaining,source.getLong("bytes"));sealed[uri]=source
            }
        })
        RandomAccessFile(lock(c,id),"rw").use{lockFile->checkNotNull(lockFile.channel.tryLock()).use{
        if(libraryProof!=null)read(c,id)?.let{previous->
            require(p.same(JSONObject().put("proof",previous.getJSONArray("libraryProof")),JSONObject().put("proof",libraryProof)))
            if(previous.optString("state") in setOf("queued","running","retrying"))runCatching{dispatch(c,id)}
            return id
        }
        try{
            val batch=JSONObject().put("schema",schema).put("id",id).put("namespace",pin.namespace).put("profile",pin.profile)
                .put("parent",pin.revision).put("parentSha",pin.sha).put("purpose",purpose).put("originals",exact(originals))
                .put("documents",exact(documents)).put("shapes",exact(shapes)).put("fps",fps).put("artist",artist)
                .put("project",project.orEmpty()).put("state","queued").put("detail","Exact new source bytes retained")
                .put("created",System.currentTimeMillis())
            if(libraryProof!=null){
                NexusKnowledgeAutonomy.checkEvidence(c,libraryProof,signal)
                val captured=batch.getJSONArray("originals")
                for(i in 0 until captured.length())require(captured.getJSONObject(i).getString("sha256")==libraryProof.getJSONObject(i).getString("sha"))
                batch.put("libraryProof",libraryProof)
            }
            save(c,id,batch)
        }catch(e:Throwable){
            if(!path(c,id).exists())release(c,id)
            throw e
        }
        }}
        // Keep the committed batch even when WorkManager has not yet
        // accepted it. Startup recovery will submit this exact same batch.
        runCatching{dispatch(c,id)}
        return id
    }
    @Synchronized fun state(c:Context,id:String,status:String,detail:String,revision:String?=null){
        val sidecar=statusPath(c,id)
        val row=readWire(sidecar)?.second?.let{checkedStatus(id,it)}?:run{
            val (digest,base)=readWire(path(c,id))?:return
            require(base.getString("schema")==schema&&base.getString("id")==id)
            this.status(id,digest,base)
        }
        row.put("state",status).put("detail",detail).put("updated",System.currentTimeMillis())
        if(revision!=null)row.put("resultRevision",revision)
        writeWire(sidecar,row)
        // Do not reopen the large base on every progress callback. A
        // missing index entry can be rebuilt from the exact committed base.
        runCatching{Index(c).use{index->if(!index.update(id,row,stamp(c,id)))read(c,id)}}
    }
    /** Resource/cancellation/transport pauses are retryable, while an
     * actual changed exact input or structural rejection requires new
     * evidence rather than endlessly rerunning the same failed batch. */
    internal fun retryable(error:Throwable):Boolean{
        if(error is NexusPhoneBudget.NotReady||error is InterruptedException||
            error is java.io.InterruptedIOException||error is android.os.OperationCanceledException||error is LinkageError)return true
        val message=error.message.orEmpty()
        if(listOf("E_INTEGRITY","E_SCOPE","E_SIGNATURE","The exact Knowledge evidence snapshot is missing or changed",
                "Autonomous study source identity or original changed","independently confirmed Character observation changed")
            .any{message.contains(it,ignoreCase=true)})return false
        if(listOf("E_RESOURCE","E_BUDGET","E_UNAVAILABLE","E_PENDING","E_IO",
                "temporarily unavailable","Another learning or preparation job","signer","signing key","not currently authorized")
            .any{message.contains(it,ignoreCase=true)})return true
        return error is java.net.SocketTimeoutException||error is java.net.ConnectException||error is java.net.UnknownHostException
    }
}
class NexusKnowledgeStudyWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    private fun foreground(id:String,profile:String):ForegroundInfo{
        val c=applicationContext
        val channel="nexus-independent-knowledge"
        c.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel,"Knowledge learning",NotificationManager.IMPORTANCE_LOW))
        val note=Notification.Builder(c,channel).setSmallIcon(android.R.drawable.ic_menu_gallery)
            .setContentTitle("Asterion Knowledge · $profile").setContentText("Learning from your selected evidence").setOngoing(true).build()
        return ForegroundInfo(maxOf(1,id.take(7).toInt(16)),note,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
    override fun doWork():Result{
        val c=applicationContext
        val id=inputData.getString("id")?:return Result.failure()
        val q=try{NexusKnowledgeStudyQueue.read(c,id)}catch(e:Exception){return Result.failure()}?:return Result.failure()
        val learning=NexusBackgroundLearningDemand.observe(c,signal)
        return try{
            signal.throwIfCanceled()
            if(q.optString("state") in setOf("complete","comparison-retained"))return Result.success()
            val namespace=q.getString("namespace");val profile=q.getString("profile")
            setForegroundAsync(foreground(id,profile)).get()
            NexusPhoneBudget.exclusive(c,signal){
                // If process death interrupted the queue update after the
                // native publication, return the actual retained revision.
                NexusKnowledgeFiles.studyBatchResult(c,namespace,id)?.let{already->
                    val selected=NexusKnowledgeFiles.current(c,namespace)?.optString("sha256")==already.getString("sha256")
                    NexusKnowledgeStudyQueue.state(c,id,if(selected)"complete" else "comparison-retained",
                        "Recovered the exact signed result",already.getString("revision"))
                    NexusKnowledgeStudyQueue.release(c,id)
                    return@exclusive
                }
                val prior=NexusKnowledgeFiles.resolve(c,namespace,q.getString("parentSha"))
                require(prior.getString("revision")==q.getString("parent")&&prior.getString("profile")==profile)
                val head=checkNotNull(NexusKnowledgeFiles.current(c,namespace))
                val proof=q.optJSONArray("libraryProof")
                fun current(){
                    if(proof!=null){
                        require(NexusKnowledgeFiles.current(c,namespace)?.optString("sha256")==q.getString("parentSha"))
                        NexusKnowledgeAutonomy.checkEvidence(c,proof,signal)
                    }
                }
                current()
                require(head.getString("profile")==profile)
                fun refs(key:String):List<Uri>{
                    val rows=q.getJSONArray(key)
                    return (0 until rows.length()).map{NexusKnowledgeStudyQueue.source(c,id,rows.getJSONObject(it),signal)}
                }
                val originals=refs("originals");val documents=refs("documents");val shapes=refs("shapes")
                NexusKnowledgeStudyQueue.state(c,id,"running","Reopening the current Knowledge")
                val next=NexusVisualKnowledge.create(c,profile,q.getString("purpose"),originals,head,emptyList(),signal,
                    q.getInt("fps"),q.getString("artist"),documents,shapes,NexusKnowledgeFiles.binding(head),q.optString("project"),
                    intakeBatch=id,beforeCommit=::current,
                    exactOriginals=proof?.let{a->(0 until a.length()).map{a.getJSONObject(it).getString("sha")}},
                    characterStudyEvidence=proof?.takeIf{a->(0 until a.length()).all{a.getJSONObject(it).has("characterStudyRole")}}){step->NexusKnowledgeStudyQueue.state(c,id,"running",step)}
                NexusKnowledgeStudyQueue.state(c,id,if(next.optBoolean("selected"))"complete" else "comparison-retained",
                    if(next.optBoolean("measurementNoChange"))"No supported new measurement; the current Knowledge is unchanged"
                    else if(next.optBoolean("selected"))"New Knowledge revision selected" else "Comparison retained; previous revision remains selected",
                    next.getString("revision"))
                NexusKnowledgeStudyQueue.release(c,id)
                NexusPhoneBudget.changed(profile)
            }
            Result.success()
        }catch(e:Exception){
            val message=learning.reason()?:e.message?:"Knowledge learning did not finish"
            val waiting=learning.reason()!=null||signal.isCanceled||NexusKnowledgeStudyQueue.retryable(e)
            NexusKnowledgeStudyQueue.state(c,id,if(waiting)"retrying" else "failed",message)
            if(waiting)Result.retry() else {
                // A failed exact comparison never becomes a new revision.
                // Keep its durable receipt, not the disposable private
                // original copies; the user's actual source is untouched.
                NexusKnowledgeStudyQueue.release(c,id);Result.success()
            }
        }catch(e:LinkageError){
            NexusKnowledgeStudyQueue.state(c,id,"retrying","Native Knowledge runtime is temporarily unavailable")
            Result.retry()
        }finally{learning.close()}
    }
}
