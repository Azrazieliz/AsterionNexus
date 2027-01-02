package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject

/** Source-paired native E09 learning from the actual signed K07 tag
 * semantics. There is no canonical allocation, identity association,
 * writer key, or automatic admission in this path. */
internal object NexusCreatorTaxonomyLessons {
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.creator-k07-read-only-pair/1"

    internal fun tree(profile:String,proposal:JSONObject):JSONObject{
        require(profile.matches(Regex("K0[1-7]"))&&proposal.getString("derivative")==profile)
        val nodes=mutableListOf<JSONObject>()
        fun encode(value:Any?):Int{
            val id=nodes.size;val row=JSONObject().put("id",id);nodes.add(row)
            when(value){
                null,JSONObject.NULL->row.put("kind","null")
                is JSONObject->row.put("kind","object").put("entries",JSONArray(value.keys().asSequence().sorted().map{
                    JSONObject().put("key",it).put("value",encode(value.get(it)))
                }.toList()))
                is JSONArray->row.put("kind","array").put("items",JSONArray((0 until value.length()).map{encode(value.get(it))}))
                is String->row.put("kind","string").put("value",value)
                is Boolean->row.put("kind","boolean").put("value",value)
                is Int,is Long->row.put("kind","integer").put("value",value)
                is java.math.BigInteger->{
                    // serde's exact native integer wire is signed i64 or
                    // unsigned u64. Never silently round a wider integer.
                    require(value.bitLength()<=if(value.signum()<0)63 else 64)
                    row.put("kind","integer").put("value",value)
                }
                is Number->row.put("kind","number").put("value",value)
                else->error("Unknown exact taxonomy semantic scalar")
            }
            return id
        }
        val root=encode(proposal)
        return JSONObject().put("derivative",profile).put("root",root).put("nodes",JSONArray(nodes))
    }

    /** The native complete constructor validates this exact context roster.
     * Read-only source projections declare only observed evidence, not
     * fictitious fitted resources, executable kernels or writing authority. */
    internal fun sourceOnlyContext(profile:String,identity:String,purpose:String,scope:String,source:String,observations:JSONArray,
        outputFieldTypes:Map<String,String> = emptyMap()):JSONObject{
        require(profile.matches(Regex("K0[1-7]"))&&identity.isNotBlank()&&p.sha.matches(source)&&observations.length()>0)
        val constraints=JSONObject().put("scope",scope).put("ownerWrite",false).put("canonicalWrite",false)
        // Types are declared by an independent caller contract, never
        // extracted from a held target tree or source observation values.
        if(outputFieldTypes.isNotEmpty()){
            require(outputFieldTypes.all{(field,type)->field.isNotBlank()&&type in setOf("object","array","string","integer","number","boolean","null")})
            constraints.put("structuredOutputTypes",JSONObject().put("schema","asterion.creator-structured-output-types/1")
                .put("profile",profile).put("fields",JSONObject(outputFieldTypes)))
        }
        val objective=JSONObject().put("identity",identity).put("goals",JSONObject().put("profile",profile).put("purpose",purpose))
            .put("constraints",constraints)
        val evidence=JSONObject().put("root",source).put("sha256",source).put("sourceKind","authorized-read-only-structured-source")
            .put("sourceRoot",source).put("observations",observations)
        return JSONObject().apply{
            for(key in listOf("availableAssets","availableResources","fittedKnowledge","fittedResources","retainedVocalKnowledge","semanticReferences"))put(key,JSONObject())
            put("nativeKernels",JSONArray()).put("observedMechanisms",JSONArray())
            put("task",JSONObject().put("objective",objective).put("evidence",JSONArray().put(evidence)))
        }
    }

    /** Vary which independent reserved family is observed across courses.
     * Course IDs decide ordering without reading outcomes or target values. */
    internal fun independentOrder(keys:List<String>,selectionKey:String):List<String>{
        require(selectionKey.isNotBlank()&&keys.distinct()==keys&&keys.none(String::isBlank))
        return keys.sortedWith(compareBy<String>{p.digest("creator-independent-family-order/1:$selectionKey:$it")}.thenBy{it})
    }

