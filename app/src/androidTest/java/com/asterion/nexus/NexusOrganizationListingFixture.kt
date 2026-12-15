package com.asterion.nexus

import android.content.Context
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONArray
import org.json.JSONObject

/** Synthetic provider pages only. Exercise the actual directory reducer and
 * its private spill path without a cloud session or a remote mutation. */
object NexusOrganizationListingFixture {
    fun verify(context:Context){
        check(NexusCloudTreeOrganization.parentMatches("/",0L,0L))
        check(!NexusCloudTreeOrganization.parentMatches("/",71L,71L))
        check(!NexusCloudTreeOrganization.parentMatches("/Albums",72L,71L))
        check(!NexusCloudTreeOrganization.parentMatches("/Albums",0L,null))
        check(NexusCloudTreeOrganization.parentMatches("/Albums",71L,71L))
        val width=FgTeraboxClient.pageSize()
        fun row(n:Int)=JSONObject().put("path","/incoming/file-$n")
            .put("server_filename","file-$n").put("fs_id",(9007199254740993L+n).toString()).put("isdir",0)
        fun page(number:Int)=JSONArray().apply{
            repeat(if(number>100)1 else width){put(row((number-1)*width+it))}
        }
        var seen=0
        NexusOrganizationListing.scan(context,"/incoming",{false},::page){_,item->
            check(item.id==9007199254740993L+seen)
            seen++
        }
        check(seen==width*100+1)
        for(bad in listOf(
            row(0), row(width*3).put("fs_id",row(0).getString("fs_id")),
            row(0).put("fs_id",111L), row(width*3).put("path","/other/file-x"),
            row(width*3).put("errno",3), row(width*3).put("fs_id","1.2"),
            row(width*3).put("server_filename","other"),JSONObject.NULL)){
            check(runCatching{
                NexusOrganizationListing.scan(context,"/incoming",{false},{p->
                    if(p<=3)page(p) else JSONArray().put(bad)
                }){_,_->}
            }.isFailure)
        }
        var interrupted=false
        check(runCatching{
            NexusOrganizationListing.scan(context,"/incoming",{interrupted},::page){p,_->interrupted=p==3}
        }.exceptionOrNull() is java.io.InterruptedIOException)
        val original=NexusCloudOperations.Remote("1".repeat(36),4,"/incoming/source",17,"a".repeat(32))
        check(!original.same(original.copy(md5="")))
        check(original.same(original.copy(path="/destination/original")))
    }
}
