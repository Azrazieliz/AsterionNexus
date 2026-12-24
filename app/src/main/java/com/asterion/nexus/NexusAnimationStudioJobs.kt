package com.asterion.nexus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.TimeUnit

/** An ordinary animation is a durable exact take and producer pin. Native
 * windows and final media recovery use the existing Director custody. */
internal object NexusAnimationStudioJobs {
    private val p=NexusCorpusProtocol
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-animation-studio-jobs").also{check(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
    private fun file(c:Context,id:String)=AtomicFile(File(root(c),"$id.json")).also{require(p.uuid.matches(id))}
    @Synchronized fun read(c:Context,id:String):JSONObject?{
        val f=file(c,id);if(!f.baseFile.exists()&&!File(f.baseFile.path+".bak").exists())return null
        val row=JSONObject(f.readFully().toString(Charsets.UTF_8));val q=row.getJSONObject("request")
        require(row.getString("schema")=="nexus.animation-studio-job/1"&&row.getString("id")==id&&q.getString("id")==id&&
            row.getString("requestDigest")==p.digest(q)&&row.getLong("generation")>0)
        return row
    }
    @Synchronized private fun write(c:Context,row:JSONObject){
        val f=file(c,row.getString("id"));val out=f.startWrite();try{out.write(p.utf8(row.toString()));f.finishWrite(out)}catch(e:Throwable){f.failWrite(out);throw e}
    }
    private fun name(id:String,generation:Long)="nexus-e04-studio-$id-$generation"
    private fun schedule(c:Context,row:JSONObject){
        val id=row.getString("id");val generation=row.getLong("generation")
        val request=OneTimeWorkRequestBuilder<NexusAnimationStudioWorker>().setInputData(workDataOf("id" to id,"generation" to generation))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork(name(id,generation),ExistingWorkPolicy.KEEP,request).result.get(30,TimeUnit.SECONDS)
    }
    @Synchronized fun enqueue(c:Context,project:String?,mode:NexusAnimationStudioPlan.Mode,plan:String,knowledge:List<JSONObject>,references:List<E04Original>,seconds:Int,fps:Int,loop:Boolean,
                              format:NexusAnimationStudioPlan.Format,sounds:List<E04Sound>,signal:CancellationSignal,rigModel:NexusIntegratedResults.Saved?=null,steps:Int?=null,resolution:Pair<Int,Int>?=null):String{
        require(knowledge.all{NexusVisualKnowledge.accepts(it,"E04")&&it.optString("project").let{p->p.isBlank()||p==project.orEmpty()}})
        require(knowledge.isNotEmpty()||references.isNotEmpty()||plan.isNotBlank()||rigModel!=null){"Choose Knowledge, a plan or an original illustration"}
        val producer=NexusOrdinaryVisualEdition.open(c,"E04",signal)
        val layout=NexusVisualKnowledge.read(c,producer,signal){native->
            val info=JSONObject(native.request(JSONObject().put("method","nativeAnimationSequence").put("mode","inspect").put("studioControls",true).put("expected",producer.revision).toString()))
            require(info.getString("revision")==producer.revision&&info.getString("namespace")==producer.namespace)
            info
        }
        if(steps!=null)require(steps in 1..layout.getInt("maximumFlowSteps")){"The selected learned edition supports up to "+layout.getInt("maximumFlowSteps")+" integration steps"}
        val detail=resolution?.takeUnless{it.first==layout.getInt("width")&&it.second==layout.getInt("height")}
        detail?.let{val expanded=NexusAnimationDetail.layout(layout,it.first,it.second);require(expanded.memory()<Runtime.getRuntime().maxMemory()/2){"The selected resolution exceeds available working memory"}}
        val guide=if(mode==NexusAnimationStudioPlan.Mode.RIG&&knowledge.none{it.optString("profile")=="K06"})
            NexusAnimationRigGuide.create(c,producer,layout,requireNotNull(rigModel),project.orEmpty(),plan,knowledge,references,fps,loop,steps,signal)else null
        val surface=if(mode==NexusAnimationStudioPlan.Mode.RIG)NexusAnimationRigMotion.construct(c,requireNotNull(rigModel),project.orEmpty(),knowledge,Math.multiplyExact(seconds,fps),fps,loop,signal,guide?.law)else null
        val take=NexusAnimationStudioPlan.build(project,mode,plan,knowledge,references,seconds,fps,loop,sounds,surface,layout.getInt("contextCapacity"),steps,detail,guide?.id)
        require(format!=NexusAnimationStudioPlan.Format.APNG||sounds.isEmpty()){"Choose video format to keep the selected synchronized sound"}
        val chosen=JSONArray(knowledge.map{row->val selected=NexusKnowledgeFiles.requireStudySelection(c,row)
            JSONObject().put("uri",NexusPrivateReviewSource.uri(c,selected).toString()).put("manifest",row.getString("manifestChunk"))})
        val key=NexusAnimationTakes.save(NexusAnimationTakes.base(c,producer),take)
        val id=UUID.randomUUID().toString();val q=JSONObject().put("id",id).put("producer",NexusPrivateReviewSource.uri(c,producer).toString())
            .put("take",key).put("project",project.orEmpty()).put("knowledge",chosen).put("format",format.name)
        val row=JSONObject().put("schema","nexus.animation-studio-job/1").put("id",id).put("request",q).put("requestDigest",p.digest(q))
            .put("generation",1L).put("state","queued").put("message","Animation queued").put("updated",System.currentTimeMillis())
        signal.throwIfCanceled();write(c,row);schedule(c,row);return id
    }
    fun latest(c:Context,project:String?)=root(c).listFiles().orEmpty().filter{it.name.endsWith(".json")}
        .mapNotNull{runCatching{read(c,it.name.removeSuffix(".json"))}.getOrNull()}
        .filter{it.getJSONObject("request").getString("project")==project.orEmpty()}.maxByOrNull{it.getLong("updated")}
    @Synchronized fun current(c:Context,id:String,generation:Long)=read(c,id)?.takeIf{it.getLong("generation")==generation&&it.getString("state") in setOf("queued","running")}
    @Synchronized fun update(c:Context,id:String,generation:Long,state:String,message:String):Boolean{
        val row=current(c,id,generation)?:return false;row.put("state",state).put("message",message.take(500)).put("updated",System.currentTimeMillis());write(c,row);return true
    }
    @Synchronized fun pause(c:Context,id:String){val row=read(c,id)?:return;if(row.getString("state") !in setOf("queued","running"))return
        val g=row.getLong("generation");row.put("generation",Math.addExact(g,1L)).put("state","paused").put("message","Paused; completed rendering windows retained").put("updated",System.currentTimeMillis());write(c,row);WorkManager.getInstance(c).cancelUniqueWork(name(id,g))}
    @Synchronized fun resume(c:Context,id:String){val row=read(c,id)?:return;require(row.getString("state") in setOf("paused","blocked"));row.put("generation",Math.addExact(row.getLong("generation"),1L)).put("state","queued").put("message","Continuing the same animation").put("updated",System.currentTimeMillis());write(c,row);schedule(c,row)}
    fun recover(c:Context){for(f in root(c).listFiles().orEmpty().filter{it.name.endsWith(".json")})runCatching{val row=read(c,f.name.removeSuffix(".json"))?:return@runCatching;if(row.getString("state") in setOf("queued","running"))schedule(c,row)}}
    internal class Busy:java.io.IOException("Animation production is already active")
    internal fun <T> locked(c:Context,id:String,run:()->T):T{require(p.uuid.matches(id));return RandomAccessFile(File(root(c),"$id.lock"),"rw").use{handle->val lock=try{handle.channel.tryLock()}catch(_:java.nio.channels.OverlappingFileLockException){null};(lock?:throw Busy()).use{run()}}}
    fun result(c:Context,row:JSONObject,signal:CancellationSignal):NexusDirectorResultOpen.Target?{
        val q=row.getJSONObject("request");val pin=NexusPrivateReviewSource.parse(c,Uri.parse(q.getString("producer")));val key=q.getString("take")
        if(!NexusAnimationTakes.published(NexusAnimationTakes.base(c,pin),key))return null
        val exact=NexusIntegratedResults.sequence(c,pin,key);NexusIntegratedResults.verify(exact.file,exact.saved,signal)
        require(exact.take.project==q.getString("project"));return NexusDirectorResultOpen.capture(pin,key,exact)
    }
}
class NexusAnimationStudioWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    private fun foreground(id:String):ForegroundInfo{
        val c=applicationContext;val channel="nexus-animation-studio";c.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(channel,"Animation production",NotificationManager.IMPORTANCE_LOW))
        val notification=Notification.Builder(c,channel).setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("Asterion Animation").setContentText("Constructing the selected sequence").setOngoing(true).build()
        return ForegroundInfo(maxOf(1,id.replace("-","").take(7).toInt(16)),notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
    override fun doWork():Result{
        val c=applicationContext;val id=inputData.getString("id")?:return Result.failure();val generation=inputData.getLong("generation",-1)
        if(NexusAnimationStudioJobs.current(c,id,generation)==null)return Result.success()
        return try{setForegroundAsync(foreground(id)).get();NexusAnimationStudioJobs.locked(c,id){
            val row=NexusAnimationStudioJobs.current(c,id,generation)?:return@locked Result.success();val q=row.getJSONObject("request")
            fun progress(message:String){signal.throwIfCanceled();if(!NexusAnimationStudioJobs.update(c,id,generation,"running",message))throw android.os.OperationCanceledException()}
            val pin=NexusPrivateReviewSource.parse(c,Uri.parse(q.getString("producer")));val key=q.getString("take");val base=NexusAnimationTakes.base(c,pin)
            val take=NexusAnimationTakes.read(base,key);require(take.project==q.getString("project")&&take.studioBrief!=null)
            fun exact(){
                signal.throwIfCanceled();require(NexusAnimationStudioJobs.current(c,id,generation)!=null)
                require(NexusControlAssetWork.general(c,"E04")==pin){"The approved Animation edition changed; the original take has been preserved"}
                val sources=q.getJSONArray("knowledge");val hashes=(0 until sources.length()).map{i->
                    val entry=sources.getJSONObject(i);val source=NexusPrivateReviewSource.parse(c,Uri.parse(entry.getString("uri")))
                    val metadata=NexusKnowledgeFiles.metadata(c,source);require(metadata.getString("manifestChunk")==entry.getString("manifest"));NexusKnowledgeFiles.requireStudySelection(c,metadata);source.sha
                };require(hashes==take.knowledge)
            }
            progress("Opening exact Animation take and Knowledge")
            if(!NexusAnimationTakes.published(base,key)){
                exact();val completed=NexusAnimationSequence.run(c,pin,take,signal,consent=NexusDirectorReview.gate(pin,take),ordinaryCurrent=::exact,report=::progress)
                require(completed==key)
            }
            val result=NexusIntegratedResults.sequence(c,pin,key);require(result.take==take);NexusIntegratedResults.verify(result.file,result.saved,signal)
            progress("Saving the completed animation to Library")
            NexusAnimationLibrary.publish(c,pin,result,NexusAnimationStudioPlan.Format.valueOf(q.getString("format")),signal)
            val rigs=if(take.shots.any{it.surface?.skin!=null}){
                progress("Saving the reusable animated model to Library");NexusAnimationLibrary.publishRig(c,pin,result,signal)
            }else emptyList()
            NexusAnimationStudioJobs.update(c,id,generation,"complete",if(rigs.isEmpty())"Animation saved to Library" else "Video and animated model saved to Library");Result.success()
        }}catch(e:NexusAnimationStudioJobs.Busy){Result.retry()}catch(e:Exception){
            if(isStopped||signal.isCanceled||NexusAnimationStudioJobs.current(c,id,generation)==null)Result.success()
            else{NexusAnimationStudioJobs.update(c,id,generation,"blocked",e.message?:"Animation production unavailable");Result.failure()}
        }catch(e:LinkageError){NexusAnimationStudioJobs.update(c,id,generation,"blocked","The matching Animation runtime is unavailable");Result.failure()}
    }
}
