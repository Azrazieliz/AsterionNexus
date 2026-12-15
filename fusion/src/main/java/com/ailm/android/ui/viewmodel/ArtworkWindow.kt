package com.ailm.android.ui.viewmodel

/**
 * Keep the touched page and two neighbours, not every result ever visited.
 * Pages remain in catalogue order in either direction. Stable image keys let
 * a staggered grid preserve the visible original as a far page falls away.
 */
data class ArtworkWindow internal constructor(
    val stamp:String,
    val total:Int,
    val first:Int,
    val last:Int,
    val pageSize:Int,
){
    val offset:Long get()=(first-1L)*pageSize
    val extent:Long get()=minOf(total.toLong(),last.toLong()*pageSize)
    val hasEarlier:Boolean get()=first>1
    val hasLater:Boolean get()=extent<total

    fun edge(firstVisible:Int,lastVisible:Int):Int?{
        val size=extent-offset
        if(firstVisible<0||lastVisible<firstVisible||lastVisible>=size)return null
        return when{
            hasEarlier&&firstVisible<12->first-1
            hasLater&&lastVisible>=size-12->last+1
            else->null
        }
    }

    internal fun adjacent(page:Int):Boolean =
        (hasEarlier&&page==first-1)||(hasLater&&page==last+1)

    internal data class Slice(val bounds:ArtworkWindow,val rows:List<Map<String,Any>>)

    companion object {
        private const val CHANGED="Artwork order or access changed. Refresh this view."

        @Suppress("UNCHECKED_CAST")
        internal fun read(page:Int,pageSize:Int,result:Map<String,Any>,prior:ArtworkWindow?=null,
                          existing:List<Map<String,Any>> = emptyList()):Slice {
            require(page>0&&pageSize in 1..200)
            val next=result["items"] as? List<Map<String,Any>>?:error(CHANGED)
            val total=(result["count"] as? Number)?.toInt()?:error(CHANGED)
            val stamp=(result["view_stamp"] as? String)?.takeIf{it.isNotBlank()}?:error(CHANGED)
            val remain=total-(page-1L)*pageSize
            check(remain>=0&&(remain>0||page==1)&&next.size.toLong()==minOf(remain,pageSize.toLong())){CHANGED}
            val slice=if(prior==null){
                check(page==1){CHANGED}
                Slice(ArtworkWindow(stamp,total,1,1,pageSize),next)
            }else{
                check(prior.pageSize==pageSize&&prior.total==total&&prior.stamp==stamp&&prior.adjacent(page)&&
                    existing.size.toLong()==prior.extent-prior.offset){CHANGED}
                if(page>prior.last){
                    val first=maxOf(prior.first,page-2)
                    val kept=existing.drop((first-prior.first)*pageSize)
                    Slice(prior.copy(first=first,last=page),kept+next)
                }else{
                    val last=minOf(prior.last,page+2)
                    Slice(prior.copy(first=page,last=last),next+existing.take((last-prior.first+1)*pageSize))
                }
            }
            // Silently dropping duplicate IDs would shift subsequent page
            // offsets and could present an unrelated image under a saved key.
            val ids=HashSet<Long>()
            check(slice.rows.size.toLong()==slice.bounds.extent-slice.bounds.offset&&
                slice.rows.all{row->(row["image_id"] as? Number)?.toLong()?.let{it>0&&ids.add(it)}==true}){CHANGED}
            return slice
        }
    }
}
