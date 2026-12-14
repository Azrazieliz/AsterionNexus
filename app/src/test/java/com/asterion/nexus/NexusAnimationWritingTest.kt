package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAnimationWritingTest{
    private val p=NexusCorpusProtocol
    private val uuid="77b4c6f2-3df5-4ce4-9494-e00d4a8d6a98"
    private val text=listOf("Outer room","Café","Hallway","Left turn")
    private val body=text.joinToString("\n\n")
    private val item=NexusIntegratedResults.Saved(uuid,"E07","Study","text/plain","output-0.txt",p.utf8(body).size.toLong(),
        p.digest(body),0L,"local",uuid,p.digest("edition"),p.digest("producer"))
    private fun row(value:String)=JSONObject().put("namespace",uuid).put("schema","asterion.writing-section/1")
        .put("owner",item.producer).put("revision",item.revision).put("literalSha256",p.digest(value))
        .put("bytes",p.utf8(value).size).put("complete",true).put("canonicalWrite",false).put("qualityAccepted",false)
    private fun native()=JSONObject().put("schema",NexusWritingSequence.SCHEMA).put("plan",p.digest("plan"))
        .put("project",item.project).put("revision",item.revision).put("executable",item.producer)
        .put("literalSha256",item.sha).put("qualityAccepted",false).put("canonicalWrite",false)
        .put("sections",JSONArray(text.mapIndexed{i,v->row(if(i==1)"Superseded text" else v)}))
        .put("revisedSection",2).put("revisionResult",row(text[1]))
    @Test fun useCorrectedLiteralAndExactUtf8ByteOffsets(){
        val index=NexusAnimationWriting.index(native(),item)
        val beat=E04Writing.select(item,index,3)
        assertEquals(listOf(1,2,3),beat.passages.map{it.section})
        assertEquals(p.digest(text[1]),beat.passages[1].sha)
        assertEquals(5L,beat.passages[1].bytes)
        assertEquals(19L,beat.passages.last().offset)
        assertEquals(listOf(1,3,4),E04Writing.select(item,index,4).passages.map{it.section})
        val cut=E04Shot(instruction="Advance",writing=beat)
        assertEquals(cut,E04Shot.read(JSONObject(p.canonical(cut.json()))))
        assertTrue(runCatching{NexusAnimationWriting.index(native().put("revisedSection",4),item)}.isFailure)
        assertTrue(runCatching{E04Writing.select(item,index,5)}.isFailure)
    }
    @Test fun nativeProjectionSummaryIsExactWithoutReleasingTheScript(){
        val beat=E04Writing.select(item,NexusAnimationWriting.index(native(),item),3)
        val observed=NexusAnimationWriting.Evidence(beat)
        val projection=JSONObject().put("schema","asterion.e04-writing-projection/1").put("source",item.sha)
            .put("section",3).put("sectionsUsed",3).put("qualityAccepted",false)
            .put("textWindows",5).put("orderedBands",JSONArray(listOf(2,1,1,2)))
            .put("contextSha256",p.digest("alpha"))
        observed.observe(projection)
        observed.observe(projection.put("contextSha256",p.digest("beta")))
        val summary=NexusAnimationWriting.publish(beat,observed.result())
        assertEquals(10L,summary.getLong("textWindows"))
        assertEquals(p.digest(p.digest("alpha")+p.digest("beta")),summary.getString("contextDigest"))
        for(key in listOf("file","result","text"))assertFalse(summary.has(key))
        assertFalse(summary.toString().contains("Café"))
        assertTrue(runCatching{observed.observe(projection.put("section",2))}.isFailure)
        assertTrue(runCatching{NexusAnimationWriting.publish(beat,summary.put("text","not allowed"))}.isFailure)
    }
}
