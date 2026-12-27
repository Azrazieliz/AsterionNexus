package com.asterion.nexus

import kotlinx.serialization.json.*
import org.json.JSONObject

/** A retained source-corrected native proposal is not a complete model
 * teacher. Keep only actual decoder subtrees equal to the independently
 * probed final Knowledge's repaired paths. Native admission independently
 * reopens the exact source diagnosis and builds the actual token mask. */
internal object NexusCreatorScopedFeedback {
    const val PAIR="asterion.creator-scoped-construction-pair/1"
    const val LESSON="asterion.creator-scoped-construction-lesson/1"
    private const val SCOPE="asterion.creator-scoped-source-repair/1"
    private fun parts(path:String)=path.removePrefix("/").split('/').map{it.replace("~1","/").replace("~0","~")}
    private fun actual(root:JsonElement,path:String):JsonElement?{
        if(!path.startsWith('/'))return null
        var value=root
        for(k in parts(path))value=when(val v=value){
            is JsonObject->v[k]?:return null
            is JsonArray->v.getOrNull(k.toIntOrNull()?:return null)?:return null
            else->return null
        }
        return value
    }
    private fun sameScopedTree(tree:JsonObject,path:String,expected:JsonElement):Boolean=runCatching{
        val rows=tree.getValue("nodes").jsonArray
        var index=0
        for(k in parts(path)){
            val row=rows[index].jsonObject
            index=when(row.getValue("kind").jsonPrimitive.content){
                "object"->row.getValue("entries").jsonArray.single{it.jsonObject["key"]?.jsonPrimitive?.content==k}.jsonObject.getValue("value").jsonPrimitive.int
                "array"->row.getValue("items").jsonArray[k.toInt()].jsonPrimitive.int
                else->return false
            }
        }
        val pending=ArrayDeque<Pair<Int,JsonElement>>();val seen=mutableSetOf<Int>()
        pending.add(index to expected)
        while(pending.isNotEmpty()){
            val(i,value)=pending.removeLast()
            if(i !in rows.indices||!seen.add(i))return false
            val row=rows[i].jsonObject
            if(row["id"]?.jsonPrimitive?.intOrNull!=i)return false
            fun follow(child:JsonElement,actual:JsonElement):Boolean{
                val n=child.jsonPrimitive.intOrNull?:return false
                if(n<=i||n>=rows.size)return false
                pending.add(n to actual);return true
            }
            when(row.getValue("kind").jsonPrimitive.content){
                "object"->{
                    if(value !is JsonObject)return false
                    val entries=row.getValue("entries").jsonArray
                    if(entries.size!=value.size)return false
                    val keys=mutableSetOf<String>()
                    for(e in entries){val entry=e.jsonObject;val key=entry.getValue("key").jsonPrimitive.content
                        if(!keys.add(key)||!follow(entry.getValue("value"),value[key]?:return false))return false}
                }
                "array"->{
                    if(value !is JsonArray)return false
                    val items=row.getValue("items").jsonArray
                    if(items.size!=value.size)return false
                    items.forEachIndexed{j,e->if(!follow(e,value[j]))return false}
                }
                "null"->if(value!=JsonNull)return false
                "string","boolean","integer","number"->if(row["value"]!=value)return false
                else->return false
            }
        }
        true
    }.getOrDefault(false)

    private fun address(a:JsonObject,z:JsonObject):Boolean=
        listOf("path","sourceRoot","left","right","metric").all{a[it]==z[it]}&&
            a["observations"]?.jsonArray?.firstOrNull()?.jsonObject?.get("association")==
            z["observations"]?.jsonArray?.firstOrNull()?.jsonObject?.get("association")

    fun retain(proposal:JsonObject,proof:JsonObject):JsonObject?=
        retainLocal(proposal,proof)?:retainCrossSource(proposal,proof)

