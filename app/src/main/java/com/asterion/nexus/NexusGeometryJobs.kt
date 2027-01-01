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

/** E03 owns a durable native production request and a separate delivery
 * frontier. Viewer disposal does not cancel modeling. An already committed
 * result is reopened and published once; never generate a replacement. */
internal object NexusGeometryJobs {
    private val p=NexusCorpusProtocol
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-geometry-jobs").also{
        check(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun file(c:Context,id:String):AtomicFile{
        require(p.uuid.matches(id));return AtomicFile(File(root(c),"$id.json"))
    }
    @Synchronized fun read(c:Context,id:String):JSONObject?{
        val f=file(c,id)
        if(!f.baseFile.exists()&&!File(f.baseFile.path+".bak").exists())return null
        val row=JSONObject(f.readFully().toString(Charsets.UTF_8))
        val q=row.getJSONObject("request")
        require(row.getString("schema")=="nexus.geometry-job/1"&&row.getString("id")==id&&q.getString("id")==id&&
            row.getString("requestDigest")==p.digest(q)&&row.getLong("generation")>0)
        return row
    }
    @Synchronized private fun write(c:Context,row:JSONObject){
        val f=file(c,row.getString("id"));val out=f.startWrite()
        try{out.write(p.utf8(row.toString()));f.finishWrite(out)}
        catch(e:Throwable){f.failWrite(out);throw e}
    }
    private fun name(id:String,generation:Long)="nexus-e03-$id-$generation"
    private fun schedule(c:Context,row:JSONObject){
        val id=row.getString("id");val generation=row.getLong("generation")
        val request=OneTimeWorkRequestBuilder<NexusGeometryWorker>()
            .setInputData(workDataOf("id" to id,"generation" to generation))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
            .build()
        WorkManager.getInstance(c).enqueueUniqueWork(name(id,generation),ExistingWorkPolicy.KEEP,request)
            .result.get(30,TimeUnit.SECONDS)
    }
    @Synchronized fun enqueue(c:Context,project:String?,rows:List<JSONObject>,signal:CancellationSignal,reviewJob:String?=null,instruction:String="",originals:List<E04Original> = emptyList(),originalInitiative:String?=null,originalRepairOf:String?=null,originalProducer:NexusPrivateReviewSource.Binding?=null,authoredReferenceSource:String?=null,referenceRefit:JSONObject?=null,themeSelections:Map<String,NexusArtworkPlan.ThemeSelection> = emptyMap()):String{
        require((reviewJob==null||rows.isNotEmpty())&&rows.map{it.getString("namespace")}.distinct().size==rows.size)
        require(themeSelections.keys.all{key->rows.any{it.optString("profile")=="K03"&&it.getString("namespace")==key}}&&(reviewJob==null||themeSelections.isEmpty()))
        require((reviewJob==null||originals.isEmpty())&&originals.distinctBy{it.sha}.size==originals.size)
        require((originalInitiative==null)==(originalProducer==null))
        if(authoredReferenceSource!=null)require(p.sha.matches(authoredReferenceSource)&&originalInitiative!=null&&originals.size==1)
        if(referenceRefit!=null){require(originalRepairOf!=null&&originalInitiative!=null&&originals.isEmpty()&&authoredReferenceSource==null);NexusGeometryReferenceRepair.validate(referenceRefit)}
        val repair=originalRepairOf?.let{parentId->
            require(p.uuid.matches(parentId)&&originalInitiative!=null)
            val row=checkNotNull(read(c,parentId));val before=row.getJSONObject("request")
            require(row.getString("state")=="complete"&&before.optString("originalInitiative")==originalInitiative&&before.getString("project")==project.orEmpty())
            require(before.optString("authoredReferenceSource")==authoredReferenceSource.orEmpty())
            if(referenceRefit!=null){
                require(before.optString("instruction")==instruction&&!before.has("originalReferences")&&!before.has("referenceRefit"))
                val retained=checkNotNull(result(c,row,signal,false))
                val exact=NexusGeometryReferenceRepair.plan(NexusOriginalGeometryCorrection.retainedStudio(c,retained,signal))
                require(exact!=null&&p.same(exact,referenceRefit))
            }
            before
        }
        val id=if(originalRepairOf!=null)UUID.nameUUIDFromBytes(p.utf8("original-geometry-repair/"+originalInitiative+"/"+originalRepairOf+"/"+p.digest(instruction)+(referenceRefit?.let{"/"+p.digest(it)}?:""))).toString()
            else originalInitiative?:UUID.randomUUID().toString()
        originalInitiative?.let{initiative->
            require(p.uuid.matches(initiative)&&reviewJob==null&&instruction.isNotBlank())
            read(c,id)?.let{row->val q=row.getJSONObject("request")
                val retainedRefit=q.optJSONObject("referenceRefit")
                require(if(referenceRefit==null)retainedRefit==null else retainedRefit!=null&&p.same(retainedRefit,referenceRefit))
                require(NexusSpatialThemeComposition.selections(q.optJSONObject("themeSelections"))==themeSelections)
                require(q.optString("originalInitiative")==initiative&&q.optString("instruction")==instruction&&q.getString("project")==project.orEmpty()&&
                    q.optString("originalRepairOf")==originalRepairOf.orEmpty()&&q.optString("authoredReferenceSource")==authoredReferenceSource.orEmpty()&&q.getString("producer")==NexusPrivateReviewSource.uri(c,checkNotNull(originalProducer)).toString())
                return id
            }
        }
        val producer=if(reviewJob==null)NexusOrdinaryVisualEdition.open(c,"E03",signal) else NexusArtworkPrivateReview.open(c,reviewJob,signal).pin.also{require(it.profile=="E03")}
        if(originalProducer!=null)require(originalProducer==producer){"The frozen original Geometry edition changed before admission"}
        if(repair!=null)require(repair.getString("producer")==NexusPrivateReviewSource.uri(c,producer).toString()){"The native producer changed before the matched correction"}
        val knowledge=JSONArray(rows.map{row->
            val source=NexusKnowledgeFiles.requireStudySelection(c,row)
            JSONObject().put("uri",NexusPrivateReviewSource.uri(c,source).toString())
                .put("manifest",row.getString("manifestChunk"))
        })
        if(referenceRefit!=null)require(p.canonical(knowledge)==p.canonical(checkNotNull(repair).getJSONArray("knowledge")))
        val request=JSONObject().put("id",id).put("producer",NexusPrivateReviewSource.uri(c,producer).toString())
            .put("knowledge",knowledge).put("project",project.orEmpty()).put("seed",repair?.getString("seed")?:originalInitiative?:UUID.randomUUID().toString())
        if(themeSelections.isNotEmpty())request.put("themeSelections",NexusSpatialThemeComposition.selectionWire(themeSelections))
        originalInitiative?.let{request.put("originalInitiative",it)}
        originalRepairOf?.let{request.put("originalRepairOf",it)}
        reviewJob?.let{request.put("privateReviewJob",it)}
        if(instruction.isNotBlank()&&reviewJob==null)request.put("instruction",instruction)
        if(originals.isNotEmpty())request.put("originalReferences",JSONArray(originals.map{it.json()}))
        authoredReferenceSource?.let{request.put("authoredReferenceSource",it)}
        referenceRefit?.let{request.put("referenceRefit",it)}
        val row=JSONObject().put("schema","nexus.geometry-job/1").put("id",id).put("request",request)
            .put("requestDigest",p.digest(request)).put("generation",1L).put("state","queued")
            .put("message","Queued").put("updated",System.currentTimeMillis())
        signal.throwIfCanceled();write(c,row);schedule(c,row);return id
    }
    fun latest(c:Context,project:String?):JSONObject?=root(c).listFiles().orEmpty()
        .filter{it.name.endsWith(".json")}.mapNotNull{runCatching{read(c,it.name.removeSuffix(".json"))}.getOrNull()}
        .filter{it.getJSONObject("request").let{q->q.getString("project")==project.orEmpty()&&!q.has("originalInitiative")&&!q.has("privateReviewJob")}}.maxByOrNull{it.getLong("updated")}
    @Synchronized fun current(c:Context,id:String,generation:Long)=read(c,id)?.takeIf{
        it.getLong("generation")==generation&&it.getString("state") in setOf("queued","running")
    }
    @Synchronized fun update(c:Context,id:String,generation:Long,state:String,message:String):Boolean{
        val row=current(c,id,generation)?:return false
        row.put("state",state).put("message",message.take(300)).put("updated",System.currentTimeMillis())
        write(c,row);return true
    }
    @Synchronized fun pause(c:Context,id:String){
        val row=read(c,id)?:return
        if(row.getString("state") !in setOf("queued","running"))return
        val generation=row.getLong("generation")
        row.put("generation",Math.addExact(generation,1L)).put("state","paused").put("message","Paused · completed models retained")
            .put("updated",System.currentTimeMillis())
        write(c,row);WorkManager.getInstance(c).cancelUniqueWork(name(id,generation))
    }
    @Synchronized fun resume(c:Context,id:String){
        val row=read(c,id)?:return
        require(row.getString("state") in setOf("paused","blocked"))
        row.put("generation",Math.addExact(row.getLong("generation"),1L)).put("state","queued")
            .put("message","Continuing the same model").put("updated",System.currentTimeMillis())
        write(c,row);schedule(c,row)
    }
    fun recover(c:Context){
        for(f in root(c).listFiles().orEmpty().filter{it.name.endsWith(".json")}){
            runCatching{val row=read(c,f.name.removeSuffix(".json"))?:return@runCatching
                if(row.getString("state") in setOf("queued","running"))schedule(c,row)}
        }
    }
    internal class Busy:java.io.IOException("Geometry production is already active")
    internal fun <T> locked(c:Context,id:String,run:()->T):T{
        require(p.uuid.matches(id))
        return RandomAccessFile(File(root(c),"$id.lock"),"rw").use{handle->
            val lock=try{handle.channel.tryLock()}catch(_:java.nio.channels.OverlappingFileLockException){null}
            (lock?:throw Busy()).use{run()}
        }
    }
    @Synchronized fun finishReview(c:Context,id:String,generation:Long,result:NexusGeometryPrivateTrial.Result):Boolean{
        val row=current(c,id,generation)?:return false;val q=row.getJSONObject("request")
        require(q.getString("privateReviewJob")==result.job&&NexusPrivateReviewSource.parse(c,Uri.parse(q.getString("producer")))==result.pin)
        row.put("privateTrial",result.id).put("state","complete").put("message","Actual learned model ready for private inspection").put("updated",System.currentTimeMillis());write(c,row);return true
    }
    fun privateResult(c:Context,row:JSONObject,signal:CancellationSignal):NexusGeometryPrivateTrial.Result?{
        val q=row.getJSONObject("request");val id=row.optString("privateTrial");val review=q.optString("privateReviewJob")
        if(id.isEmpty()||review.isEmpty())return null
        val result=NexusGeometryPrivateTrial.reopen(c,review,id,signal)
        require(result.pin==NexusPrivateReviewSource.parse(c,Uri.parse(q.getString("producer"))))
        return result
    }
    fun result(c:Context,row:JSONObject,signal:CancellationSignal,cleanup:Boolean):NexusIntegratedResults.Saved?{
        val q=row.getJSONObject("request");val id=q.getString("id")
        if(q.has("privateReviewJob"))return null
        val result=if(cleanup)NexusIntegratedResults.recoverGeometry(c,id,signal)else{
            val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
                .appendPath("E03").appendPath(id).appendPath(NexusGeometryRetained.FILE).build()
            try{NexusIntegratedResults.resolve(c,uri).first}catch(_:Exception){return null}
        }?:return null
        val producer=NexusPrivateReviewSource.parse(c,Uri.parse(q.getString("producer")))
        require(result.profile=="E03"&&result.producer==producer.sha&&result.revision==producer.revision&&
            result.namespace==producer.namespace&&result.project.orEmpty()==q.getString("project"))
        val (_,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,result))
        val receipt=JSONObject(File(file.parentFile,"receipt.json").readText()).getJSONObject("nativeResult").getJSONObject("geometryStudio")
        require(receipt.getString("job")==id&&receipt.getString("requestDigest")==row.getString("requestDigest"))
        NexusIntegratedResults.verify(file,result,signal);NexusIntegratedResults.geometryState(c,result,signal)
        NexusGeometryRetained.checkEditableReceipt(receipt,result)
        return result
    }
}
class NexusGeometryWorker(c:Context,parameters:WorkerParameters):Worker(c,parameters){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    private fun foreground(id:String):ForegroundInfo{
        val channel="nexus-geometry-production"
        val manager=applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel,"3D model creation",NotificationManager.IMPORTANCE_LOW))
        val notification=Notification.Builder(applicationContext,channel).setSmallIcon(android.R.drawable.ic_menu_gallery)
            .setContentTitle("Asterion 3D").setContentText("Constructing your model").setOngoing(true).build()
        return ForegroundInfo(maxOf(1,id.replace("-","").take(7).toInt(16)),notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
    override fun doWork():Result{
        val c=applicationContext;val id=inputData.getString("id")?:return Result.failure()
        val generation=inputData.getLong("generation",-1)
        val admitted=NexusGeometryJobs.current(c,id,generation)?:return Result.success()
        admitted.getJSONObject("request").optString("originalInitiative").takeIf{it.isNotBlank()}?.let{initiative->
            if(NexusOriginalInitiative.abandonedVisualJob(c,initiative)){
                NexusGeometryJobs.update(c,id,generation,"paused","Original initiative no longer active; exact native request retained")
                return Result.success()
            }
        }
        val background=if(admitted.getJSONObject("request").has("originalInitiative"))NexusBackgroundLearningDemand.observe(c,signal)else null
        val power=if(background!=null)NexusOriginalInitiative.powerWatch(c,signal,admitted.getJSONObject("request").getString("originalInitiative"))else null
        return try{
            setForegroundAsync(foreground(id)).get()
            NexusGeometryJobs.locked(c,id){
                val row=NexusGeometryJobs.current(c,id,generation)?:return@locked Result.success()
                fun progress(message:String){
                    signal.throwIfCanceled()
                    if(!NexusGeometryJobs.update(c,id,generation,"running",message))throw android.os.OperationCanceledException()
                }
                progress("Checking retained model")
                val q=row.getJSONObject("request")
                q.optString("originalInitiative").takeIf{it.isNotBlank()}?.let{NexusOriginalInitiative.checkVisualJob(c,it,id,q.getString("producer"),signal)}
                fun selectedRows():List<JSONObject>{val selected=q.getJSONArray("knowledge");return (0 until selected.length()).map{i->
                    signal.throwIfCanceled();val input=selected.getJSONObject(i)
                    val source=NexusPrivateReviewSource.parse(c,Uri.parse(input.getString("uri")))
                    val actual=NexusKnowledgeFiles.metadata(c,source)
                    require(actual.getString("manifestChunk")==input.getString("manifest"))
                    NexusKnowledgeFiles.requireStudySelection(c,actual);actual
                }}
                if(q.has("privateReviewJob")){
                    val pin=NexusPrivateReviewSource.parse(c,Uri.parse(q.getString("producer")))
                    val review=q.getString("privateReviewJob");require(NexusArtworkPrivateReview.open(c,review,signal).pin==pin)
                    val result=NexusGeometryPrivateTrial.run(c,review,q.getString("project"),selectedRows(),q.getString("seed"),signal,::progress)
                    require(result.pin==pin);NexusGeometryJobs.finishReview(c,id,generation,result);return@locked Result.success()
                }
                val result=NexusGeometryJobs.result(c,row,signal,cleanup=true)?:run{
                    val pin=NexusPrivateReviewSource.parse(c,Uri.parse(q.getString("producer")))
                    val rows=selectedRows()
                    val originals=q.optJSONArray("originalReferences")?.let{a->List(a.length()){E04Original.read(a.getJSONObject(it))}}?:emptyList()
                    val produced=NexusGeometryProduction.run(c,q.getString("project"),rows,q.getString("seed"),signal,
                        pin,id,row.getString("requestDigest"),::progress,q.optString("instruction"),originals,
                        q.optString("authoredReferenceSource").takeIf{it.isNotBlank()},q.has("originalInitiative"),q.optJSONObject("referenceRefit"),NexusSpatialThemeComposition.selections(q.optJSONObject("themeSelections")))
                    require(NexusGeometryJobs.result(c,row,signal,cleanup=false)==produced)
                    produced
                }
                progress("Publishing the retained model to Library")
                q.optString("originalInitiative").takeIf{it.isNotBlank()}?.let{
                    NexusOriginalInitiative.checkInitiative(c,it,signal)
                    NexusGeometryJobs.update(c,id,generation,"complete","Native original model retained for structural comparison")
                    return@locked Result.success()
                }
                NexusGeometryLibrary.publish(c,result,signal)
                val output=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,result)).second
                val referenceUse=JSONObject(File(output.parentFile,"receipt.json").readText()).getJSONObject("nativeResult")
                    .getJSONObject("geometryStudio").optJSONObject("ownerReferenceUse")
                val summary=if(referenceUse!=null&&referenceUse.optInt("supplementalObserved")>0)
                    "Model saved · ${referenceUse.getInt("supplied")} surface views, ${referenceUse.getInt("supplementalObserved")} additional native correspondence views"+
                        if(referenceUse.optBoolean("supplementalRefinementSelected"))" · measured refinement selected" else " · original surface retained"
                else if(referenceUse!=null&&referenceUse.getInt("supplied")<referenceUse.getInt("selected"))
                    "Model saved · ${referenceUse.getInt("supplied")} of ${referenceUse.getInt("selected")} originals supplied to the current acquired view slots"
                    else "Model saved to Library"
                NexusGeometryJobs.update(c,id,generation,"complete",summary)
                Result.success()
            }
        }catch(e:NexusGeometryJobs.Busy){
            if(NexusGeometryJobs.current(c,id,generation)==null)Result.success() else Result.retry()
        }catch(e:Exception){
            if(isStopped||NexusGeometryJobs.current(c,id,generation)==null)Result.success()
            else if(signal.isCanceled||NexusResidentBudget.retryablePressure(e)){
                NexusGeometryJobs.update(c,id,generation,"queued",(e.message?:"Temporary production interruption")+
                    " · Retrying the same retained request")
                Result.retry()
            }else{NexusGeometryJobs.update(c,id,generation,"blocked",e.message?:"Model production unavailable");Result.failure()}
        }catch(failure:LinkageError){
            NexusGeometryJobs.update(c,id,generation,"blocked","Native Geometry runtime unavailable");Result.failure()
        }finally{power?.close();background?.close()}
    }
}
