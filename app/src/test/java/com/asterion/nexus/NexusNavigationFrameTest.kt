package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusNavigationFrameTest {
    @Test fun privateAndExternalQueriesNeverResumeEachOthersDestination(){
        val privateSearch=NexusNavigationFrame("Library:Search","All","private title",true,"primary",true)
        val external=NexusNavigationFrame("Search","All","",true,"",false)
        assertEquals("Library",NexusNavigationFrame.destination(privateSearch.section))
        assertEquals("Downloading",NexusNavigationFrame.destination(external.section))
        assertEquals(external,NexusNavigationFrame.resumeDestination(external,privateSearch))
        assertEquals(privateSearch,NexusNavigationFrame.resumeDestination(privateSearch,external))
    }
    @org.junit.Test fun directDestinationSwitchRestoresTheWholeInnerContext(){
        val requested=NexusNavigationFrame("Modules","All","",true,"",false)
        val saved=NexusNavigationFrame("Acquire:Pixiv","Images","artist",true,"owner",true)
        assertEquals(saved,NexusNavigationFrame.resumeDestination(requested,saved))
        val library=NexusNavigationFrame("Library:RetainedSearch","Books","Tea",true,"owner",true)
        assertEquals(library,NexusNavigationFrame.resumeDestination(library.copy(section="Library",query=""),library))
        assertEquals(requested,NexusNavigationFrame.resumeDestination(requested,library))
        assertEquals("Astra",NexusNavigationFrame.destination("Astra:Writer"))
    }
    @Test fun coldRelaunchRetainsAccountsFiltersAndSearchInOrder() {
        val frames = listOf(
            NexusNavigationFrame("Library", "Books", "", true, "account-one", false),
            NexusNavigationFrame("Library", "Images", "nami", true, "account-two", true),
            NexusNavigationFrame("Review", "Images", "", false, "account-two", false))
        assertEquals(frames, NexusNavigationFrame.decodeTrail(NexusNavigationFrame.encodeTrail(frames)))
    }

    @Test fun boundedTrailAndMalformedStateDoNotBreakLaunch() {
        val frames = (0 until 70).map { NexusNavigationFrame("Library", "Images", "query-$it", true, "account", true) }
        assertEquals(frames.takeLast(40), NexusNavigationFrame.decodeTrail(NexusNavigationFrame.encodeTrail(frames)))
        assertTrue(NexusNavigationFrame.decodeTrail("not json").isEmpty())
        val mixed = org.json.JSONArray().put("broken").put(frames.last().encode()).toString()
        assertEquals(listOf(frames.last()), NexusNavigationFrame.decodeTrail(mixed))
    }
}
