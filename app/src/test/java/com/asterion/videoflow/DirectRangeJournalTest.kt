package com.asterion.videoflow

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files

class DirectRangeJournalTest {
    private val url="https://fixture.invalid/original.mp4?token=private"
    private val original=ByteArray(16384){(it*17).toByte()}
    private val tag="\"immutable-1\""

    private fun stage(body:(File)->Unit){
        val directory=Files.createTempDirectory("nexus-direct").toFile()
        try{body(directory)}finally{directory.deleteRecursively()}
    }

    private inner class Reply(val payload:ByteArray,val range:String?=null,
                              val validator:String?=tag,val size:Long=payload.size.toLong(),
                              val status:Int=if(range==null)200 else 206):
        HttpURLConnection(URL(this@DirectRangeJournalTest.url)){
        override fun connect(){}
        override fun disconnect(){}
        override fun usingProxy()=false
        override fun getResponseCode()=status
        override fun getContentType()="video/mp4"
        override fun getContentLengthLong()=size
        override fun getInputStream()=ByteArrayInputStream(payload)
        override fun getHeaderField(name:String?)=when(name){
            "ETag"->validator
            "Content-Range"->range
            else->null
        }
    }

    private fun transfer(dir:File,vararg replies:Reply):File {
        val queue=replies.iterator()
        return NativeMediaDownloader.download(url,null,dir,
            connection={address->assertEquals(url,address);queue.next()},durableDirect=true)
    }

    private fun interrupted(dir:File,validator:String?=tag){
        val half=Reply(original.copyOf(8192),validator=validator,size=original.size.toLong())
        assertTrue(runCatching{transfer(dir,half)}.isFailure)
        assertFalse(File(dir,"video.mp4").exists())
    }

    @Test fun ordinaryVideoRejectsARepeatedCappedOverlapAndKeepsTheSavedPrefix()=stage{dir->
        fun ordinary(vararg replies:Reply):File{
            val queue=replies.iterator()
            return NativeMediaDownloader.download(url,null,dir,connection={ exactURL->
                assertEquals(url,exactURL)
                check(queue.hasNext()){"Repeated request after a non-advancing range"}
                queue.next()
            })
        }
        val head=Reply(original.copyOf(64),"bytes 0-63/16384")
        val repeated=Reply(original.copyOf(64),"bytes 0-63/16384")
        val stalled=assertThrows(java.io.IOException::class.java){ordinary(head,repeated)}
        assertTrue(stalled.message.orEmpty().contains("did not advance"))
        assertEquals("bytes=0-",repeated.getRequestProperty("Range"))
        assertEquals(tag,repeated.getRequestProperty("If-Range"))
        assertArrayEquals(original.copyOf(64),File(dir,"native_original.mp4.part").readBytes())
        assertFalse(File(dir,"video.mp4.receipt").exists())
        val middle=Reply(original.copyOf(8192),"bytes 0-8191/16384")
        val tail=Reply(original.copyOfRange(8128,16384),"bytes 8128-16383/16384")
        assertArrayEquals(original,ordinary(middle,tail).readBytes())
        assertEquals("bytes=8128-",tail.getRequestProperty("Range"))
    }

    @Test fun ordinaryVideoMayFinishAnAlreadyCompletePrefixWithFinalExactOverlap()=stage{dir->
        File(dir,"native_original.mp4.part").writeBytes(original)
        File(dir,"native_original.mp4.origin").writeText(DirectRangeJournal.digest(url))
        File(dir,"native_original.mp4.etag").writeText(tag)
        val reply=Reply(original.copyOfRange(16320,16384),"bytes 16320-16383/16384")
        val file=NativeMediaDownloader.download(url,null,dir,connection={ address->
            assertEquals(url,address)
            reply
        })
        assertEquals("bytes=16320-",reply.getRequestProperty("Range"))
        assertArrayEquals(original,file.readBytes())
    }

