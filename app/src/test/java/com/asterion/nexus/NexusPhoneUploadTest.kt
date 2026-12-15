package com.asterion.nexus

import com.azrael.pixivdumpsync.NduCloudQueue
import org.junit.Assert.*
import org.junit.Test

class NexusPhoneUploadTest {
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
}
