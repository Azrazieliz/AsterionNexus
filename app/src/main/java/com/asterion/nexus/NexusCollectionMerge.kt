package com.asterion.nexus

/** Merge only the known heads. Never reorder a source by its admission clock:
 * its own stored ordinals are authoritative even if the clock moved backwards. */
internal object NexusCollectionMerge {
    data class Slice<T>(val rows:List<T>,val core:Int,val local:Int)
    fun <T> prefix(core:List<T>,local:List<T>,moreCore:Boolean,moreLocal:Boolean,limit:Int,compare:(T,T)->Int):Slice<T>{
        require(limit>0)
        val rows=ArrayList<T>(minOf(limit.toLong(),core.size.toLong()+local.size).toInt())
        var i=0;var j=0
        while(rows.size<limit){
            val a=i<core.size;val b=j<local.size
            if(!a&&moreCore||!b&&moreLocal||!a&&!b)break
            if(a&&(!b||compare(core[i],local[j])<=0))rows.add(core[i++])else rows.add(local[j++])
        }
        return Slice(rows,i,j)
    }
}
