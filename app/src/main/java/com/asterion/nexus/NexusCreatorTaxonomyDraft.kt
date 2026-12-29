package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject

/** Ordinary E09 proposal with a pinned read-only K07 family. The only
 * write-capable step stays in the already existing independent K07 editor. */
internal object NexusCreatorTaxonomyDraft {
    private val p=NexusCorpusProtocol
    data class Family(val pin:NexusPrivateReviewSource.Binding,val code:String,val names:List<String>,val scope:String){
        fun wire()=JSONObject().put("canonicalNamespace",code).put("names",JSONArray(names))
            .put("recognitionScope",scope).put("sourcePin",JSONObject().put("namespace",pin.namespace)
                .put("revision",pin.revision).put("sha256",pin.sha))
        val label get()=names.firstOrNull()?:code
    }
    data class Suggestion(val name:String,val definition:String,val aliases:List<String>,val broader:List<String>,
                          val familyMatches:Boolean,val scopeMatches:Boolean,val existing:List<String>,
                          val unresolvedBroader:List<String>,val digest:String,
                          val readable:Boolean,val exactMatches:JSONObject)
    data class Draft(val family:Family,val suggestions:List<Suggestion>,val complete:Boolean,val unresolved:Int,val producerRevision:String,val producerSha:String,val decoderDigest:String)
    private fun strings(rows:JSONArray?):List<String> = rows?.let{a->(0 until a.length()).mapNotNull{a.opt(it) as? String}}.orEmpty()

    private fun catalog(native:NativePackage,pin:NexusPrivateReviewSource.Binding,mode:String,signal:CancellationSignal,
                        configure:(JSONObject)->Unit={}):JSONObject{
        signal.throwIfCanceled()
        val request=JSONObject().put("method","nativeQuery").put("operation","canonicalCatalog").put("mode",mode)
            .put("namespace",pin.namespace).put("revision",pin.revision)
        configure(request)
        val result=JSONObject(native.request(request.toString()))
        require(result.getString("revision")==pin.revision&&result.getString("namespace")==pin.namespace&&
            result.getString("canonicalAuthority")=="pinned-signed-K07"&&!result.getBoolean("ownerWrite")&&
            !result.getBoolean("canonicalWrite")&&result.getString("scope")=="read-only-creator-semantic-teaching")
        return result
    }
    private fun families(native:NativePackage,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):List<Family>{
        val rows=catalog(native,pin,"creator-study-families",signal).getJSONArray("entries")
        return (0 until rows.length()).mapNotNull{i->
            val row=rows.getJSONObject(i)
            val definition=row.optJSONObject("definition")?:return@mapNotNull null
            val scope=definition.optJSONObject("authorityContract")?.optJSONObject("recognitionFamily")?.optString("scope")
                ?.takeIf{it=="subject"||it=="image"}?:return@mapNotNull null
            val names=strings(definition.optJSONArray("names")).filter(String::isNotBlank)
            if(row.optString("state")!="active"||definition.optString("kind")!="tag"||names.isEmpty())return@mapNotNull null
            Family(pin,row.getString("canonicalNamespace"),names,scope)
        }.sortedBy{it.label}
    }
    fun families(c:Context,signal:CancellationSignal):List<Family>{
        val row=NexusKnowledgeQuestions.preferredCatalog(NexusK07Transfer.catalogs(c,signal))
            ?:error("Open the existing Identification index first")
        val pin=NexusFirstFiles.binding(row)
        return NexusKnowledgeQuestions.creatorTaxonomyStudy(c,pin,signal){families(it,pin,signal)}
    }
    private fun resolve(native:NativePackage,family:Family,name:String,signal:CancellationSignal,includeRetired:Boolean=false):List<JSONObject>{
        if(name.isBlank())return emptyList()
        val result=catalog(native,family.pin,"creator-study-resolve",signal){q->q.put("canonicalNamespace",family.code)
            .put("name",name).put("locale","*").put("scope","*")}
        require(result.getBoolean("complete")){"Exact signed family label resolution is incomplete"}
        val rows=result.getJSONArray("entries")
        return (0 until rows.length()).map(rows::getJSONObject).filter{
            it.optString("canonicalNamespace")==family.code&&(includeRetired||it.optString("lifecycle","active")=="active")&&
                p.sha.matches(it.optString("entryDigest"))
        }
    }
    fun exactMatches(c:Context,family:Family,label:String,signal:CancellationSignal):JSONArray=
        NexusKnowledgeQuestions.creatorTaxonomyStudy(c,family.pin,signal){native->
            require(families(native,family.pin,signal).any{it==family})
            JSONArray(resolve(native,family,label,signal,true).map{row->JSONObject()
                .put("id",row.getString("canonicalId")).put("name",row.getString("canonicalName"))
                .put("entryDigest",row.getString("entryDigest")).put("lifecycle",row.getString("lifecycle"))})
        }

