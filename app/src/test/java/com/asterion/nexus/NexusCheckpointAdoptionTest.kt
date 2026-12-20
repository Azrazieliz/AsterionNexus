package com.asterion.nexus

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NexusCheckpointAdoptionTest {
    @get:Rule val folder=TemporaryFolder()
    private val name="acquisition-span-"+"a".repeat(64)
    private fun slot(dir:String)=File(folder.newFolder(dir).canonicalFile,name)
    private fun correct(file:File)=NexusCheckpointAdoption.identical(file,byteArrayOf(1,2,3))

    @Test fun selectiveReplacementNeverWritesThroughAFormerJobAlias(){
        val source=slot("authenticated").apply{writeBytes(byteArrayOf(1,2,3))}
        val damaged=slot("vault").apply{writeBytes(byteArrayOf(1,2,4))}
        val older=slot("previous")
        Files.createLink(older.toPath(),damaged.toPath())
        assertTrue(NexusCheckpointAdoption.repair(source,damaged,::correct))
        assertTrue(correct(damaged))
        assertArrayEquals(byteArrayOf(1,2,4),older.readBytes())
        assertFalse(NexusCheckpointAdoption.repair(source,damaged,::correct))
        assertFalse(source.exists())
    }

    @Test fun missingPayloadCanUseOnlyACompleteMatchingReplacement(){
        val source=slot("authenticated").apply{writeBytes(byteArrayOf(1,2))}
        val target=slot("vault")
        assertTrue(runCatching{NexusCheckpointAdoption.repair(source,target,::correct)}.isFailure)
        assertFalse(target.exists())
        source.writeBytes(byteArrayOf(1,2,3))
        assertTrue(NexusCheckpointAdoption.repair(source,target,::correct))
        val wrong=File(target.parentFile,"unrelated").apply{writeText("do not remove")}
        assertTrue(runCatching{NexusCheckpointAdoption.inspect(target.parentFile!!){true}}.isFailure)
        assertTrue(correct(target))
        assertEquals("do not remove",wrong.readText())
    }

    @Test fun refuseIndirectOrUnselectedDestinationsEvenIfBytesMatch(){
        val source=slot("authenticated").apply{writeBytes(byteArrayOf(1,2,3))}
        val destination=slot("vault")
        Files.createSymbolicLink(destination.toPath(),source.toPath())
        assertTrue(runCatching{NexusCheckpointAdoption.repair(source,destination,::correct)}.isFailure)
        assertTrue(runCatching{NexusCheckpointAdoption.inspect(source.parentFile!!){false}}.isFailure)
        assertTrue(correct(source))
    }

    @Test fun repeatedOptimizerSpansBudgetEveryReferenceNotOnlyUniqueFiles(){
        assertEquals(100032L,NexusPortableLearning.branchGrant(2,2))
        assertTrue(NexusPortableLearning.branchGrant(2,500_000)>500_000)
        assertTrue(runCatching{NexusPortableLearning.branchGrant(3,2)}.isFailure)
        assertTrue(runCatching{NexusPortableLearning.branchGrant(3,Long.MAX_VALUE)}.isFailure)
    }

    @Test fun alreadyStagedResumeStillChecksItsExactRetainedStorageCeiling(){
        val base=folder.newFolder("phone").canonicalFile
        val job="fac98763-908e-435b-a6fe-f312c66b4bff"
        val spans=File(base,"nexus-creator-components/$job/spans")
        assertTrue(spans.mkdirs())
        val first=File(spans,name).apply{writeBytes(byteArrayOf(4,8))}
        val limit=NexusCreatorSpans.MIN_BYTES
        NexusCreatorSpans.verifyRetained(base,job,limit)
        val extra=File(spans,"acquisition-span-"+"b".repeat(64))
        java.io.RandomAccessFile(extra,"rw").use{it.setLength(limit)}
        assertThrows(NexusCreatorSpans.StorageUnavailable::class.java){
            NexusCreatorSpans.verifyRetained(base,job,limit)
        }
        assertArrayEquals(byteArrayOf(4,8),first.readBytes())
        assertEquals(limit,extra.length())
    }

    @Test fun postRestoreAdmitsOnlyRealDestinationOccupancy(){
        val limit=61L shl 30;val free=11L shl 30
        assertEquals(50L shl 30,NexusCreatorSpans.shortfall(limit,0L,free))
        assertEquals(0L,NexusCreatorSpans.shortfall(limit,50L shl 30,free))
        assertEquals(1L,NexusCreatorSpans.shortfall(limit,(50L shl 30)-1,free))
        assertTrue(runCatching{NexusCreatorSpans.shortfall(limit,limit+1,Long.MAX_VALUE)}.isFailure)
    }
}
