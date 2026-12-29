package com.asterion.nexus

import kotlin.math.exp

/** Measured pre-feedback competence, never a new preference label.
 * Each independent cohort supplies one paired error observation. The
 * one-sided sign bound is distribution-free for independent Bernoulli
 * signs; a low count naturally has insufficient statistical support. */
internal object NexusPreferenceCalibration {
    data class Adjustment(val factor:Double,val cohorts:Int,val recentCohorts:Int,
                          val meanError:Double,val neutralError:Double,val upperSignProbability:Double)
    class Population {
        private var count=0
        private var worse=0
        private var better=0
        private var modelTotal=0.0
        private var baselineTotal=0.0
        fun add(model:Double,neutral:Double){
            require(model.isFinite()&&neutral.isFinite()&&model in 0.0..200.0&&neutral in 0.0..200.0)
            count++;modelTotal+=model;baselineTotal+=neutral
            when {model>neutral+1e-8->worse++;neutral>model+1e-8->better++}
        }
        internal fun evidence():Adjustment?{
            val signs=worse+better
            if(signs==0||worse<=better||modelTotal<=baselineTotal||modelTotal<=0)return null
            val excess=worse.toDouble()/signs-0.5
            val probability=exp(-2.0*signs*excess*excess)
            // Conservative 1% one-sided bound, no minimum sample-count
            // shortcut. A few anecdotal failures cannot change confidence.
            if(probability>0.01)return null
            return Adjustment((baselineTotal/modelTotal).coerceIn(0.0,1.0),count,count,modelTotal/count,baselineTotal/count,probability)
        }
    }
    fun attenuation(all:Population,recent:Population):Adjustment?{
        val full=all.evidence()?:return null
        val latest=recent.evidence()?:return null
        // Both long-term and recent independent evidence must support
        // attenuation. New demonstrated competence can remove a historical
        // penalty; use the less severe observed error-ratio factor.
        return full.copy(factor=maxOf(full.factor,latest.factor),recentCohorts=latest.cohorts,
            upperSignProbability=maxOf(full.upperSignProbability,latest.upperSignProbability))
    }
}
