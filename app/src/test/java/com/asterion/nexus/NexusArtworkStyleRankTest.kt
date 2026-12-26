package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.io.File

class NexusArtworkStyleRankTest {
    @Test fun exactGlobalParentScanExcludesHiddenColorAndMatchesNativeWire(){
        val file=File.createTempFile("actual-style-source",".rgba").absoluteFile
        try{
            file.writeBytes(intArrayOf(0,64,128,255,128,128,128,255,255,32,0,0,255,255,255,127).map(Int::toByte).toByteArray())
            val scan=NexusArtworkStyleRank.scan(file,2,2){}
            assertEquals("7ef1b81b3425e75650385cbbb7d2d21f2eda160c8a64b7028b42e60cf4168830",scan.rasterSha256)
            val actual=checkNotNull(scan.observation);assertEquals(3L,actual.visible)
            assertEquals("1deba4861195098017545a02ff0a15cf3c5518efc67045896546ca861efd9a9f",actual.histogramSha256)
            assertEquals(0L,actual.bins[1][32]);assertEquals(2L,actual.bins[2][128]);assertEquals(actual.histogramSha256,NexusArtworkStyleRank.from(actual.wire()).histogramSha256)
            val style=JSONObject().put("profile","K04").put("namespace","asterion:K04/example").put("revision","aa".repeat(32)).put("sha256","bb".repeat(32)).put("manifestChunk","cc".repeat(32)).put("model",JSONObject().put("kind","Tone"))
            val frame=actual.frame(style);val receipt=actual.receipt(style).put("globalToneApplied",true)
            NexusArtworkStyleRank.verify(frame,receipt)
            receipt.getJSONObject("style").put("revision","dd".repeat(32));assertThrows(IllegalArgumentException::class.java){NexusArtworkStyleRank.verify(frame,receipt)}
        }finally{file.delete()}
    }
}