    @Test fun stageIdentityIsJobSourceAndRefererSpecific(){
        val key=NexusDirectAcquisition.stageId("job",url,null)
        assertEquals(key,NexusDirectAcquisition.stageId("job",url,null))
        assertNotEquals(key,NexusDirectAcquisition.stageId("other",url,null))
        assertNotEquals(key,NexusDirectAcquisition.stageId("job",url+"2",null))
        assertNotEquals(key,NexusDirectAcquisition.stageId("job",url,"https://other.invalid/"))
        assertTrue(key.matches(Regex("[a-f0-9]{64}")))
    }

    @Test fun retryUsesOnlyDigestVerifiedTailAndExactValidator()=stage{dir->
        interrupted(dir)
        File(dir,"native_original.mp4.part").appendBytes(byteArrayOf(1,2,3))
        val response=Reply(original.copyOfRange(8128,16384),"bytes 8128-16383/16384")
        val media=transfer(dir,response)
        assertEquals("bytes=8128-",response.getRequestProperty("Range"))
        assertEquals(tag,response.getRequestProperty("If-Range"))
        assertArrayEquals(original,media.readBytes())
    }

    @Test fun ownerStopDuringResponseHeadersDoesNotDiscardVerifiedRangeOrRequestAgain()=stage{dir->
        interrupted(dir)
        val stop=DirectTransportStop{it.invoke()}
        var stopped=false
        var disconnected=false
        var issued=0
        val response=object:HttpURLConnection(URL(this@DirectRangeJournalTest.url)){
            override fun connect(){}
            override fun usingProxy()=false
            override fun disconnect(){disconnected=true}
            override fun getResponseCode():Int{
                stopped=true
                stop.stop()
                assertTrue(disconnected)
                return 416
            }
        }
        val failure=runCatching{
            NativeMediaDownloader.download(url,null,dir,connection={issued++;response},
                cancelled={stopped},durableDirect=true,watch=stop::watch)
        }.exceptionOrNull()
        assertTrue(failure is java.util.concurrent.CancellationException)
        assertEquals(1,issued)
        assertFalse(File(dir,"video.mp4.receipt").exists())
        val current=Reply(original.copyOfRange(8128,16384),"bytes 8128-16383/16384")
        assertArrayEquals(original,transfer(dir,current).readBytes())
        assertEquals("bytes=8128-",current.getRequestProperty("Range"))
        assertEquals(tag,current.getRequestProperty("If-Range"))
    }

    @Test fun sameLengthMutationInEarlierPrefixRestarts()=stage{dir->
        interrupted(dir)
        java.io.RandomAccessFile(File(dir,"native_original.mp4.part"),"rw").use{it.write(99)}
        val full=Reply(original)
        assertArrayEquals(original,transfer(dir,full).readBytes())
        assertNull(full.getRequestProperty("Range"))
    }

    @Test fun weakOrMissingValidatorsNeverAuthorizePartialReuse()=stage{dir->
        interrupted(dir,"W/"+tag)
        val full=Reply(original)
        transfer(dir,full)
        assertNull(full.getRequestProperty("Range"))
    }

    @Test fun impossibleReplacementDoesNotEraseAnAlreadyVerifiedPrefix()=stage{dir->
        interrupted(dir)
        val prefix=File(dir,"native_original.mp4.part")
        val before=prefix.readBytes()
        val full=Reply(original,validator="\"replacement\"",size=Long.MAX_VALUE)
        val failure=assertThrows(java.io.IOException::class.java){transfer(dir,full)}
        assertTrue(failure.message.orEmpty().contains("storage"))
        assertArrayEquals(before,prefix.readBytes())
        val tail=Reply(original.copyOfRange(8128,16384),"bytes 8128-16383/16384")
        assertArrayEquals(original,transfer(dir,tail).readBytes())
        assertEquals("bytes=8128-",tail.getRequestProperty("Range"))
        assertEquals(tag,tail.getRequestProperty("If-Range"))
    }

