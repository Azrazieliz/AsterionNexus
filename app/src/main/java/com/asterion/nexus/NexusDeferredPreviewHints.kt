package com.asterion.nexus

/** Opportunistic, process-local preview bookkeeping cannot occupy visible
 * decoder lanes. The indexed durable preparation frontier still covers the
 * complete Library; overflow here only postpones an optional priority hint. */
internal class NexusDeferredPreviewHints<T>(private val pendingLimit:Int=512,private val batchSize:Int=64){
    init{require(pendingLimit>0&&batchSize>0)}
    enum class Admission { SCHEDULE, QUEUED, SKIPPED }
    private val pending=LinkedHashSet<T>()
    private var draining=false
    @Synchronized fun offer(hint:T):Admission{
        if(hint in pending||pending.size>=pendingLimit)return Admission.SKIPPED
        pending.add(hint)
        if(draining)return Admission.QUEUED
        draining=true;return Admission.SCHEDULE
    }
    /** Empty and release are atomic; a later hint always schedules a new drain. */
    @Synchronized fun take():List<T>{
        if(pending.isEmpty()){draining=false;return emptyList()}
        val result=pending.take(batchSize);pending.removeAll(result.toSet());return result
    }
}
