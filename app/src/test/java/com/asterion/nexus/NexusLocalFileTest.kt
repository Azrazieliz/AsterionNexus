package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NexusLocalFileTest {
    @get:Rule val folder=TemporaryFolder()

    @Test fun onlyUnambiguousLocalExtentsAreReviewable(){
        val source=NexusPhoneUpload.Document("book.txt",8,"text/plain",NexusPhoneUpload.Origin.VOLUME)
        assertEquals(8L,NexusLocalFile.extent(source,-1))
        assertEquals(8L,NexusLocalFile.extent(source.copy(bytes=-1),8))
        assertNull(NexusLocalFile.extent(source.copy(bytes=-1),-1))
        assertTrue(runCatching{NexusLocalFile.extent(source,9)}.isFailure)
        assertTrue(runCatching{NexusLocalFile.extent(source,0)}.isFailure)
        val download=source.copy(origin=NexusPhoneUpload.Origin.DOWNLOAD_ROW)
        assertTrue(runCatching{NexusLocalFile.extent(download,-1)}.isFailure)
        assertTrue(NexusLocalFile.safeName("Été 01.epub"))
        for(bad in listOf(".","..","  book.txt","A\u202eB","a/b","x".repeat(257),"A\ud800"))
            assertFalse(NexusLocalFile.safeName(bad))
    }

    @Test fun disguisedPackagesNeverFallThroughToOrdinaryLibraryIntake(){
        fun inspect(bytes:ByteArray,name:String="notes.txt",mime:String="text/plain"):Boolean{
            val input=bytes.inputStream().buffered()
            return NexusLocalFile.packageOnly(name,mime,input).also{assertArrayEquals(bytes,input.readBytes())}
        }
        val note="ASTERION notes".toByteArray()
        assertFalse(inspect(note))
        assertTrue(inspect(note,"model.aststate"))
        assertTrue(inspect(note,mime=NexusAsterionPackage.MIME))
        assertTrue(inspect("ASTERION".toByteArray()+byteArrayOf(0,7)))
        assertTrue(inspect("ASTERION".toByteArray()+byteArrayOf(0,1,0,0,0,0,0,1)))
        assertTrue(inspect("SQLite format 3\u0000".toByteArray()+ByteArray(52)+"ASTR".toByteArray()))
    }

    @Test fun equalLengthReplacementCannotSatisfyOwnerReview(){
        val root=folder.newFolder()
        val (count,sha)=NexusPhoneUpload.measureDocument("abc".byteInputStream(),null,Long.MAX_VALUE,{false}){_,_->}
        fun save(value:String)=NexusOriginalStore.ingest(
            NexusReaderBooks.Bounded(value.byteInputStream(),count,{},{},{}),root,count,sha)
        assertTrue(runCatching{save("abd")}.isFailure)
        assertTrue(root.resolve("originals").listFiles().isNullOrEmpty())
        assertEquals(sha,save("abc").sha256)
        assertFalse(save("abc").created)
    }

    @Test fun pickerAndRestartMessagesNeverRecreateApprovals(){
        val file=NexusLocalFile()
        file.attach(false)
        assertTrue(file.pick())
        val selected=checkNotNull(file.state.value)
        assertFalse(file.pick())
        file.attach(true)
        assertSame(selected,file.state.value)
        file.supersede()
        assertNull(file.state.value)
        assertTrue(file.pick())
        assertFalse(file.dismiss(selected))
        val restarted=NexusLocalFile().apply{attach(true)}
        assertTrue(restarted.state.value is NexusLocalFile.Problem)
        assertFalse(restarted.pick())
    }
}
