package com.azrael.pixivdumpsync

import com.asterion.videoflow.Watch

/** Counts are for the Video panel, not all donor registrations. The global
 * schedule does not confer any source grants. In particular a history-only
 * source at the end of its catalogue has no pending automatic check. */
internal data class VideoMonitorSummary(val total:Int,val eligible:Int,val configured:Int=eligible){
    fun describe(power:Boolean,automatic:Boolean):String=when{
        total==0->"No video pages saved."
        configured==0->"0 of $total pages enabled. Choose ⋯ on a page to turn on checks."
        eligible==0->"$configured of $total pages enabled · no remaining checks"
        !power->"$eligible of $total pages enabled · Nexus paused"
        !automatic->"$eligible of $total pages enabled · Schedule off"
        else->"$eligible of $total pages enabled for scheduled checks"
    }

    /** Use live scheduling evidence on the ordinary Video panel. An enabled
     * switch or a pending Android job never means a provider is running. */
    fun describe(power:Boolean,automatic:Boolean,scheduled:Boolean?,running:Boolean?):String{
        val scope="$configured of $total pages configured · $eligible eligible"
        return when{
            running==true->"$scope · Page check running"
            total==0->"No video pages saved."
            configured==0->"0 of $total pages enabled. Choose ⋯ on a page to turn on checks."
            eligible==0->"$scope · no remaining automatic checks"
            !power->"$scope · Nexus paused"
            !automatic->"$scope · Schedule off"
            scheduled==null->"$scope · Schedule status unavailable"
            !scheduled->"$scope · Scheduled wake missing"
            running==null->"$scope · Scheduled · running status unavailable"
            else->"$scope · Scheduled · waiting for Android"
        }
    }

    companion object{
        const val WINDOW=64
        /** Read-only rotation: unlike the worker's batch(), a visit to this
         * screen must never consume the next due website or move a cursor. */
        fun read(page:(Long)->List<Watch>,eligible:(Watch)->Boolean):VideoMonitorSummary =
            read(page,eligible,eligible)

        fun read(page:(Long)->List<Watch>,eligible:(Watch)->Boolean,
                 configured:(Watch)->Boolean):VideoMonitorSummary{
            var after=0L
            var total=0
            var selected=0
            var enabled=0
            do{
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                val batch=page(after)
                check(batch.size<=WINDOW)
                for(watch in batch){
                    check(watch.id>after)
                    after=watch.id
                    total++
                    if(configured(watch))enabled++
                    if(eligible(watch))selected++
                }
            }while(batch.size==WINDOW)
            return VideoMonitorSummary(total,selected,enabled)
        }
    }
}
