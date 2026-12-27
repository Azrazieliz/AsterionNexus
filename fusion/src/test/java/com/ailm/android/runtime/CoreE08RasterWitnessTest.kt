package com.ailm.android.runtime

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CoreE08RasterWitnessTest {
    private fun witness(source:String,digest:String)=JSONObject().put("schema","asterion.decoded-rgba16-raster/1")
        .put("sourceSha256",source).put("digest",digest).put("sourceExtent",JSONArray(listOf(3,2)))
        .put("sampleFormat","uint16-expanded-rgba-be").put("samples",6)
        .put("completeOriginalCoverage",true).put("identityClaim",false).put("deletionAuthority",false)
    @Test fun losslessReencodingsJoinOneConservativeQualificationGroup(){
        val old="1".repeat(64);val new="4".repeat(64);val unrelated="8".repeat(64)
        val raster="a".repeat(64)
        val first=CoreE08RasterWitness.key(witness(old,raster),old)!!
        val second=CoreE08RasterWitness.key(witness(new,raster),new)!!
        val other=CoreE08RasterWitness.key(witness(unrelated,"b".repeat(64)),unrelated)!!
        val groups=CoreE08SourceGroups.group(sequenceOf(old to first,new to second,unrelated to other))
        assertEquals(old,groups[old]);assertEquals(old,groups[new]);assertEquals(unrelated,groups[unrelated])
        assertNull(CoreE08RasterWitness.key(witness(old,raster),new))
        assertNull(CoreE08RasterWitness.key(witness(old,raster).put("samples",5),old))
        assertNull(CoreE08RasterWitness.key(witness(old,raster).put("deletionAuthority",true),old))
    }
}
