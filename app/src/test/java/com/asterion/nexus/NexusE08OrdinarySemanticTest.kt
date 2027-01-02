package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusE08OrdinarySemanticTest {
    private fun sha(n:Int)=NexusCorpusProtocol.digest("fixture:$n")
    private fun pin(n:Int,artist:String,partition:String)=JSONObject().put("source",sha(n)).put("group",sha(n+100))
        .put("raster",sha(n+200)).put("location",sha(n+300)).put("projectionDigest",sha(n+400))
        .put("duplicateGroup",sha(n+500)).put("artistGroup",artist).put("partition",partition)
    @Test fun allPublicationWitnessesReserveUnknownArtistCohortWithoutExcludingDistinctPageServing(){
        fun group(held:Boolean)=generateSequence(0){it+1}.map{sha(it+800)}.first{
            (NexusE08OrdinarySemantic.partition(JSONObject().put("group",it))=="held")==held
        }
        val study=group(false);val held=group(true)
        fun member(n:Int,ids:List<String>)=pin(n,sha(999),"study").apply{
            remove("artistGroup");put("group",ids.sorted().first());put("publicationGroups",org.json.JSONArray(ids.sorted()))
        }
        val a=member(1,listOf(study));val mirror=member(2,listOf(study,held)).put("partition","held")
        assertEquals("study",NexusE08OrdinarySemantic.partition(a));assertEquals("held",NexusE08OrdinarySemantic.partition(mirror))
        assertFalse(NexusE08OrdinarySemantic.independent(a,mirror));assertTrue(NexusE08OrdinarySemantic.carriesFitCustody(a,mirror))
        assertFalse(NexusE08OrdinarySemantic.carriesAliasCustody(a,mirror));assertTrue(NexusE08OrdinarySemantic.productionIndependent(a,mirror))
        assertTrue(NexusE08HeldExposure.keys(mirror).containsAll(NexusE08OrdinarySemantic.publications(mirror).map{NexusCorpusProtocol.digest("group:$it")}))
        val historical=JSONObject(a.toString()).apply{remove("publicationGroups")}
        assertTrue(NexusE08OrdinarySemantic.publicationOverlap(historical,mirror))
        val family=org.json.JSONArray(listOf(org.json.JSONArray(listOf(a,mirror))))
        val model=JSONObject().put("studySources",org.json.JSONArray(listOf(historical))).put("heldSources",org.json.JSONArray(listOf(member(3,listOf(held)))))
        assertTrue(NexusE08OrdinarySemantic.compromisedMode(model,family))
    }
    @Test fun nearRasterAliasBridgesAreNotTreatedAsIndependentProductionQueries(){
        fun pin(group:String,hash:String)=JSONObject().put("group",group).put("duplicateGroup",group)
            .put("perceptualHash",hash).put("partition","study")
        val a=pin("a".repeat(64),"0".repeat(32));val bridge=pin("b".repeat(64),"f"+"0".repeat(31))
        val z=pin("c".repeat(64),"f"+"0".repeat(30)+"f")
        assertTrue(NexusE08OrdinarySemantic.carriesAliasCustody(a,bridge))
        assertTrue(NexusE08OrdinarySemantic.carriesAliasCustody(bridge,z))
        assertFalse(NexusE08OrdinarySemantic.carriesAliasCustody(a,z))
        assertFalse(NexusE08OrdinarySemantic.productionIndependent(a,bridge))
        assertTrue(NexusE08OrdinarySemantic.productionIndependent(a,z))
    }
    @Test fun aLateAliasBridgeRevokesOnlyModesThatUsedBothSides(){
        val a=pin(1,sha(999),"study").put("perceptualHash","0".repeat(32))
        val z=pin(2,sha(998),"held").put("perceptualHash","f"+"0".repeat(30)+"f")
        val bridge=pin(3,sha(997),"study").put("perceptualHash","f"+"0".repeat(31))
        val unrelated=pin(4,sha(996),"held")
        val family=org.json.JSONArray(listOf(org.json.JSONArray(listOf(a,z,bridge))))
        val model=JSONObject().put("studySources",org.json.JSONArray(listOf(a))).put("heldSources",org.json.JSONArray(listOf(z)))
        assertTrue(NexusE08OrdinarySemantic.compromisedMode(model,family))
        model.put("heldSources",org.json.JSONArray(listOf(unrelated)))
        assertFalse(NexusE08OrdinarySemantic.compromisedMode(model,family))
    }
    @Test fun artistPartitionStableAndDuplicateOrCrossArtistLeakageIsRejected(){
        val a=pin(1,sha(999),"study")
        val b=pin(2,sha(999),"study")
        assertEquals(NexusE08OrdinarySemantic.partition(a),NexusE08OrdinarySemantic.partition(b))
        assertTrue(NexusE08OrdinarySemantic.independent(a,b))
        b.put("partition","held")
        assertFalse(NexusE08OrdinarySemantic.independent(a,b))
        b.put("artistGroup",sha(998))
        assertTrue(NexusE08OrdinarySemantic.independent(a,b))
        b.put("duplicateGroup",a.getString("duplicateGroup"))
        assertFalse(NexusE08OrdinarySemantic.independent(a,b))
    }

    @Test fun servingRecognizesNewWorkFromFamiliarArtistWithoutReusingOriginals(){
        val study=pin(1,sha(999),"study")
        val fresh=pin(2,sha(999),"query")
        fresh.put("group",study.getString("group"))
        assertFalse(NexusE08OrdinarySemantic.independent(study,fresh))
        assertTrue(NexusE08OrdinarySemantic.productionIndependent(study,fresh))
        for(field in listOf("source","raster","location","projectionDigest","duplicateGroup")){
            val duplicate=JSONObject(fresh.toString()).put(field,study.getString(field))
            assertFalse(field,NexusE08OrdinarySemantic.productionIndependent(study,duplicate))
        }
        val legacy=JSONObject(study.toString()).apply{remove("duplicateGroup");put("group",fresh.getString("duplicateGroup"))}
        assertFalse(NexusE08OrdinarySemantic.productionIndependent(legacy,fresh))
    }

    @Test fun pagedSourceRosterRetainsCustodyWithoutResidentProjectionAndBalancesActualResourceFallback(){
        val wire=pin(1,sha(999),"study")
            .put("projection",JSONObject().put("large", "a".repeat(1_000_000)))
            .put("topics",org.json.JSONArray(listOf("BG001")))
        val compact=NexusE08OrdinarySemantic.pagePin(wire)
        assertFalse(compact.has("projection"))
        assertFalse(compact.has("topics"))
        assertEquals(wire.getString("projectionDigest"),compact.getString("projectionDigest"))
        assertTrue(NexusE08OrdinarySemantic.descriptorExtent(compact)<4096)
        val lanes=(0..3).flatMap{lane->List(10){lane}}
        val retry=NexusE08OrdinarySemantic.retryIndices(lanes).map{lanes[it]}
        assertEquals(mapOf(0 to 5,1 to 5,2 to 5,3 to 5),retry.groupingBy{it}.eachCount())
        assertTrue(NexusE08OrdinarySemantic.retryIndices(listOf(0,0,1,1,2,2,3,3)).isEmpty())
    }

    @Test fun completedResourceWindowAdvancesButDoesNotExhaustTheLibrary(){
        val initial=NexusE08OrdinarySemantic.SweepCursor()
        val (cursor,advanced)=NexusE08OrdinarySemantic.advanceSweep(initial,NexusE08OrdinarySemantic.FitCursor(4120,2))
        assertTrue(advanced)
        assertEquals(4120,cursor.after)
        assertFalse(cursor.exhausted)
        val (unchanged,blocked)=NexusE08OrdinarySemantic.advanceSweep(cursor,NexusE08OrdinarySemantic.FitCursor(4120,2))
        assertFalse(blocked)
        assertEquals(cursor,unchanged)
        val (end,exhausted)=NexusE08OrdinarySemantic.advanceSweep(cursor,NexusE08OrdinarySemantic.FitCursor(9711,1))
        assertTrue(exhausted)
        assertEquals(NexusE08OrdinarySemantic.SweepCursor(0,true),end)
        val (wrapped,repeat)=NexusE08OrdinarySemantic.advanceSweep(end,NexusE08OrdinarySemantic.FitCursor(12,2))
        assertFalse(repeat)
        assertEquals(NexusE08OrdinarySemantic.SweepCursor(12,true),wrapped)
    }
    private fun model(direction:String,cutoff:Double,lift:Double,groups:Int=8)=JSONObject()
        .put("concept","concept-local").put("direction",direction).put("dimension",3).put("cutoff",cutoff)
        .put("producerRevision",sha(777)).put("producerNamespace",sha(778))
        .put("qualification",JSONObject().put("admitted",true).put("heldAdjustedConservativeLift",lift)
            .put("study",JSONObject().put("positiveGroups",groups).put("unlabeledGroups",groups).put("conservativeLift90",lift))
            .put("held",JSONObject().put("positiveGroups",groups).put("unlabeledGroups",groups).put("conservativeLift90",lift)))

    @Test fun strongerNewWindowCannotDiscardAnIndependentRareMode(){
        val common=model("7f0000",0.8,0.2)
        val rare=model("007f00",0.7,0.15)
        val stronger=model("7f0000",0.8,0.3)
        assertFalse(NexusE08OrdinarySemantic.replacesBank(listOf(common,rare),listOf(stronger)))
        val distinct=model("00007f",0.8,0.8)
        assertFalse(NexusE08OrdinarySemantic.replacesBank(listOf(common),listOf(distinct)))
        assertFalse(NexusE08OrdinarySemantic.replacesBank(listOf(common),
            listOf(JSONObject(stronger.toString()).put("observationScope","image-candidate"))))
        assertFalse(NexusE08OrdinarySemantic.replacesBank(listOf(common),listOf(model("7f0000",0.79,0.9))))
        assertFalse(NexusE08OrdinarySemantic.replacesBank(listOf(common),listOf(model("7f0000",0.8,0.9,4))))
        assertFalse(NexusE08OrdinarySemantic.replacesBank(listOf(common),listOf(model("7f0000",0.8,0.1))))
        assertTrue(NexusE08OrdinarySemantic.replacesBank(listOf(common,rare),listOf(stronger,rare)))
        assertFalse(NexusE08OrdinarySemantic.replacesBank(listOf(common,rare),listOf(stronger,rare,distinct)))
        assertFalse(NexusE08OrdinarySemantic.replacesBank(listOf(common),emptyList()))
        assertTrue(NexusE08OrdinarySemantic.replacesBank(emptyList(),listOf(distinct)))
    }
    @Test fun freshJointCalibrationPreservesEveryOldPredicateAndExactCustody(){
        val common=model("7f0000",0.8,0.2)
        val rare=model("007f00",0.7,0.15)
        val novel=model("00007f",0.9,0.3)
        val prior=listOf(common,rare)
        val ids=prior.map(NexusCorpusProtocol::digest).toSet()
        fun counts(matches:Int,unlabelled:Int)=JSONObject().put("positiveGroups",8).put("positiveMatches",matches)
            .put("unlabeledGroups",8).put("unlabeledMatches",unlabelled)
        fun joint(m:JSONObject)=JSONObject(m.toString()).apply{
            getJSONObject("qualification").put("jointFixedModeRequalification",true).put("freshJointHeldOnly",true)
                .put("heldAdjustedConservativeLift",0.05).put("jointUnionAdjustedConservativeLift",0.02)
                .put("jointPriorIds",org.json.JSONArray(ids.toList())).put("jointExpansionNonregressing",true)
                .put("jointIncumbentStudy",counts(5,1)).put("jointUnionStudy",counts(7,1))
                .put("jointIncumbentHeld",counts(5,1)).put("jointUnionHeld",counts(7,1))
        }
        val combined=listOf(joint(common),joint(rare),joint(novel))
        assertTrue(NexusE08OrdinarySemantic.jointlyReplacesBank(prior,combined,ids))
        val extraControl=combined.map{JSONObject(it.toString()).apply{getJSONObject("qualification").put("jointUnionHeld",counts(7,2))}}
        assertFalse(NexusE08OrdinarySemantic.jointlyReplacesBank(prior,extraControl,ids))
        val noGain=combined.map{JSONObject(it.toString()).apply{getJSONObject("qualification").put("jointUnionHeld",counts(5,1))}}
        assertFalse(NexusE08OrdinarySemantic.jointlyReplacesBank(prior,noGain,ids))
        val missing=combined.map{JSONObject(it.toString()).apply{getJSONObject("qualification").remove("jointIncumbentHeld")}}
        assertFalse(NexusE08OrdinarySemantic.jointlyReplacesBank(prior,missing,ids))
        assertFalse(NexusE08OrdinarySemantic.jointlyReplacesBank(prior,combined.drop(1),ids))
        assertFalse(NexusE08OrdinarySemantic.jointlyReplacesBank(prior,combined,setOf(sha(999))))
        assertFalse(NexusE08OrdinarySemantic.jointlyReplacesBank(prior,listOf(common,rare,novel),ids))
        combined.last().getJSONObject("qualification").put("heldAdjustedConservativeLift",0)
        assertFalse(NexusE08OrdinarySemantic.jointlyReplacesBank(prior,combined,ids))
        combined.last().getJSONObject("qualification").put("heldAdjustedConservativeLift",0.05).put("jointUnionAdjustedConservativeLift",0)
        assertFalse(NexusE08OrdinarySemantic.jointlyReplacesBank(prior,combined,ids))
    }

    @Test fun outOfOrderHardControlCannotAdvanceOrdinarySweepOnResourceRetry(){
        // A highly related source nominated far beyond the sequential
        // cursor may be retained by the fit, but its ID is not a frontier.
        assertEquals(40,NexusE08OrdinarySemantic.ordinaryFittedFrontier(listOf(10,40,70),listOf(10,40)))
        assertNull(NexusE08OrdinarySemantic.ordinaryFittedFrontier(listOf(10,40),listOf(10,40)))
        assertNull(NexusE08OrdinarySemantic.ordinaryFittedFrontier(emptyList(),emptyList()))
        assertThrows(IllegalArgumentException::class.java){NexusE08OrdinarySemantic.ordinaryFittedFrontier(listOf(10,40),listOf(9000))}
        assertThrows(IllegalArgumentException::class.java){NexusE08OrdinarySemantic.ordinaryFittedFrontier(listOf(10,40,70),listOf(10,70))}
    }
}
