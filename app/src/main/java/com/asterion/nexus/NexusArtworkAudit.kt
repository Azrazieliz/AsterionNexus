package com.asterion.nexus

import android.os.CancellationSignal
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import kotlin.math.*

/** Independent streaming observation of every actual raster sample. Native
 * canvas review can use a projected grid; this observer additionally covers
 * the full frame and the real reconstruction-window boundaries. It does not
 * invent an artistic score or certify anatomy from pixel statistics. */
internal object NexusArtworkAudit {
    private fun boundaries(axis:Int,tile:Int):BooleanArray{
        val result=BooleanArray(axis)
        val intervals=NexusCanvasCapacity.intervals(axis,tile)
        if(intervals==0)return result
        for(i in 1..intervals){
            val begin=(i.toLong()*(axis-tile)/intervals).toInt()
            val prior=((i-1L)*(axis-tile)/intervals).toInt()
            val end=prior+tile
            for(at in listOf(begin,end,(begin+end)/2))if(at in 1 until axis)result[at]=true
        }
        return result
    }
    fun inspect(file:File,w:Int,h:Int,tw:Int,th:Int,signal:CancellationSignal,includeTexture:Boolean=false,includeStyleRank:Boolean=false,regions:List<NexusArtworkRegionalTexture.Scope> = emptyList()):JSONObject{
        val n=NexusCanvasCapacity.pixels(w,h)
        check(file.isFile&&file.canonicalFile==file.absoluteFile&&file.length()==n*4)
        val hash=MessageDigest.getInstance("SHA-256")
        val row=ByteArray(w*4);val previous=ByteArray(w*4)
        val vertical=boundaries(w,tw);val horizontal=boundaries(h,th)
        val texture=if(includeTexture)NexusArtworkTextureEvidence(w,h,vertical,horizontal)else null
        val regional=if(includeTexture&&regions.isNotEmpty())NexusArtworkRegionalTexture.Collector(regions,w,h,vertical,horizontal)else null
        val style=if(includeStyleRank)NexusArtworkStyleRank.Collector()else null
        var visible=0L;var translucent=0L;var opaque=0L
        var clipped=0L;var anyRgb=0L;var edge=0L;var seams=0L;var seamEdges=0L;var interior=0L;var interiorEdges=0L
        var left=0
        fun luminance(a:ByteArray,at:Int):Int=(54*(a[at].toInt() and 255)+183*(a[at+1].toInt() and 255)+19*(a[at+2].toInt() and 255)) shr 8
        fun measure(delta:Int,seam:Boolean){edge+=delta;anyRgb++
            if(seam){seams+=delta;seamEdges++}else{interior+=delta;interiorEdges++}}
        java.io.DataInputStream(file.inputStream().buffered(131072)).use{input->
            for(y in 0 until h){
                signal.throwIfCanceled();input.readFully(row);hash.update(row)
                texture?.append(row);regional?.append(row)
                for(x in 0 until w){
                    val at=x*4;style?.pixel(row,at);val alpha=row[at+3].toInt() and 255
                    if(alpha>0){
                        visible++;if(alpha==255)opaque++ else translucent++
                        if((0..2).any{val v=row[at+it].toInt() and 255;v==0||v==255})clipped++
                        val luma=luminance(row,at)
                        if(x>0&&(row[at-1].toInt() and 255)>0)measure(abs(luma-left),vertical[x])
                        if(y>0&&(previous[at+3].toInt() and 255)>0)measure(abs(luma-luminance(previous,at)),horizontal[y])
                        left=luma
                    }
                }
                row.copyInto(previous)
            }
            check(input.read()==-1)
        }
        val seamMean=if(seamEdges==0L)0.0 else seams.toDouble()/seamEdges/255.0
        val interiorMean=if(interiorEdges==0L)0.0 else interior.toDouble()/interiorEdges/255.0
        val digest=NexusCorpusProtocol.hex(hash.digest())
        return JSONObject().put("schema","nexus.artwork-full-raster-audit/1").put("width",w).put("height",h)
            .put("pixels",n).put("visible",visible).put("opaque",opaque).put("translucent",translucent)
            .put("rgbaSha256",digest).put("observedEdges",anyRgb)
            .put("meanEdge",if(anyRgb==0L)0.0 else edge.toDouble()/anyRgb/255.0)
            .put("clippedVisibleFraction",if(visible==0L)0.0 else clipped.toDouble()/visible)
            .put("boundaryEdges",seamEdges).put("boundaryMean",seamMean).put("interiorEdges",interiorEdges)
            .put("interiorMean",interiorMean).put("boundaryExcess",if(seamEdges>0&&interiorEdges>0)max(0.0,seamMean-interiorMean) else JSONObject.NULL)
            .put("artisticAcceptance","unreviewed").also{result->texture?.let{result.put("textureEvidence",it.receipt())};regional?.let{result.put("regionalTextureEvidence",it.receipt())};style?.observation(w,h,digest)?.let{result.put("styleRankObservation",it.wire())}}
    }
    /** Compare coherent fine detail in the fine/coherence and enhancement stages. Ordinary
     * foundation/material ranking must not favor sharper edges for their own
     * sake. Existing alpha, seam, clipping and overlap evidence remains an
     * independent constraint on this technical preference. */
    fun textureNonRegression(before:JSONObject,after:JSONObject):Boolean{
        require(before.getLong("pixels")==after.getLong("pixels"))
        if(after.getLong("visible")==0L||after.getLong("observedEdges")==0L)return false
        val a=before.optDouble("boundaryExcess",Double.NaN);val b=after.optDouble("boundaryExcess",Double.NaN)
        if(a.isFinite()&&b.isFinite()&&b>a+1.0/255)return false
        if(after.getDouble("clippedVisibleFraction")>before.getDouble("clippedVisibleFraction")+1.0/255)return false
        if(NexusArtworkOverlapEvidence.lessDisagreement(before.optJSONObject("nativeWindowOverlap"),after.optJSONObject("nativeWindowOverlap"))==false)return false
        return NexusArtworkTextureEvidence.compare(before.optJSONObject("textureEvidence"),after.optJSONObject("textureEvidence"))!=false&&
            NexusArtworkRegionalTexture.compare(before.optJSONObject("regionalTextureEvidence"),after.optJSONObject("regionalTextureEvidence"))!=false
    }
    /** Actual technical fine detail gain, not a seam-only improvement. */
    fun measurableFineGain(before:JSONObject,after:JSONObject):Boolean{
        if(!textureNonRegression(before,after))return false
        return NexusArtworkTextureEvidence.compare(before.optJSONObject("textureEvidence"),after.optJSONObject("textureEvidence"))==true||
            NexusArtworkRegionalTexture.compare(before.optJSONObject("regionalTextureEvidence"),after.optJSONObject("regionalTextureEvidence"))==true
    }
    fun preferableTexture(before:JSONObject,after:JSONObject):Boolean{
        require(before.getLong("pixels")==after.getLong("pixels"))
        if(after.getLong("visible")==0L||after.getLong("observedEdges")==0L)return false
        val a=before.optDouble("boundaryExcess",Double.NaN);val b=after.optDouble("boundaryExcess",Double.NaN)
        if(a.isFinite()&&b.isFinite()&&b>a+1.0/255)return false
        if(after.getDouble("clippedVisibleFraction")>before.getDouble("clippedVisibleFraction")+1.0/255)return false
        val agreement=NexusArtworkOverlapEvidence.lessDisagreement(before.optJSONObject("nativeWindowOverlap"),after.optJSONObject("nativeWindowOverlap"))
        if(agreement==false)return false
        val regional=NexusArtworkRegionalTexture.compare(before.optJSONObject("regionalTextureEvidence"),after.optJSONObject("regionalTextureEvidence"))
        if(regional==false)return false
        return when(NexusArtworkTextureEvidence.compare(before.optJSONObject("textureEvidence"),after.optJSONObject("textureEvidence"))){
            true->true
            false->false
            null->regional==true||preferable(before,after)
        }
    }
    fun preferable(before:JSONObject,after:JSONObject):Boolean{
        require(before.getLong("pixels")==after.getLong("pixels"))
        if(after.getLong("visible")==0L||after.getLong("observedEdges")==0L)return false
        val a=before.optDouble("boundaryExcess",Double.NaN);val b=after.optDouble("boundaryExcess",Double.NaN)
        val ca=before.getDouble("clippedVisibleFraction");val cb=after.getDouble("clippedVisibleFraction")
        if(b.isFinite()&&a.isFinite()&&b>a+1.0/255)return false
        if(cb>ca+1.0/255)return false
        // Prefer independently coherent native windows when matched
        // overlap was actually measured before compositing. A visible
        // average can conceal incompatible local structures.
        val agreement=NexusArtworkOverlapEvidence.lessDisagreement(before.optJSONObject("nativeWindowOverlap"),after.optJSONObject("nativeWindowOverlap"))
        if(agreement==false)return false
        // Reduce measurable seam or clipping artifacts; do not reward raw
        // contrast or indiscriminate high frequencies as beauty.
        return agreement==true||(a.isFinite()&&b.isFinite()&&b<a-1.0/255)||(cb<ca-1.0/255)
    }
}
