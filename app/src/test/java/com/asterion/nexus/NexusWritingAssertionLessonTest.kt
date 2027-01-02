package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusWritingAssertionLessonTest {
    private fun row(root:String,first:String,second:String)=JSONObject().put("source",JSONObject().put("originalSha256",root))
        .put("first",first).put("second",second)
    @Test fun distinctPublicDomainAssertionsSupportReversedPolarityWithoutLearningTheLabelCue(){
        // Oscar Wilde, The Importance of Being Earnest, 1895, Gutenberg
        // and E. V. B., Days and Hours in a Garden, 1895, Gutenberg #69862.
        // These are actual independent source literals, not generated model output.
        val a="The sound of a piano is heard in the adjoining room."
        val z="The Garden is a mute Gospel."
        val earlier="The room is luxuriously and artistically furnished."
        val later="The Garden is a perpetual Gala."
        val rows=listOf(row(NexusCorpusProtocol.digest("$earlier $a"),earlier,a),row(NexusCorpusProtocol.digest("$z $later"),z,later))
        val groups=NexusWritingAssertionLesson.groups(rows,false)
        assertEquals(2,groups.size)
        val first=groups.getValue(0);val second=groups.getValue(1)
        assertEquals(a,first.entailed);assertEquals("The sound of a piano is not heard in the adjoining room.",first.contradicted)
        assertEquals("The Garden is heard in the adjoining room.",first.unknown)
        assertEquals("The Garden is not a mute Gospel.",second.entailed);assertEquals(z,second.contradicted)
        for(g in groups.values){assertEquals(1,(0..2).map{g.fields(it)[0]}.distinct().size);assertEquals(3,(0..2).map{g.fields(it)[1]}.distinct().size)}
        assertTrue(NexusWritingAssertionLesson.groups(listOf(rows[0],row(rows[0].getJSONObject("source").getString("originalSha256"),z,later)),false).isEmpty())
    }
    @Test fun ambiguousScopeAndQuotedOrConjunctivePredicatesNeverBecomeTruthLabels(){
        for(literal in listOf("If the valve is closed.","\"The valve is open.\"","The valve is open and hot.","The valve is not only open.","It is unclear.","The former is ready.","The valve is open, but the pump is not.","The valve is open?"))
            assertNull(literal,NexusWritingAssertionLesson.parse(literal))
        assertNotNull(NexusWritingAssertionLesson.parse("The valve is not open."))
    }
}
