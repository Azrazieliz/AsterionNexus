package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCatalogScopeTest {
    @Test fun onlyActualFollowingStoresAreRoutable() {
        assertEquals("ALL",NexusCatalogScope.followingArea("ALL"))
        assertEquals("COMICS",NexusCatalogScope.followingArea("BOOKS"))
        assertEquals("KOIKATSU",NexusCatalogScope.followingArea("ASSETS"))
        assertEquals("PERFORMERS",NexusCatalogScope.followingArea("ADULT"))
        assertEquals("ARTWORK",NexusCatalogScope.followingArea("ARTWORK"))
        assertNull(NexusCatalogScope.followingArea("GAMES"))
        assertNull(NexusCatalogScope.followingArea("HENTAI"))
        assertNull(NexusCatalogScope.followingArea("VIDEOS"))
        assertNull(NexusCatalogScope.followingArea("unknown"))
    }
}
