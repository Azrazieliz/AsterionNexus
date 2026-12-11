package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class CreatorPresentationTest {
    @Test fun noPosterIsNotAHiddenOrLoadingPoster(){
        assertEquals("Previews hidden",CreatorPresentation.preview(null))
        assertEquals("Loading preview",CreatorPresentation.preview(RemotePreviewState.LOADING))
        assertEquals("Preview unavailable",CreatorPresentation.preview(RemotePreviewState.UNAVAILABLE))
        assertEquals("",CreatorPresentation.preview(RemotePreviewState.READY))
    }
    @Test fun geometryUsesPanelWidthAndAccessibleType(){
        val narrow=CreatorPresentation.measure(212,1f,false)
        assertTrue(narrow.stack)
        assertTrue(narrow.posterDp<=196)
        assertEquals(1,narrow.columns)
        assertEquals(2,CreatorPresentation.measure(610,1f,false).columns)
        assertEquals(1,CreatorPresentation.measure(610,1f,true).columns)
        assertTrue(CreatorPresentation.measure(610,1.8f,false).stack)
        assertEquals(3,CreatorPresentation.measure(1600,1f,false).columns)
    }

    @Test fun storedSourcesNeverAssertMediaOwnershipOrFreshVerification(){
        val watch=NameWatch(7L,"Jane Example","",true,0L,null)
        assertEquals("Tracked name · Review only",CreatorPresentation.source(watch))
        assertEquals("Publisher · wpb.shueisha.co.jp",CreatorPresentation.source(watch.copy(
            source="https://wpb.shueisha.co.jp/gravure/20260906-132709/")))
        assertEquals("Profile · pornhub.com",CreatorPresentation.source(watch.copy(
            source="https://www.pornhub.com/model/jane-example")))
        assertEquals("Inactive source",CreatorPresentation.source(watch.copy(
            source="https://cums.net/model/jane-example-789ab/")))
    }
}
