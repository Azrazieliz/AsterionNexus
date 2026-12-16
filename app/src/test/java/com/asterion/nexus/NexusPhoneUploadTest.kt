package com.asterion.nexus

import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduBoundUpload
import org.junit.Assert.*
import org.junit.Test

class NexusPhoneUploadTest {
    @Test fun reusableStorageStillNeedsAPartAndAtomicJournalReplacement(){
        val journal=2L*NduBoundUpload.MAX_JOURNAL_BYTES
        val mib=1024L*1024L
        assertEquals(journal+13L,NduBoundUpload.transferRoom(13L))
        assertEquals(journal+4*mib,NduBoundUpload.transferRoom(4096*mib))
        assertEquals(journal+8*mib,NduBoundUpload.transferRoom(4096*mib+1))
        assertEquals(journal+128*mib,NduBoundUpload.transferRoom(128*1024*mib))
        assertTrue(runCatching{NduBoundUpload.transferRoom(128*1024*mib+1)}.isFailure)
    }

    @Test fun pickerReportsOnlyIndividualFailuresAndNeverKeepsASubsetAfterAccessLoss(){
        val result=NexusPhoneUpload.inspectPicked(4,{}){
            when(it){
                1->throw NexusPhoneUpload.Refused("Virtual document")
                2->throw java.io.IOException("/private/provider/path")
                else->it
            }
        }
        assertEquals(listOf(0,3),result.ready)
        assertEquals(listOf(2,3),result.unavailable.keys.toList())
        assertEquals("Virtual document",result.unavailable[2])
        assertFalse(result.unavailable.values.any{it.contains("private")})
        for(error in listOf(SecurityException(),java.io.InterruptedIOException(),IllegalStateException())){
            assertSame(error,runCatching{NexusPhoneUpload.inspectPicked(3,{}){if(it==1)throw error else it}}.exceptionOrNull())
        }
        var scanned=0
        val lost=runCatching{NexusPhoneUpload.inspectPicked(3,{if(scanned>0)throw SecurityException()}){scanned++}}
        assertTrue(lost.exceptionOrNull() is SecurityException)
        assertEquals(1,scanned)
    }

    @Test fun onlyConcreteCompleteLocalDocumentLineagesAreInspected(){
        val storage="com.android.externalstorage.documents"
        val downloads="com.android.providers.downloads.documents"
        val media="com.android.providers.media.documents"
        fun source(provider:String,id:String,flags:Int=0)=NexusPhoneUpload.origin(provider,id,flags)
        assertEquals(NexusPhoneUpload.Origin.VOLUME,source(storage,"primary:Download/Été.txt"))
        assertEquals(NexusPhoneUpload.Origin.VOLUME,source(storage,"A52C-19AC:Album/1.mp4"))
        assertEquals(NexusPhoneUpload.Origin.VOLUME,source(downloads,"raw:/storage/emulated/0/Download/clip.wav"))
        assertEquals(NexusPhoneUpload.Origin.MEDIA_ROW,source(media,"image:57"))
        assertEquals(NexusPhoneUpload.Origin.MEDIA_ROW,source(downloads,"msf:251"))
        assertEquals(NexusPhoneUpload.Origin.DOWNLOAD_ROW,source(downloads,"42"))
        assertNull(source(storage,"primary:Folder/../Other"))
        assertNull(source(storage,"cloud:1"))
        assertNull(source(downloads,"raw:/data/com.other"))
        assertNull(source(media,"picker:1"))
        assertNull(source(media,"image:9223372036854775808"))
        assertNull(source("third.party.documents","primary:word.txt"))
        assertNull(source(storage,"primary:Album/file",android.provider.DocumentsContract.Document.FLAG_PARTIAL))
        assertNull(source(media,"image:57",android.provider.DocumentsContract.Document.FLAG_VIRTUAL_DOCUMENT))
    }

