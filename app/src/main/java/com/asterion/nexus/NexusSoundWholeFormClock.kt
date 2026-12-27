package com.asterion.nexus

import java.math.BigInteger
import org.json.JSONObject

/** Exact host verification of native whole-form progress. No musical
 * section is asserted and the owner's output clock is never changed. */
internal object NexusSoundWholeFormClock {
    const val POLICY="asterion.sound-whole-form-clock/1"
    fun request(at:Long,total:Long):JSONObject {
        require(total>0&&at in 0 until total)
        return JSONObject().put("policy",POLICY).put("position",at).put("totalFrames",total)
    }
    internal fun phase(at:Long,total:Long):Long{
        require(total>0&&at in 0 until total)
        return if(at<=Long.MAX_VALUE/16)at*16/total else
            BigInteger.valueOf(at).shiftLeft(4).divide(BigInteger.valueOf(total)).longValueExact()
    }
    internal fun duration(total:Long,rate:Int):Int{
        require(total>0&&rate>0)
        return if(total>=rate.toLong())63-java.lang.Long.numberOfLeadingZeros(total/rate)
        else {
            val ratio=(rate.toLong()+total-1)/total
            -(64-java.lang.Long.numberOfLeadingZeros(ratio-1))
        }
    }
    fun verify(row:JSONObject?,at:Long,total:Long,rate:Int,enabled:Boolean):Boolean{
        if(!enabled){require(row==null);return false}
        val checked=checkNotNull(row)
        require(checked.getString("policy")==POLICY&&checked.getLong("position")==at&&
            checked.getLong("totalFrames")==total&&checked.getInt("sampleRate")==rate&&
            checked.getLong("phaseBin")==phase(at,total)&&checked.getInt("durationOctave")==duration(total,rate)&&
            !checked.getBoolean("usesFutureTarget")&&!checked.getBoolean("claimsObservedMusicalSection"))
        return checked.getBoolean("clockContextApplied")
    }
}
