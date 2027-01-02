package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadSearchAliasIndexTest {
    @Test fun kanaFormsAndSupplementaryJapaneseNamesRemainMediaEvidence(){
        val r=NexusDownloadSearchRelevance
        assertTrue(r.work("ほしのきつね","星の庭",listOf("ホシノキツネ"),"https://example.test/work")>0)
        assertTrue("ホシノキツネ" in r.normalizedVariants("ほしのきつね"))
        assertTrue(r.observedCatalogueFts("ほしのきつね")!!.contains("ホシノキツネ"))
        assertTrue(r.work("𠮷","𠮷野",emptyList(),"https://example.test/work")>0)
        assertEquals(0,r.work("星の狐","Unrelated",listOf("星の猫"),"https://example.test/work"))
        assertEquals(0,r.work("Aurora","Auroras",emptyList(),"https://example.test/work"))
    }
    @Test fun explicitReadingsAreNotTransportFieldsOrInventedHanAliases(){
        val r=NexusDownloadSearchRelevance
        val creator=JSONObject().put("name","星野").put("nameKana","ほしの")
            .put("romanizedName",JSONArray(listOf("Hoshino","https://example.test/private")))
            .put("phoneticName",JSONObject().put("guess","Unrelated"))
        assertEquals(listOf("ほしの","Hoshino"),r.declaredReadingNames(creator))
        assertEquals(0,r.correspondence("Hoshino",listOf("星野")))
        assertTrue(r.correspondence("Hoshino",r.declaredReadingNames(creator))>0)
    }
}