    @Test fun pickerMeasuresUnknownLocalPipesOnceAndRejectsChangedOrUnboundedFiles(){
        val abc="abc".toByteArray()
        val expected="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        val reports=mutableListOf<Pair<Long,Long>>()
        val measured=NexusPhoneUpload.inspectBytes(abc.inputStream(),null,3L,{false}){bytes,total->reports.add(bytes to total)}
        assertEquals(3L to expected,measured)
        assertEquals(3L to -1L,reports.first())
        assertEquals(3L to 3L,reports.last())
        assertEquals(measured,NexusPhoneUpload.inspectBytes(abc.inputStream(),3L,5L,{false}))
        for(extent in listOf(2L,4L))
            assertTrue(runCatching{NexusPhoneUpload.inspectBytes(abc.inputStream(),extent,5L,{false})}.isFailure)
        val more=ByteArray(20).inputStream()
        assertTrue(runCatching{NexusPhoneUpload.inspectBytes(more,null,5L,{false})}.isFailure)
        assertEquals(14,more.available())
        val cancelled=abc.inputStream()
        assertTrue(runCatching{NexusPhoneUpload.inspectBytes(cancelled,null,3L,{true})}.isFailure)
        assertEquals(3,cancelled.available())
        val stalled=object:java.io.ByteArrayInputStream(abc){
            override fun read(b:ByteArray,off:Int,len:Int)=0
        }
        assertTrue(runCatching{NexusPhoneUpload.inspectBytes(stalled,null,3L,{false})}.isFailure)
    }

    @Test fun onlyAnExactCleanReleaseMayUseTheComicRouteAndLegacyBooksMustBeUnique(){
        val comic="application/vnd.comicbook+zip"
        val book="application/epub+zip"
        fun allowed(kind:String,mime:String,category:String,bound:Long?,unique:Long=7,name:String?=null):Boolean{
            val source=if(mime==comic)"Original.cbz" else "Original.epub"
            return NexusCloudPublication.editionRoute(kind,mime,category,7,bound,unique,source,name?:source)
        }
        assertFalse(allowed("nexus-translation",comic,"phone-upload",7))
        assertFalse(allowed("nexus-translation",comic,"comics",7))
        assertFalse(allowed("nexus-comic-release",comic,"comics",7))
        assertFalse(allowed("nexus-comic-release",comic,"phone-upload",null))
        assertFalse(allowed("nexus-comic-release",comic,"phone-upload",8))
        assertTrue(allowed("nexus-comic-release",comic,"phone-upload",7,name="Edited.cbz"))
        assertFalse(allowed("nexus-comic-release",comic,"phone-upload",7,name="Anything.zip"))
        assertFalse(allowed("nexus-translation",book,"phone-upload",null))
        assertFalse(allowed("nexus-translation",book,"books",null,unique=-1))
        assertFalse(allowed("nexus-translation",book,"books",null,name="Lookalike.epub"))
        assertTrue(allowed("nexus-translation",book,"books",null))
        assertTrue(allowed("nexus-translation",book,"phone-upload",7,name="Edited.epub"))
    }

    @Test fun exactLibraryAndMovieLocationsCannotBeInferredOrOverrideARestrictedAlias(){
        fun allowed(kind:String,request:Long?=19L,restricted:Long=0L,category:String="phone-upload",
                    mime:String="video/mp4",name:String="Reviewed.MP4")=
            NexusCloudPublication.editionRoute(kind,mime,category,19L,request,restricted,"Saved.mp4",name)
        for(kind in listOf("document","torrent-local","device-direct","nexus-assembly","nexus-video-edit")){
            assertTrue(allowed(kind))
            assertFalse(allowed(kind,request=null))
            assertFalse(allowed(kind,request=20L))
            assertFalse(allowed(kind,category="books"))
            assertFalse(allowed(kind,category="videos"))
            assertFalse(allowed(kind,restricted=42L))
            assertFalse(allowed(kind,restricted=-1L))
        }
        assertFalse(allowed("nexus-assembly",mime="text/plain"))
        assertFalse(allowed("nexus-video-edit",name="Other.txt"))
        assertFalse(allowed("cloud-verified"))
        assertFalse(allowed("downloader/phone-upload"))
    }

