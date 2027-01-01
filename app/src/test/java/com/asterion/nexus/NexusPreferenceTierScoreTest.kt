package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusPreferenceTierScoreTest {
    private val t=NexusPreferenceTiers
    private fun score(vararg values:Int)=NexusPreferenceTiers.Score(values.sumOf{it.toLong()},values.size.toLong(),values.size.toLong(),0)
    @Test fun adoPreservesExactAggregateAndRoundsOnlyDisplay(){
        val result=score(100,90,85)
        assertEquals(275L,result.sum)
        assertEquals(3L,result.count)
        assertEquals(91.66666666666667,result.average!!,1e-12)
        assertEquals(92,result.display)
        assertEquals("EX",result.tier)
        assertEquals("SS",score(89,90).tier) // displayed +90, actual is 89.5
        assertEquals(90,score(89,90).display)
    }
    @Test fun signedBoundariesAreExactIncludingNeutralAndMinusFifty(){
        val expected=listOf(100 to "EX",90 to "EX",89 to "SS",80 to "SS",79 to "S",60 to "S",
            59 to "A",40 to "A",39 to "B",20 to "B",19 to "C",0 to "C",-19 to "C",-20 to "D",
            -39 to "D",-40 to "E",-50 to "E",-59 to "E",-60 to "F",-100 to "F")
        expected.forEach{(n,tier)->assertEquals("score=$n",tier,score(n).tier)}
        assertEquals(-92,score(-91,-92).display)
        assertEquals(0,score(-100,100).display)
        assertNull(NexusPreferenceTiers.Score(0,0,0,0).average)
        assertNull(NexusPreferenceTiers.Score(0,0,0,0).display)
        assertNull(NexusPreferenceTiers.Score(0,0,0,0).tier)
    }
    @Test fun typedPresentationKeepsMeaningfulDomainsAndOmitsTechnicalAuthority(){
        fun term(domain:String,role:String,key:String,value:String)=t.term(domain,NexusPersonalUnderstanding.Facet(role,key,value))
        assertEquals("music-artists",term("Audio","observed","artist","Ado")?.category)
        assertEquals("illustration-artists",term("Artworks","observed","artist","Ado")?.category)
        assertEquals("Ado",term("Audio","observed","artist","Ado")?.name)
        assertEquals("ado",term("Audio","observed","artist","ＡＤＯ")?.key)
        assertEquals("models",term("Porn","observed","actress","Person")?.category)
        assertEquals("models",term("Porn","observed","model","Person")?.category)
        assertEquals("tags",term("Artworks","observed","feature","Factual characteristic")?.category)
        assertEquals("tags",term("Artworks","observed","classification","SFW")?.category)
        assertNull(term("Books","observed","author","Name"))
        assertNull(term("Audio","observed","composer","Name"))
        assertNull(term("Audio","observed","instrument","Name"))
        assertNull(term("Artworks","owner-quality-dimension","technical-quality","quality"))
        assertNull(term("Recommendations","recommendation-relevance","candidate","Ado"))
    }
}
