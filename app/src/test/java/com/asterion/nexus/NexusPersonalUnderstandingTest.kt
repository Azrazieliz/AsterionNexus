package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusPersonalUnderstandingTest {
    private val u=NexusPersonalUnderstanding
    private fun measured(i:Int,high:Boolean,cohort:String="cohort-$i"):NexusPersonalUnderstanding.Work {
        val sha=i.toString(16).padStart(64,'0')
        return NexusPersonalUnderstanding.Work("artworks","sha:$sha",cohort,listOf(NexusPersonalUnderstanding.Facet("identity","character","unrelated-$i")),
            representations=listOf(NexusPersonalUnderstanding.Representation("actual-fixture-model","fixture-revision",sha,
                if(high)listOf(1.0,0.01*i)else listOf(0.01*i,1.0),"fixture:$sha")))
    }
    @Test fun compatibleVisualRepresentationTransfersToUnseenIdentity() {
        val examples=(1..16).map{i->NexusPersonalUnderstanding.Example(measured(i,i%2==0),if(i%2==0)92 else 14,"rated-$i")}
        val prediction=NexusPersonalUnderstanding.Transfer.predict(measured(25,true),examples,99L)
        assertNotNull(prediction)
        assertTrue(prediction!!.rating>80)
        assertTrue(prediction.reason.contains("representation"))
        assertTrue(prediction.support>=2)
        assertEquals(99L,prediction.revision)
    }
    @Test fun earlyExactNativeTransferRemainsProvisionalAndAbstainsWithoutIndependentEvidence(){
        val rows=(1..6).map{i->NexusPersonalUnderstanding.Example(measured(i,i%2==0),
            if(i%2==0)92 else 14,"rated-$i")}
        val q=measured(21,true).let{w->w.copy(representations=w.representations.map{it.copy(values=listOf(1.0,0.04))})}
        val estimate=NexusPersonalUnderstanding.Transfer.predict(q,rows,4L)
        assertNotNull(estimate)
        assertEquals(NexusPersonalUnderstanding.PROVISIONAL_FAMILY,estimate!!.family)
        assertTrue(estimate.rating>50)
        assertTrue(estimate.confidence in 0.0..0.49)
        assertTrue(estimate.evidenceReferences.all{ref->rows.any{it.event==ref}})
        assertNull(NexusPersonalUnderstanding.Transfer.predict(q,rows.take(2),4L))
        assertNull(NexusPersonalUnderstanding.Transfer.predict(q,rows.map{it.copy(work=it.work.copy(cohort="one-original"))},4L))
    }
    @Test fun qualitativeOwnerFactsRetainScopedDenialHistoryAndNeverNumericTaste() {
        val fact=NexusPersonalUnderstanding.Facet("values","working principle","Prefer deliberate depth")
        fun stated(id:String,stamp:Long,affirmed:Boolean,scope:Map<String,String>,active:Boolean=true)=
            NexusPersonalUnderstanding.PropositionEvidence(id,stamp,affirmed,scope,active,fact)
        val broad=stated("broad",1,true,emptyMap())
        val old=stated("old-project",2,true,mapOf("project" to "urgent"),false)
        val narrow=stated("exception",3,false,mapOf("project" to "urgent"))
        val task=stated("task",4,true,mapOf("task" to "review"))
        val general=u.resolveProposition(listOf(broad,old,narrow),emptyMap())!!
        assertTrue(general.getBoolean("affirmed"))
        assertTrue(general.isNull("strength"))
        assertFalse(general.getBoolean("numericPreference"))
        val scoped=u.resolveProposition(listOf(broad,old,narrow),mapOf("project" to "urgent"))!!
        assertFalse(scoped.getBoolean("affirmed"))
        assertEquals("broad",scoped.getJSONArray("contextualExceptions").getJSONObject(0).getString("id"))
        assertEquals(3,scoped.getInt("historyCount"))
        val conflict=u.resolveProposition(listOf(broad,narrow,task),mapOf("project" to "urgent","task" to "review"))!!
        assertTrue(conflict.isNull("affirmed"))
        assertEquals("contradictory-scopes",conflict.getString("state"))
        assertNull(u.resolveProposition(listOf(old),mapOf("project" to "urgent")))
    }
    @Test fun scopedExplicitFeatureEvidenceCanAdjustOnlyIndependentlySupportedAbsoluteForecasts() {
        val feature=NexusPersonalUnderstanding.Facet("treatment","expression","legible")
        fun item(i:Int,preferred:Boolean,ctx:Map<String,String> = emptyMap())=NexusPersonalUnderstanding.Work(
            "artworks","context-work-$i","context-group-$i",listOf(
                NexusPersonalUnderstanding.Facet("treatment","lighting","same-lighting"),
                if(preferred)feature else NexusPersonalUnderstanding.Facet("treatment","expression","obscured")
            ),context=ctx)
        val context=mapOf("purpose" to "illustrations","project" to "study")
        val examples=(1..64).map{i->NexusPersonalUnderstanding.Example(item(i,i%2==0,context),if(i%2==0)96 else 4,"rating-$i")}
        val query=item(400,true,context)
        val statement=NexusPersonalUnderstanding.FeatureConstraint(feature,96,"owner-statement",context,observedAt=100)
        val direct=(1..4).map{i->NexusPersonalUnderstanding.FeatureConstraint(feature,95,"owner-feature-$i",context,
            "feature-group-$i","feature-work-$i",101)}
        val base=NexusPersonalUnderstanding.Transfer.predict(query,examples,1L)
        val fromStatement=NexusPersonalUnderstanding.Transfer.predict(query,examples,1L,features=listOf(statement))
        val fromFeatures=NexusPersonalUnderstanding.Transfer.predict(query,examples,1L,features=direct)
        val contrary=NexusPersonalUnderstanding.Transfer.predict(query,examples,1L,features=listOf(statement.copy(score=4,event="opposite")))
        val unrelated=NexusPersonalUnderstanding.Transfer.predict(query,examples,1L,features=listOf(statement.copy(context=mapOf("purpose" to "music"))))
        val sameCohort=NexusPersonalUnderstanding.Transfer.predict(query,examples,1L,features=direct.map{it.copy(cohort="one-source")})
        val conflict=NexusPersonalUnderstanding.Transfer.predict(query,examples,1L,features=listOf(
            statement.copy(context=mapOf("purpose" to "illustrations")),
            statement.copy(score=4,event="conflicting-project",context=mapOf("project" to "study"))))
        assertNotNull(base);assertNotNull(fromStatement);assertNotNull(fromFeatures)
        assertTrue(fromStatement!!.rating>base!!.rating)
        assertTrue(fromFeatures!!.rating>base.rating)
        assertTrue(fromStatement.family!!.contains("feature-calibrated"))
        assertTrue(fromFeatures.family!!.contains("feature-calibrated"))
        assertTrue(fromStatement.evidenceReferences.contains("owner-statement"))
        assertEquals(base.rating,contrary!!.rating)
        assertEquals(base.rating,unrelated!!.rating)
        assertEquals(base.rating,sameCohort!!.rating)
        assertEquals(base.rating,conflict!!.rating)
        assertNull(NexusPersonalUnderstanding.Transfer.predict(query,emptyList(),1L,features=listOf(statement)))
    }
    @Test fun ownerOrdinalChoicesAffectAbsoluteEstimateOnlyAfterRatedHoldoutImprovement() {
        fun item(i:Int,preferred:Boolean)=NexusPersonalUnderstanding.Work("artworks","work-$i","ordinal-group-$i",listOf(
            NexusPersonalUnderstanding.Facet("treatment","lighting","same-lighting"),
            NexusPersonalUnderstanding.Facet("treatment","expression",if(preferred)"legible"else "obscured")
        ))
        val examples=(1..40).map{i->NexusPersonalUnderstanding.Example(item(i,i%2==0),if(i%2==0)96 else 4,"rating-$i")}
        val pairs=(1..5).map{i->NexusPersonalUnderstanding.OrdinalExample(item(100+i*2,true),
            item(101+i*2,false),"owner-comparison-$i")}
        val query=item(400,true)
        val base=NexusPersonalUnderstanding.Transfer.predict(query,examples,1L)
        val improved=NexusPersonalUnderstanding.Transfer.predict(query,examples,1L,pairs)
        val contrary=NexusPersonalUnderstanding.Transfer.predict(query,examples,1L,pairs.map{
            it.copy(preferred=it.other,other=it.preferred,event=it.event+"-reversed")
        })
        assertNotNull(base);assertNotNull(improved);assertNotNull(contrary)
        assertTrue(improved!!.rating>base!!.rating)
        assertTrue(improved.family!!.contains("ordinal-calibrated"))
        assertTrue(improved.evidenceReferences.any{it.startsWith("owner-comparison-")})
        assertEquals(base.rating,contrary!!.rating)
        assertEquals(base.family,contrary.family)
        assertNull(NexusPersonalUnderstanding.Transfer.predict(query,emptyList(),1L,pairs))
    }
    @Test fun crossMediumContrastRequiresImprovementOnIndependentTargetJudgments() {
        fun item(i:Int,preferred:Boolean,domain:String="artworks")=NexusPersonalUnderstanding.Work(
            domain,"$domain-work-$i","$domain-group-$i",listOf(
                NexusPersonalUnderstanding.Facet("treatment","lighting","same-lighting"),
                NexusPersonalUnderstanding.Facet("treatment","expression",if(preferred)"legible"else "obscured")))
        val target=(1..48).map{i->NexusPersonalUnderstanding.Example(item(i,i%2==0,"cosplays"),if(i%2==0)96 else 4,"target-$i")}
        val other=(1..20).map{i->NexusPersonalUnderstanding.Example(item(i,i%2==0),if(i%2==0)96 else 4,"source-$i")}
        val query=item(400,true,"cosplays")
        val base=NexusPersonalUnderstanding.Transfer.predict(query,target,1)
        val transfer=NexusPersonalUnderstanding.Transfer.predict(query,target,1,crossMedia=other)
        val contrary=NexusPersonalUnderstanding.Transfer.predict(query,target,1,crossMedia=other.map{it.copy(score=100-it.score)})
        val irrelevant=NexusPersonalUnderstanding.Transfer.predict(query,target,1,crossMedia=other.map{it.copy(work=it.work.copy(domain="books"))})
        assertNotNull(base);assertNotNull(transfer)
        assertTrue(transfer!!.rating>base!!.rating)
        assertTrue(transfer.family!!.contains("cross-medium-calibrated"))
        assertTrue(transfer.evidenceReferences.any{it.startsWith("source-")})
        assertEquals(base.rating,contrary!!.rating)
        assertEquals(base.rating,irrelevant!!.rating)
        assertNull(NexusPersonalUnderstanding.Transfer.predict(query,emptyList(),1,crossMedia=other))
        val deps=u.dependencyTerms(query)
        assertTrue(deps.any{it.startsWith("contrast:family:")&&it.contains("expression")})
        assertTrue(deps.any{it.startsWith("transfer:")&&it.contains("expression")})
        assertFalse(u.dependencyTerms(query.copy(facets=listOf(NexusPersonalUnderstanding.Facet("subject","character","name"))))
            .any{it.startsWith("transfer:")})
    }
    @Test fun genuineForwardJudgmentsCanQualifyTemporalAdaptation() {
        fun item(i:Int,preferred:Boolean)=NexusPersonalUnderstanding.Work("artworks","dated-$i","dated-group-$i",listOf(
            NexusPersonalUnderstanding.Facet("treatment","lighting","same-lighting"),
            NexusPersonalUnderstanding.Facet("treatment","expression",if(preferred)"legible"else "obscured")))
        val observed=(1..80).map{i->
            val high=i%2==0
            val score=(if(high)98 else 48)-(i/2)
            NexusPersonalUnderstanding.Example(item(i,high),score,"dated-owner-$i",1000L+i*100)
        }
        val query=item(400,true)
        val undated=NexusPersonalUnderstanding.Transfer.predict(query,observed.map{it.copy(observedAt=0)},1)
        val adapted=NexusPersonalUnderstanding.Transfer.predict(query,observed,1)
        assertNotNull(undated);assertNotNull(adapted)
        assertTrue(adapted!!.family!!.contains("chronological-adaptation"))
        assertTrue(adapted.rating<undated!!.rating)
        assertFalse(undated.family!!.contains("chronological-adaptation"))
        val stable=observed.map{it.copy(score=if(it.work.facets.last().value=="legible")86 else 14)}
        val stableForecast=NexusPersonalUnderstanding.Transfer.predict(query,stable,1)!!
        assertFalse(stableForecast.family!!.contains("chronological-adaptation"))
    }
    @Test fun temporalChangeRequiresDatedIndependentEvidenceAndNeverPredictionLabels() {
        fun point(i:Int,value:Double,first:Long,last:Long=first,cohort:String="group-$i")=
            NexusPersonalUnderstanding.DatedEffect(value,first,last,listOf("owner-$i"),setOf(cohort))
        val old=(1..4).map{i->point(i,-40.0,i.toLong())}
        val recent=(5..8).map{i->point(i,40.0,i.toLong())}
        val legacy=point(9,99.0,0L)
        val evolution=u.temporalTrend(old+recent+legacy,10.0)
        assertEquals("observed-temporal-shift",evolution.getString("state"))
        assertEquals(1,evolution.getInt("undatedEvidence"))
        assertFalse(evolution.getBoolean("causeEstablished"))
        assertTrue(evolution.getBoolean("predictionErrorsAreSeparate"))
        val copies=(1..20).map{i->point(i,if(i<10)-40.0 else 40.0,i.toLong(),cohort="same")}
        assertEquals("insufficient-chronological-evidence",u.temporalTrend(copies,10.0).getString("state"))
    }
    @Test fun exactCombinationCanWinDespitePoorIndividualTraits() {
        fun combination(i:Int,a:Boolean,b:Boolean):NexusPersonalUnderstanding.Work=
            NexusPersonalUnderstanding.Work("artworks","work-$i","group-$i",listOf(
                NexusPersonalUnderstanding.Facet("identity","character","unrelated-$i"),
                NexusPersonalUnderstanding.Facet("treatment","lighting",if(a)"backlit"else "frontlit"),
                NexusPersonalUnderstanding.Facet("treatment","expression",if(b)"legible"else "obscured")
            ))
        val examples=(1..48).map{i->
            val a=i%4>=2;val b=i%2==1
            val score=when{a&&b->96;a->12;b->16;else->64}
            NexusPersonalUnderstanding.Example(combination(i,a,b),score,"combo-$i")
        }
        val both=NexusPersonalUnderstanding.Transfer.predict(combination(100,true,true),examples,1L)
        val one=NexusPersonalUnderstanding.Transfer.predict(combination(101,true,false),examples,1L)
        assertNotNull(both);assertNotNull(one)
        assertTrue(both!!.rating>75)
        assertTrue(one!!.rating<35)
        assertTrue(both.rating-one.rating>40)
    }
    @Test fun nativeFeatureContrastIsLearnedEvenWhenOtherDimensionsAreConstant() {
        fun numeric(i:Int,high:Boolean):NexusPersonalUnderstanding.Work {
            val sha=i.toString(16).padStart(64,'0')
            val values=List(12){1.0}+listOf(if(high)0.7 else 0.1)
            return NexusPersonalUnderstanding.Work("audio","sha:$sha","g-$i",representations=listOf(
                NexusPersonalUnderstanding.Representation("acoustic-fixture","revision",sha,values,"fixture:$sha")))
        }
        val examples=(1..32).map{i->NexusPersonalUnderstanding.Example(numeric(i,i%2==0),if(i%2==0)92 else 8,"audio-$i")}
        val good=NexusPersonalUnderstanding.Transfer.predict(numeric(100,true),examples,2L)
        val poor=NexusPersonalUnderstanding.Transfer.predict(numeric(101,false),examples,2L)
        assertNotNull(good);assertNotNull(poor)
        assertTrue(good!!.rating>80)
        assertTrue(poor!!.rating<20)
        assertTrue(good.reason.contains("normalized")||good.reason.contains("relevance"))
    }
    @Test fun newUnratedEmbeddingInvalidatesOnlyExactWork() {
        val work=measured(1,true)
        assertEquals(setOf("work:"+work.identity),u.affectedTerms(work,false))
        val affected=u.affectedTerms(work,true)
        assertTrue(affected.any{it.startsWith("representation:")})
        assertTrue(affected.any{it.contains("character")})
        assertTrue(affected.contains("cohort:"+work.cohort))
    }
    @Test fun verifiedCohortSurvivesRatingCallback() {
        val sha="sha:"+"0".repeat(64)
        assertEquals("verified-set",u.preserveCohort(sha,sha,"verified-set"))
        assertEquals("verified-set",u.preserveCohort(sha,"verified-set",sha))
        assertEquals("visual:unlocalized",u.preserveCohort(sha,"visual:unlocalized",sha))
        assertEquals("publisher-work:verified",u.preserveCohort(sha,"visual:unlocalized","publisher-work:verified"))
        assertEquals("publisher-work:verified",u.preserveCohort(sha,"publisher-work:verified","visual:unlocalized"))
    }
    @Test fun copiedCohortAndUnknownEvidenceDoNotQualify() {
        val copies=(1..20).map{i->NexusPersonalUnderstanding.Example(measured(i,true,"same-set"),98,"copy-$i")}
        assertNull(NexusPersonalUnderstanding.Transfer.predict(measured(21,true),copies,1L))
        val real=(1..16).map{i->NexusPersonalUnderstanding.Example(measured(i,i%2==0),if(i%2==0)90 else 16,"real-$i")}
        val unfamiliar=measured(25,true).copy(representations=emptyList())
        assertNull(NexusPersonalUnderstanding.Transfer.predict(unfamiliar,real,1L))
    }
}