    internal fun pair(pin:NexusPrivateReviewSource.Binding,family:JSONObject,entry:JSONObject,parents:List<JSONObject>):JSONObject?{
        val code=family.getString("canonicalNamespace")
        val def=family.getJSONObject("definition")
        if(family.optString("state")!="active"||def.optString("kind")!="tag"||
            entry.optString("canonicalNamespace")!=code||entry.optString("lifecycle","active")!="active"||
            !p.sha.matches(entry.optString("entryDigest")))return null
        val label=entry.optString("canonicalName").takeIf{it.isNotBlank()}?:return null
        val rawAliases=entry.optJSONArray("aliases")?:JSONArray()
        val aliases=JSONArray()
        for(i in 0 until rawAliases.length()){
            val alias=rawAliases.opt(i)
            when(alias){
                is String->aliases.put(alias)
                is JSONObject->{
                    val text=alias.optString("text").takeIf{it.isNotBlank()}?:return null
                    aliases.put(JSONObject().put("text",text).apply{alias.optString("locale").takeIf{it.isNotBlank()}?.let{put("locale",it)}})
                }
                else->return null
            }
        }
        // Preserve only the signed semantic fields. Do not teach canonical
        // identity allocation, character references, recognition confidence,
        // provenance/private notes, or claims about absent relations.
        val scope=def.optJSONObject("authorityContract")?.optJSONObject("recognitionFamily")?.optString("scope")
            ?.takeIf{it in setOf("subject","image")}
            ?:entry.optString("taxonomyScope").takeIf{it in setOf("subject","image")}?:return null
        val definition=entry.optJSONObject("attributes")?.optString("definition")?.takeIf{it.isNotBlank()}
            ?:entry.optString("definition").takeIf{it.isNotBlank()}
        val relations=JSONArray()
        val parentProof=JSONArray()
        for(parent in parents){
            if(parent.optString("canonicalNamespace")!=code||parent.optString("lifecycle","active")!="active"||
                !p.sha.matches(parent.optString("entryDigest"))||parent.optString("canonicalName").isBlank())return null
            relations.put(JSONObject().put("relation","broader").put("term",parent.getString("canonicalName")))
            parentProof.put(JSONObject().put("entryDigest",parent.getString("entryDigest")))
        }
        val semantic=JSONObject().put("family",def.optJSONArray("names")?:JSONArray().put(code))
            .put("recognitionScope",scope).put("name",label).put("aliases",aliases).put("broader",relations)
            .apply{definition?.let{put("definition",it)}}
        // Stable semantic sample identity across append-only K07 revisions.
        // Exact current source pin is independently retained in the receipt.
        val work=p.digest(JSONObject().put("namespace",pin.namespace).put("family",code).put("entry",entry.getString("canonicalId")))
        val source=p.digest(JSONObject().put("work",work).put("semantic",semantic))
        val receipt=JSONObject().put("schema",SCHEMA).put("namespace",pin.namespace).put("revision",pin.revision)
            .put("fileSha256",pin.sha).put("entryDigest",entry.getString("entryDigest")).put("parentDigests",parentProof)
            .put("family",code).put("sourceSemanticSha256",source).put("ownerWrite",false).put("canonicalIdentityAllocated",false)
        val context=sourceOnlyContext("K07",label,"Propose a noncanonical typed taxonomy term from the authorized original evidence.",
            "No canonical identities allocated; describe the observed semantic fields.",source,JSONArray(
                semantic.keys().asSequence().sorted().map{key->JSONObject().put("observedRole",key).put("value",semantic.get(key))}.toList()))
        val proposal=JSONObject().put("derivative","K07").put("data",JSONObject().put("taxonomy",JSONObject()
            .put("proposedTerm",semantic).put("canonicalWrite",false).put("canonicalIdentityAllocated",false)))
        for(key in listOf("assertions","mechanisms","objects","relations","uncertainty"))proposal.put(key,JSONArray())
        for(key in listOf("content","discovery","exports","operations"))proposal.put(key,JSONObject())
        val raw=NexusSymbolicRequest.value(JSONObject().put("schema","asterion.creator-construction-pair/1").put("context",context)
            .put("tree",tree("K07",proposal))).toString(Charsets.UTF_8)
        return NexusCreatorFullPair.wrap(raw,source,work,p.digest(receipt)).put("taxonomyStudyReceipt",receipt)
    }

