package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.security.MessageDigest

/** Only the receiver's native, dual-approved task is eligible for ordinary E08.
 * The file provider supplies bytes, never instructions, scope or an identity. */
internal object NexusSignedIdentification {
    private val p = NexusCorpusProtocol
    internal data class Original(val objectId:String,val sha:String,val bytes:Long,val mime:String)
    internal data class Task(val id:String,val digest:String,val issuer:String,val namespace:String,val carrierRevision:String,
                             val carrierSha:String,val manifest:String,val expires:Long,
                             val project:String,val receiverSha:String,val brief:String,val original:Original){
        fun checkTime(now:Long=System.currentTimeMillis()/1000){
            require(now<expires){"This Identification approval expired. Choose a currently approved file."}
        }
        fun receipt()=JSONObject().put("schema","nexus.retained-identification-task/1")
            .put("task",id).put("taskDigest",digest).put("issuer",issuer)
            .put("knowledgeNamespace",namespace).put("knowledgeRevision",carrierRevision)
            .put("knowledgeSha256",carrierSha).put("manifestChunk",manifest)
            .put("receiverSha256",receiverSha).put("project",project)
            .put("originalObject",original.objectId).put("originalSha256",original.sha)
            .put("originalBytes",original.bytes).put("originalMime",original.mime)
    }

    internal data class Retained(val pin:NexusPrivateReviewSource.Binding,val manifest:String,val label:String="Character"){
        init{require(pin.profile=="K01"&&pin.kind in setOf("first","knowledge")&&p.sha.matches(manifest))}
        fun checkCarrier(carrier:JSONObject){
            require(carrier.get("profile")==pin.profile&&carrier.get("namespace")==pin.namespace&&
                carrier.get("revision")==pin.revision&&carrier.get("sha256")==pin.sha&&
                carrier.getLong("bytes")==pin.bytes&&carrier.get("manifestChunk")==manifest){
                "The saved Character no longer matches the exact selected revision."
            }
        }
        fun checkCurrent(c:Context,project:String){
            val row=if(pin.kind=="first")NexusFirstFiles.receipt(c,pin.key).also{
                require(NexusFirstFiles.binding(it)==pin)
            }else NexusKnowledgeFiles.metadata(c,pin).also{
                require(NexusKnowledgeFiles.requireStudySelection(c,it)==pin&&
                    it.optString("project").let{saved->saved.isEmpty()||saved==project})
            }
            require(row.getString("manifestChunk")==manifest)
            NexusPrivateReviewSource.file(c,pin)
        }
    }

    /** Shelf rows are only locators. Reopening performs the same independent
     * receiver verification as a manually selected Knowledge document. */
    fun retained(c:Context,project:String,signal:CancellationSignal):List<Retained>{
        val current=NexusKnowledgeFiles.entries(c,signal).filter{row->
            row.optString("profile")=="K01"&&row.optString("project").let{it.isEmpty()||it==project}
        }.map{Retained(NexusKnowledgeFiles.binding(it),it.getString("manifestChunk"),
            it.optString("title").trim().take(100).ifEmpty{"Character"})}
        val first=NexusFirstFiles.entries(c).mapNotNull{row->
            signal.throwIfCanceled()
            if(row.optString("profile")!="K01"||row.optBoolean("incomplete"))null
            else Retained(NexusFirstFiles.binding(row),row.getString("manifestChunk"))
        }
        return (current+first).distinctBy{it.pin}
    }

