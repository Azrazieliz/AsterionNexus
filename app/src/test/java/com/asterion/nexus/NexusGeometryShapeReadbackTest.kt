package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusGeometryShapeReadbackTest {
    private val a=doubleArrayOf(0.0,0.0,0.0)
    private val b=doubleArrayOf(2.0,0.0,0.0)
    private val c=doubleArrayOf(0.0,3.0,0.0)
    @Test fun exactAreaIntegralIgnoresTessellationAndUniformPlacement(){
        val origin=NexusGeometryShapeReadback.Accumulator().apply{triangle(a,b,c,3.0)}.finish(1,true)
        val midpoint=doubleArrayOf(1.0,0.0,0.0)
        fun placed(v:DoubleArray)=doubleArrayOf(9.0-2*v[1],3.0+2*v[0],8.0+2*v[2])
        val split=NexusGeometryShapeReadback.Accumulator().apply{
            triangle(placed(a),placed(midpoint),placed(c),6.0)
            triangle(placed(midpoint),placed(b),placed(c),6.0)
        }.finish(2,true)
        val same=checkNotNull(NexusGeometryShapeReadback.errors(NexusGeometryShapeReadback.compare(origin,split)))
        assertTrue(same.all{it<1e-9})
        val narrow=NexusGeometryShapeReadback.Accumulator().apply{
            triangle(a,doubleArrayOf(0.05,0.0,0.0),c,0.075)
        }.finish(1,true)
        val different=checkNotNull(NexusGeometryShapeReadback.errors(NexusGeometryShapeReadback.compare(origin,narrow)))
        assertTrue(different.any{it>0.05})
    }
    @Test fun matchedDevelopmentRejectsShapeRegressionEvenWithEqualStructuralDefects(){
        val origin=NexusGeometryShapeReadback.Accumulator().apply{triangle(a,b,c,3.0)}.finish(1,true)
        val narrow=NexusGeometryShapeReadback.Accumulator().apply{
            triangle(a,doubleArrayOf(0.05,0.0,0.0),c,0.075)
        }.finish(1,true)
        fun row(comparison:org.json.JSONObject?)=org.json.JSONObject().put("sourceSha256","a".repeat(64))
            .put("seed","b".repeat(64)).put("sourceObservationDigest","c".repeat(64))
            .put("observation",org.json.JSONObject()).put("sourceWorldShapeObserved",true)
            .put("candidateWorldShapeObserved",comparison!=null).put("shapeFidelity",comparison)
        val previous=row(NexusGeometryShapeReadback.compare(origin,origin))
        val next=row(NexusGeometryShapeReadback.compare(origin,narrow))
        val compared=NexusGeometryLabDiagnosis.compare(previous,next,null)
        assertFalse(compared.getBoolean("noObservedRegression"))
        assertFalse(compared.getBoolean("focusedImprovement"))
        assertFalse(NexusGeometryLabDiagnosis.compare(previous,row(null),null).getBoolean("noObservedRegression"))
    }
    @Test fun incompleteWorldGeometryNeverBecomesReference(){
        val observation=NexusGeometryShapeReadback.Accumulator().apply{triangle(a,b,c,3.0)}
        assertNull(observation.finish(2,true))
        assertNull(observation.finish(1,false))
    }
}
