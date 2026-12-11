package com.asterion.nexus

/** Bounded merge of already ordered source prefixes. A source's unqueried
 * tail is never assumed to sort after another source's loaded results. */
internal object NexusSearchOrder {
    data class Value(val name:String,val size:Long,val modified:Long,val folder:Boolean,val tie:String)
    data class Stream<T>(val rows:List<T>,val more:Boolean)
    data class Prefix<T>(val rows:List<T>,val hungry:Set<Int>,val more:Boolean)

    /** Provider freshness and a successful account-bound index query are separate.
     * A failed scanner must not hide committed results or exhaust their local cursor.
     * A revoked account, failed query, or changed snapshot cannot lend any rows. */
    fun <T> cloudStream(requestedScope:String,observedScope:String?,rows:List<T>,
                        more:Boolean,loading:Boolean,changed:Boolean):Stream<T>{
        if(requestedScope.isBlank()||changed)return Stream(emptyList(),false)
        if(observedScope==null)return Stream(emptyList(),loading)
        if(observedScope!=requestedScope)return Stream(emptyList(),false)
        return Stream(rows,more||loading)
    }

    private fun folded(s:String)=buildString(s.length){s.forEach{append(if(it in 'A'..'Z')it+32 else it)}}
    private fun binary(a:String,b:String):Int{
        val x=a.toByteArray(Charsets.UTF_8);val y=b.toByteArray(Charsets.UTF_8)
        for(i in 0 until minOf(x.size,y.size)){
            val c=(x[i].toInt() and 255).compareTo(y[i].toInt() and 255);if(c!=0)return c
        }
        return x.size.compareTo(y.size)
    }
    fun compare(order:String,a:Value,b:Value):Int{
        require(order in com.openlocal.office.core.FgDirectoryOrder.ORDERS.drop(1))
        if(a.folder!=b.folder)return if(a.folder)-1 else 1
        val dates=order in setOf("Newest first","Oldest first")
        val sizes=order in setOf("Largest first","Smallest first")
        if(dates||sizes){
            fun known(v:Value)=if(dates)v.modified>0 else v.folder||v.size>=0
            val ak=known(a);val bk=known(b)
            if(ak!=bk)return if(ak)-1 else 1
            fun metric(v:Value,k:Boolean)=if(dates){if(k)v.modified else 0L}else if(!v.folder&&k)v.size else 0L
            var c=metric(a,ak).compareTo(metric(b,bk))
            if(order in setOf("Newest first","Largest first"))c=-c
            if(c!=0)return c
        }
        var c=binary(folded(a.name),folded(b.name))
        if(order=="Name Z–A")c=-c
        return if(c!=0)c else binary(a.tie,b.tie)
    }
    fun <T> prefix(order:String,streams:List<Stream<T>>,limit:Int,value:(T)->Value):Prefix<T>{
        require(limit>0)
        val missing=streams.indices.filter{streams[it].rows.isEmpty()&&streams[it].more}.toSet()
        if(missing.isNotEmpty())return Prefix(emptyList(),missing,true)
        data class Head(val stream:Int,val offset:Int)
        val queue=java.util.PriorityQueue<Head>{a,b->compare(order,value(streams[a.stream].rows[a.offset]),value(streams[b.stream].rows[b.offset]))}
        streams.forEachIndexed{index,s->if(s.rows.isNotEmpty())queue.add(Head(index,0))}
        val result=ArrayList<T>(minOf(limit.toLong(),streams.sumOf{it.rows.size.toLong()}).toInt())
        while(queue.isNotEmpty()&&result.size<limit){
            val head=queue.remove();val s=streams[head.stream]
            result.add(s.rows[head.offset])
            val next=head.offset+1
            if(next<s.rows.size){
                require(compare(order,value(s.rows[head.offset]),value(s.rows[next]))<=0){"A source's ordered catalogue changed; refresh results"}
                queue.add(Head(head.stream,next))
            }else if(s.more){
                return Prefix(result,if(result.size<limit)setOf(head.stream)else emptySet(),true)
            }
        }
        return Prefix(result,emptySet(),queue.isNotEmpty())
    }
}
