package com.asterion.nexus

import com.openlocal.office.core.FgTeraboxDocumentsProvider
import org.json.JSONArray
import org.json.JSONObject

/** Synthetic source rows only. Exercise the exact URI carried by the card. */
object NexusSourceCloudRowsFixture {
    fun verify(){
        val scope="a".repeat(36)
        val digest="AB".repeat(16)
        fun row(id:Long,name:String)=JSONObject().put("server_filename",name)
            .put("path","/folder/$name").put("fs_id",id.toString()).put("isdir",0)
            .put("size","9007199254740993").put("server_mtime",1760000017L).put("md5",digest)
        val raw=JSONArray().put(row(9007199254740993L,"safe.png"))
            .put(row(9007199254740992L,"second.png"))
            .put(row(7,"duplicate")).put(row(8,"duplicate").put("size",-1))
            .put(row(11,"same")).put(row(11,"also same"))
            .put(row(12,"elsewhere").put("path","/other/elsewhere"))
            .put(row(13,"unknown").put("server_mtime",0))
            .put(row(14,"bad").put("md5","broken"))
            .put(row(15,"subfolder").put("isdir",1))
        val page=NexusSourceCloudRows.decode(scope,"Main","/folder",4,raw)
        check(page.rejected==7&&page.rows.map{it.title}==listOf("safe.png","second.png","subfolder"))
        check(page.rows.last().folder&&page.rows.last().uri==null)
        val item=page.rows.first()
        check(item.account==scope&&item.listingPage==4)
        val revision=checkNotNull(FgTeraboxDocumentsProvider.revisionForUri(checkNotNull(item.uri)))
        check(revision.objectId==9007199254740993L&&revision.size==9007199254740993L)
        check(revision.modified==1760000017000L&&revision.md5==digest.lowercase())
        revision.requireDetails(raw.getJSONObject(0))
        check(runCatching{revision.requireDetails(raw.getJSONObject(0).put("md5","11".repeat(16)))}.isFailure)
    }
}
