package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Independent original-pixel observation for an exact matched enhancement
 * arm. Alpha-premultiplied integer measurements never reward arbitrary colors
 * behind transparent pixels. No semantic identity or artistic verdict. */
internal object NexusArtworkPackedHeldoutMetrics {
    const val SCHEMA="nexus.artwork-packed-heldout-multiscale/1"
    private val linear=DoubleArray(256){i->val v=i/255.0;if(v<=.04045)v/12.92 else ((v+.055)/1.055).pow(2.4)}
    private fun code(a:ByteArray,i:Int)=a[i].toInt() and 255
    private fun encoded(x:Double):Int{val v=x.coerceIn(0.0,1.0);return (255*(if(v<=.0031308)12.92*v else 1.055*v.pow(1/2.4)-.055)).roundToInt().coerceIn(0,255)}
    /** An area-reduced, bilinearly reconstructed coarse source. Fine target
     * pixels and original alpha detail are never passed to the producer. */
    fun condition(reference:ByteArray,w:Int,h:Int,scale:Int,validW:Int=w,validH:Int=h):ByteArray{
        require(w>0&&h>0&&validW in 1..w&&validH in 1..h&&scale in 2..min(w,h)&&reference.size==Math.multiplyExact(Math.multiplyExact(w,h),4))
        val cw=(validW+scale-1)/scale;val ch=(validH+scale-1)/scale
        val coarse=DoubleArray(cw*ch*4)
        for(y in 0 until validH)for(x in 0 until validW){
            val i=(y*w+x)*4;val p=((y/scale)*cw+x/scale)*4;val a=code(reference,i+3)/255.0
            coarse[p+3]+=a;for(k in 0..2)coarse[p+k]+=linear[code(reference,i+k)]*a
        }
        for(y in 0 until ch)for(x in 0 until cw){val p=(y*cw+x)*4
            val n=min(scale,validW-x*scale)*min(scale,validH-y*scale)
            for(k in 0..3)coarse[p+k]/=n.toDouble()
        }
        val out=ByteArray(reference.size)
        fun p(v:Int,n:Int)=((v+.5)/scale-.5).coerceIn(0.0,n-1.0)
        for(y in 0 until validH){val sy=p(y,ch);val y0=sy.toInt();val y1=min(ch-1,y0+1);val dy=sy-y0
            for(x in 0 until validW){val sx=p(x,cw);val x0=sx.toInt();val x1=min(cw-1,x0+1);val dx=sx-x0
                fun channel(k:Int):Double=coarse[(y0*cw+x0)*4+k]*(1-dx)*(1-dy)+coarse[(y0*cw+x1)*4+k]*dx*(1-dy)+
                    coarse[(y1*cw+x0)*4+k]*(1-dx)*dy+coarse[(y1*cw+x1)*4+k]*dx*dy
                val at=(y*w+x)*4;val a=channel(3);out[at+3]=(a*255).roundToInt().coerceIn(0,255).toByte()
                for(k in 0..2)out[at+k]=(if(a>0)encoded(channel(k)/a)else 0).toByte()
            }}
        return out
    }
    /** Preserve complete composition instead of forcing a rectangular
     * original through the fixed acquired grid. No enlargement. */
    fun fitOverview(sourceW:Int,sourceH:Int,gridW:Int,gridH:Int):Pair<Int,Int>{
        require(sourceW>0&&sourceH>0&&gridW>0&&gridH>0)
        if(sourceW<=gridW&&sourceH<=gridH)return sourceW to sourceH
        return if(sourceW.toLong()*gridH>=sourceH.toLong()*gridW){
            gridW to ((sourceH.toLong()*gridW+sourceW/2)/sourceW).coerceIn(1L,gridH.toLong()).toInt()
        }else ((sourceW.toLong()*gridH+sourceH/2)/sourceH).coerceIn(1L,gridW.toLong()).toInt() to gridH
    }
    private fun premul(a:ByteArray,at:Int,k:Int):Long=if(k==3)code(a,at+3).toLong()*255 else code(a,at+k).toLong()*code(a,at+3)
    /** Retain exact integer error sums at every dyadic scale across the
     * authenticated original support. Same aperture means equal denominators.
     * A coarse color/alpha regression cannot hide behind better fine edges. */
    fun measure(reference:ByteArray,output:ByteArray,w:Int,h:Int,validW:Int,validH:Int,cancel:()->Unit={}):JSONObject{
        require(w>0&&h>0&&validW in 1..w&&validH in 1..h&&reference.size==output.size&&reference.size==Math.multiplyExact(Math.multiplyExact(w,h),4))
        val levels=JSONArray();var scale=1
        while(true){
            cancel()
            val cw=(validW+scale-1)/scale;val ch=(validH+scale-1)/scale
            val prior=LongArray(cw*4);val next=LongArray(cw*4);val delta=LongArray(4);var rgb=0L;var alpha=0L;var gradient=0L;var edges=0L
            // Sums over each tile in encoded premultiplied units. Gradients
            // compare rounded cell means; dimensions and support are fixed.
            for(y in 0 until ch){
                cancel();next.fill(0)
                for(x in 0 until cw){val n=min(scale,validW-x*scale)*min(scale,validH-y*scale)
                    delta.fill(0)
                    for(v in y*scale until min(validH,(y+1)*scale))for(u in x*scale until min(validW,(x+1)*scale)){
                        val at=(v*w+u)*4
                        for(k in 0..3)delta[k]+=premul(output,at,k)-premul(reference,at,k)
                    }
                    for(k in 0..3){val value=delta[k];if(k==3)alpha+=abs(value)else rgb+=abs(value)
                        next[x*4+k]=value/n
                        if(k<3){
                            if(x>0)gradient+=abs(next[x*4+k]-next[(x-1)*4+k])
                            if(y>0)gradient+=abs(next[x*4+k]-prior[x*4+k])
                        }
                    }
                    if(x>0)edges++;if(y>0)edges++
                };next.copyInto(prior)
            }
            levels.put(JSONObject().put("scale",scale).put("colourError",rgb).put("alphaError",alpha).put("gradientError",gradient).put("cells",cw.toLong()*ch).put("edges",edges))
            if(cw==1&&ch==1)break
            scale=Math.multiplyExact(scale,2)
        }
        return JSONObject().put("schema",SCHEMA).put("width",w).put("height",h).put("validWidth",validW).put("validHeight",validH).put("levels",levels).put("semanticIdentityEstablished",false)
    }
    /** Strict Pareto non-regression across actual visible support and all
     * scales, and actual local improvement. Equal results retain incumbent. */
    fun compare(before:JSONObject,after:JSONObject):JSONObject{
        require(before.getString("schema")==SCHEMA&&after.getString("schema")==SCHEMA)
        for(k in listOf("width","height","validWidth","validHeight"))require(before.getInt(k)==after.getInt(k))
        val a=before.getJSONArray("levels");val z=after.getJSONArray("levels");require(a.length()==z.length()&&a.length()>0)
        val gains=JSONArray();val regressions=JSONArray();var fine=false
        for(i in 0 until a.length()){
            val old=a.getJSONObject(i);val new=z.getJSONObject(i);val scale=old.getInt("scale")
            require(scale==new.getInt("scale")&&old.getLong("cells")==new.getLong("cells")&&old.getLong("edges")==new.getLong("edges"))
            for(k in listOf("colourError","alphaError","gradientError")){
                val x=old.getLong(k);val y=new.getLong(k);require(x>=0&&y>=0)
                if(y>x)regressions.put("$scale/$k")
                if(y<x){gains.put("$scale/$k");if(i==0&&k in setOf("colourError","gradientError"))fine=true}
            }
        }
        return JSONObject().put("gains",gains).put("regressions",regressions)
            .put("localImprovement",fine).put("clearlyBetter",fine&&regressions.length()==0)
            .put("artisticAcceptance",false)
    }
    /** Held original scales form a single numerical admission. An already
     * exact baseline on one observation cannot improve further; it must
     * remain exact. Require no measured regression anywhere and at least one
     * actual local improvement, never credit equal or zero-evidence results. */
    internal class IndependentAdmission{
        private var observations=0L;private var allNonRegression=true;private var anyGain=false
        fun include(comparison:JSONObject){
            observations=Math.addExact(observations,1L)
            allNonRegression=allNonRegression&&comparison.getJSONArray("regressions").length()==0
            anyGain=anyGain||comparison.getBoolean("clearlyBetter")
        }
        fun qualified()=observations>0L&&allNonRegression&&anyGain
    }

}
