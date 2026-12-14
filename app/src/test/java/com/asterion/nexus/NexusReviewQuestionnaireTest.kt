package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusReviewQuestionnaireTest {
    private val request=mapOf("family" to "held-work","request" to "user instruction","brief" to "approved instruction","after" to "after.png")
    private val facts=mapOf("premise" to "p","argument" to "a","statement" to "s","label" to "unknown")
    @Test fun everyScopedEntryRequiresDirectUserInput(){
        for(n in 1..9){
            val form=NexusReviewQuestionnaire("E0"+n,false)
            for(mode in form.variants)assertTrue(runCatching{form.encode(mode,emptyMap())}.isFailure)
        }
        val relation=NexusReviewQuestionnaire("E07",false)
        assertTrue(runCatching{relation.encode("Statement",request+(facts-"label"))}.isFailure)
        assertTrue(runCatching{relation.encode("Statement",request+facts+("premise" to "one\ttwo"))}.isFailure)
        assertEquals(listOf("held-work","p","a","s","unknown"),relation.encode("Statement",request+facts))
    }
    @Test fun originalAndCorrectedFramesNeverSwap(){
        for(profile in listOf("E01","E02")){
            val editor=NexusReviewQuestionnaire(profile,true)
            val fields=request+mapOf("width" to "1536","height" to "1024","before" to "before.png",
                "region" to "gate","left" to "4","top" to "10","right" to "600","bottom" to "270")
            assertEquals(listOf("1536 1024","before.png","gate","4 10 600 270","after.png"),
                editor.encode("Protect a rectangle",fields).drop(3))
            assertTrue(runCatching{editor.encode("Protect a rectangle",fields-"before")}.isFailure)
        }
    }
    @Test fun voiceControlsAndIndependentAnswersRemainSeparate(){
        val editor=NexusReviewQuestionnaire("E06",true)
        val voice=request+mapOf("expected" to "1 4","after" to "voice.wav","foil" to "different",
            "alternate" to "1 7","start" to "2","end" to "802","foilStart" to "10","foilEnd" to "782","rival" to "foil.wav")
        assertEquals(listOf("","","1 4","different","1 7","2 802","10 782","foil.wav","voice.wav"),editor.encode("Automatic speech",voice).drop(3))
        assertTrue(runCatching{editor.encode("Automatic speech",voice-"rival")}.isFailure)
        assertTrue(runCatching{editor.encode("Automatic speech",voice+("rival" to "voice.wav"))}.isFailure)
        assertTrue(runCatching{editor.encode("Automatic speech",voice+("alternate" to "1 4"))}.isFailure)
        assertTrue(runCatching{editor.encode("Automatic speech",voice+("alternate" to "5 7"))}.isFailure)
        assertTrue(runCatching{editor.encode("Automatic speech",voice+("foilStart" to "782"))}.isFailure)
        assertTrue(runCatching{editor.encode("Speech",voice)}.isFailure)
        val song=voice+mapOf("supply" to "1 4","pitch" to "100 200","samples" to "16 32")
        assertEquals("100/16 200/32",editor.encode("Singing",song)[4])
        assertTrue(runCatching{editor.encode("Singing",song+("samples" to "16"))}.isFailure)
    }
    @Test fun conditionsUseCanonicalScoresAndGeometry(){
        val simple=request+mapOf("construction" to "open","width" to "2","height" to "1","depth" to "3")
        assertEquals("2 1 3",NexusReviewQuestionnaire("E03",false).encode("Geometry",simple).last())
        val rig=NexusReviewQuestionnaire("E03",true)
        val geometry=request+mapOf("construction" to "open","referenceJoint" to "hinge","producedJoint" to "pivot-1",
            "axis" to "Y","degrees" to "33.5","cells" to "257","after" to "held.glb")
        assertEquals(listOf("open","hinge","pivot-1","Y","33.5","257","held.glb"),rig.encode("Geometry",geometry).drop(3))
        assertTrue(runCatching{rig.encode("Geometry",simple)}.isFailure)
        assertTrue(runCatching{rig.encode("Geometry",geometry+("degrees" to "0"))}.isFailure)
        assertTrue(runCatching{rig.encode("Geometry",geometry+("axis" to "XY"))}.isFailure)
        assertTrue(runCatching{rig.encode("Geometry",geometry-"after")}.isFailure)
        val arrange=request+mapOf("score" to "Blue\nRose|Leaf\nBlue","bpm" to "120","beats" to "4","bars" to "1","after" to "score.wav")
        assertEquals(listOf("Blue / Rose|Leaf / Blue","120x4x1","score.wav"),
            NexusReviewQuestionnaire("E05",true).encode("Reprise",arrange).drop(3))
        assertTrue(runCatching{NexusReviewQuestionnaire("E05",true).encode("Development",arrange)}.isFailure)
    }
    @Test fun knowledgeAndLocalizationRequireExplicitKindsAndObservations(){
        val identification=NexusReviewQuestionnaire("E08",false)
        assertEquals("mask 01/00",identification.encode("Mask",request+("mask" to "01\n00"))[2])
        assertEquals("absent",identification.encode("Absent",request)[2])
        assertTrue(runCatching{identification.encode("Mask",request)}.isFailure)
        val knowledge=request+mapOf("kind" to "K03","operator" to "less","path" to "a","other" to "b")
        assertEquals("a=@less b",NexusReviewQuestionnaire("E09",false).encode("Knowledge facts",knowledge).last())
        val path=request+mapOf("fps" to "24","path" to "0.2 0.0\n0.1 0.1")
        assertEquals("path 0.2 0.0 / 0.1 0.1",NexusReviewQuestionnaire("E04",false).encode("Frame path",path).last())
    }
}
