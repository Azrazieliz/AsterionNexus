package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusOriginalInstrumentalFormTest {
    @Test fun independentlyAuthoredVariableSectionClockAndRoleScope(){
        val literal="""Form section: 2 | anticipation
Part direction: foreground | gradual entrance
Part direction: background | remain sparse
Form section: 5 | decisive contrast
Part direction: foreground | develop
Part direction: background | answer independently"""
        val roles=listOf("foreground","background")
        val form=checkNotNull(NexusOriginalInstrumentalForm.parse(literal,roles,7))
        val ends=form.ends(48000,120,4,7,672000)
        assertArrayEquals(longArrayOf(192000,672000),ends)
        val q=form.context(0,1,ends,48000,emptyList())
        assertEquals("develop",q.getString("roleIntention"))
        assertEquals("decisive contrast",q.getString("sharedIntention"))
        assertTrue(NexusCorpusProtocol.same(form.wire(),NexusOriginalInstrumentalForm.read(form.wire(),roles,7).wire()))
        assertNull(NexusOriginalInstrumentalForm.parse(literal.replace("Part direction: background | remain sparse",""),roles,7))
        assertNull(NexusOriginalInstrumentalForm.parse(literal,roles,6))
    }
}
