package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusWritingCreativeTest {
    private val p=NexusCorpusProtocol
    @Test fun genresAreIndependentAndOpenEnded(){
        val request=NexusWritingCreative.Request(NexusWritingCreative.Kind.NOVEL,NexusWritingCreative.genres("fantasy, comedy, Fantasy,custom genre"),"A lost city",2,emptyList())
        assertEquals(listOf("fantasy","comedy","custom genre"),request.genres)
        assertEquals(request,NexusWritingCreative.Request.read(request.wire()))
        assertTrue(request.brief().contains("fantasy, comedy, custom genre"))
        assertFalse(request.wire().has("scores"))
        assertEquals("Genres: fantasy",NexusWritingCreative.Request(NexusWritingCreative.Kind.NOVEL,listOf("fantasy"),"",2,emptyList()).brief().lines().last())
        assertEquals(setOf("light-novel","lyrics","game-script"),NexusWritingCreative.Kind.entries.map{it.wire}.toSet())
    }
    @Test fun outlineIsAnActualLiteralNotAnInventedScore(){
        fun row(text:String)=NexusWritingCreative.Outline(text,"a".repeat(64),"b".repeat(64),p.digest(text),true)
        val request=NexusWritingCreative.Request(NexusWritingCreative.Kind.GAME,listOf("mystery"),"A detective",2,emptyList())
        val opening=row("The witness notices a broken lock.")
        val next=row("The detective questions the witness.")
        assertEquals(opening,NexusWritingCreative.Outline.read(opening.wire()))
        assertTrue(NexusWritingCreative.productionBrief(request,listOf(opening,next)).endsWith(opening.literal))
        try{NexusWritingCreative.Outline.read(opening.wire().put("literal","Changed"));fail("Content must match the actual receipt")}
        catch(_:IllegalArgumentException){}
    }
    @Test fun singleLyricDocumentDoesNotRequireArtificialContinuation(){
        val request=NexusWritingCreative.Request(NexusWritingCreative.Kind.LYRICS,emptyList(),"A song about winter",1,emptyList())
        assertEquals(request.opening(),NexusWritingCreative.productionBrief(request,emptyList()))
        assertTrue(request.brief().contains("output words only"))
    }
}
