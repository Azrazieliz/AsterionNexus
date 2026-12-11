package com.azrael.pixivdumpsync

/** Android-independent projection of the durable transfer ledger.
 * Every state receives its own bounded recent list; a large archive of
 * completed transfers cannot hide active jobs, failures or required actions.
 * Source totals are calculated separately from the durable stores.
 */
internal object NexusQueueRowLimiter {
    fun <T> preferExact(rows:List<T>,id:String?,key:(T)->String):List<T>{
        if(id==null)return rows
        val index=rows.indexOfFirst{key(it)==id}
        if(index<=0)return rows
        return buildList(rows.size){
            add(rows[index]);addAll(rows.subList(0,index));addAll(rows.subList(index+1,rows.size))
        }
    }

    fun isPublication(key:String):Boolean = key.startsWith("nexus-publication:") ||
        key.startsWith("nexus-staging:") || key.startsWith("open-platform:")

    fun <T> boundedByPhase(rows:List<T>, keyOf:(T)->String, stateOf:(T)->String):List<T> {
        val (publication, acquisition)=rows.partition{isPublication(keyOf(it))}
        return bounded(acquisition,stateOf)+bounded(publication,stateOf)
    }

    /** Independent per-source samples with a global phase/state bound.
     * A large saved or failed history in one module cannot consume the
     * entire visible sample before another module receives a slot. */
    fun <T> boundedByPhaseAndSource(rows:List<T>,keyOf:(T)->String,stateOf:(T)->String,sourceOf:(T)->String):List<T>{
        val (publication,acquisition)=rows.distinctBy(keyOf).partition{isPublication(keyOf(it))}
        fun phase(items:List<T>):List<T> = priority.flatMap{state->
            val sources=items.filter{stateOf(it)==state}.groupBy(sourceOf).values.toList()
            val out=ArrayList<T>()
            var index=0
            while(out.size<100&&sources.any{index<it.size}){
                for(source in sources){
                    if(out.size>=100)break
                    source.getOrNull(index)?.let{out.add(it)}
                }
                index++
            }
            out
        }
        return phase(acquisition)+phase(publication)
    }

    private val priority = listOf("ACTIVE", "FAILED", "HELD", "QUEUED", "PAUSED", "DONE")
    fun <T> bounded(rows: List<T>, stateOf: (T) -> String): List<T> =
        priority.flatMap { state ->
            rows.asSequence().filter { stateOf(it) == state }.take(100).toList()
        }
}
