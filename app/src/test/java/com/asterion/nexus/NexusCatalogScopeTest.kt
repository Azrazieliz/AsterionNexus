package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCatalogScopeTest {
    @Test fun catalogueFilterNeverRunsAPrefixOrRetainsAnAddress(){
        assertNull(NexusCatalogScope.queryProblem("雪".repeat(180)))
        assertNotNull(NexusCatalogScope.queryProblem("雪".repeat(179)+"🎬"))
        assertNotNull(NexusCatalogScope.queryProblem("雪\uD83C"))
        assertNotNull(NexusCatalogScope.queryProblem("notes https://private.test/?sig=private"))
        assertNotNull(NexusCatalogScope.queryProblem("artist access_token=private"))
        assertNull(NexusCatalogScope.queryProblem("空の旅 02"))
    }
    @Test fun failedOrPartialCatalogueIsNotEvidenceOfAnEmptyRegistrationList() {
        fun title(failed:Boolean=false,updating:Boolean=false,more:Boolean=false,
                  hasSources:Boolean=false,filtered:Boolean=false,hasQuery:Boolean=false)=
            NexusCatalogScope.emptyHeading(failed,updating,more,hasSources,filtered,hasQuery)
        assertEquals("Catalogue read failed",title(failed=true))
        assertEquals("Catalogue read failed",title(failed=true,more=true,filtered=true))
        assertEquals("Updating search…",title(updating=true,failed=true))
        assertTrue(title(more=true).contains("more indexed records remain"))
        assertEquals("No registered sources in this scope",title())
        assertTrue(title(filtered=true).contains("no longer in this module"))
        assertEquals("No indexed files in this scope",title(filtered=true,hasSources=true))
        assertTrue(title(hasSources=true,hasQuery=true).contains("match this query"))
    }

    @Test fun retainedRowsAndContinuationBelongOnlyToTheExactSameView() {
        val scope=NexusCatalogScope.FeedKey("VIDEOS","", "https://example.org/a",true,false,0)
        assertEquals(scope,scope.copy())
        listOf(scope.copy(area="ALL"),scope.copy(query="next"),
            scope.copy(source="https://example.org/b"),scope.copy(source=null),
            scope.copy(discovery=false),scope.copy(suggestions=true),scope.copy(revision=1),
            scope.copy(preferenceRevision=1)
        ).forEach{assertFalse(it==scope)}
    }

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
