package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Actual native outline acquisition. Each accepted outline row is a literal
 * returned by E07, not a template or invented learned evidence. An interrupted
 * outline continues with the same producer, genre, references and prior rows. */
internal object NexusWritingCreativePlanning {
    private val p=NexusCorpusProtocol
    fun rows(c:Context,request:NexusWritingCreative.Request,project:String,current:Boolean):List<JSONObject> = request.sources.map{source->
        val row=NexusKnowledgeFiles.resolve(c,source.namespace,source.sha)
        require(NexusWritingCreative.Source.read(row)==source&&row.optString("project").let{it.isBlank()||it==project}&&NexusVisualKnowledge.accepts(row,"E07"))
        if(current)NexusKnowledgeFiles.requireStudySelection(c,row)
        row
    }
    fun prepare(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,request:NexusWritingCreative.Request,
                signal:CancellationSignal,progress:(String)->Unit):NexusWritingSequence.Plan=NexusPhoneBudget.exclusive(c,signal){
        require(pin.profile=="E07"&&pin.kind=="integrated")
        fun current(){signal.throwIfCanceled();rows(c,request,project,true)}
        current()
        if(request.sections==1)return@exclusive NexusWritingSequence.Plan(request.opening(),emptyList(),null,"",creative=request)
        val selected=rows(c,request,project,true)
        val knowledge=NexusVisualKnowledge.production(c,"E07",selected,signal)
        val owner=JSONObject().put("schema","nexus.writing-outline/1").put("producer",pin.sha).put("revision",pin.revision)
            .put("project",project).put("request",request.wire()).put("knowledge",p.digest(p.canonical(knowledge)))
        val id=p.digest(owner)
        val base=File(c.noBackupFilesDir.canonicalFile,"nexus-writing-outlines").also{require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()))}
        val journal=AtomicFile(File(base,"$id.json"))
        val retained=NexusPhoneReview.load(journal)
        val outline=mutableListOf<NexusWritingCreative.Outline>()
        retained?.let{row->
            require(p.same(row.getJSONObject("owner"),owner))
            val values=row.getJSONArray("outline");require(values.length()<=request.sections)
            for(i in 0 until values.length())outline.add(NexusWritingCreative.Outline.read(values.getJSONObject(i)))
        }
        NexusVisualKnowledge.read(c,pin,signal){native->
            while(outline.size<request.sections){
                current();NexusPhoneBudget.ready(c,signal)
                val number=outline.size+1
                progress("Planning section $number of ${request.sections}")
                val input=JSONObject().put("method","nativeWritingSection").put("expected",pin.revision)
                    .put("mode",if(number==1)"open" else "continue").put("brief",request.outlineBrief()).put("knowledge",knowledge)
                if(number>1)input.put("direction",request.outlineDirection(number)).put("opening",outline.first().literal).put("previous",outline.last().literal)
                val result=JSONObject(native.request(input.toString()))
                require(result.getString("schema")=="asterion.writing-section/1"&&result.getString("revision")==pin.revision&&result.getString("namespace")==pin.namespace&&
                    !result.getBoolean("canonicalWrite")&&!result.getBoolean("qualityAccepted"))
                val entry=NexusWritingCreative.Outline(result.getString("text"),result.getString("operationDigest"),result.getString("capturedSha256"),result.getString("literalSha256"),result.getBoolean("complete"))
                current();outline.add(entry)
                NexusPhoneReview.save(journal,JSONObject().put("owner",owner).put("outline",JSONArray(outline.map{it.wire()})))
            }
        }
        val brief=NexusWritingCreative.productionBrief(request,outline)
        NexusWritingSequence.Plan(brief,outline.drop(1).map{it.literal},null,"",creative=request,outline=outline.toList())
    }
}
