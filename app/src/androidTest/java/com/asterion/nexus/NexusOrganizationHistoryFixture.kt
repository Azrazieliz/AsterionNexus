package com.asterion.nexus

import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/** Exercises Android's streaming JSON reader, not an external provider. */
object NexusOrganizationHistoryFixture {
    fun verify(){
        val sourceId=9007199254740993L
        for(kind in listOf("original-still","book-cover","visible","server-only")){
            fun preview(md5:String?,path:String="/episode.mp4")=
                com.openlocal.office.core.FgDerivedPreviewCache.cloudIdentity("one",path,
                    sourceId.toString(),1234L,1700000000L,kind,md5)
            val old=preview("a".repeat(32))
            check(old!=preview("b".repeat(32))&&old!=preview(null))
            check(old==preview("A".repeat(32),"/Archive/episode.mp4"))
            check(preview(null)==com.openlocal.office.core.FgDerivedPreviewCache.cloudIdentity("one",
                "/episode.mp4",sourceId.toString(),1234L,1700000000000L,kind))
            check(runCatching{preview("not-a-digest")}.isFailure)
        }
        val root=NexusAutomaticOrganization.Frame("/Books",sourceId,2,"/Books/Series",true,11)
        val nested=NexusAutomaticOrganization.Frame("/Books/Series",sourceId+1,5,epoch=17)
        val traversal=NexusAutomaticOrganization.encodeTraversal(listOf(root,nested))
        fun restore(raw:String,id:Long=sourceId)=
            NexusAutomaticOrganization.traversal(raw,"/Books",id)
        check(restore(traversal)==listOf(root,nested))
        val initial=listOf(NexusAutomaticOrganization.Frame("/Books",sourceId))
        check(restore("[{\"folder\":\"/Books\",\"page\":23}]")==initial)
        check(restore(traversal.replace((sourceId+1).toString(),sourceId.toString()))==initial)
        check(restore(traversal,sourceId+1)==listOf(NexusAutomaticOrganization.Frame("/Books",sourceId+1)))
        val escaped=NexusAutomaticOrganization.encodeTraversal(listOf(root,nested.copy(folder="/Other/Series")))
        check(restore(escaped)==initial)
        val uri="content://example/tree/f/document/book"
        for(kind in listOf("book-cover","device-rar-cover")){
            fun key(grant:String)=com.openlocal.office.core.ReaderCovers.deviceKey(kind,uri,83,12,grant)
            check(key("")==com.openlocal.office.core.FgDerivedPreviewCache.identity(kind,uri,"83","12"))
            check(key("first")!=key("second")&&key("first")!=key(""))
        }
        val unsafe="/in/A\u202e\u200b📁.jpg"
        val shown=NexusCloudTreeActions.literal(unsafe)
        check(shown=="/in/A[U+202E][U+200B]📁.jpg")
        check(NexusCloudTreeActions.literal(shown)!=shown)
        check(NexusCloudTreeActions.literal("/日本/Présentation")=="/日本/Présentation")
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

        // The single-file mover uses this same bounded window. A fresh
        // PREPARED journal means no request was written; malformed receipts
        // must never become eligible for clear/rollback.
        val id="b".repeat(36)
        val old=JSONObject().put("version",1).put("id",id).put("account","a".repeat(36))
            .put("fs_id","9007199254740993").put("source","/in/Épisode.mp4").put("target","/out/Épisode.mp4")
            .put("bytes",32).put("md5","").put("updated",11).put("state","PREPARED")
        fun read(row:JSONObject)=NexusCloudOperations.decodeReceipt(row.toString().toByteArray(),id)
        check(read(old).original.fsId==9007199254740993L&&read(old).kind=="MOVE")
        for((field,value) in listOf("state" to "MISSING","id" to "other","kind" to "DELETE",
            "fs_id" to "1.5","source" to "/out/Épisode.mp4","md5" to "bad"))
            check(runCatching{read(JSONObject(old.toString()).put(field,value))}.isFailure)
        check(runCatching{NexusCloudOperations.decodeReceipt(ByteArray(32769),id)}.isFailure)
    }
}
