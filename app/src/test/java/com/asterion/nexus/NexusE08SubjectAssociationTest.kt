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
}
