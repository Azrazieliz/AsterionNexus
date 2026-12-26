package com.asterion.nexus

/** Numerical disk writes and returned native control records are different
 * resources. The former comes from the already admitted scratch allowance;
 * it must not be reduced to the JVM/native resident memory ceiling. */
internal object NexusCorpusWriteBudget{
    data class Admission(val totalOutput:Long,val retainedWrites:Long,val response:Long)
    fun plan(response:Long,scratchWrites:Long,journalBytes:Long):Admission{
        require(response>0&&scratchWrites>0&&journalBytes>0)
        val writes=minOf(scratchWrites,journalBytes)
        return Admission(Math.addExact(response,writes),writes,response)
    }
}
