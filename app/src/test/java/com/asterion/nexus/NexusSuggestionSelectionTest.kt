package com.asterion.nexus

import com.azrael.pixivdumpsync.AsterionContentSuggestions
import com.azrael.pixivdumpsync.IndexedItem
import com.azrael.pixivdumpsync.PublisherBookOffer
import org.junit.Assert.*
import org.junit.Test

class NexusSuggestionSelectionTest {
    private val source="https://library.example/catalogue"
    private val original="https://library.example/get?volume=1&volume=2"
    private val offer=PublisherBookOffer("First edition.epub",7,101,"https://library.example/post?selected=Edition")
    private val row=IndexedItem(original,"First edition",null,source,"BOOKS","epub",101,false,
        filename=offer.name,publisherBook=offer)

    @Test fun anAdmittedRegisteredEditionReopensOnTheRealPublisherOfferPath(){
        val entry=NexusSuggestionSelection.display(row,"Your interests: first edition")
        val dispatch=NexusSuggestionSelection.reopen(entry,row.copy())
        assertEquals(offer,dispatch.publisherBook)
        assertEquals(listOf(original,source,offer.name,"BOOKS"),
            listOf(dispatch.web,dispatch.origin,dispatch.filename,dispatch.area))
        assertEquals("Your interests: first edition",dispatch.detail)
        assertThrows(IllegalStateException::class.java){
            NexusSuggestionSelection.reopen(entry,row.copy(publisherBook=offer.copy(epoch=8)))
        }
        assertThrows(IllegalStateException::class.java){
            NexusSuggestionSelection.reopen(entry,row.copy(publisherBook=null))
        }
        assertThrows(IllegalStateException::class.java){NexusSuggestionSelection.reopen(entry.copy(filename="Another edition.epub"),row)}
    }

    @Test fun exactCatalogueOriginalKeepsPublisherDistinctFromItsNeutralReferrer(){
        val movie="https://cdn.example/selected/exact.mp4?edition=2"
        val referrer="https://cdn.example/selected?view=full"
        val picturePublisher="https://www.pixiv.net/artworks/42"
        val saved=row.copy(url=movie,source=picturePublisher,referer=referrer,
            providerName="Index",area="VIDEOS",kind="video",publisherBook=null,filename="Original.mp4")
        // The connected website search uses this same projection. It must
        // not treat a neutral referrer or a label as the publisher.
        val projected=saved.nexusEntry()
        assertEquals(listOf(movie,referrer,picturePublisher,"Index"),
            listOf(projected.web,projected.origin,projected.indexedPublisher,projected.source))
        assertEquals("ARTWORK",projected.area)
        assertFalse(NexusOnlineFederationPolicy.video(projected))
        val area=com.azrael.pixivdumpsync.SelectedOriginalDestination.areaForUrl(movie,projected.area)
        assertEquals("VIDEOS",area) // the filename alone would still look like an ordinary video
        fun dispatch(card:NexusUnifiedEntry)=NexusProviderDispatch.route(
            requireNotNull(card.web),requireNotNull(area),card.kind,card.filename,card.queued,
            recordedOrigin=card.origin,indexedPublisher=card.indexedPublisher)
        assertThrows(IllegalArgumentException::class.java){dispatch(projected)}
        val mixed=saved.copy(source="https://notfans.com/posts/example").nexusEntry()
        assertTrue(NexusOnlineFederationPolicy.video(mixed))
        assertEquals(NexusProviderDispatch.Route.WEB_VIDEO,dispatch(mixed))
        assertEquals(referrer,mixed.origin)
    }

    @Test fun homeAndSuggestionsUseTheRetainedRouteNotThePresentationGroup(){
        val selected=row.copy(area="HENTAI",kind="provider_video",title="Selected episode",
            filename=null,publisherBook=null,discoveryQuery="Selected episode")
        val ranked=AsterionContentSuggestions.Pick(selected.title,selected.url,selected.preview,"VIDEOS",
            selected.kind,source,"Selected search",21,origin=source,requestArea="HENTAI",observation=selected)
        val current=ranked.suggestionEntry()
        assertEquals("HENTAI",NexusSuggestionSelection.reopen(current,selected).area)
        // Promotion to a connected registration or queuing is not the card
        // that was originally inspected, even when its URL didn't change.
        assertThrows(IllegalStateException::class.java){NexusSuggestionSelection.reopen(current,selected.copy(discoveryQuery=null))}
        assertThrows(IllegalStateException::class.java){NexusSuggestionSelection.reopen(current,selected.copy(queued=true))}
        assertThrows(IllegalStateException::class.java){NexusSuggestionSelection.reopen(current,null)}
    }
}
