package com.asterion.nexus

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Reconstruct a local periodic print/screentone lattice from observed pixels,
 * not from an invented image. Every phase needs independent training and
 * validation observations. A failed or ambiguous model leaves the original
 * intact; the caller separately validates OCR ink and typesetting. */
internal object NexusComicPeriodicBackground {
    data class Estimate(val pixels:IntArray,val periodX:Int,val periodY:Int,
        val heldOut:Int,val heldOutMean:Double,val heldOutMaximum:Int)
    private fun channel(p:Int,s:Int)=p ushr s and 255
    private fun difference(a:Int,b:Int)=maxOf(abs(channel(a,16)-channel(b,16)),
        abs(channel(a,8)-channel(b,8)),abs(channel(a,0)-channel(b,0)))

    fun estimate(source:IntArray,width:Int,height:Int,blocked:BooleanArray,
                 stop:()->Boolean):Estimate? {
        if(width<12||height<12||width.toLong()*height>240_000L||
            source.size!=width*height||blocked.size!=source.size)return null
        fun checkpoint(i:Int){if(i%2048==0&&(stop()||Thread.currentThread().isInterrupted))
            throw java.io.InterruptedIOException("Lettering reconstruction paused")}
        for(i in source.indices){checkpoint(i);if(source[i] ushr 24!=255)return null}
        fun periods(horizontal:Boolean):List<Int>{
            val extent=if(horizontal)width else height
            val result=ArrayList<Int>()
            for(period in 1..min(16,extent/4)){
                var count=0;var error=0L;var valid=true
                val dx=if(horizontal)period else 0
                val dy=if(horizontal)0 else period
                loop@for(y in 0 until height-dy)for(x in 0 until width-dx){
                    val i=y*width+x;checkpoint(i)
                    val j=i+dy*width+dx
                    if(blocked[i]||blocked[j])continue
                    val diff=difference(source[i],source[j])
                    if(diff>12){valid=false;break@loop}
                    count++;error+=diff
                }
                if(valid&&count>=64&&error.toDouble()/count<=3.0)result.add(period)
            }
            return result
        }
        val xs=periods(true);val ys=periods(false)
        if(xs.isEmpty()||ys.isEmpty())return null
        val pairs=xs.flatMap{x->ys.map{y->x to y}}.sortedWith(
            compareBy<Pair<Int,Int>>{it.first*it.second}.thenBy{it.first+it.second})
        val shifts=intArrayOf(16,8,0)
        fun candidate(px:Int,py:Int):Estimate?{
            if(px*py==1)return null
            val phases=px*py
            val training=IntArray(phases);val validation=IntArray(phases)
            val sums=Array(3){LongArray(phases)}
            val supports=IntArray(phases)
            val left=IntArray(phases){width};val right=IntArray(phases){-1}
            val top=IntArray(phases){height};val bottom=IntArray(phases){-1}
            fun phase(x:Int,y:Int)=(y%py)*px+x%px
            // Split entire lattice cells, not pixels, to retain separate
            // training and held-out examples even for even-period textures.
            fun train(x:Int,y:Int)=((x/px+y/py) and 1)==0
            for(y in 0 until height)for(x in 0 until width){
                val i=y*width+x;checkpoint(i)
                if(blocked[i])continue
                val p=phase(x,y)
                left[p]=min(left[p],x);right[p]=max(right[p],x)
                top[p]=min(top[p],y);bottom[p]=max(bottom[p],y)
                supports[p]=supports[p] or (1 shl ((if(y>=height/2)2 else 0)+(if(x>=width/2)1 else 0)))
                if(train(x,y)){
                    training[p]++
                    for(c in 0..2)sums[c][p]+=channel(source[i],shifts[c]).toLong()
                }else validation[p]++
            }
            for(p in 0 until phases)if(training[p]<3||validation[p]<3||
                right[p]-left[p]<2*px||bottom[p]-top[p]<2*py||
                Integer.bitCount(supports[p])<3)return null
            val pattern=IntArray(phases){p->
                var color=0xff000000.toInt()
                for(c in 0..2)color=color or (((sums[c][p]+training[p]/2)/training[p]).toInt() shl shifts[c])
                color
            }
            if(pattern.maxOf{difference(it,pattern[0])}<16)return null
            var heldOut=0;var total=0L;var worst=0
            val result=IntArray(source.size)
            for(y in 0 until height)for(x in 0 until width){
                val i=y*width+x;checkpoint(i)
                val color=pattern[phase(x,y)];result[i]=color
                if(blocked[i])continue
                val error=difference(color,source[i])
                if(error>8)return null
                if(!train(x,y)){heldOut++;total+=error;worst=max(worst,error)}
            }
            if(heldOut<24||total.toDouble()/heldOut>2.5)return null
            return Estimate(result,px,py,heldOut,total.toDouble()/heldOut,worst)
        }
        for((px,py) in pairs){candidate(px,py)?.let{return it}}
        return null
    }
}
