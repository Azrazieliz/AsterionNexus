package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSearchEpisodesTest {
    private val first = NexusSearchSelection.Row("original-account", "/A/Series - 02.mkv", "/A",
        "Series - 02.mkv", "video/x-matroska", 4100, false, "9007199254740993", 1765000000000L,
        "24e069eb834f445c158fd1484d49cc8d")
    private val second = first.copy(path="/B/Series - 01.mkv", parent="/B", name="Series - 01.mkv",
        objectId="9007199254740992")
    private val equalByPath = second.copy(scope="another-allowed-account")
    private val all = setOf(first,second,equalByPath)

    @Test fun selectedOrderSurvivesCatalogueReorderAndExactLocationsReachTheEpisodePlanner(){
        val selected = NexusSearchEpisodes.toggle(NexusSearchEpisodes.toggle(emptyList(),first,all),second,all)
        val snapshot = checkNotNull(NexusSearchEpisodes.capture(selected,setOf(second,equalByPath,first)))
        assertEquals(listOf(first,second),snapshot)
        assertTrue(NexusSearchEpisodes.stillSelected(snapshot,selected,all))
        val numbered = NexusEpisodeOrder.plan(snapshot.map{it.name}).indices.map{snapshot[it]}
        assertEquals(listOf(second,first),numbered)
        // Passing a numbered plan must not replace the exact paths by the
        // same title or even equal provider ID in a different saved account.
        assertEquals(listOf("/B/Series - 01.mkv","/A/Series - 02.mkv"),numbered.map{it.path})
        assertEquals(listOf(9007199254740992L,9007199254740993L),numbered.map{
            NexusSearchSelection.pin(it.path,it.bytes,it.objectId,it.modified,it.checksum){error("already pinned")}.objectId
        })
    }

    @Test fun oneMissingEpisodeOrReplacementEditionBlocksTheWholeSelection(){
        val order = listOf(first,second)
        val snapshot = checkNotNull(NexusSearchEpisodes.capture(order,all))
        for (replacement in listOf(equalByPath, second.copy(objectId="9007199254740993"),
            second.copy(modified=second.modified+1000L),second.copy(checksum=null),second.copy(bytes=second.bytes+1))) {
            assertNull(NexusSearchEpisodes.capture(order,setOf(first,replacement)))
            assertFalse(NexusSearchEpisodes.stillSelected(snapshot,order,setOf(first,replacement)))
        }
        assertFalse(NexusSearchEpisodes.stillSelected(snapshot,order.reversed(),all))
        assertFalse(NexusSearchEpisodes.stillSelected(snapshot,listOf(first),all))
    }

    @Test fun durableReviewDoesNotSilentlyChooseReplacementOrDuplicateRows(){
        val replacement = first.copy(modified=first.modified+1000L)
        val selected=listOf(first,second)
        assertEquals(selected,NexusSearchEpisodes.toggle(selected,replacement,setOf(replacement,second)))
        assertNull(NexusSearchEpisodes.capture(listOf(first,replacement),setOf(first,replacement)))
        assertNull(NexusSearchEpisodes.capture(listOf(first,first),setOf(first)))
        assertEquals(listOf(second),NexusSearchEpisodes.toggle(selected,first,all))
    }

    @Test fun onlyDisplayedNonemptyVideoOriginalsCanBeAdded(){
        for (unfit in listOf(first.copy(directory=true),first.copy(bytes=0L),first.copy(mime="image/png"))) {
            assertTrue(NexusSearchEpisodes.toggle(emptyList(),unfit,setOf(unfit)).isEmpty())
            assertNull(NexusSearchEpisodes.capture(listOf(second,unfit),setOf(second,unfit)))
        }
        assertTrue(NexusSearchEpisodes.toggle(emptyList(),equalByPath,setOf(second)).isEmpty())
        assertNull(NexusSearchEpisodes.capture(listOf(second),all))
    }

    @Test fun exactCrossAccountSelectionMayKeepIndependentlyAuthorizedRowsWithSameNames(){
        val order=listOf(second,equalByPath)
        assertEquals(order,NexusSearchEpisodes.capture(order,all))
        assertNull(NexusSearchEpisodes.capture(order,setOf(first,second)))
    }
}
