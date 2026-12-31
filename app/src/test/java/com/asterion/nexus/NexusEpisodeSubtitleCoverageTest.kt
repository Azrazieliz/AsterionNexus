package com.asterion.nexus

import com.openlocal.office.core.FgTeraboxSearchIndex
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusEpisodeSubtitleCoverageTest {
    private val scope="a0000000-0000-0000-0000-000000000001"
    private val video="/Videos/Episode.mp4"
    private fun row(md5:String="a".repeat(32))=FgTeraboxSearchIndex.HomeMedia(
        scope,"/Videos/Episode.en.srt","Episode.en.srt","document",12L,123L,"1","/Videos",0,md5)
    private fun pin(r:FgTeraboxSearchIndex.HomeMedia)=JSONObject()
        .put("scope",scope).put("videoPath",video).put("key","en")
        .put("path",r.path).put("id",r.objectId).put("size",r.size).put("modified",r.modified).put("md5",r.checksum)
    private fun generated()=JSONObject().put("scope",scope).put("videoPath",video).put("key","generated")
    private fun receipt(vararg pins:JSONObject)=JSONObject().put("inputs",JSONArray(pins.toList()))
    private fun covers(saved:JSONObject?,vararg rows:FgTeraboxSearchIndex.HomeMedia)=
        NexusEpisodeSubtitleAssembly.coversInputs(saved,scope,video,rows.toList())
    @Test fun missingSourcePinCannotCertifyRetirement(){
        assertFalse(covers(receipt()))
        assertFalse(covers(receipt(JSONObject().put("scope",scope).put("videoPath","/Videos/Other.mp4"))))
    }
    @Test fun generatedOrEmbeddedMustNotSilentlyDiscardNewEnglishCompanion(){
        assertTrue(covers(receipt(generated())))
        assertFalse(covers(receipt(generated()),row()))
        assertFalse(covers(receipt(generated().put("rejectedCompatibleInputs",JSONArray(listOf(pin(row()))))),row("b".repeat(32))))
        assertTrue(covers(receipt(generated().put("rejectedCompatibleInputs",JSONArray(listOf(pin(row()))))),row()))
    }
    @Test fun selectedEnglishCompanionRequiresTheExactRevision(){
        assertTrue(covers(receipt(pin(row())),row()))
        assertFalse(covers(receipt(pin(row())),row("b".repeat(32))))
        assertFalse(covers(receipt(pin(row()))))
    }
    @Test fun noReceiptCannotAuthorizeRemovingAnEnglishCompanion(){
        assertTrue(covers(null))
        assertFalse(covers(null,row()))
    }
}
