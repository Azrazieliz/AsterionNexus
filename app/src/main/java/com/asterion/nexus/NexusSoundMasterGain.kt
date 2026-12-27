package com.asterion.nexus

import kotlin.math.abs

/** A single integrated master trim, never compressor/limiter. Preserve
 * every relative layer gain, exact clock and stereo relationship. */
internal object NexusSoundMasterGain {
    const val POLICY="nexus.generated-sound-peak-master/1"
    class Survey {
        var peak=0.0;private set
        fun sample(level:Double){
            require(level.isFinite()){"Invalid generated master sample."}
            peak=maxOf(peak,abs(level))
        }
    }
    // The sum of declared nonnegative stem gains bounds a simple linear
    // mixture of signed-unit inputs. Spectral balance must be surveyed since
    // phase-selective filtering can uncover cancelling peaks.
    fun surveyRequired(levels:List<Double>,voiceBalance:Boolean):Boolean{
        require(levels.all{it.isFinite()&&it>=0.0})
        return voiceBalance||levels.sum()>1.0
    }
    fun gain(peak:Double):Double{
        require(peak.isFinite()&&peak>=0.0)
        return if(peak<=1.0)1.0 else Math.nextDown(1.0)/peak
    }
}
