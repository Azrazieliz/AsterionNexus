package com.asterion.nexus

import kotlin.math.*

internal object NexusDecodedReviewAudio {
    /** Gain-insensitive low-rate decoded PCM corroboration. Silence, a
     * phase-ambiguous isolated tone, gaps and changed passages abstain.
     * Lag is only a comparison allowance, never a playback correction. */
    fun compare(a:FloatArray,b:FloatArray,stop:()->Boolean={false}):Double?{
        if(a.size!=b.size||a.size<256)return null
        val guard=minOf(200,a.size/8);val start=guard;val end=a.size-guard
        fun correlation(lag:Int,stride:Int):Double?{
            var xx=0.0;var yy=0.0;var xy=0.0;var sx=0.0;var sy=0.0;var n=0
            for(i in start until end step stride){
                val x=a[i].toDouble();val y=b[i+lag].toDouble()
                if(!x.isFinite()||!y.isFinite())continue
                xx+=x*x;yy+=y*y;xy+=x*y;sx+=x;sy+=y;n++
            }
            if(n<(end-start)/stride*0.9||n<32)return null
            val vx=xx-sx*sx/n;val vy=yy-sy*sy/n
            if(vx/n<0.000004||vy/n<0.000004)return null
            return (xy-sx*sy/n)/sqrt(vx*vy)
        }
        val lags=ArrayList<Pair<Int,Double>>()
        for(lag in -guard..guard){if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Media comparison paused");correlation(lag,4)?.let{lags.add(lag to it)}}
        val best=lags.maxByOrNull{it.second}?:return null
        if(best.second<.94||lags.any{abs(it.first-best.first)>40&&it.second>=best.second-.012})return null
        var precise=-1.0
        for(lag in maxOf(-guard,best.first-3)..minOf(guard,best.first+3)){
            if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Media comparison paused");precise=maxOf(precise,correlation(lag,1)?:-1.0)
        }
        return precise.takeIf{it>=.94}
    }
}
