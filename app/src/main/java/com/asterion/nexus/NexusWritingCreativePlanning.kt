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
        require(NexusWritingCreative.Source.read(row)==source&&row.optString("project").let{it.isBlank()||it==project||request.creation!=null&&project.isBlank()}&&NexusVisualKnowledge.accepts(row,"E07"))
        if(current){
            if(request.creation==null)NexusKnowledgeFiles.requireStudySelection(c,row)
            else NexusKnowledgeFiles.file(c,NexusKnowledgeFiles.binding(row))
        }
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
        val legacyOwner=JSONObject().put("schema","nexus.writing-outline/1").put("producer",pin.sha).put("revision",pin.revision)
            .put("project",project).put("request",request.wire()).put("knowledge",p.digest(p.canonical(knowledge)))
        val base=File(c.noBackupFilesDir.canonicalFile,"nexus-writing-outlines").also{require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()))}
        val legacyJournal=AtomicFile(File(base,p.digest(legacyOwner)+".json"))
        val old=NexusPhoneReview.load(legacyJournal)
        val semantic=old==null
        val priorOwner=p.copy(legacyOwner).put("schema","nexus.writing-outline/2").put("planningPolicy","acquired-outline-context/2")
        val priorJournal=AtomicFile(File(base,p.digest(priorOwner)+".json"))
        val retainedPrior=if(semantic)NexusPhoneReview.load(priorJournal)else null
        val perspectiveOwner=p.copy(legacyOwner).put("schema","nexus.writing-outline/3").put("planningPolicy","acquired-outline-context/3")
        val perspectiveJournal=AtomicFile(File(base,p.digest(perspectiveOwner)+".json"))
        val retainedPerspective=if(semantic&&retainedPrior==null)NexusPhoneReview.load(perspectiveJournal)else null
        val policy=when{
            !semantic->null
            retainedPrior!=null->"acquired-outline-context/2"
            retainedPerspective!=null->"acquired-outline-context/3"
            else->"acquired-outline-context/4"
        }
        val relational=policy=="acquired-outline-context/4"
        val perspective=policy in setOf("acquired-outline-context/3","acquired-outline-context/4")
        // A new plan gets claim-level relational planning. An already
        // started outline retains its exact old journal and native policy.
        val owner=when{
            !semantic->legacyOwner
            relational->p.copy(legacyOwner).put("schema","nexus.writing-outline/4").put("planningPolicy",policy)
            perspective->perspectiveOwner
            else->priorOwner
        }
        val id=p.digest(owner)
        val journal=if(semantic)AtomicFile(File(base,"$id.json"))else legacyJournal
        val retained=when{
            !semantic->old
            relational->NexusPhoneReview.load(journal)
            perspective->retainedPerspective
            else->retainedPrior
        }
        val outline=mutableListOf<NexusWritingCreative.Outline>()
        retained?.let{row->
            require(p.same(row.getJSONObject("owner"),owner))
            val values=row.getJSONArray("outline");require(values.length()<=request.sections)
            for(i in 0 until values.length()){
                val row=NexusWritingCreative.Outline.read(values.getJSONObject(i));row.verifyEarlier(outline);require(row.planningPolicy==policy);outline.add(row)
            }
        }
        val vm=Runtime.getRuntime()
        fun free()=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
        val profiles=NexusWritingMemory.Cache(::free)
        NexusVisualKnowledge.read(c,pin,signal){native->
            val route=NexusTextSpecialistRouting.freeze(NexusTextSpecialistRouting.creative(c,pin,project,request),pin,retained!=null){NexusTextSpecialistRouting.plan(native,pin)}
            if(route!=null)outline.forEach{NexusTextSpecialistRouting.writingReceipt(route,it.wire())}
            while(outline.size<request.sections){
                current();NexusPhoneBudget.ready(c,signal)
                val number=outline.size+1
                progress("Planning section $number of ${request.sections}")
                val input=JSONObject().put("method","nativeWritingSection").put("expected",pin.revision)
                    .put("mode",if(number==1)"open" else "continue").put("brief",request.outlineBrief()).put("knowledge",knowledge)
                if((0 until knowledge.length()).any{knowledge.getJSONObject(it).has("writtenPolicy")})
                    input.put("writingContext",NexusWritingMethodologyCooperation.context(request,"outline",number,request.sections))
                if(semantic)input.put("retainNarrativeSemantic",true).put("manuscriptTrajectoryPolicy","source-state-trajectories/1")
                    .put("manuscriptAgendaPolicy",if(relational)"open-relational-recall/7"else if(perspective)"character-information-access/6"else "character-objective-recall/5")
                var requested=emptyList<Int>()
                if(number>1){
                    val direction=request.outlineDirection(number)
                    input.put("direction",direction).put("opening",outline.first().literal).put("previous",outline.last().literal)
                    if(number>=4){
                        val query=NexusWritingMemory.profile(request.idea+"\n"+direction+"\n"+outline.last().literal)
                        val allowance=(free()/24).coerceAtLeast(0L)
                        val candidates=(2 until number-1).mapNotNull{section->
                            signal.throwIfCanceled();val earlier=outline[section-1]
                            val bytes=p.utf8(earlier.literal).size.toLong()
                            if(bytes !in 1..allowance)null else NexusWritingMemory.Passage(section,earlier.digest,bytes,
                                NexusWritingMemory.matching(profiles.acquire(earlier.digest){earlier.literal},query))
                        }
                        fun source(section:Int):NexusWritingSemanticRecall.Source{
                            val prior=outline[section-1]
                            return NexusWritingSemanticRecall.Source(section,prior.digest,prior.narrativeObservation?.let(::JSONObject))
                        }
                        val eligible=candidates.mapTo(hashSetOf()){it.section}
                        val typed=if(semantic)NexusWritingSemanticRecall.evidence(query,source(number-1),source(1),
                            (2 until number-1).asSequence().map(::source).asIterable(),free()/16,trajectoryAware=true,perspectiveAware=perspective,relationalAware=relational).filterKeys{it in eligible}else emptyMap()
                        requested=NexusWritingMemory.select(query,candidates,allowance,typed).map{it.section}
                        if(requested.isNotEmpty()){
                            input.put("earlierContinuity",JSONArray(requested.map{section->val earlier=outline[section-1]
                                JSONObject().put("section",section).put("sha256",earlier.digest).put("text",earlier.literal)}))
                                .put("sectionOrdinal",number).put("retrievalContinuity",true)
                        }
                    }
                    if(semantic){
                        val carried=JSONArray()
                        for(section in (listOf(1,number-1)+requested).distinct().sorted()){
                            val prior=outline[section-1]
                            prior.narrativeObservation?.let{carried.put(JSONObject().put("section",section).put("observation",JSONObject(it)))}
                        }
                        if(carried.length()>0)input.put("manuscriptSemantic",carried).put("sectionOrdinal",number)
                    }
                }
                route?.let{input.put("textSpecialistRoute",it)}
                val result=JSONObject(native.request(input.toString()))
                require(result.getString("schema")=="asterion.writing-section/1"&&result.getString("revision")==pin.revision&&result.getString("namespace")==pin.namespace&&
                    !result.getBoolean("canonicalWrite")&&!result.getBoolean("qualityAccepted"))
                NexusTextSpecialistRouting.writingReceipt(route,result)
                val entry=NexusWritingCreative.Outline(result.getString("text"),result.getString("operationDigest"),result.getString("capturedSha256"),result.getString("literalSha256"),result.getBoolean("complete"),
                    NexusWritingCreative.Outline.excerpts(result.optJSONArray("earlierContinuity")),result.optJSONObject("textSpecialistRouting")?.let(p::canonical),
                    if(semantic)result.optJSONObject("narrativeObservation")?.let(p::canonical)else null,
                    if(semantic)result.optJSONObject("narrativeAgenda")?.let(p::canonical)else null,
                    policy)
                require(entry.earlier.isEmpty()||entry.earlier.map{it.section}==requested){"Native outline recalled different earlier passages."}
                entry.verifyEarlier(outline)
                current();outline.add(entry)
                NexusPhoneReview.save(journal,JSONObject().put("owner",owner).put("outline",JSONArray(outline.map{it.wire()})))
            }
        }
        val brief=NexusWritingCreative.productionBrief(request,outline)
        NexusWritingSequence.Plan(brief,outline.drop(1).map{it.literal},null,"",creative=request,outline=outline.toList())
    }
}
