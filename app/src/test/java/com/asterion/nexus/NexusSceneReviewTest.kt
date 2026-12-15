package com.asterion.nexus
import org.junit.Test
import org.junit.Assert.*
class NexusSceneReviewTest {
    private fun frame(t:Long,shade:Int)=NexusSceneReview.Frame(t,IntArray(16){shade*0x010101})
    @Test fun findsShiftedVaryingSequenceWithoutClassifyingIt(){
        val series=(0..9).map{frame(it*2000L,if(it%2==0)30 else 180)}
        val shifted=series.map{it.copy(time=it.time+4000)}
        val group=NexusSceneReview.common(listOf(series,shifted,shifted),true)
        assertNotNull(group);assertEquals(4000L,group!!.spans[1].start);assertEquals(10,group.samples)
    }
    @Test fun preservesSeparateOpeningVariantsAndTheirWitnesses(){
        val a=(0..9).map{frame(it*2000L,if(it%2==0)30 else 180)}
        val b=(0..9).map{frame(it*2000L,if(it%2==0)80 else 240)}
        val groups=NexusSceneReview.variants(listOf(a,a,a,b,b,b),true)
        assertEquals(listOf(listOf(0,1,2),listOf(3,4,5)),groups.map{it.spans.map{s->s.index}})
        assertEquals(listOf(0,3),groups.map{it.retainedIndex})
    }
    @Test fun cancellationInterruptsVariantMatching(){
        val a=(0..9).map{frame(it*2000L,if(it%2==0)30 else 180)}
        try{NexusSceneReview.variants(listOf(a,a,a),true){true};fail("cancelled scan continued")}
        catch(expected:InterruptedException){}
    }
    @Test fun aVaryingFirstCopyCannotMakeStaticOtherEpisodesReliable(){
        val varying=List(10){frame(it*2000L,if(it%2==0)89 else 111)}
        val still=List(10){frame(it*2000L,100)}
        assertNull(NexusSceneReview.common(listOf(varying,still,still),true))
    }
    @Test fun rejectsStaticSequences(){
        val series=(0..9).map{frame(it*2000L,0)}
        assertNull(NexusSceneReview.common(listOf(series,series,series),true))
    }
    @Test fun keepsEverythingOutsideReviewedCuts(){
        assertEquals(listOf(0L to 20L,50L to 100L),NexusSceneReview.subtract(0,100,listOf(20L to 40L,30L to 50L)))
    }

    @Test fun adjacentRecapSuggestsCutOnlyWithInteriorWitness(){
        val sequence=(0..9).map{frame(it*2000L,if(it%2==0)30 else 180)}
        val before=sequence.map{it.copy(time=it.time+100000)}+listOf(frame(120000,240),frame(122000,240),frame(124000,240),frame(126000,240))
        val after=sequence+listOf(frame(20000,0),frame(22000,0))
        val g=NexusSceneReview.adjacent(listOf(emptyList(),after),listOf(before,emptyList())).single()
        assertEquals(0,g.retainedIndex)
        assertTrue(g.label.contains("recap"))
        assertTrue(NexusSceneReview.protected(listOf(g)).all{it.index==0})
    }
    @Test fun oneJoinCanContainBothARecapAndAPreviewWithoutRemovingTheTransition(){
        fun sequence(start:Long,low:Int)=List(10){frame(start+it*2000L,if(it%2==0)low else low+50)}
        val a=sequence(100000,10)+listOf(frame(120000,250),frame(122000,245))+sequence(124000,130)
        val b=sequence(0,10)+listOf(frame(20000,95),frame(22000,100))+sequence(24000,130)
        val groups=NexusSceneReview.adjacent(listOf(emptyList(),b),listOf(a,emptyList()))
        assertEquals(2,groups.size)
        assertTrue(groups.any{it.retainedIndex==0 && it.label.contains("recap")})
        assertTrue(groups.any{it.retainedIndex==1 && it.label.contains("preview")})
        assertTrue(groups.all{it.spans.none{span->span.index==0&&121000L in span.start..span.end}})
    }
    @Test fun missingTailSampleCannotTurnAnInteriorRepeatIntoAPreview(){
        val seq=List(10){frame(it*2000L,if(it%2==0)30 else 180)}
        val before=seq.map{it.copy(time=it.time+100000L)}
        val after=listOf(frame(0,0),frame(2000,0),frame(4000,0))+seq.map{it.copy(time=it.time+6000L)}
        val groups=NexusSceneReview.adjacentAt(listOf(emptyList(),after),listOf(before,emptyList()),listOf(120000L,null))
        assertEquals(-1,groups.single().retainedIndex)
    }
    @Test fun equallyStrongCompetingWitnessesCannotChooseTheFirstByAccident(){
        val seq=List(10){frame(it*2000L,it*24)}
        val before=seq.map{it.copy(time=it.time+100000)}+seq.map{it.copy(time=it.time+120000)}+
            listOf(frame(140000,240),frame(142000,240),frame(144000,240))
        val group=NexusSceneReview.adjacent(listOf(emptyList(),seq),listOf(before,emptyList())).single()
        assertEquals(-1,group.retainedIndex)
        assertEquals(2,NexusSceneReview.protected(listOf(group)).size)
    }
    @Test fun ambiguousCrossEpisodeMatchKeepsBothCopies(){
        val seq=(0..9).map{frame(it*2000L,if(it%2==0)30 else 180)}
        val g=NexusSceneReview.adjacent(listOf(emptyList(),seq),listOf(seq,emptyList())).single()
        assertEquals(-1,g.retainedIndex)
        assertEquals(2,NexusSceneReview.protected(listOf(g)).size)
    }
}
