package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusE08SubjectAssociationTest {
    private val source="a".repeat(64);private val taxonomy="b".repeat(64)
    private fun runs(vararg pairs:Pair<Int,Int>)=JSONArray(pairs.map{JSONArray(listOf(it.first,it.second))})
    private fun groups()=JSONArray(listOf(JSONObject().put("identity","left").put("regions",JSONArray(listOf(0))),
        JSONObject().put("identity","right").put("regions",JSONArray(listOf(1)))))
    private fun slots()=JSONArray(listOf(JSONObject().put("subjectIndex",0).put("group","left"),JSONObject().put("subjectIndex",1).put("group","right")))
    private fun proposal(x:Int,y:Int,w:Int,h:Int)=JSONObject().put("taxonomyScope","subject").put("taxonomyPin",JSONObject().put("sha256",taxonomy))
        .put("sourceBounds",JSONArray(listOf(x,y,w,h)))
    private fun body(vararg rows:JSONObject)=JSONObject().put("source",source).put("sourceExtent",JSONArray(listOf(4,8)))
        .put("coordinateFrame","original-top-left-y-down-unrotated").put("coordinateFrameVerified",true).put("observations",JSONArray(rows.toList()))
    private fun support(runs:JSONArray,count:Int)=JSONObject().put("source",source).put("encoding","sorted-half-open-source-pixel-runs")
        .put("extent",JSONArray(listOf(4,8))).put("runs",runs).put("count",count)
    @Test fun exactSourceRunsAssignOnlyUniquelySupportedSubject(){
        val left=proposal(0,0,3,4);val right=proposal(4,0,3,4);val overlap=proposal(2,0,4,4)
        val data=body(left,right,overlap)
        val leftSupport=support(runs(0 to 4,8 to 12,16 to 20,24 to 28),16)
        val rightSupport=support(runs(4 to 8,12 to 16,20 to 24,28 to 32),16)
        NexusE08SubjectAssociation.associate(data,source,taxonomy,"task","object",JSONObject(),slots(),groups(),{if(it==0)leftSupport else rightSupport}){}
        assertEquals(0,left.getJSONObject("subjectAssociation").getInt("subjectIndex"))
        assertEquals(1,right.getJSONObject("subjectAssociation").getInt("subjectIndex"))
        assertFalse(overlap.has("subjectAssociation"))
        assertEquals(12,left.getJSONObject("subjectAssociation").getLong("subjectSupportLowerBound"))
        assertFalse(left.getJSONObject("subjectAssociation").getBoolean("semanticGroundTruth"))
    }
    @Test fun fragmentedSignedSubjectUsesAnExactUnionWithoutOverlappingVotes(){
        val group=groups();group.getJSONObject(0).put("regions",JSONArray(listOf(2,0)))
        val slot=slots();slot.getJSONObject(0).put("supportRegions",JSONArray(listOf(0,2)))
        val left=proposal(0,0,3,4);val cross=proposal(2,0,4,4)
        val data=body(left,cross)
        // Neither fragment alone provides a majority of the left aperture.
        val top=support(runs(0 to 3,8 to 9),4)
        val bottom=support(runs(16 to 19,24 to 25),4)
        val right=support(runs(4 to 8,12 to 16,20 to 24,28 to 32),16)
        NexusE08SubjectAssociation.associate(data,source,taxonomy,"task","object",JSONObject(),slot,group,{when(it){0->top;2->bottom;else->right}}){}
        val proof=left.getJSONObject("subjectAssociation")
        assertEquals("nexus.e08-inferred-subject-aperture/2",proof.getString("schema"))
        assertEquals(8,proof.getLong("subjectSupportLowerBound"))
        assertEquals(2,proof.getJSONArray("supportRegionCustody").length())
        assertFalse(cross.has("subjectAssociation"))
        val redundant=proposal(0,0,3,4)
        // Two separate signed measurement regions may overlap perfectly.
        // Summing them would create a false 8-pixel majority over 12.
        NexusE08SubjectAssociation.associate(body(redundant),source,taxonomy,"task","object",JSONObject(),slot,group,{if(it==1)right else top}){}
        assertFalse(redundant.has("subjectAssociation"))
        val partial=proposal(0,0,3,4)
        NexusE08SubjectAssociation.associate(body(partial),source,taxonomy,"task","object",JSONObject(),slot,group,{if(it==0)top else if(it==2)bottom else null}){}
        assertFalse(partial.has("subjectAssociation"))
    }
    @Test fun missingSupportUnverifiedFramesAndNonMajorityAbstain(){
        val row=proposal(0,0,3,4)
        val data=body(row)
        val small=support(runs(0 to 1),1)
        NexusE08SubjectAssociation.associate(data,source,taxonomy,"task","object",JSONObject(),slots(),groups(),{if(it==0)small else null}){}
        assertFalse(row.has("subjectAssociation"))
        data.put("coordinateFrameVerified",false)
        NexusE08SubjectAssociation.associate(data,source,taxonomy,"task","object",JSONObject(),slots(),groups(),{small}){}
        assertFalse(row.has("subjectAssociation"))
        assertNull(NexusE08SubjectAssociation.unique(NexusE08SubjectAssociation.Box(0,0,3,4),listOf(NexusE08SubjectAssociation.Support(0,"left",0,6,"digest"))))
    }
    @Test fun exactRunMathHandlesMultirowAndRejectsBadCount(){
        val rect=NexusE08SubjectAssociation.Box(2,1,3,2)
        assertArrayEquals(longArrayOf(6),NexusE08SubjectAssociation.intersection(runs(4 to 28),24,8,4,listOf(rect),{}))
        assertThrows(IllegalArgumentException::class.java){
            NexusE08SubjectAssociation.intersection(runs(4 to 28),23,8,4,listOf(rect),{})
        }
    }
    @Test fun provisionalComponentsAndRelationsRequireExactSampledSupportWithoutIdentityAuthority(){
        fun region(id:Int,x:Int)=JSONObject().put("region",id).put("sourceBounds",JSONArray(listOf(x,0,4,4)))
        fun component(id:Int,x:Int)=JSONObject().put("id",id).put("sourceBounds",JSONArray(listOf(x,0,4,4)))
            .put("regions",JSONArray(listOf(id))).put("coveredPixels",16).put("touchesFrame",true).put("boundaryContrast",0.7)
            .put("supportKind","connected-frozen-feature-apertures").put("coverageKind","sampled-aperture-area")
            .put("subjectEstablished",false).put("canonicalWrite",false).put("localizedRegionGroundTruth",false)
        val proposals=JSONArray(listOf(component(0,0),component(1,4)))
        val projection=JSONObject().put("sourceExtent",JSONArray(listOf(4,8)))
            .put("regions",JSONArray(listOf(region(0,0),region(1,4)))).put("subjectProposals",proposals)
        fun hit(id:Int,c:String)=JSONObject().put("region",id).put("concept",c).put("confidence",0.2)
            .put("canonicalWrite",false).put("semanticLabelEstablished",false)
        fun instance(id:Int,x:Int,c:String,key:String)=JSONObject().put("id",key).put("concept",c)
            .put("sourceBounds",JSONArray(listOf(x,0,4,4))).put("regions",JSONArray(listOf(id))).put("coveredPixels",16)
            .put("confidence",0.2).put("subjectCandidates",JSONArray(listOf(id))).put("coverageKind","sampled-aperture-area")
            .put("semanticLabelEstablished",false).put("canonicalWrite",false).put("localizedRegionGroundTruth",false)
        val ia=instance(0,0,"AA001","a".repeat(64));val iz=instance(1,4,"BB001","b".repeat(64))
        val relation=JSONObject().put("a",ia.getString("id")).put("b",iz.getString("id")).put("kind","adjacent")
            .put("leftOf",true).put("above",false).put("horizontalGap",0).put("verticalGap",0)
            .put("semanticRelationEstablished",false).put("canonicalWrite",false)
        val native=JSONObject().put("canonicalWrite",false).put("semanticLabelEstablished",false).put("localGeometryComplete",true)
            .put("subjectProposals",proposals).put("localInstances",JSONArray(listOf(ia,iz))).put("observedRelations",JSONArray(listOf(relation)))
        fun candidate()=body(hit(0,"AA001"),hit(1,"BB001"))
        val actual=candidate()
        NexusE08SubjectAssociation.provisionalGeometry(projection,actual,native)
        assertTrue(actual.getBoolean("localGeometryComplete"))
        assertEquals(2,actual.getJSONArray("subjectProposals").length())
        assertFalse(actual.getBoolean("subjectEstablished"))
        assertEquals(1,actual.getJSONArray("observedRelations").length())
        val initial=body()
        NexusE08SubjectAssociation.provisionalGeometry(projection,initial,null)
        assertEquals(2,initial.getJSONArray("subjectProposals").length())
        assertFalse(initial.getBoolean("subjectEstablished"))
        iz.put("confidence",0.9)
        val invalid=candidate()
        NexusE08SubjectAssociation.provisionalGeometry(projection,invalid,native)
        assertFalse(invalid.getBoolean("localGeometryComplete"))
        assertFalse(invalid.has("observedRelations"))
        iz.put("confidence",0.2)
        relation.put("kind","overlap")
        val falseRelation=candidate()
        NexusE08SubjectAssociation.provisionalGeometry(projection,falseRelation,native)
        assertFalse(falseRelation.getBoolean("localGeometryComplete"))
    }
    @Test fun exactSpatialRunAttributionMatchesPixelOracleAcrossOverlappingBoxes(){
        val random=java.util.Random(811902)
        val width=31;val height=27
        repeat(96){
            val actual=BooleanArray(width*height){random.nextInt(7)<3}
            // Every trial contains a real contiguous run crossing rows.
            for(i in width*5+4 until width*8+9)actual[i]=true
            val runs=JSONArray();var i=0
            while(i<actual.size){if(!actual[i]){i++;continue};val a=i;while(i<actual.size&&actual[i])i++
                runs.put(JSONArray(listOf(a,i)))}
            val boxes=List(180){val x=random.nextInt(width);val y=random.nextInt(height)
                NexusE08SubjectAssociation.Box(x.toLong(),y.toLong(),(1+random.nextInt(width-x)).toLong(),(1+random.nextInt(height-y)).toLong())}
            val expected=boxes.map{b->actual.indices.count{p->actual[p]&&(p%width).toLong() in b.x until b.x+b.w&&
                (p/width).toLong() in b.y until b.y+b.h}.toLong()}.toLongArray()
            val observed=NexusE08SubjectAssociation.intersection(runs,actual.count{it}.toLong(),width.toLong(),height.toLong(),boxes,{})
            assertArrayEquals(expected,observed)
        }
    }
    @Test fun sparseSubjectSupportDoesNotRequireExpandedSourceOrPerBoxWalk(){
        val width=1_000_000L;val height=1_000_000L
        val boxes=List(4096){i->NexusE08SubjectAssociation.Box((i%64)*15000L,(i/64)*15000L,3,3)}
        val runs=JSONArray(boxes.map{b->JSONArray(listOf(b.y*width+b.x,b.y*width+b.x+2))})
        val counts=NexusE08SubjectAssociation.intersection(runs,8192L,width,height,boxes,{})
        assertArrayEquals(LongArray(4096){2},counts)
    }
}
