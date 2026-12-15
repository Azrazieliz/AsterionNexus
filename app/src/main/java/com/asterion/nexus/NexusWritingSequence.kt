package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Reopen exact literals, never re-generate protected work during a selected
 * correction. A writing draft is not a review witness or canonical memory. */
internal object NexusWritingSequence {
    const val SCHEMA="nexus.writing-sequence/1"
    private val p=NexusCorpusProtocol
    private val store=NexusIntegratedExecutables
    data class Plan(val brief:String,val directions:List<String>,val section:Int?,val correction:String,val through:Int?=null){
        fun body():JSONObject{
            require(brief.isNotBlank()&&directions.isNotEmpty()&&directions.none{it.isBlank()}){"Add a brief and at least one continuation"}
            require(if(section==null)correction.isBlank() else section in 1..directions.size+1&&correction.isNotBlank()){
                "Provide a valid section number and its correction together"
            }
            if(through!=null)require(section!=null&&through in (section+1)..(directions.size+1)){
                "Choose the last later section to carry this revision into."
            }
            return JSONObject().put("brief",brief).put("directions",JSONArray(directions))
                .put("section",section).put("correction",correction)
                .apply{if(through!=null)put("carryThrough",through)}
        }
    }
    private fun location(c:Context,pin:NexusPrivateReviewSource.Binding,project:String):File{
        require(pin.profile=="E07"&&pin.kind=="integrated")
        val dir=File(c.noBackupFilesDir.canonicalFile,"writing-"+p.digest(pin.sha+"/"+project))
        require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdir()))
        return dir
    }
    private const val POINTER="nexus.writing-sequence.latest/1"
    private fun planFile(base:File,id:String):AtomicFile{
        require(p.sha.matches(id))
        return AtomicFile(File(base,"plan-"+id).also{require(it.canonicalFile==it)})
    }
    private fun archive(base:File,id:String,owner:JSONObject){
        val file=planFile(base,id)
        val retained=NexusPhoneReview.load(file)
        if(retained==null){
            require(NexusPhoneBudget.spendable(base)>=p.utf8(p.canonical(owner)).size+4096L){"Free storage to preserve this plan"}
            NexusPhoneReview.save(file,owner)
        }else require(p.same(retained,owner))
    }
    private fun remember(base:File,id:String,owner:JSONObject){
        val current=AtomicFile(File(base,"latest"))
        // Carry the last signed legacy row forward before replacing it.
        val previous=NexusPhoneReview.load(current)
        if(previous?.optString("schema")==SCHEMA)archive(base,p.digest(previous),previous)
        archive(base,id,owner)
        NexusPhoneReview.save(current,JSONObject().put("schema",POINTER).put("plan",id))
    }
    fun latest(c:Context,pin:NexusPrivateReviewSource.Binding,project:String):Plan?{
        val base=location(c,pin,project)
        val latest=NexusPhoneReview.load(AtomicFile(File(base,"latest")))?:return null
        return if(latest.getString("schema")==POINTER)plan(c,pin,project,latest.getString("plan"))
            else decode(latest,pin,project)
    }
    fun plan(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,id:String):Plan{
        val base=location(c,pin,project)
        val owner=NexusPhoneReview.load(planFile(base,id))
            ?:checkNotNull(NexusPhoneReview.load(AtomicFile(File(base,"latest"))))
        require(p.digest(owner)==id){"The exact saved plan is unavailable"}
        return decode(owner,pin,project)
    }
    private fun decode(latest:JSONObject,pin:NexusPrivateReviewSource.Binding,project:String):Plan{
        require(latest.getString("schema")==SCHEMA&&latest.getString("project")==project&&
            latest.getString("executable")==pin.sha&&latest.getString("revision")==pin.revision)
        val values=latest.getJSONArray("directions")
        return Plan(latest.getString("brief"),List(values.length()){values.getString(it)},
            if(latest.has("section"))latest.getInt("section")else null,latest.getString("correction"),
            if(latest.has("carryThrough"))latest.getInt("carryThrough")else null).also{it.body()}
    }
    /** Downstream readers must consume the effective literal, not treat
     * an optional continuity revision as merely annotations on old text. */
    internal fun effectiveSections(receipt:JSONObject):List<JSONObject>{
        val originals=receipt.getJSONArray("sections")
        val output=MutableList(originals.length()){originals.getJSONObject(it)}
        val revised=receipt.optInt("revisedSection",0)
        require(output.isNotEmpty()&&(revised==0||revised in 1..output.size)&&
            (revised!=0)==receipt.has("revisionResult"))
        if(revised!=0)output[revised-1]=receipt.getJSONObject("revisionResult")
        receipt.optJSONArray("propagatedSections")?.let{changes->
            require(revised in 1 until output.size&&changes.length() in 1..(output.size-revised))
            val change=output[revised-1].getString("literalSha256")
            for(i in 0 until changes.length()){
                val row=changes.getJSONObject(i)
                val position=revised+i
                require(row.getInt("section")==position+1&&row.getString("changeSha256")==change&&
                    row.getString("originalSha256")==originals.getJSONObject(position).getString("literalSha256")&&
                    row.getString("priorEffectiveSha256")==output[position-1].getString("literalSha256"))
                output[position]=row.getJSONObject("result")
            }
        }
        return output
    }

    fun run(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,plan:Plan,signal:CancellationSignal,
            permit:String?=null,progress:(String)->Unit):String=NexusPhoneBudget.exclusive(c,signal){
        val route=NexusMeasuredProduction.current(c,pin,permit)
        if(route!=null){
            require(plan.directions.size>=2&&(plan.section==null||plan.section in 1..plan.directions.size)){
                "Use at least three chronological sections and revise a non-closing passage."
            }
            if(plan.through!=null)require(route.carriedWriting&&plan.through==plan.directions.size+1&&
                plan.section!=null&&plan.section<plan.directions.size){
                "This operation needs a carried-revision certificate and at least two later sections through the conclusion."
            }
        }
        val base=location(c,pin,project)
        val selected=store.productionKnowledge(c,pin)
        val knowledge=if(selected!=null&&selected.length()>0)NexusJointActivation.production(c,pin,selected,signal) else JSONArray()
        val closure=JSONArray()
        for(i in 0 until knowledge.length()){
            val source=knowledge.getJSONObject(i)
            closure.put(JSONObject().apply{
                for(k in listOf("profile","namespace","revision","sha256","manifestChunk"))put(k,source.getString(k))
            })
        }
        fun current(){
            signal.throwIfCanceled()
            route?.check(c)
            require(p.same(store.productionKnowledge(c,pin)?:JSONObject(),selected?:JSONObject())){
                "The signed writing dependencies changed. Reopen the workspace."
            }
        }
        val max=minOf(NexusCreatorSpans.STORAGE_LIMIT,
            NexusNativeTaskOptions.positiveInteger(store.retained(c,pin).admission.resources,"output_bytes"))
        val owner=plan.body().put("schema",SCHEMA).put("project",project).put("executable",pin.sha)
            .put("revision",pin.revision).put("knowledge",closure)
        val id=p.digest(owner)
        require(p.utf8(owner.toString()).size.toLong()<=minOf(max,8L shl 20)){"Split the section plan before saving"}
        remember(base,id,owner)
        val receipt=JSONObject().put("schema",SCHEMA).put("plan",id).put("project",project)
            .put("executable",pin.sha).put("revision",pin.revision).put("maximumTextBytes",max).put("knowledge",closure)
            .put("qualityAccepted",false).put("canonicalWrite",false)
        route?.mark(receipt)
        val original=JSONArray()
        val vm=Runtime.getRuntime()
        fun admit(bytes:Long){
            val free=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
            require(bytes in 1..minOf(max,free/12)){"A section exceeds current working memory or the signed output grant"}
        }
        fun sectionFile(row:JSONObject):File {
            val sha=row.getString("literalSha256")
            require(p.sha.matches(sha))
            return File(base,"$sha.txt").also{file->
                require(file.isFile&&file.canonicalFile==file&&file.length()==row.getLong("bytes")&&file.length()>0)
            }
        }
        fun literal(row:JSONObject):String{
            val file=sectionFile(row)
            admit(file.length())
            return file.readText(Charsets.UTF_8).also{require(p.digest(it)==row.getString("literalSha256")){"A protected section changed"}}
        }
        NexusVisualKnowledge.read(c,pin,signal){native->
            fun render(mode:String,index:Int,direction:String?,opening:String?,previous:String?,draft:String?,change:String?=null):JSONObject{
                NexusPhoneBudget.ready(c,signal)
                val request=JSONObject().put("method","nativeWritingSection").put("mode",mode).put("expected",pin.revision)
                    .put("brief",plan.brief).put("direction",direction).put("opening",opening)
                    .put("previous",previous).put("draft",draft).put("knowledge",knowledge).apply{
                        if(change!=null)put("change",change)
                    }
                val key=p.digest(JSONObject().put("schema",SCHEMA).put("section",index).put("request",request))
                val grant=AtomicFile(File(base,"$key.signed"))
                val existing=NexusPhoneReview.load(grant)
                if(existing!=null){
                    require(existing.getString("owner")==pin.sha&&existing.getString("sectionKey")==key&&
                        existing.getString("revision")==pin.revision&&existing.getString("schema")=="asterion.writing-section/1")
                    if(mode=="revise-context")require(existing.getInt("revisedContextBytes")>0)
                    literal(existing)
                    return existing
                }
                val wire=request.toString()
                admit(p.utf8(wire).size.toLong())
                val observed=JSONObject(native.request(wire))
                require(observed.getString("schema")=="asterion.writing-section/1"&&observed.getString("namespace")==pin.namespace&&
                    observed.getString("revision")==pin.revision&&!observed.getBoolean("qualityAccepted")&&!observed.getBoolean("canonicalWrite"))
                if(mode=="revise-context")require(observed.getInt("revisedContextBytes")>0){
                    "The native Writing result did not use the revised context"
                }
                val text=observed.remove("text") as String
                val bytes=p.utf8(text);val digest=observed.getString("literalSha256")
                require(p.digest(text)==digest&&text.isNotBlank())
                admit(bytes.size.toLong())
                val dest=File(base,"$digest.txt")
                require(dest.canonicalFile==dest)
                signal.throwIfCanceled()
                if(!dest.exists()){
                    require(NexusPhoneBudget.spendable(base)>=bytes.size){"Free storage and resume the same plan"}
                    val pending=File.createTempFile("section-",null,base)
                    try{
                        FileOutputStream(pending).use{it.write(bytes);it.fd.sync()}
                        require(pending.renameTo(dest))
                    }finally{pending.delete()}
                }
                observed.put("bytes",bytes.size).put("sectionKey",key).put("owner",pin.sha)
                literal(observed)
                NexusPhoneReview.save(grant,observed)
                return observed
            }
            for(i in 0..plan.directions.size){
                progress("Writing section "+(i+1)+" of "+(plan.directions.size+1))
                val row=if(i==0)render("open",0,null,null,null,null)
                else render("continue",i,plan.directions[i-1],literal(original.getJSONObject(0)),literal(original.getJSONObject(i-1)),null)
                original.put(row)
            }
            plan.section?.let{section->
                progress("Revising section $section and checking the untouched passages")
                val draft=original.getJSONObject(section-1)
                val revision=render("revise",section-1,plan.correction,null,null,literal(draft))
                require(revision.getString("literalSha256")!=draft.getString("literalSha256")){"Writing returned the unchanged section. The draft is preserved."}
                receipt.put("revisedSection",section).put("revisionResult",revision)
                plan.through?.let{last->
                    val changes=JSONArray()
                    var previous=revision
                    val opening=if(section==1)revision else original.getJSONObject(0)
                    for(number in section+1..last){
                        progress("Rechecking continuity in section $number of ${original.length()}")
                        val before=original.getJSONObject(number-1)
                        val direction=NexusWritingConsequences.direction(plan.correction,plan.directions[number-2])
                        val changed=render("revise-context",number-1,direction,literal(opening),literal(previous),
                            literal(before),literal(revision))
                        changes.put(JSONObject().put("section",number).put("result",changed)
                            .put("originalSha256",before.getString("literalSha256"))
                            .put("changeSha256",revision.getString("literalSha256"))
                            .put("priorEffectiveSha256",previous.getString("literalSha256")))
                        previous=changed
                    }
                    receipt.put("propagatedSections",changes)
                }
            }
        }
        current()
        receipt.put("sections",original)
        val effective=effectiveSections(receipt)
        val complete=effective.all{it.getBoolean("complete")}
        receipt.put("complete",complete)
        val message="Saved "+original.length()+" sections in Writing results."+
            if(complete)" The wording still needs your review." else " This draft came from an incomplete search."
        val assemblyKey=p.digest(receipt)
        val assembly=AtomicFile(File(base,"$assemblyKey.assembly"))
        val prior=NexusPhoneReview.load(assembly)
        if(prior!=null){
            require(prior.getString("schema")=="nexus.writing-assembly/1"&&prior.getString("basis")==assemblyKey&&
                p.sha.matches(prior.getString("sha256")))
            current()
            val verified=p.copy(receipt).put("literalSha256",prior.getString("sha256"))
            if(NexusIntegratedResults.recoverWritingCapture(c,pin,verified,prior.getLong("bytes"),signal))
                return@exclusive message
        }
        val output=File.createTempFile("document-",null,base)
        try{
            val digest=MessageDigest.getInstance("SHA-256")
            var extent=0L
            FileOutputStream(output).use{out->
                fun emit(bytes:ByteArray,count:Int){
                    signal.throwIfCanceled()
                    extent=Math.addExact(extent,count.toLong())
                    require(extent<=max&&NexusPhoneBudget.spendable(base)>=count){"Preserve space for the ordered document"}
                    digest.update(bytes,0,count);out.write(bytes,0,count)
                }
                val buffer=ByteArray(65536)
                val boundary=p.utf8("\n\n")
                for(i in 0 until original.length()){
                    val section=effective[i]
                    if(i!=0)emit(boundary,boundary.size)
                    val expected=section.getLong("bytes")
                    val sectionHash=MessageDigest.getInstance("SHA-256")
                    var copied=0L
                    sectionFile(section).inputStream().use{input->
                        while(copied<expected){
                            signal.throwIfCanceled()
                            val n=input.read(buffer,0,minOf(expected-copied,buffer.size.toLong()).toInt())
                            require(n>0){"A protected section is incomplete"}
                            copied+=n
                            sectionHash.update(buffer,0,n);emit(buffer,n)
                        }
                        require(input.read()==-1&&p.hex(sectionHash.digest())==section.getString("literalSha256")){
                            "A protected section changed while assembling this document"
                        }
                    }
                }
                out.fd.sync()
            }
            val outputSha=p.hex(digest.digest())
            if(prior!=null)require(prior.getString("sha256")==outputSha&&prior.getLong("bytes")==extent){
                "The exact ordered document differs from its signed capture"
            }
            receipt.put("literalSha256",outputSha)
            current()
            if(prior==null)NexusPhoneReview.save(assembly,JSONObject().put("schema","nexus.writing-assembly/1")
                .put("basis",assemblyKey).put("sha256",outputSha).put("bytes",extent))
            NexusIntegratedResults.retainWriting(c,pin,output,receipt,signal)
            message
        }finally{output.delete()}
    }
}
