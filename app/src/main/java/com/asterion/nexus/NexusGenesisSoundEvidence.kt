package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** E05 paired Genesis only. Never count the resolver's language samples,
 * a span descriptor or an acoustic score as original WAVE evidence. */
internal object NexusGenesisSoundEvidence {
    private val p=NexusCorpusProtocol
    private val heads=mapOf("musical-structure" to "structure","arrangement" to "long-form",
        "timbre" to "decode","acoustics" to "flow","production" to "flow-continuation",
        "non-musical-sound" to "native-construction")
    private fun JSONArray.texts()=(0 until length()).map{get(it) as String}
    private fun JSONArray.unique()=texts().toSet().also{require(it.size==length())}
    private fun JSONObject.ids(type:String)=keys().asSequence().filter{getJSONObject(it).get("type")==type}.toSet()
    private fun JSONObject.one(key:String)=getJSONArray(key).texts().single()
    private fun JSONObject.extent(key:String)=NexusNativeTaskOptions.positiveInteger(this,key)
    private fun JSONObject.profile()=getJSONObject("exports").getJSONObject("asterion.profile").getString("object")

    /** Under both leases, bind the exact enrollment originals to their six
     * independent study, mechanism, representation and resource paths. */
    fun check(plan:JSONObject,studies:JSONObject,enrolled:JSONArray,heldOut:JSONArray){
        require(plan.get("profile")=="E05"&&studies.keys().asSequence().toSet()==heads.keys)
        val allowed=enrolled.unique()
        val excluded=heldOut.unique()
        require(allowed.size==heads.size&&allowed.none{it in excluded})
        val objects=plan.getJSONObject("records").getJSONObject("objects")
        fun body(id:String)=objects.getJSONObject(id).getJSONObject("payload")
        val profile=body(plan.profile())
        val content=profile.getJSONObject("content")
        val operations=profile.getJSONObject("operations")
        val linked=content.getJSONArray("executable.mechanisms").unique()
        require(linked.size==heads.size&&linked==objects.ids("owned:mechanism-study"))
        val artifacts=mutableSetOf<String>()
        val resources=mutableSetOf<String>()
        val roles=mutableSetOf<String>()
        val originals=mutableMapOf<String,Pair<String,Long>>()
        for(id in linked){
            val study=body(id)
            val role=study.getString("title")
            val suffix=heads.getValue(role)
            val operation=operations.keys().asSequence().single{it.startsWith("owned/")&&it.endsWith("/"+suffix)}
            require(roles.add(role)&&study.get("status")=="construction-evidence"&&study.one("competencies")==role&&
                study.one("mechanism")==operations.get(operation))
            val encoded=studies.get(role) as String
            require(encoded.length in 90..(2*((1 shl 19)+44))&&encoded.length%2==0&&
                encoded.all{it in '0'..'9'||it in 'a'..'f'})
            val raw=ByteArray(encoded.length/2){((encoded[it*2].digitToInt(16) shl 4)+encoded[it*2+1].digitToInt(16)).toByte()}
            val size=raw.size.toLong()
            val sha=NexusGenesisInput.sha(raw)
            val chunk=p.hex(NexusGenesisInput.nativeDigest(size).digest(raw))
            require(sha in allowed&&study.one("evidence")==sha&&originals.put(chunk,sha to size)==null)
            val demos=study.getJSONArray("demonstrations")
            require(demos.length()==1)
            val artifact=demos.getJSONObject(0).getString("object")
            val representation=body(artifact)
            val storage=representation.getString("resource")
            val resource=body(storage)
            require(artifacts.add(artifact)&&resources.add(storage)&&representation.get("title")==role&&
                representation.get("mime")=="audio/wav"&&representation.extent("bytes")==size&&
                representation.get("sha256")==sha&&representation.one("evidence")==sha&&
                resource.get("mime")=="audio/wav"&&resource.extent("size")==size&&resource.get("sha256")==sha)
            val chunks=resource.getJSONArray("chunks")
            val ref=chunks.getJSONObject(0)
            require(chunks.length()==1&&ref.get("chunk")==chunk&&ref.get("kind")==6&&ref.extent("bytes")==size)
        }
        require(artifacts==objects.ids("native:representation")&&resources==objects.ids("native:resource")&&
            plan.getJSONArray("evidenceRoots").unique()==originals.keys)
        val evolution=content.one("executable.evolution")
        val history=body(evolution)
        require(objects.ids("owned:evolution-evidence")==setOf(evolution)&&history.get("independentAcceptance")=="pending"&&
            history.getJSONArray("evidence").unique()==allowed&&history.get("sourceRevision")==
            profile.getJSONObject("data").getJSONObject("initialOwnedAcquisition").get("modelRevision"))
        val rows=plan.getJSONArray("chunks")
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            val digest=row.getString("expectedDigest")
            val sha=row.getString("expectedSha256")
            require(digest !in excluded&&sha !in excluded)
            val expected=originals.remove(digest)
            if(expected==null)require(sha !in allowed)
            else require(row.get("kind")==6&&sha==expected.first&&row.extent("length")==expected.second)
        }
        require(originals.isEmpty())
    }

    /** After independent first-revision verification on new, recovery and
     * reopen, read back the physical evidence, not just its declared hashes. */
    fun reopen(plan:JSONObject,revision:String,manifest:String,read:(String)->String){
        val namespace=plan.getString("namespace")
        fun send(q:JSONObject)=JSONObject(read(q.put("namespace",namespace).put("revision",revision).toString())).also{
            require(it.get("namespace")==namespace&&it.get("revision")==revision)
        }
        fun query(op:String,id:String):JSONObject{
            val q=JSONObject().put("method","nativeQuery").put("operation",op).put("kind","objects").put("id",id).put("limit",1)
            if(op=="manifestMetadata")q.put("manifestChunk",manifest)
            return send(q).also{require(it.get("complete")==true)}
        }
        val profile=plan.profile()
        val meta=query("manifestMetadata",profile)
        require(plan.get("profile")=="E05"&&meta.get("profile")=="E05"&&meta.get("manifestChunk")==manifest&&
            meta.get("schema")=="asterion.native-manifest-metadata/1"&&meta.get("observation")=="actual-signed-manifest"&&
            meta.get("canonicalMutation")==false&&meta.getJSONArray("validationReceipts").length()==0&&
            meta.getJSONArray("dependencies").length()==0)
        val exported=meta.getJSONObject("exports")
        val planned=plan.getJSONObject("exports")
        require(exported.length()==planned.length())
        for(name in planned.keys())require(exported.getJSONObject(name).get("object")==planned.getJSONObject(name).get("object"))
        for(field in listOf("evidenceRoots","ownedRoots"))
            require(meta.getJSONArray(field).unique()==plan.getJSONArray(field).unique())
        val objects=plan.getJSONObject("records").getJSONObject("objects")
        val resources=objects.ids("native:resource")
        val evidence=setOf(profile)+resources+objects.ids("owned:mechanism-study")+objects.ids("native:representation")+
            objects.ids("owned:evolution-evidence")
        require(resources.size==heads.size&&evidence.size==2+3*heads.size)
        for(id in evidence){
            val rows=query("get",id).getJSONArray("records")
            require(rows.length()==1&&rows.getJSONObject(0).get("id")==id&&p.same(rows.getJSONObject(0),objects.getJSONObject(id)))
            if(id !in resources)continue
            val resource=rows.getJSONObject(0).getJSONObject("payload")
            val size=resource.extent("size")
            require(size in 45..((1L shl 19)+44))
            val hash=MessageDigest.getInstance("SHA-256")
            val typed=NexusGenesisInput.nativeDigest(size)
            var cursor=0L
            while(cursor<size){
                val end=minOf(size,cursor+(16 shl 10))
                val page=send(JSONObject().put("method","nativeResourceRead").put("id",id).put("start",cursor).put("end",end))
                require(page.get("resource")==id&&page.get("mime")=="audio/wav"&&page.get("sha256")==resource.get("sha256")&&
                    p.integer(page,"start",cursor,cursor)==cursor&&page.extent("end")==end)
                val bytes=page.getJSONArray("bytes")
                require(bytes.length().toLong()==end-cursor)
                val part=ByteArray(bytes.length()){val b=bytes.get(it) as Int;require(b in 0..255);b.toByte()}
                hash.update(part);typed.update(part);cursor=end
            }
            require(p.hex(hash.digest())==resource.get("sha256")&&
                p.hex(typed.digest())==resource.getJSONArray("chunks").getJSONObject(0).get("chunk"))
        }
    }
}
