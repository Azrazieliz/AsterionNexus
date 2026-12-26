package com.asterion.nexus

import kotlinx.serialization.json.*
import org.json.JSONObject

/** The signed retained Knowledge may include deterministic structural recovery
 * or authored enactment. An independently successful final operation cannot
 * qualify a different, earlier learned target. Match the exact flat decoder
 * tree to the pre-lowering final proposal without materializing another tree.
 * This only attributes curriculum evidence; it never changes the Knowledge. */
internal object NexusCreatorTeachingAttribution {
    const val SCHEMA="nexus.creator-teaching-attribution/1"
    private val roots=setOf("assertions","content","data","derivative","discovery","exports","mechanisms","objects","operations","relations","uncertainty")
    private data class Visit(val index:Int,val actual:JsonElement)
    fun sameTree(tree:JsonObject,proposal:JsonObject):Boolean=runCatching{
        if(tree["root"]?.jsonPrimitive?.intOrNull!=0||tree["derivative"]!=proposal["derivative"]||!proposal.keys.containsAll(roots))return false
        val rows=tree["nodes"]?.jsonArray?:return false
        if(rows.isEmpty())return false
        val seen=BooleanArray(rows.size)
        val pending=ArrayDeque<Visit>();pending.add(Visit(0,proposal))
        while(pending.isNotEmpty()){
            val (i,value)=pending.removeLast()
            if(i !in rows.indices||seen[i])return false
            seen[i]=true
            val row=rows[i].jsonObject
            if(row["id"]?.jsonPrimitive?.intOrNull!=i)return false
            fun follow(id:JsonElement?,child:JsonElement):Boolean{
                val next=id?.jsonPrimitive?.intOrNull?:return false
                if(next<=i||next>=rows.size)return false
                pending.add(Visit(next,child));return true
            }
            when(row["kind"]?.jsonPrimitive?.content){
                "object"->{
                    if(value !is JsonObject)return false
                    val entries=row["entries"]?.jsonArray?:return false
                    if(entries.size!=value.size)return false
                    val keys=mutableSetOf<String>()
                    for(raw in entries){
                        val item=raw.jsonObject;val key=item["key"]?.jsonPrimitive?.takeIf{it.isString}?.content?:return false
                        if(!keys.add(key)||!follow(item["value"],value[key]?:return false))return false
                    }
                }
                "array"->{
                    if(value !is JsonArray)return false
                    val items=row["items"]?.jsonArray?:return false
                    if(items.size!=value.size)return false
                    items.forEachIndexed{j,id->if(!follow(id,value[j]))return false}
                }
                "null"->if(value!=JsonNull)return false
                "string","boolean","integer","number"->{
                    val scalar=row["value"] as? JsonPrimitive?:return false
                    if(value !is JsonPrimitive||scalar!=value)return false
                    val kind=row.getValue("kind").jsonPrimitive.content
                    val valid=when(kind){
                        "string"->scalar.isString
                        "boolean"->!scalar.isString&&scalar.booleanOrNull!=null
                        "integer"->!scalar.isString&&scalar.content.matches(Regex("-?[0-9]+"))
                        else->!scalar.isString&&scalar.doubleOrNull?.isFinite()==true
                    }
                    if(!valid)return false
                }
                else->return false
            }
        }
        seen.all{it}
    }.getOrDefault(false)

    /** Actual construction receipt distinguishes a composed native union from
     * an individual learned decode, including a real corrective re-decode.
     * Author-enacted output remains useful but does not confer learned credit
     * when the actual decoder target differs. An exact composed/legacy target
     * may remain an independently operated structural lesson, without claiming
     * it demonstrates single-decoder competence. */
    fun assess(proposal:JsonObject,pair:JsonObject,construction:JsonObject?):JSONObject{
        val tree=pair["tree"] as? JsonObject
        val exact=tree!=null&&sameTree(tree,proposal)
        val composition=construction?.get("composition") as? JsonObject
        val state=(composition?.get("state") as? JsonPrimitive)?.contentOrNull
        val fragments=(composition?.get("fragments") as? JsonPrimitive)?.intOrNull
        val composed=fragments!=null&&fragments>1||state=="exactly-composed"
        val unresolved=(construction?.get("sourceGrounding") as? JsonObject)?.let{grounding->
            (grounding["contradicted"] as? JsonPrimitive)?.intOrNull?.let{it>0}==true
        }==true
        val observed=construction!=null
        val eligible=exact&&!unresolved
        val reason=when{
            !exact->"different-pre-lowering-target"
            unresolved->"explicit-source-contradiction"
            !observed->"exact-structural-lesson-legacy-lineage-unresolved"
            composed->"exact-structural-lesson-composed-decoder-fragments"
            else->"exact-single-decoder-target"
        }
        return JSONObject().put("schema",SCHEMA).put("state",reason).put("exactFinalProposal",exact)
            .put("singleDecoderAttributable",observed&&!composed).put("sourceContradictionObserved",unresolved)
            .put("eligibleForIndependentOperationTest",eligible).put("productionQualityAccepted",false)
    }
}
