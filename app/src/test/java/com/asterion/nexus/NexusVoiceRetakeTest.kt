package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVoiceRetakeTest {
    @Test fun phraseReplacementShiftsOnlyTheSuffixClockUsingExactFrameCounts(){
        assertEquals(10000,NexusVoiceRetake.countAfter(10000,2010,2010))
        assertEquals(12401,NexusVoiceRetake.countAfter(10000,2010,4411))
        assertEquals(8500,NexusVoiceRetake.countAfter(10000,2010,510))
        assertThrows(IllegalArgumentException::class.java){NexusVoiceRetake.countAfter(10,11,1)}
        assertThrows(ArithmeticException::class.java){NexusVoiceRetake.countAfter(Int.MAX_VALUE,1,2)}
    }

    @Test fun onlyASignedExtentForThisExactPairCanReduceRemainingWork(){
        val key="b".repeat(64)
        val cursor=org.json.JSONObject().put("schema","nexus.voice-retake-prefix/1").put("binding",key)
            .put("extent",524288L).put("bytes",65536L)
        assertEquals(0L,NexusVoiceRetake.committedPrefix(null,key,524288L,524288L))
        assertEquals(65536L,NexusVoiceRetake.committedPrefix(cursor,key,524288L,100000L))
        check(runCatching{NexusVoiceRetake.committedPrefix(cursor,"c".repeat(64),524288L,100000L)}.isFailure)
        check(runCatching{NexusVoiceRetake.committedPrefix(cursor,key,524289L,100000L)}.isFailure)
        check(runCatching{NexusVoiceRetake.committedPrefix(cursor,key,524288L,65535L)}.isFailure)
        cursor.put("bytes",43L)
        check(runCatching{NexusVoiceRetake.committedPrefix(cursor,key,524288L,65536L)}.isFailure)
    }
}
