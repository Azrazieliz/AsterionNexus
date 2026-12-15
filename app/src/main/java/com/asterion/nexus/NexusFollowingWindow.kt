package com.asterion.nexus

import java.util.Locale
import java.util.PriorityQueue

/** One canonical, deterministic boundary across the provider databases.
 * Filtering remains Unicode-aware in both directions; SQLite NOCASE is
 * ASCII-only. Retain at most one screen of candidates per active reader. */
internal class NexusFollowingWindow<T>(
    filter:String,
    private val anchor:Key?=null,
    private val backwards:Boolean=false,
    private val capacity:Int=24
){
    data class Key(val folded:String,val identity:String):Comparable<Key>{
        override fun compareTo(other:Key):Int{
            val byTitle=folded.compareTo(other.folded)
            return if(byTitle!=0)byTitle else identity.compareTo(other.identity)
        }
        companion object{
            fun of(title:String,id:String)=Key(title.lowercase(Locale.ROOT),id)
        }
    }
    private data class Candidate<T>(val key:Key,val data:T)
    data class Page<T>(val rows:List<T>,val total:Long,val preceding:Long){
        val previous get()=preceding>0L
        val next get()=preceding+rows.size<total
    }
    private val query=filter.trim()
    private val order=compareBy<Candidate<T>>{it.key}
    private val queue=PriorityQueue<Candidate<T>>(if(backwards)order else order.reversed())
    private var total=0L
    private var eligible=0L
    init{require(capacity>0)}
    private fun admit(row:Candidate<T>){
        queue.offer(row)
        if(queue.size>capacity)queue.poll()
    }
    fun offer(title:String,id:String,alsoMatch:String="",value:()->T){
        if(query.isNotEmpty()&&!title.contains(query,true)&&!alsoMatch.contains(query,true))return
        total++
        val key=Key.of(title,id)
        if(anchor!=null&&(if(backwards)key>=anchor else key<=anchor))return
        eligible++
        if(queue.size==capacity){
            val last=queue.element().key
            if(if(backwards)key<=last else key>=last)return
        }
        admit(Candidate(key,value()))
    }
    /** Merge only finished reads: a failed source cannot leave half of
     * its observations behind or make an empty result look authoritative. */
    fun merge(source:NexusFollowingWindow<T>){
        require(source.query==query&&source.anchor==anchor&&source.backwards==backwards&&source.capacity==capacity)
        total+=source.total
        eligible+=source.eligible
        source.queue.forEach(::admit)
    }
    fun page()=Page(queue.sortedWith(order).map{it.data},total,
        if(backwards)eligible-queue.size else total-eligible)
}
