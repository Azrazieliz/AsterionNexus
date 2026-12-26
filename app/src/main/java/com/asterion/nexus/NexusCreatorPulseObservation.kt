package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.sqrt

/** Bounded-memory temporal recurrence of actual decoded original PCM.
 * This captures aggregate onset/energy repetition, not music notation,
 * source melody, a reconstructed track, or an Artist's vocal identity.
 * Independent halves never share a lag pair, and held-out statistics never
 * select the fit peak. All source frames contribute to measured coverage. */
internal class NexusCreatorPulseObservation(private val rate:Int,private val total:Long){
    init { require(rate>0&&total>0) }
    // A temporal analysis scale, not a limit on the original or output.
    private val hop=max(1,(rate.toLong()+50)/100).toInt()
    private val split=(total/2/hop)*hop
    private val horizon=minOf((rate.toLong()*4/hop),split/hop/3,(total-split)/hop/3).toInt().coerceAtLeast(0)
    private data class Lag(var pairs:Long=0,var products:Double=0.0,var left:Double=0.0,var right:Double=0.0,var active:Long=0){
        fun score():Double=if(left>0&&right>0)(products/sqrt(left*right)).coerceIn(0.0,1.0)else 0.0
        fun wire()=JSONObject().put("pairs",pairs).put("crossProduct",products)
            .put("priorPower",left).put("currentPower",right).put("activePairs",active)
    }
    private class Half(private val horizon:Int){
        val lags=Array(horizon+1){Lag()}
        private data class Event(val block:Long,val flux:Double)
        private val events=ArrayDeque<Event>()
        private val recentPower=DoubleArray(horizon+1)
        private val firstPower=DoubleArray(horizon+1)
        private var power=0.0
        var blocks=0L;private var prior:Double?=null
        var energySum=0.0;var energySquare=0.0
        var nonzeroFlux=0L
        var nonzeroProducts=0L
        fun block(meanEnergy:Double){
            val level=ln1p(sqrt(meanEnergy.coerceIn(0.0,1.0))*1000)
            val flux=prior?.let{(level-it).coerceAtLeast(0.0)}?:0.0
            prior=level
            while(events.isNotEmpty()&&blocks-events.first().block>horizon)events.removeFirst()
            if(flux>0){
                nonzeroFlux++
                for(event in events){
                    val row=lags[(blocks-event.block).toInt()]
                    row.products+=event.flux*flux;row.active++;nonzeroProducts++
                }
                if(horizon>0)events.addLast(Event(blocks,flux))
            }
            energySum+=meanEnergy;energySquare+=meanEnergy*meanEnergy
            val squared=flux*flux;power+=squared
            recentPower[(blocks%recentPower.size).toInt()]=squared
            if(blocks<horizon)firstPower[blocks.toInt()+1]=power
            blocks++
        }
        // Zero products are exactly zero without dispatch. Each lag's two
        // normalization powers are the full sum minus the excluded prefix
        // or suffix; pair counts follow the actual complete block extent.
        fun finish(){
            var suffix=0.0
            for(lag in 1..minOf(horizon.toLong(),blocks).toInt()){
                suffix+=recentPower[((blocks-lag)%recentPower.size).toInt()]
                val row=lags[lag];row.pairs=blocks-lag
                row.left=(power-suffix).coerceAtLeast(0.0)
                row.right=(power-firstPower[lag]).coerceAtLeast(0.0)
            }
        }
        fun wire()=JSONObject().put("completeBlocks",blocks).put("positiveFluxBlocks",nonzeroFlux)
            .put("energySum",energySum).put("energySquareSum",energySquare).put("nonzeroProducts",nonzeroProducts)
    }
    private val fit=Half(horizon);private val held=Half(horizon)
    private var frame=0L;private var energy=0.0;private var count=0
    fun frameEnergy(meanSquare:Double){
        require(frame<total&&meanSquare.isFinite()&&meanSquare in 0.0..1.0)
        energy+=meanSquare;count++;frame++
        if(count==hop){
            (if(frame<=split)fit else held).block(energy/count)
            energy=0.0;count=0
        }
    }
    fun finish():JSONObject{
        require(frame==total)
        fit.finish();held.finish()
        val candidates=JSONArray()
        for(lag in 1..horizon){
            val f=fit.lags[lag]
            val score=f.score()
            val lower=if(lag>1)fit.lags[lag-1].score()else 0.0
            val upper=if(lag<horizon)fit.lags[lag+1].score()else 0.0
            // Keep every locally supported maximum on the measured grid.
            // At least three periods in the fit half is needed to interpret
            // recurrence, not a condition for retaining the original.
            if(f.active>0&&fit.blocks>=3L*lag&&score>0&&score>=lower&&score>=upper&&(score>lower||score>upper))
                candidates.put(JSONObject().put("lagBlocks",lag).put("fit",f.wire()).put("withheld",held.lags[lag].wire()))
        }
        return JSONObject().put("schema","asterion.creator-acoustic-pulse-observation/1")
            .put("sampleRate",rate).put("frames",total).put("hopFrames",hop)
            .put("fitEndFrame",split).put("partialTailFrames",count)
            .put("partialTailMeanEnergy",if(count>0)energy/count else JSONObject.NULL)
            .put("searchedLagBlocks",horizon).put("fit",fit.wire()).put("withheld",held.wire())
            .put("fitSelectedLocalPeaks",candidates)
            .put("crossSplitPairs",0).put("wholeFrameCoverage",true)
            .put("tempoEstablished",false).put("musicalIdentityEstablished",false)
    }
}
