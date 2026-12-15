package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAnimationReviewTest {
    private val camera="48 ease 0 0 1 0 0 0 80 > 0 0 1 0 0 0 60"

    @Test fun firstCameraEditUsesTheOrdinaryShotContractAndCannotOverwriteKeys(){
        val expected=NexusAnimationReview.shots("lean closer",camera).single()
        val original=expected.copy(from=E04Shot.neutral,to=E04Shot.neutral)
        assertEquals(expected,original.zoomIn(true))
        assertEquals(expected.copy(from=expected.to,to=expected.from),original.zoomIn(false))
        assertFalse(expected.canSetZoom())
        assertFalse(original.copy(cameraKeys=listOf(E04CameraKey(3,original.from))).canSetZoom())
        assertFalse(original.copy(frames=1).canSetZoom())
    }

    @Test fun directMotionAndCutsHaveSeparateScopes() {
        assertTrue(NexusAnimationReview.shots("single","window").isEmpty())
        val shots=NexusAnimationReview.shots("turn / return","$camera; $camera")
        assertEquals("cuts",NexusAnimationReview.condition(shots.size))
        assertEquals("return",shots.last().instruction)
        assertNotEquals(shots.first().id,shots.last().id)
        assertEquals(shots,NexusAnimationReview.shots("turn / return","$camera; $camera"))
    }

    @Test fun theGuidedFormRequiresDisclosureAndStillSealsInteriorFrames(){
        val form=NexusReviewQuestionnaire("E04",true)
        val fields=mapOf("family" to "new","request" to "request","brief" to "turn","fps" to "24","frames" to "72","after" to "time.apng")
        val control=NexusAnimationReview
        assertTrue(runCatching{form.encode(control.PAIR,fields)}.isFailure)
        val row=form.encode(control.PAIR,fields+("disclosure" to control.PUBLIC))
        assertEquals("share-endpoint-drawings 72",row[4])
        assertEquals("time.apng",row.last())
        val shot=control.shots(row[2],row[4]).single()
        assertEquals(E04Shot.neutral,shot.from)
        assertEquals(shot.from,shot.to)
        assertTrue(runCatching{control.shots("A / B",row[4])}.isFailure)
    }

    @Test fun twoDrawingsNeverAuthorizeOtherShotControls(){
        val uuid="ec16ff62-da2b-491f-b58d-e8b947969a02"
        val pin=NexusPrivateReviewSource.Binding("integrated","1".repeat(64),uuid,"E04","2".repeat(64),"1".repeat(64),201)
        val first=E04Artwork("E01",uuid,"output-0.png",400L,"3".repeat(64),uuid,"4".repeat(64),"5".repeat(64))
        val last=first.copy(sha="6".repeat(64))
        val shot=E04Shot(instruction="turn",keyIn=first,keyOut=last)
        val take=E04Take("project",name="interval",seed="0",shots=listOf(shot))
        val gate=NexusDirectorReview
        assertTrue(gate.bracket(pin,take))
        assertNotNull(gate.gate(pin,take))
        for(next in listOf(shot.copy(keyOut=first),shot.copy(keyOut=null),shot.copy(ease=false),shot.copy(transport=E04Transport(70)),
            shot.copy(drawings=listOf(E04Drawing(2,first))),shot.copy(to=E04Shot.neutral.dropLast(1)+80.0))){
            assertFalse(gate.bracket(pin,take.copy(shots=listOf(next))))
        }
        assertFalse(gate.bracket(pin,take.copy(reference=first)))
        assertFalse(gate.bracket(pin,take.copy(shotMotion=true)))
        assertFalse(gate.bracket(pin,take.copy(seed="1")))
        assertFalse(gate.bracket(pin,take.copy(recall=0.35)))
        assertFalse(gate.bracket(pin,take.copy(shots=listOf(shot,shot))))
    }

    @Test fun fixedCameraOrMissingShotCannotCoverTheDirector() {
        assertTrue(runCatching{NexusAnimationReview.shots("turn",camera.replace("60","80"))}.isFailure)
        assertTrue(runCatching{NexusAnimationReview.shots("turn / return",camera)}.isFailure)
        assertTrue(runCatching{NexusAnimationReview.shots("turn",camera.replace("ease","unknown"))}.isFailure)
    }
}
