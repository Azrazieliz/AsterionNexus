package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusNavigationFrameTest {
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
