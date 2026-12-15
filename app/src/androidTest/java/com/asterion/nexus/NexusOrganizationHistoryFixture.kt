package com.asterion.nexus

import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/** Exercises Android's streaming JSON reader, not an external provider. */
object NexusOrganizationHistoryFixture {
    fun verify(){
        val receipt="""{"id":"one","version":1,"scope":"owner","source":"/a","target":"/b",
            "copy":false,"created":10,"nodes":[{"id":2,"scope":"ignored","state":"COMPLETED"}],
            "state":"UNKNOWN","error":"retry"}"""
        val row=NexusCloudTreeOrganization.summary(receipt.reader(),"one",null)
        check(!row.has("nodes") && row.getString("state")=="UNKNOWN" && row.getString("scope")=="owner")
        for(raw in listOf(receipt+"{}",receipt.dropLast(1),receipt.replace("UNKNOWN","UNSUPPORTED")))
            check(runCatching{NexusCloudTreeOrganization.summary(raw.reader(),"one",null)}.isFailure)
        check(runCatching{NexusCloudTreeOrganization.summary(receipt.reader(),"one",AtomicBoolean(true))}.isFailure)
        fun page(anchor:JSONObject?=null,back:Boolean=false):NexusCloudTreeOrganization.HistoryPage {
            val window=NexusCloudTreeOrganization.HistoryWindow(anchor,back)
            for(id in 1..71){
                val entry=JSONObject().put("created",id/3).put("id",id.toString().padStart(3,'0'))
                window.offer(entry)
                window.offer(entry)
            }
            return window.page()
        }
        val first=page()
        val second=page(first.rows.last())
        val last=page(second.rows.last())
        check(first.next && !first.previous && last.previous && !last.next)
        check((first.rows+second.rows+last.rows).map{it.getString("id").toInt()}==(71 downTo 1).toList())
        check(page(last.rows.first(),true).rows.map{it.getString("id")}==second.rows.map{it.getString("id")})
    }
}
