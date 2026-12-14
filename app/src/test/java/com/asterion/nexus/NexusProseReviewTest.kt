package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusProseReviewTest {
    @Test fun correctionIsScopedToOneEditionAndOccurrence() {
        fun at(source:String="A",lang:String="ja",part:Int=2,member:String="book/3.xhtml",
               occurrence:Int=4,original:String="朝") =
            NexusProseReview.address(source,lang,part,member,occurrence,original)
        assertEquals(at(),at())
        val variants=listOf(at(source="B"),at(lang="ko"),at(part=1),at(member="book/4.xhtml"),
            at(occurrence=5),at(original="晩"))
        variants.forEach { assertNotEquals(at(),it) }
        assertNotEquals(at(member="a1",occurrence=2),at(member="a",occurrence=12))
    }

    @Test fun correctionsRespectGlossaryAndSinglePassageBoundary() {
        val terms=mapOf("星" to "Star")
        assertEquals("The Star",NexusProseReview.validCorrection("星"," The Star ",terms))
        listOf("Stars","Star\nnext","星","Star\u0000","   ","Star\ud800").forEach {
            assertTrue(runCatching { NexusProseReview.validCorrection("星",it,terms) }.isFailure)
        }
    }

    @Test fun changingAnyAuthorityCannotReuseAnotherRun() {
        fun run(source:String="sha",base:String="engine:lore",lang:String="ja",epoch:Long=1) =
            NexusProseReview.run(source,NexusProseReview.revision(base,lang,epoch))
        listOf(run(source="other"),run(base="other:lore"),run(lang="ko"),run(epoch=2)).forEach {
            assertNotEquals(run(),it)
        }
    }
}
