package com.azrael.galleryflow

import java.util.concurrent.atomic.AtomicLong

/** Transient, conservative resource admission for catalogue parsing. No
 * fixed item/page count or global serialization; independent observations
 * proceed concurrently when their actual working estimates fit. */
internal object AdaptiveCatalogueResources {
    private val pending=AtomicLong()
    private fun headroom():Long=Runtime.getRuntime().let{r->
        val free=(r.maxMemory()-r.totalMemory()+r.freeMemory()).coerceAtLeast(0L)
        // Leave memory for the active handset and already resident documents.
        free-free/3
    }
    private fun estimate(bytes:Long,tags:Long):Long=try{
        Math.addExact(Math.multiplyExact(bytes,8L),Math.multiplyExact(tags,768L))
    }catch(_:ArithmeticException){Long.MAX_VALUE}
    fun check(bytes:Long,tags:Long=0){
        require(bytes>=0&&tags>=0)
        if(estimate(bytes,tags)>headroom()-pending.get())
            throw AdapterException("Publisher metadata needs more available memory; exact page remains pending")
    }
    /** UTF-16 projection cap is a live memory grant, not maximum page size.
     * Actual DOM tag density is checked independently before parse. */
    fun projectionCharacters():Long=((headroom()-pending.get()).coerceAtLeast(0L)/16L).coerceAtMost(Int.MAX_VALUE.toLong())
    fun <T> withAdmission(bytes:Long,tags:Long,block:()->T):T{
        require(bytes>=0&&tags>=0)
        val need=estimate(bytes,tags)
        while(true){
            val before=pending.get()
            if(need>headroom()-before)throw AdapterException("Publisher metadata needs more available memory; exact page remains pending")
            if(pending.compareAndSet(before,Math.addExact(before,need)))break
        }
        try{return block()}finally{pending.addAndGet(-need)}
    }
}
