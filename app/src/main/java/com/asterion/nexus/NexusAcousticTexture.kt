package com.asterion.nexus

import kotlin.math.*

/** Streaming coarse texture of actual PCM. Only commutative whole-source
 * moments and interval-variability moments survive; never store bins per
 * window, pitches, event positions, waveform, voice embeddings or notes. */
internal class NexusAcousticTexture(private val rate:Int) {
    private val n=run { var k=128;while(k<rate*0.032&&k<4096)k*=2;k }
    private val a=DoubleArray(n);private val b=DoubleArray(n)
    private val window=DoubleArray(n){0.5-0.5*cos(2*PI*it/(n-1))}
    private val bandEdges=doubleArrayOf(125.0,500.0,2000.0,5000.0,10000.0)
    private val bands=DoubleArray(bandEdges.size+1)
    private val priorBands=DoubleArray(bands.size)
    private val frameBands=DoubleArray(bands.size)
    private var filled=0;private var frames=0L;private var windows=0L;private var active=0L
    private var energy=0.0;private var width=0.0;private var widthWeight=0.0
    private var bright=0.0;private var flat=0.0;private var flux=0.0;private var spectrumWindows=0L
    private var onsetCount=0L;private var priorOnset=0L;private var hasOnset=false
    private var gaps=0L;private var gapSum=0.0;private var gapSquares=0.0
    private var previousRms=0.0;private var previousActive=false

    /** First retained PCM channel for spectral texture; channel-mean and
     * energy jointly measure broad mix spread, including anti-phase audio. */
    fun frame(first:Double,mean:Double,power:Double) {
        require(rate>0)
        a[filled]=first.coerceIn(-1.0,1.0)
        energy+=power; width+=max(0.0,power-mean*mean);widthWeight+=power
        filled++;frames++
        if(filled==n)flush()
    }
    private fun fft(){
        var j=0
        for(i in 1 until n){
            var bit=n shr 1
            while((j and bit)!=0){j=j xor bit;bit=bit shr 1}
            j=j xor bit
            if(i<j){val t=a[i];a[i]=a[j];a[j]=t}
        }
        var span=2
        while(span<=n){
            val angle=-2*PI/span;val wr=cos(angle);val wi=sin(angle)
            var k=0
            while(k<n){
                var r=1.0;var m=0.0
                for(i in k until k+span/2){
                    val v=i+span/2;val x=a[v]*r-b[v]*m;val y=a[v]*m+b[v]*r
                    a[v]=a[i]-x;b[v]=b[i]-y;a[i]+=x;b[i]+=y
                    val next=r*wr-m*wi;m=r*wi+m*wr;r=next
                }
                k+=span
            }
            span*=2
        }
    }
    private fun flush(){
        val count=filled;if(count==0)return
        windows++
        val rms=sqrt((energy/count).coerceIn(0.0,1.0));energy=0.0
        // Ignore numerical silence and do not infer timbre from it.
        val audible=rms>=0.001
        if(audible){
            active++
            var sum=0.0;for(i in 0 until count)sum+=a[i];val mean=sum/count
            for(i in 0 until n){a[i]=if(i<count)(a[i]-mean)*window[i] else 0.0;b[i]=0.0}
            fft();frameBands.fill(0.0)
            var total=0.0;var moment=0.0;var log=0.0
            for(k in 1..n/2){
                val hz=k.toDouble()*rate/n
                val p=a[k]*a[k]+b[k]*b[k]
                val band=bandEdges.indexOfFirst{hz<it}.let{if(it<0)bandEdges.size else it}
                frameBands[band]+=p;total+=p;moment+=p*hz;log+=ln(max(1e-20,p))
            }
            if(total>1e-15){
                spectrumWindows++
                val meanPower=total/(n/2)
                bright+=(moment/total/10000.0).coerceIn(0.0,1.0)
                flat+=(exp(log/(n/2))/meanPower).coerceIn(0.0,1.0)
                var difference=0.0
                for(i in bands.indices){
                    frameBands[i]/=total;bands[i]+=frameBands[i]
                    if(previousActive)difference+=max(0.0,frameBands[i]-priorBands[i])
                    priorBands[i]=frameBands[i]
                }
                flux+=difference.coerceIn(0.0,1.0)
            }
        }
        val rise=rms-previousRms
        if(audible&&rise>=0.008&&rms>=previousRms*1.5){
            onsetCount++
            if(hasOnset){val gap=(frames-priorOnset).toDouble()/rate;gaps++;gapSum+=gap;gapSquares+=gap*gap}
            priorOnset=frames;hasOnset=true
        }
        previousActive=audible;previousRms=rms;filled=0
        a.fill(0.0);b.fill(0.0)
    }
    fun finish():List<Double>{
        flush();require(frames>0)
        val denominator=max(1L,spectrumWindows).toDouble()
        val meanGap=if(gaps>0)gapSum/gaps else 0.0
        val cv=if(meanGap>0)sqrt(max(0.0,gapSquares/gaps-meanGap*meanGap))/meanGap else 0.0
        return (bands.map{it/denominator}+listOf(bright/denominator,flat/denominator,flux/denominator,
            active.toDouble()/windows,spectrumWindows.toDouble()/windows,(onsetCount.toDouble()*rate/frames/12).coerceAtMost(1.0),
            cv/(1+cv),if(gaps>0)1.0 else 0.0,if(widthWeight>0)width/widthWeight else 0.0))
            .map{it.coerceIn(0.0,1.0)}.also{require(it.all(Double::isFinite))}
    }
}
