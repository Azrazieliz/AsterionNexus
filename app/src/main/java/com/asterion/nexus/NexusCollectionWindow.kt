package com.asterion.nexus

/**
 * Only the current and neighboring metadata pages stay resident. Older
 * portions retain a compact source cursor, not a row/URI/selection per item.
 * A cursor advances each source only by the rows actually consumed by the
 * merge. Callers pin both frontiers around every read, including backfill.
 */
internal class NexusCollectionWindow<K:Any,T:Any>{
    data class Page<K,T>(val start:K,val rows:List<T>,val next:K?)
    private val past=ArrayDeque<K>()
    private val active=ArrayDeque<Page<K,T>>()
    val previous:K? get()=past.lastOrNull()
    val first:K? get()=active.firstOrNull()?.start
    val next:K? get()=active.lastOrNull()?.next
    val depth:Int get()=active.size
    var offset=0L
        private set
    val rows:List<T> get()=active.flatMap{it.rows}

    /** A swipe may have reversed while the database was reading. */
    fun retains(index:Int,earlier:Boolean):Boolean{
        if(active.size<3)return true
        return if(earlier)index<active.first().rows.size+active[1].rows.size else index>=active.first().rows.size
    }
    fun clear(){past.clear();active.clear();offset=0}
    fun replace(pages:List<Page<K,T>>,preservePrefix:Boolean){
        require(pages.size in 1..3&&pages.zipWithNext().all{(a,b)->a.next==b.start})
        if(preservePrefix)check(first==pages.first().start)else clear()
        active.clear()
        active.addAll(pages)
    }
    fun append(page:Page<K,T>){
        check(next==page.start)
        if(page.rows.isEmpty()){
            check(page.next==null)
            active.addLast(active.removeLast().copy(next=null))
            return
        }
        active.addLast(page)
        if(active.size>3){
            val retired=active.removeFirst()
            past.addLast(retired.start)
            offset=Math.addExact(offset,retired.rows.size.toLong())
        }
    }
    fun prepend(page:Page<K,T>){
        check(previous==page.start)
        val exhausted=active.size==1&&active.first().rows.isEmpty()&&page.next==null
        check(exhausted||page.next==first){"Collection changed while returning to earlier items"}
        check(offset>=page.rows.size)
        offset-=page.rows.size
        past.removeLast()
        if(exhausted)active.clear()
        active.addFirst(page)
        if(active.size>3)active.removeLast()
    }
}
