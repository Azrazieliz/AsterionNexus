package com.asterion.nexus

import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.DeflaterOutputStream

/** Lossless bounded transport of an explicitly reviewed native region's
 * actual original-pixel support. Never infer a rectangle from a subject tag
 * or substitute a projected mask for missing full-resolution observations. */
internal object NexusReviewedVisualRegion {
    const val SCHEMA="nexus.reviewed-source-region/1"
    const val ENCODING="zlib-delta-varint-half-open-runs/1"
    private const val TABLE="fusion_e08_region_teaching"
    private fun integer(value:Any):Long{
        val number=value as? Number?:error("Exact observed coordinate required")
        val n=number.toLong();require(n>=0&&n.toDouble()==number.toDouble());return n
    }
    private fun encode(out:ByteArrayOutputStream,value:Long){
        require(value>=0);var n=value
        while(n>=128){out.write(((n and 127).toInt() or 128));n=n ushr 7};out.write(n.toInt())
    }
    private fun hex(bytes:ByteArray):String{
        val alphabet="0123456789abcdef";val out=CharArray(Math.multiplyExact(bytes.size,2))
        for(i in bytes.indices){val b=bytes[i].toInt() and 255;out[2*i]=alphabet[b ushr 4];out[2*i+1]=alphabet[b and 15]}
        return String(out)
    }
    fun capture(originalSha:String,extent:JSONArray,runs:JSONArray,expectedPixels:Long,region:Int,aperture:String):JSONObject{
        require(originalSha.matches(Regex("[a-f0-9]{64}"))&&extent.length()==2&&region>=0&&aperture.isNotBlank())
        val h=integer(extent.get(0));val w=integer(extent.get(1));require(h>0&&w>0)
        val area=Math.multiplyExact(h,w);require(expectedPixels in 1..area&&runs.length()>0)
        val packed=ByteArrayOutputStream();var previous=0L;var count=0L
        for(i in 0 until runs.length()){
            val row=runs.getJSONArray(i);require(row.length()==2)
            val start=integer(row.get(0));val end=integer(row.get(1));require(start>=previous&&end>start&&end<=area)
            encode(packed,start-previous);encode(packed,end-start);previous=end;count=Math.addExact(count,end-start)
        }
        require(count==expectedPixels)
        val raw=packed.toByteArray();val compressed=ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use{it.write(raw)}
        return JSONObject().put("schema",SCHEMA).put("encoding",ENCODING).put("sourceSha256",originalSha)
            .put("sourceExtent",JSONArray(listOf(h,w))).put("region",region).put("aperture",aperture)
            .put("sourcePixelCount",count).put("runCount",runs.length()).put("runDigest",hex(MessageDigest.getInstance("SHA-256").digest(raw)))
            .put("runsZlibHex",hex(compressed.toByteArray())).put("actualOriginalSupport",true).put("claimsCanonicalTruth",false)
    }
    fun currentAuthority(c:Context):CoreOwnerArtworkAnalysis.Ref?=
        (NexusCoreRecognitionNative(c).selection() as? CoreOwnerArtworkAnalysis.Selection.Selected)?.ref
    fun isObservation(row:JSONObject)=row.optString("scope")=="reviewed-region"&&row.optString("sourceTable")==TABLE
    /** The v1 Binder record is a real transport grant. Oversized optional
     * region evidence remains retained in Fusion for later transport; never
     * fail or reduce ordinary full-image training merely to fit a sidecar. */
    fun fitAsset(asset:JSONObject,maximumBytes:Int){
        val observations=asset.optJSONArray("observations")?:return
        if((0 until observations.length()).none{observations.optJSONObject(it)?.let(::isObservation)==true})return
        val p=NexusCorpusProtocol
        var current=p.utf8(p.canonical(asset)).size
        if(current<=maximumBytes)return
        var removed=0
        for(i in observations.length()-1 downTo 0){
            if(current<=maximumBytes)break
            val row=observations.optJSONObject(i)?:continue;if(!isObservation(row))continue
            current-=p.utf8(p.canonical(row)).size+1;observations.remove(i);removed++
        }
        // Recheck the actual serialized record, not just allocator estimates.
        while(p.utf8(p.canonical(asset)).size>maximumBytes){
            val i=(observations.length()-1 downTo 0).firstOrNull{observations.optJSONObject(it)?.let(::isObservation)==true}?:break
            observations.remove(i);removed++
        }
        if(removed>0)asset.optJSONObject("metadata")?.let{meta->
            meta.put("reviewedRegionSupportDeferred",removed)
            if(p.utf8(p.canonical(asset)).size>maximumBytes)meta.remove("reviewedRegionSupportDeferred")
        }
    }
}
