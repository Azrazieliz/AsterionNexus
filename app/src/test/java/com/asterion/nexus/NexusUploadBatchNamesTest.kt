package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusUploadBatchNamesTest{
    @Test fun numberingReservesLaterOriginalsAndUsesPublisherCaseFolding(){
        val names=listOf("Café.zip","Cafe\u0301.ZIP","Café (2).zip","CAFÉ.zip","work.tar.gz","work.tar.gz")
        val plan=NexusUploadBatchNames.propose(names)
        assertEquals(1,plan.issue)
        assertEquals(mapOf(1 to "Cafe\u0301 (3).ZIP",3 to "CAFÉ (4).zip",5 to "work.tar (2).gz"),plan.changes)
        val proposed=names.mapIndexed{i,name->plan.changes[i]?:name}
        assertEquals(-1,NexusPhoneUpload.firstNameToEdit(proposed))
        assertTrue(NexusUploadBatchNames.propose(proposed).changes.isEmpty())
    }
    @Test fun longAndInvalidNamesRequireManualReviewAndAreNotRewritten(){
        val full="a".repeat(176)+".png"
        val long=NexusUploadBatchNames.propose(listOf(full,full))
        assertEquals(1,long.issue)
        assertTrue(long.changes.isEmpty())
        val invalid=NexusUploadBatchNames.propose(listOf("a","A","../private"))
        assertEquals(2,invalid.issue)
        assertTrue(invalid.changes.isEmpty())
    }
    @Test fun manyConflictsKeepDistinctOrderedNames(){
        val names=List(3000){"scan"}
        val plan=NexusUploadBatchNames.propose(names)
        assertEquals(2999,plan.changes.size)
        assertEquals("scan (3000)",plan.changes[2999])
    }
    @Test(expected=java.io.InterruptedIOException::class)
    fun cancellationAbortsNamePlan(){
        var count=0
        NexusUploadBatchNames.propose(List(64){"clip.mp4"}){++count>80}
    }
}
