package com.asterion.nexus

import java.text.NumberFormat
import java.util.Locale

/** Formatting only: authority, rounding, band membership and evidence are
 * owned by NexusPreferenceTiers. The screen never calculates a new score. */
internal object NexusTierPresentation {
    const val PAGE_SIZE=128
    fun pageRange(page:Int):IntRange {
        require(page>=0)
        val first=Math.multiplyExact(page,PAGE_SIZE)
        val last=(first.toLong()+PAGE_SIZE-1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        return (first-1).coerceAtLeast(0)..last
    }
    fun targetIndex(count:Int,previous:Int,exact:Int?):Int=
        if(count<=0)0 else (exact?:previous).coerceIn(0,count-1)
    fun nearbyPages(index:Int,count:Int):List<Int>{
        if(count<=0)return emptyList()
        val page=targetIndex(count,index,null)/PAGE_SIZE
        val last=(count-1)/PAGE_SIZE
        return listOf(page,page+1,page-1).filter{it in 0..last}
    }
    fun columnName(category:String)=when(category){
        "tags"->"Tag"
        "characters"->"Character"
        "series"->"Series"
        "illustration-artists","music-artists"->"Artist"
        "cosplayers"->"Cosplayer"
        "models"->"Model"
        "genres"->"Genre"
        else->"Name"
    }
    fun signed(score:Int?)=when {
        score==null -> "—"
        score>0 -> "+$score"
        score<0 -> "−${-score}"
        else -> "0"
    }
    fun count(value:Long)=NumberFormat.getIntegerInstance(Locale.US).format(value)
    fun startsBand(current:String?,previous:String?,first:Boolean)=current!=null&&(first||current!=previous)
}