    private fun call(native:NativePackage,pin:NexusPrivateReviewSource.Binding,mode:String,s:CancellationSignal,
                     configure:(JSONObject)->Unit={}):JSONObject{
        s.throwIfCanceled()
        val q=JSONObject().put("method","nativeQuery").put("operation","canonicalCatalog")
            .put("namespace",pin.namespace).put("revision",pin.revision).put("mode",mode)
        configure(q)
        val r=JSONObject(native.request(q.toString()))
        require(r.getString("namespace")==pin.namespace&&r.getString("revision")==pin.revision&&
            r.getString("canonicalAuthority")=="pinned-signed-K07"&&!r.getBoolean("canonicalWrite")&&!r.getBoolean("ownerWrite")&&
            r.getString("scope")=="read-only-creator-semantic-teaching")
        return r
    }

    private fun choose(c:Context,pin:NexusPrivateReviewSource.Binding,s:CancellationSignal,held:Boolean,
                       excludedSources:Set<String>,excludedWorks:Set<String>,excluded:(String)->Boolean,
                       fits:((JSONObject)->Boolean)?,holdoutSelection:String?=null):JSONObject?=NexusKnowledgeQuestions.creatorTaxonomyStudy(c,pin,s){native->
        val defs=call(native,pin,"creator-study-families",s).getJSONArray("entries")
        val families=(0 until defs.length()).map(defs::getJSONObject).filter{row->
            row.optString("state")=="active"&&row.optJSONObject("definition")?.optString("kind")=="tag"&&row.optLong("count")>0
        }.sortedBy{it.getString("canonicalNamespace")}
        // Holdout families are fixed independently before any selection or
        // optimization. No term or broader source may be in both arms.
        if(families.size<2)return@creatorTaxonomyStudy null
        // Deterministic disjoint family assignment of the exact stable
        // canonical codes; the independently reserved family remains fixed
        // if more entries later arrive in the current catalog.
        fun reserved(family:JSONObject)=p.digest("creator-taxonomy-reserved/1:"+family.getString("canonicalNamespace")).first() in "0123"
        if(families.none(::reserved)||families.all(::reserved))return@creatorTaxonomyStudy null
        val selectedFamilies=families.filter{reserved(it)==held}
        val ordered=if(held&&holdoutSelection!=null){
            val byCode=selectedFamilies.associateBy{it.getString("canonicalNamespace")}
            independentOrder(byCode.keys.toList(),holdoutSelection).map(byCode::getValue)
        }else selectedFamilies
        for(family in ordered){
            val code=family.getString("canonicalNamespace")
            var cursor:JSONObject?=null
            do{
                val page=call(native,pin,"creator-study-page",s){q->q.put("canonicalNamespace",code).put("limit",32)
                    .apply{cursor?.let{put("cursor",it)}}}
                val rows=page.getJSONArray("entries")
                for(i in 0 until rows.length()){
                    s.throwIfCanceled();val entry=rows.getJSONObject(i)
                    if(entry.optString("lifecycle","active")!="active")continue
                    val id=entry.getString("canonicalId")
                    val work=p.digest(JSONObject().put("namespace",pin.namespace).put("family",code).put("entry",id))
                    if(work in excludedWorks)continue
                    val parentRows=entry.optJSONArray("recognitionBroader")?:entry.optJSONObject("attributes")?.optJSONArray("recognitionBroader")?:JSONArray()
                    val parents=mutableListOf<JSONObject>();var unresolved=false
                    for(j in 0 until parentRows.length()){
                        val parent=parentRows.optJSONObject(j)?.optString("term")?.takeIf{it.isNotBlank()}
                        if(parent==null){unresolved=true;break}
                        val response=call(native,pin,"creator-study-term",s){q->q.put("canonicalNamespace",code).put("canonicalId",parent)}
                        val terms=response.getJSONArray("entries")
                        val exact=terms.optJSONObject(0)
                        if(terms.length()!=1||exact==null||exact.optString("canonicalId")!=parent||exact.optString("lifecycle","active")!="active"){
                            unresolved=true;break
                        }
                        parents+=exact
                    }
                    if(unresolved)continue
                    val pair=pair(pin,family,entry,parents)?:continue
                    val source=pair.getString("sourceSha256")
                    if(source in excludedSources||excluded(source))continue
                    if(fits==null||fits(pair))return@creatorTaxonomyStudy pair
                }
                cursor=page.optJSONObject("next")
            }while(cursor!=null)
        }
        null
    }

