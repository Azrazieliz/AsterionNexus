package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class NexusLibraryLearningExecutionTest {
    @get:Rule val folder=TemporaryFolder()

    @Test fun realNativeJournalIsRecognizedEvenWithoutTheSeparateDraftLockDirectory() {
        val root=folder.newFolder("no-backup").canonicalFile
        val id=NexusLibraryLearningExecution.identity("E01","1".repeat(64)).first
        val draft=File(root,"nexus-creator-drafts/$id")
        val journal=File(root,"nexus-creator-components/$id")
        assertTrue(journal.mkdirs())
        assertTrue(!draft.exists())
        assertTrue(NexusCreatorTraining.libraryJournalPresent(root,id,{}){error("Presence is not a progress claim")})
        assertTrue(!draft.exists())
    }

    @Test fun missingWitnessedJournalIsNotConfusedWithAnUnstartedApproval() {
        val root=folder.newFolder("no-backup").canonicalFile
        val id=NexusLibraryLearningExecution.identity("E02","2".repeat(64)).first
        val consulted=mutableListOf<Int>()
        assertTrue(!NexusCreatorTraining.libraryJournalPresent(root,id,{}) { consulted.add(it);false })
        assertEquals(listOf(0,4,8,12,16),consulted)
        for(mark in listOf(0,4,16)){
            assertThrows(IllegalStateException::class.java){
                NexusCreatorTraining.libraryJournalPresent(root,id,{}) { it==mark }
            }
        }
        assertTrue(!File(root,"nexus-creator-components").exists())
    }

    @Test fun evenStepZeroEnrollmentMustMatchTheExactApprovedScopeAndOrderedOriginals() {
        val (id,binding)=NexusLibraryLearningExecution.identity("E01","3".repeat(64))
        val expected=listOf("4".repeat(64),"5".repeat(64))
        val maximum=128L shl 20
        fun request()=JSONObject().put("schema",NexusCreatorSpans.SCHEMA)
            .put("job",id).put("profile","E01")
            .put("proposal",JSONObject().put("architecture",JSONObject().put("source",
                JSONObject().put("approvalBinding",binding))))
            .put("authority",JSONObject().put("partition","construction").put("learningAllowed",true)
                .put("sealedTruth",false).put("originals",JSONArray(expected)).put("maximumStorageBytes",maximum))
        NexusLibraryLearningExecution.checkEnrollment(request(),id,"E01",binding,maximum,expected)
        for(changed in listOf(
            request().put("profile","E02"),request().put("job",java.util.UUID.randomUUID().toString()),
            request().apply{getJSONObject("authority").put("originals",JSONArray(expected.reversed()))},
            request().apply{getJSONObject("authority").put("sealedTruth",true)},
            request().apply{getJSONObject("authority").put("maximumStorageBytes",maximum*2)}
        )){
            assertThrows(IllegalArgumentException::class.java){
                NexusLibraryLearningExecution.checkEnrollment(changed,id,"E01",binding,maximum,expected)
            }
        }
    }

    @Test fun exactScopeAndRoleDetermineTheSameJournalOnResume() {
        val scope = "f".repeat(64)
        val drawing = NexusLibraryLearningExecution.identity("E01", scope)
        assertEquals(drawing, NexusLibraryLearningExecution.identity("E01", scope))
        assertNotEquals(drawing.first, NexusLibraryLearningExecution.identity("E02", scope).first)
        assertNotEquals(drawing.first, NexusLibraryLearningExecution.identity("E01", "a".repeat(64)).first)
        val nativeId = java.util.UUID.fromString(drawing.first)
        assertEquals(4,nativeId.version())
        assertEquals(2,nativeId.variant())
        val oldV3 = java.util.UUID.nameUUIDFromBytes(
            ("nexus library visual " + drawing.second).toByteArray(Charsets.US_ASCII)).toString()
        assertNotEquals(oldV3,drawing.first)
        assertTrue(NexusCorpusProtocol.uuid.matches(drawing.first))
        assertTrue(NexusCorpusProtocol.sha.matches(drawing.second))
    }

    @Test fun originalTilesStaySmallButSpanNativeCoordinates() {
        val tiles = NexusLibraryLearningExecution.tiles(6240, 4160, 16)
        assertEquals(16, tiles.distinct().size)
        for ((left, top, right, bottom) in tiles) {
            assertEquals(8, right - left)
            assertEquals(8, bottom - top)
            assertTrue(left >= 0 && top >= 0 && right <= 6240 && bottom <= 4160)
        }
        assertTrue(tiles.map { it[0] }.max() - tiles.map { it[0] }.min() > 3500)
        assertTrue(tiles.map { it[1] }.max() - tiles.map { it[1] }.min() > 2000)
        assertEquals(listOf(0, 0, 8, 8), NexusLibraryLearningExecution.tiles(8, 8, 16).last())
    }

    @Test fun stagedCheckpointNeedsNoSecondAllocationOrOptimizerDispatchOnResume(){
        val signedFrame=byteArrayOf(21,8)
        val ceiling=128L shl 20 // approved allowance is retained, not reduced
        val used=48L shl 20
        val free=16L shl 20
        val missing=NexusCreatorSpans.shortfall(ceiling,used,free)
        assertTrue(missing>0)
        var verified=0
        val selected=NexusCreatorTraining.storedSlice(signedFrame,
            checkRetained={verified++},
            reserveNew={throw NexusCreatorSpans.StorageUnavailable()},
            compute={error("The already staged frame was recomputed")})
        assertSame(signedFrame,selected)
        assertEquals(1,verified)
    }

    @Test fun noStagedFrameAlwaysRequiresFreshHeadroomAndInvalidStageNeverFallsBack(){
        val noRoom=NexusCreatorSpans.StorageUnavailable()
        val invalid=IllegalArgumentException("The exact retained stage changed")
        assertSame(noRoom,assertThrows(NexusCreatorSpans.StorageUnavailable::class.java){
            NexusCreatorTraining.storedSlice<ByteArray>(null,checkRetained={error("No staged frame exists")},
                reserveNew={throw noRoom},compute={error("Compute ran without headroom")})
        })
        assertSame(invalid,assertThrows(IllegalArgumentException::class.java){
            NexusCreatorTraining.storedSlice(byteArrayOf(21,8),checkRetained={throw invalid},
                reserveNew={error("Invalid history was replaced")},compute={error("Invalid stage was recomputed")})
        })
        var reserved=false
        val bytes=NexusCreatorTraining.storedSlice<ByteArray>(null,checkRetained={error("No staged frame exists")},
            reserveNew={reserved=true},compute={check(reserved);byteArrayOf(12)})
        assertEquals(12,bytes.single().toInt())
    }

    @Test fun reuseOfSignedSamplesRequiresTheExactNonterminalNativeCursor() {
        val scope="2".repeat(64)
        val job=NexusLibraryLearningExecution.identity("E02",scope).first
        val another=NexusLibraryLearningExecution.identity("E01",scope).first
        val request="3".repeat(64)
        val result="4".repeat(64)
        val exact=NexusCreatorTraining.LibraryCursor(job,8,request,result)
        exact.requireResume(job,8,request,result)
        for(pins in listOf(
            exact.copy(job=another),exact.copy(step=0),exact.copy(step=4),
            exact.copy(step=16),exact.copy(request=result),exact.copy(checkpoint=request)
        )){
            assertThrows(IllegalArgumentException::class.java){pins.requireResume(job,8,request,result)}
        }
        // Noncadence and terminal cursors cannot advance through this route.
        for(step in listOf(7,16)){
            assertThrows(IllegalArgumentException::class.java){exact.copy(step=step).requireResume(job,step,request,result)}
        }
    }

    @Test fun onlyWitnessedExactStepZeroCanReusePreparedSamplesWithoutClaimingProgress() {
        val request="5".repeat(64)
        val job=NexusLibraryLearningExecution.identity("E01",request).first
        val prepared=NexusCreatorTraining.LibraryCursor(job,0,request,null)
        prepared.requireResume(job,0,request,null)
        for(liveStep in listOf(null,4)){
            assertThrows(IllegalArgumentException::class.java){prepared.requireResume(job,liveStep,request,null)}
        }
        for(wrong in listOf(
            prepared.copy(request="1".repeat(64)),
            prepared.copy(checkpoint=request),
            prepared.copy(step=4)
        )){
            assertThrows(IllegalArgumentException::class.java){wrong.requireResume(job,0,request,null)}
        }
        assertThrows(IllegalArgumentException::class.java){prepared.requireResume(job,0,request,"3".repeat(64))}
    }

    @Test fun completeOnlyWhenWitnessedStepReachesPlan() {
        val pins = "1".repeat(64)
        val job = NexusLibraryLearningExecution.identity("E02", pins).first
        val checkpoint = NexusLibraryLearningExecution.Checkpoint(job, pins, pins, 4, 16)
        assertTrue(!checkpoint.complete)
        assertTrue(checkpoint.copy(step = 16).complete)
    }
}
