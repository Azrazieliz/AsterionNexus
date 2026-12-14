package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class NexusArtistOriginalsTest {
    @Test fun wrappersAreNotMisreadAsHostPages(){
        val candidate=JSONObject("""{
            "exports":{"artist.condition":{"object":"a"},"artist.apply":{"object":"b"},"asterion.profile":{"object":"root"}},
            "records":{"mechanisms":{
                "a":{"payload":{"body":{"chunk":"condition"}}},"b":{"payload":{"body":{"chunk":"apply"}}}},
                "objects":{"root":{"payload":{"content":{"artist.demonstrations":["demo"]}}},
                    "demo":{"payload":{"resource":"sound"}},"sound":{"payload":{"chunks":[{"chunk":"audition"}]}}}}
        }""")
        assertEquals(listOf("condition","apply","audition"),NexusArtistOriginals.inlineRoots(candidate).map{it.getString("chunk")})
        candidate.getJSONObject("records").getJSONObject("mechanisms").remove("a")
        assertTrue(runCatching{NexusArtistOriginals.inlineRoots(candidate)}.isFailure)
    }

    @Test fun comparisonStaysOutsideFittingAcrossRevisions(){
        val first=NexusArtistOriginals.order(emptyList(),(1..6).toList())
        val second=NexusArtistOriginals.order(first,(7..10).toList())
        val third=NexusArtistOriginals.order(second,(11..26).toList())
        assertEquals(listOf(5,6),second.takeLast(2))
        assertEquals(listOf(5,6),third.takeLast(2))
        assertEquals((1..4).toList()+(7..26).toList(),third.dropLast(2))
        assertEquals((1..6).toList(),first)
    }

    @Test fun incompletePairsCannotDisplaceTheComparator(){
        assertTrue(runCatching{NexusArtistOriginals.order(emptyList(),(1..4).toList())}.isFailure)
        assertTrue(runCatching{NexusArtistOriginals.order((1..6).toList(),listOf(7))}.isFailure)
        assertTrue(runCatching{NexusArtistOriginals.order((1..5).toList(),listOf(6,7))}.isFailure)
    }
}
