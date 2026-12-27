package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorPerceptionCoreTest {
    @org.junit.Test fun disjointTemporalPartitionsCoverEveryOriginalFrame(){
        val positions=NexusCreatorPerceptionCore.temporalPartitions(105,10).toList()
        org.junit.Assert.assertEquals(listOf(0L,100L,50L),positions.take(3))
        org.junit.Assert.assertEquals((0L..100L step 10).toList(),positions.sorted())
        org.junit.Assert.assertEquals(listOf(0L),NexusCreatorPerceptionCore.temporalPartitions(1,10).toList())
    }

    @Test fun followsEnrolledHeadAndActualExtent(){
        val card=JSONObject().put("contextCapacity",502).put("tokenCapacity",181)
            .put("interpretationOperations",JSONObject().put("image","interpret/image").put("audio","interpret/audio")
                .put("text","different"))
            .put("observationWindows",JSONObject().put("image",JSONObject().put("source_extent",JSONArray(listOf(4,17,29)))))
        val model=checkNotNull(NexusCreatorPerceptionCore.Card.parse(card,JSONObject().put("interpret/image",JSONObject())))
        assertEquals(502,model.context);assertEquals(listOf(4,17,29),model.windows["image"])
        assertEquals(setOf("image"),model.operations.keys)
        assertEquals(181,model.schema().getInt("maxProperties"))
        assertFalse(model.schema().has("properties"))
    }
    @Test fun textSpansAreExactOriginalBytes(){
        val source="雪の夜に🌸; an unfamiliar word\ncombining e\u0301."
        val bytes=source.toByteArray(Charsets.UTF_8)
        val spans=NexusCreatorPerceptionCore.spans(source,9).toList()
        assertEquals(source,spans.joinToString(""){it.text})
        for(s in spans)assertArrayEquals(bytes.copyOfRange(s.start,s.end),s.text.toByteArray(Charsets.UTF_8))
    }
    @Test fun sentenceAndBridgeWindowsPreserveExactUnicodeAndBoundaryEvidence(){
        val source="雪。 A very long sentence with 🌸 and snow. Final."
        val bytes=source.toByteArray(Charsets.UTF_8);val spans=NexusCreatorPerceptionCore.spans(source,17).toList()
        assertEquals(source,spans.joinToString(""){it.text});assertTrue(spans.first().rightBoundaryCandidate)
        for((a,z)in spans.zipWithNext()){
            val bridge=checkNotNull(NexusCreatorPerceptionCore.bridge(a,z,17))
            assertTrue(bridge.start<a.end&&bridge.end>a.end&&bridge.end-bridge.start<=17)
            assertArrayEquals(bytes.copyOfRange(bridge.start,bridge.end),bridge.text.toByteArray(Charsets.UTF_8))
        }
        val values=JSONObject().put("complete",true).put("values",JSONArray().put(JSONObject().put("value",JSONObject().put("subject","雪"))))
        val locations=NexusCreatorPerceptionCore.alternatives(values,"雪 and 雪").getJSONObject(0).getJSONArray("literalSupport")
        assertEquals(2,locations.length());assertEquals(0,locations.getJSONObject(0).getInt("startByte"));assertEquals(8,locations.getJSONObject(1).getInt("startByte"))
    }
    @Test fun literalSupportIsNotAnAcceptanceDecision(){
        val result=JSONObject().put("complete",true).put("values",JSONArray().put(JSONObject().put("value",
            JSONObject().put("subject","雪").put("unverified","none"))))
        val rows=NexusCreatorPerceptionCore.alternatives(result,"a雪b")
        assertEquals(1,rows.length())
        val row=rows.getJSONObject(0)
        assertFalse(row.getBoolean("independentlyAccepted"))
        val exact=row.getJSONArray("literalSupport")
        assertEquals(1,exact.length());assertEquals("/subject",exact.getJSONObject(0).getString("path"))
        assertEquals(1,exact.getJSONObject(0).getInt("startByte"));assertEquals(4,exact.getJSONObject(0).getInt("endByte"))
    }
    @Test fun incompleteSearchRetainsOnlyProvisionalValues(){
        val output=JSONObject("""{"complete":false,"values":[{"value":{"category":"unknown"}}]}""")
        val row=NexusCreatorPerceptionCore.alternatives(output,null).getJSONObject(0)
        assertFalse(row.getBoolean("searchComplete"));assertFalse(row.getBoolean("independentlyAccepted"))
        assertEquals(0,row.getJSONArray("literalSupport").length())
    }
    @Test fun oddRasterPartitionsExhaustEveryNativePixelExactlyOnce(){
        val plan=NexusCreatorPerceptionCore.RasterPlan(79,35,7,9,null)
        val rows=plan.regions().toList()
        assertEquals(plan.root,rows.first())
        assertTrue(rows.zipWithNext().all{(a,b)->a.depth<=b.depth})
        val leaves=rows.filter{it.nativeExtent(7,9)}
        val count=IntArray(79*35)
        for(leaf in leaves)for(y in leaf.top until leaf.bottom)for(x in leaf.left until leaf.right)count[y*79+x]++
        assertTrue(count.all{it==1})
        assertEquals(79L*35,leaves.sumOf{it.area})
        for(row in rows.drop(1)){
            val parent=rows.single{it.id==row.parent}
            assertTrue(row.left>=parent.left&&row.right<=parent.right&&row.top>=parent.top&&row.bottom<=parent.bottom)
        }
    }
    @Test fun measuredDetailPrioritizesRegionsWithoutLosingCoverage(){
        val cells=JSONArray((0 until 256).map{i->JSONArray(listOf(16,4080,1600,160000,if(i/16>=8&&i%16>=8)1600 else 0,0,0,0,0))})
        val survey=JSONObject().put("completeNativeResolution",true).put("width",64).put("height",64).put("cells",cells)
        val plan=NexusCreatorPerceptionCore.RasterPlan(64,64,8,8,survey)
        val children=plan.regions().filter{it.depth==1}.toList()
        assertEquals(4,children.size);assertEquals(32,children.first().left);assertEquals(32,children.first().top)
        assertTrue(plan.detail(children.first())>plan.detail(children.last()))
        assertEquals(4096L,plan.regions().filter{it.nativeExtent(8,8)}.sumOf{it.area})
    }
    @Test fun parentContextUsesOnlyAgreementAndExactWholeFields(){
        val child=NexusCreatorPerceptionCore.Region("r/0","r",1,0,0,17,17)
        val parent=JSONObject("""{"alternatives":[{"value":{"shape":"雪","identity":"A"}},{"value":{"shape":"雪","identity":"B"}}]}""")
        val context=NexusCreatorPerceptionCore.regionCondition(child,parent,80)
        assertTrue(context.contains("hyp?"));assertTrue(context.contains("雪"));assertFalse(context.contains("identity"))
        val short=NexusCreatorPerceptionCore.regionCondition(child,parent,18)
        assertFalse(short.contains("hyp?"));assertTrue(short.toByteArray(Charsets.UTF_8).size<=18)
    }
    @Test fun measuredWorkReservesCoarseCoverageBeforeFairDetail(){
        val effort=NexusCreatorPerceptionCore.Effort(1800)
        // Three independent whole originals are observed first.
        repeat(3){assertTrue(effort.next());effort.record(90)}
        assertEquals(330L,effort.remaining())
        val first=effort.spent();val firstShare=effort.fairShare(3)
        assertEquals(110L,firstShare)
        assertTrue(effort.nextWithin(first,firstShare));effort.record(90)
        assertFalse(effort.nextWithin(first,firstShare))
        val next=effort.spent();val share=effort.fairShare(2)
        assertEquals(120L,share)
        assertTrue(effort.nextWithin(next,share));effort.record(90)
        val final=effort.spent();val lastShare=effort.fairShare(1)
        assertEquals(150L,lastShare)
        assertTrue(effort.nextWithin(final,lastShare));effort.record(90)
        assertFalse(effort.next())
        assertEquals(540L,effort.spent())
    }
    @Test fun effortUsesActualMeasuredWork(){
        val budget=NexusCreatorPerceptionCore.Effort(900)
        assertTrue(budget.next());budget.record(120);assertTrue(budget.next());budget.record(120);assertFalse(budget.next())
        assertEquals(240L,budget.spent())
    }
    @Test fun repeatedOverlappingLiteralRolesShareSourceScan(){
        val text="a".repeat(4096)+"雪雪雪"
        val output=JSONObject("""{"complete":true,"values":[{"value":{"x":"aa","y":"aa","z":"雪雪"}},{"value":{"x":"aa"}}]}""")
        var work=0L
        val actual=NexusCreatorPerceptionCore.alternatives(output,text,work={work+=it})
        val first=actual.getJSONObject(0).getJSONArray("literalSupport")
        assertEquals(4095*2+2,first.length())
        assertEquals(4095,actual.getJSONObject(1).getJSONArray("literalSupport").length())
        val unicode=(0 until first.length()).map{first.getJSONObject(it)}.filter{it.getString("path")=="/z"}
        assertEquals(listOf(4096,4099),unicode.map{it.getInt("startByte")})
        assertEquals(listOf(4102,4105),unicode.map{it.getInt("endByte")})
        assertTrue(work<100_000)
    }
}