    @Test fun phoneReserveDoesNotRequireSpaceForTwoCompleteFiles(){
        val usable=10L shl 30
        val room=com.asterion.nexus.NexusPhoneBudget.spendableFrom(usable)
        NativeMediaDownloader.requireDirectSpace(usable,room)
        assertThrows(java.io.IOException::class.java){NativeMediaDownloader.requireDirectSpace(usable,room+1L)}
        assertThrows(java.io.IOException::class.java){NativeMediaDownloader.requireDirectSpace(0L,1L)}
        assertThrows(java.io.IOException::class.java){NativeMediaDownloader.requireDirectSpace(usable,-1L)}
        // The reclaimed prefix can cover the replacement, but cannot be
        // counted twice or used to spend the phone reserve.
        NativeMediaDownloader.requireDirectSpace(256L shl 20,1L shl 30,1L shl 30)
        assertThrows(java.io.IOException::class.java){
            NativeMediaDownloader.requireDirectSpace(1L shl 20,1L shl 30,1L shl 30)
        }
    }

    @Test fun stalledOrInvalidFullReplacementRetainsTheOnlyProvenRevision()=stage{dir->
        interrupted(dir)
        val prefix=File(dir,"native_original.mp4.part")
        val ranges=File(dir,prefix.name+".ranges")
        val data=prefix.readBytes()
        val ledger=ranges.readBytes()
        val next="\"new\""
        for(response in listOf(Reply(ByteArray(0),validator=next),
            Reply(original.copyOf(127),validator=next,size=original.size.toLong()),
            Reply(original,validator=next,size=original.size.toLong()-1),
            Reply(ByteArray(131073),validator=next,size=131072L),
            Reply("<html>Sign in first</html>".toByteArray(),validator=next),
            Reply("#EXTM3U\n#EXTINF:7.0".toByteArray(),validator=next,size=-1L))){
            assertThrows(java.io.IOException::class.java){transfer(dir,response)}
            assertEquals(tag,response.getRequestProperty("If-Range"))
            assertArrayEquals(data,prefix.readBytes())
            assertArrayEquals(ledger,ranges.readBytes())
        }
        val tail=Reply(original.copyOfRange(8128,16384),"bytes 8128-16383/16384")
        assertArrayEquals(original,transfer(dir,tail).readBytes())
        assertEquals("bytes=8128-",tail.getRequestProperty("Range"))
    }

    @Test fun replacementReplaysInspectedBytesOnceAndNeverAppendsAnOlderPrefix(){
        for(length in listOf(16384,131072,131131)){
            stage{dir->
                interrupted(dir)
                val fresh=ByteArray(length){(it*11).toByte()}
                val full=Reply(fresh,validator="\"new\"")
                assertArrayEquals(fresh,transfer(dir,full).readBytes())
                assertEquals("bytes=8128-",full.getRequestProperty("Range"))
            }
        }
    }

    @Test fun stoppingAfterPreparingReplacementMetadataRetainsPriorBytesAndProof()=stage{dir->
        interrupted(dir)
        val part=File(dir,"native_original.mp4.part")
        val ledger=File(dir,part.name+".ranges")
        val originalData=part.readBytes()
        val originalProof=ledger.readBytes()
        val journal=DirectRangeJournal(part,DirectRangeJournal.digest(url))
        journal.recover{false}
        assertThrows(java.util.concurrent.CancellationException::class.java){
            journal.begin(url,"\"new\"",original.size.toLong()){throw java.util.concurrent.CancellationException()}
        }
        assertArrayEquals(originalData,part.readBytes())
        assertArrayEquals(originalProof,ledger.readBytes())
        assertFalse(File(dir,ledger.name+".new").exists())
    }

