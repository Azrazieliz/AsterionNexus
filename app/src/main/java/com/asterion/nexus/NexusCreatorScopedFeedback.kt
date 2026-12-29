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

    const val SOURCE_COURSE="asterion.creator-masked-original-relation-course/1"
    const val SOURCE_COMPLETION="asterion.creator-masked-cross-original-completion-course/1"
    fun sourceScope(schema:String?)=schema==SOURCE_COURSE||schema==SOURCE_COMPLETION

    // Candidate selection uses only exact current retained source
    // observations. Native independently recomputes all incidence and
    // original byte anchors before any selected field contributes loss.
    private fun sourceBridgePresent(tree:JsonObject,context:JsonObject):Boolean{
        if(tree["derivative"]?.jsonPrimitive?.contentOrNull=="K05")return false
        val evidence=context["task"]?.jsonObject?.get("evidence")?.jsonArray?:return false
        val rows=evidence.mapNotNull{it as? JsonObject}
        val sources=rows.groupBy{it["root"]?.jsonPrimitive?.contentOrNull}
            .mapNotNull{(root,values)->if(root!=null&&values.size==1&&NexusCorpusProtocol.sha.matches(root)&&
                values[0]["sha256"]?.jsonPrimitive?.contentOrNull==root&&values[0]["rightsReceipt"]?.jsonPrimitive?.contentOrNull?.isNotEmpty()==true)
                root to values[0] else null}.toMap()
        val family=mutableMapOf<String,String>();val parent=mutableMapOf<String,String>()
        fun ancestor(start:String):String{
            var at=start
            val visited=mutableListOf<String>()
            while(parent[at]!=null&&parent[at]!=at){visited.add(at);at=checkNotNull(parent[at])}
            for(member in visited)parent[member]=at
            return at
        }
        for(row in rows){
            val root=row["root"]?.jsonPrimitive?.contentOrNull?:continue
            val groups=row["groups"]?.jsonArray?.map{it.jsonPrimitive.contentOrNull?.takeIf(String::isNotEmpty)?:return false}
                ?.toMutableSet()?.takeIf{it.isNotEmpty()}?:continue
            for(key in listOf("source_group","work_group","sourceWork")){
                row["provenance"]?.jsonObject?.get(key)?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotEmpty)?.let(groups::add)
            }
            val first=groups.minOrNull()?:continue
            family.put(root,first)?.let(groups::add)
            for(group in groups){val a=ancestor(first);val z=ancestor(group);if(a!=z)parent[maxOf(a,z)]=minOf(a,z)}
        }
        val nodes=tree["nodes"]?.jsonArray?:return false
        fun children(row:JsonObject)=row["entries"]?.jsonArray.orEmpty().associate{entry->
            val child=entry.jsonObject;child.getValue("key").jsonPrimitive.content to child.getValue("value").jsonPrimitive.int
        }
        fun leaf(i:Int?)=i?.let{nodes.getOrNull(it)?.jsonObject?.get("value")?.jsonPrimitive?.contentOrNull}
        val rawBytes=mutableMapOf<String,ByteArray?>()
        fun record(root:String,field:String,index:Int?,literal:String?):Pair<Int,String>?{
            val row=sources[root]?:return null;val native=row["native"]?.jsonObject?:return null
            val report=native["learnedInterpretation"]?.jsonObject?:return null
            if(report["schema"]?.jsonPrimitive?.contentOrNull!="nexus.creator-acquired-observation/1"||
                report["sourceSha256"]?.jsonPrimitive?.contentOrNull!=root||
                report["modality"]?.jsonPrimitive?.contentOrNull!="text"||
                report["independentlyAccepted"]?.jsonPrimitive?.booleanOrNull!=false)return null
            val bytes=rawBytes.getOrPut(root){
                val text=native["observations"]?.jsonArray.orEmpty().mapNotNull{
                    it.jsonObject["selection"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                }.singleOrNull()
                text?.let(NexusCorpusProtocol::utf8)?.takeIf{it.size.toLong()==row["bytes"]?.jsonPrimitive?.longOrNull&&NexusCreatorIntake.hash(it)==root}
            }?:return null
            val records=native["semanticRelations"]?.jsonObject?.get("textual")?.jsonObject?.get("jointSourceIncidence")?.jsonArray?:return null
            var found:Pair<Int,String>?=null
            for((i,element) in records.withIndex()){
                if(index!=null&&i!=index)continue
                val value=element.jsonObject["jointFields"]?.jsonObject?.get(field)?.jsonPrimitive?.contentOrNull?.takeIf{
                    it.isNotEmpty()&&(literal==null||literal==it)
                }?:continue
                val spans=element.jsonObject["exactRoleSpans"]?.jsonObject?.get(field)?.jsonArray?.takeIf{it.isNotEmpty()}?:continue
                val literalBytes=NexusCorpusProtocol.utf8(value)
                if(spans.any{
                    val pair=it.jsonArray
                    val a=pair.getOrNull(0)?.jsonPrimitive?.intOrNull?:return@any true
                    val z=pair.getOrNull(1)?.jsonPrimitive?.intOrNull?:return@any true
                    a<0||a>=z||z>bytes.size||z-a!=literalBytes.size||literalBytes.indices.any{j->literalBytes[j]!=bytes[a+j]}
                })continue
                if(found!=null)return null
                found=i to value
            }
            return found
        }
        val rootFields=children(nodes.first().jsonObject)
        val pending=ArrayDeque<Int>()
        listOf("data","relations").mapNotNull(rootFields::get).forEach(pending::add)
        val visited=mutableSetOf<Int>()
        while(pending.isNotEmpty()){
            val index=pending.removeLast()
            if(!visited.add(index))return false
            val node=nodes.getOrNull(index) as? JsonObject?:continue
            if(node["kind"]?.jsonPrimitive?.content=="array"){node["items"]?.jsonArray.orEmpty().forEach{pending.add(it.jsonPrimitive.int)};continue}
            if(node["kind"]?.jsonPrimitive?.content!="object")continue
            val row=children(node);row.values.forEach(pending::add)
            if(leaf(row["basis"])!="same-exact-literal-in-separate-acquired-joint-records")continue
            val left=row["leftRecord"]?.let{nodes.getOrNull(it)?.jsonObject}?.let(::children)?:continue
            val right=row["rightRecord"]?.let{nodes.getOrNull(it)?.jsonObject}?.let(::children)?:continue
            val ar=leaf(left["sourceRoot"])?:continue;val zr=leaf(right["sourceRoot"])?:continue
            val af=family[ar]?:continue;val zf=family[zr]?:continue
            if(ar==zr||ancestor(af)==ancestor(zf))continue
            val al=leaf(left["anchorField"])?:continue;val zl=leaf(right["anchorField"])?:continue
            fun kind(i:Int?)=i?.let{nodes.getOrNull(it)?.jsonObject?.get("kind")?.jsonPrimitive?.contentOrNull}
            val ai=leaf(left["recordIndex"])?.toIntOrNull()?.takeIf{it>=0&&kind(left["recordIndex"])=="integer"}
            val zi=leaf(right["recordIndex"])?.toIntOrNull()?.takeIf{it>=0&&kind(right["recordIndex"])=="integer"}
            if(kind(left["recordIndex"]) !in setOf(null,"null")&&ai==null||
                kind(right["recordIndex"]) !in setOf(null,"null")&&zi==null||
                kind(row["literal"]) !in setOf(null,"null","string"))continue
            val given=leaf(row["literal"])?.takeIf(String::isNotEmpty)
            val a=ai?.let{record(ar,al,it,null)};val z=zi?.let{record(zr,zl,it,null)}
            if(ai!=null&&a==null||zi!=null&&z==null)continue
            val literal=when{
                a!=null&&z!=null&&a.second==z.second->a.second
                a!=null&&z==null&&(given==null||given==a.second)->a.second
                a==null&&z!=null&&(given==null||given==z.second)->z.second
                a==null&&z==null&&given!=null->given
                else->continue
            }
            if(ai!=null&&zi!=null&&given==literal)continue
            val actualA=a?:record(ar,al,null,literal)?:continue
            val actualZ=z?:record(zr,zl,null,literal)?:continue
            if(actualA.second==actualZ.second)return true
        }
        return false
    }

    /** The native lesson recomputes a target from the exact observation.
     * The raw construction remains provisional, not whole-file acceptance. */
    fun sourceCourse(proof:JsonObject):JsonObject?=runCatching{
        val pair=proof["trainingPair"] as? JsonObject?:return null
        if(pair["schema"]?.jsonPrimitive?.content!="asterion.creator-construction-pair/1")return null
        val context=pair["context"] as? JsonObject?:return null
        val tree=pair["tree"] as? JsonObject?:return null
        val selected=when{
            sourceBridgePresent(tree,context)->SOURCE_COMPLETION
            sourceRelationPresent(tree,context)->SOURCE_COURSE
            else->return null
        }
        buildJsonObject{
            put("schema",PAIR);put("tree",tree);put("context",context)
            put("scope",buildJsonObject{put("schema",selected)})
        }
    }.getOrNull()

    // Cheap host eligibility check only. Native reopens the exact original
    // and computes the relation and masked token targets independently.
    private fun sourceRelationPresent(tree:JsonObject,context:JsonObject):Boolean{
        val evidence=context["task"]?.jsonObject?.get("evidence")?.jsonArray?:return false
        val sources=evidence.mapNotNull{it as? JsonObject}.groupBy{it["root"]?.jsonPrimitive?.contentOrNull}
            .mapNotNull{(root,rows)->if(root!=null&&rows.size==1&&NexusCorpusProtocol.sha.matches(root)&&
                rows[0]["sha256"]?.jsonPrimitive?.contentOrNull==root&&rows[0]["rightsReceipt"]?.jsonPrimitive?.contentOrNull?.isNotEmpty()==true)
                root to rows[0] else null}.toMap()
        val nodes=tree["nodes"]?.jsonArray?:return false
        fun children(row:JsonObject)=row["entries"]?.jsonArray.orEmpty().associate{entry->
            val child=entry.jsonObject;child.getValue("key").jsonPrimitive.content to child.getValue("value").jsonPrimitive.int
        }
        fun leaf(i:Int?)=i?.let{nodes.getOrNull(it)?.jsonObject?.get("value")?.jsonPrimitive?.contentOrNull}
        val originals=mutableMapOf<String,ByteArray?>()
        val rootFields=children(nodes.first().jsonObject)
        val pending=ArrayDeque<Int>()
        listOf("data","relations").mapNotNull(rootFields::get).forEach(pending::add)
        val visited=mutableSetOf<Int>()
        while(pending.isNotEmpty()){
            val index=pending.removeLast()
            if(!visited.add(index))return false
            val node=nodes.getOrNull(index) as? JsonObject?:continue
            if(node["kind"]?.jsonPrimitive?.content=="array"){
                node["items"]?.jsonArray.orEmpty().forEach{pending.add(it.jsonPrimitive.int)}
                continue
            }
            if(node["kind"]?.jsonPrimitive?.content!="object")continue
            val row=children(node)
            row.values.forEach(pending::add)
            val basis=leaf(row["basis"])?:continue
            val root=leaf(row["sourceRoot"])?:continue
            val source=sources[root]?:continue
            val predicates=listOf("predicate","relationship","relation").filter(row::containsKey)
            if(predicates.size!=1)continue
            val predicate=leaf(row[predicates.single()])?:continue
            val roles=row["roles"]?.let{nodes.getOrNull(it)?.jsonObject?.get("items")?.jsonArray}
            val leftCount=listOf("subject","from","source").count(row::containsKey)
            val rightCount=listOf("object","to","target").count(row::containsKey)
            if(row.containsKey("roles")){
                if(roles?.size!=2||leftCount!=0||rightCount!=0)continue
            }else if(leftCount!=1||rightCount!=1)continue
            val left=if(roles?.size==2)leaf(roles[0].jsonPrimitive.int)else leaf(row["subject"]?:row["from"]?:row["source"])
            val right=if(roles?.size==2)leaf(roles[1].jsonPrimitive.int)else leaf(row["object"]?:row["to"]?:row["target"])
            if(left==null||right==null||left==right)continue
            val native=source["native"] as? JsonObject?:continue
            val report=native["learnedInterpretation"] as? JsonObject?:continue
            if(report["schema"]?.jsonPrimitive?.contentOrNull!="nexus.creator-acquired-observation/1"||
                report["sourceSha256"]?.jsonPrimitive?.contentOrNull!=root||
                report["independentlyAccepted"]?.jsonPrimitive?.booleanOrNull!=false)continue
            val windows=report["windows"]?.jsonArray?:continue
            if(basis in setOf("exact-source-byte-order","exact-source-byte-range","original-presentation-order-not-event-order")&&
                predicate in setOf("before","after","overlaps")&&report["modality"]?.jsonPrimitive?.contentOrNull=="text"){
                val bytes=originals.getOrPut(root){
                    val original=native["observations"]?.jsonArray.orEmpty().mapNotNull{it.jsonObject["selection"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull}.singleOrNull()
                    original?.let{NexusCorpusProtocol.utf8(it)}?.takeIf{it.size.toLong()==source["bytes"]?.jsonPrimitive?.longOrNull&&NexusCreatorIntake.hash(it)==root}
                }?:continue
                fun span(id:String):Pair<Int,Int>?{
                    val index=id.removePrefix("w/").toIntOrNull()?.takeIf{"w/$it"==id}?:return null
                    val scope=windows.getOrNull(index)?.jsonObject?.get("scope")?.jsonObject?:return null
                    val a=scope["startByte"]?.jsonPrimitive?.intOrNull?:return null
                    val z=scope["endByte"]?.jsonPrimitive?.intOrNull?:return null
                    if(a<0||a>=z||z>bytes.size||(a>0&&(bytes[a].toInt() and 0xc0)==0x80)||
                        (z<bytes.size&&(bytes[z].toInt() and 0xc0)==0x80))return null
                    return a to z
                }
                val a=span(left)?:continue;val z=span(right)?:continue
                if(a!=z)return true
            }
            if(basis=="encoded-raster-interval"&&report["modality"]?.jsonPrimitive?.contentOrNull=="image"&&
                predicate in setOf("left-of","right-of","above","below","inside","contains","disjoint")){
                fun rect(id:String):List<Long>?{
                    val scope=windows.mapNotNull{it.jsonObject["scope"] as? JsonObject}.singleOrNull{
                        it["regionId"]?.jsonPrimitive?.contentOrNull==id
                    }?:return null
                    val w=scope["sourceWidth"]?.jsonPrimitive?.longOrNull?:return null
                    val h=scope["sourceHeight"]?.jsonPrimitive?.longOrNull?:return null
                    if(native["observations"]?.jsonArray.orEmpty().none{
                            it.jsonObject["width"]?.jsonPrimitive?.longOrNull==w&&it.jsonObject["height"]?.jsonPrimitive?.longOrNull==h})return null
                    val r=scope["encodedRasterRect"]?.jsonArray?.map{it.jsonPrimitive.longOrNull?:return null}?:return null
                    return r.takeIf{it.size==4&&it[0]>=0&&it[1]>=0&&it[0]<it[2]&&it[1]<it[3]&&it[2]<=w&&it[3]<=h}
                }
                val a=rect(left)?:continue;val z=rect(right)?:continue
                if(a==z)continue
                fun disjoint()=a[2]<=z[0]||z[2]<=a[0]||a[3]<=z[1]||z[3]<=a[1]
                fun contains(a:List<Long>,z:List<Long>)=a[0]<=z[0]&&a[1]<=z[1]&&a[2]>=z[2]&&a[3]>=z[3]
                if(when(predicate){
                    "left-of","right-of"->a[2]<=z[0]||z[2]<=a[0]
                    "above","below"->a[3]<=z[1]||z[3]<=a[1]
                    "inside","contains"->contains(a,z)||contains(z,a)
                    "disjoint"->disjoint()
                    else->false
                })return true
            }
        }
        return false
    }

    /** Source custody is checked against the ordinary signed working file
     * and closure even when whole-file domain trials do not pass. */
    fun sourceTested(raw:String,pin:NexusPrivateReviewSource.Binding,test:JSONObject):String?=runCatching{
        if(!test.optBoolean("nativeClosureVerified")||test.optString("sha256")!=pin.sha||
            test.optString("revision")!=pin.revision||test.optString("namespace")!=pin.namespace)return null
        val pair=Json.parseToJsonElement(raw).jsonObject
        val tree=pair.getValue("tree").jsonObject
        val context=pair.getValue("context").jsonObject
        val scope=pair.getValue("scope").jsonObject
        val schema=scope["schema"]?.jsonPrimitive?.contentOrNull
        if(!sourceScope(schema)||tree["derivative"]?.jsonPrimitive?.contentOrNull!=pin.profile||
            !(if(schema==SOURCE_COMPLETION)sourceBridgePresent(tree,context) else sourceRelationPresent(tree,context)))return null
        val sourceBinding=buildJsonObject{
            put("fileSha256",pin.sha);put("workSha256",NexusCorpusProtocol.digest(pin.namespace))
            put("observationSha256",NexusCorpusProtocol.digest(test));put("nativeClosureVerified",true)
            put("operationalAcceptanceGranted",false)
        }
        JsonObject(pair+("scope" to JsonObject(scope+("sourceBinding" to sourceBinding)))).toString()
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
