package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusBookEnglishStagingTest {
    @Test fun activeLanguageRequiresActualScriptOrExactDeclaredHanContext(){
        assertEquals("ja",NexusBookEnglishStaging.language("jpn-JP"))
        assertEquals("en",NexusBookEnglishStaging.language("English"))
        assertEquals("ja",NexusBookEnglishStaging.sourceLanguage("雪が降る",null,"en"))
        assertEquals("ja",NexusBookEnglishStaging.sourceLanguage("雪",null,"ja"))
        assertEquals("ko",NexusBookEnglishStaging.sourceLanguage("눈이 온다",null,"ko"))
        assertTrue(runCatching{NexusBookEnglishStaging.sourceLanguage("雪",null,"en")}.isFailure)
        assertEquals("zh",NexusBookEnglishStaging.sourceLanguage("雪",null,"zh"))
        assertEquals("zh",NexusBookEnglishStaging.language("zho-CN"))
        assertTrue(runCatching{NexusBookEnglishStaging.sourceLanguage("雪が降る",null,"zh")}.isFailure)
        assertTrue(runCatching{NexusBookEnglishStaging.sourceLanguage("雪が降る",null,"ko")}.isFailure)
    }
    @Test fun completedEnglishEvidenceNeverBecomesOwnerJudgmentAndChecksExplicitNumbersAndTerms(){
        assertEquals("Mira has 23 keys.",NexusBookEnglishStaging.visibleTarget("ミラには２３個の鍵がある。","Mira has 23 keys.",mapOf("ミラ" to "Mira")))
        assertTrue(runCatching{NexusBookEnglishStaging.visibleTarget("ミラには２３個の鍵がある。","Mira has keys.",emptyMap())}.isFailure)
        assertTrue(runCatching{NexusBookEnglishStaging.visibleTarget("ミラには２３個の鍵がある。","She has 23 keys.",mapOf("ミラ" to "Mira"))}.isFailure)
        assertTrue(runCatching{NexusBookEnglishStaging.visibleTarget("雪が降る。","Snow 雪",emptyMap())}.isFailure)
    }

    @Test fun visualOnlyEditionDoesNotNeedFabricatedEnglishWording(){
        fun ocr(rows:List<NexusBookOcr.Region>)=NexusBookOcr.Result(rows.joinToString("\n"){it.text},"local","1",
            rows.size,rows.size,rows,1000,1000)
        val blank=checkNotNull(NexusBookEnglishStaging.visualNeutralPage(ocr(emptyList()),null,1000,1000))
        assertEquals("no-observed-lettering",blank.getString("kind"))
        val sign=NexusBookOcr.Region("入口",0.1,0.2,0.1,0.05,0.98)
        val receipt=org.json.JSONObject().put("replaced",org.json.JSONArray()).put("unresolved",org.json.JSONArray())
            .put("dialogue_order",org.json.JSONObject().put("method",NexusComicDialogue.METHOD).put("order","suggested").put("ambiguous_sections",0))
            .put("source_layout",org.json.JSONObject().put("untouched",org.json.JSONArray().put(org.json.JSONObject()
                .put("rect",org.json.JSONArray(listOf(100,200,200,250))).put("source","入口").put("outside_dialogue",true))))
        val external=checkNotNull(NexusBookEnglishStaging.visualNeutralPage(ocr(listOf(sign)),receipt,1000,1000))
        assertEquals("only-observed-outside-dialogue",external.getString("kind"))
        assertNull(NexusBookEnglishStaging.visualNeutralPage(ocr(listOf(sign)),null,1000,1000))
        receipt.getJSONObject("source_layout").getJSONArray("untouched").getJSONObject(0).put("outside_dialogue",false)
        assertNull(NexusBookEnglishStaging.visualNeutralPage(ocr(listOf(sign)),receipt,1000,1000))
        val proof=org.json.JSONObject().put("visualReadingNeutral",true).put("visualNeutralPages",2)
            .put("visualPolicy","visual-neutral-no-observed-dialogue/1").put("qualifiedSourceOrTargetAuthority",false)
        fun page(evidence:org.json.JSONObject)=org.json.JSONObject().put("sourceSha256","a".repeat(64)).put("outputSha256","a".repeat(64))
            .put("sourceBytes",100).put("outputBytes",100).put("letteringRegions",0).put("outsideArtworkChanges",0)
            .put("visualNeutralEvidence",evidence)
        val pages=org.json.JSONArray().put(page(blank)).put(page(external))
        assertTrue(NexusBookEnglishStaging.visualNeutralReading(proof,pages,2))
        assertFalse(proof.getBoolean("qualifiedSourceOrTargetAuthority"))
        assertFalse(NexusBookEnglishStaging.visualNeutralReading(proof,pages,3))
        pages.getJSONObject(1).put("outputSha256","b".repeat(64))
        assertFalse(NexusBookEnglishStaging.visualNeutralReading(proof,pages,2))
    }
}
