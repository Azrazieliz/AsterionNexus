package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.concurrent.locks.ReentrantLock

class NexusCreatorResumeTest {
    @get:Rule val folder=TemporaryFolder()

    private val p = NexusCorpusProtocol
    private val id = "46bf01fa-3fe8-41af-a1e6-77a1fdb35451"
    private val job = "597cf288-cf7e-4771-abb3-541812c23a0d"
    private val documents = List(4) { "content://local/selected-$it" }
    private val source = NexusCreatorResume.Source(p.digest("owner"), p.digest("sheet"),
        p.digest("binding"), documents.map { p.digest(it) })
    private val address = NexusCreatorResume.Address(id, job, p.digest("parent"), p.digest("acquisition"))
    private val request = p.digest("request")
    private val refinement = p.digest("refinement")

    @Test fun noSilentSubstituteForLostReadAccess() {
        assertEquals(documents, NexusCreatorResume.resolve(source.documents,
            (documents.reversed() + "unrelated").asSequence()))
        for (bad in listOf(documents.drop(1), documents + documents.first(),
            documents.drop(1) + "content://different/selected-0"))
            assertTrue(runCatching { NexusCreatorResume.resolve(source.documents, bad.asSequence()) }.isFailure)
    }

    @Test fun exactPickerRepairInSeveralFoldersCannotReviseAPausedSelection() {
        val signed = NexusCreatorResume.Witness(address, request, refinement,
            p.digest("record"), 8, p.digest("checkpoint"), NexusCreatorSpans.MAX_BYTES)
        for (files in listOf(documents, documents + "content://local/recording")) {
            val current = source.copy(documents = files.map { p.digest(it) })
            val missing = listOf(current.documents.first(), current.documents.last())
            val recovery = NexusCreatorResume.Recovery(job, current, signed, missing)
            assertEquals(listOf(0, files.lastIndex), recovery.remaining)
            val partial = recovery.add(listOf(files.last()))
            assertEquals(listOf(0), partial.remaining)
            assertFalse(partial.ready)
            assertTrue(runCatching { partial.requireExact(job, current, signed) }.isFailure)
            for (wrong in listOf(listOf(files.first(), files.first()),
                listOf(files.first(), "content://another/selected-0"), files + "unrelated")) {
                assertTrue(runCatching { partial.add(wrong) }.isFailure)
            }
            val restored = partial.add(listOf(files.first()))
            assertTrue(restored.ready)
            restored.requireExact(job, current, signed)
            assertEquals(files, NexusCreatorResume.resolve(current.documents,
                (files.drop(1).dropLast(1) + restored.chosen).asSequence()))
            val all = recovery.add(files.reversed())
            assertEquals(files, NexusCreatorResume.resolve(current.documents, all.chosen.asSequence()))
            assertTrue(runCatching { all.requireExact(job, current, null) }.isFailure)
            assertTrue(runCatching { all.requireExact(job, current, signed.copy(step = 12)) }.isFailure)
            assertTrue(runCatching { all.requireExact(job, current,
                signed.copy(maximumStorageBytes=2*NexusCreatorSpans.MAX_BYTES)) }.isFailure)
            assertTrue(runCatching { all.requireExact(job, current.copy(sheet = p.digest("other")), signed) }.isFailure)
            assertTrue(runCatching { all.requireExact(job, current.copy(documents = current.documents.reversed()), signed) }.isFailure)
            assertTrue(runCatching { all.requireExact(id, current, signed) }.isFailure)
        }
    }

    @Test fun unstartedPersonalApprovalCannotAcquireAPausedWitness() {
        val docs = documents + "content://local/recording"
        val local = source.copy(documents = docs.map { p.digest(it) })
        val requestAccess = NexusCreatorResume.Recovery(job, local, null, local.documents).add(docs)
        requestAccess.requireExact(job, local, null)
        assertTrue(runCatching {
            requestAccess.requireExact(job, local, NexusCreatorResume.Witness(address, request, refinement,
                p.digest("record"), 0, "", NexusCreatorSpans.MAX_BYTES))
        }.isFailure)
    }

    @Test fun aPreviouslyApprovedUnstartedLessonCanBeReviewedWithoutCreatingAnyWork() {
        val base=folder.newFolder("review-only").canonicalFile
        val maximum=NexusCreatorSpans.STORAGE_LIMIT
        val permit=NexusCreatorPersonalPermit
        assertNull(permit.freshAllowanceMiB(NexusCreatorSpans.MIN_BYTES-1))
        assertEquals(4L,permit.freshAllowanceMiB(NexusCreatorSpans.MIN_BYTES))
        assertThrows(NexusCreatorSpans.StorageUnavailable::class.java){
            NexusCreatorSpans.admit(base,job,maximum)
        }
        permit.checkSavedStorage(base,job,maximum,witness=null)
        assertTrue(base.list().orEmpty().isEmpty())
        assertThrows(IllegalArgumentException::class.java){
            permit.checkSavedStorage(base,job,NexusCreatorSpans.MIN_BYTES-1,witness=null)
        }
    }

