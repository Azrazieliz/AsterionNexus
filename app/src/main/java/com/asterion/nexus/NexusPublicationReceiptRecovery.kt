package com.asterion.nexus

import java.io.InterruptedIOException
import java.util.concurrent.CancellationException

/** An inaccessible prior locator is not a missing original. Try a different
 * location only through the caller's independently verified exact-object
 * rebind. A route or cancellation failure must not initiate another read. */
internal object NexusPublicationReceiptRecovery {
    fun <R,T> read(
        retained:R, guard:()->Unit, observed:(R)->T,
        relocated:()->R?, different:(R,R)->Boolean
    ):T {
        guard()
        return try{
            observed(retained).also{guard()}
        }catch(failure:Exception){
            if(failure is InterruptedIOException||failure is InterruptedException||failure is CancellationException)throw failure
            guard()
            val next=relocated()?:throw failure
            if(!different(retained,next))throw failure
            guard()
            observed(next).also{guard()}
        }
    }
}
