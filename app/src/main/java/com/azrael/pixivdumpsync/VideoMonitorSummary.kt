package com.azrael.pixivdumpsync

import com.asterion.videoflow.Watch

/** Counts are for the Video panel, not all donor registrations. The global
 * schedule does not confer any source grants. In particular a history-only
 * source at the end of its catalogue has no pending automatic check. */
internal data class VideoMonitorSummary(val total:Int,val eligible:Int){
    fun describe(power:Boolean,automatic:Boolean):String=when{
        total==0->"No video pages saved."
        eligible==0->"0 of $total pages enabled. Choose ⋯ on a page to turn on checks."
        !power->"$eligible of $total pages enabled · Nexus paused"
        !automatic->"$eligible of $total pages enabled · Schedule off"
        else->"$eligible of $total pages enabled for scheduled checks"
    }

    companion object{
        const val WINDOW=64
        /** Read-only rotation: unlike the worker's batch(), a visit to this
         * screen must never consume the next due website or move a cursor. */
        fun read(page:(Long)->List<Watch>,eligible:(Watch)->Boolean):VideoMonitorSummary{
            var after=0L
            var total=0
            var selected=0
            do{
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                val batch=page(after)
                check(batch.size<=WINDOW)
                for(watch in batch){
                    check(watch.id>after)
                    after=watch.id
                    total++
                    if(eligible(watch))selected++
                }
            }while(batch.size==WINDOW)
            return VideoMonitorSummary(total,selected)
        }
    }
}
