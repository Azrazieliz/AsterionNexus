package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusWritingLibraryTeacherTest {
    @Test fun sourceDerivedRolesPreserveActualUnicodeAndRejectInventedLabels(){
        val p=NexusCorpusProtocol
        val rows=listOf("The lantern dimmed." to "The hallway remained still.",
            "Le lac était calme." to "La lumière changea.",
            "桜の花が咲いた。" to "風が水面を渡った。").map{(left,right)->
            val a=p.utf8(left);val z=p.utf8(right);val sha=p.digest(left+right)
            checkNotNull(NexusWritingLibraryTeacher.observe(NexusWritingLibrarySamples.Window(0,a.size.toLong(),a,z,true),sha,sha))
        }
        val proof=JSONObject().put("schema",NexusWritingLibraryTeacher.SCHEMA)
            .put("account","11111111-1111-4111-8111-111111111111").put("approval","a".repeat(64))
            .put("foundation",JSONObject().put("checkpointSha256","b".repeat(64))).put("rows",JSONArray(rows))
        val studies=NexusWritingLibraryTeacher.verify(proof)
        assertEquals(listOf("entailed","contradicted","unknown"),studies[2].lines().filterIndexed{i,_->i%3==2})
        assertEquals(3,NexusWritingIntake.inspect(listOf("one","two","three","four"),studies.map(p::utf8),"Source evidence "+p.digest(proof)).records)
        val changed=JSONObject(proof.toString())
        changed.getJSONArray("rows").getJSONObject(0).put("second","unsupported source")
        assertTrue(runCatching{NexusWritingLibraryTeacher.verify(changed)}.isFailure)
    }
    @Test fun v2DistinctContinuationRegionsUseActualRoleObjectivesAndMaskedUnknownParserTail(){
        val p=NexusCorpusProtocol
        val literal=listOf("The gate closed. ","The river filled? ","雪の鍵。 ","風が吹いた！")
        val source=p.digest(literal.joinToString(""))
        var offset=0L
        val rows=literal.chunked(2).map{(left,right)->
            val a=p.utf8(left);val z=p.utf8(right)
            val row=checkNotNull(NexusWritingLibraryTeacher.observe(
                NexusWritingLibrarySamples.Window(offset,offset+a.size,a,z,true),source,source))
            offset+=a.size+z.size
            row
        }
        val proof=JSONObject().put("schema",NexusWritingNarrativeLesson.SCHEMA)
            .put("account","11111111-1111-4111-8111-111111111111").put("approval","a".repeat(64))
            .put("foundation",JSONObject().put("checkpointSha256","b".repeat(64))).put("rows",JSONArray(rows))
        val studies=NexusWritingLibraryTeacher.verify(proof)
        assertNotEquals(studies[1].lines()[1],studies[1].lines()[5])
        val parser=studies[1].lines()[3]
        val target=rows.first().getString("second")
        assertEquals(NexusWritingNarrativeLesson.parserPrefix(target),parser)
        assertTrue(parser.endsWith("\"claims\":"))
        assertFalse(parser.contains("\"negative\""))
        val refs=listOf("one","two","three","four")
        val scope=NexusWritingNarrativeLesson.BOUNDARY+" Evidence "+p.digest(proof)
        val raw=studies.map(p::utf8);val pin=NexusWritingIntake.inspect(refs,raw,scope)
        val asset=listOf(java.io.File("src/main/assets"),java.io.File("app/src/main/assets"))
            .map{java.io.File(it,NexusWritingIntake.ASSET)}.first{it.isFile}.readBytes()
        val request=NexusWritingIntake.request(asset,refs,raw,scope,pin)
        val parserPage=request.getJSONArray("samples").getJSONObject(10).getJSONObject("fields").getJSONObject("targets").getJSONArray("values")
        val learned=p.utf8(parser).map{(it.toInt()and 255)+8}
        assertEquals(learned,(0 until learned.size).map(parserPage::getInt))
        assertTrue((learned.size until parserPage.length()).all{parserPage.getInt(it)==-100})
        val repeated=JSONObject(proof.toString()).put("rows",JSONArray().put(rows[0]).put(rows[0]))
        assertTrue(runCatching{NexusWritingLibraryTeacher.verify(repeated)}.isFailure)
    }
}
