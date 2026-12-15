package com.asterion.nexus

import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class NexusHomeShelvesTest {
    @Test fun failedVideosDoNotHideDeviceImagesOrBooks(){
        val result=NexusHomeShelves.read{category->
            if(category=="Videos")error("index unavailable")
            listOf(category)
        }
        assertTrue(result.failed)
        assertEquals(listOf("Images"),result.shelves["Images"])
        assertTrue(result.shelves.getValue("Videos").isEmpty())
        assertEquals(listOf("Books"),result.shelves["Books"])
    }
    @Test(expected=CancellationException::class)
    fun cancellationIsNotAnEmptyLibrary(){
        NexusHomeShelves.read<String>{throw CancellationException()}
    }
    @Test fun completedLookupDoesNotProbeAgainOnEachViewerReturn(){
        val now=1_000_000L
        assertTrue(NexusHomeShelves.due(now,0L))
        assertFalse(NexusHomeShelves.due(now,now))
        assertFalse(NexusHomeShelves.due(now,now-599_999L))
        assertTrue(NexusHomeShelves.due(now,now-600_000L))
        assertTrue(NexusHomeShelves.due(now,now+1L))
    }
}
