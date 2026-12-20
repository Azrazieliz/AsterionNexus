package com.asterion.nexus

import com.asterion.nexus.NexusLibraryLearningApproval.Approval
import com.asterion.nexus.NexusLibraryLearningApproval.Manifest
import com.asterion.nexus.NexusLibraryLearningApproval.Pin
import com.asterion.nexus.NexusLibraryLearningApproval.Profile
import com.asterion.nexus.NexusLibraryLearningApproval.Preview
import com.asterion.nexus.NexusLibraryLearningApproval.Review
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec

class NexusLibraryLearningApprovalTest {
    private val now = 1761234567890L
    private val end = now + 30L * 24 * 60 * 60 * 1000
    private val owner = key()
    private fun key() = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }
    private fun digest(raw: ByteArray) = MessageDigest.getInstance("SHA-256").digest(raw)
        .joinToString("") { "%02x".format(java.util.Locale.ROOT,it.toInt() and 255) }

    private fun photo(id: Long, mime: String = "image/png", bytes: Long = 1200) =
        Pin(id, id.toString(16).padStart(64,'a'), bytes, mime, "registered:2:$id:" + "b".repeat(64))

    private fun manifest(pins: List<Pin> = listOf(photo(9), photo(7)), profile: Profile = Profile.DRAWING,
                         windowEnd: Long = end, budget: Long = 128L shl 20,
                         recipeVersion: String = NexusLibraryLearningApproval.RECIPE_VERSION,
                         batchSize: Int = NexusLibraryLearningApproval.BATCH_SIZE) =
        Manifest("fac98763-908e-435b-a6fe-f312c66b4bff", profile, "c".repeat(32) + ":7",
            "d".repeat(64), digest(owner.public.encoded), budget, now, windowEnd, pins, recipeVersion, batchSize)

    private fun signature(m: Manifest) = Signature.getInstance("SHA256withECDSA").run {
        initSign(owner.private); update(m.wire()); sign()
    }

    private data class Candidate(val id:Long,val sha:String,val present:Boolean=true)
    private fun scan(catalogue:List<Candidate>,maximum:Int,check:()->Unit={},sameRevision:()->Unit={},
        calls:MutableList<Long?> = mutableListOf(),before:Long?=null):NexusLibraryLearningApproval.ReviewSelection<Candidate> =
        NexusLibraryLearningApproval.selectReviewOriginals(maximum,check,sameRevision,{before,limit->
            assertTrue(limit in 1..128)
            calls.add(before)
            catalogue.asSequence().filter{before==null||it.id<before}.take(limit).toList()
        },{it.id},{it.sha},before,{it.present})

    @Test fun unavailableNewerRowsDoNotHideOlderExactOriginals() {
        val missing=(950L downTo 101L).map { Candidate(it,"missing-"+it,false) }
        val exact=Candidate(100L,"original")
        val cursors=mutableListOf<Long?>()
        val picked=scan(missing+exact,1,calls=cursors)
        assertEquals(listOf(exact),picked.originals)
        assertFalse(picked.selectionLimited)
        assertTrue(cursors.size>4)
        assertEquals(null,cursors.first())
        assertTrue(cursors.filterNotNull().zipWithNext().all { (left,right)->left>right })
    }

    @Test fun duplicateLocationsDoNotUseTheSignedGroupAllowanceOrImplyOtherEligibleOriginals() {
        val newest=Candidate(900L,"same-bytes")
        val exact=Candidate(20L,"another-original")
        val repeated=(899L downTo 100L).map { newest.copy(id=it) }
        val absent=Candidate(90L,"unavailable",false)
        val rows=listOf(newest)+repeated+absent+exact
        val both=scan(rows,2)
        assertEquals(listOf(newest,exact),both.originals)
        assertFalse(both.selectionLimited)
        val one=scan(rows,1)
        assertEquals(listOf(newest),one.originals)
        assertTrue(one.selectionLimited)
    }

    @Test fun pageTraversalCannotPublishAnOvertakenOrCancelledReview() {
        val catalogue=(900L downTo 1L).map { Candidate(it,"unavailable",false) }
        var proofs=0
        assertThrows(NexusLibraryLearningApproval.Unavailable::class.java){
            scan(catalogue,1,sameRevision={if(++proofs==4)throw NexusLibraryLearningApproval.Unavailable("changed")})
        }
        var checks=0
        val calls=mutableListOf<Long?>()
        assertThrows(java.io.InterruptedIOException::class.java){
            scan(catalogue,1,check={if(++checks==132)throw java.io.InterruptedIOException("stopped")},calls=calls)
        }
        assertEquals(2,calls.size)
        val reused=(900L downTo 773L).map{Candidate(it,"absent",false)}
        assertThrows(IllegalArgumentException::class.java){
            NexusLibraryLearningApproval.selectReviewOriginals(1,{},{},{_,_->reused},{it.id},{it.sha}){it.present}
        }
    }

    @Test fun olderBrowsingDoesNotSkipTheExtraLookaheadOrChangeWhatCanBeSigned(){
        val catalogue=(39L downTo 1L).map{Candidate(it,"exact-"+it)}
        fun review(candidates:NexusLibraryLearningApproval.ReviewSelection<Candidate>,before:Long?=null)=
            Review(Profile.DRAWING,"",16,128L shl 20,"c".repeat(32)+":7",now,
                candidates.originals.map{Preview(photo(it.id),"image-"+it.id)},
                candidates.selectionLimited,beforeLocationId=before)
        val first=review(scan(catalogue,16))
        val cursor=checkNotNull(first.withSelected(setOf(39L)).nextBeforeLocationId)
        assertEquals(24L,cursor)
        val second=review(scan(catalogue,16,before=cursor),cursor)
        assertEquals((23L downTo 8L).toList(),second.entries.map{it.pin.locationId})
        assertEquals(8L,checkNotNull(second.nextBeforeLocationId))
        val last=review(scan(catalogue,16,before=second.nextBeforeLocationId),second.nextBeforeLocationId)
        assertEquals((7L downTo 1L).toList(),last.entries.map{it.pin.locationId})
        assertNull(last.nextBeforeLocationId)
        assertThrows(IllegalArgumentException::class.java){second.withSelected(setOf(39L))}
        assertThrows(IllegalArgumentException::class.java){manifest((first.entries+second.entries).map{it.pin})}
        NexusLibraryLearningApproval.requireReviewFrontier(first.registryRevision,second.registryRevision)
        assertThrows(NexusLibraryLearningApproval.Unavailable::class.java){
            NexusLibraryLearningApproval.requireReviewFrontier(first.registryRevision,"c".repeat(32)+":8")
        }
    }

    @Test fun retryReviewKeepsOnlyAvailableExactMembersAndNeverSearchesForReplacement() {
        val old=listOf(photo(9),photo(7),photo(4))
        val visited=mutableListOf<Pin>()
        val recovered=NexusLibraryLearningApproval.reviewableApproved(old,{}){
            visited.add(it)
            if(it.locationId==7L)null else Preview(it,"saved "+it.locationId)
        }
        assertEquals(old,visited)
        assertEquals(listOf(9L,4L),recovered.map{it.pin.locationId})
        assertThrows(IllegalArgumentException::class.java){
            NexusLibraryLearningApproval.reviewableApproved(old,{}){Preview(photo(8).copy(sha256=it.sha256),"alias")}
        }
        val review=Review(Profile.DRAWING,"",3,128L shl 20,"c".repeat(32)+":7",now,recovered,false,
            previousApproval="b".repeat(64),unavailableOriginals=1)
        val checked=review.withSelected(setOf(4L))
        assertEquals(review.previousApproval,checked.previousApproval)
        assertEquals(1,checked.unavailableOriginals)
        assertThrows(IllegalArgumentException::class.java){checked.withSelected(setOf(7L))}
        NexusLibraryLearningApproval.verifyCheckedReview(checked){pins->
            assertEquals(listOf(old.last()),pins)
            listOf(recovered.last())
        }
        assertThrows(NexusLibraryLearningApproval.Unavailable::class.java){
            NexusLibraryLearningApproval.verifyCheckedReview(checked){listOf(Preview(photo(4),"changed name"))}
        }
        assertThrows(NexusLibraryLearningApproval.Unavailable::class.java){
            NexusLibraryLearningApproval.verifyCheckedReview(checked){listOf(Preview(photo(4,bytes=1201),"saved 4"))}
        }
    }

    @Test fun aFreshOlderGroupStillRejectsAnEqualHashFromAnotherRegisteredAccount() {
        fun original(account:String)=NexusRegistry.Item(3L,photo(3).sha256,"same picture","image/png",
            "verified-local",account,1200)
        val displayed=original("first-account")
        val other=original("other-account")
        val reviewed=Review(Profile.DRAWING,"",16,128L shl 20,"c".repeat(32)+":7",now,
            listOf(Preview(Pin.capture(displayed),displayed.displayName)),false,beforeLocationId=4L)
        val selected=reviewed.withSelected(setOf(3L))
        assertEquals(displayed.sha256,other.sha256)
        assertThrows(NexusLibraryLearningApproval.Unavailable::class.java){
            NexusLibraryLearningApproval.verifyCheckedReview(selected){listOf(Preview(Pin.capture(other),other.displayName))}
        }
        NexusLibraryLearningApproval.verifyCheckedReview(selected){listOf(Preview(Pin.capture(displayed),displayed.displayName))}
    }

    @Test fun expiredExactGroupCanRefreshWithoutCheckingAnExcludedRestoredOrRenamedOriginal() {
        val address="b".repeat(64)
        val reviewTime=now+10*60*1000+1
        val unchanged=Preview(photo(9),"same picture")
        val unchecked=Preview(photo(7),"left out")
        val renamed=Preview(photo(4),"old name")
        val restored=Preview(photo(1),"restored later")
        fun review(rows:List<Preview>,whenOpened:Long,stamp:Int)=Review(Profile.DRAWING,"",4,128L shl 20,
            "c".repeat(32)+":"+stamp,whenOpened,rows,false,previousApproval=address,unavailableOriginals=4-rows.size)
        val before=review(listOf(unchanged,unchecked,renamed),now,7)
        assertThrows(NexusLibraryLearningApproval.Unavailable::class.java){
            NexusLibraryLearningApproval.requireFreshReview(before,reviewTime)
        }
        val refreshed=review(listOf(unchanged,unchecked,renamed.copy(displayName="new name"),restored),reviewTime,8)
        NexusLibraryLearningApproval.requireFreshReview(refreshed,reviewTime)
        val excluded=NexusLibraryLearningApproval.refreshedGroupExclusions(before,refreshed,setOf(7L))
        assertEquals(setOf(7L,4L,1L),excluded)
        val checked=refreshed.withSelected(refreshed.entries.map{it.pin.locationId}.toSet()-excluded)
        assertEquals(listOf(unchanged),checked.entries)
        assertEquals(address,checked.previousApproval)
        assertEquals(1,before.unavailableOriginals)
        assertEquals(0,refreshed.unavailableOriginals)
    }

    @Test fun refreshingAnExactGroupNeverAcceptsADifferentApprovalOrPrivateProfile() {
        fun review(profile:Profile,approval:String?)=Review(profile,"",1,128L shl 20,
            "c".repeat(32)+":7",now,listOf(Preview(photo(9),"original")),false,previousApproval=approval)
        val prior=review(Profile.DRAWING,"b".repeat(64))
        listOf(review(Profile.DRAWING,"a".repeat(64)),review(Profile.DRAWING,null),
            review(Profile.SCENE,"b".repeat(64))).forEach{unrelated->
            assertThrows(IllegalArgumentException::class.java){
                NexusLibraryLearningApproval.refreshedGroupExclusions(prior,unrelated,emptySet())
            }
        }
    }

    @Test fun codecPinsExactLocationOrderBoundAndTime() {
        val scope = manifest()
        val decoded = Manifest.read(scope.wire())
        assertArrayEquals(scope.wire(), decoded.wire())
        assertEquals(scope.sources, decoded.sources)
        assertEquals(128L shl 20, decoded.approvedStorageBytes)
        assertTrue(decoded.current(now))
        assertTrue(decoded.current(end - 1))
        assertFalse(decoded.current(now - 1))
        assertFalse(decoded.current(end))
        assertThrows(IllegalArgumentException::class.java) { Manifest.read(scope.wire() + byteArrayOf(0)) }
        assertThrows(IllegalArgumentException::class.java) { manifest(windowEnd = end + 1) }
    }

    @Test fun noDigestDuplicateWrongModalityOrReordering() {
        assertThrows(IllegalArgumentException::class.java) { manifest(listOf(photo(7),photo(9))) }
        assertThrows(IllegalArgumentException::class.java) {
            manifest(listOf(photo(9),photo(7).copy(sha256 = photo(9).sha256)))
        }
        assertThrows(IllegalArgumentException::class.java) { manifest(listOf(photo(9,"text/plain"))) }
        assertThrows(IllegalArgumentException::class.java) {
            manifest(listOf(photo(9,bytes = Profile.DRAWING.maximumSourceBytes + 1)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            Pin(9, "a".repeat(64), 100, "image/png", "registered:2:11:" + "b".repeat(64))
        }
        assertThrows(NexusLibraryLearningApproval.Unavailable::class.java) { Profile.parse("E09") }
    }

    @Test fun oldSignatureCannotApproveAnotherRevisionBudgetOrTime() {
        val scope = manifest()
        val proof = signature(scope)
        val address = digest(scope.wire())
        assertTrue(scope.verify(owner.public, proof))
        assertFalse(scope.verify(key().public, proof))
        assertFalse(manifest(budget = scope.approvedStorageBytes + 1).verify(owner.public, proof))
        assertFalse(manifest(recipeVersion = "nexus-library-native-component/2").verify(owner.public, proof))
        assertFalse(manifest(listOf(photo(9), photo(7, bytes = 1201))).verify(owner.public, proof))
        assertThrows(IllegalArgumentException::class.java) {
            Approval.authenticated(scope, "a".repeat(64), owner.public, proof, now)
        }
        assertThrows(NexusLibraryLearningApproval.Unavailable::class.java) {
            Approval.authenticated(scope, address, owner.public, proof, end)
        }
    }

    @Test fun anotherRecipeCannotRunEvenAfterAValidSignature() {
        val scope = manifest(recipeVersion = "nexus-library-native-component/2")
        val proof = signature(scope)
        assertTrue(scope.verify(owner.public, proof))
        assertThrows(NexusLibraryLearningApproval.Unavailable::class.java) {
            Approval.authenticated(scope, digest(scope.wire()), owner.public, proof, now)
        }
    }

    @Test fun oneSignedGroupRetainsAllSixteenAndTheExactStorageAllowance() {
        val scope = manifest((20L downTo 5L).map { photo(it) })
        val approval = Approval.authenticated(scope, digest(scope.wire()), owner.public, signature(scope), now)
        assertEquals(1, approval.batchCount)
        assertEquals(16, approval.batchSize)
        assertEquals(approval.approvedStorageBytes, approval.batchStorageBytes(0))
        assertEquals(scope.sources, approval.batch(0))
        assertThrows(IllegalArgumentException::class.java) { approval.batchStorageBytes(1) }
        assertThrows(IllegalArgumentException::class.java) { approval.batch(1) }
        assertThrows(IllegalArgumentException::class.java) { manifest((21L downTo 5L).map { photo(it) }) }
        assertThrows(IllegalArgumentException::class.java) { manifest(budget = NexusCreatorSpans.MIN_BYTES - 1) }
        assertThrows(UnsupportedOperationException::class.java) { (approval.sources as MutableList<Pin>).clear() }
    }

    @Test fun oldMultiGroupConsentRemainsDecodableButCannotAuthorizeAnUpdate() {
        val scope = manifest((10L downTo 6L).map { photo(it) }, batchSize = 4)
        val decoded = Manifest.read(scope.wire())
        val proof = signature(scope)
        assertTrue(decoded.verify(owner.public, proof))
        assertEquals(scope.sources, decoded.sources)
        assertThrows(NexusLibraryLearningApproval.Unavailable::class.java) {
            Approval.authenticated(decoded, digest(decoded.wire()), owner.public, proof, now)
        }
    }

    @Test fun malformedOrUnauthorizedRowDoesNotHideIndependentlyVerifiedApprovals(){
        val first=manifest(listOf(photo(9)))
        val second=manifest(listOf(photo(8,bytes=1201)))
        val secondProof=signature(second)
        val address=digest(second.wire())
        val wrongProof=signature(first)
        var rejected=0
        val note:()->Unit={rejected++}
        val independentlyVerified=listOfNotNull(
            NexusLibraryLearningApproval.chooserRecord(note){
                Approval.authenticated(second,address,owner.public,wrongProof,now)
            },
            NexusLibraryLearningApproval.chooserRecord(note){
                Manifest.read(second.wire().copyOf(2))
                error("Truncated receipt was accepted")
            },
            NexusLibraryLearningApproval.chooserRecord(note){
                Approval.authenticated(second,address,owner.public,secondProof,end)
            },
            NexusLibraryLearningApproval.chooserRecord(note){
                Approval.authenticated(second,address,owner.public,secondProof,now)
            }
        )
        val choices=NexusLibraryLearningApproval.SavedChoices(independentlyVerified,rejected)
        assertEquals(3,choices.unverified)
        assertEquals(listOf(address),choices.verified.map{it.approvalSha256})
        assertEquals(address,choices.keepSelection(null))
        val blocked=digest(first.wire())
        assertEquals(blocked,choices.keepSelection(blocked))
        assertTrue(choices.verified.none{it.approvalSha256==blocked})
    }

    @Test fun unavailableVaultAndCancellationDoNotTurnIntoUnverifiedRecords(){
        var rejected=0
        val cancelled=java.util.concurrent.CancellationException("fixture cancelled")
        val missing=java.io.IOException("fixture vault unavailable")
        val note:()->Unit={rejected++}
        assertSame(cancelled,assertThrows(java.util.concurrent.CancellationException::class.java){
            NexusLibraryLearningApproval.chooserRecord(note){throw cancelled}
        })
        assertSame(missing,assertThrows(java.io.IOException::class.java){
            NexusLibraryLearningApproval.chooserRecord(note){throw missing}
        })
        assertEquals(0,rejected)
    }

    @Test fun subsetRetainsDisplayOrderAndNeverAddsUncheckedOrUnseenOriginals() {
        val visible = (11L downTo 8L).map { Preview(photo(it), "Neutral original " + it) }
        val initial = Review(Profile.DRAWING, "", 16, 128L shl 20, "c".repeat(32) + ":7",
            now, visible, true)
        val selection = initial.withSelected(linkedSetOf(8L, 10L))
        assertEquals(listOf(10L, 8L), selection.entries.map { it.pin.locationId })
        assertEquals(visible, selection.observedEntries)
        assertEquals(visible, initial.entries)
        assertEquals(2, selection.count)
        assertEquals(2400L, selection.totalSourceBytes)
        assertEquals(initial.approvedStorageBytes, selection.approvedStorageBytes)
        val signed = manifest(selection.entries.map { it.pin })
        val proof = signature(signed)
        assertEquals(selection.entries.map { it.pin }, Manifest.read(signed.wire()).sources)
        assertFalse(manifest(visible.map { it.pin }).verify(owner.public, proof))
        assertThrows(IllegalArgumentException::class.java) { initial.withSelected(emptySet()) }
        assertThrows(IllegalArgumentException::class.java) { initial.withSelected(setOf(7L)) }
        assertThrows(IllegalArgumentException::class.java) { selection.withSelected(setOf(11L)) }
    }
}
