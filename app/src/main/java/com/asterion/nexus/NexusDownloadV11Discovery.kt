package com.asterion.nexus

import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Module-local discovery pump. A page is the scheduling unit, not an entire
 * website/history. Completed pages immediately release their slot even while
 * unrelated requests remain blocked. At most one request for a given group
 * occupies the pool, so alternate scopes on a stalled site cannot consume all
 * discovery capacity. Byte-transfer permits are deliberately independent.
 */
internal object NexusDownloadV11Discovery {
    data class Task(val key:String,val group:String,val run:()->Boolean)

    fun run(parallelism:Int=4,stop:()->Boolean,tasks:()->List<Task>,onProgress:()->Unit){
        require(parallelism>0)
        val pool=Executors.newFixedThreadPool(parallelism){r->
            Thread(r,"nexus-v11-discovery").apply{isDaemon=true}
        }
        val completed=ExecutorCompletionService<Boolean>(pool)
        val active=linkedMapOf<java.util.concurrent.Future<Boolean>,Task>()
        val parked=hashSetOf<String>()
        val turns=hashMapOf<String,Long>()
        var turn=0L
        try{
            while(!stop()){
                // Rebuild only as slots become available: this also discovers
                // newly registered websites and edited persistent objectives.
                if(active.size<parallelism){
                    val busyGroups=active.values.mapTo(hashSetOf()){it.group}
                    val busyKeys=active.values.mapTo(hashSetOf()){it.key}
                    val ready=tasks().distinctBy{it.key}
                        .filter{it.key !in parked&&it.key !in busyKeys}
                        .sortedWith(compareBy<Task>{turns[it.key]?:Long.MIN_VALUE}.thenBy{it.key})
                    for(task in ready){
                        if(active.size>=parallelism||stop())break
                        if(!busyGroups.add(task.group))continue
                        turns[task.key]=turn++
                        val future=completed.submit{
                            if(stop()||Thread.currentThread().isInterrupted)false else task.run()
                        }
                        active[future]=task
                    }
                }
                if(active.isEmpty())return
                val result=completed.poll(250L,TimeUnit.MILLISECONDS)?:continue
                val task=active.remove(result)?:continue
                val progress=runCatching{result.get()}.getOrDefault(false)
                if(progress)onProgress() else parked.add(task.key)
            }
        }finally{
            active.keys.forEach{it.cancel(true)}
            NexusDownloadV11Concurrency.stopAndSettle(pool)
        }
    }
}
