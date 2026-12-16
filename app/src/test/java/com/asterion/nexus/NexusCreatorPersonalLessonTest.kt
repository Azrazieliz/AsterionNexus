package com.asterion.nexus

import com.asterion.nexus.NexusCreatorPersonalLesson.Basis
import com.asterion.nexus.NexusCreatorPersonalLesson.Point
import com.asterion.nexus.NexusCreatorPersonalLesson.Recipe
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** Fixture data only. These checks do not measure, train or issue Creator. */
class NexusCreatorPersonalLessonTest {
    private val p=NexusCorpusProtocol
    private val personal=NexusCreatorPersonalLesson
    private val r=Recipe(List(5){p.digest("address-$it")},List(5){p.digest("root-$it")},p.digest("reserve"),
        24,18,listOf(Point(1,1),Point(5,2),Point(6,4),Point(11,7)),24,40,44100,Basis.PREVIOUS,
        "ball","Trace its bounce","Ball at left","Tap","Moves right",123456,128L shl 20,p.digest("origin"))
    private val frames=List(4){i->IntArray(64){-0x1000000 or ((i+1) shl 16) or it}}
    private val audio=ByteArray(NexusCreatorIntake.bytes(1))

    @Test fun motionAndColourPlanesBelongToTheOwnersPreciseMark() {
        assertEquals(r,Recipe.read(r.wire()))
        assertEquals(listOf(Point(4,1),Point(1,2),Point(5,3)),r.movement())
        assertEquals(Point(10,6),r.copy(basis=Basis.START).movement().last())
        val positions=JSONObject(r.geometry()).getJSONArray("fields")
        assertEquals(64,positions.length())
        assertEquals(11,positions.getInt(48))
        val video=ByteBuffer.wrap(personal.planes(frames)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals((2/127.5-1.0).toFloat(),video.getFloat(64*4),0f)
        assertEquals((63/127.5-1.0).toFloat(),video.getFloat((2*256+63)*4),0f)
        assertEquals(1f,video.getFloat(3*256*4),0f)
        assertTrue(runCatching { personal.planes(frames.drop(1)) }.isFailure)
    }

    @Test fun teacherMustPassTheExistingSignedThirteenRootIntakeWithoutASecondTrustPath() {
        val keys=KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val owner=NexusCreatorIntake.hash(keys.public.encoded)
        val lesson=personal.prepare(r,frames,audio,owner)
        val proof=Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private); update(p.utf8(lesson.signed)); sign()
        }
        val bytes=lesson.envelope(keys.public.encoded,proof)
        val approval=NexusCreatorApproval.read(bytes,owner,r.start)
        assertEquals(1,approval.heldCount)
        assertEquals(13,approval.roots.values.distinct().size)
        assertFalse(r.reserved in approval.roots.values)
        assertTrue(approval.teachingLineage.containsAll(approval.roots.values))
        assertTrue(approval.teachingLineage.containsAll(r.roots))
        assertEquals(setOf(r.reserved),approval.heldLineage)
        assertFalse(r.reserved in approval.teachingLineage)
        val pin=NexusCreatorIntake.inspect(lesson.media,approval)
        assertEquals("K06",pin.derivative)
        val induction=JSONObject(approval.lessons.getValue("operator-induction"))
        val family=induction.getJSONObject("induction").getJSONArray("family")
        val count=p.utf8(induction.getString("answer")).size+1
        assertEquals(NexusCreatorOperator.observedSubtractionFamily(),family.getInt(count-1))
        assertEquals(-100,family.getInt(count))
        assertTrue(runCatching { NexusCreatorApproval.read(bytes,p.digest("different owner"),r.start) }.isFailure)
        assertTrue(runCatching { NexusCreatorApproval.read(bytes,owner,r.end) }.isFailure)
        val other=personal.prepare(r.copy(basis=Basis.START),frames,audio,owner)
        assertTrue(runCatching { NexusCreatorApproval.read(other.envelope(keys.public.encoded,proof),owner,r.start) }.isFailure)
    }

    @Test fun rejectsReusedReserveSilentFramesAndMisleadingPointShapes() {
        assertTrue(runCatching { r.copy(reserved=r.roots.first()) }.isFailure)
        assertTrue(runCatching { r.copy(points=List(4){Point(2,2)}) }.isFailure)
        assertTrue(runCatching { r.copy(fps=0) }.isFailure)
        assertTrue(runCatching { r.copy(roots=r.roots.drop(1)+r.roots.last()) }.isFailure)
        assertTrue(runCatching { Recipe.read(r.wire().put("approved",true)) }.isFailure)
    }

    @Test fun visibleMotionNoteLimitsAreTheSignedUtf8Limits() {
        val mark=NexusCreatorPersonalLesson.Note.MARK
        val valid="猫".repeat(4)+"ab"
        assertNull(mark.problem(valid))
        assertEquals(valid,r.copy(marker=valid).marker)
        for(rejected in listOf(valid+"c","a\tb","a\u200Db")){
            assertNotNull(mark.problem(rejected))
            assertTrue(runCatching{r.copy(marker=rejected)}.isFailure)
        }
        assertNotNull(NexusCreatorPersonalLesson.Note.REQUEST.problem("x".repeat(91)))
        assertNull(NexusCreatorPersonalLesson.Note.IMAGE.problem("x".repeat(150)))
    }
}
