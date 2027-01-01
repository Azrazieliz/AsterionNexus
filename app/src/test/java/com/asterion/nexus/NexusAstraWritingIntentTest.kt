package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAstraWritingIntentTest {
    private val id="00000000-0000-0000-0000-000000000001"
    private val prior=NexusWritingSequence.Parent("00000000-0000-0000-0000-000000000002","output-0.txt",41,"a".repeat(64))

    @Test fun exactContinuityAndCreativeIdentityAreRetainedWithoutWritingExtentInput(){
        val draft=NexusAstraWritingPlanning.Draft(id,NexusWritingCreative.Kind.DIALOGUE,listOf("Fantasy"),emptyList(),prior)
        assertEquals(draft,NexusAstraWritingPlanning.Draft.read(draft.wire()))
        assertFalse(draft.wire().has("sections"))
        assertFalse(draft.wire().has("idea"))
        val request=NexusWritingCreative.Request(draft.kind,draft.genres,"星の対話\nOriginal premise",3,draft.sources,
            draft.id,"星の対話",draft.prior)
        assertEquals(request,NexusWritingCreative.Request.read(request.wire()))
        assertNotEquals(NexusCorpusProtocol.digest(request.wire()),NexusCorpusProtocol.digest(request.copy(continuity=prior.copy(sha="b".repeat(64))).wire()))
        assertNotEquals(NexusCorpusProtocol.digest(request.wire()),NexusCorpusProtocol.digest(request.copy(creation=prior.id).wire()))
        assertFalse(request.brief().contains("English",ignoreCase=true))
    }
    @Test fun legacyCreativeRequestWireIsNotRewritten(){
        val legacy=NexusWritingCreative.Request(NexusWritingCreative.Kind.NOVEL,emptyList(),"A prior idea",2,emptyList())
        val wire=legacy.wire()
        assertFalse(wire.has("creation"));assertFalse(wire.has("authoredTitle"));assertFalse(wire.has("continuity"))
        assertEquals(NexusCorpusProtocol.canonical(wire),NexusCorpusProtocol.canonical(NexusWritingCreative.Request.read(wire).wire()))
    }
    @Test fun fileCreatorHumanRosterNeverIncludesIdentification(){
        assertEquals(listOf("K01","K02","K03","K04","K05","K06"),NexusAstraCreatorChoices.choices("Knowledge"))
        assertEquals(listOf("E01","E02","E03","E04","E05","E06","E07","E09"),NexusAstraCreatorChoices.choices("Executable"))
        assertEquals("Character.asterion",NexusAstraCreatorChoices.filename("K01"))
        assertEquals("Writing.asterion",NexusAstraCreatorChoices.filename("E07"))
    }
}
