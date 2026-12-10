package com.asterion.nexus

import kotlin.math.*

/** Independent decoded sound/visual agreement, not a semantic classifier.
 * Fixed-rate mono PCM comparisons are invariant to gain and small codec
 * delay, but reject silence, changed dialogue, gaps and timing drift. */
internal object NexusDecodedSceneAgreement {
    const val RATE=4000
    const val GUARD_MS=4000L
    const val MAX_LAG=RATE/20
    const val FRAME_STEP_MS=500L
    data class Sound(val lagSamples:Int,val activeBlocks:Int,val mean:Double,val minimum:Double)
    data class Visual(val mean:Double,val differentFraction:Double)
    private fun checkpoint(stop:()->Boolean){
        if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Scene verification cancelled")
    }
    private fun correlation(a:FloatArray,b:FloatArray,start:Int,lag:Int,count:Int,stride:Int):Double?{
        var sx=0.0;var sy=0.0;var xx=0.0;var yy=0.0;var xy=0.0;var n=0
        for(k in 0 until count step stride){
            val i=start+k;val j=i+lag
            if(i !in a.indices||j !in b.indices)return null
            val x=a[i].toDouble();val y=b[j].toDouble()
            if(!x.isFinite()||!y.isFinite())return null
            sx+=x;sy+=y;xx+=x*x;yy+=y*y;xy+=x*y;n++
        }
        val vx=max(0.0,xx-sx*sx/n);val vy=max(0.0,yy-sy*sy/n)
        if(vx/n<0.000004&&vy/n<0.000004)return Double.NaN
        if(vx/n<0.000004||vy/n<0.000004)return -1.0
        return ((xy-sx*sy/n)/sqrt(vx*vy)).coerceIn(-1.0,1.0)
    }
    fun audio(a:FloatArray,b:FloatArray,stop:()->Boolean={false}):Sound?{
        if(a.size!=b.size||a.size>RATE*180)return null
        val guard=(GUARD_MS*RATE/1000).toInt()
        val end=a.size-guard
        val blocks=(end-guard)/RATE
        if(blocks<12)return null
        val anchors=listOf(guard,guard+(blocks/2)*RATE,guard+(blocks-1)*RATE)
        fun score(lag:Int):Double{
            checkpoint(stop)
            val values=anchors.mapNotNull{correlation(a,b,it,lag,RATE,8)}
                .filter{it.isFinite()}
            return if(values.size<2)-2.0 else values.average()
        }
        var bestLag=0;var best=-2.0
        val coarse=ArrayList<Pair<Int,Double>>()
        for(lag in -MAX_LAG..MAX_LAG step 4){
            val s=score(lag);coarse.add(lag to s)
            if(s>best){best=s;bestLag=lag}
        }
        if(best<0.95)return null
        val near=bestLag
        for(lag in max(-MAX_LAG,near-3)..min(MAX_LAG,near+3)){
            val s=score(lag)
            if(s>best){best=s;bestLag=lag}
        }
        // A second distant phase with essentially the same score is not
        // independent timing evidence (e.g. a repetitive isolated tone).
        if(coarse.any{abs(it.first-bestLag)>=RATE/100&&it.second>=best-0.01})return null
        var active=0;var sum=0.0;var worst=1.0
        for(block in 0 until blocks){
            checkpoint(stop)
            val value=correlation(a,b,guard+block*RATE,bestLag,RATE,2)?:return null
            if(value.isNaN())continue
            if(value<0.94)return null
            active++;sum+=value;worst=min(worst,value)
        }
        if(active<12||active*10<blocks*9||sum/active<0.97)return null
        return Sound(bestLag,active,sum/active,worst)
    }
    fun visual(a:IntArray,b:IntArray):Visual?{
        if(a.size!=b.size||a.size<144)return null
        var total=0L;var different=0
        for(i in a.indices){
            val r=abs((a[i] ushr 16 and 255)-(b[i] ushr 16 and 255))
            val g=abs((a[i] ushr 8 and 255)-(b[i] ushr 8 and 255))
            val blue=abs((a[i] and 255)-(b[i] and 255))
            total+=r+g+blue
            if(maxOf(r,g,blue)>24)different++
        }
        val mean=total.toDouble()/(a.size*3);val fraction=different.toDouble()/a.size
        return if(mean<=9.0&&fraction<=0.12)Visual(mean,fraction) else null
    }
}