    @Test fun refusalAndFailedRestartPreserveTheVerifiedPrefixAndProof(){
        for(refused in listOf(Reply(byteArrayOf(),status=412), Reply(byteArrayOf(),status=416),
            Reply(original.copyOfRange(8128,16384),"bytes 8128-16383/16384","\"new\""))){
            stage{dir->
                interrupted(dir)
                val part=File(dir,"native_original.mp4.part")
                val ledger=File(dir,part.name+".ranges")
                val prefix=part.readBytes()
                val proof=ledger.readBytes()
                val broken=Reply(original.copyOf(21),validator="\"new\"",size=original.size.toLong())
                assertThrows(java.io.IOException::class.java){transfer(dir,refused,broken)}
                assertEquals("bytes=8128-",refused.getRequestProperty("Range"))
                assertNull(broken.getRequestProperty("Range"))
                assertNull(broken.getRequestProperty("If-Range"))
                assertArrayEquals(prefix,part.readBytes())
                assertArrayEquals(proof,ledger.readBytes())
                assertFalse(File(dir,"video.mp4.receipt").exists())
                val valid=Reply(original.copyOfRange(8128,16384),"bytes 8128-16383/16384")
                assertArrayEquals(original,transfer(dir,valid).readBytes())
                assertEquals(tag,valid.getRequestProperty("If-Range"))
            }
        }
    }

    @Test fun freshCappedRevisionCanContinueAfterRangeRefusal()=stage{dir->
        interrupted(dir)
        val v2=original.copyOf().apply{this[14]=9}
        val fresh=Reply(v2.copyOf(4096),"bytes 0-4095/16384","\"new\"")
        val tail=Reply(v2.copyOfRange(4032,16384),"bytes 4032-16383/16384","\"new\"")
        assertArrayEquals(v2,transfer(dir,Reply(byteArrayOf(),status=416),fresh,tail).readBytes())
        assertNull(fresh.getRequestProperty("Range"))
        assertNull(fresh.getRequestProperty("If-Range"))
        assertEquals("bytes=4032-",tail.getRequestProperty("Range"))
        assertEquals("\"new\"",tail.getRequestProperty("If-Range"))
    }

    @Test fun changedRevisionOrTotalCannotAppendEvenWithMatchingOverlap(){
        for((etag,total) in listOf(null to 16384,"\"v2\"" to 16384,tag to 16385)){
            stage{dir->
                interrupted(dir)
                val different=original.copyOf().apply{this[30]=99}
                val stale=Reply(original.copyOfRange(8128,16384),"bytes 8128-16383/$total",etag)
                val fresh=Reply(different,validator="\"v2\"")
                assertArrayEquals(different,transfer(dir,stale,fresh).readBytes())
                assertNull(fresh.getRequestProperty("Range"))
            }
        }
    }

    @Test fun queryOnlyRedirectPreservesExactOriginalAndValidatorScope()=stage{dir->
        val link="https://fixture.invalid/deep/a%2Fb%20copy.mp4?ticket=old"
        val target=link.substringBefore('?')+"?ticket=a%2Bb%3D&part=2"
        val calls=mutableListOf<String>()
        val redirect=object:HttpURLConnection(URL(link)){
            override fun connect(){}
            override fun disconnect(){}
            override fun usingProxy()=false
            override fun getResponseCode()=302
            override fun getHeaderField(name:String?)=if(name=="Location")"?ticket=a%2Bb%3D&part=2#local" else null
        }
        fun get(reply:Reply)=NativeMediaDownloader.download(link,null,dir,connection={address->
            calls+=address
            when(address){link->redirect;target->reply;else->error("Unexpected selection")}
        },durableDirect=true)
        assertTrue(runCatching{get(Reply(original.copyOf(8192),size=original.size.toLong()))}.isFailure)
        val tail=Reply(original.copyOfRange(8128,16384),"bytes 8128-16383/16384")
        assertArrayEquals(original,get(tail).readBytes())
        assertEquals(listOf(link,target,link,target),calls)
        assertNull(redirect.getRequestProperty("If-Range"))
        assertNull(redirect.getRequestProperty("Range"))
        assertEquals(tag,tail.getRequestProperty("If-Range"))
        assertEquals("bytes=8128-",tail.getRequestProperty("Range"))
    }

    @Test fun changedOverlapRestartsWithoutMixingEvenWhenValidatorLies()=stage{dir->
        interrupted(dir)
        val different=original.copyOf().apply{this[30]=99;this[8130]=77}
        val stale=Reply(different.copyOfRange(8128,16384),"bytes 8128-16383/16384")
        val fresh=Reply(different)
        assertArrayEquals(different,transfer(dir,stale,fresh).readBytes())
        assertEquals("bytes=8128-",stale.getRequestProperty("Range"))
        assertNull(fresh.getRequestProperty("Range"))
        assertNull(fresh.getRequestProperty("If-Range"))
    }

