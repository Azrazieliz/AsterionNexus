package com.asterion.nexus

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/** Optional measured accompaniment space. The selected E06 performance is
 * never changed; only the E05 gain is multiplied by a smooth activity-derived
 * envelope. This is mixing from delivered samples, not a learned vocal
 * identity, pitch correction, or automatic composition claim. */
internal class NexusVoiceBalance(rate:Int){
    init{require(rate>0)}
    private val attack=1.0-exp(-1.0/(0.015*rate))
    private val release=1.0-exp(-1.0/(0.180*rate))
    private var power=0.0
    fun accompaniment(left:Double,right:Double):Double{
        require(left.isFinite()&&right.isFinite())
        val observed=(left*left+right*right)*0.5
        power+=(observed-power)*(if(observed>power)attack else release)
        val level=sqrt(max(0.0,power))
        return 1.0-0.45*level/(level+0.12)
    }
    companion object{const val POLICY="nexus.measured-voice-accompaniment-space/1"}
}
