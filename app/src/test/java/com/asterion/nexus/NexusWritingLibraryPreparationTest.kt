package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

class NexusWritingLibraryPreparationTest {
    private val wire=NexusWholeLibraryWire
    private val intake=NexusWritingLibraryPreparation

    private fun read(raw:ByteArray,expected:String,count:Int) =
        intake.literalWindows(raw.size.toLong(),expected,count,{}) { at,out,offset,size ->
            if(at==raw.size.toLong())0 else {
                val n=minOf(raw.size-at.toInt(),size,7) // Split multi-byte sequences between reads.
                System.arraycopy(raw,at.toInt(),out,offset,n)
                n
            }
        }

    @Test fun exactStreamProducesTheExistingLiteralContinuationWithoutRoleLabels() {
        val raw=("Étude 🎨 was revised, but the factual explanation stays.\n".repeat(2400)).toByteArray(Charsets.UTF_8)
        val count=3
        val checked=read(raw,wire.digest(raw),count)
        val expected=ArrayList<Pair<List<Number>,List<Number>>>()
        NexusCreatorExamples.text(raw,structured=false,count=count) { before,after -> expected.add(before to after) }
        assertEquals(count,checked.size)
        val actual=checked.map { sample ->
            var row:Pair<List<Number>,List<Number>>?=null
            sample.emit { before,after -> row=before to after }
            checkNotNull(row)
        }
        assertEquals(expected,actual)
        assertEquals(0L,checked.first().offset)
        assertEquals(raw.size-29L,checked.last().offset)
        assertTrue(actual.flatMap { it.first+it.second }.all { it.toInt() in 8..263 })
    }

    @Test fun theCompleteOriginalMustBeUnchangedEvenAfterAllSamplesHaveBeenSeen() {
        val raw=("The small original sentence remains part of a longer note. ".repeat(30)).toByteArray()
        val changed=raw.copyOf().apply { this[lastIndex]='!'.code.toByte() }
        assertThrows(NexusWritingLibraryPreparation.InvalidOriginal::class.java) {
            read(changed,wire.digest(raw),1)
        }
        val invalid=raw.copyOf().apply { this[lastIndex]=0xc3.toByte() }
        assertThrows(NexusWritingLibraryPreparation.InvalidOriginal::class.java) {
            read(invalid,wire.digest(invalid),1)
        }
    }

    private fun ec()=KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"));generateKeyPair()
    }
    private fun ed()=KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private fun sign(name:String,key:KeyPair,body:ByteArray)=Signature.getInstance(name).run {
        initSign(key.private);update(body);sign()
    }
    private fun row(i:Long):NexusWholeLibraryWire.Source {
        val location=i*2
        val sha=i.toString(16).padStart(64,'a')
        return NexusWholeLibraryWire.Source(i,NexusLibraryLearningApproval.Pin(
            location,sha,128,"text/plain","registered:2:"+location+":"+sha),"Neutral text "+i)
    }

    @Test fun wholeRosterMembershipAndIndependentPassageClearanceAreBothRequired() {
        val id="95422edc-2706-4bfc-a4da-616a79b01725"
        val rows=(1L..65L).map(::row).chunked(wire.PAGE_SIZE)
        val zero=wire.leaf(id,0,rows[0]);val one=wire.leaf(id,1,rows[1])
        val owner=ec();val evaluator=ed();val issue=1760000000000L
        val scope=NexusWritingLibraryAuthority.Scope(id,"1".repeat(64),140,65,wire.parent(zero,one),
            "2".repeat(64),wire.digest(owner.public.encoded),wire.digest(evaluator.public.encoded),
            128L shl 20,issue,issue+300_000L)
        val approved=NexusWritingLibraryAuthority.Approved.authenticate(scope,
            sign("SHA256withECDSA",owner,scope.body()),owner.public,evaluator.public,issue)
        val witness=listOf(NexusWholeLibraryWire.Sibling(0,0,zero))
        val exact=approved.member(1,rows[1],witness,65,issue)
        val permit=NexusWritingLibraryAuthority.Clearance(approved.address,scope.partitionSha256,65,
            exact.source.pin.locationId,exact.source.pin.sha256,issue+120_000L,listOf("c".repeat(64)))
        val independent=sign("Ed25519",evaluator,permit.body())
        assertEquals(permit.windowSha256,approved.clear(exact,permit,independent,issue).windowSha256)
        assertThrows(IllegalArgumentException::class.java) {
            approved.clear(exact,permit,sign("Ed25519",ed(),permit.body()),issue)
        }
        assertThrows(IllegalArgumentException::class.java) {
            approved.clear(exact,permit,independent,permit.expiresAt)
        }
        assertThrows(IllegalArgumentException::class.java) {
            approved.member(1,rows[1].map { it.copy(displayName="A different original") },witness,65,issue)
        }
        assertThrows(IllegalArgumentException::class.java) {
            approved.clear(exact,permit.copy(partitionSha256="3".repeat(64)),independent,issue)
        }
    }
}
