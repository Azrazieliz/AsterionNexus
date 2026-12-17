package com.azrael.pixivdumpsync

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

/** A name or a video-title hit alone is never existence evidence. */
class PerformerIdentityTest {
    @Test fun currentIndexWrapperYieldsOnlyApprovedOrganicProfileCandidates(){
        val exact="https://en.xchina.co/model/id-aa1234567890.html"
        val ad="https://en.xchina.co/model/id-aa1234567891.html"
        val unrelated="https://example.org/model/id-aa1234567892.html"
        fun wrapper(url:String)="/ck/a?u=a1"+java.util.Base64.getUrlEncoder().encodeToString(
            url.toByteArray(Charsets.UTF_8)).replace("=","%3D")
        val response="""
            <main id="b_results">
              <div class="b_algo"><h2><a href="${wrapper(exact)}">Profile</a></h2></div>
              <div class="b_algo b_ad"><h2><a href="${wrapper(ad)}">Sponsored</a></h2></div>
              <div class="b_algo"><h2><a href="${wrapper(unrelated)}">Other site</a></h2></div>
            </main>
        """.trimIndent()
        val page=PerformerIdentity.profileIndexPage("Jane Example",response)
        assertTrue(page.readable)
        assertEquals(listOf(exact),page.urls)
        assertFalse(PerformerIdentity.matchesEvidence("Jane Example",exact,
            Jsoup.parse("<h1>Another Person</h1>",exact)))
    }

    @Test fun unavailableIndexIsNotEvidenceThatThereAreNoProfiles(){
        val empty=PerformerIdentity.profileIndexPage("Jane Example",
            """<main id="b_results"><div class="b_no">No results</div></main>""")
        assertTrue(empty.readable)
        assertTrue(empty.urls.isEmpty())
        assertFalse(PerformerIdentity.profileIndexPage("Jane Example","<main></main>").readable)
        assertTrue(runCatching{PerformerIdentity.profileIndexPage("Jane Example",
            """<form id="challenge-form"><input name="captcha"></form>""")}.isFailure)
        assertFalse(PerformerIdentity.Lookup(emptyList(),2,2,unavailable=1).complete)
        assertFalse(PerformerIdentity.Lookup(emptyList(),0,0,discoveryReadable=false).complete)
        assertTrue(PerformerIdentity.Lookup(emptyList(),1,1).complete)
    }

    @Test fun competingProfilesAreNotResolvedByNetworkArrivalOrder(){
        val first=PerformerIdentity.Proof("Tina","https://en.xchina.co/model/id-5ff0cb8a616f1.html","xchina.co")
        val alias=first.copy(profileUrl=first.profileUrl.replace("en.",""))
        val other=first.copy(profileUrl=first.profileUrl.replace("f1.html","f2.html"))
        val candidates=listOf(first,other,alias)
        val a=PerformerIdentity.choices(candidates)
        assertEquals(2,a.size)
        assertEquals(a,PerformerIdentity.choices(candidates.reversed()))
        assertFalse(PerformerIdentity.isProfileUrl("Tina",first.profileUrl+"?selection=other"))
        assertFalse(PerformerIdentity.isProfileUrl("Tina",first.profileUrl+"#post"))
    }

    @Test fun scriptSpecificNamesAreComparedAsNamesNotEmptyAsciiSlugs(){
        val page="https://en.xchina.co/model/id-5ff0cb8a616f1.html"
        val doc=Jsoup.parse("<h1>青山 葉</h1>",page)
        assertTrue(PerformerIdentity.matchesEvidence("青山 葉",page,doc))
        assertFalse(PerformerIdentity.matchesEvidence("青山 朱",page,doc))
    }

    @Test fun aCanonicalFromAnotherPersonOrProviderCannotAttestOwnership(){
        val address="https://en.xchina.co/model/id-5ff0cb8a616f1.html"
        val other="https://en.xchina.co/model/id-5ff0cb8a616f2.html"
        val alias="https://xchina.co/model/id-5ff0cb8a616f1.html"
        assertTrue(PerformerIdentity.samePersonPage("Jane Example",address,alias))
        assertFalse(PerformerIdentity.samePersonPage("Jane Example",address,other))
        for(target in listOf(other,"https://watchporn.to/models/jane-example/")){
            val doc=Jsoup.parse("<link rel=canonical href='"+target+"'><h1>Jane Example</h1>",address)
            assertFalse(PerformerIdentity.matchesEvidence("Jane Example",address,doc))
        }
    }

