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
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Exact owner-selected evidence arrives in a file's durable ordinary
 * learning inbox. No File Creator, external inference or artificial source
 * labels are used. The native learner hashes actual bytes at observation;
 * a replay after publication rejoins the same signed revision. */
internal object NexusKnowledgeStudyQueue{
    private val p=NexusCorpusProtocol
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"independent-knowledge-study").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdir()||it.isDirectory))
    }
    private fun path(c:Context,id:String):File{
        require(p.sha.matches(id));return File(root(c),"$id.json").also{require(it.canonicalFile==it)}
    }
    private fun name(namespace:String)="nexus-independent-study:$namespace"
    private const val schema="nexus.independent-study-batch/1"
    @Synchronized fun read(c:Context,id:String):JSONObject?{
        val file=path(c,id);if(!file.exists()&&!File(file.path+".bak").exists())return null
        return try{
            val wire=AtomicFile(file).openRead().use{
                require(it.channel.size() in 66L..(16L shl 20));it.readBytes().toString(Charsets.UTF_8)
            }
            val json=wire.substringAfter('\n');require(p.digest(json)==wire.substringBefore('\n'))
            JSONObject(json).also{require(it.getString("schema")==schema&&it.getString("id")==id)}
        }catch(e:Exception){throw IllegalStateException("Retained Knowledge evidence batch unavailable",e)}
    }
    @Synchronized private fun save(c:Context,id:String,row:JSONObject){
        val wire=row.toString();val atom=AtomicFile(path(c,id));val out=atom.startWrite()
        try{out.write(p.utf8(p.digest(wire)+"\n"+wire));atom.finishWrite(out)}
        catch(e:Throwable){atom.failWrite(out);throw e}
    }
    fun active(c:Context,namespace:String):String?{
        var newest:JSONObject?=null
        java.nio.file.Files.newDirectoryStream(root(c).toPath(),"*.json").use{paths->
            for(path in paths){
                val id=path.fileName.toString().removeSuffix(".json")
                if(!p.sha.matches(id))continue
                val row=runCatching{read(c,id)}.getOrNull()?:continue
                if(row.optString("namespace")==namespace&&row.optString("state") in setOf("queued","running","retrying")&&
                    row.optLong("updated",row.optLong("created"))>=(newest?.optLong("updated",newest?.optLong("created")?:0)?:0)){
                    newest=row
                }
            }
        }
        return newest?.getString("id")
    }
    fun enqueue(c:Context,row:JSONObject,purpose:String,originals:List<Uri>,documents:List<Uri>,shapes:List<Uri>,
                fps:Int,artist:String,project:String?,signal:CancellationSignal):String{
        val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
        require(pin.kind=="knowledge"&&NexusKnowledgeFiles.canEvolveLocally(c,row))
        NexusKnowledgeIntake.problem(pin.profile,purpose,row,originals.size,documents.size,shapes.size,0,artist,fps)
            ?.let{throw IllegalArgumentException(it)}
        (originals+documents+shapes).distinct().forEach{signal.throwIfCanceled();NexusRetainedRead.retain(c,it)}
        val id=p.digest(UUID.randomUUID().toString()+":"+pin.namespace)
        fun uris(items:List<Uri>)=JSONArray(items.map(Uri::toString))
        val batch=JSONObject().put("schema",schema).put("id",id).put("namespace",pin.namespace).put("profile",pin.profile)
            .put("parent",pin.revision).put("parentSha",pin.sha).put("purpose",purpose).put("originals",uris(originals))
            .put("documents",uris(documents)).put("shapes",uris(shapes)).put("fps",fps).put("artist",artist)
            .put("project",project.orEmpty()).put("state","queued").put("detail","New evidence retained").put("created",System.currentTimeMillis())
        save(c,id,batch)
        val constraints=Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
        if((originals+documents+shapes).any{it.authority==com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY})
            constraints.setRequiredNetworkType(NetworkType.CONNECTED)
        val request=OneTimeWorkRequestBuilder<NexusKnowledgeStudyWorker>().setInputData(workDataOf("id" to id))
            .setConstraints(constraints.build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork(name(pin.namespace),ExistingWorkPolicy.APPEND_OR_REPLACE,request)
            .result.get(30,TimeUnit.SECONDS)
        return id
    }
    @Synchronized fun state(c:Context,id:String,status:String,detail:String,revision:String?=null){
        val row=read(c,id)?:return
        row.put("state",status).put("detail",detail).put("updated",System.currentTimeMillis())
        if(revision!=null)row.put("resultRevision",revision)
        save(c,id,row)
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
        return try{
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
                    return@exclusive
                }
                val prior=NexusKnowledgeFiles.resolve(c,namespace,q.getString("parentSha"))
                require(prior.getString("revision")==q.getString("parent")&&prior.getString("profile")==profile)
                val head=checkNotNull(NexusKnowledgeFiles.current(c,namespace))
                require(head.getString("profile")==profile)
                fun refs(key:String):List<Uri>{
                    val rows=q.getJSONArray(key)
                    return (0 until rows.length()).map{Uri.parse(rows.getString(it)).also{uri->
                        require(NexusRetainedRead.has(c,uri)){"The selected evidence document is no longer available"}
                    }}
                }
                val originals=refs("originals");val documents=refs("documents");val shapes=refs("shapes")
                NexusKnowledgeStudyQueue.state(c,id,"running","Reopening the current Knowledge")
                val next=NexusVisualKnowledge.create(c,profile,q.getString("purpose"),originals,head,emptyList(),signal,
                    q.getInt("fps"),q.getString("artist"),documents,shapes,NexusKnowledgeFiles.binding(head),q.optString("project"),
                    intakeBatch=id){step->NexusKnowledgeStudyQueue.state(c,id,"running",step)}
                NexusKnowledgeStudyQueue.state(c,id,if(next.optBoolean("selected"))"complete" else "comparison-retained",
                    if(next.optBoolean("selected"))"New Knowledge revision selected" else "Comparison retained; previous revision remains selected",
                    next.getString("revision"))
                NexusPhoneBudget.changed(profile)
            }
            Result.success()
        }catch(e:Exception){
            val message=e.message?:"Knowledge learning did not finish"
            NexusKnowledgeStudyQueue.state(c,id,if(runAttemptCount<3)"retrying" else "failed",message)
            if(runAttemptCount<3)Result.retry() else Result.success()
        }
    }
}
