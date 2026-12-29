package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusRetainedPreferenceCorrectionTest {
    private val u=NexusPersonalUnderstanding
    private val old=NexusPersonalUnderstanding.Facet("subject","character","wrong")
    private val canonical=old.copy(value="correct")
    private val material=NexusPersonalUnderstanding.Facet("treatment","material","silk")
    private val exact="sha:"+"a".repeat(64)
    private val prior=NexusPersonalUnderstanding.Work("artworks",exact,"verified-original-group",
        listOf(old,material),mapOf("project" to "scene"))
    @Test fun canonicalCorrectionReplacesOnlyOwnedFieldsAndKeepsJudgmentScope(){
        val observed=NexusPersonalUnderstanding.Work("artworks",exact,facets=listOf(canonical))
        val next=u.replaceRetainedFields(prior,observed,setOf("subject" to "character"))
        assertTrue(canonical in next.facets);assertFalse(old in next.facets)
        assertTrue(material in next.facets)
        assertEquals(prior.cohort,next.cohort);assertEquals(prior.context,next.context)
        val obsoletePublisher=observed.copy(facets=listOf(old))
        assertEquals(next,u.replaceRetainedFields(next,obsoletePublisher,emptySet()))
        // A genuine removal of the formerly owned field leaves other types
        // intact; a non-authoritative alias cannot create a contradiction
        // when a current source exclusively owns that field.
        val removed=u.replaceRetainedFields(next,observed.copy(facets=emptyList()),setOf("subject" to "character"))
        assertEquals(listOf(material),removed.facets)
        assertTrue(u.dependencyTerms(prior).any{it.contains("wrong")})
        assertFalse(u.dependencyTerms(next).any{it.contains("wrong")})
        assertTrue(u.dependencyTerms(next).any{it.contains("correct")})
    }
    @Test fun staleQueryCannotResurrectRemovedIdentityOrRevokedRepresentation(){
        val observed=NexusPersonalUnderstanding.Facet("observed","tag","independent-source")
        val established=prior.copy(facets=listOf(material,observed))
        val revoked=NexusPersonalUnderstanding.Representation("native","v1",exact.removePrefix("sha:"),
            listOf(0.1,0.2),"old")
        val stale=prior.copy(representations=listOf(revoked),context=mapOf("project" to "new-scene"))
        val actual=u.currentDescriptor(established,stale)
        assertFalse(old in actual.facets)
        assertTrue(observed in actual.facets)
        assertTrue(actual.representations.isEmpty())
        assertEquals("new-scene",actual.context["project"])
    }
    @Test fun unresolvedDomainCannotReplaceKnownOwnerJudgmentScope(){
        val unresolved=prior.copy(domain="Library",facets=emptyList(),context=emptyMap())
        assertEquals(prior,u.replaceRetainedFields(prior,unresolved,setOf("subject" to "character")))
    }
}
