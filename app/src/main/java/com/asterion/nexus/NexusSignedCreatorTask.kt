package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/** The normal E09 route reads only an independently authorized, exact
 * Knowledge task. It is not first Character issuance or a K07 write. */
internal object NexusSignedCreatorTask {
    private val p=NexusCorpusProtocol
    val carriers=(1..6).map{"K0$it"}.toSet()
    internal val outputs=setOf("K02","K03","K04","K05","K06")
    private val image=setOf("image/png","image/jpeg","image/webp")
    private val carrierFields=setOf("profile","namespace","revision","sha256","bytes","manifestChunk")
    private fun now()=System.currentTimeMillis()/1000
    private fun JSONObject.exact(fields:Set<String>)=require(keys().asSequence().toSet()==fields)
    private fun receiver(pin:NexusPrivateReviewSource.Binding)=JSONObject()
        .put("profile","E09").put("namespace",pin.namespace).put("revision",pin.revision).put("sha256",pin.sha)
    data class Original(val objectId:String,val sha:String,val bytes:Long,val mime:String){
        fun wire()=JSONObject().put("object",objectId).put("sha256",sha).put("bytes",bytes).put("mime",mime)
    }
    data class Task(val id:String,val digest:String,val issuer:String,val namespace:String,val carrierRevision:String,
                    val carrierSha:String,val manifest:String,val start:Long,val expiry:Long,val project:String,
                    val receiver:NexusPrivateReviewSource.Binding,val derivative:String,val instruction:String,
                    val originals:List<Original>,val artist:String,val fps:Int){
        fun current(time:Long){require(time in start until expiry){"This exact Creator task approval is no longer current."}}
        fun receipt()=JSONObject().put("schema","nexus.signed-creator-result/1").put("task",id)
            .put("taskDigest",digest).put("issuer",issuer).put("carrierNamespace",namespace)
            .put("carrierRevision",carrierRevision).put("carrierSha256",carrierSha).put("carrierManifest",manifest)
            .put("producer",receiver.namespace).put("producerRevision",receiver.revision).put("producerSha256",receiver.sha)
            .put("derivative",derivative).put("project",project)
            .put("orderedOriginalPinsSha256",p.digest(p.canonical(JSONArray(originals.map(Original::wire)))))
    }

    internal fun parse(result:JSONObject,carrier:JSONObject,pin:NexusPrivateReviewSource.Binding,project:String,time:Long):Task{
        require(pin.kind=="integrated"&&pin.profile=="E09"&&(project.isEmpty()||p.uuid.matches(project)))
        require(result.get("schema")=="nexus.signed-task-readback/1")
        val expected=p.copy(carrier).apply{remove("path")}
        val exact=result.getJSONObject("carrier")
        exact.exact(carrierFields)
        require(p.same(exact,expected)&&exact.getString("profile") in carriers)
        val ns=exact.getString("namespace")
        val revision=exact.getString("revision")
        val sha=exact.getString("sha256")
        val manifest=exact.getString("manifestChunk")
        require(p.uuid.matches(ns)&&listOf(revision,sha,manifest).all(p.sha::matches)&&p.integer(exact,"bytes",1,Long.MAX_VALUE)>0)
        val id=result.getString("task")
        val digest=result.getString("taskDigest")
        val body=result.getJSONObject("body")
        body.exact(setOf("schema","purpose","issuer","epoch","notBefore","expiresAt","carrier","receiver","project","sources","request"))
        val issuer=body.getString("issuer")
        val start=p.integer(body,"notBefore",0,Long.MAX_VALUE)
        val expiry=p.integer(body,"expiresAt",0,Long.MAX_VALUE)
        require(body.get("schema")=="nexus.signed-task/1"&&body.get("purpose")=="run"&&body.get("project")==project&&
            body.getJSONArray("sources").length()==0&&p.sha.matches(digest)&&id.startsWith(ns+":")&&
            p.uuid.matches(issuer)&&setOf(ns,pin.namespace,issuer).size==3&&
            p.same(body.getJSONObject("receiver"),receiver(pin))&&
            p.same(body.getJSONObject("carrier"),JSONObject().put("profile",exact.get("profile"))
                .put("namespace",ns).put("object",id))){
            "This Creator task was not approved for the exact current edition and project."
        }
        val request=body.getJSONObject("request")
        val type=request.getString("derivative")
        require(type in outputs){"First Character and K07 have separate approval routes."}
        val extra=when(type){"K05"->setOf("artist");"K06"->setOf("fps");else->emptySet()}
        request.exact(setOf("derivative","instruction","originals")+extra)
        val instruction=request.getString("instruction")
        require(instruction.isNotBlank()&&instruction.length<=4096&&p.utf8(instruction).size<=16*1024&&'\u0000' !in instruction)
        val artist=if(type=="K05")request.getString("artist")else ""
        val fps=if(type=="K06")p.integer(request,"fps",1,240).toInt()else 0
        val rows=request.getJSONArray("originals")
        val unique=HashSet<String>()
        val digests=HashSet<String>()
        val originals=List(rows.length()){i->
            val row=rows.getJSONObject(i)
            row.exact(setOf("object","sha256","bytes","mime"))
            val entry=Original(row.getString("object"),row.getString("sha256"),p.integer(row,"bytes",1,Long.MAX_VALUE),row.getString("mime"))
            require(entry.objectId.startsWith(ns+":")&&entry.objectId!=id&&p.sha.matches(entry.sha)&&
                unique.add(entry.objectId)&&digests.add(entry.sha)&&
                (if(type=="K05")entry.mime=="audio/wav" else entry.mime in image)){
                "Each original must be distinct and bound inside the selected Knowledge file."
            }
            entry
        }
        require(NexusKnowledgeIntake.problem(type,instruction,null,originals.size,0,0,0,artist,fps)==null){
            "The exact signed originals do not satisfy this Creator study."
        }
        return Task(id,digest,issuer,ns,revision,sha,manifest,start,expiry,project,pin,type,instruction,originals,artist,fps)
            .also{it.current(time)}
    }

