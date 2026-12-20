package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.asterion.runtime.NativePackage
import org.json.JSONObject

/** Read only a host-approved and physically pinned profile; it cannot ask the host to open external resources. */
internal object NexusSignedTaskReader {
    private val files=NexusKnowledgeFiles
    private val p=NexusCorpusProtocol
    data class Choices<T>(val tasks:List<T>,val unavailable:Int)
    fun <T:Any> read(c:Context,pin:NexusPrivateReviewSource.Binding,tool:String,project:String,s:CancellationSignal,
                     roles:Set<String>,parse:(JSONObject,String,NexusPrivateReviewSource.Binding)->T?):T?=
        readNative(c,pin,tool,project,s,roles){data,t,binding,_->parse(data,t,binding)}

    fun <T:Any> readNative(c:Context,pin:NexusPrivateReviewSource.Binding,tool:String,project:String,s:CancellationSignal,
                     roles:Set<String>,parse:(JSONObject,String,NexusPrivateReviewSource.Binding,NativePackage)->T?):T?{
        require(tool in setOf("E01","E02","E03","E05","E06","E07") && pin.profile in roles)
        s.throwIfCanceled()
        val row=when(pin.kind){
            "knowledge"->files.metadata(c,pin).also{
                require(files.requireStudySelection(c,it)==pin && it.optString("project","").let{pr->pr.isEmpty()||pr==project})
            }
            "first"->NexusFirstFiles.receipt(c,pin.key).also{
                require(!files.hasOperationalSelection(c,pin.namespace)){"Use the current selected Knowledge revision."}
                require(it.get("published")==false && it.get("qualityAccepted")==false && NexusFirstFiles.binding(it)==pin)
            }
            else->error("Unapproved Knowledge source.")
        }
        val file=if(pin.kind=="knowledge")files.file(c,pin) else
            requireNotNull(NexusFirstFiles.baseline(c,pin.profile,pin.namespace,pin.revision,pin.sha,pin.bytes))
        val grant=NexusNativeTaskOptions.parse(row.getJSONObject("opening").toString())
        val options=p.copy(grant.trust).put("compute",false).put("edit",false).put("revision",pin.revision)
            .put("preservedBaselineSha256",pin.sha)
        NexusNativeTaskOptions.applyOpeningGrant(options,grant)
        NexusNativeHost.initialize(c);NexusResidentBudget.requireOpening(c,options)
        return NativePackage(file,options.toString()).use{n->
            s.setOnCancelListener(n::cancel)
            try{
                s.throwIfCanceled()
                val cap=JSONObject(n.request("""{"method":"capabilities"}"""))
                require(cap.get("authority")=="Authorized" && cap.get("namespace")==pin.namespace && cap.get("revision")==pin.revision &&
                    cap.get("profile")==pin.profile && cap.get("compute")==false && cap.get("edit")==false &&
                    cap.get("preservedBaselineSha256")==pin.sha)
                fun q(op:String)=JSONObject().put("method","nativeQuery").put("operation",op).put("namespace",pin.namespace).put("revision",pin.revision)
                val meta=JSONObject(n.request(q("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
                require(meta.getBoolean("complete") && meta.getString("profile")==pin.profile)
                val id=meta.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
                val rows=JSONObject(n.request(q("get").put("kind","objects").put("id",id).put("limit",1).toString())).getJSONArray("records")
                require(rows.length()==1)
                val record=rows.getJSONObject(0)
                require(record.get("id")==id && record.get("type")=="asterion:profile")
                val data=record.getJSONObject("payload").getJSONObject("data")
                val signed=data.optJSONObject("knowledgeRun") ?: return@use null
                require(!data.has("originals") || data.getJSONArray("originals").length()==0)
                // Never discard signed dependency instructions or substitute a local dependency.
                if(signed.opt("tool")==tool)require(meta.getJSONArray("dependencies").length()==0){"This task requires signed dependencies that are not bound here."}
                s.throwIfCanceled()
                parse(signed,tool,pin,n)
            }finally{s.setOnCancelListener(null)}
        }
    }
    fun <T:Any> choices(c:Context,tool:String,project:String,s:CancellationSignal,roles:Set<String>,
                        parse:(JSONObject,String,NexusPrivateReviewSource.Binding)->T?):Choices<T> =
        choicesNative(c,tool,project,s,roles){data,t,binding,_->parse(data,t,binding)}

    fun <T:Any> choicesNative(c:Context,tool:String,project:String,s:CancellationSignal,roles:Set<String>,
                        parse:(JSONObject,String,NexusPrivateReviewSource.Binding,NativePackage)->T?):Choices<T>{
        var unavailable=0
        val rows=files.entries(c,s){unavailable++}
        val first=NexusFirstFiles.entries(c)
        val pins=rows.filter{it.optString("profile") in roles&&it.optString("project","").let{pr->pr.isEmpty()||pr==project}}.map(files::binding)+
            first.filter{!it.optBoolean("incomplete") && it.optString("profile") in roles && !files.hasOperationalSelection(c,it.getString("namespace"))}.map(NexusFirstFiles::binding)
        val result=mutableListOf<T>()
        for(pin in pins){
            try{readNative(c,pin,tool,project,s,roles,parse)?.let(result::add)}
            catch(stop:OperationCanceledException){throw stop}
            catch(stop:java.io.InterruptedIOException){throw stop}
            catch(_:Exception){s.throwIfCanceled();unavailable++}
        }
        return Choices(result,unavailable)
    }
}
