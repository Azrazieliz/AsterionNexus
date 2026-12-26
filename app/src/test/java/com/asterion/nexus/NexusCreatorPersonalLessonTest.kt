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

    @Test fun largeLocallyAdmittedConstructorEnvelopeIsNotTruncated(){
        val assets=listOf(java.io.File("src/main/assets/asterion"),java.io.File("app/src/main/assets/asterion")).first{it.isDirectory}
        val bank=JSONObject(java.io.File(assets,"creator-construction-pairs-v1.json").readText())
        val pair=bank.getJSONArray("construction").getJSONObject(0).getJSONObject("pair")
        val context=pair.getJSONObject("context")
        context.put("largeAuthoredFixture","x".repeat(300_000))
        val exact=pair.toString()
        val training=NexusCreatorFullPair.wrap(exact,p.digest(exact),p.digest("large-work"),p.digest("large-receipt"))
        val keys=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
        val owner=NexusCreatorIntake.hash(keys.public.encoded)
        val lesson=personal.prepare(r,frames,audio,owner,true,training)
        val proof=Signature.getInstance("SHA256withECDSA").run{initSign(keys.private);update(p.utf8(lesson.signed));sign()}
        val envelope=lesson.envelope(keys.public.encoded,proof)
        assertTrue(envelope.size>NexusCreatorApproval.MAX_BYTES)
        assertTrue(runCatching{NexusCreatorApproval.read(envelope,owner,r.start)}.isFailure)
        val admitted=NexusCreatorApproval.read(envelope,owner,r.start,1 shl 20)
        val retained=JSONObject(admitted.lessons.getValue("native-construction"))
        assertEquals(context.getString("largeAuthoredFixture"),JSONObject(retained.getString("brief")).getString("largeAuthoredFixture"))
        assertTrue(runCatching{NexusCreatorApproval.read(envelope,p.digest("other key"),r.start,1 shl 20)}.isFailure)
    }

    @Test fun fullConstructorPairEntersTheActualSignedEightRoleRequestWithoutHostTokens() {
        val assets=listOf(java.io.File("src/main/assets/asterion"),java.io.File("app/src/main/assets/asterion")).first{it.isDirectory}
        val bank=kotlinx.serialization.json.Json.parseToJsonElement(java.io.File(assets,"creator-construction-pairs-v1.json").readText())
            as kotlinx.serialization.json.JsonObject
        val rows=bank.getValue("construction") as kotlinx.serialization.json.JsonArray
        val original=(rows.first() as kotlinx.serialization.json.JsonObject).getValue("pair").toString()
        val pair=NexusCreatorFullPair.wrap(original,p.digest(original),p.digest("author-work"),p.digest("author-receipt"))
        val keys=KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val owner=NexusCreatorIntake.hash(keys.public.encoded)
        val lesson=personal.prepare(r,frames,audio,owner,analyticLaboratory=true,fullPair=pair)
        val proof=Signature.getInstance("SHA256withECDSA").run{initSign(keys.private);update(p.utf8(lesson.signed));sign()}
        val approval=NexusCreatorApproval.read(lesson.envelope(keys.public.encoded,proof),owner,r.start)
        assertTrue(p.digest(original) in approval.teachingLineage)
        assertTrue(p.digest("author-work") in approval.teachingLineage)
        val pin=NexusCreatorIntake.inspect(lesson.media,approval)
        assertEquals("K02",pin.derivative)
        val request=NexusCreatorIntake.request(java.io.File(assets,"creator-graphs-v1.json").readBytes(),lesson.media,approval,pin)
        val page=request.getJSONArray("samples").getJSONObject(0)
        assertEquals(0,page.getJSONObject("fields").length())
        val raw=JSONObject(approval.lessons.getValue("native-construction"))
        assertEquals("asterion.creator-full-construction-lesson/2",raw.getString("schema"))
        val parsed=kotlinx.serialization.json.Json.parseToJsonElement(original) as kotlinx.serialization.json.JsonObject
        assertEquals(parsed.getValue("context"),kotlinx.serialization.json.Json.parseToJsonElement(raw.getString("brief")))
        assertEquals(parsed.getValue("tree"),kotlinx.serialization.json.Json.parseToJsonElement(raw.getString("answer")))
        assertEquals(8,request.getJSONArray("samples").length())
        assertEquals(9,request.getJSONObject("proposal").getJSONObject("acquisition").getJSONArray("stages").getJSONObject(0).getInt("weight"))
        assertEquals(listOf(9,1,1,1,0,0,0,0),NexusFullAcquisition.schedule(listOf(9,1,1,1,1,1,1,1),12).counts)
        assertEquals(listOf(9,1,1,1,1,1,1,1),NexusFullAcquisition.schedule(listOf(9,1,1,1,1,1,1,1),16).counts)
        NexusFullAcquisition.admit(request,checkNotNull(NexusFullAcquisition.route("E09")),pin.job,false,pin.binding)
        val largerAsset=java.io.File(assets,"creator-graphs-v3.json").readBytes()
        assertTrue(runCatching{NexusCreatorIntake.request(largerAsset,lesson.media,approval,pin)}.isFailure)
        // A new local laboratory authorization signs the actual graph hash.
        val wideLesson=personal.prepare(r,frames,audio,owner,true,pair,NexusCreatorIntake.Graph.SEMANTIC)
        val wideProof=Signature.getInstance("SHA256withECDSA").run{initSign(keys.private);update(p.utf8(wideLesson.signed));sign()}
        val wideApproval=NexusCreatorApproval.read(wideLesson.envelope(keys.public.encoded,wideProof),owner,r.start)
        val widePin=NexusCreatorIntake.inspect(wideLesson.media,wideApproval)
        val larger=NexusCreatorIntake.request(largerAsset,wideLesson.media,wideApproval,widePin)
        NexusFullAcquisition.admit(larger,checkNotNull(NexusFullAcquisition.route("E09")),widePin.job,false,widePin.binding)
        val source=larger.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        assertEquals(32,source.getJSONObject("ownedArchitecture").getInt("width"))
        assertEquals(3,source.getJSONObject("ownedArchitecture").getInt("depth"))
        assertEquals(4,source.getJSONObject("ownedArchitecture").getInt("heads"))
        assertEquals(4,source.getJSONObject("creatorProfile").getInt("induction_obligation_width"))
        assertEquals(NexusCreatorIntake.Graph.SEMANTIC.id,source.getJSONObject("creatorProfile").getString("id"))
        val largerAuthority=larger.getJSONObject("authority")
        val allowed=16_000_000_000L+64L*largerAuthority.getLong("maximumStorageBytes")
        NexusLearningExperiment.bind(larger,null)
        assertEquals(allowed,largerAuthority.getLong("maximumSliceWork"))
        NexusFullAcquisition.admit(larger,checkNotNull(NexusFullAcquisition.route("E09")),widePin.job,false,widePin.binding)
        assertEquals(request.getJSONArray("samples").toString(),larger.getJSONArray("samples").toString())
        assertEquals(NexusCreatorIntake.Graph.LEGACY,NexusCreatorIntake.Graph.frozen(JSONObject()))
        assertEquals(NexusCreatorIntake.Graph.SEMANTIC,NexusCreatorIntake.Graph.frozen(JSONObject().put("graphProfile",NexusCreatorIntake.Graph.SEMANTIC.id)))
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
    @Test fun fullConstructionExercisePrefersNewWorkWithoutTrainingOnSealedPopulation(){
        val assets=java.io.File("src/main/assets/asterion").takeIf{it.isDirectory}?:java.io.File("app/src/main/assets/asterion")
        val bank=kotlinx.serialization.json.Json.parseToJsonElement(java.io.File(assets,"creator-construction-pairs-v1.json").readText()) as kotlinx.serialization.json.JsonObject
        val first=NexusCreatorFullPair.exercise(bank,"stable-job",false)
        val firstPin=first.getString("sourceSha256")
        val second=NexusCreatorFullPair.exercise(bank,"stable-job",false,setOf(firstPin))
        assertNotEquals(firstPin,second.getString("sourceSha256"))
        assertNotEquals(first.getString("workSha256"),second.getString("workSha256"))
        val held=NexusCreatorFullPair.exercise(bank,"stable-job",true,setOf(firstPin,second.getString("sourceSha256")))
        assertNotEquals(held.getString("sourceSha256"),firstPin)
        assertNotEquals(held.getString("sourceSha256"),second.getString("sourceSha256"))
        assertNotEquals(held.getString("workSha256"),first.getString("workSha256"))
        assertNotEquals(held.getString("workSha256"),second.getString("workSha256"))
    }
    @Test fun allSixDomainConstructionPairsShareOneSignedAcquisitionWithoutHostTokens(){
        val assets=listOf(java.io.File("src/main/assets/asterion"),java.io.File("app/src/main/assets/asterion")).first{it.isDirectory}
        val bank=kotlinx.serialization.json.Json.parseToJsonElement(java.io.File(assets,"creator-construction-pairs-v1.json").readText()) as kotlinx.serialization.json.JsonObject
        val train=NexusCreatorFullPair.curriculum(bank,"six-domain-lab",false)
        val held=NexusCreatorFullPair.curriculum(bank,"six-domain-lab",true)
        val training=NexusCreatorFullPair.rows(train);val evaluation=NexusCreatorFullPair.rows(held)
        assertEquals(6,training.size);assertEquals(6,evaluation.size)
        assertTrue(NexusCreatorFullPair.learnedSources(train).intersect(NexusCreatorFullPair.learnedSources(held)).isEmpty())
        fun domains(rows:List<JSONObject>)=rows.map{row->
            val pair=kotlinx.serialization.json.Json.parseToJsonElement(row.getString("pair")) as kotlinx.serialization.json.JsonObject
            ((pair.getValue("tree") as kotlinx.serialization.json.JsonObject).getValue("derivative") as kotlinx.serialization.json.JsonPrimitive).content
        }
        assertEquals(NexusCreatorFullPair.profiles.toSet(),domains(training).toSet())
        assertEquals(domains(training),domains(evaluation))
        assertTrue(NexusCreatorFullPair.remainingAuthored(bank,NexusCreatorFullPair.learnedSources(train)))
        val next=NexusCreatorFullPair.curriculum(bank,"six-domain-lab",false,
            NexusCreatorFullPair.learnedSources(train),training)
        assertFalse(NexusCreatorFullPair.remainingAuthored(bank,NexusCreatorFullPair.learnedSources(train)+NexusCreatorFullPair.learnedSources(next)))
        assertEquals(domains(training),domains(NexusCreatorFullPair.rows(next)))
        assertTrue(NexusCreatorFullPair.learnedSources(train).intersect(NexusCreatorFullPair.learnedSources(next)).isEmpty())
        assertTrue(NexusCreatorFullPair.learnedSources(held).intersect(NexusCreatorFullPair.learnedSources(next)).isEmpty())
        val keys=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
        val owner=NexusCreatorIntake.hash(keys.public.encoded)
        val lesson=personal.prepare(r,frames,audio,owner,true,train,NexusCreatorIntake.Graph.SEMANTIC)
        val proof=Signature.getInstance("SHA256withECDSA").run{initSign(keys.private);update(p.utf8(lesson.signed));sign()}
        val approval=NexusCreatorApproval.read(lesson.envelope(keys.public.encoded,proof),owner,r.start)
        assertTrue(NexusCreatorFullPair.learnedSources(train).all{it in approval.teachingLineage})
        val pin=NexusCreatorIntake.inspect(lesson.media,approval);assertEquals("K01-K06",pin.derivative)
        val request=NexusCreatorIntake.request(java.io.File(assets,"creator-graphs-v3.json").readBytes(),lesson.media,approval,pin)
        val route=checkNotNull(NexusFullAcquisition.route("E09"))
        assertEquals(listOf(6,1,1,1,1,1,1,1),NexusFullAcquisition.sampleCounts(request,route))
        assertEquals(13,request.getJSONArray("samples").length())
        val samples=request.getJSONArray("samples")
        for(i in 0 until 6){
            val row=samples.getJSONObject(i)
            assertEquals("stage-0",row.getString("stage"))
            assertEquals(1,row.getJSONObject("fields").length())
            assertEquals(i,row.getJSONObject("fields").getInt("constructorOrdinal"))
        }
        NexusFullAcquisition.admit(request,route,pin.job,false,pin.binding)
    }
}
