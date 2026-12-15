package com.asterion.nexus

import java.util.concurrent.CancellationException

/** Home is a projection, never a new Library index. A broken optional source
 * or category cannot turn independent, local shelves into a failed lookup. */
internal object NexusHomeShelves {
    private val categories=listOf("Images","Videos","Books")
    data class Read<T>(val shelves:Map<String,List<T>>,val failed:Boolean)
    fun <T> read(load:(String)->List<T>):Read<T>{
        var failed=false
        val shelves=categories.associateWith{category->
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            try{load(category)}
            catch(cancel:CancellationException){throw cancel}
            catch(interrupted:InterruptedException){throw interrupted}
            catch(_:Exception){failed=true;emptyList()}
        }
        return Read(shelves,failed)
    }

    /** Successful, empty bounded lookups also count as attempts. Otherwise
     * returning from each picture can trigger another dozen folder reads.
     * Each shelf keeps its own clock. A rollback must not suppress a retry. */
    fun due(now:Long,lastChecked:Long):Boolean=
        lastChecked<=0L||now<lastChecked||now-lastChecked>=10*60_000L
}
