package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCollectionCoverTest {
    @Test fun preferenceIsOnlyAnOpaqueReferenceToOneMembership() {
        val uri="content://private/series 未来"
        val selected=NexusCollectionCover.bind("stories",true,31,97,uri,6,"abc")
        val raw=selected.encoded()
        assertEquals(selected,NexusCollectionCover.decode(raw))
        assertFalse(raw.contains(uri))
        assertNotEquals(selected,NexusCollectionCover.bind("other",true,31,97,uri,6,"abc"))
        assertNotEquals(selected,NexusCollectionCover.bind("stories",false,31,97,uri,6,"abc"))
        assertNotEquals(selected,NexusCollectionCover.bind("stories",true,31,98,uri,6,"abc"))
        assertNotEquals(selected,NexusCollectionCover.bind("stories",true,31,97,uri,6,"abd"))
        assertNotEquals(selected,NexusCollectionCover.bind("stories",true,31,97,uri+"6","abc"))
    }
    @Test fun failClosedOnTruncationOrOutOfRangeRowId() {
        val hash="0".repeat(64)
        assertNull(NexusCollectionCover.decode("file:0:"+hash))
        assertNull(NexusCollectionCover.decode("art:2147483648:"+hash))
        assertNull(NexusCollectionCover.decode("file:31:"+hash.drop(1)))
        assertNull(NexusCollectionCover.decode("file:+1:"+hash))
        assertNull(NexusCollectionCover.decode("file:1:"+hash+":extra"))
        val selected=NexusCollectionCover.bind("a",false,Long.MAX_VALUE,0,null,"")
        assertEquals(selected,NexusCollectionCover.decode(selected.encoded()))
        assertNotEquals(selected,NexusCollectionCover.bind("a",false,Long.MAX_VALUE,0,"",null))
    }
}