    internal class Choice(private val held:NexusSignedCarrierStage,val task:Task,
                          private val receiver:NexusPrivateReviewSource.Binding,private val opening:String,
                          private val retained:Retained?):Closeable{
        fun sourceCurrent(c:Context){held.requireCurrent(c);task.checkTime()}
        fun current(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,s:CancellationSignal){
            require(pin==receiver&&project==task.project){"Choose Knowledge for this exact Identification edition and project."}
            s.throwIfCanceled()
            requireOpening(c,pin,opening,s)
            sourceCurrent(c)
            retained?.checkCurrent(c,project)
        }
        fun commit(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,s:CancellationSignal,save:()->Unit){
            current(c,pin,project,s)
            NexusIntegratedExecutables.commitOrdinary(c,receiver,opening,s){
                // No producer-store reentry while publishing under its lock.
                sourceCurrent(c)
                retained?.checkCurrent(c,project)
                s.throwIfCanceled()
                save()
            }
        }
        fun descriptor()=held.descriptor()
        fun file()=held.file()
        override fun close(){held.close()}
    }

    private fun requireOpening(c:Context,pin:NexusPrivateReviewSource.Binding,opening:String,s:CancellationSignal){
        if(NexusIntegratedExecutables.ordinaryOpening(c,pin,s)!=opening)throw NexusIntegratedExecutables.OrdinaryEditionChanged()
    }

    internal fun parse(read:JSONObject,carrier:JSONObject,receiver:NexusPrivateReviewSource.Binding,project:String,now:Long):Task{
        require(receiver.kind=="integrated"&&receiver.profile=="E08")
        require(read.get("schema")=="nexus.signed-task-readback/1")
        val expected=p.copy(carrier).apply{remove("path")}
        val exact=read.getJSONObject("carrier")
        require(p.same(exact,expected)&&exact.get("profile")=="K01"){"The runtime did not reopen the selected Character file."}
        val body=read.getJSONObject("body")
        val target=body.getJSONObject("receiver")
        val ns=exact.getString("namespace")
        val id=read.getString("task")
        val digest=read.getString("taskDigest")
        val issuer=body.getString("issuer")
        val before=p.integer(body,"notBefore",0,Long.MAX_VALUE)
        val expiry=p.integer(body,"expiresAt",0,Long.MAX_VALUE)
        require(body.get("schema")=="nexus.signed-task/1"&&body.get("purpose")=="run"&&body.get("project")==project&&
            body.getJSONArray("sources").length()==0&&p.uuid.matches(ns)&&p.uuid.matches(issuer)&&
            p.sha.matches(digest)&&id.startsWith(ns+":")&&now in before until expiry&&
            body.getJSONObject("carrier").let{it.get("profile")=="K01"&&it.get("namespace")==ns&&it.get("object")==id}&&
            target.get("profile")=="E08"&&target.get("namespace")==receiver.namespace&&
            target.get("revision")==receiver.revision&&target.get("sha256")==receiver.sha){"This approval is not for the current Identification edition and project."}
        val request=body.getJSONObject("request")
        val brief=request.getString("instruction")
        val row=request.getJSONObject("original")
        val original=Original(row.getString("object"),row.getString("sha256"),p.integer(row,"bytes",1,Long.MAX_VALUE),row.getString("mime"))
        require(brief.isNotBlank()&&p.utf8(brief).size<=16*1024&&original.objectId.startsWith(ns+":")&&
            original.objectId!=id&&p.sha.matches(original.sha)&&original.mime in setOf("image/png","image/jpeg","image/webp"))
        return Task(id,digest,issuer,ns,exact.getString("revision"),exact.getString("sha256"),exact.getString("manifestChunk"),
            expiry,project,receiver.sha,brief,original)
    }

    private fun read(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,carrier:JSONObject,s:CancellationSignal):Task{
        val command=JSONObject().put("method","nexusSignedTask").put("expected",pin.revision).put("project",project).put("carrier",carrier)
        return NexusVisualKnowledge.read(c,pin,s){native->
            parse(JSONObject(native.request(command.toString())),carrier,pin,project,System.currentTimeMillis()/1000)
        }
    }

    fun choose(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,selected:Retained,s:CancellationSignal):Choice=
        choose(c,pin,project,NexusPrivateReviewSource.uri(c,selected.pin),s,selected)

    fun choose(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,uri:Uri,s:CancellationSignal):Choice=
        choose(c,pin,project,uri,s,null)

