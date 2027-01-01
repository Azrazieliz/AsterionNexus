package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadCreatorProfileEvidenceTest{
    private val profile="https://creator.example/starlit-atelier/"
    private val work="https://creator.example/works/27"
    private val query="starlitatelier"
    private fun rows(vararg values:String)=values.map(::JSONObject)
    @Test fun independentlyCreditedProfileCanResolveUnfamiliarScriptAcrossCataloguePages(){
        val landing=Jsoup.parse("<main>星の工房</main>",profile)
        val profileGraph=rows(
            """{"@type":"ProfilePage","url":"$profile","mainEntity":{"@id":"#person"}}""",
            """{"@type":"Person","@id":"#person","url":"$profile","name":"星の工房"}"""
        )
        val witness=checkNotNull(NexusDownloadCreatorProfileEvidence.observe(landing,profile,profileGraph))
        assertTrue(witness.getJSONArray("names").toString().contains("starlit-atelier"))
        val detail=Jsoup.parse("<article>山の風景</article>",work)
        val selected=rows("""{"@type":"VisualArtwork","url":"$work","name":"山の風景","creator":{"@id":"$profile#person"}}""")
        val facts=JSONObject().put("workUrl",work).put("creator","星の工房")
            .put("publisherCreatorEvidence",NexusDownloadCreatorProfileEvidence.credits(detail,selected,emptyList()))
        assertFalse(NexusDownloadSearchRelevance.qualifiedWork(query,"山の風景",facts,emptyList()))
        // The persisted proof can be resumed on an independent next-page detail.
        assertTrue(NexusDownloadCreatorProfileEvidence.attach(query,JSONObject(witness.toString()),facts))
        assertTrue(NexusDownloadSearchRelevance.qualifiedWork(query,"山の風景",facts,emptyList()))
        assertEquals(work,facts.getJSONObject("publisherCreatorProfileProof").getString("work"))
    }

    @Test fun unrelatedSameNameAndRecommendedGraphCannotInheritProfileHandle(){
        val landing=Jsoup.parse("<main>星の工房</main>",profile)
        val witness=checkNotNull(NexusDownloadCreatorProfileEvidence.observe(landing,profile,rows(
            """{"@type":"ProfilePage","url":"$profile","mainEntity":{"@type":"Person","url":"$profile","name":"星の工房"}}"""
        )))
        val detail=Jsoup.parse("<article>庭の風景</article>",work)
        val selected=rows("""{"@type":"VisualArtwork","url":"$work","creator":{"@type":"Person","name":"星の工房","url":"https://creator.example/unrelated"}}""")
        val graph=rows("""{"@type":"Person","url":"$profile","name":"星の工房"}""")
        val facts=JSONObject().put("workUrl",work).put("creator","星の工房")
            .put("publisherCreatorEvidence",NexusDownloadCreatorProfileEvidence.credits(detail,selected,graph))
        assertFalse(NexusDownloadCreatorProfileEvidence.attach(query,witness,facts))
        assertFalse(NexusDownloadSearchRelevance.qualifiedWork(query,"庭の風景",facts,emptyList()))
    }

    @Test fun exactBlogAuthorAndTypedPerformerRequireActualDetailCorrespondence(){
        val author="https://creator.example/people/42"
        val witness=checkNotNull(NexusDownloadCreatorProfileEvidence.observe(
            Jsoup.parse("<main>journal</main>",profile),profile,rows(
                """{"@type":"Blog","url":"$profile","author":{"@type":"Person","url":"$author","name":"星の工房"}}"""
            )))
        val detail=Jsoup.parse("<article>portrait</article>",work)
        val selected=rows("""{"@type":"Photograph","url":"$work","performer":{"@type":"Person","url":"$author","name":"別表記"}}""")
        val facts=JSONObject().put("workUrl",work)
            .put("publisherCreatorEvidence",NexusDownloadCreatorProfileEvidence.credits(detail,selected,emptyList()))
        assertTrue(NexusDownloadCreatorProfileEvidence.attach(query,witness,facts))
        assertTrue(NexusDownloadSearchRelevance.qualifiedWork(query,"Portrait",facts,emptyList()))
        assertNull(NexusDownloadCreatorProfileEvidence.observe(Jsoup.parse("<main>directory</main>",profile),profile,rows(
            """{"@type":"CollectionPage","url":"$profile","author":{"@type":"Person","url":"$author","name":"星の工房"}}"""
        )))
    }

    @Test fun conflictingGraphPeopleAndCrossPublisherProfilesDoNotQualify(){
        val landing=Jsoup.parse("<main>directory</main>",profile)
        assertNull(NexusDownloadCreatorProfileEvidence.observe(landing,profile,rows(
            """{"@type":"ProfilePage","url":"$profile","mainEntity":{"@id":"#person"}}""",
            """{"@type":"Person","@id":"#person","name":"First"}""",
            """{"@type":"Person","@id":"#person","name":"Second"}"""
        )))
        assertNull(NexusDownloadCreatorProfileEvidence.observe(landing,profile,rows(
            """{"@type":"ProfilePage","url":"$profile","mainEntity":{"@type":"Person","url":"https://different.example/person","name":"Starlit Atelier"}}"""
        )))
    }
}
