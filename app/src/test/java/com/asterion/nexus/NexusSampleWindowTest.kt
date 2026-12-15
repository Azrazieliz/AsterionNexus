package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CancellationException

class NexusSampleWindowTest {
    @get:Rule val folder=TemporaryFolder()

    private fun request(profile:String,row:JSONObject):JSONObject {
        val assets=JSONObject().put("initialCreator",JSONObject()).put("initialAnimation",JSONObject())
        return JSONObject().put("schema","asterion.initial-native-acquisition/1")
            .put("job","12345678-1234-1234-1234-123456789abc").put("profile",profile)
            .put("authority",JSONObject().put("maximumStorageBytes",8 shl 20))
            .put("proposal",JSONObject().put("architecture",JSONObject().put("source",
                JSONObject().put("ownedAssets",assets))))
            .put("samples",JSONArray().put(row))
    }

    private fun row()=JSONObject().put("stage","stage-0").put("evidence",JSONArray().put("f".repeat(64)))
        .put("fields",JSONObject().put("adjacency",JSONArray().put(-0.0).put(1000.0).put(2))
            .put("title","é / \n \"枝\"").put("note",JSONObject.NULL))

    @Test fun canonicalAndSymbolicObservationBytesRemainDistinctAndUnchanged(){
        val source=row()
        for(profile in listOf("E07","E04","E09")){
            val req=request(profile,source)
            val expected=if(profile=="E07")NexusCorpusProtocol.utf8(NexusCorpusProtocol.canonical(source))
                else NexusSymbolicRequest.value(source)
            val output=ByteArrayOutputStream()
            val pin=NexusSymbolicRequest.sample(req,source,output=output)
            assertArrayEquals(expected,output.toByteArray())
            assertEquals(NexusGenesisInput.sha(expected),pin.sha)
            assertEquals(expected.size,pin.bytes)
            assertEquals(pin,NexusSymbolicRequest.sample(req,source))
            assertTrue(runCatching{NexusSymbolicRequest.sample(req,source,expected.size-1L)}.isFailure)
        }
    }

    @Test fun largeAdmittedPageStagesOnceAndReopenNeverRepairsChangedBytes(){
        val sample=row()
        sample.getJSONObject("fields").put("originalHex","0123abcdef".repeat(140000))
        val req=request("E09",sample)
        val dir=folder.newFolder("spans").canonicalFile
        val store=NexusCreatorSpans(dir)
        val approved=store.stage(req){}
        val pin=approved.getJSONArray("samples").getJSONObject(0)
        assertTrue(pin.getInt("sampleBytes")>(1 shl 20))
        val file=File(dir,"sample-"+pin.getString("sampleSha256")+".json")
        val expected=ByteArrayOutputStream()
        NexusSymbolicRequest.stream(sample,expected)
        assertArrayEquals(expected.toByteArray(),file.readBytes())
        store.recheck(approved)
        assertTrue(NexusCorpusProtocol.same(approved,store.stage(req){}))
        assertEquals(1,dir.listFiles()!!.size)
        assertTrue(runCatching{store.recheck(approved){throw CancellationException()}}.exceptionOrNull()
            is CancellationException)
        file.writeBytes(byteArrayOf(1))
        assertTrue(runCatching{store.stage(req){}}.isFailure)
        assertArrayEquals(byteArrayOf(1),file.readBytes())
    }

    @Test fun changingSpaceAndInterruptedWritesCannotFinishAPartialPage(){
        val data=ByteArray(128 shl 10)
        val out=ByteArrayOutputStream()
        var observations=0
        val sink=NexusJournalWire.Pending(out,data.size.toLong(),{
            if(++observations==1)data.size.toLong() else 0L
        }){}
        assertTrue(runCatching{sink.write(data)}.exceptionOrNull() is NexusCreatorSpans.StorageUnavailable)
        assertEquals(64 shl 10,out.size())
        assertTrue(runCatching{sink.finish()}.isFailure)
        var checks=0
        val stopped=NexusJournalWire.Pending(ByteArrayOutputStream(),data.size.toLong(),{Long.MAX_VALUE}){
            if(++checks==2)throw CancellationException()
        }
        assertTrue(runCatching{stopped.write(data)}.exceptionOrNull() is CancellationException)
        assertTrue(runCatching{stopped.finish()}.isFailure)
    }

    @Test fun signedFramesDistinguishImpossibleSizesFromLivePressure(){
        assertEquals(1008L,NexusJournalWire.signedLength(900,100,true))
        assertTrue(runCatching{NexusJournalWire.signedLength(Int.MAX_VALUE,100,false)}.exceptionOrNull()
            is IllegalArgumentException)
        assertTrue(runCatching{NexusJournalWire.signedLength(900,0,true)}.isFailure)
        assertTrue(runCatching{NexusJournalWire.signedLength(33 shl 20,100,true)}.isFailure)
        assertEquals((33L shl 20)+108,NexusJournalWire.signedLength(33 shl 20,100,false))
        assertTrue(runCatching{NexusJournalWire.admit(900,899)}.exceptionOrNull()
            is NexusResidentBudget.MemoryPressure)
    }
}