    private fun retainLocal(proposal:JsonObject,proof:JsonObject):JsonObject?=runCatching{
        val teaching=proof["sourceRepairTeaching"] as? JsonObject?:return null
        if(teaching["fullEquivalent"]?.jsonPrimitive?.booleanOrNull!=false)return null
        val tree=teaching["tree"] as? JsonObject?:return null
        val context=teaching["context"] as? JsonObject?:return null
        val receipt=(proof["sourceLocalRepair"] as? JsonObject)?.get("accepted")?.jsonArray?.lastOrNull()?.jsonObject?:return null
        val diagnosis=context["task"]?.jsonObject?.get("sourceGroundingDiagnostics")?.jsonObject?.get("observation")?.jsonObject?:return null
        if(diagnosis["state"]?.jsonPrimitive?.content!="contradicted"||
            diagnosis["exactSourceContradiction"]?.jsonPrimitive?.booleanOrNull!=true)return null
        val claim=proof["sourceGrounding"]?.jsonObject?.get("claims")?.jsonArray?.map{it.jsonObject}
            ?.singleOrNull{it["state"]?.jsonPrimitive?.content=="supported"&&address(it,diagnosis)}?:return null
        // Native will re-ground the actual raw model tree. Avoid offering
        // an obvious source-identity mismatch to the overnight optimizer.
        val claimPath=claim.getValue("path").jsonPrimitive.content
        if(!sameScopedTree(tree,claimPath,actual(proposal,claimPath)?:return null))return null
        val confirmed=linkedMapOf<String,JsonElement>()
        for(raw in receipt.getValue("patches").jsonArray){
            val patch=raw.jsonObject;val path=patch.getValue("path").jsonPrimitive.content
            if(patch["remove"]?.jsonPrimitive?.booleanOrNull!=false)continue
            val value=actual(proposal,path)?:continue
            if(sameScopedTree(tree,path,value))confirmed[path]=value
        }
        if(confirmed.isEmpty())return null
        buildJsonObject{
            put("schema",PAIR);put("tree",tree);put("context",context)
            put("scope",buildJsonObject{put("schema",SCOPE);put("repair",receipt);put("sourceClaim",claim);put("confirmed",JsonObject(confirmed))})
        }
    }.getOrNull()

    private fun retainCrossSource(proposal:JsonObject,proof:JsonObject):JsonObject?=runCatching{
        val teaching=proof["compactCrossSourceTeaching"] as? JsonObject?:return null
        val reopen=teaching["reopen"] as? JsonObject?:return null
        if(reopen["schema"]?.jsonPrimitive?.content!="asterion.creator-scoped-cross-source-reopening/1"||
            reopen["coherentSourceContentPreserved"]?.jsonPrimitive?.booleanOrNull!=true)return null
        val composition=proof["composition"] as? JsonObject?:return null
        if(composition["state"]?.jsonPrimitive?.content!="compact-cross-source-learned-recovery"||
            composition["resolvedDisputedPaths"]!=reopen["exactDisputedPaths"]||
            composition["actualLearnedContextDigest"]!=reopen["compactContextDigest"])return null
        val tree=teaching["tree"] as? JsonObject?:return null
        val context=teaching["context"] as? JsonObject?:return null
        val claims=proof["sourceGrounding"]?.jsonObject?.get("claims")?.jsonArray?:return null
        val requested=reopen.getValue("sourceClaims").jsonArray
        if(requested.isEmpty()||requested.any{item->
                val claim=item.jsonObject.getValue("finalClaim").jsonObject
                claims.none{it==claim}||claim["state"]?.jsonPrimitive?.content!="supported"
            })return null
        val confirmed=reopen.getValue("confirmed").jsonObject
        val finalPaths=reopen.getValue("finalPaths").jsonObject
        if(confirmed.isEmpty()||confirmed.keys!=finalPaths.keys||confirmed.any{(rawPath,value)->
            val finalPath=finalPaths.getValue(rawPath).jsonPrimitive.content
            actual(proposal,finalPath)!=value||!sameScopedTree(tree,rawPath,value)
        })return null
        buildJsonObject{
            put("schema",PAIR);put("tree",tree);put("context",context)
            put("scope",buildJsonObject{put("schema","asterion.creator-scoped-cross-source-repair/1");put("reopen",reopen)})
        }
    }.getOrNull()

    fun tested(raw:String,proposal:JsonObject,pin:NexusPrivateReviewSource.Binding,test:JSONObject,checkedDomain:Boolean):String?=runCatching{
        if(!checkedDomain||!NexusCreatorDomainTrials.matchesTestedSource(pin.profile,JSONObject(proposal.toString()),test))return null
        val pair=Json.parseToJsonElement(raw).jsonObject
        if(pair["schema"]?.jsonPrimitive?.content!=PAIR)return null
        val tree=pair.getValue("tree").jsonObject;val scope=pair.getValue("scope").jsonObject
        if(tree.getValue("derivative").jsonPrimitive.content!=pin.profile)return null
        val reopen=scope["reopen"] as? JsonObject
        val confirmed=(reopen?:scope).getValue("confirmed").jsonObject
        val finalPaths=reopen?.get("finalPaths") as? JsonObject
        if(confirmed.isEmpty()||confirmed.any{(path,value)->
                val finalPath=finalPaths?.get(path)?.jsonPrimitive?.content?:path
                actual(proposal,finalPath)!=value||!sameScopedTree(tree,path,value)
            })return null
        val independent=buildJsonObject{
            put("fileSha256",pin.sha);put("workSha256",NexusCorpusProtocol.digest(pin.namespace))
            put("observationSha256",NexusCorpusProtocol.digest(test));put("operationalTestPassed",true)
        }
        JsonObject(pair+("scope" to JsonObject(scope+("independentTest" to independent)))).toString()
    }.getOrNull()
}
