package com.asterion.nexus

/** A continuation advances past every examined row, not just admitted rows.
 * Bound each query and each consultation's work; a scan that runs out of work
 * returns the last examined key so later requests can reach deeper evidence. */
internal object NexusUnknownSubjectPagination {
    data class GroupKey(val count:Long,val id:String)
    data class Row<K,T>(val key:K,val value:T)
    data class Page<K,T>(val values:List<T>,val after:K?,val inspected:Int,val exhausted:Boolean)

    const val BATCH=32
    const val WORK_BUDGET=256

    fun <K,R,T> scan(after:K?,limit:Int,budget:Int,batch:Int=BATCH,
                     load:(K?,Int)->List<Row<K,R>>,admit:(R)->T?):Page<K,T>{
        require(limit>0&&budget>=0&&batch>0)
        var key=after
        var inspected=0
        val accepted=mutableListOf<T>()
        while(inspected<budget&&accepted.size<limit){
            val step=minOf(batch,budget-inspected)
            val rows=load(key,step)
            require(rows.size<=step)
            for(row in rows){
                key=row.key
                inspected++
                admit(row.value)?.let(accepted::add)
                if(accepted.size==limit)return Page(accepted,key,inspected,false)
            }
            if(rows.size<step)return Page(accepted,key,inspected,true)
        }
        return Page(accepted,key,inspected,false)
    }
}
