package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArtworkDirectionTest{
    @Test fun exactLiteralPageReceiptRejectsDroppedUnicodeAndMissingSuffix(){
        val text="月 light"
        val bytes=NexusCorpusProtocol.utf8(text)
        val hash=java.security.MessageDigest.getInstance("SHA-256")
        fun page(a:Int,z:Int,bridge:Boolean)=JSONObject().put("startByte",a).put("endByte",z).put("bridge",bridge)
            .put("tokenCount",z-a+2).put("literalSha256",NexusCorpusProtocol.hex(hash.digest(bytes.copyOfRange(a,z))))
        val pages=JSONArray().put(page(0,4,false)).put(page(0,6,true)).put(page(4,bytes.size,false))
        val proof=JSONObject().put("schema",NexusArtworkDirection.SCHEMA)
            .put("suppliedInstructionSha256",NexusCorpusProtocol.digest(text)).put("sourceSha256",NexusCorpusProtocol.digest(text))
            .put("sourceBytes",bytes.size).put("ordinaryKnowledgeDirection",false).put("pages",pages)
            .put("disjointPages",2).put("bridgePages",1).put("actualAcquiredEncoderPages",3)
            .put("auxiliaryGlobalPages",3).put("completeContextRosterPages",5).put("inventedText",false)
            .put("truncated",false).put("actualLiteralFlowExecuted",true)
        val answer=JSONObject().put("artworkCompleteDirection",proof)
            .put("artworkRelationalContext",JSONObject().put("totalPages",2).put("literalDirectionAuxiliaryPages",3))
        assertEquals(5L,NexusArtworkDirection.completeContextPages(answer))
        NexusArtworkDirection.verify(text,answer)
        pages.put(0,page(0,2,false)) // split UTF-8 scalar
        assertThrows(IllegalArgumentException::class.java){NexusArtworkDirection.verify(text,answer)}
        pages.put(0,page(0,4,false));pages.put(2,page(4,bytes.size-1,false))
        assertThrows(IllegalArgumentException::class.java){NexusArtworkDirection.verify(text,answer)}
    }
}
