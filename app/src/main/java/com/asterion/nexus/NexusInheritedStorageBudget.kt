package com.asterion.nexus

/** Physical headroom and already retained logical bytes are different. This
 * arithmetic does not authenticate a parent or promise a physical copy. */
internal object NexusInheritedStorageBudget{
    fun maximum(physical:Long,credit:Long,ceiling:Long):Long{
        require(physical>=0&&credit>=0&&ceiling>0)
        return if(physical>=ceiling)ceiling else physical+minOf(credit,ceiling-physical)
    }
    fun shortfall(maximum:Long,occupied:Long,free:Long,credit:Long=0):Long{
        require(maximum>0&&occupied in 0L..maximum&&free>=0L&&credit>=0L)
        val needed=(maximum-occupied-free).coerceAtLeast(0L)
        return (needed-credit).coerceAtLeast(0L)
    }
}