    /** Resolve a changed signed term directly, not by enumerating the index.
     * Reserved comparison families must never become optimizer input. */
    fun exact(c:Context,pin:NexusPrivateReviewSource.Binding,family:String,id:String,s:CancellationSignal):JSONObject?=
        NexusKnowledgeQuestions.creatorTaxonomyStudy(c,pin,s){native->
            fun reserved(code:String)=p.digest("creator-taxonomy-reserved/1:"+code).first() in "0123"
            if(reserved(family))return@creatorTaxonomyStudy null
            val all=call(native,pin,"creator-study-families",s).getJSONArray("entries")
            val defs=(0 until all.length()).map(all::getJSONObject).filter{
                it.optString("state")=="active"&&it.optJSONObject("definition")?.optString("kind")=="tag"&&it.optLong("count")>0
            }
            if(defs.none{reserved(it.getString("canonicalNamespace"))})return@creatorTaxonomyStudy null
            val selected=defs.singleOrNull{it.getString("canonicalNamespace")==family}?:return@creatorTaxonomyStudy null
            fun term(key:String):JSONObject?{
                val rows=call(native,pin,"creator-study-term",s){q->q.put("canonicalNamespace",family).put("canonicalId",key)}
                    .getJSONArray("entries")
                return rows.optJSONObject(0)?.takeIf{rows.length()==1&&it.optString("canonicalId")==key&&it.optString("lifecycle","active")=="active"}
            }
            val entry=term(id)?:return@creatorTaxonomyStudy null
            val parents=mutableListOf<JSONObject>()
            val edges=entry.optJSONArray("recognitionBroader")?:entry.optJSONObject("attributes")?.optJSONArray("recognitionBroader")?:JSONArray()
            for(i in 0 until edges.length()){
                val key=edges.optJSONObject(i)?.optString("term")?.takeIf{it.isNotBlank()}?:return@creatorTaxonomyStudy null
                parents+=term(key)?:return@creatorTaxonomyStudy null
            }
            pair(pin,selected,entry,parents)
        }

    fun select(c:Context,s:CancellationSignal,learned:Set<String>,excluded:(String)->Boolean,
               fits:((JSONObject)->Boolean)?):JSONObject?{
        val row=NexusKnowledgeQuestions.preferredCatalog(NexusK07Transfer.catalogs(c,s))?:return null
        val pin=NexusFirstFiles.binding(row)
        // The actual independent reserved family must be accessible before
        // the optionally selected K07 lesson may enter ordinary training.
        if(choose(c,pin,s,true,emptySet(),emptySet(),{false},null)==null)return null
        return choose(c,pin,s,false,learned,emptySet(),excluded,fits)
    }

    fun heldout(c:Context,s:CancellationSignal,training:JSONObject,excludedSources:Set<String> = emptySet(),
                excludedWorks:Set<String> = emptySet(),selectionKey:String=training.getString("sourceSha256")):JSONObject?{
        val proof=training.getJSONObject("taxonomyStudyReceipt")
        require(proof.getString("schema")==SCHEMA&&p.digest(proof)==training.getString("receiptSha256"))
        val row=NexusK07Transfer.resolve(c,proof.getString("namespace"),proof.getString("fileSha256"))
        val pin=NexusFirstFiles.binding(row)
        require(pin.revision==proof.getString("revision"))
        return choose(c,pin,s,true,excludedSources+training.getString("sourceSha256"),
            excludedWorks+training.getString("workSha256"),{false},null,selectionKey)
    }
}
