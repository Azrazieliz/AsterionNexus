package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusPrivateReviewSourceTest{
    @Test fun bindingsCannotNameArbitraryFilesOrCanonicalTaxonomy(){
        val b=NexusPrivateReviewSource.Binding("candidate","a".repeat(64),"owner:character","K01","b".repeat(64),"c".repeat(64),100)
        NexusPrivateReviewSource.validate(b)
        for(bad in listOf(b.copy(key="../secret"),b.copy(kind="other"),b.copy(profile="K07"),b.copy(bytes=0),b.copy(sha="not-sha"),b.copy(kind="published"))){
            assertTrue(runCatching{NexusPrivateReviewSource.validate(bad)}.isFailure)
        }
        NexusPrivateReviewSource.validate(b.copy(kind="published",key=NexusCorpusProtocol.digest(b.namespace)))
    }
}