    @Test fun aRecommendationOrMixedStructuredNamesDoNotVerifyThePage(){
        val page="https://www.pornhub.com/model/jane-example"
        val doc=Jsoup.parse("""<h1>Different Person</h1>
            <aside><span itemprop="name">Jane Example</span></aside>
            <script type="application/ld+json">[{"@type":"Person","name":"Elsewhere"},
                {"@type":"Book","name":"Jane Example"}]</script>""",page)
        assertFalse(PerformerIdentity.matchesEvidence("Jane Example",page,doc))
        doc.select("h1").remove()
        assertFalse(PerformerIdentity.matchesEvidence("Jane Example",page,doc))
    }
    @Test fun officialProfileWithMatchingVisibleNameCanBeVerified(){
        val url="https://www.pornhub.com/model/jane-example"
        val doc=Jsoup.parse("""<html><head>
            <link rel="canonical" href="https://www.pornhub.com/model/jane-example"/>
            </head><body><h1>Jane Example</h1></body></html>""",url)
        assertTrue(PerformerIdentity.matchesEvidence("Jane Example",url,doc))
    }
    @Test fun inventedNamesAndSearchPagesCannotBeFollowed(){
        val url="https://www.pornhub.com/model/unrelated-person"
        val doc=Jsoup.parse("<html><h1>Not The Same Person</h1></html>",url)
        assertFalse(PerformerIdentity.matchesEvidence("Unrelated Person",url,doc))
        assertFalse(PerformerIdentity.isProfileUrl(
            "Unrelated Person","https://www.pornhub.com/video/search?q=Unrelated+Person"))
    }
    @Test fun crossDomainLookalikesCannotVerifyPerformers(){
        assertFalse(PerformerIdentity.isProfileUrl(
            "Jane Example","https://www.pornhub.com.evil.example/model/jane-example"))
        assertFalse(PerformerIdentity.isProfileUrl(
            "Jane Example","http://www.pornhub.com/model/jane-example"))
        assertFalse(PerformerIdentity.isProfileUrl(
            "Jane Example","https://user:pass@www.pornhub.com/model/jane-example"))
    }
    @Test fun watchPornOfficialArtistProfileRouteIsRecognized() {
        assertTrue(PerformerIdentity.isProfileUrl(
            "Tina Kitsune","https://watchporn.to/models/tina-kitsune/"))
        assertFalse(PerformerIdentity.isProfileUrl(
            "Tina Kitsune","https://watchporn.to/video/tina-kitsune/"))
    }

    @Test fun fullPornerPublishedPersonRouteRequiresExactNameAndCanonical() {
        val url="https://fullporner.com/pornstar/jane-example"
        val page=Jsoup.parse("""<html><head>
            <link rel="canonical" href="https://fullporner.com/pornstar/jane-example"/>
            </head><body><h1>Jane Example</h1></body></html>""",url)
        assertTrue(PerformerIdentity.matchesEvidence("Jane Example",url,page))
        assertFalse(PerformerIdentity.matchesEvidence("Other Performer",url,page))
        assertFalse(PerformerIdentity.isProfileUrl(
            "Jane Example","https://fullporner.com/watch/jane-example"))
    }

    @Test fun cumsRealModelIdMustMatchVisibleIdentity() {
        val url="https://cums.net/model/caryn-beaumont-18aq0o/"
        val doc=Jsoup.parse("""<html><head>
          <link rel="canonical" href="$url"/></head>
          <body><h1>Caryn Beaumont Porn and Nude Videos</h1></body></html>""",url)
        assertTrue(PerformerIdentity.isProfileUrl("Caryn Beaumont",url))
        assertTrue(PerformerIdentity.matchesEvidence("Caryn Beaumont",url,doc))
        assertFalse(PerformerIdentity.matchesEvidence("Wrong Person",url,doc))
        assertFalse(PerformerIdentity.isProfileUrl(
            "Caryn Beaumont","https://cums.net/model/"))
        assertFalse(PerformerIdentity.isProfileUrl(
            "Caryn Beaumont","https://cums.net/video/240284/a-movie/"))
        assertFalse(PerformerIdentity.isProfileUrl(
            "Caryn Beaumont","https://cums.net/model/caryn-beaumont-fake.example/"))
    }

    @Test fun pimpBunnyProfileCanVerifyOnlyItsExactVisibleCreatorIdentity(){
        val url="https://pimpbunny.com/models/lolabunny.yu/"
        val doc=Jsoup.parse("""<html><head>
          <link rel="canonical" href="$url"/></head>
          <body><h1>Lolabunny.yu</h1>
          <div class="videos"><a href="/videos/selected-scene-123/">Post</a></div>
          </body></html>""",url)
        assertTrue(PerformerIdentity.isProfileUrl("Lolabunny.yu",url))
        assertTrue(PerformerIdentity.matchesEvidence("Lolabunny.yu",url,doc))
        assertFalse(PerformerIdentity.isProfileUrl("Unrelated Model",url))
        assertFalse(PerformerIdentity.matchesEvidence("Unrelated Model",url,doc))
        assertFalse(PerformerIdentity.isProfileUrl("Lolabunny.yu",
            "https://pimpbunny.com/videos/selected-scene-123/"))
        assertFalse(PerformerIdentity.isProfileUrl("Lolabunny.yu",
            "https://pimpbunny.com.evil.example/models/lolabunny.yu/"))
    }
    @Test fun verifiableProfileRoutesAreDistinctFromVideoTitles(){
        assertFalse(PerformerIdentity.isProfileUrl(
            "Jane Example","https://www.xvideos.com/pornstars/jane-example"))
        assertFalse(PerformerIdentity.isProfileUrl(
            "Jane Example","https://www.xvideos.com/video12345/jane-example"))
    }
}
