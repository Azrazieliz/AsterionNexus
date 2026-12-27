package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArtworkFinalRegionalStyleTest {
    private val rgba="a".repeat(64);private val output="b".repeat(64)
    private fun law(metric:String)=NexusArtworkFinalRegionalStyle.Law("fine","c".repeat(64),"d".repeat(64),
        listOf(0.0,0.0,0.5,1.0),JSONObject().put("metric",metric).put("fitRange",JSONArray(listOf(-2.0,2.0))))
    private fun capture(transparent:Boolean=false):JSONObject{
        val width=65;val height=33
        val cap=NexusArtworkFinalRegionalStyle.Capture(width,height,NexusArtworkFinalRegionalStyle.Plan(JSONObject(),JSONObject(),
            listOf(law("relativeLuminance"),law("relativeLocalContrast"),law("relativeRedGreen"),law("relativeBlueGreen"))))
        val raw=ByteArray(width*height*4)
        for(y in 0 until height)for(x in 0 until width){
            val i=(y*width+x)*4
            raw[i]=if(x<33)200.toByte() else 100
            raw[i+1]=100;raw[i+2]=100
            raw[i+3]=if(transparent&&x==0&&y==0)0 else 255.toByte()
        }
        // Split actual RGBA pixels across decoder callbacks.
        var at=0;while(at<raw.size){val n=minOf(7,raw.size-at);cap.add(raw,at,n);at+=n}
        return cap.finish(rgba,output)
    }
    @Test fun oddGridBoundaryAndPartialPixelCallbacks(){
        val result=capture().getJSONArray("relations")
        val row=result.getJSONObject(0)
        assertEquals("measured",row.getString("state"))
        // Cell 7 straddles the half boundary at x=32.5; it is excluded.
        assertEquals(29L*33,row.getLong("insidePixels"))
        assertEquals(32L*33,row.getLong("outsidePixels"))
        val redLuma=((54*200+183*100+19*100+128) shr 8)/255.0
        assertEquals(redLuma-100/255.0,row.getDouble("final"),1e-14)
        assertEquals(0.0,result.getJSONObject(1).getDouble("final"),1e-7)
        assertEquals(100/255.0,result.getJSONObject(2).getDouble("final"),1e-14)
        assertEquals(0.0,result.getJSONObject(3).getDouble("final"),1e-14)
    }
    @Test fun nonOpaqueInsideIsUnresolvedNotNegative(){
        val result=capture(true).getJSONArray("relations")
        repeat(result.length()){assertEquals("unresolved-opaque-support",result.getJSONObject(it).getString("state"))}
    }
}
