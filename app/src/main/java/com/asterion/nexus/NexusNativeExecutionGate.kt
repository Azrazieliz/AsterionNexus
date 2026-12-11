package com.asterion.nexus

import java.io.IOException
import java.util.concurrent.locks.ReentrantLock

/**
 * Acquisition and Creator share one native metadata store. Contention must
 * defer an activation rather than keep its worker blocked until its deadline.
 * This gate admits no authority: the existing signed opening is still required.
 */
internal class NexusNativeExecutionGate {
    private val lock=ReentrantLock()

    fun <T> admit(block:()->T):T {
        if(lock.isHeldByCurrentThread||!lock.tryLock())throw Busy()
        try{return block()}finally{lock.unlock()}
    }

    class Busy:IOException("E_CONFLICT: native acquisition executor is busy")
}
