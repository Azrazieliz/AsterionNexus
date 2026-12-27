package com.asterion.nexus

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.*

/** Deterministic, non-musical acoustic exercises, not real vocal identity. */
internal object NexusVoiceLabSignals {
    const val RATE=48000
    internal val constructionFamilies=listOf("open-resonance","nasal-resonance","breath-pulse","low-resonance")+NexusVoiceLabArticulator.learningFamilies
    internal val sealedFamilies=listOf("narrow-resonance","rough-phonation","aperiodic-breath")+NexusVoiceLabArticulator.testingFamilies
    internal val correctiveFamilies=setOf("dynamic-envelope","periodic-control","spectral-transition")
    internal fun waveform(family:String,round:String):ByteArray{
        if(family in NexusVoiceLabArticulator.learningFamilies+NexusVoiceLabArticulator.testingFamilies)
            return NexusVoiceLabArticulator.waveform(family,round,RATE)
        if(family.removeSuffix("-holdout") in correctiveFamilies)return corrective(family,round)
        require(family in constructionFamilies+sealedFamilies)
        val seed=MessageDigest.getInstance("SHA-256").digest("$family/$round".toByteArray(Charsets.UTF_8)).take(6).fold(0L){n,b->(n shl 8) or (b.toLong() and 255)}
        val random=java.util.Random(seed);val frames=RATE
        val formants=when(family){
            "open-resonance"->doubleArrayOf(800.0,1200.0,2600.0)
            "nasal-resonance"->doubleArrayOf(280.0,1400.0,2400.0)
            "breath-pulse"->doubleArrayOf(510.0,1700.0,2800.0)
            "low-resonance"->doubleArrayOf(360.0,910.0,2100.0)
            "narrow-resonance"->doubleArrayOf(300.0,2260.0,3050.0)
            "rough-phonation"->doubleArrayOf(620.0,1580.0,2480.0)
            else->doubleArrayOf(430.0,1350.0,3300.0)
        }
        val hz=95.0+(seed%110);var phase=0.0;var low=0.0
        // Formant weights depend only on this frozen exercise's frequency
        // and harmonic, never its audio frame. Reuse the exact original
        // reduction instead of recomputing 5.18 million exponentials per
        // second of synthetic source audio. Preserve the PCM operations.
        val gains=DoubleArray(36){index->val h=index+1;val f=h*hz
            formants.sumOf{peak->exp(-((f-peak)/190).pow(2)/2.0)}/sqrt(h.toDouble())}
        val ratio=when(family){"aperiodic-breath"->0.0;"breath-pulse"->.35;"rough-phonation"->.72;else->.92}
        val b=ByteBuffer.allocate(44+frames*2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36+frames*2).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(RATE).putInt(RATE*2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(frames*2)
        for(i in 0 until frames){
            val t=i.toDouble()/RATE;val envelope=sin(PI*t).pow(.55)*(0.65+0.35*sin(2*PI*3.1*t).pow(2))
            phase+=2*PI*hz*(1+.035*sin(2*PI*1.7*t))/RATE
            val noise=(random.nextDouble()*2-1);low=.92*low+.08*noise
            var voice=0.0
            for(h in 1..36){voice+=sin(phase*h)*gains[h-1]*.10}
            val value=(envelope*(ratio*voice+(1-ratio)*(noise-low)*.25)).coerceIn(-.9,.9)
            b.putShort((value*32767).roundToInt().toShort())
        }
        return b.array()
    }
    /** Original numeric acoustic law, not music or a vocal identity. Holdout
     * has an independently authored envelope/frequency trajectory, never a
     * copy of a failed generated waveform. */
    private fun corrective(family:String,round:String):ByteArray{
        val kind=family.removeSuffix("-holdout");val held=family.endsWith("-holdout")
        val seed=MessageDigest.getInstance("SHA-256").digest("$family/$round".toByteArray(Charsets.UTF_8)).take(6).fold(0L){n,b->(n shl 8) or (b.toLong() and 255)}
        val random=java.util.Random(seed);val hz=120.0+seed%73;var phase=0.0
        val frames=RATE;val b=ByteBuffer.allocate(44+frames*2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36+frames*2).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(RATE).putInt(RATE*2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(frames*2)
        for(i in 0 until frames){
            val t=i.toDouble()/RATE;val edge=sin(PI*t).pow(.8)
            val drive=when(kind){
                "dynamic-envelope"->if(held)0.18+0.65*(1-t).pow(2) else 0.18+0.65*t.pow(2)
                else->0.53
            }
            val speed=when(kind){"periodic-control"->if(held)1+0.18*sin(2*PI*t).pow(3) else 1+0.24*t*(1-t)*4;else->1.0}
            phase+=2*PI*hz*speed/RATE
            val change=if(kind=="spectral-transition"){if(held)0.5+0.5*cos(PI*t) else t*t*(3-2*t)}else 0.38
            val base=sin(phase)*0.26+sin(phase*2)*0.12*(1-change)+sin(phase*5)*0.22*change+sin(phase*11)*0.08*change
            val noise=(random.nextDouble()*2-1)*0.025*(if(held)0.5+0.5*t else 1-t)
            b.putShort((edge*drive*(base+noise)*32767).roundToInt().coerceIn(-32767,32767).toShort())
        }
        return b.array()
    }

}
