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
    @Test fun ordinarySelectedWorkRequiresIndependentProfileCreditForAnotherScriptHandle(){
        val profile="https://creator.example/starlit-atelier/"
        val workUrl="https://creator.example/works/27"
        val profileDoc=Jsoup.parse("<main>星の工房</main>",profile)
        val profileWitness=checkNotNull(NexusDownloadCreatorProfileEvidence.observe(profileDoc,profile,listOf(
            JSONObject("""{"@type":"ProfilePage","url":"$profile","mainEntity":{"@id":"#person"}}"""),
            JSONObject("""{"@type":"Person","@id":"#person","url":"$profile","name":"星の工房"}""")
        )))
        val detail=Jsoup.parse("""<article><h1>山の風景</h1>
          <script type="application/ld+json">
          {"@type":"ImageGallery","url":"$workUrl","name":"山の風景",
           "creator":{"@id":"${profile}#person"},"hasPart":[{"@type":"ImageObject",
           "identifier":"landscape-27","contentUrl":"https://creator.example/original/27.png","encodingFormat":"image/png"}]}
          </script></article>""",workUrl)
        val selected=NexusDownloadV11Web.subjects(detail)
        val facts=NexusDownloadV11Web.info(detail,selected)
        val originals=NexusDownloadV11Web.members(detail,JSONObject(),selected)
        assertEquals(1,originals.size)
        assertTrue(NexusDownloadCreatorProfileEvidence.attach("starlitatelier",profileWitness,facts))
        val row=Work("w27","s27","Artworks","山の風景","original-27","original",
            originals.map{Member(it.key,it.locator,"landscape.png",it.mime)},true,facts.toString())
        assertTrue(NexusDownloadV11Web.matchQuery(row,"starlitatelier"))
        // A selected original by another publisher identity is still an
        // actual medium, but cannot become this creator's result.
        val other=Jsoup.parse(detail.outerHtml().replace("${profile}#person","https://creator.example/other#person"),workUrl)
        val otherFacts=NexusDownloadV11Web.info(other,NexusDownloadV11Web.subjects(other))
        assertFalse(NexusDownloadCreatorProfileEvidence.attach("starlitatelier",profileWitness,otherFacts))
    }

}
