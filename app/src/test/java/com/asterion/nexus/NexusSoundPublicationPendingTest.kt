package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSoundPublicationPendingTest{
    private val id="4b9b7801-45f1-4851-b2aa-e9fb6befa260"
    private val sha="a".repeat(64)
    private fun receipt():JSONObject{
        val native=JSONObject().put("schema","nexus.sound-arrangement/3").put("waveSha256",sha)
            .put("revision","b".repeat(64)).put("executable","c".repeat(64))
        return JSONObject().put("profile","E05").put("schema","nexus.generated-content/1").put("id",id)
            .put("revision",native.getString("revision")).put("executableSha256",native.getString("executable"))
            .put("project","").put("nativeResult",native).put("files",JSONArray().put(JSONObject()
                .put("file","output-0.wav").put("mime","audio/wav").put("bytes",100L).put("sha256",sha)))
    }
    @Test fun exactOrdinaryReceiptCreatesOneRecoverableLocator(){
        val observed=NexusSoundLibrary.pendingFromReceipt(receipt())!!
        assertEquals(id,observed.id);assertEquals(sha,observed.sha)
        assertEquals("nexus.sound-library-pending/1",observed.wire().getString("schema"))
    }
    @Test fun measuredOrOtherProfilesAreNotOrdinaryPublication(){
        val measured=receipt().apply{getJSONObject("nativeResult").put("measuredProduction",JSONObject())}
        assertNull(NexusSoundLibrary.pendingFromReceipt(measured))
        assertNull(NexusSoundLibrary.pendingFromReceipt(receipt().put("profile","E06")))
    }
    @Test fun exactVoicePerformanceGetsItsOwnDurableLocator(){
        val row=receipt().put("profile","E06").apply{
            getJSONObject("nativeResult").put("schema","nexus.vocal-phrases/1")
                .put("listeningReference","private text never exported")
        }
        val pending=NexusSoundLibrary.pendingFromReceipt(row)!!
        assertEquals("E06",pending.profile);assertEquals("voice-$id.json",pending.name())
        assertEquals("E06",pending.wire().getString("profile"));assertFalse(pending.wire().has("listeningReference"))
        row.getJSONObject("nativeResult").put("measuredProduction",JSONObject())
        assertNull(NexusSoundLibrary.pendingFromReceipt(row))
    }
    @Test fun rejectsChangedDigestAndProject(){
        assertThrows(IllegalArgumentException::class.java){
            NexusSoundLibrary.pendingFromReceipt(receipt().apply{getJSONObject("nativeResult").put("waveSha256","f".repeat(64))})
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusSoundLibrary.pendingFromReceipt(receipt().put("project","another project"))
        }
    }
    private fun artifacts():JSONObject{
        val flac="f".repeat(64)
        val stem="d".repeat(64)
        val list=listOf(Triple("audio/wav",sha,100L),Triple("audio/flac",flac,200L),Triple("audio/wav",stem,300L))
        val row=receipt().put("retention",JSONObject().put("schema","nexus.edition-output/1"))
        row.put("nativeResult",JSONObject().put("artifacts",JSONArray(list.map{(mime,digest,size)->
            JSONObject().put("mime",mime).put("sha256",digest).put("size",size)
        })))
        row.put("files",JSONArray(list.mapIndexed{index,(mime,digest,size)->
            JSONObject().put("mime",mime).put("sha256",digest).put("bytes",size)
                .put("file","output-$index."+if(mime=="audio/flac")"flac" else "wav")
        }))
        return row
    }
    @Test fun preservesRealMasterAndStemArtifactIdentities(){
        val pending=NexusSoundLibrary.pendingArtifactsFromReceipt(artifacts())
        assertEquals(listOf("output-0.wav","output-1.flac","output-2.wav"),pending.map{it.file})
        assertEquals(3,pending.map{it.name()}.distinct().size)
        assertEquals(listOf(sha,"f".repeat(64),"d".repeat(64)),pending.map{it.sha})
    }
    @Test fun rejectsArtifactMimeOrByteMismatch(){
        val bad=artifacts().apply{getJSONArray("files").getJSONObject(1).put("bytes",201L)}
        assertThrows(IllegalArgumentException::class.java){NexusSoundLibrary.pendingArtifactsFromReceipt(bad)}
        val measured=artifacts().apply{getJSONObject("nativeResult").put("measuredProduction",JSONObject())}
        assertTrue(NexusSoundLibrary.pendingArtifactsFromReceipt(measured).isEmpty())
    }
}