    fun create(c:Context,family:Family,brief:String,signal:CancellationSignal):Draft=
        study(c,family,brief,null,signal)

    /** The observed label is an actual owner-corrected local tag, not a
     * decoder-generated label or authority over the signed K07 family. */
    fun createObserved(c:Context,family:Family,label:String,sources:List<JSONObject>,signal:CancellationSignal):Draft {
        require(sources.size>=2&&sources.map{it.getJSONObject("source").getString("sha256")}.distinct().size==sources.size&&
            sources.map{it.getString("raster")}.distinct().size==sources.size&&
            sources.map{it.getString("reviewSourceGroup")}.distinct().size==sources.size&&sources.all{source->
                p.sha.matches(source.getString("reviewSourceGroup"))&&source.get("independentAuthorshipEstablished")==false&&
                source.getJSONObject("nativeFamilyContext").let{context->
                    context.getString("schema")=="nexus.retained-taxonomy-family-context/1"&&context.getString("family")==family.code&&
                        context.getString("scope")==family.scope&&p.same(context.getJSONObject("source"),source.getJSONObject("source"))&&
                        context.get("canonicalWrite")==false&&context.get("newTermRecognitionEstablished")==false
                }
            })
        return study(c,family,label,sources,signal)
    }

    private fun study(c:Context,family:Family,brief:String,sources:List<JSONObject>?,signal:CancellationSignal):Draft{
        require(brief.isNotBlank())
        // Freeze the exact signed family before using E09; no live writer is
        // consulted and no new canonical IDs are reserved.
        val observed=NexusKnowledgeQuestions.creatorTaxonomyStudy(c,family.pin,signal){native->
            require(families(native,family.pin,signal).any{it==family}){"This selected taxonomy family changed"}
            val known=resolve(native,family,brief,signal,sources!=null)
            if(sources!=null)require(known.isEmpty()){"Exact name or alias already resolves in the current signed taxonomy"}
            JSONArray(known.map{row->JSONObject().put("name",row.getString("canonicalName"))
                .put("aliases",row.optJSONArray("aliases")?:JSONArray()).put("sourceDigest",row.getString("entryDigest"))
                .apply{row.optString("definition").takeIf{it.isNotBlank()}?.let{put("definition",it)}}})
        }
        val objective=JSONObject().put("profile","K07")
            .put("purpose","Propose a noncanonical typed taxonomy term from the authorized original evidence.")
            .put("scope","No canonical identities allocated; use the exact selected family and source intent.")
            .put("selectedFamily",family.wire())
        val evidence=JSONArray()
        if(sources==null){
            objective.put("ownerBrief",brief)
            evidence.put(JSONObject().put("sourceRoot",p.digest(brief))
                .put("observations",JSONArray().put(JSONObject().put("observedRole","ownerBrief").put("value",brief))))
        }else{
            objective.put("observedLocalLabel",brief).put("sourceIntent","Repeated exact owner corrections of a local legacy tag; semantics not independently accepted")
            for(source in sources)evidence.put(JSONObject().put("sourceRoot",source.getJSONObject("source").getString("sha256"))
                .put("observations",JSONArray().put(JSONObject().put("observedRole","exactOwnerCorrectedLocalLabel").put("value",brief))
                    .put(JSONObject().put("observedRole","sourceBoundOwnerCorrection").put("value",source))))
        }
        for(i in 0 until evidence.length())evidence.getJSONObject(i).getJSONArray("observations")
            .put(JSONObject().put("observedRole","family").put("value",JSONArray(family.names)))
            .put(JSONObject().put("observedRole","recognitionScope").put("value",family.scope))
            .put(JSONObject().put("observedRole","exactExistingTagEvidence").put("value",observed))
        val context=JSONObject().put("task",JSONObject().put("objective",objective).put("evidence",evidence))
        val producer=NexusApprovedCreateEdition.open(c,"E09",null,signal)
        val pinned=NexusIntegratedExecutables.retained(c,producer)
        val result=NexusVisualKnowledge.read(c,producer,signal){native->
            val manifest=JSONObject(native.request(JSONObject().put("method","nativeQuery").put("operation","manifestMetadata")
                .put("namespace",producer.namespace).put("revision",producer.revision).put("manifestChunk",pinned.manifest).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("namespace")==producer.namespace&&manifest.getString("revision")==producer.revision)
            require(manifest.getJSONObject("exports").has("creator/propose-taxonomy-view")){
                "The selected Creator edition has no learned Identification proposal operation yet."
            }
            val route=NexusTextSpecialistRouting.plan(native,producer)
            val input=JSONObject().put("captured_context",context).apply{route?.let{put("textSpecialistRoute",it)}}
            val output=JSONObject(native.request(JSONObject().put("method","nativeInvoke").put("operation","creator/propose-taxonomy-view")
                .put("inputs",input).toString()))
            require(output.getString("namespace")==producer.namespace&&output.getString("revision")==producer.revision)
            output.getJSONObject("result").also{NexusTextSpecialistRouting.creatorReceipt(route,it)}
        }
        require(result.getString("schema")=="asterion.creator-taxonomy-draft-view/1"&&result.getBoolean("proposalOnly")&&
            !result.getBoolean("canonicalWrite")&&!result.getBoolean("qualityAccepted")&&p.same(result.getJSONObject("selectedFamily"),family.wire())&&
            p.sha.matches(result.getString("actualDecoderDigest")))
        // Reopen the same pinned family; check actual signed exact alias
        // associations. A new suggested name stays a draft irrespective of
        // match or ambiguity; the existing owner editor decides admission.
        val suggestions=NexusKnowledgeQuestions.creatorTaxonomyStudy(c,family.pin,signal){native->
            val rows=result.getJSONArray("proposals")
            val lookups=mutableMapOf<String,List<JSONObject>>()
            fun lookup(name:String)=lookups.getOrPut(name){resolve(native,family,name,signal,sources!=null)}
            (0 until rows.length()).map{i->
                val row=rows.getJSONObject(i);require(!row.getBoolean("canonicalWrite")&&p.sha.matches(row.getString("typedProposalDigest")))
                val name=row.getString("name");val aliases=strings(row.optJSONArray("aliases"));val broader=strings(row.optJSONArray("broaderTerms"))
                val matches=JSONObject()
                for(label in (listOf(name)+aliases+broader).distinct()){
                    matches.put(label,JSONArray(lookup(label).map{JSONObject().put("id",it.getString("canonicalId"))
                        .put("name",it.getString("canonicalName")).put("entryDigest",it.getString("entryDigest")).put("lifecycle",it.getString("lifecycle"))}))
                }
                val existing=(listOf(name)+aliases).flatMap(::lookup).map{it.getString("canonicalName")}.distinct()
                val unresolved=broader.filter{lookup(it).singleOrNull()?.optString("lifecycle")!="active"}
                Suggestion(name,row.optString("definition").takeUnless{it=="null"}.orEmpty(),aliases,broader,
                    row.getBoolean("familyMatchesSelected"),row.getBoolean("scopeMatchesSelected"),existing,unresolved,row.getString("typedProposalDigest"),
                    row.getBoolean("aliasesReadable")&&row.getBoolean("broaderReadable"),matches)
            }
        }
        return Draft(family,suggestions,result.getBoolean("complete"),result.getJSONArray("unresolvedCandidates").length(),producer.revision,producer.sha,result.getString("actualDecoderDigest"))
    }
}
