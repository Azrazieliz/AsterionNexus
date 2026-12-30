package com.asterion.nexus

import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Work
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadResolvedSearchTest {
    @Test fun exactSelectedMediaAndPublisherAliasQualifyInsteadOfUnrelatedIndexPage(){
        val url="https://creator.example/art/landscape-19"
        val creator=Jsoup.parse("""<article><h1>星の風景</h1>
            <script type="application/ld+json">
            {"@type":"ImageGallery","url":"$url","name":"星の風景",
              "creator":{"@type":"Person","name":"マーマレード★スター","alternateName":["Marmalade☆Star","Marmalade Star"]},
              "isAccessibleForFree":true,"hasPart":[{"@type":"ImageObject","identifier":"full-19",
              "contentUrl":"https://creator.example/original/landscape-19.png","encodingFormat":"image/png"}]}
            </script><img src="/thumb/landscape-19.png">
            <aside class="related"><a download href="/unrelated/other.png">Other work</a></aside></article>""",url)
        val selected=NexusDownloadV11Web.subjects(creator)
        val facts=NexusDownloadV11Web.info(creator,selected)
        val actual=NexusDownloadV11Web.members(creator,JSONObject(),selected)
        assertFalse(NexusDownloadV11Web.selectedAttachmentGraphIncomplete(creator))
        assertTrue(NexusDownloadV11Web.selectedRosterAuthority(selected))
        assertEquals(listOf("https://creator.example/original/landscape-19.png"),actual.map{it.locator})
        assertEquals("マーマレード★スター",facts.getString("creator"))
        assertTrue(facts.getJSONArray("aliases").toString().contains("Marmalade☆Star"))
        val work=Work("w","s","Artworks","星の風景","s:work","original",
            actual.map{Member(it.key,it.locator,"landscape.png",it.mime)},true,facts.toString())
        assertTrue(NexusDownloadV11Web.matchQuery(work,"marmaladestar"))
        val irrelevant=Jsoup.parse("""<main><h1>Industrial compressor</h1>
            <script type="application/ld+json">{"@type":"Product","url":"https://parts.example/compressor",
            "name":"Compressor","image":"https://parts.example/preview.png"}</script></main>""",
            "https://parts.example/compressor")
        val unrelated=NexusDownloadV11Web.subjects(irrelevant)
        assertTrue(NexusDownloadV11Web.members(irrelevant,JSONObject(),unrelated).isEmpty())
        assertFalse(NexusDownloadV11Web.selectedRosterAuthority(unrelated))
        assertFalse(NexusDownloadV11Web.matchQuery(work.copy(title="Industrial compressor",members=emptyList(),
            metadata=NexusDownloadV11Web.info(irrelevant,unrelated).toString()),"marmaladestar"))
    }
}
