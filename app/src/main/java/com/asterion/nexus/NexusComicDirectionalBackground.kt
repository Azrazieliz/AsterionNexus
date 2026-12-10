package com.asterion.nexus

import kotlin.math.*

/** A bounded directional reconstruction for locally continuous nonperiodic
 * bands, gradients and linework. Each scan line is estimated independently
 * from visible bracketing samples. No extrapolation across an unobserved
 * boundary; opposing viable models must agree on hidden pixels. */
internal object NexusComicDirectionalBackground {
    data class Estimate(val pixels:IntArray,val heldOut:Int,val heldOutMean:Double,val heldOutMaximum:Int,
        val direction:String)
    private val shifts=intArrayOf(16,8,0)
    private fun channel(pixel:Int,s:Int)=pixel ushr s and 255
    private fun difference(a:Int,b:Int)=shifts.maxOf{abs(channel(a,it)-channel(b,it))}
    fun estimate(source:IntArray,width:Int,height:Int,blocked:BooleanArray,stop:()->Boolean):Estimate?{
        if(width<12||height<12||width.toLong()*height>240_000L||
            source.size!=width*height||blocked.size!=source.size)return null
        fun checkpoint(){if(stop()||Thread.currentThread().isInterrupted)
            throw java.io.InterruptedIOException("Lettering reconstruction paused")}
        if(source.any{it ushr 24!=255})return null
        fun fit(horizontal:Boolean):Estimate?{
            val length=if(horizontal)width else height
            val lines=if(horizontal)height else width
            val result=IntArray(source.size)
            var heldOut=0;var total=0L;var maximum=0
            for(line in 0 until lines){
                checkpoint()
                fun index(t:Int)=if(horizontal)line*width+t else t*width+line
                var lo=length;var hi=-1;var firstHidden=length;var lastHidden=-1
                var train=0;var sx=0.0;var xx=0.0
                val sy=DoubleArray(3);val xy=DoubleArray(3)
                for(t in 0 until length){
                    if(t%2048==0)checkpoint()
                    val i=index(t)
                    if(blocked[i]){firstHidden=min(firstHidden,t);lastHidden=max(lastHidden,t);continue}
                    if(t%2!=0)continue
                    lo=min(lo,t);hi=max(hi,t);train++
                    val x=t.toDouble()/(length-1)
                    sx+=x;xx+=x*x
                    for(c in 0..2){val value=channel(source[i],shifts[c]).toDouble();sy[c]+=value;xy[c]+=x*value}
                }
                if(train<4||hi-lo<6||firstHidden<=lo||lastHidden>=hi)return null
                // Both training and independent validation must bracket the
                // occlusion, with at least two visible samples on each side.
                if(lastHidden>=0){
                    val counts=IntArray(4)
                    for(t in 0 until length)if(!blocked[index(t)]){
                        if(t<firstHidden)counts[t%2]++
                        if(t>lastHidden)counts[2+t%2]++
                    }
                    if(counts.any{it<2})return null
                }
                val denom=train*xx-sx*sx
                if(denom<=1e-10)return null
                val slope=DoubleArray(3){(train*xy[it]-sx*sy[it])/denom}
                val intercept=DoubleArray(3){(sy[it]-slope[it]*sx)/train}
                var lineHeldOut=0
                for(t in 0 until length){
                    if(t%2048==0)checkpoint()
                    val i=index(t);val x=t.toDouble()/(length-1)
                    var color=0xff000000.toInt()
                    for(c in 0..2){
                        val component=(intercept[c]+slope[c]*x).roundToInt()
                        if(component !in 0..255)return null
                        color=color or (component shl shifts[c])
                    }
                    result[i]=color
                    if(blocked[i])continue
                    val error=difference(source[i],color)
                    if(error>8)return null
                    if(t%2!=0){lineHeldOut++;heldOut++;total+=error;maximum=max(maximum,error)}
                }
                if(lineHeldOut<4)return null
            }
            if(heldOut<48||total.toDouble()/heldOut>2.5)return null
            return Estimate(result,heldOut,total.toDouble()/heldOut,maximum,if(horizontal)"horizontal" else "vertical")
        }
        val horizontal=fit(true);val vertical=fit(false)
        if(horizontal!=null&&vertical!=null){
            for(i in source.indices){if(i%2048==0)checkpoint()
                if(blocked[i]&&difference(horizontal.pixels[i],vertical.pixels[i])>4)return null}
            return if(horizontal.heldOutMean<=vertical.heldOutMean)horizontal else vertical
        }
        return horizontal?:vertical
    }
}
