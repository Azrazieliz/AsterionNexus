package com.asterion.nexus

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.util.UUID

/**
 * Separate E07 literal study authority. Never interpreted as one of the
 * four supervised Writing lessons, a production interpreter grant, or
 * the visual whole-Library ABI. The public keys are independently trusted
 * device authorities supplied by the future app admission boundary, not
 * keys supplied inside an imported document.
 */
internal object NexusWritingLibraryAuthority {
    const val RECIPE = "nexus-writing-library-literal/1"
    const val PASSAGE_BYTES = 29
    const val MIN_ORIGINAL_BYTES = 32L
    const val MIN_SAMPLES = 1
    const val MAX_SAMPLES = NexusCreatorCurriculum.STEPS
    private val wire=NexusWholeLibraryWire
    private val digest=Regex("[0-9a-f]{64}")
    private val authenticated=Any()
    private fun pin(s:String)=s.also { require(digest.matches(it)&&it.any { digit -> digit!='0' }) }

    data class Scope(
        val id:String, val frontier:String, val highWater:Long,
        val eligibleCount:Long, val rosterRoot:String, val partitionSha256:String,
        val ownerSha256:String, val evaluatorSha256:String, val maximumStorageBytes:Long,
        val approvedAt:Long, val expiresAt:Long
    ) {
        init {
            require(UUID.fromString(id).toString()==id && eligibleCount in 1..highWater && ownerSha256!=evaluatorSha256)
            listOf(frontier,rosterRoot,partitionSha256,ownerSha256,evaluatorSha256).forEach(::pin)
            require(approvedAt>0 && expiresAt>approvedAt && expiresAt-approvedAt<=wire.APPROVAL_WINDOW)
            NexusCreatorSpans.range(maximumStorageBytes)
        }
        fun current(now:Long)=now in approvedAt until expiresAt
        fun body():ByteArray=frame {
            text("nexus.writing-library-owner-consent/1")
            text(RECIPE);text("E07")
            text(id);text(frontier);writeLong(highWater);writeLong(eligibleCount);text(rosterRoot)
            text(partitionSha256);text(ownerSha256);text(evaluatorSha256);writeLong(maximumStorageBytes)
            writeLong(approvedAt);writeLong(expiresAt)
        }
    }

    /** The independent evaluator signs only a negative-evidence clearance:
     * exact excerpts are not protected by its sealed Writing partition.
     * This carries no reserved text, target output, label, or qualification. */
    data class Clearance(
        val scopeSha256:String, val partitionSha256:String, val ordinal:Long, val location:Long,
        val sourceSha256:String, val expiresAt:Long, private val fingerprints:List<String>
    ) {
        val windowSha256:List<String> = java.util.Collections.unmodifiableList(fingerprints.toList())
        init {
            listOf(scopeSha256,partitionSha256,sourceSha256).forEach(::pin)
            require(ordinal>0L && location>0L && expiresAt>0L && windowSha256.size in MIN_SAMPLES..MAX_SAMPLES)
            windowSha256.forEach(::pin)
        }
        fun body():ByteArray=frame {
            text("nexus.writing-library-independent-clearance/1")
            text(RECIPE);text(scopeSha256);text(partitionSha256);writeLong(ordinal);writeLong(location)
            text(sourceSha256);writeLong(expiresAt);writeInt(windowSha256.size);windowSha256.forEach { text(it) }
        }
    }

    class Approved private constructor(val scope:Scope,val address:String,private val evaluator:PublicKey) {
        companion object {
            fun authenticate(scope:Scope,signature:ByteArray,trustedOwner:PublicKey,independentEvaluator:PublicKey,
                             now:Long):Approved {
                val ec=trustedOwner as? ECPublicKey?:throw IllegalArgumentException("Expected a P-256 owner key")
                val fields=ec.params
                // Match the exact named P-256 parameters and DER key type,
                // not only the public key's advertised algorithm string.
                val generator=java.security.AlgorithmParameters.getInstance("EC").apply {
                    init(java.security.spec.ECGenParameterSpec("secp256r1"))
                }.getParameterSpec(java.security.spec.ECParameterSpec::class.java)
                require(fields.curve==generator.curve && fields.generator==generator.generator &&
                    fields.order==generator.order && fields.cofactor==generator.cofactor)
                require(scope.current(now)&&wire.digest(trustedOwner.encoded)==scope.ownerSha256&&
                    wire.digest(independentEvaluator.encoded)==scope.evaluatorSha256)
                val raw=scope.body()
                require(verified("SHA256withECDSA",trustedOwner,raw,signature))
                return Approved(scope,wire.digest(raw),independentEvaluator)
            }
        }

