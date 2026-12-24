package com.asterion.nexus

import org.json.JSONObject
import kotlin.math.sqrt

/** Actual pre-compositing disagreement across independently generated,
 * overlapping windows. A seamless average can hide two incompatible
 * structures, so the existing compositor's weighted running sums observe
 * every overlap before changing them. No raster-sized extra buffer or
 * aesthetic score is invented. */
internal class NexusArtworkOverlapEvidence {
    private var windows=0L
    private var compared=0L
    private var visible=0L
    private var alphaSquares=0.0
    private var alphaWeight=0.0
    private var rgbSquares=0.0
    private var rgbWeight=0.0
    fun window(){windows++}
    fun observe(weight:Float,priorMass:Float,alpha:Int,priorAlpha:Float,priorR:Float,priorG:Float,priorB:Float,
                r:Float,g:Float,b:Float){
        if(priorMass<=0||weight<=0)return
        compared++
        val w=weight.toDouble();val m=priorMass.toDouble();val a=alpha/255.0
        val beforeAlpha=priorAlpha/m/255.0
        val pair=w*m/(w+m)
        alphaSquares+=pair*(a-beforeAlpha)*(a-beforeAlpha)
        alphaWeight+=pair
        val oldCoverage=priorAlpha/255.0
        val newCoverage=w*a
        if(oldCoverage<=0.0||newCoverage<=0.0)return
        visible++
        // Weighted incremental variance in linear light. Fully transparent
        // samples cannot contribute arbitrary hidden RGB to the disagreement.
        val colourPair=oldCoverage*newCoverage/(oldCoverage+newCoverage)
        val dr=r-priorR/oldCoverage;val dg=g-priorG/oldCoverage;val db=b-priorB/oldCoverage
        rgbSquares+=colourPair*(dr*dr+dg*dg+db*db)
        rgbWeight+=3*colourPair
    }
    fun receipt()=JSONObject().put("schema","nexus.artwork-window-overlap/1").put("nativeWindows",windows)
        .put("overlapContributions",compared).put("visibleOverlapContributions",visible)
        .put("alphaDisagreementRms",if(alphaWeight>0)sqrt((alphaSquares/alphaWeight).coerceIn(0.0,1.0))else JSONObject.NULL)
        .put("linearRgbDisagreementRms",if(rgbWeight>0)sqrt((rgbSquares/rgbWeight).coerceIn(0.0,1.0))else JSONObject.NULL)
        .put("artisticAcceptance","unreviewed")

    companion object{
        /** Both candidates must have actual matched support counts. A missing
         * observation or unequal coverage is unknown, not zero disagreement. */
        fun lessDisagreement(before:JSONObject?,after:JSONObject?):Boolean?{
            if(before==null||after==null)return null
            if(before.optString("schema")!="nexus.artwork-window-overlap/1"||after.optString("schema")!="nexus.artwork-window-overlap/1"||
                before.optLong("nativeWindows")!=after.optLong("nativeWindows")||
                before.optLong("overlapContributions")!=after.optLong("overlapContributions")||
                before.optLong("overlapContributions")<=0)return null
            val threshold=1.0/255
            fun difference(key:String):Double?{
                val a=before.optDouble(key,Double.NaN);val z=after.optDouble(key,Double.NaN)
                return if(a.isFinite()&&z.isFinite())a-z else null
            }
            val alpha=difference("alphaDisagreementRms")
            // Compare RGB only for broadly matched visible overlap support.
            // A disappearing subject cannot become better by hiding RGB.
            val bn=before.optLong("visibleOverlapContributions");val zn=after.optLong("visibleOverlapContributions")
            val rgb=if(bn>0&&zn>0&&kotlin.math.abs(bn-zn).toDouble()<=maxOf(bn,zn)*0.01)
                difference("linearRgbDisagreementRms")else null
            val values=listOfNotNull(alpha,rgb)
            if(values.isEmpty())return null
            if(values.any{it < -threshold})return false
            return if(values.any{it>threshold})true else null
        }
    }
}