    private fun observe(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,stage:NexusSignedCarrierStage,
                        signal:CancellationSignal):Task{
        val descriptor=stage.descriptor()
        val q=JSONObject().put("method","nexusSignedTask").put("expected",pin.revision).put("project",project)
            .put("carrier",descriptor)
        return NexusVisualKnowledge.read(c,pin,signal){native->
            val response=JSONObject(native.request(q.toString()))
            signal.throwIfCanceled()
            parse(response,descriptor,pin,project,now())
        }
    }

    fun prepare(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,uri:Uri,signal:CancellationSignal):Ready=
        prepare(c,pin,project,signal){NexusSignedCarrierStage.stage(c,uri,pin,carriers,signal)}

    fun prepare(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,choice:NexusSignedCarrierStage.RetainedChoice,
                signal:CancellationSignal):Ready=
        prepare(c,pin,project,signal){NexusSignedCarrierStage.fromRetained(c,choice,pin,project,carriers,signal)}

    private fun prepare(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,signal:CancellationSignal,
                        selected:()->NexusSignedCarrierStage):Ready{
        require(pin.kind=="integrated"&&pin.profile=="E09")
        val opening=NexusIntegratedExecutables.ordinaryOpening(c,pin,signal)
        val stage=selected()
        try{
            stage.requireCurrent(c)
            val task=observe(c,pin,project,stage,signal)
            require(NexusIntegratedExecutables.ordinaryOpening(c,pin,signal)==opening){"The approved Creator edition changed."}
            return Ready(stage,task,opening)
        }catch(failure:Throwable){
            try{stage.close()}catch(cleanup:Throwable){failure.addSuppressed(cleanup)}
            throw failure
        }
    }

