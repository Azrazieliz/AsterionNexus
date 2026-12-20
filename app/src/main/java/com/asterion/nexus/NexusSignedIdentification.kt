package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Only host-indexed, independently admitted K01 editions. No package can
 * choose a URI, inherit a Library port, open another account or grant itself
 * execution. The profile, instruction and original all come from one native
 * reader over the exact signed physical edition. */
internal object NexusSignedIdentification {
    private val p = NexusCorpusProtocol
    private val files = NexusKnowledgeFiles
    data class Task(val pin: NexusPrivateReviewSource.Binding, val brief: String, val size: Long, val sha: String)
    data class Options(val tasks: List<Task>, val unavailable: Int)
    private const val RESOURCE = "@e08/signed-task-original"

    private data class Source(val file:File,val grant:NexusNativeTaskOptions.Admission)
    internal fun requireSelected(c:Context,pin:NexusPrivateReviewSource.Binding,project:String){
        require(pin.profile=="K01")
        when(pin.kind){
            "knowledge"->{
                val row=files.metadata(c,pin)
                require(files.requireStudySelection(c,row)==pin && row.optString("project","").let{it.isEmpty() || it==project})
            }
            "first"->require(!files.hasOperationalSelection(c,pin.namespace) && NexusFirstFiles.binding(NexusFirstFiles.receipt(c,pin.key))==pin)
            else->error("Unsupported Knowledge source.")
        }
    }
    private fun source(c:Context,pin:NexusPrivateReviewSource.Binding,project:String):Source{
        requireSelected(c,pin,project)
        if(pin.kind=="knowledge")return Source(files.file(c,pin),files.admission(c,pin))
        val row=NexusFirstFiles.receipt(c,pin.key)
        require(row.get("published")==false && row.get("qualityAccepted")==false && NexusFirstFiles.binding(row)==pin)
        val grant=row.optJSONObject("opening")?:error("The first Character has no retained opening approval.")
        return Source(requireNotNull(NexusFirstFiles.baseline(c,"K01",pin.namespace,pin.revision,pin.sha,pin.bytes)),
            NexusNativeTaskOptions.parse(grant.toString()))
    }

    private fun <T> read(c:Context, pin:NexusPrivateReviewSource.Binding, project:String, s:CancellationSignal,
                         action:(NativePackage,Task)->T):T {
        val source=source(c,pin,project)
        val grant=source.grant
        val options=p.copy(grant.trust).put("compute",false).put("edit",false)
            .put("revision",pin.revision).put("preservedBaselineSha256",pin.sha)
        NexusNativeTaskOptions.applyOpeningGrant(options,grant)
        NexusNativeHost.initialize(c)
        NexusResidentBudget.requireOpening(c,options)
        return NativePackage(source.file,options.toString()).use{ n->
            s.setOnCancelListener(n::cancel)
            try {
                s.throwIfCanceled()
                val cap=JSONObject(n.request("""{"method":"capabilities"}"""))
                require(cap.get("authority")=="Authorized" && cap.get("profile")=="K01" &&
                    cap.get("namespace")==pin.namespace && cap.get("revision")==pin.revision &&
                    cap.get("preservedBaselineSha256")==pin.sha && cap.get("compute")==false && cap.get("edit")==false)
                val response=JSONObject(n.request(JSONObject().put("method","nativeIdentificationEvidence")
                    .put("mode","signed-task").put("expected",pin.revision).toString()))
                val task=Task(pin,response.getString("instruction"),response.getLong("bytes"),response.getString("sha256"))
                require(response.get("schema")=="asterion.signed-e08-input/1" && response.get("namespace")==pin.namespace &&
                    response.get("revision")==pin.revision && response.get("resource")==RESOURCE &&
                    task.brief.isNotBlank() && task.size>0 && p.sha.matches(task.sha))
                s.throwIfCanceled()
                action(n,task)
            }finally{s.setOnCancelListener(null)}
        }
    }

    fun options(c:Context, project:String, s:CancellationSignal):Options {
        var unavailable=0
        val rows=files.entries(c,s){unavailable++}
        val pins=rows.filter{it.optString("profile")=="K01" && it.optString("project","").let{p->p.isEmpty() || p==project}}.map(files::binding)+
            NexusFirstFiles.entries(c).filter{!it.optBoolean("incomplete") && it.optString("profile")=="K01" && !files.hasOperationalSelection(c,it.getString("namespace"))}.map(NexusFirstFiles::binding)
        val tasks=mutableListOf<Task>()
        for(pin in pins){
            s.throwIfCanceled()
            try{tasks.add(read(c,pin,project,s){_,task->task})}
            catch(stop:OperationCanceledException){throw stop}
            catch(stop:java.io.InterruptedIOException){throw stop}
            catch(e:Exception){
                s.throwIfCanceled()
                // Appearance-only signed K01 files are not task choices.
                if(e.message?.contains("K01 does not contain a signed E08 task")!=true)unavailable++
            }
        }
        return Options(tasks,unavailable)
    }

    /** Automation must neither choose a conflicting instruction nor invent
     * an observation prompt when no owner-admitted task matches. */
    internal fun exactTask(options:Options,sourceSha:String,bytes:Long):Task?{
        require(p.sha.matches(sourceSha)&&bytes>0L)
        if(options.unavailable!=0)return null
        return options.tasks.singleOrNull{it.sha==sourceSha&&it.size==bytes}
    }

    private fun readOriginal(c:Context,project:String,selected:Task,s:CancellationSignal,
                             checkCurrent:()->Unit={},consume:(ByteArray)->Unit){
        read(c,selected.pin,project,s){n,current->
            require(current==selected){"The signed task changed. Select it again."}
            val digest=MessageDigest.getInstance("SHA-256")
            var at=0L
            while(at<current.size){
                s.throwIfCanceled()
                if(at%(4L shl 20)==0L)checkCurrent()
                val count=minOf(current.size-at,64L*1024)
                val chunk=n.range(RESOURCE,at,at+count)
                require(chunk.size.toLong()==count){"Incomplete signed original."}
                consume(chunk);digest.update(chunk);at+=count
            }
            s.throwIfCanceled();checkCurrent()
            require(at==current.size && p.hex(digest.digest())==current.sha){"The original differs from the signed K01."}
        }
        requireSelected(c,selected.pin,project)
    }

    /** Validate the entire independently signed original without using it
     * as a substitute for Core's already authorized exact account original. */
    internal fun verifyOriginal(c:Context,project:String,selected:Task,s:CancellationSignal,current:()->Unit)=
        readOriginal(c,project,selected,s,current){}

    fun run(c:Context, producer:NexusPrivateReviewSource.Binding, project:String, selected:Task,
            s:CancellationSignal):NexusIdentificationEvidence.SavedObservation {
        val maximum=NexusIdentificationEvidence.maximum(c,producer,s)
        require(selected.size in 1..maximum){"The original exceeds this E08 edition’s signed input limit."}
        val dir=c.cacheDir.canonicalFile
        val temp=File.createTempFile("signed-e08-",".pending",dir)
        try{
            FileOutputStream(temp).use{out->
                readOriginal(c,project,selected,s){chunk->
                    require(NexusPhoneBudget.spendable(dir)>=chunk.size){"Not enough room for the exact original."}
                    out.write(chunk)
                }
                out.fd.sync()
            }
            require(temp.length()==selected.size)
            s.throwIfCanceled()
            return NexusIdentificationEvidence.observe(c,producer,project,Uri.fromFile(temp),selected.brief,null,s,selected)
        }finally{temp.delete()}
    }
}
