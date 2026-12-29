package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

/** Ordinary signed native production is retained by its immutable task
 * checkpoint, not by the transient Surface callback or by media similarity. */
internal object NexusOrdinaryOutputRecovery {
    private val p=NexusCorpusProtocol
    private fun directory(c:Context)=File(c.noBackupFilesDir.canonicalFile,"ordinary-output-recovery").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun generation(pin:NexusPrivateReviewSource.Binding,project:String?,task:String,checkpoint:String,stage:Long):JSONObject{
        require(pin.kind=="integrated"&&task.matches(Regex("direct-[0-9a-f]{32}"))&&p.sha.matches(checkpoint)&&stage==1L)
        val data=JSONObject().put("schema","nexus.ordinary-output-generation/1")
            .put("producer",pin.sha).put("namespace",pin.namespace).put("revision",pin.revision)
            .put("project",project.orEmpty()).put("task",task).put("checkpoint",checkpoint).put("stage",stage)
        return data.put("digest",p.digest(data))
    }
    private fun delivery(pin:NexusPrivateReviewSource.Binding,project:String?,g:JSONObject)=
        NexusIntegratedResults.Delivery(pin,project,outputId=UUID.nameUUIDFromBytes(p.utf8(g.getString("digest"))).toString(),
            ordinaryGeneration=g)
    private fun exact(pin:NexusPrivateReviewSource.Binding,project:String?,result:JSONObject):JSONObject?{
        val mark=result.optJSONObject("retainedDirectOutput")?:return null
        require(mark.getString("schema")=="asterion.retained-direct-output/1"&&
            !mark.getBoolean("canonicalPublication")&&!mark.getBoolean("learningPerformed"))
        val cp=mark.getJSONObject("checkpoint")
        require(cp.getString("task")==mark.getString("task")&&cp.getBoolean("recoveredActualBytes")&&!cp.getBoolean("newExecution"))
        result.optJSONObject("taskCheckpoint")?.let{require(p.digest(it)==p.digest(cp))}
        return generation(pin,project,cp.getString("task"),cp.getString("checkpoint"),cp.getLong("stage"))
    }
    private fun <T> exclusive(c:Context,name:String,run:()->T):T{
        val f=File(directory(c),name+".lock");require(f.canonicalFile==f)
        // The OS file lock excludes other process sessions. Overlapping JVM
        // sessions defer; the next opening can recover without a new run.
        return RandomAccessFile(f,"rw").use{r->r.channel.tryLock()?.use{run()}
            ?:error("This exact ordinary result is already being retained")}
    }
    fun deliver(c:Context,pin:NexusPrivateReviewSource.Binding,project:String?,native:NativePackage,raw:String,signal:CancellationSignal){
        val g=exact(pin,project,JSONObject(raw))
        if(g==null){
            val old=NexusIntegratedResults.Delivery(pin,project)
            try{if(pin.profile=="E09")NexusKnowledgeFiles.retain(c,pin,native,raw,signal,old)}
            finally{NexusIntegratedResults.retain(c,pin,native,raw,signal,old)}
            return
        }
        val d=delivery(pin,project,g)
        exclusive(c,d.outputId){
            if(NexusIntegratedResults.existingOrdinary(c,pin,d,signal))return@exclusive
            // Do not seal a successful final receipt while exact admissible
            // Knowledge spans remain unretained. The native checkpoint is
            // the authoritative recovery source.
            if(pin.profile=="E09")NexusKnowledgeFiles.retain(c,pin,native,raw,signal,d)
            NexusIntegratedResults.retain(c,pin,native,raw,signal,d)
        }
    }

    /** Read completed native checkpoints in immutable submission order,
     * pinning a cursor after each page only after actual output retention.
     * Never invoke generation, training or resume a stopped computation. */
    fun recover(c:Context,pin:NexusPrivateReviewSource.Binding,project:String?,native:NativePackage,signal:CancellationSignal){
        val scope=p.digest(JSONObject().put("producer",pin.sha).put("namespace",pin.namespace)
            .put("revision",pin.revision).put("project",project.orEmpty()))
        exclusive(c,"scan-"+scope){
            val cursor=AtomicFile(File(directory(c),"cursor-"+scope+".json"))
            var after=if(cursor.baseFile.exists()){
                val saved=JSONObject(String(cursor.readFully(),Charsets.UTF_8));require(saved.getString("scope")==scope)
                saved.getLong("after")
            }else -1L
            while(true){
                signal.throwIfCanceled()
                val request=JSONObject().put("method","nativeExperience").put("operation","retainedOutputList").put("limit",16)
                if(after>=0)request.put("after",after)
                val page=JSONObject(native.request(request.toString()))
                require(page.getString("schema")=="asterion.retained-direct-output-page/1"&&
                    page.getString("namespace")==pin.namespace&&page.getString("revision")==pin.revision)
                val rows=page.getJSONArray("tasks")
                for(i in 0 until rows.length()){
                    signal.throwIfCanceled()
                    val state=rows.getJSONObject(i)
                    if(state.getString("status")!="completed")continue
                    val g=generation(pin,project,state.getString("id"),state.getString("checkpoint"),state.getLong("stage"))
                    val d=delivery(pin,project,g)
                    if(exclusive(c,d.outputId){NexusIntegratedResults.existingOrdinary(c,pin,d,signal)})continue
                    val raw=native.request(JSONObject().put("method","nativeExperience").put("operation","observeResult")
                        .put("task",state.getString("id")).toString())
                    require(exact(pin,project,JSONObject(raw))?.let{p.digest(it)}==p.digest(g))
                    deliver(c,pin,project,native,raw,signal)
                }
                // A live earlier computation could still finish after this
                // scan. Only advance a prefix of terminal journal entries.
                var next=after
                for(i in 0 until rows.length()){
                    val state=rows.getJSONObject(i)
                    if(state.getString("status") !in setOf("completed","failed","cancelled","invalidated"))break
                    next=state.getLong("ordinal")
                }
                if(next>after){
                    val f=cursor.startWrite()
                    try{f.write(p.utf8(JSONObject().put("scope",scope).put("after",next).toString()));cursor.finishWrite(f)}
                    catch(e:Throwable){cursor.failWrite(f);throw e}
                    after=next
                }
                if(page.getBoolean("complete")||next<page.optLong("after",next))break
            }
        }
    }
}
