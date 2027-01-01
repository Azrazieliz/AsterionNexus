package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.TimeUnit

/** Exact replay of existing native Character production results. A journal
 * task and its captured opening are locators, not new execution authority.
 * The native result is always reopened before actual raster retention. */
internal object NexusMethodologyCharacterReplay {
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.methodology-character-replay/1"
    private val terminal=setOf("completed","cancelled","failed","invalidated")
    private val active=HashMap<String,Int>()
    private fun directory(c:Context)=File(c.noBackupFilesDir.canonicalFile,"methodology-character-replays").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun scope(method:NexusPrivateReviewSource.Binding,project:String?)=
        p.digest(JSONObject().put("method",method.sha).put("project",project?:JSONObject.NULL))
    internal fun key(methodSha:String,project:String?,task:String):String{
        require(p.sha.matches(methodSha)&&task.matches(Regex("[A-Za-z0-9_-]{1,160}")))
        return p.digest(JSONObject().put("method",methodSha).put("project",project?:JSONObject.NULL).put("task",task))
    }
    @Synchronized fun hold(method:NexusPrivateReviewSource.Binding,project:String?):Closeable{
        val id=scope(method,project);active[id]=(active[id]?:0)+1
        val released=java.util.concurrent.atomic.AtomicBoolean(false)
        return Closeable{if(released.compareAndSet(false,true))synchronized(this){
            val count=checkNotNull(active[id]);if(count==1)active.remove(id)else active[id]=count-1
        }}
    }
    @Synchronized private fun foreground(method:NexusPrivateReviewSource.Binding,project:String?)=(active[scope(method,project)]?:0)>0

