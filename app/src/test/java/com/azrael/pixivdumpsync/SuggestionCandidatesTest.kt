package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class SuggestionCandidatesTest {
    @Test fun anUnavailableHigherRankedAliasDoesNotHideTheAdmittedOriginal(){
        val base="https://publisher.example/edition"
        val first="$base?utm_source=index"
        val second="$base?utm_source=library"
        val other="$base?edition=2"
        val ranked=listOf(first,second,other)
        assertEquals(SearchRanking.discoveryKey(first),SearchRanking.discoveryKey(second))
        var calls=0
        val result=SuggestionCandidates.select(ranked,SearchRanking::discoveryKey){candidates->
            calls++
            assertEquals(ranked.toSet(),candidates)
            setOf(second,other,"https://publisher.example/not-a-candidate")
        }
        assertEquals(1,calls)
        assertEquals(linkedSetOf(second,other),result)
        assertEquals(setOf(first,other),SuggestionCandidates.select(ranked,SearchRanking::discoveryKey){it})
        assertTrue(SuggestionCandidates.select(ranked,SearchRanking::discoveryKey){emptySet()}.isEmpty())
        assertTrue(SuggestionCandidates.select(emptyList(),SearchRanking::discoveryKey){error("no ledger read")}.isEmpty())
    }
}
