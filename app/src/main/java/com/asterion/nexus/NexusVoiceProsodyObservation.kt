package com.asterion.nexus

import org.json.JSONObject
import kotlin.math.*

/** Measured source-only vocal/acoustic candidates. Periodicity is not a
 * phoneme, note, speaker identity or vocal/nonvocal classification. Use real
 * contiguous PCM and leave weak or silent periodicity unresolved. */
internal object NexusVoiceProsodyObservation{
    fun measure(samples:FloatArray,rate:Int):JSONObject{
        require(rate>0&&samples.size>=2&&samples.all{it.isFinite()&&it in -1f..1f})
        val mean=samples.sumOf{it.toDouble()}/samples.size
        val energy=samples.sumOf{(it-mean)*(it-mean)}
        var crossing=0
        for(i in 1 until samples.size)if((samples[i]-mean>=0)!=(samples[i-1]-mean>=0))crossing++
        val rms=sqrt(samples.sumOf{it.toDouble()*it}/samples.size)
        val peak=samples.maxOf{abs(it)}
        val out=JSONObject().put("schema","nexus.acoustic-prosody-observation/1").put("sampleRate",rate)
            .put("frames",samples.size).put("rms",rms).put("peak",peak.toDouble()).put("zeroCrossings",crossing)
            .put("frequencyHz",JSONObject.NULL).put("periodicity",0.0).put("claimsVocalIdentity",false)
        // At least two full periods are required to compare a lag. The
        // range is an observation grid, not a restriction on voice output.
        val block=max(1,rate/12_000);val analysisRate=rate.toDouble()/block
        val reduced=DoubleArray(samples.size/block){i->(0 until block).sumOf{j->samples[i*block+j].toDouble()}/block}
        val minLag=max(1,ceil(analysisRate/1200).toInt());val maxLag=min((analysisRate/45).toInt(),reduced.size/2)
        out.put("periodicityAnalysisRate",analysisRate).put("periodicityBlock",block)
        if(energy<=1e-10||minLag>=maxLag)return out.put("state","unresolved-periodicity")
        val reducedMean=reduced.average()
        fun correlation(lag:Int):Double{
            var dot=0.0;var left=0.0;var right=0.0
            for(i in lag until reduced.size){val a=reduced[i-lag]-reducedMean;val b=reduced[i]-reducedMean;dot+=a*b;left+=a*a;right+=b*b}
            return if(left>0&&right>0)(dot/sqrt(left*right)).coerceIn(-1.0,1.0)else 0.0
        }
        // Select the earliest strong local maximum rather than a later
        // multiple of the same periodic cycle. Keep the actual strength.
        var previous=correlation(minLag);var current=correlation(minLag+1)
        var chosen=0;var strength=0.0;var best=0.0
        for(lag in minLag+1 until maxLag){
            val next=correlation(lag+1);best=max(best,current)
            if(current>=previous&&current>next&&current>=0.82&&chosen==0){chosen=lag;strength=current}
            previous=current;current=next
        }
        return if(chosen==0)out.put("periodicity",best.coerceAtLeast(0.0)).put("state","unresolved-periodicity")
        else out.put("state","measured-periodicity").put("frequencyHz",analysisRate/chosen).put("periodicity",strength)
    }
}
