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
    @Test fun fullCloudShelfSharesSpaceWithoutComparingDifferentClocks(){
        val local=listOf("saved","edited","imported")
        val cloud=listOf("one","two","three","four","five","six")
        assertEquals(listOf("saved","one","edited","two"),NexusHomeShelves.mix(local,cloud,4))
        assertEquals(listOf("saved","one","two","three"),NexusHomeShelves.mix(local.take(1),cloud,4))
        assertEquals(cloud,NexusHomeShelves.mix(emptyList(),cloud,6))
        assertEquals(local,NexusHomeShelves.mix(local,emptyList(),6))
        assertTrue(NexusHomeShelves.mix(local,cloud,0).isEmpty())
    }
    @Test fun swipesUseTheTappedSequenceNotNewOrderReplacementsOrAmbiguousRows(){
        val strip=listOf("1/old","2/cloud","3/old","4/cloud","5/local")
        val later=listOf("3/new","5/local","4/cloud","2/cloud","new","1/old","4/cloud")
        assertEquals(listOf("1/old","2/cloud","5/local"),NexusHomeShelves.resolve(strip,later){it})
    }
    @Test fun aStrongerRevisionWinsButADigestConflictIsNotAnOriginal(){
        val old=NexusHomeShelves.MediaRevision("scope","/image",6,8,20)
        val strong=old.copy(checksum="exact")
        val changed=strong.copy(checksum="other")
        assertEquals(listOf(strong),NexusHomeShelves.recent(listOf(old,strong,old)){it})
        assertTrue(NexusHomeShelves.recent(listOf(old,strong,changed,old)){it}.isEmpty())
    }
}
