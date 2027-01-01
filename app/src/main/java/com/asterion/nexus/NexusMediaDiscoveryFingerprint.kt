package com.asterion.nexus

import kotlin.math.*

/** Sparse decoded-content lookup keys. They are intentionally lossy and
 * non-authoritative; every match still needs exact source custody and the
 * existing full-media/decoded-review proof. No filename or publisher is
 * required to discover a candidate. Distinct interior windows prevent one
 * noisy frame or a missing leading intro from becoming an identity. */
internal object NexusMediaDiscoveryFingerprint {
    private fun bits(values:DoubleArray):Int?{
        if(values.size!=16||values.any{!it.isFinite()})return null
        if(values.count{it>0.0} !in 3..13)return null
        var result=0
        for(i in values.indices)if(values[i]>0)result=result or (1 shl i)
        return result
    }
    fun video(pixels:IntArray):List<Int>{
        if(pixels.size!=32*18)return emptyList()
        fun intensity(i:Int):Double {val v=pixels[i];return ((v ushr 16 and 255)*.299+(v ushr 8 and 255)*.587+(v and 255)*.114)}
        // Mean over 4x3 cells smooths compression noise; relative local
        // gradients are invariant to a uniform brightness change.
        val cells=DoubleArray(8*6){i->
            val x=i%8*4;val y=i/8*3
            var total=0.0
            for(dy in 0..2)for(dx in 0..3)total+=intensity((y+dy)*32+x+dx)
            total/12
        }
        if(cells.maxOrNull()!!-cells.minOrNull()!!<20)return emptyList()
        val out=mutableListOf<Int>()
        for(band in 0..2){
            val values=DoubleArray(16){i->
                val row=band*2+i/8;val x=i%8
                val other=(x+1)%8
                cells[row*8+x]-cells[row*8+other]
            }
            // Low-detail bands are not reliable lookup anchors.
            if(values.count{abs(it)>=3}>=10)bits(values)?.let{out.add((band shl 16) or it)}
        }
        return out
    }
    fun audio(pcm:FloatArray):List<Int>{
        if(pcm.size<1024||pcm.count{it.isFinite()}<pcm.size*0.98)return emptyList()
        val size=pcm.size/16
        fun rms(part:Int):Double{
            var sum=0.0;var count=0
            for(i in part*size until (part+1)*size){val v=pcm[i].toDouble();if(v.isFinite()){sum+=v*v;count++}}
            return if(count==0)0.0 else sqrt(sum/count)
        }
        val envelope=DoubleArray(16,::rms)
        if(envelope.average()<0.003)return emptyList()
        val out=mutableListOf<Int>()
        val advances=DoubleArray(16){i->envelope[i]-envelope[(i+1)%16]}
        if(envelope.maxOrNull()!!-envelope.minOrNull()!!>=envelope.average()*.12)
            bits(advances)?.let{out.add(it)}
        // Autocorrelation at multiple fixed lags admits spectral structure
        // rather than relying solely on one amplitude envelope. Normalize
        // by actual power to survive consistent gain change.
        for((band,lag) in listOf(2,7,17,31).withIndex()){
            val correlations=DoubleArray(16){part->
                var xy=0.0;var xx=0.0;var yy=0.0
                val start=part*size+lag
                for(i in start until (part+1)*size){
                    val x=pcm[i].toDouble();val y=pcm[i-lag].toDouble()
                    if(x.isFinite()&&y.isFinite()){xy+=x*y;xx+=x*x;yy+=y*y}
                }
                if(xx>1e-8&&yy>1e-8)xy/sqrt(xx*yy) else Double.NaN
            }
            if(correlations.any{!it.isFinite()}||correlations.maxOrNull()!!-correlations.minOrNull()!!<.05)continue
            val values=DoubleArray(16){i->correlations[i]-correlations[(i+1)%16]}
            bits(values)?.let{out.add(((band+1) shl 16) or it)}
        }
        return out
    }
}
