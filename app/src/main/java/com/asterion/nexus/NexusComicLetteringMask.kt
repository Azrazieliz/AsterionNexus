package com.asterion.nexus

import kotlin.math.*

/** Local lettering reconstruction only. A conservative planar background
 * estimate is fitted outside the selected OCR strokes and independently
 * checked against held-out surrounding pixels. A mask is admitted only if
 * every non-background pixel inside the patch is compatible with one ink
 * polarity and lies within the OCR evidence. This does not invent hidden
 * artwork or claim arbitrary occluded content recovery. A separately
 * verified periodic print lattice can reconstruct recurring textures. */
internal object NexusComicLetteringMask {
    const val MAX_PIXELS=240_000
    data class Box(val left:Int,val top:Int,val right:Int,val bottom:Int){
        fun contains(x:Int,y:Int)=x>=left&&x<right&&y>=top&&y<bottom
    }
    data class Plan(val background:IntArray,val mask:BooleanArray,val lightInk:Boolean,
        val pixels:Int,val heldOut:Int,val heldOutMean:Double,val heldOutMaximum:Int,
        val method:String="local-planar-ink-mask/1",val periodX:Int=0,val periodY:Int=0,
        val direction:String?=null)
    private fun channel(pixel:Int,shift:Int)=pixel ushr shift and 255
    private fun rgb(r:Int,g:Int,b:Int)=0xff000000.toInt() or (r shl 16) or (g shl 8) or b
    private fun maxDifference(a:Int,b:Int)=maxOf(abs(channel(a,16)-channel(b,16)),
        abs(channel(a,8)-channel(b,8)),abs(channel(a,0)-channel(b,0)))
    private fun solve(matrix:Array<DoubleArray>,rhs:DoubleArray):DoubleArray?{
        val a=Array(3){i->DoubleArray(4){j->if(j<3)matrix[i][j] else rhs[i]}}
        for(i in 0..2){
            val pivot=(i..2).maxByOrNull{abs(a[it][i])}!!
            if(abs(a[pivot][i])<1e-8)return null
            val swap=a[i];a[i]=a[pivot];a[pivot]=swap
            val d=a[i][i];for(j in i..3)a[i][j]/=d
            for(k in 0..2)if(k!=i){val f=a[k][i];for(j in i..3)a[k][j]-=f*a[i][j]}
        }
        return DoubleArray(3){a[it][3]}.takeIf{it.all(Double::isFinite)}
    }
    fun plan(source:IntArray,width:Int,height:Int,boxes:List<Box>,stop:()->Boolean={false}):Plan?{
        if(width<9||height<9||width.toLong()*height>MAX_PIXELS||source.size!=width*height||
            boxes.isEmpty()||boxes.size>32||boxes.any{it.left<3||it.top<3||it.right>width-3||
                it.bottom>height-3||it.right<=it.left||it.bottom<=it.top})return null
        // At least three pixels of independent surrounding support. The
        // one-pixel antialias halo is part of the selected lettering mask,
        // never the training or held-out background sample.
        val eligible=BooleanArray(source.size)
        val blocked=BooleanArray(source.size)
        for(box in boxes){
            for(y in box.top-2 until box.bottom+2)for(x in box.left-2 until box.right+2)
                blocked[y*width+x]=true
            for(y in box.top-1 until box.bottom+1)for(x in box.left-1 until box.right+1)
                eligible[y*width+x]=true
        }
        val shifts=intArrayOf(16,8,0)
        fun checkStop(i:Int){if(i%2048==0&&(stop()||Thread.currentThread().isInterrupted))throw java.io.InterruptedIOException("Lettering reconstruction paused")}
        data class Estimate(val pixels:IntArray,val heldOut:Int,val mean:Double,val maximum:Int,
            val method:String,val periodX:Int=0,val periodY:Int=0,val direction:String?=null)
        fun planar():Estimate?{
        val matrix=Array(3){DoubleArray(3)}
        val rhs=Array(3){DoubleArray(3)}
        var fitted=0
        for(y in 0 until height)for(x in 0 until width){
            val i=y*width+x;checkStop(i)
            val color=source[i]
            if(color ushr 24!=255)return null
            if(blocked[i]||(x+y)%2!=0)continue
            val v=doubleArrayOf(1.0,2.0*x/(width-1)-1,2.0*y/(height-1)-1)
            for(j in 0..2){
                for(k in 0..2)matrix[j][k]+=v[j]*v[k]
                for(ch in 0..2)rhs[ch][j]+=v[j]*channel(color,shifts[ch])
            }
            fitted++
        }
        if(fitted<24)return null
        val coeff=Array(3){solve(matrix,rhs[it])?:return null}
        val background=IntArray(source.size)
        var heldOut=0;var totalError=0L;var maximum=0
        for(y in 0 until height)for(x in 0 until width){
            val i=y*width+x;checkStop(i)
            val nx=2.0*x/(width-1)-1;val ny=2.0*y/(height-1)-1
            val components=IntArray(3){ch->
                (coeff[ch][0]+coeff[ch][1]*nx+coeff[ch][2]*ny).roundToInt()
            }
            if(components.any{it !in 0..255})return null
            val color=rgb(components[0],components[1],components[2]);background[i]=color
            if(!blocked[i]){
                val error=maxDifference(source[i],color)
                // Both fitted and independently held-out background must
                // agree. An outline or texture crossing the OCR area fails.
                if(error>12)return null
                if((x+y)%2!=0){heldOut++;totalError+=error;maximum=max(maximum,error)}
            }
        }
        if(heldOut<24||totalError.toDouble()/heldOut>4.0)return null
        return Estimate(background,heldOut,totalError.toDouble()/heldOut,maximum,"local-planar-ink-mask/1")
        }
        val estimate=planar()?:NexusComicPeriodicBackground.estimate(source,width,height,blocked,stop)?.let{
            Estimate(it.pixels,it.heldOut,it.heldOutMean,it.heldOutMaximum,
                "local-periodic-ink-mask/1",it.periodX,it.periodY)
        }?:NexusComicDirectionalBackground.estimate(source,width,height,blocked,stop)?.let{
            Estimate(it.pixels,it.heldOut,it.heldOutMean,it.heldOutMaximum,
                "local-directional-ink-mask/1",direction=it.direction)
        }?:NexusComicDirectionalBackground.estimateOblique(source,width,height,blocked,stop)?.let{
            Estimate(it.pixels,it.heldOut,it.heldOutMean,it.heldOutMaximum,
                "local-oblique-ink-mask/1",direction=it.direction)
        }?:return null
        val background=estimate.pixels
        val area=eligible.count{it}
        if(area<12)return null
        fun mask(light:Boolean):Plan?{
            val m=BooleanArray(source.size);var count=0
            val ink=if(light)255 else 0
            for(i in source.indices){
                checkStop(i)
                val diff=maxDifference(source[i],background[i])
                if(!eligible[i]){
                    // The padding immediately outside the exact mask also
                    // has to be predictable; never erase adjoining artwork.
                    if(diff>12)return null
                    continue
                }
                if(diff<=6)continue
                var dot=0.0;var norm=0.0
                for(shift in shifts){
                    val b=channel(background[i],shift)
                    val d=(ink-b).toDouble()
                    dot+=(channel(source[i],shift)-b)*d;norm+=d*d
                }
                if(norm<3600)return null
                val alpha=dot/norm
                if(alpha<0.015||alpha>1.025)return null
                if(shifts.any{shift->
                    val b=channel(background[i],shift)
                    abs(channel(source[i],shift)-(b+alpha*(ink-b)))>7.0
                })return null
                m[i]=true;count++
            }
            if(count<max(4,area/200)||count.toLong()*100>area.toLong()*60)return null
            // Every changed connected component must remain inside one
            // padded OCR region. A stroke connecting multiple disjoint
            // regions is not explained by this lettering selection.
            val visited=BooleanArray(source.size);val queue=IntArray(count)
            for(i in m.indices)if(m[i]&&!visited[i]){
                checkStop(i)
                var read=0;var size=1
                queue[0]=i;visited[i]=true
                var l=i%width;var r=l+1;var t=i/width;var b=t+1
                while(read<size){
                    checkStop(read)
                    val at=queue[read++];val x=at%width;val y=at/width
                    l=min(l,x);r=max(r,x+1);t=min(t,y);b=max(b,y+1)
                    for(next in intArrayOf(at-1,at+1,at-width,at+width)){
                        if(next !in m.indices||abs(next%width-x)+abs(next/width-y)!=1||visited[next]||!m[next])continue
                        visited[next]=true;queue[size++]=next
                    }
                }
                if(boxes.none{l>=it.left-1&&t>=it.top-1&&r<=it.right+1&&b<=it.bottom+1})return null
                if(size>area/3)return null
            }
            return Plan(background,m,light,count,estimate.heldOut,estimate.mean,estimate.maximum,
                estimate.method,estimate.periodX,estimate.periodY,estimate.direction)
        }
        val dark=mask(false);val light=mask(true)
        return when{dark!=null&&light==null->dark;light!=null&&dark==null->light;else->null}
    }
}
