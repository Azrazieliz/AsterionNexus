package com.asterion.writing

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class RetainedJournalTest {
    @Test fun integratedJournalReopensCanonicalIdsAndRequiresExactPriorFact(){
        val directory=Files.createTempDirectory("nexus-writer-journal").toFile()
        try{
            val file=File(directory,"project.journal")
            val projects=DurableProjects(ProjectJournal(file))
            projects.putUniverse(Universe("original-universe","Original universe","Private setting"))
            projects.establish(CanonFact("CH001469","status","present",0,"Established","chapter-one"))
            val reopened=DurableProjects(ProjectJournal(file))
            assertEquals("present",reopened.snapshot().canon.valueAt("CH001469","status",1))
            val before=file.readBytes()
            try{
                reopened.transition(CanonFact("CH001469","status","away",1,"Departure","chapter-two"),"unrelated")
                fail("A stale accepted fact must not be overwritten")
            }catch(expected:IllegalArgumentException){}
            assertArrayEquals(before,file.readBytes())
            reopened.transition(CanonFact("CH001469","status","away",1,"Departure","chapter-two"),"present")
            assertEquals("present",reopened.snapshot().canon.valueAt("CH001469","status",0))
            assertEquals("away",reopened.snapshot().canon.valueAt("CH001469","status",1))
        }finally{directory.deleteRecursively()}
    }
    @Test fun interruptedTailCannotBecomeAnAcceptedEvent(){
        val directory=Files.createTempDirectory("nexus-writer-tail").toFile()
        try{
            val file=File(directory,"project.journal")
            val journal=ProjectJournal(file)
            journal.append("retained.event","Exact original identity")
            file.appendBytes(byteArrayOf(0x41,0x57))
            assertTrue(journal.read().truncatedTail)
            val before=file.readBytes()
            try{journal.append("new.event","replacement");fail("Recovery must be explicit")}
            catch(expected:Exception){}
            assertArrayEquals(before,file.readBytes())
            // The donor API returns discarded bytes, independently of event count.
            assertEquals(2L,journal.recoverTruncatedTail())
            assertTrue(File(directory,"project.journal.truncated.bak").isFile)
            assertEquals("Exact original identity",ProjectJournal(file).read().records.single().payload)
        }finally{directory.deleteRecursively()}
    }
}
