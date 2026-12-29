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

    /**
     * Native-resolution oblique linework: an integer-lattice direction follows
     * an actually visible non-periodic band or gradient. Each occupied line
     * must have independent validation on BOTH sides of its hidden span.
     * Compared with axis interpolation, this retains diagonal contours without
     * blurring neighboring colors or synthesizing a texture. A failed side,
     * ambiguous direction, clipping or insufficient observations refuses repair.
     */
    fun estimateOblique(source:IntArray,width:Int,height:Int,blocked:BooleanArray,
                        stop:()->Boolean):Estimate? {
        if(width<12||height<12||width.toLong()*height>240_000L||
            source.size!=width*height||blocked.size!=source.size)return null
        fun checkpoint(){if(stop()||Thread.currentThread().isInterrupted)
            throw java.io.InterruptedIOException("Lettering reconstruction paused")}
        if(source.any{it ushr 24!=255})return null
        // Coprime vectors partition the original lattice into distinct lines,
        // never resample surrounding artwork and require no whole-page buffers.
        val directions=listOf(1 to 1,1 to -1,2 to 1,2 to -1,1 to 2,1 to -2,
            3 to 1,3 to -1,1 to 3,1 to -3,3 to 2,3 to -2,2 to 3,2 to -3)
        data class Candidate(val estimate:Estimate,val auditCount:Int,val auditTotal:Long,val auditMaximum:Int)
        fun candidate(dx:Int,dy:Int):Candidate?{
            val result=source.copyOf()
            var heldOut=0;var total=0L;var maximum=0;var verifiedHidden=0
            var auditCount=0;var auditTotal=0L;var auditMaximum=0
            fun inside(x:Int,y:Int)=x in 0 until width&&y in 0 until height
            val line=IntArray(max(width,height))
            for(y in 0 until height)for(x in 0 until width){
                if((y*width+x)%2048==0)checkpoint()
                if(inside(x-dx,y-dy))continue
                var n=0;var px=x;var py=y
                var first=-1;var last=-1
                while(inside(px,py)){
                    val i=py*width+px
                    line[n]=i
                    if(blocked[i]){if(first<0)first=n;last=n}
                    n++;px+=dx;py+=dy
                }
                // A line without hidden pixels is not an extrapolation.
                // Keep it exact; it cannot provide misleading validation.
                if(first<0)continue
                if(first<6||n-1-last<6)return null
                var train=0;var sx=0.0;var xx=0.0
                val sy=DoubleArray(3);val xy=DoubleArray(3)
                // Independently withhold the two observations immediately
                // adjacent to each end of the hidden span. These contiguous
                // holdouts test the interpolation at its difficult boundaries,
                // rather than merely selecting every other easy visible point.
                fun hold(t:Int)=t in first-2 until first||t in last+1..last+2
                // A third observation per side is reserved for final
                // qualification; it cannot select a direction or train it.
                fun audit(t:Int)=t==first-3||t==last+3
                for(t in 0 until n){
                    val i=line[t]
                    if(blocked[i]||hold(t)||audit(t))continue
                    val u=t.toDouble()/(n-1)
                    train++;sx+=u;xx+=u*u
                    for(c in 0..2){val v=channel(source[i],shifts[c]).toDouble();sy[c]+=v;xy[c]+=u*v}
                }
                if(train<6)return null
                val denom=train*xx-sx*sx
                if(denom<=1e-10)return null
                val slope=DoubleArray(3){(train*xy[it]-sx*sy[it])/denom}
                val intercept=DoubleArray(3){(sy[it]-slope[it]*sx)/train}
                for(t in 0 until n){
                    val i=line[t];val u=t.toDouble()/(n-1)
                    var color=0xff000000.toInt()
                    for(c in 0..2){
                        val component=(intercept[c]+slope[c]*u).roundToInt()
                        if(component !in 0..255)return null
                        color=color or (component shl shifts[c])
                    }
                    if(blocked[i]){result[i]=color;verifiedHidden++;continue}
                    val error=difference(source[i],color)
                    if(audit(t)){auditCount++;auditTotal+=error;auditMaximum=max(auditMaximum,error);continue}
                    if(error>6)return null
                    // Preserve observed pixels exactly, also on fitted lines.
                    if(hold(t)){heldOut++;total+=error;maximum=max(maximum,error)}
                }
            }
            if(verifiedHidden!=blocked.count{it}||verifiedHidden==0||heldOut<48||
                total.toDouble()/heldOut>2.0)return null
            return Candidate(Estimate(result,heldOut,total.toDouble()/heldOut,maximum,"lattice($dx,$dy)"),
                auditCount,auditTotal,auditMaximum)
        }
        var best:Candidate?=null
        var firstFit:Estimate?=null
        for((dx,dy) in directions){
            checkpoint()
            val fit=candidate(dx,dy)?:continue
            val prior=best?.estimate
            if(prior!=null){
                // If available directions disagree in a hidden area, even
                // low visible error cannot justify choosing a reconstruction.
                for(i in source.indices){if(i%2048==0)checkpoint()
                    if(blocked[i]&&(difference(prior.pixels[i],fit.estimate.pixels[i])>3||
                        difference(firstFit!!.pixels[i],fit.estimate.pixels[i])>3))return null
                }
            }else firstFit=fit.estimate
            if(prior==null||fit.estimate.heldOutMean<prior.heldOutMean)best=fit
        }
        // Final reserved samples are evaluated only after selection; never
        // fall back to another direction to optimize these independent pixels.
        val selected=best?:return null
        if(selected.auditCount<24||selected.auditMaximum>6||
            selected.auditTotal.toDouble()/selected.auditCount>2.0)return null
        val e=selected.estimate
        return e.copy(heldOut=selected.auditCount,
            heldOutMean=selected.auditTotal.toDouble()/selected.auditCount,
            heldOutMaximum=selected.auditMaximum)
    }
}
