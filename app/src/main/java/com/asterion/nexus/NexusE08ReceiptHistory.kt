package com.asterion.nexus

/** Stable cursor over saved direct recognition receipts. The window bounds
 * decoded evidence in memory, never the number of receipts the owner can open.
 * Include the filename in the cursor; many receipts share a filesystem tick. */
internal object NexusE08ReceiptHistory {
    data class Cursor(val modified:Long,val name:String)
    data class Page<T>(val rows:List<T>,val next:Cursor?)
    private val order=compareByDescending<Cursor>{it.modified}.thenByDescending{it.name}

    fun <T:Any> page(entries:Sequence<Cursor>,after:Cursor?,window:Int,read:(Cursor)->T?):Page<T>{
        require(window>0&&window<Int.MAX_VALUE)
        // Keep only this window plus its continuation witness while scanning
        // directory metadata. Do not retain or sort an unbounded receipt list.
        val next=java.util.PriorityQueue<Cursor>(order.reversed())
        for(entry in entries){
            if(after!=null&&order.compare(entry,after)<=0)continue
            if(next.size<=window)next.add(entry)
            else if(order.compare(entry,next.element())<0){next.remove();next.add(entry)}
        }
        val selected=next.sortedWith(order)
        val visible=selected.take(window)
        // Advance over invalidated/unreadable receipts too. Their failure
        // cannot hide older valid files or cause the same window to loop.
        return Page(visible.mapNotNull(read),visible.lastOrNull().takeIf{selected.size>window})
    }
}
