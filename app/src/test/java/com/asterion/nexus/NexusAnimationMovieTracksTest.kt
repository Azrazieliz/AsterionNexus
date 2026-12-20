package com.asterion.nexus

import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAnimationMovieTracksTest {
    private fun hash(bytes:ByteArray)=
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    private val source=hash("exact APNG".toByteArray())
    private val rgba=hash("ordered pixels".toByteArray())
    private fun fixture(block:(File,JSONObject,Long)->Unit){
        val png=ByteArray(75){it.toByte()}
        val pcm=ByteArray(64){(2*it).toByte()}
        val index=ByteBuffer.allocate(16).putInt(16).putInt(0x6d6f6f76).putLong(0).array()
        val h=ByteBuffer.allocate(36).putInt(20).putInt(0x66747970).putInt(0x71742020).putInt(0)
            .putInt(0x71742020).putInt(1).putInt(0x6d646174).putLong(16L+png.size+pcm.size).array()
        val bytes=h+png+pcm+index
        val row=JSONObject().put("format","quicktime-png-sowt/1").put("channels",2)
            .put("audioFrames",pcm.size/4).put("audioOffset",36L+png.size).put("bytes",bytes.size.toLong())
            .put("sha256",hash(bytes)).put("pictureSamplesSha256",hash(png))
            .put("pcmSha256",hash(pcm)).put("indexSha256",hash(index))
        val file=File.createTempFile("nexus-movie-test-",".mov")
        try{file.writeBytes(bytes);block(file,row,index.size.toLong())}finally{file.delete()}
    }

    @Test fun oldReceiptReadsEveryRecordedRange(){
        fixture{file,row,_->
            assertTrue(NexusAnimationMovieTracks.verify(file,row,source,rgba) {})
            for(field in listOf("pictureSamplesSha256","pcmSha256","indexSha256")){
                val mismatched=JSONObject(row.toString()).put(field,hash(field.toByteArray()))
                assertFalse(NexusAnimationMovieTracks.verify(file,mismatched,source,rgba) {})
            }
        }
    }

    @Test fun newReceiptBindsTheExactPictureAndIndex(){
        fixture{file,row,index->
            assertTrue(runCatching{NexusAnimationMovieTracks.bind(row,source,rgba,index+1)}.isFailure)
            NexusAnimationMovieTracks.bind(row,source,rgba,index)
            assertTrue(NexusAnimationMovieTracks.verify(file,JSONObject(row.toString()),source,rgba) {})
            assertFalse(NexusAnimationMovieTracks.verify(file,row,hash("substitute".toByteArray()),rgba){})
            row.getJSONObject("nativeTrackReadback").put("indexOffset",38L)
            assertFalse(NexusAnimationMovieTracks.verify(file,row,source,rgba){})
        }
    }

    @Test fun exactCompletedMovieNeedsOnlyItsAuthenticatedBindingAndPhysicalTracks(){
        fixture{f,media,index->
            val file=f.canonicalFile
            val basis=hash("finished take, exact cues and picture".toByteArray())
            val rate=48000
            val cues=JSONArray().put(JSONObject().put("firstMixSample",0).put("endMixSample",16).put("gain",0.5))
            val frames=media.getLong("audioFrames")
            val size=media.getLong("bytes")
            media.put("rate",rate).put("placements",cues)
            NexusAnimationMovieTracks.bind(media,source,rgba,index)
            val receipt=JSONObject().put("schema","nexus.timed-movie-recovery/1").put("basis",basis).put("movie",media)
            var looks=0
            fun recover(cut:String=basis,clock:Int=rate,span:Long=frames,placements:JSONArray=cues,
                        limit:Long=size,picture:String=source,active:()->Unit={}):JSONObject?=
                NexusAnimationMovie.reopenCompleted(receipt,cut,clock,span,placements,limit,picture,rgba,{digest->
                    assertEquals(media.getString("sha256"),digest);looks++;file
                },active)
            assertNull(recover(cut=hash("different take".toByteArray())))
            assertNull(recover(clock=44100))
            assertNull(recover(span=frames-1))
            assertNull(recover(placements=JSONArray()))
            assertNull(recover(limit=size-1))
            assertEquals(0,looks)
            assertEquals(media,recover())
            assertEquals(1,looks)
            assertNull(recover(picture=hash("different APNG".toByteArray())))
            assertTrue(runCatching{recover(active={throw java.util.concurrent.CancellationException()})}
                .exceptionOrNull() is java.util.concurrent.CancellationException)
            val damaged=f.readBytes()
            damaged[media.getLong("audioOffset").toInt()]=5
            f.writeBytes(damaged)
            assertNull(recover())
            assertTrue(f.delete())
            assertNull(recover())
        }
    }

    @Test fun alteredAtomBoundsAndCancellationAreNotAccepted(){
        fixture{file,row,_->
            var calls=0
            assertTrue(runCatching{NexusAnimationMovieTracks.verify(file,row,source,rgba){
                if(++calls==4)throw InterruptedException()
            }}.exceptionOrNull() is InterruptedException)
            val changed=file.readBytes()
            changed[35]=(changed[35].toInt()+1).toByte()
            file.writeBytes(changed)
            row.put("sha256",hash(changed))
            assertFalse(NexusAnimationMovieTracks.verify(file,row,source,rgba){})
        }
    }
}
