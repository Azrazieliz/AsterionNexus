package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusGenesisPreviewSpansTest {
    private val weight="ab".toByteArray()
    private val original="cd".toByteArray()
    private val pack=weight+original+weight
    private fun typed(bytes:ByteArray)=NexusCorpusProtocol.hex(
        NexusGenesisInput.nativeDigest(bytes.size.toLong()).digest(bytes))
    private fun raw(bytes:ByteArray)=NexusGenesisInput.sha(bytes)
    private fun row(bytes:ByteArray,offset:Int)=JSONObject().put("kind",6).put("offset",offset)
        .put("length",bytes.size).put("expectedDigest",typed(bytes)).put("expectedSha256",raw(bytes))
    private fun chunks()=JSONArray().put(row(weight,0)).put(row(original,2)).put(row(weight,4))
    private fun index(rows:JSONArray,excluded:Set<String> = emptySet(),resolver:Set<String> = emptySet())=
        NexusGenesisSound.previewSpans(rows,setOf(typed(original)),setOf(raw(original)),resolver,excluded)

    @Test fun equalTensorValuesAtDistinctPhysicalOffsetsStillVerifyEveryCopy(){
        val rows=chunks()
        assertEquals(setOf(typed(weight),typed(original)),index(rows).keys)
        NexusGenesisJobs.verifyStream(pack.inputStream(),6,rows,true){}
        for(i in listOf(0,4)){
            val damaged=pack.clone().also{it[i]=0}
            assertThrows(IllegalArgumentException::class.java){
                NexusGenesisJobs.verifyStream(damaged.inputStream(),6,rows,true){}
            }
        }
    }

    @Test fun aliasesCannotChangeAnExtentOrHideDuplicateEvidenceOrExcludedBytes(){
        for((key,value) in listOf("length" to 3,"kind" to 1,"offset" to 0,"offset" to 4.0,
            "offset" to 5,"expectedSha256" to NexusCorpusProtocol.digest("unrelated"))){
            val rows=chunks()
            rows.getJSONObject(2).put(key,value)
            assertThrows(IllegalArgumentException::class.java){index(rows)}
        }
        assertThrows(IllegalArgumentException::class.java){index(chunks().put(row(original,6)))}
        for(pin in listOf(typed(weight),typed(original),raw(weight),raw(original))){
            assertThrows(IllegalArgumentException::class.java){index(chunks(),excluded=setOf(pin))}
        }
        assertThrows(IllegalArgumentException::class.java){index(chunks(),resolver=setOf(raw(weight)))}
    }
}
