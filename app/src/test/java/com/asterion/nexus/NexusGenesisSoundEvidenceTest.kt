package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

/** Synthetic source selection and range transport only, not a codec,
 * Android keystore, native first file or empirical sound test. */
class NexusGenesisSoundEvidenceTest {
    private val p=NexusCorpusProtocol
    private val roles=listOf("musical-structure","arrangement","timbre","acoustics","production","non-musical-sound")
    private val heads=listOf("structure","long-form","decode","flow","flow-continuation","native-construction")
    private val namespace="5c9b1928-86a3-4843-b756-a9087ef1a546"
    private val revision=p.digest("synthetic signed revision")
    private val manifest=p.digest("synthetic manifest")
    private val held=p.digest("held out")
    private val raw=roles.indices.map{i->ByteArray(if(i==0)16400 else 108){(i+it*3).toByte()}}
    private val shafts=raw.map{NexusGenesisInput.sha(it)}
    private val chunks=raw.map{p.hex(NexusGenesisInput.nativeDigest(it.size.toLong()).digest(it))}
    private val studies=JSONObject().apply{roles.forEachIndexed{i,name->put(name,p.hex(raw[i]))}}
    private fun objects(plan:JSONObject)=plan.getJSONObject("records").getJSONObject("objects")
    private fun body(plan:JSONObject,id:String)=objects(plan).getJSONObject(id).getJSONObject("payload")
    private fun plan():JSONObject{
        val objects=JSONObject()
        fun add(id:String,type:String,payload:JSONObject){
            objects.put(id,JSONObject().put("id",id).put("type",type).put("payload",payload))
        }
        val rows=JSONArray()
        val operations=JSONObject()
        for(i in roles.indices){
            val size=raw[i].size
            val role=roles[i]
            rows.put(JSONObject().put("expectedDigest",chunks[i]).put("expectedSha256",shafts[i]).put("length",size).put("kind",6))
            val chunk=JSONObject().put("bytes",size).put("kind",6).put("chunk",chunks[i])
            add("audio$i","native:resource",JSONObject().put("mime","audio/wav").put("size",size).put("sha256",shafts[i])
                .put("chunks",JSONArray().put(chunk)))
            add("artifact$i","native:representation",JSONObject().put("mime","audio/wav").put("bytes",size).put("sha256",shafts[i])
                .put("title",role).put("resource","audio$i").put("evidence",JSONArray().put(shafts[i])))
            add("study$i","owned:mechanism-study",JSONObject().put("title",role).put("competencies",JSONArray().put(role))
                .put("status","construction-evidence").put("mechanism",JSONArray().put("op$i"))
                .put("evidence",JSONArray().put(shafts[i])).put("demonstrations",JSONArray().put(JSONObject().put("object","artifact$i"))))
            operations.put("owned/test/"+heads[i],"op$i")
        }
        add("history","owned:evolution-evidence",JSONObject().put("independentAcceptance","pending").put("sourceRevision",revision)
            .put("evidence",JSONArray(shafts)))
        val content=JSONObject().put("executable.mechanisms",JSONArray(roles.indices.map{"study$it"}))
            .put("executable.evolution",JSONArray().put("history"))
        val data=JSONObject().put("initialOwnedAcquisition",JSONObject().put("modelRevision",revision))
        add("profile","asterion:profile",JSONObject().put("operations",operations).put("content",content).put("data",data))
        return JSONObject().put("profile","E05").put("namespace",namespace).put("records",JSONObject().put("objects",objects))
            .put("exports",JSONObject().put("asterion.profile",JSONObject().put("object","profile")))
            .put("ownedRoots",JSONArray(chunks)).put("evidenceRoots",JSONArray(chunks)).put("chunks",rows)
    }
    private fun check(plan:JSONObject,excluded:String=held,source:JSONObject=studies)=
        NexusGenesisSoundEvidence.check(plan,source,JSONArray(shafts),JSONArray().put(excluded))
    private fun refused(block:()->Unit){assertTrue(runCatching{block()}.isFailure)}