    private fun file(c:Context,id:String)=AtomicFile(File(directory(c),id+".json").also{require(p.sha.matches(id)&&it.canonicalFile==it)})
    @Synchronized private fun read(c:Context,id:String):JSONObject?{
        val source=file(c,id)
        return try{
            val bytes=source.openRead().use{input->
                require(NexusJournalWire.admitLocal(source.baseFile.length()))
                input.readBytes()
            }
            JSONObject(bytes.toString(Charsets.UTF_8)).also{
                require(it.getString("schema")==SCHEMA&&it.getString("id")==id)
            }
        }catch(e:FileNotFoundException){if(source.baseFile.exists())throw e else null}
    }
    @Synchronized private fun save(c:Context,id:String,row:JSONObject){
        val source=file(c,id);val f=source.startWrite()
        try{val raw=p.utf8(row.toString());require(NexusJournalWire.admitLocal(raw.size.toLong()));f.write(raw);source.finishWrite(f)}
        catch(e:Throwable){source.failWrite(f);throw e}
    }
    private fun schedule(c:Context,id:String){
        val request=OneTimeWorkRequestBuilder<NexusMethodologyCharacterReplayWorker>()
            .setInputData(workDataOf("replay" to id))
            .setInitialDelay(15L,TimeUnit.SECONDS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build()
        WorkManager.getInstance(c.applicationContext).enqueueUniqueWork("nexus-methodology-character-replay-"+id,ExistingWorkPolicy.KEEP,request)
    }
    /** Called synchronously on the actual native worker after submission and
     * before its first Run. Capture this exact source/dependency roster once.
     * Later UI file selections must never retarget an earlier task. */
    @Synchronized fun remember(c:Context,method:NexusPrivateReviewSource.Binding,project:String?,native:org.asterion.runtime.NativePackage,report:JSONObject){
        val state=NexusNativeProductionContinuation.state(report)
        val id=key(method.sha,project,state.id)
        val old=read(c,id)
        if(old==null){
            if(state.status in terminal&&state.status!="completed")return
            if(!NexusMethodologyCharacterRetention.supported(c,method,native))return
            val source=NexusPrivateReviewSource.uri(c,method)
            val chosen=NexusNativeOpeningSettings.dependencies(c,source,method.revision,project)
            val dependencies=chosen?.uris.orEmpty()
            require(chosen==null||chosen.available)
            val lazy=chosen?.catalog==true
            val selection=if(lazy)NexusNativeOpeningSettings.catalogActive(c,source,method.revision,project) else emptySet()
            val uriRows=JSONArray(dependencies.map{it.toString()})
            val roster=JSONArray(selection.sortedWith(compareBy<Pair<String,String>>{it.first}.thenBy{it.second}).map{
                JSONObject().put("namespace",it.first).put("revision",it.second)
            })
            val row=JSONObject().put("schema",SCHEMA).put("id",id).put("source",source.toString())
                .put("method",method.sha).put("project",project?:JSONObject.NULL).put("task",state.id).put("spec",state.spec)
                .put("dependencies",uriRows).put("catalog",lazy).put("active",roster)
                .put("status","pending").put("outputs",JSONObject())
            observe(row,state);save(c,id,row)
        }else{
            require(old.getString("spec")==state.spec){"The retained native Character task specification changed."}
            if(old.getString("status")=="settled")return
            observe(old,state);save(c,id,old)
        }
        if(state.status in setOf("queued","running","completed"))schedule(c,id)
    }
    @Synchronized fun observedExisting(c:Context,method:NexusPrivateReviewSource.Binding,project:String?,report:JSONObject){
        val actual=NexusNativeProductionContinuation.state(report)
        val id=key(method.sha,project,actual.id);val row=read(c,id)?:return
        observe(row,actual);save(c,id,row)
    }
    internal fun observe(row:JSONObject,state:NexusNativeProductionContinuation.State){
        require(row.getString("task")==state.id&&row.getString("spec")==state.spec)
        val old=row.optLong("stage",-1)
        require(state.stage>=old&& (state.stage!=old||row.optString("checkpoint")==state.checkpoint))
        row.put("stage",state.stage).put("checkpoint",state.checkpoint).put("nativeStatus",state.status)
        if(state.status in terminal&&state.status!="completed")row.put("status","settled")
    }
    /** Exact output ID is durable before its first byte copy. Every replay
     * rederives it from the independently reopened signed checkpoint. */
    @Synchronized fun planned(c:Context,method:NexusPrivateReviewSource.Binding,project:String?,task:String,index:Int,work:String,intent:JSONObject){
        val id=key(method.sha,project,task);val row=read(c,id)?:return
        val checkpoint=intent.getJSONObject("checkpoint")
        require(row.getString("nativeStatus")=="completed"&&checkpoint.getString("task")==task&&
            checkpoint.getString("checkpoint")==row.getString("checkpoint")&&checkpoint.getLong("stage")==row.getLong("stage")&&
            checkpoint.getBoolean("recoveredActualBytes")&&!checkpoint.getBoolean("newExecution"))
        val outputs=row.getJSONObject("outputs")
        val item=JSONObject().put("work",work).put("intent",p.digest(intent))
            .put("sha256",intent.getJSONObject("artifact").getString("sha256")).put("bytes",intent.getJSONObject("artifact").getLong("size"))
            .put("project",intent.getString("project"))
        bindOutput(outputs,index,item)
        save(c,id,row)
    }
    internal fun bindOutput(outputs:JSONObject,index:Int,item:JSONObject){
        require(index>=0&&p.uuid.matches(item.getString("work"))&&p.sha.matches(item.getString("intent"))&&
            p.sha.matches(item.getString("sha256"))&&item.getLong("bytes")>0&&p.uuid.matches(item.getString("project")))
        val prior=outputs.optJSONObject(index.toString())
        require(prior==null||p.same(prior,item)){"The exact retained individual output changed."}
        outputs.put(index.toString(),item)
    }
    @Synchronized fun settled(c:Context,method:NexusPrivateReviewSource.Binding,project:String?,task:String,count:Int){
        val id=key(method.sha,project,task);val row=read(c,id)?:return
        require(row.getString("nativeStatus")=="completed"&&count>0&&row.getJSONObject("outputs").length()==count)
        row.put("status","settled");save(c,id,row)
    }
    /** Re-arm committed replay records even if the process died between the
     * AtomicFile commit and WorkManager enqueue. No full media scan needed. */
    fun recover(c:Context,signal:CancellationSignal){
        java.nio.file.Files.newDirectoryStream(directory(c).toPath(),"*.json").use{entries->
            for(entry in entries){
                signal.throwIfCanceled()
                val id=entry.fileName.toString().removeSuffix(".json")
                if(!p.sha.matches(id))continue
                try{
                    val row=read(c,id)
                    if(row?.optString("status")=="pending"&&row.optString("nativeStatus")!="paused")schedule(c,id)
                }
                catch(e:Exception){signal.throwIfCanceled()}
            }
        }
    }
    fun run(c:Context,id:String,signal:CancellationSignal):Boolean{
        val row=read(c,id)?:return true
        if(row.getString("status")=="settled")return true
        val source=Uri.parse(row.getString("source"))
        val method=NexusPrivateReviewSource.parse(c,source)
        val project=if(row.isNull("project"))null else row.getString("project")
        val task=row.getString("task");val spec=row.getString("spec")
        require(NexusMethodologyCharacterRetention.eligible(method)&&method.sha==row.getString("method")&&id==key(method.sha,project,task))
        if(foreground(method,project)||NexusNativeAcquisitionJobs.productionActive(c,method.namespace,method.revision,project))return false
        val deps=row.getJSONArray("dependencies").let{a->(0 until a.length()).map{Uri.parse(a.getString(it))}}
        val catalog=row.getBoolean("catalog")
        val selected=if(catalog)row.getJSONArray("active").let{a->(0 until a.length()).map{
            a.getJSONObject(it).let{r->r.getString("namespace") to r.getString("revision")}
        }.toSet()}else null
        require(deps.distinct().size==deps.size&&deps.all{NexusRetainedRead.has(c,it)})
        var continuation:JSONObject?=null
        NexusNativeDocumentSession.open(c,source,null,method.revision,signal,true,deps,
            productionProject=project,lazyCatalog=catalog,catalogSelection=selected).use{session->
            require(session.inspection.getString("namespace")==method.namespace&&session.revision==method.revision)
            signal.setOnCancelListener(session.runtime::cancel)
            try{
                fun inspect(operation:String)=JSONObject(session.runtime.request(JSONObject().put("method","derivativeTask")
                    .put("operation",operation).put("task",task).toString()))
                val report=inspect("state")
                val actual=NexusNativeProductionContinuation.state(report)
                require(actual.id==task&&actual.spec==spec)
                synchronized(this){val current=checkNotNull(read(c,id));observe(current,actual);save(c,id,current)}
                if(actual.status in terminal&&actual.status!="completed")return true
                if(actual.status=="paused")return true
                // The exact task was originally started or explicitly
                // continued by the owner. If interrupted before completion,
                // hand its unchanged roster and checkpoint back to the
                // existing native continuation worker, after closing this
                // inspection session. Never submit another creation.
                if(actual.status in setOf("queued","running")){continuation=report;return@use}
                if(actual.status!="completed")return false
                val result=inspect("result")
                val checkpoint=result.optJSONObject("taskCheckpoint")?:error("The completed native result has no exact checkpoint")
                require(checkpoint.getString("task")==task&&checkpoint.getString("checkpoint")==actual.checkpoint&&checkpoint.getLong("stage")==actual.stage)
                require(NexusMethodologyCharacterRetention.accept(c,method,project,session.runtime,result.toString(),signal))
                return true
            }finally{signal.setOnCancelListener(null)}
        }
        val report=continuation?:return false
        if(foreground(method,project)||NexusNativeAcquisitionJobs.productionActive(c,method.namespace,method.revision,project))return false
        NexusNativeAcquisitionJobs.enqueueProduction(c,source,null,method.namespace,method.revision,method.profile,project,
            deps,report,lazyCatalog=catalog,exactCatalogSelection=selected)
        return true
    }
}
internal class NexusMethodologyCharacterReplayWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val id=inputData.getString("replay")?:return Result.failure()
        return try{if(NexusMethodologyCharacterReplay.run(applicationContext,id,signal))Result.success()else Result.retry()}
        catch(e:Exception){android.util.Log.w("NexusCharacterReplay","Exact native Character retention remains pending",e);Result.retry()}
    }
}