    private fun stopAfterTransportEof(dir:File):File {
        val ledger=File(dir,"native_original.mp4.part.ranges")
        fun eofRecorded():Boolean=ledger.isFile&&java.io.RandomAccessFile(ledger,"r").use{
            if(it.length()<36L)false else{it.seek(it.length()-36L);it.readInt()==0}
        }
        assertThrows(java.util.concurrent.CancellationException::class.java){
            NativeMediaDownloader.download(url,null,dir,connection={Reply(original)},
                durableDirect=true,cancelled=::eofRecorded)
        }
        assertTrue(eofRecorded())
        assertFalse(File(dir,"video.mp4.receipt").exists())
        assertArrayEquals(original,File(dir,"native_original.mp4.part").readBytes())
        return ledger
    }

    @Test fun exactEofRestartsLocallyBeforeFinalReceiptExists()=stage{dir->
        stopAfterTransportEof(dir)
        val media=transfer(dir) // Any provider request is a test failure.
        assertArrayEquals(original,media.readBytes())
        assertTrue(NativeMediaReceipt.matches(media,File(dir,"video.mp4.receipt")))
    }

    @Test fun damagedEofProofCannotPromoteAFullSizedPrefix()=stage{dir->
        val ledger=stopAfterTransportEof(dir)
        java.io.RandomAccessFile(ledger,"rw").use{
            val last=it.length()-1
            it.seek(last);val value=it.readUnsignedByte()
            it.seek(last);it.write(value xor 1)
        }
        val tail=Reply(original.copyOfRange(16320,16384),"bytes 16320-16383/16384")
        assertArrayEquals(original,transfer(dir,tail).readBytes())
        assertEquals("bytes=16320-",tail.getRequestProperty("Range"))
    }

    @Test fun stoppingReceiptReadbackNeverRevokesACompletedTransfer()=stage{dir->
        val media=transfer(dir,Reply(original))
        val proof=File(dir,"video.mp4.receipt")
        assertThrows(java.util.concurrent.CancellationException::class.java){
            NativeMediaDownloader.download(url,null,dir,connection={error("Unexpected second transfer")},
                durableDirect=true,cancelled={true})
        }
        assertTrue(NativeMediaReceipt.matches(media,proof))
        assertEquals(media,transfer(dir))
    }

    @Test fun nonAdvancingOrWrongSizedChunksAreRefused()=stage{dir->
        interrupted(dir)
        val repeated=Reply(original.copyOfRange(8128,8192),"bytes 8128-8191/16384")
        assertTrue(runCatching{transfer(dir,repeated)}.isFailure)
        val truncated=Reply(original.copyOfRange(8128,8193),"bytes 8128-16383/16384")
        assertTrue(runCatching{transfer(dir,truncated)}.isFailure)
        assertFalse(File(dir,"video.mp4").exists())
    }

    @Test fun measurementsSubtractResumeOverlapAndNeverInventAChunkedTotal()=stage{dir->
        interrupted(dir)
        val seen=mutableListOf<Pair<Long,Long?>>()
        val resume=Reply(original.copyOfRange(8128,16384),"bytes 8128-16383/16384")
        NativeMediaDownloader.download(url,null,dir,connection={resume},durableDirect=true,
            measured={size,total->seen.add(size to total)})
        assertEquals(8192L to 16384L,seen.first())
        assertEquals(16384L to 16384L,seen.last())
        assertTrue(seen.all{it.first<=16384L})
        stage{fresh->
            seen.clear()
            NativeMediaDownloader.download(url,null,fresh,connection={Reply(original,size=-1L)},
                durableDirect=true,measured={size,total->seen.add(size to total)})
            assertTrue(seen.any{it.first>0 && it.second==null})
            assertEquals(16384L to 16384L,seen.last())
        }
    }
}