    private val browser="11111111-1111-1111-1111-111111111111"
    private val upload="22222222-2222-2222-2222-222222222222"
    private val sha="a".repeat(64)
    private fun key(b:String=browser,u:String=upload,p:String="/Été 2.0",f:Long=42,
                    n:String="Série 1.txt",bytes:Long=17,digest:String=sha)=
        NexusOriginalStore.sourceKey(NexusPhoneUpload.source(b,u,p,f,n,bytes,digest))

    @Test fun reviewedIntakeCommitmentRequiresEveryDestinationAndSourceField(){
        val distinct=listOf(key(),key(b=upload),key(u=browser),key(p="/Été 2.1"),key(f=43),
            key(n="Série 2.txt"),key(bytes=16),key(digest="b".repeat(64)))
        assertEquals(distinct.size,distinct.distinct().size)
        assertEquals(key(),key())
    }

    @Test fun noRootNoTruncationNoSilentRenameNoMissingIdentity(){
        listOf<()->String>({key(p="/")},{key(p="/Music/")},{key(p="/Music/../Other")},
            {key(n="directory/name.wav")},{key(n="bad\nname")},{key(n=" unsafe ")},{key(f=0)},
            {key(u="")},{key(b="")},{key(bytes=0)},{key(digest="")}).forEach{attempt->
            assertTrue(runCatching{attempt()}.isFailure)
        }
    }

    @Test fun remoteNameConflictsRequireAnExplicitEditBeforeReview(){
        val names=listOf("Book.epub","Été.mp4","E\u0301TE\u0301.MP4")
        assertEquals(2,NexusPhoneUpload.firstNameToEdit(names))
        assertEquals(-1,NexusPhoneUpload.firstNameToEdit(names.take(2)+"Été 2.mp4"))
        for(name in listOf("two..mp4","x".repeat(181),"\u202efoo.png","nexus-folder-"+sha,"two\\parts.wav")){
            assertEquals(1,NexusPhoneUpload.firstNameToEdit(listOf("First.png",name)))
        }
    }

    @Test fun historyIsNotEvidenceThatTheNewRequestWasSent(){
        fun status(phase:String,proof:Boolean=false)=NexusPhoneUploadActions.summary(
            NduCloudQueue.NexusPublication("content://example","File",phase,null,17,null,upload,"k",proof,
                "/Music",6,2,42,null,0,null,null,0,0,0))
        assertTrue(status("CANCELLED").contains("not restarted"))
        assertTrue(status("PAUSED").startsWith("Paused"))
        assertTrue(status("VERIFIED").startsWith("Needs verification"))
        assertTrue(status("VERIFIED",true).startsWith("Existing verified receipt"))
        assertTrue(status("PENDING").contains("queue"))
    }

    @Test fun matchingPhoneReceiptsAndTerminalRequestsNeverSubstituteAnotherEdition(){
        val saved=NduCloudQueue.NexusPublication("content://example/original/"+sha,"Book.epub","VERIFIED",null,
            17,"/Books/Book.epub",upload,"phone-upload:exact",true,"/Books",6,2,42,18,1,"b".repeat(32),sha,
            0,0,0,oneOffEpoch=7,editionLocation=39)
        for(state in listOf("VERIFIED","CANCELLED","PAUSED","VERIFY_PENDING","PENDING")){
            val row=saved.copy(state=state)
            assertSame(row,NexusPhoneUpload.requirePhoneSubject(row,"/Books",39L))
            for(other in listOf(40L,null)){
                val issue=runCatching{NexusPhoneUpload.requirePhoneSubject(row,"/Books",other)}.exceptionOrNull()
                assertTrue(issue is NexusPhoneUpload.Refused&&issue.reason.contains("different remote filename"))
            }
        }
        val legacy=saved.copy(editionLocation=null)
        assertSame(legacy,NexusPhoneUpload.requirePhoneSubject(legacy,"/Books",null))
        assertTrue(runCatching{NexusPhoneUpload.requirePhoneSubject(legacy,"/Books",39L)}.exceptionOrNull() is NexusPhoneUpload.Refused)
        assertTrue(runCatching{NexusPhoneUpload.requirePhoneSubject(saved,"/Renamed",39L)}.exceptionOrNull() is NexusPhoneUpload.Refused)
    }
}
