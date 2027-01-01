package com.asterion.nexus

import android.content.Context
import org.json.JSONObject

/** Called by a disposable acquisition recovery fixture only. No actual
 * torrent discovery, transfer, account mutation or media retrieval. */
internal object NexusDownloadTorrentInspectionFixture{
    fun verify(context:Context){
        val source=NexusDownloadV11Contract.Source("inspection-torrent-fixture","https://publisher.example.org/","Fixture","Torrents")
        fun member(id:String,index:Int,destination:String)=NexusDownloadV11Contract.Member(id,source.url+id,"$id.bin",
            bytes=1024,method="torrent",metadata=JSONObject().put("infoDigest","a".repeat(40)).put("index",index)
                .put("path","package/$id.bin").toString(),destinationModule=destination)
        val first=member("a",0,"Audio");val second=member("b",1,"Audio");val game=member("g",2,"Games")
        val work=NexusDownloadV11Contract.Work("inspection-torrent-mixed",source.id,"Torrents","Mixed fixture","mixed","edition",
            listOf(first,second,game),true,kind="torrent")
        NexusDownloadV11Store(context).use{db->
            db.putSource(source)
            db.putWork(work)
            db.select(work.id,listOf(first.id,second.id))
            val modified=db.overrideTorrentChoices(work,mapOf(first.id to null,second.id to "3D Assets"))
            check(!db.selectedOriginal(modified,modified.members.first{it.id==first.id}))
            val changed=modified.members.first{it.id==second.id}
            check(changed.destinationModule=="3D Assets"&&changed.relativePath=="package/b.bin")
            check(db.selectedOriginal(modified,changed))
            check(!db.selectedOriginal(modified,game))
            // A fresh default roster cannot silently restore the deselection
            // or overwrite the user's destination.
            db.putWork(work)
            val rediscovered=checkNotNull(db.work(work.id))
            check(rediscovered.members.first{it.id==second.id}.destinationModule=="3D Assets")
            check(!db.selectedOriginal(rediscovered,first))
            val restored=db.overrideTorrentChoices(rediscovered,mapOf(first.id to "Audio"))
            check(db.selectedOriginal(restored,restored.members.first{it.id==first.id}))
            check(!db.selectedOriginal(restored,game))
        }
    }
}
