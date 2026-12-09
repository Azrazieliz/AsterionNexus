package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusArchiveFolderExtractionPolicyTest {
    @Test fun exactJobScopeAndSafeNames(){
        val sha="a".repeat(64)
        val job=NexusArchiveFolderExtraction.jobId(sha,"source-a","content://tree","parent","output")
        assertNotEquals(job,NexusArchiveFolderExtraction.jobId(sha,"source-b","content://tree","parent","output"))
        assertNotEquals(job,NexusArchiveFolderExtraction.jobId(sha,"source-a","content://tree","other","output"))
        assertNotEquals(job,NexusArchiveFolderExtraction.jobId(sha,"source-a","content://other","parent","output"))
        for(bad in listOf("..","/x","x/y","x\\y"," x","x ","x.",""))assertFalse(NexusArchiveFolderExtraction.validOutputName(bad))
        assertTrue(NexusArchiveFolderExtraction.validOutputName("Folder name"))
    }
    @Test fun directoriesPrecedeDescendantsAndUncertainCreationRequiresProof(){
        assertEquals(listOf("a","b","a/c","b/d","a/c/e"),
            NexusArchiveFolderExtraction.orderedDirectories(listOf("a/c/e","a/c","b/d","b","a","a/c")))
        assertTrue(NexusArchiveFolderExtraction.ambiguousCreateCanBind("CREATE_INTENT",true,true,true))
        assertFalse(NexusArchiveFolderExtraction.ambiguousCreateCanBind("CREATE_INTENT",true,true,false))
        assertFalse(NexusArchiveFolderExtraction.ambiguousCreateCanBind("CREATE_INTENT",true,false,true))
        assertFalse(NexusArchiveFolderExtraction.ambiguousCreateCanBind("VERIFIED",true,true,true))
    }
}
