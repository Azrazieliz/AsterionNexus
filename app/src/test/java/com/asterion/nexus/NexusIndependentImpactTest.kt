package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusIndependentImpactTest {
    private fun fixture():Pair<JSONObject,JSONObject>{
        val a="1".repeat(64)
        val b="2".repeat(64)
        val c="3".repeat(64)
        val combinations=JSONArray(listOf("previous/previous","previous/candidate","candidate/previous","candidate/candidate"))
        fun effect(id:String,joint:Double)=JSONObject().put("case",id).put("metric","trajectory-loss")
            .put("statisticalClaim",false).put("producerEffect",-0.25).put("dependencyEffect",0.125)
            .put("jointEffect",joint).put("interaction",joint+0.125)
        val rows=JSONArray().put(effect("private-a",-0.5)).put(effect("private-b",0.25))
        val finding=JSONObject().put("kind","dependency-comparison").put("causalClaim",false)
            .put("complete",true).put("matchedCombinations",combinations).put("effects",rows)
        fun base(schema:String)=JSONObject().put("schema",schema).put("contractDigest",a)
            .put("baselineSha256",b).put("candidateSha256",c)
        return base("asterion.verified-learning-diagnosis/1").put("findings",JSONArray().put(finding)) to
            base("asterion.competence-observation/1").put("dependenciesBefore",JSONObject().put("E07",b).put("K01:first",b))
                .put("dependenciesAfter",JSONObject().put("E07",c).put("K01:first",c))
                .put("matchedCombinations",combinations).put("interactions",rows)
                .put("attempted",2).put("completed",2).put("experimentComplete",true).put("resourceSuitable",true)
    }

    @Test fun matchedDependencySetIsNotAnIndividualAttribution(){
        val (verified,observed)=fixture()
        val result=NexusIndependentImpact.summarize(verified,observed)
        assertEquals(mapOf("K01" to 1,"embedded interpreter" to 1),result.changed)
        val effect=result.effects.single()
        assertTrue(effect.mixed)
        assertEquals(-0.125,effect.joint,0.0)
        assertEquals(0.0,effect.interaction,0.0)
        assertEquals(-0.25,effect.producer,0.0)
        assertEquals(0.125,effect.dependencies,0.0)
        assertFalse(result.toString().contains("private-"))
    }

    @Test fun incompleteOrFailedResourceArmsCannotProduceAverages(){
        val (verified,observed)=fixture()
        observed.put("resourceSuitable",false)
        assertTrue(NexusIndependentImpact.summarize(verified,observed).effects.isEmpty())
        observed.put("resourceSuitable",true).put("experimentComplete",false)
        verified.getJSONArray("findings").getJSONObject(0).put("complete",false)
        assertTrue(NexusIndependentImpact.summarize(verified,observed).effects.isEmpty())
    }

    @Test fun interruptedOrTamperedCrossesNeverLookLikeFourCompletedCells(){
        fun rejected(edit:(JSONObject,JSONObject)->Unit){
            val (verified,observed)=fixture()
            edit(verified,observed)
            assertTrue(runCatching{NexusIndependentImpact.summarize(verified,observed)}.isFailure)
        }
        rejected{_,observed->observed.put("matchedCombinations",JSONArray().put("candidate/candidate"))}
        rejected{_,observed->observed.getJSONArray("interactions").getJSONObject(0).put("statisticalClaim",true)}
        rejected{_,observed->observed.getJSONArray("interactions").getJSONObject(0).put("case","private-b")}
        rejected{_,observed->observed.getJSONArray("interactions").getJSONObject(0).put("interaction",1.0)}
        rejected{verified,_->verified.getJSONArray("findings").getJSONObject(0).put("causalClaim",true)}
        rejected{verified,_->verified.put("contractDigest","f".repeat(64))}
    }

    @Test fun everyCrossedReceiptAndPairedFamilyAggregateIsBound(){
        val (verified,observed)=fixture()
        val role="produce/animation"
        val arms=JSONObject()
        val names=observed.getJSONArray("matchedCombinations")
        repeat(4){arms.put(names.getString(it),(it+1).toString().repeat(64))}
        val matrix=JSONObject().put("schema","asterion.closed-production-matrix/1").put("allocation","f".repeat(64))
            .put("arms",arms).put("contractDigest",verified.getString("contractDigest")).put("role",role)
            .put("crossed",true).put("attempted",19).put("protected",true)
            .put("statisticalClaimForIsolatedEffects",false).put("standaloneActivation",false)
        observed.put("productionMatrix",matrix).put("attempted",19).put("completed",19)
        val effect=JSONObject().put("schema","asterion.crossed-family-effects/1").put("metric","trajectory-loss")
            .put("condition","camera").put("cases",19).put("families",12).put("mixed",false).put("jointWorseThanEither",0)
            .put("producerEffect",-0.25).put("dependencyEffect",0.125).put("jointEffect",-0.5).put("interaction",-0.375)
            .put("producerAtChangedDependencies",-0.625).put("dependenciesAtChangedProducer",-0.25)
            .put("standaloneActivation",false).put("statisticalClaim",false)
        val rows=JSONArray().put(effect)
        observed.put("interactions",rows)
        verified.getJSONArray("findings").getJSONObject(0).put("effects",rows)
        verified.put("productionMatrix",matrix).put("capabilities",JSONObject().put(role,JSONObject()
            .put("exactChecks",JSONArray().put(NexusProductionMatrix.CHECK))))
        val result=NexusIndependentImpact.summarize(verified,observed)
        assertEquals(12,result.effects.single().families)
        NexusProductionMatrix.requirePair(verified,role,true)
        assertTrue(runCatching{NexusProductionMatrix.requirePair(verified,role,false)}.isFailure)
        effect.put("condition","camera").put("families",1)
        assertTrue(runCatching{NexusIndependentImpact.summarize(verified,observed)}.isFailure)
        arms.remove("candidate/previous")
        assertTrue(runCatching{NexusProductionMatrix.requirePair(verified,role,true)}.isFailure)
    }
}
