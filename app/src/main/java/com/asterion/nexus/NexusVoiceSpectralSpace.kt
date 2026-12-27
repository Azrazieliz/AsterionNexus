package com.asterion.nexus

import kotlin.math.exp
import kotlin.math.abs
import kotlin.math.sqrt

/** Spatially coherent, complementary crossover mixing for newly created
 * Sound + Voice masters. Observes only the independently delivered layer
 * samples. The chosen Voice performance is unchanged; only occupied and
 * competing accompaniment bands are attenuated. No pitch transcription,
 * source-pattern reuse or independent musical-quality claim. */
internal class NexusVoiceSpectralSpace(rate:Int){
    init{require(rate>0)}
    companion object{const val POLICY="nexus.measured-voice-spectral-space/1"}
    private val attack=1.0-exp(-1.0/(0.018*rate))
    private val release=1.0-exp(-1.0/(0.160*rate))
    private val coefficients=doubleArrayOf(180.0,900.0,3000.0).map{1.0-exp(-2.0*Math.PI*it/rate)}.toDoubleArray()
    private inner class Split{
        private val first=DoubleArray(3)
        private val second=DoubleArray(3)
        val values=DoubleArray(4)
        fun observe(x:Double){
            for(k in 0..2){
                first[k]+=coefficients[k]*(x-first[k])
                second[k]+=coefficients[k]*(first[k]-second[k])
            }
            values[0]=second[0];values[1]=second[1]-second[0]
            values[2]=second[2]-second[1];values[3]=x-second[2]
        }
    }
    private val soundL=Split();private val soundR=Split()
    private val voiceL=Split();private val voiceR=Split()
    private val voicePower=DoubleArray(4);private val soundPower=DoubleArray(4)
    private val reduction=DoubleArray(4)
    var left=0.0;private set
    var right=0.0;private set
    fun mix(l:Double,r:Double,vl:Double,vr:Double){
        require(l.isFinite()&&r.isFinite()&&vl.isFinite()&&vr.isFinite())
        soundL.observe(l);soundR.observe(r);voiceL.observe(vl);voiceR.observe(vr)
        var changeL=0.0;var changeR=0.0
        for(k in 0..3){
            val v=(voiceL.values[k]*voiceL.values[k]+voiceR.values[k]*voiceR.values[k])*0.5
            val a=(soundL.values[k]*soundL.values[k]+soundR.values[k]*soundR.values[k])*0.5
            voicePower[k]+=(v-voicePower[k])*(if(v>voicePower[k])attack else release)
            soundPower[k]+=(a-soundPower[k])*(if(a>soundPower[k])attack else release)
            val vRms=sqrt(voicePower[k].coerceAtLeast(0.0));val aRms=sqrt(soundPower[k].coerceAtLeast(0.0))
            // Voice must be both audible and competing in the same band.
            // Preserve low-level gaps and unrelated instrument registers.
            val audible=vRms/(vRms+0.035)
            val competing=aRms/(aRms+vRms+0.02)
            val requested=0.65*audible*competing
            reduction[k]+=(requested-reduction[k])*(if(requested>reduction[k])attack else release)
            changeL+=soundL.values[k]*reduction[k]
            changeR+=soundR.values[k]*reduction[k]
        }
        val baseL=l+vl;val baseR=r+vr
        // A complementary filter can uncover a previously cancelling peak.
        // If the untouched mix fitted the headroom, keep that fact true
        // without limiting or altering the independently selected Voice.
        fun fraction(base:Double,change:Double):Double {
            if(abs(base)>1.0)return 1.0
            if(change>0.0)return ((base+1.0)/change).coerceIn(0.0,1.0)
            if(change<0.0)return ((1.0-base)/-change).coerceIn(0.0,1.0)
            return 1.0
        }
        val f=minOf(fraction(baseL,changeL),fraction(baseR,changeR))
        left=baseL-changeL*f;right=baseR-changeR*f
    }
}
