package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class NexusTextSpecialistGrowthTest{
    private val grant=NexusCapacityGrowthPlanner.Grant(80_000_000_000L,8_000_000_000L,20_000_000_000_000L)
    private fun parent(asset:String):JSONObject{
        val dir=listOf(File("src/main/assets/asterion"),File("app/src/main/assets/asterion")).first{it.isDirectory}
        val proposal=JSONObject(File(dir,asset).readText())
        proposal.put("acquisition",JSONObject().put("stages",proposal.getJSONArray("stages"))).remove("stages")
        return JSONObject().put("proposal",proposal)
    }
    private fun check(parent:JSONObject,profile:String,role:String,owners:Set<String>):NexusTextSpecialistGrowth.Proposal{
        val p=checkNotNull(NexusTextSpecialistGrowth.propose(parent,profile,role,"fixture",grant))
        assertEquals(owners,(listOf(p.primary)+p.mirrors).map{it.graph}.toSet())
        assertTrue(p.capacity.newParameters>0);assertTrue(p.capacity.depth>1)
        val c=p.plan.getJSONArray("components").getJSONObject(0)
        assertTrue(c.getBoolean("deepResidual"));assertTrue(c.getBoolean("optionalSpecialist"))
        // Count each actual native shared projection once. Contextual
        // branches add factorized Q/K/V/out and may factorize the hidden
        // feed-forward matrix; the obsolete dense-only formula misses both.
        val w=p.capacity.width.toLong();val layers=p.capacity.depth-1L
        val rank=c.optLong("attentionRank",0L);val hidden=c.optLong("hiddenRank",0L)
        val feedForward=if(hidden>0)2*w*hidden else w*w
        val expected=p.primary.channels+2*p.primary.channels*w+layers*(feedForward+w+4*w*rank)
        assertEquals(p.capacity.attentionRank.toLong(),rank);assertEquals(p.capacity.hiddenRank.toLong(),hidden)
        assertEquals(expected,p.capacity.newParameters)
        return p
    }
    @Test fun writingUsesActualServingAndTeachingMirrors(){
        val p=parent("writing-graphs-v4.json")
        assertEquals(NexusTextSpecialistGrowth.writingSpecialists,NexusTextSpecialistGrowth.available(p.getJSONObject("proposal").getJSONObject("architecture"),"E07"))
        check(p,"E07","realization",setOf("language-realization","request-decoder"))
        check(p,"E07","planning",setOf("discourse-plan","discourse-revision","language-realization","semantic-entailment"))
        check(p,"E07","revision",setOf("document-revision","semantic-repair"))
        check(p,"E07","semantic-parser",setOf("duplex-semantic-parser"))
        check(p,"E07","entailment",setOf("semantic-entailment"))
        val shared=check(p,"E07","context-foundation",setOf("discourse-plan","discourse-revision","language-realization","document-revision",
            "semantic-repair","duplex-semantic-parser","semantic-entailment","request-encoder"))
        assertTrue(shared.mirrors.any{it.graph=="request-encoder"&&it.positions>shared.primary.positions})
    }
    @Test fun creatorSpecificBranchesRemainIndependentAndContextIsShared(){
        val p=parent("creator-graphs-v7.json")
        assertEquals(NexusTextSpecialistGrowth.creatorSpecialists,NexusTextSpecialistGrowth.available(p.getJSONObject("proposal").getJSONObject("architecture"),"E09"))
        for(role in NexusTextSpecialistGrowth.creatorSpecialists.dropLast(1))check(p,"E09",role,setOf(role))
        val shared=check(p,"E09","context-foundation",NexusTextSpecialistGrowth.creatorSpecialists.dropLast(1).toSet())
        assertEquals(7,shared.mirrors.size)
    }
    @Test fun cannotGuessMissingSemanticMirrorByShape(){
        val p=parent("writing-graphs-v4.json");val arch=p.getJSONObject("proposal").getJSONObject("architecture")
        val decoder=arch.getJSONObject("programs").getJSONObject("request-decoder")
        val nodes=decoder.getJSONArray("nodes")
        for(i in 0 until nodes.length()){
            val n=nodes.getJSONObject(i)
            if(n.optString("op")=="rms_norm"&&n.getJSONArray("inputs").optString(1)=="parameter/norm.weight")
                n.getJSONArray("inputs").put(1,"parameter/unknown-same-shape")
        }
        assertNull(NexusTextSpecialistGrowth.propose(p,"E07","realization","fixture",grant))
    }
}