    @Test fun anExactSavedFrameCanBeConfirmedWhenAnotherAllocationWouldFail() {
        val base=folder.newFolder("actual-private-volume").canonicalFile
        val spans=File(base,"nexus-creator-components/$job/spans")
        assertTrue(spans.mkdirs())
        val retained=byteArrayOf(21,8)
        File(spans,"acquisition-span-retained").writeBytes(retained)
        val signed=NexusCreatorResume.Witness(address,request,refinement,p.digest("record"),8,
            p.digest("checkpoint"),NexusCreatorSpans.STORAGE_LIMIT)
        fun authenticate()=signed.verifyRetained(base,job,signed.maximumStorageBytes)
        fun reserveNew()=NexusCreatorSpans.admit(base,job,signed.maximumStorageBytes)
        val noOptimizer={ throw AssertionError("No new optimization can start without capacity") }
        val replay=NexusCreatorTraining.storedSlice(retained,::authenticate,::reserveNew,noOptimizer)
        assertSame(retained,replay)
        assertThrows(NexusCreatorSpans.StorageUnavailable::class.java){
            NexusCreatorTraining.storedSlice<ByteArray>(null,::authenticate,::reserveNew,noOptimizer)
        }
        assertThrows(IllegalArgumentException::class.java){
            signed.verifyRetained(base,id,signed.maximumStorageBytes)
        }
        assertThrows(IllegalArgumentException::class.java){
            signed.verifyRetained(base,job,NexusCreatorSpans.MAX_BYTES)
        }
        assertTrue(File(spans,"unexpected-directory").mkdir())
        assertThrows(IllegalArgumentException::class.java){authenticate()}
    }

    @Test fun bindingAndPredecessorCannotMoveAcrossForegroundRechecks() {
        val record = NexusCreatorResume.record(address, request, refinement, source)
        assertFalse(record.toString().contains("selected-"))
        assertEquals(source, NexusCreatorResume.verify(record, address, request, refinement, source.binding))
        for (key in listOf("request", "refinement", "producer", "origin", "binding", "identity", "job", "profile")) {
            val changed = p.copy(record).put(key, p.digest("changed"))
            assertTrue(runCatching { NexusCreatorResume.verify(changed, address, request, refinement, source.binding) }.isFailure)
        }
        assertTrue(runCatching {
            NexusCreatorResume.verify(p.copy(record).put("background", true), address, request, refinement, source.binding)
        }.isFailure)
    }

    @Test fun personalMotionCannotBeReinterpretedAsAnImportedSheet() {
        val docs=documents+"content://local/last"
        val local=source.copy(documents=docs.map { p.digest(it) })
        assertEquals(docs,NexusCreatorResume.resolve(local.documents,docs.reversed().asSequence()))
        val record=NexusCreatorResume.record(address,request,refinement,local)
        val external=NexusCreatorResume.record(address,request,refinement,source)
        assertNotEquals(record.getString("schema"),external.getString("schema"))
        assertEquals(local,NexusCreatorResume.verify(record,address,request,refinement,local.binding))
        for(switched in listOf(p.copy(record).put("schema",external.getString("schema")),
                p.copy(external).put("schema",record.getString("schema"))))
            assertTrue(runCatching { NexusCreatorResume.verify(switched,address,request,refinement,source.binding) }.isFailure)
    }

    @Test fun aColdScreenCanRecoverTheExactRunningMarkerOnlyOnceTheExistingExecutionLockIsIdle(){
        val state=JSONObject().put("profile","E09").put("identity",id)
            .put("revisions",JSONArray().put(address.producer))
            .put("learning",JSONObject().put("job",job).put("state","running"))
        val local=ReentrantLock()
        val path=File(folder.newFolder("slot").canonicalFile,"learning.lock")
        fun discover()=NexusExistingLearningLease.tryIdle(path,local){
            NexusCreatorResume.recoveryAddress(state,ownsIdleLease=true)
        }
        assertNull(NexusCreatorResume.recoveryAddress(state,ownsIdleLease=false))
        assertNull(discover())
        assertFalse(path.exists())
        assertTrue(path.createNewFile())
        local.lock()
        try { assertNull(discover()) } finally { local.unlock() }
        FileChannel.open(path.toPath(),StandardOpenOption.WRITE).use{channel->
            channel.lock().use{
                assertNull(discover())
                assertEquals("running",state.getJSONObject("learning").getString("state"))
            }
        }
        val reopened=checkNotNull(discover())
        assertEquals(job,reopened.job)
        assertEquals(id,reopened.identity)
        assertEquals(address.producer,reopened.producer)
        assertEquals("running",state.getJSONObject("learning").getString("state")) // discovery writes nothing
        state.getJSONObject("learning").put("state","interrupted")
        assertEquals(reopened,NexusCreatorResume.recoveryAddress(state,ownsIdleLease=false))
        state.put("candidates",JSONArray().put("awaiting-independent-review"))
        assertNull(discover())
    }

    @Test fun onlyAnInterruptedForegroundJobCanBeOffered() {
        fun state(phase: String) = JSONObject().put("profile", "E09").put("identity", id)
            .put("revisions", JSONArray().put(address.producer))
            .put("learning", JSONObject().put("job", job).put("state", phase))
        for (phase in listOf("paused", "failed", "interrupted"))
            assertEquals(job, NexusCreatorResume.address(state(phase), false)?.job)
        for (phase in listOf("running", "learned", "ready"))
            assertNull(NexusCreatorResume.address(state(phase), false))
        assertEquals(job, NexusCreatorResume.address(state("running"), true)?.job)
        assertNull(NexusCreatorResume.address(state("paused").put("candidates", JSONArray().put("unresolved")), false))
        assertNull(NexusCreatorResume.address(state("interrupted").put("acquisition", JSONObject().put("job", job)), false))
        assertTrue(runCatching { NexusCreatorResume.address(state("paused").put("profile", "E07"), false) }.isFailure)
    }
}
