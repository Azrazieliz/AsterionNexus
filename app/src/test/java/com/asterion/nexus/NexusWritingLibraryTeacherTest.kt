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
}
