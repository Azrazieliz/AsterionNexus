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

    @Test fun tiedHomeObservationsKeepTheWholeChecksumBoundOriginal(){
        val bare=NexusHomeShelves.MediaRevision("my-scope","/video",8L,120L,1L)
        val proved=bare.copy(checksum="a".repeat(32))
        val conflicting=bare.copy(checksum="b".repeat(32))
        val other=proved.copy(scope="separate")
        val later=conflicting.copy(at=2L)
        val scopes=mutableListOf<String>()
        fun visible(vararg rows:NexusHomeShelves.MediaRevision)=
            NexusHomeShelves.recent(rows.toList(),onConflict={scopes+=it}){it}
        assertEquals(listOf(proved),visible(bare,proved))
        assertEquals(listOf(proved),visible(proved,bare))
        assertEquals(listOf(other),visible(bare,proved,conflicting,bare,other))
        assertEquals(listOf("my-scope"),scopes)
        scopes.clear()
        assertEquals(listOf(later,other),visible(conflicting,proved,other,later))
        assertTrue(scopes.isEmpty())
    }

    @Test fun directoryOrderCannotHideReplacementOrResurrectAnAmbiguousRevision(){
        val old=NexusHomeShelves.MediaRevision("my-scope","/video",8L,120L,1L)
        val replacement=old.copy(id=9L,at=3L)
        val conflict=replacement.copy(size=121L)
        val other=old.copy(scope="separate",at=2L)
        val reread=replacement.copy(at=4L)
        assertEquals(listOf(replacement,other),NexusHomeShelves.recent(listOf(old,other,replacement)){it})
        assertEquals(listOf(other),NexusHomeShelves.recent(listOf(replacement,conflict,old,other)){it})
        assertEquals(listOf(reread,other),NexusHomeShelves.recent(listOf(conflict,replacement,reread,other)){it})
    }
}
