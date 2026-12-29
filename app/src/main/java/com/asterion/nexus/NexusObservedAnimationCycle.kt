package com.asterion.nexus

import org.json.JSONObject

/** Exact temporal evidence only. A playback request, static frame sequence,
 * approximate visual resemblance or an unobserved synthesized closure does
 * not establish repeatability. This detects a repeated complete prefix or a
 * non-stationary full raster closure; native regional trajectory verification
 * still owns whether the observed interval is a reusable Motion cycle. */
internal object NexusObservedAnimationCycle {
    private val p=NexusCorpusProtocol
    class Inconclusive(message:String):IllegalStateException(message)
    data class Interval(val last:Int,val evidence:String){
        init{require(last>=3&&evidence in setOf("two-observed-periods","exact-whole-source-seam"))}
        fun json(source:String,fps:Int,frames:Int,first:String,lastSha:String)=JSONObject()
            .put("schema","nexus.observed-original-cycle/1").put("sourceSha256",source).put("firstFrame",0).put("lastFrameInclusive",last)
            .put("completeSourceFrames",frames).put("fps",fps).put("firstRasterSha256",first).put("lastRasterSha256",lastSha)
            .put("evidence",evidence).put("independentQualityAccepted",false).put("physicalContactEstablished",false)
    }
    fun detect(hashes:List<String>,check:()->Unit={}):Interval?{
        if(hashes.size<4)return null
        require(hashes.all(p.sha::matches))
        val first=hashes.first()
        val varied=hashes.indexOfFirst{it!=first}
        if(varied<0)return null
        // Linear Z array over the actual decoded-raster hashes. A full
        // repeated period includes its matching closing control.
        val z=IntArray(hashes.size)
        var left=0;var right=0
        for(i in 1 until hashes.size){
            if(i%1024==0)check()
            if(i<right)z[i]=minOf(right-i,z[i-left])
            while(i+z[i]<hashes.size&&hashes[z[i]]==hashes[i+z[i]]){z[i]++;if(z[i]%1024==0)check()}
            if(i+z[i]>right){left=i;right=i+z[i]}
            if(i>=3&&varied<i&&z[i]>i)return Interval(i,"two-observed-periods")
        }
        return if(first==hashes.last()&&varied<hashes.lastIndex)Interval(hashes.lastIndex,"exact-whole-source-seam")else null
    }
    /** Admission after actual native pixel tracking, before any file is
     * materialized. Source raster closure alone is not a fitted cycle. */
    fun requireNative(report:JSONObject,proof:JSONObject){
        val interval=proof.getInt("lastFrameInclusive")+1
        require(proof.getString("schema")=="nexus.observed-original-cycle/1"&&proof.getInt("firstFrame")==0&&interval>=4&&
            proof.getInt("completeSourceFrames")>=interval&&proof.getInt("fps")>0&&p.sha.matches(proof.getString("sourceSha256"))&&
            proof.getString("evidence") in setOf("two-observed-periods","exact-whole-source-seam")&&
            p.sha.matches(proof.getString("firstRasterSha256"))&&proof.getString("firstRasterSha256")==proof.getString("lastRasterSha256")&&
            proof.get("independentQualityAccepted")==false&&proof.get("physicalContactEstablished")==false)
        val cycle=report.getJSONObject("cycle")
        val evidence=report.getJSONObject("correspondence").getJSONArray("rasters")
        val drivers=report.getJSONObject("drivers")
        if(cycle.opt("allDriversPeriodic")!=true||cycle.optInt("periodicDrivers")!=drivers.length()||drivers.length()==0||
            drivers.keys().asSequence().any{drivers.getJSONObject(it).optString("basis")!="observed-periodic-hermite"}||
            cycle.optInt("observedFrames")!=interval||cycle.optInt("playedFrames")!=interval-1||
            cycle.opt("identicalOriginalRasterEndpoint")!=true||report.optInt("clockHz")!=proof.getInt("fps")||
            evidence.length()!=interval||evidence.getJSONObject(0).optString("rasterSha256")!=proof.getString("firstRasterSha256")||
            evidence.getJSONObject(interval-1).optString("rasterSha256")!=proof.getString("lastRasterSha256"))
            throw Inconclusive("Original pixels closed, but native complete periodic trajectories were not established")
    }
}