        /** Verify the complete canonical roster leaf before returning one
         * exact row. No text read is needed to authenticate its membership. */
        fun member(pageIndex:Long,rows:List<NexusWholeLibraryWire.Source>,
                   siblings:List<NexusWholeLibraryWire.Sibling>,ordinal:Long,now:Long):Member {
            require(scope.current(now) && ordinal in 1..scope.eligibleCount && pageIndex==wire.pageOf(ordinal))
            val pages=wire.pages(scope.eligibleCount)
            val first=wire.firstOf(pageIndex)
            require(pageIndex in 0 until pages&&rows.size==minOf(wire.PAGE_SIZE.toLong(),scope.eligibleCount-first+1).toInt())
            require(rows.all { it.pin.length>=MIN_ORIGINAL_BYTES && it.pin.mime=="text/plain" &&
                it.pin.locationId in 1..scope.highWater })
            val source=rows[(ordinal-first).toInt()]
            require(source.ordinal==ordinal)
            var carry=wire.leaf(scope.id,pageIndex,rows)
            var width=pages
            var position=pageIndex
            var level=0
            var used=0
            while(width>1L) {
                val peer=position xor 1L
                val other=if(peer<width) {
                    require(used<siblings.size)
                    siblings[used++].also { require(it.level==level && it.position==peer) }.digest
                } else carry
                carry=if(position%2L==0L)wire.parent(carry,other)else wire.parent(other,carry)
                position/=2
                width=(width-1)/2+1
                level++
            }
            require(carry==scope.rosterRoot && used==siblings.size)
            return Member(address,source,authenticated)
        }

        fun clear(member:Member,clearance:Clearance,proof:ByteArray,now:Long):PreparedAuthority {
            require(scope.current(now)&&member.scopeSha256==address&&clearance.scopeSha256==address&&
                clearance.partitionSha256==scope.partitionSha256&&clearance.ordinal==member.source.ordinal&&
                clearance.location==member.source.pin.locationId&&clearance.sourceSha256==member.source.pin.sha256&&
                now<clearance.expiresAt&&clearance.expiresAt<=scope.expiresAt)
            require(proof.size==64 && verified("Ed25519",evaluator,clearance.body(),proof))
            return PreparedAuthority(address,member.source,clearance.windowSha256,clearance.expiresAt,authenticated)
        }
    }

    class Member internal constructor(internal val scopeSha256:String,val source:NexusWholeLibraryWire.Source,seal:Any) {
        init { require(seal===authenticated) }
    }

    /** Verified only by Approved.clear; runtime must recheck the same active
     * owner receipt before/after any read and at the native commit. */
    class PreparedAuthority internal constructor(val scopeSha256:String,val source:NexusWholeLibraryWire.Source,
                                                  fingerprints:List<String>,val expiresAt:Long,seal:Any) {
        init { require(seal===authenticated) }
        val windowSha256:List<String> = java.util.Collections.unmodifiableList(fingerprints.toList())
    }

    private fun verified(algorithm:String,key:PublicKey,bytes:ByteArray,proof:ByteArray):Boolean =
        proof.size in 8..128 && Signature.getInstance(algorithm).run {
            initVerify(key);update(bytes);verify(proof)
        }

    private fun frame(block:DataOutputStream.()->Unit):ByteArray {
        val sink=ByteArrayOutputStream()
        DataOutputStream(sink).use(block)
        return sink.toByteArray()
    }
    private fun DataOutputStream.text(text:String) {
        val bytes=text.toByteArray(Charsets.UTF_8)
        require(bytes.size in 1..4096 && bytes.toString(Charsets.UTF_8)==text)
        writeInt(bytes.size);write(bytes)
    }
}