    @Test fun noStudyAliasOriginalSubstitutionPartialEvidenceOrSelfAcceptance(){
        check(plan())
        refused{check(plan(),shafts.first())}
        refused{check(plan(),chunks.last())}
        refused{check(plan(),source=p.copy(studies).put(roles[0],studies.get(roles[1])))}
        for(change in listOf<(JSONObject)->Unit>(
            {it.put("profile","E07")},{it.getJSONArray("evidenceRoots").put(held)},
            {it.getJSONArray("chunks").put(it.getJSONArray("chunks").getJSONObject(2))},
            {body(it,"audio2").getJSONArray("chunks").getJSONObject(0).put("chunk",chunks[1])},
            {body(it,"study1").put("mechanism",JSONArray().put("op0"))},
            {body(it,"study1").put("competencies",JSONArray().put(roles[0]))},
            {body(it,"artifact0").put("resource","audio3")},{body(it,"artifact1").put("mime","audio/mp3")},
            {body(it,"history").put("independentAcceptance","passed")},{body(it,"history").put("sourceRevision",held)},
            {objects(it).put("orphan",p.copy(objects(it).getJSONObject("audio0")))}
        ))refused{check(plan().apply(change))}
    }

    private fun readback(mutate:(String,JSONObject)->Unit){
        val plan=plan()
        val seen=mutableSetOf<String>()
        NexusGenesisSoundEvidence.reopen(plan,revision,manifest){wire->
            val query=JSONObject(wire)
            assertEquals(namespace,query.get("namespace"))
            assertEquals(revision,query.get("revision"))
            val output=JSONObject().put("namespace",namespace).put("revision",revision)
            val id=query.getString("id")
            val key=when(query.getString("method")){
                "nativeResourceRead"->{
                    val i=id.removePrefix("audio").toInt()
                    val start=query.getInt("start");val end=query.getInt("end")
                    assertTrue(end-start in 1..16384)
                    output.put("bytes",JSONArray(raw[i].copyOfRange(start,end).map{it.toInt() and 255}))
                        .put("resource",id).put("mime","audio/wav").put("sha256",shafts[i]).put("start",start).put("end",end)
                    "range:$id:$start"
                }
                else->{
                    assertEquals("nativeQuery",query.get("method"))
                    output.put("complete",true)
                    if(query.get("operation")=="manifestMetadata"){
                        assertEquals(manifest,query.get("manifestChunk"))
                        output.put("manifestChunk",manifest).put("schema","asterion.native-manifest-metadata/1")
                            .put("profile","E05").put("observation","actual-signed-manifest").put("canonicalMutation",false)
                            .put("validationReceipts",JSONArray()).put("dependencies",JSONArray())
                            .put("exports",p.copy(plan.getJSONObject("exports")))
                            .put("ownedRoots",JSONArray(chunks.reversed())).put("evidenceRoots",JSONArray(chunks))
                        "manifest"
                    }else{
                        assertEquals("get",query.get("operation"))
                        output.put("records",JSONArray().put(p.copy(objects(plan).getJSONObject(id))))
                        id
                    }
                }
            }
            assertTrue(seen.add(key))
            mutate(key,output)
            output.toString()
        }
        assertEquals(28,seen.size) // manifest + 20 objects + 7 bounded ranges
    }
    @Test fun requireSignedManifestEvidenceAndEachPhysicalResourceRangeOnReadback(){
        readback{_,_->}
        for(change in listOf<(String,JSONObject)->Unit>(
            {k,r->if(k=="manifest")r.getJSONArray("ownedRoots").put(held)},
            {k,r->if(k=="manifest")r.put("validationReceipts",JSONArray().put("accepted"))},
            {k,r->if(k=="manifest")r.getJSONObject("exports").getJSONObject("asterion.profile").put("object","other")},
            {k,r->if(k=="history")r.put("revision",held)},
            {k,r->if(k=="study3")r.put("complete",false)},
            {k,r->if(k=="artifact1")r.getJSONArray("records").getJSONObject(0).getJSONObject("payload").put("resource","audio2")},
            {k,r->if(k=="range:audio0:16384")r.getJSONArray("bytes").put(0,7)},
            {k,r->if(k=="range:audio3:0")r.put("end",1)},
            {k,r->if(k=="range:audio4:0")r.getJSONArray("bytes").put(0,256)}
        ))refused{readback(change)}
        assertThrows(CancellationException::class.java){
            readback{k,_->if(k=="range:audio0:16384")throw CancellationException()}
        }
    }
}