    class Ready internal constructor(private val stage:NexusSignedCarrierStage,private val task:Task,private val opening:String):Closeable{
        private val state=AtomicInteger(0)
        fun summary()=NexusAstraExecutables.knowledge.getValue(task.derivative)+" · "+task.originals.size+" approved originals"
        override fun close(){
            while(true)when(val value=state.get()){
                0->if(state.compareAndSet(value,3)){stage.close();return}
                1->if(state.compareAndSet(value,2))return
                else->return
            }
        }
        fun run(c:Context,signal:CancellationSignal,progress:(String)->Unit):NexusResultIndex.Ref{
            check(state.compareAndSet(0,1)){"This exact Creator task is no longer selected."}
            try{
                return NexusPhoneBudget.exclusive(c,signal){
                    NexusIntegratedExecutables.learningLease(c,"E09"){
                        val authority=Authority(task,stage,opening){state.get()==1}
                        authority.verify(c,signal)
                        val creator=task.receiver
                        val admission=NexusIntegratedExecutables.retained(c,creator).also{require(!it.candidate)}.admission
                        val scratch=c.cacheDir.canonicalFile
                        val limit=minOf(admission.maximumScratchStorageBytes,admission.maximumScratchWriteBytes,
                            NexusNativeTaskOptions.positiveInteger(admission.resources,"read_bytes"),NexusPhoneBudget.spendable(scratch))
                        var planned=0L
                        for(original in task.originals){planned=Math.addExact(planned,original.bytes);require(planned<=limit)}
                        NexusPortableStage.open(scratch,signal::throwIfCanceled).use{held->
                            val paths=NexusSignedCarrierStage.open(c,stage.file(),admission,signal,
                                task.carrierRevision,task.carrierSha){native->
                                task.originals.mapIndexed{index,origin->
                                    authority.live(c,signal)
                                    progress("Reading approved original ${index+1} of ${task.originals.size}")
                                    val file=File(held.directory,"original-"+index+if(origin.mime=="audio/wav")".wav" else ".image")
                                    require(file.canonicalFile==file&&file.createNewFile())
                                    extract(native,file,task,origin,signal){authority.live(c,signal)}
                                    Uri.fromFile(file)
                                }
                            }
                            authority.verify(c,signal)
                            val result=NexusVisualKnowledge.createSignedCreator(c,authority,paths,signal,progress)
                            val ref=NexusResultIndex.knowledge(result)
                            require(ref.profile==task.derivative&&ref.project.orEmpty()==task.project&&
                                p.same(result.getJSONObject("signedCreator"),task.receipt()))
                            NexusResultIndex.resolve(c,ref)
                            ref
                        }
                    }
                }
            }finally{
                if(!state.compareAndSet(1,0)&&state.compareAndSet(2,3))stage.close()
            }
        }
    }

    internal class Authority internal constructor(internal val task:Task,private val stage:NexusSignedCarrierStage,
                                                  private val opening:String,private val held:()->Boolean){
        fun live(c:Context,s:CancellationSignal){
            s.throwIfCanceled()
            require(held()){"The Creator task is no longer selected."}
            stage.requireCurrent(c)
            task.current(now())
        }
        fun verify(c:Context,s:CancellationSignal){
            live(c,s)
            val actual=observe(c,task.receiver,task.project,stage,s)
            require(actual==task&&NexusIntegratedExecutables.ordinaryOpening(c,task.receiver,s)==opening){
                "The Creator task or its exact current approval changed."
            }
        }
        fun commit(c:Context,producer:NexusPrivateReviewSource.Binding,project:String?,s:CancellationSignal,save:()->Unit){
            require(producer==task.receiver&&project.orEmpty()==task.project)
            verify(c,s)
            NexusIntegratedExecutables.commitOrdinary(c,producer,opening,s){
                // Under the identity lock: no producer-store reentry or native execution.
                live(c,s)
                save()
            }
        }
    }

    private fun extract(native:org.asterion.runtime.NativePackage,file:File,task:Task,entry:Original,
                        signal:CancellationSignal,check:()->Unit){
        val digest=MessageDigest.getInstance("SHA-256")
        file.outputStream().use{out->
            var at=0L
            while(at<entry.bytes){
                check()
                val count=minOf(16L shl 10,entry.bytes-at)
                require(NexusPhoneBudget.spendable(checkNotNull(file.parentFile))>=count)
                val end=at+count
                val packet=JSONObject(native.request(JSONObject().put("method","nativeResourceRead")
                    .put("namespace",task.namespace).put("revision",task.carrierRevision).put("id",entry.objectId)
                    .put("start",at).put("end",end).toString()))
                require(packet.get("namespace")==task.namespace&&packet.get("revision")==task.carrierRevision&&
                    packet.get("resource")==entry.objectId&&packet.get("sha256")==entry.sha&&packet.get("mime")==entry.mime&&
                    p.integer(packet,"start",at,at)==at&&p.integer(packet,"end",end,end)==end)
                val raw=packet.getJSONArray("bytes")
                require(raw.length().toLong()==count)
                val bytes=ByteArray(raw.length()){i->(raw.get(i) as Int).also{require(it in 0..255)}.toByte()}
                out.write(bytes);digest.update(bytes);at=end
            }
            out.fd.sync()
        }
        signal.throwIfCanceled()
        require(file.length()==entry.bytes&&p.hex(digest.digest())==entry.sha){"An approved Creator original changed."}
    }
}
