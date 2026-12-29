package com.asterion.nexus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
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
    private fun ids(c:Context):Set<String>{
        val result=linkedSetOf<String>()
        java.nio.file.Files.newDirectoryStream(root(c).toPath()).use{paths->
            for(path in paths){
                val name=path.fileName.toString()
                val id=when{ name.endsWith(".json.bak")->name.removeSuffix(".json.bak")
                    name.endsWith(".json")->name.removeSuffix(".json")
                    else->null }
                if(id!=null&&p.sha.matches(id))result.add(id)
            }
        }
        return result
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
    private fun dispatch(c:Context,id:String){
        val constraints=Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()
        val request=OneTimeWorkRequestBuilder<NexusKnowledgeStudyWorker>().setInputData(workDataOf("id" to id))
            .setConstraints(constraints).build()
        WorkManager.getInstance(c).enqueueUniqueWork(name(id),ExistingWorkPolicy.KEEP,request).result.get(30,TimeUnit.SECONDS)
    }
    fun recover(c:Context){
        // Scheduling the same id again is idempotent when its WorkManager
        // job is still queued/running. This closes the crash window between
        // durable source admission and scheduler submission.
        val known=ids(c)
        for(id in known){
            val row=runCatching{read(c,id)}.getOrNull()?:continue
            if(row.optString("state") in setOf("queued","running","retrying"))runCatching{dispatch(c,id)}
            else if(row.optString("state") in setOf("complete","comparison-retained"))release(c,id)
        }
        // Interrupted source capture never authorizes learning. Reclaim
        // only an orphaned private batch with no durable admission, and
        // never race a live capture.
        java.nio.file.Files.newDirectoryStream(root(c).toPath(),"source-*").use{paths->
            for(entry in paths){
                val id=entry.fileName.toString().removePrefix("source-")
                if(!p.sha.matches(id)||id in known)continue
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
    }
    fun active(c:Context,namespace:String):String?{
        var newest:JSONObject?=null
        for(id in ids(c)){
            val row=runCatching{read(c,id)}.getOrNull()?:continue
            val previousTime=newest?.let{it.optLong("updated",it.optLong("created"))}?:0L
            if(row.optString("namespace")==namespace&&row.optString("state") in setOf("queued","running","retrying")&&
                row.optLong("updated",row.optLong("created"))>=previousTime)newest=row
        }
        newest?.takeIf{it.optString("state")=="queued"}?.let{runCatching{dispatch(c,it.getString("id"))}}
        return newest?.getString("id")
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
            val waiting=learning.reason()!=null||signal.isCanceled||message.startsWith("Another learning or preparation job")
            NexusKnowledgeStudyQueue.state(c,id,if(waiting||runAttemptCount<3)"retrying" else "failed",message)
            if(waiting||runAttemptCount<3)Result.retry() else Result.success()
        }finally{learning.close()}
    }
}
