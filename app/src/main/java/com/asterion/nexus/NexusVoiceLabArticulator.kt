package com.asterion.nexus

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.*

/** Source-free physical acoustic exercises for the raw E06 laboratory.
 * A causal changing tract receives a glottal-flow derivative and independent
 * turbulent aspiration. These are anonymous numerical acoustic mechanisms,
 * NOT transcriptions, human phonemes, identity, language or singing labels.
 * Distinct trajectories exercise generalization to unseen combinations. */
internal object NexusVoiceLabArticulator {
    internal val learningFamilies=listOf("tract-transition-v1","voiced-release-v1")
    internal val testingFamilies=listOf("register-crossing-v1","constriction-release-v1")
    private data class Knot(val at:Double,val hz:Double,val open:Double,val voice:Double,
                            val effort:Double,val first:Double,val second:Double,val third:Double)

    // The curves are independent physical trajectories, not score or speech.
    // Fit: simultaneous vowel-like resonance motion and interrupted excitation.
    // Holdout: different directions, timing, excitation/tract combinations.
    private fun trajectory(family:String):List<Knot> = when(family){
        "tract-transition-v1"->listOf(
            Knot(0.0,155.0,.62,1.0,.5,380.0,2250.0,3000.0),
            Knot(.28,170.0,.46,1.0,.82,820.0,1100.0,2550.0),
            Knot(.67,148.0,.69,.92,.66,530.0,1450.0,2900.0),
            Knot(1.0,135.0,.60,.78,.45,310.0,2100.0,3100.0))
        "voiced-release-v1"->listOf(
            Knot(0.0,115.0,.65,.95,.6,520.0,1300.0,2400.0),
            Knot(.31,129.0,.40,.15,.85,310.0,2600.0,3500.0),
            Knot(.54,144.0,.53,0.0,.8,350.0,2800.0,3700.0),
            Knot(.80,132.0,.55,.94,.73,690.0,1050.0,2600.0),
            Knot(1.0,103.0,.67,.9,.35,480.0,1500.0,2800.0))
        "register-crossing-v1"->listOf(
            Knot(0.0,260.0,.40,1.0,.7,630.0,1700.0,2800.0),
            Knot(.19,300.0,.35,.92,.8,490.0,2400.0,3200.0),
            Knot(.49,135.0,.72,.68,.46,760.0,1250.0,2450.0),
            Knot(.81,230.0,.44,.90,.7,330.0,2200.0,3300.0),
            Knot(1.0,205.0,.64,.82,.40,380.0,1950.0,3000.0))
        "constriction-release-v1"->listOf(
            Knot(0.0,180.0,.56,.0,.35,320.0,2550.0,3800.0),
            Knot(.22,175.0,.59,.22,.87,400.0,2850.0,3600.0),
            Knot(.43,202.0,.43,.95,.84,740.0,1480.0,2700.0),
            Knot(.73,183.0,.70,.92,.46,365.0,700.0,2250.0),
            Knot(1.0,155.0,.63,.08,.52,300.0,2500.0,3500.0))
        else->error("Unknown independent tract exercise")
    }

    // Topology-preserving state-variable bandpass. State follows actual
    // excitation through every control transition; never regenerate a static
    // spectrum per frame or substitute disconnected sampled tiles.
    private class Resonator {
        private var i1=0.0
        private var i2=0.0
        private var g=0.0
        private var k=0.0
        fun tune(hz:Double,width:Double,rate:Int){
            g=tan(PI*hz/rate);k=width/hz
        }
        fun step(input:Double):Double{
            val a=1.0/(1.0+g*(g+k))
            val v1=a*(i1+g*(input-i2))
            val v2=i2+g*v1
            i1=2.0*v1-i1;i2=2.0*v2-i2
            // Normalize static resonance to a common peak gain as width
            // changes, without flattening dynamic transitions.
            return k*v1
        }
    }

    fun waveform(family:String,round:String,rate:Int):ByteArray{
        require(rate>=16000)
        val seed=MessageDigest.getInstance("SHA-256").digest("voice-tract-v1/$family/$round".toByteArray(Charsets.UTF_8))
            .take(8).fold(0L){n,b->(n shl 8) or (b.toLong() and 255)}
        val random=java.util.Random(seed)
        val pitchScale=.9+.2*random.nextDouble();val tractScale=.92+.16*random.nextDouble()
        val knots=trajectory(family);val control=DoubleArray(3)
        val filters=Array(3){Resonator()}
        val widths=doubleArrayOf(110.0,160.0,230.0);val gains=doubleArrayOf(.95,.70,.48)
        val frames=rate;val values=DoubleArray(frames)
        var phase=0.0;var priorFlow=0.0;var low=0.0;var peak=0.0;var segment=0
        fun blend(a:Double,b:Double,t:Double)=a+(b-a)*t
        for(i in 0 until frames){
            val time=i.toDouble()/(frames-1)
            while(segment+1<knots.lastIndex&&time>knots[segment+1].at)segment++
            val a=knots[segment];val z=knots[segment+1]
            val x=((time-a.at)/(z.at-a.at)).coerceIn(0.0,1.0)
            val s=x*x*(3-2*x)
            val hz=blend(a.hz,z.hz,s)*pitchScale;val open=blend(a.open,z.open,s)
            val voicing=blend(a.voice,z.voice,s);val effort=blend(a.effort,z.effort,s)
            // Continuous oscillator phase, asymmetric opening/closure; no
            // discrete pitch sequence, notes, melody or speaker imitation.
            phase=(phase+hz/rate)%1.0
            val flow=if(phase<open) {
                val p=phase/open
                if(p<.62) .5*(1-cos(PI*p/.62)) else .5*(1+cos(PI*(p-.62)/.38))
            } else 0.0
            val glottal=(flow-priorFlow)*rate/hz;priorFlow=flow
            val white=2*random.nextDouble()-1;low=.90*low+.10*white
            val turbulence=white-low
            // High-frequency turbulent excitation rises with loss of
            // voicing and effort. Blend at input, not successive wave clips.
            val source=(voicing*glottal*.22+(1-voicing)*turbulence*.6)*effort
            if(i%(rate/1000)==0){
                control[0]=blend(a.first,z.first,s)*tractScale;control[1]=blend(a.second,z.second,s)*tractScale
                control[2]=blend(a.third,z.third,s)*tractScale
                for(j in 0..2)filters[j].tune(control[j],widths[j]*(1+.35*(1-voicing)),rate)
            }
            var acoustic=turbulence*(1-voicing)*effort*.055
            for(j in 0..2)acoustic+=filters[j].step(source)*gains[j]
            // Own physical onset/offset exposure; no hard clipping.
            val edge=min(1.0,min(time,1-time)*25)
            val sample=acoustic*edge*edge*(3-2*edge)
            require(sample.isFinite())
            values[i]=sample;peak=max(peak,abs(sample))
        }
        require(peak>1e-6)
        val scale=min(1.0,.85/peak)
        val b=ByteBuffer.allocate(44+frames*2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36+frames*2).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(rate).putInt(rate*2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(frames*2)
        for(v in values)b.putShort((v*scale*32767).roundToInt().toShort())
        return b.array()
    }
}
