package com.asterion.nexus

import org.json.JSONObject
import kotlin.math.*

internal object NexusPersonalAcousticSummary {
    /** Summarize the existing whole-source acoustic observer without retaining
     * interval order or observed opening samples. Recurrence statistics are
     * broad time-scale bins, not notes, beat positions or a reconstruction. */
    fun summarize(observation:JSONObject):List<Double> {
        require(observation.getString("schema")=="asterion.creator-acoustic-observation/1")
        val rate=observation.getInt("sampleRate");val channels=observation.getInt("channels");val frames=observation.getLong("frames")
        require(rate>0&&channels>0&&frames>0)
        val intervals=observation.getJSONArray("intervals")
        require(intervals.length()>0)
        var covered=0L;var power=0.0;var rmsSum=0.0;var peak=0.0;var delta=0.0;var crossings=0.0
        var rmsMin=1.0;var rmsMax=0.0
        for(i in 0 until intervals.length()){
            val a=intervals.getJSONObject(i);val n=a.getLong("frames")
            val rms=a.getDouble("rms");val level=a.getDouble("peak");val diff=a.getDouble("meanAbsoluteDifference")
            val z=a.getLong("zeroCrossings")
            require(n>0&&rms in 0.0..1.0&&level in 0.0..1.0&&diff in 0.0..2.0&&z in 0..n)
            covered=Math.addExact(covered,n);power+=rms*rms*n;rmsSum+=rms*n;peak+=level*n;delta+=diff*n;crossings+=z
            rmsMin=min(rmsMin,rms);rmsMax=max(rmsMax,rms)
        }
        require(covered==frames)
        val recurrence=observation.getJSONObject("temporalRecurrence")
        require(recurrence.getString("schema")=="asterion.creator-acoustic-pulse-observation/1"&&
            recurrence.getLong("frames")==frames&&recurrence.getInt("sampleRate")==rate&&
            recurrence.getBoolean("wholeFrameCoverage")&&recurrence.getInt("crossSplitPairs")==0)
        val hop=recurrence.getInt("hopFrames");require(hop>0)
        val peaks=recurrence.getJSONArray("fitSelectedLocalPeaks")
        val bins=DoubleArray(5);var valid=0
        fun correlation(j:JSONObject):Double{
            val left=j.getDouble("priorPower");val right=j.getDouble("currentPower");val cross=j.getDouble("crossProduct")
            val n=j.getLong("pairs");val active=j.getLong("activePairs")
            require(left>=0&&right>=0&&cross>=0&&n>=0&&active in 0..n)
            if(left==0.0||right==0.0||active==0L)return 0.0
            return (cross/sqrt(left*right)).coerceIn(0.0,1.0)
        }
        for(i in 0 until peaks.length()){
            val row=peaks.getJSONObject(i);val lag=row.getInt("lagBlocks");require(lag>0)
            val h=correlation(row.getJSONObject("withheld"));val f=correlation(row.getJSONObject("fit"))
            // Only recurrence consistent in two disjoint halves contributes.
            val strength=min(f,h)
            if(strength<=0.0)continue
            val seconds=lag.toDouble()*hop/rate
            val bin=when{seconds<0.25->0;seconds<0.5->1;seconds<1->2;seconds<2->3;else->4}
            bins[bin]=max(bins[bin],strength);valid++
        }
        val mean=rmsSum/frames
        return (listOf(
            ln1p(frames.toDouble()/rate).coerceAtMost(20.0)/20.0,
            ln1p(channels.toDouble()).coerceAtMost(5.0)/5.0,
            sqrt(power/frames),mean,sqrt(max(0.0,power/frames-mean*mean)),
            rmsMax-rmsMin,peak/frames,(delta/frames/2).coerceIn(0.0,1.0),
            (crossings/frames).coerceIn(0.0,1.0),if(valid>0)1.0 else 0.0
        )+bins.toList()).also{values->require(values.all{it.isFinite()&&it in 0.0..1.0})}
    }
}
