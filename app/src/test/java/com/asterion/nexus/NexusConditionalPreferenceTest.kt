package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusConditionalPreferenceTest {
    private val a=NexusConditionalPreference.Axis("lighting",true)
    private val b=NexusConditionalPreference.Axis("identity",false)
    private fun row(i:Int,c:String="group-$i",aValue:String=if(i%4>=2)"backlit"else "frontlit",
                    bValue:String=if(i%2==1)"favored"else "other")=
        NexusConditionalPreference.Observation(c,"owner-$i",when{
            aValue=="backlit"&&bValue=="favored"->10
            aValue=="frontlit"&&bValue=="favored"->90
            aValue=="backlit"&&bValue=="other"->90
            else->10
        },mapOf(a to aValue,b to bValue))
    @Test fun explicitObservedFourCellsCanRepresentCharacterDepictionException(){
        val observed=(0..23).map{row(it)}
        val low=NexusConditionalPreference.estimate(mapOf(a to "backlit",b to "favored"),observed)!!
        val high=NexusConditionalPreference.estimate(mapOf(a to "frontlit",b to "favored"),observed)!!
        assertEquals(10.0,low.score,0.0)
        assertEquals(90.0,high.score,0.0)
        assertEquals(24,low.support)
        assertTrue(low.effect< -100)
        assertTrue(low.references.map{it.removePrefix("owner-").toInt()%4}.distinct().size==4)
    }
    @Test fun missingOrUnobservedAlternativesDoNotCreatePreferenceEvidence(){
        val rows=(0..23).map{row(it)}
        val unresolved=rows.map{if(it.axes[a]=="frontlit"&&it.axes[b]=="other")it.copy(axes=mapOf(a to "frontlit"))else it}
        assertNull(NexusConditionalPreference.estimate(mapOf(a to "backlit",b to "favored"),unresolved))
        assertNull(NexusConditionalPreference.estimate(mapOf(a to "backlit",b to "new-character"),rows))
        val copies=(0..23).map{row(it,c="duplicate-${it%4}")}
        assertNull(NexusConditionalPreference.estimate(mapOf(a to "backlit",b to "favored"),copies))
        val mixed=(0..23).map{row(it,c="set-${it/4}")}
        assertNull(NexusConditionalPreference.estimate(mapOf(a to "backlit",b to "favored"),mixed))
    }
    @Test fun additiveMainEffectAloneCannotEstablishConditionalException(){
        val rows=(0..23).map{row(it).let{r->r.copy(score=(if(r.axes[a]=="backlit")30 else 0)+(if(r.axes[b]=="favored")50 else 0)+10)}}
        assertNull(NexusConditionalPreference.estimate(mapOf(a to "frontlit",b to "favored"),rows))
    }

    @Test fun ordinaryPredictionUsesQualifiedInteractionAndRejectsUnseenCell(){
        val u=NexusPersonalUnderstanding
        fun work(i:Int,light:String,id:String)=NexusPersonalUnderstanding.Work("artworks","art-$i","g-$i",
            facets=listOf(NexusPersonalUnderstanding.Facet("treatment","lighting",light),
                NexusPersonalUnderstanding.Facet("identity","character",id))+
                // Independent irrelevant surface observations swamp the
                // broad role distance; they cannot supply repeated cells.
                (0..5).map{NexusPersonalUnderstanding.Facet("treatment","surface-$it","${i/2}-$it")})
        val rows=(0..63).map{i->
            val o=row(i)
            NexusPersonalUnderstanding.Example(work(i,o.axes.getValue(a),o.axes.getValue(b)),o.score,o.event)
        }
        val low=NexusPersonalUnderstanding.Transfer.predict(work(500,"backlit","favored"),rows,10L)
        val high=NexusPersonalUnderstanding.Transfer.predict(work(501,"frontlit","favored"),rows,10L)
        assertNotNull(low);assertNotNull(high)
        assertTrue(low!!.family!!.contains("factorial-conditional"))
        assertTrue(high!!.family!!.contains("factorial-conditional"))
        assertTrue(low.rating<20&&high.rating>80)
        assertTrue(low.reason.contains("lighting=backlit"))
        assertTrue(low.reason.contains("character=favored"))
        assertEquals(4,low.evidenceReferences.map{it.removePrefix("owner-").toInt()%4}.distinct().size)
        val unknown=NexusPersonalUnderstanding.Transfer.predict(work(502,"backlit","new-character"),rows,10L)
        assertFalse(unknown?.family?.contains("factorial-conditional")==true)
    }
    @Test fun independentlyObservedHigherOrderInteractionSurvivesVanishingMarginals(){
        val c=NexusConditionalPreference.Axis("environment",true)
        val axes=listOf(a,b,c)
        val samples=(0 until 96).map{i->
            val cell=i%8
            val values=axes.mapIndexed{j,axis->axis to if(cell and (1 shl j)==0)"A" else "B"}.toMap()
            NexusConditionalPreference.Observation("original-$i","rating-$i",
                if(Integer.bitCount(cell)%2==0)83 else -37,values)
        }
        // Three-way interaction disappears in every pairwise marginal.
        val training=samples.take(72)
        val held=samples.drop(72)
        assertTrue(held.all{row->axes.indices.all{index->
            NexusConditionalPreference.estimate(row.axes.filterKeys{it!=axes[index]},training)==null
        }})
        val predicted=held.map{row->
            val result=NexusConditionalPreference.estimate(row.axes,training)!!
            assertEquals(3,result.axes.size)
            assertEquals(72,result.support)
            kotlin.math.abs(result.score-row.score)
        }.average()
        val baseline=held.map{kotlin.math.abs(training.map{r->r.score}.average()-it.score)}.average()
        assertEquals(60.0,baseline,0.0)
        assertEquals(0.0,predicted,0.0)
        val incomplete=training.filter{it.axes.values.any{v->v!="B"}}
        assertFalse(NexusConditionalPreference.estimate(held[0].axes,incomplete)?.axes?.size==3)
        val duplicated=training.mapIndexed{i,row->row.copy(cohort="only-eight-"+(i%8))}
        assertFalse(NexusConditionalPreference.estimate(held[0].axes,duplicated)?.axes?.size==3)
    }
    @Test fun ordinaryQualificationAdmitsOnlyHeldOutHigherOrderGain(){
        val u=NexusPersonalUnderstanding
        fun work(index:Int,cell:Int)=NexusPersonalUnderstanding.Work("artworks","three-$index","cohort-three-$index",
            facets=listOf(NexusPersonalUnderstanding.Facet("treatment","lighting",if(cell and 1==0)"A" else "B"),
                NexusPersonalUnderstanding.Facet("identity","character",if(cell and 2==0)"A" else "B"),
                NexusPersonalUnderstanding.Facet("composition","environment",if(cell and 4==0)"A" else "B"))+
                (0..3).map{NexusPersonalUnderstanding.Facet("treatment","surface-$it","$index-$it")})
        val rows=(0 until 96).map{index->
            val cell=index%8
            NexusPersonalUnderstanding.Example(work(index,cell),if(Integer.bitCount(cell)%2==0)83 else -37,"event-three-$index")
        }
        val high=NexusPersonalUnderstanding.Transfer.predict(work(500,0),rows,12L)
        val low=NexusPersonalUnderstanding.Transfer.predict(work(501,1),rows,12L)
        assertNotNull(high);assertNotNull(low)
        assertTrue(high!!.family!!.contains("factorial-conditional"))
        assertTrue(low!!.family!!.contains("factorial-conditional"))
        assertTrue(high.rating>75&&low.rating< -30)
        assertTrue(high.reason.contains("3-way"))
    }
}
