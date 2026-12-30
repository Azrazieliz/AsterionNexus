package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusWritingMemoryTest {
    private fun passage(i:Int,text:String)=NexusWritingMemory.Passage(i,"sha$i",text.toByteArray().size.toLong(),NexusWritingMemory.profile(text))
    @Test fun rarerEvidenceReturnsEarlierPassagesRatherThanRecentDuplicates(){
        val candidates=listOf(passage(2,"The amber compass leads north."),passage(3,"The old lighthouse was burned."),
            passage(4,"The amber compass leads north."),passage(5,"The dinner ended."))
        val query=NexusWritingMemory.profile("The amber compass and lighthouse")
        val selected=NexusWritingMemory.select(query,candidates,1000)
        assertEquals(listOf(3,4),selected.map{it.section})
        assertEquals(emptyList<Int>(),NexusWritingMemory.select(query,candidates,1).map{it.section})
    }
    @Test fun japaneseWithoutWhitespaceContributesReusablePairs(){
        val query=NexusWritingMemory.profile("赤い宝石")
        val candidates=listOf(passage(2,"彼女は赤い宝石を隠した"),passage(3,"昨日の会議は終わった"))
        assertEquals(listOf(2),NexusWritingMemory.select(query,candidates,1000).map{it.section})
    }
    @Test fun unsegmentedThaiAndHangulMatchDifferentContainingPassages(){
        for((term,context,other) in listOf(
            Triple("แผนที่","เขาเก็บแผนที่ไว้ในกระเป๋า","อาหารเย็นเสร็จแล้ว"),
            Triple("비밀지도","그녀는비밀지도를숨겼다","오늘저녁식사를했다"))){
            val candidates=listOf(passage(2,context),passage(3,other))
            assertEquals(listOf(2),NexusWritingMemory.select(NexusWritingMemory.profile(term),candidates,1000).map{it.section})
        }
    }
    @Test fun exactExcerptMustMatchFullVerifiedSourceAndUnicodeBoundaries(){
        fun digest(bytes:ByteArray)=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){(it.toInt()and 255).toString(16).padStart(2,'0')}
        val text="before 星海 after";val original=text.toByteArray(Charsets.UTF_8);val sha=digest(original)
        val pin=NexusWritingMemory.Excerpt(2,sha,7,6,digest("星海".toByteArray(Charsets.UTF_8)))
        pin.verify(text,sha)
        check(runCatching{pin.verify("before 星原 after",sha)}.isFailure)
        val cut=original.copyOfRange(8,10)
        check(runCatching{pin.copy(startByte=8,bytes=2,excerptSha256=digest(cut)).verify(text,sha)}.isFailure)
    }
    @Test fun memoryProfileCacheReusesExactSourceAndReleasesWhenHeapShrinks(){
        var free=1_000_000L;val cache=NexusWritingMemory.Cache{free};var reads=0
        val source={reads++;"an amber compass"}
        val one=cache.acquire("sha",source)
        assertEquals(one,cache.acquire("sha",source));assertEquals(1,reads)
        val query=NexusWritingMemory.profile("compass")
        assertEquals(setOf("compass"),NexusWritingMemory.matching(one,query).frequencies.keys)
        free=0;assertEquals(one,cache.acquire("sha",source));assertEquals(2,reads)
    }

}
