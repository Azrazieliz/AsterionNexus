package com.asterion.videoflow

import com.azrael.pixivdumpsync.RegistrationMedia

data class Watch(val id: Long, val address: String, val label: String, val enabled: Boolean, val lastCheck: Long, val error: String?, val cursor: String? = null, val backfillComplete:Boolean=false, val revision:String="")

/** Legacy rows are preserved for rollback, including id/last check/cursor and
 * historical video links. Filter while reading, not after truncating: a page
 * of old registrations must not mask a later video, even at limit=1. */
internal fun videoWatchPage(afterId:Long,limit:Int,eligible:(Watch)->Boolean={true},
                           read:(Long,Int)->List<Watch>):List<Watch>{
    require(afterId>=0L && limit in 1..101)
    val result=ArrayList<Watch>(limit)
    var after=afterId
    while(result.size<limit){
        val remaining=limit-result.size
        val rows=read(after,remaining)
        check(rows.size<=remaining)
        for(row in rows){
            check(row.id>after)
            after=row.id
            if(RegistrationMedia.videoWatchAddress(row.address)&&eligible(row))result.add(row)
        }
        if(rows.size<remaining)break
    }
    return result
}