    private fun choose(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,uri:Uri,s:CancellationSignal,
                       retained:Retained?):Choice{
        require(pin.kind=="integrated"&&pin.profile=="E08")
        // Do not open the carrier on behalf of an already stale workspace.
        val opening=NexusIntegratedExecutables.ordinaryOpening(c,pin,s)
        retained?.checkCurrent(c,project)
        val held=NexusSignedCarrierStage.stage(c,uri,pin,"K01",s)
        try{
            held.requireCurrent(c)
            requireOpening(c,pin,opening,s)
            val descriptor=held.descriptor()
            retained?.checkCarrier(descriptor)
            val chosen=read(c,pin,project,descriptor,s)
            return Choice(held,chosen,pin,opening,retained).also{it.current(c,pin,project,s)}
        }catch(failure:Throwable){
            try{held.close()}catch(cleanup:Throwable){failure.addSuppressed(cleanup)}
            throw failure
        }
    }

    fun run(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,selected:Choice,
            s:CancellationSignal):NexusIdentificationEvidence.SavedObservation{
        selected.current(c,pin,project,s)
        val descriptor=selected.descriptor()
        val current=read(c,pin,project,descriptor,s)
        require(current==selected.task){"This approval changed. Select the exact task again."}
        selected.current(c,pin,project,s)
        val original=current.original
        val max=NexusIdentificationEvidence.maximum(c,pin,s)
        require(original.bytes<=max){"The complete original exceeds this edition’s approved input allowance. No thumbnail was used."}
        val admission=NexusIntegratedExecutables.retained(c,pin).also{require(!it.candidate)}.admission
        val dir=c.cacheDir.canonicalFile
        return NexusPortableStage.open(dir,s::throwIfCanceled).use{scratch->
            val file=File(scratch.directory,"observation.original")
            require(file.canonicalFile==file&&file.createNewFile())
            val digest=MessageDigest.getInstance("SHA-256")
            NexusSignedCarrierStage.open(c,selected.file(),admission,s,current.carrierRevision,current.carrierSha){carrier->
                file.outputStream().use{out->
                    var at=0L
                    while(at<original.bytes){
                        s.throwIfCanceled()
                        selected.sourceCurrent(c)
                        // Check directory/account/expiry each chunk, and
                        // recheck current producer at bounded byte intervals.
                        if(at%(4L shl 20)==0L)selected.current(c,pin,project,s)
                        val end=at+minOf(16L shl 10,original.bytes-at)
                        require(NexusPhoneBudget.spendable(dir)>=end-at){"Not enough room for the exact original."}
                        val packet=JSONObject(carrier.request(JSONObject().put("method","nativeResourceRead")
                            .put("namespace",current.namespace).put("revision",current.carrierRevision)
                            .put("id",original.objectId).put("start",at).put("end",end).toString()))
                        require(packet.get("namespace")==current.namespace&&packet.get("revision")==current.carrierRevision&&
                            packet.get("resource")==original.objectId&&packet.get("sha256")==original.sha&&packet.get("mime")==original.mime&&
                            p.integer(packet,"start",at,at)==at&&p.integer(packet,"end",end,end)==end)
                        val raw=packet.getJSONArray("bytes")
                        require(raw.length().toLong()==end-at)
                        val bytes=ByteArray(raw.length()){i->(raw.get(i) as Int).also{require(it in 0..255)}.toByte()}
                        out.write(bytes);digest.update(bytes);at=end
                    }
                    out.fd.sync()
                }
            }
            require(file.length()==original.bytes&&p.hex(digest.digest())==original.sha){"The embedded original changed."}
            selected.current(c,pin,project,s)
            NexusIdentificationEvidence.observe(c,pin,project,Uri.fromFile(file),current.brief,null,s,current,
                commitSigned={save->selected.commit(c,pin,project,s,save)}){
                selected.current(c,pin,project,s)
            }
        }
    }
}
