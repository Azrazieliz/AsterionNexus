package com.asterion.nexus

import android.app.Instrumentation
import android.net.Uri
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Exercises the actual private queue store, not a second serialization implementation. */
internal object NexusPlaybackQueueSimulation {
    private fun savedTimeline(context:android.content.Context,first:NexusRegistry.Item,alternate:NexusRegistry.Item,second:NexusRegistry.Item){
        val registry=NexusRegistry(context)
        val store=NexusTimelineHistory.preferences(context)
        val selected=NexusTimelineHistory.Selection(true,
            listOf(alternate,second).map{NexusTimelineHistory.Original.capture(registry,it)})
        val session=NexusTimelineHistory.Session(store,selected.key)
        val stale=NexusTimelineHistory.Session(store,selected.key)
        // Remaining clips cannot supply the removed first input, its location
        // or its place in the original order.
        fun draft(title:String)=org.json.JSONObject().put("title",title).put("clips",
            org.json.JSONArray().put(org.json.JSONObject().put("sha",second.sha256).put("start","1").put("end","300")))
        check(session.replace(selected,draft("Edit 01"),true)==NexusTimelineHistory.Write.SAVED)
        val item=NexusTimelineHistory.page(store.all,"０１ edit","",false).rows.single()
        check(item.originals==2 && item.clips==1 && item.cloud==0 && item.automatic)
        check(NexusTimelineDrafts.saved(context,listOf(first.sha256,second.sha256))==listOf(true))
        check(stale.replace(selected,draft("Old editor"),true)==NexusTimelineHistory.Write.CONFLICT)
        val reopened=NexusTimelineHistory.reopen(context,item.key,item.revision)
        check(reopened.selection==selected)
        check(runCatching{selected.originals.first().copy(location=first.locationId).live(registry)}.isFailure)
        check(reopened.session.replace(selected,draft("Edit 02"),true)==NexusTimelineHistory.Write.SAVED)
        check(runCatching{NexusTimelineHistory.reopen(context,item.key,item.revision)}.isFailure)
        check(session.replace(selected,draft("Must not overwrite"),false)==NexusTimelineHistory.Write.CONFLICT)
        check(NexusTimelineHistory.page(store.all,"","",false).rows.single().title=="Edit 02")
    }
    /** Called with an isolated registry, private queue cache and preferences. */
    fun collection(context:android.content.Context,first:NexusRegistry.Item,alternate:NexusRegistry.Item,second:NexusRegistry.Item){
        val registry=NexusRegistry(context)
        savedTimeline(context,first,alternate,second)
        val scope="82c81c8b-0000-4000-8000-000000000001"
        val legacy=FgTeraboxDocumentsProvider.uriForAccount(scope,"/Books/Title.docx",4096L)
        val observed=NexusPlaybackHistory.Binding("cloud","$scope:414:4096:1700000000000")
        val pinned=NexusPlaybackHistory.boundCloudUri(legacy,observed)
        val revision=checkNotNull(FgTeraboxDocumentsProvider.revisionForUri(pinned))
        check(revision.path=="/Books/Title.docx"&&revision.objectId==414L&&revision.modified==1700000000000L)
        check(NexusPlaybackHistory.boundCloudUri(pinned,observed)==pinned)
        val checksum="c".repeat(32)
        val strict=FgTeraboxDocumentsProvider.uriForAccountSelection(scope,
            FgCloudRevision.Selection(revision.path,revision.objectId,revision.size,revision.modified,checksum))
        val boundBook=NexusPlaybackHistory.boundCloudUri(strict,observed)
        check(boundBook==strict&&FgTeraboxDocumentsProvider.revisionForUri(boundBook)?.md5==checksum)
        // Home and the Continue collections must hand file actions an
        // exact URI. Preserve both the cloud checksum and local-only mode.
        check(continuationFileActionUri(legacy,observed)==pinned)
        check(continuationFileActionUri(strict,observed)==strict)
        check(runCatching{continuationFileActionUri(pinned,
            NexusPlaybackHistory.Binding("cloud","$scope:415:4096:1700000000000"))}.isFailure)
        check(runCatching{continuationFileActionUri(legacy,
            NexusPlaybackHistory.Binding("cloud","other:414:4096:1700000000000"))}.isFailure)
        val localReceipt=NexusLibraryProvider.uriForLocalReceipt(context,alternate)
        check(continuationFileActionUri(localReceipt,NexusPlaybackHistory.Binding("local",alternate.sha256))==localReceipt)

        // An older playlist may describe the path without its original's
        // revision. File actions must address the same object as playback.
        val pathOnly=FgTeraboxDocumentsProvider.uriForAccount(scope,"/Clips/Episode.mp4",4096L)
        val video=NexusFileOpen.PlaybackItem(pathOnly,"video/mp4","Episode",pathOnly.toString())
        val admitted=NexusPlaybackHistory.boundCloudUri(pathOnly,observed)
        val info=checkNotNull(NexusPlaybackHistory.Opened(observed,0L,admitted,null).info(video))
        check(info.uri()==admitted&&info.uri()!=pathOnly&&info.mime()==video.mime()&&info.title()==video.name())
        check(FgTeraboxDocumentsProvider.revisionForUri(info.uri())?.objectId==414L)
        check(NexusPlaybackHistory.Opened(null,0L,pathOnly,null).info(video)==null)

        // The foreground editor and the background assembly must both
        // reject path-only input, before reading or staging an episode.
        val checkedClip=FgTeraboxDocumentsProvider.uriForAccountSelection(scope,
            FgCloudRevision.Selection("/Clips/Episode.mp4",414L,4096L,1700000000000L,checksum))
        check(runCatching{NexusVideoInputs.selectedCloudUri(pathOnly,pathOnly.toString())}.isFailure)
        check(NexusVideoInputs.selectedCloudUri(pathOnly,observed.identity())==admitted)
        check(NexusVideoInputs.selectedCloudUri(checkedClip,checkedClip.toString())==checkedClip)
        check(NexusVideoInputs.selectedCloudUri(checkedClip,observed.identity())==checkedClip)
        check(runCatching{NexusVideoInputs.selectedCloudUri(pathOnly,
            "other:414:4096:1700000000000")}.isFailure)
        check(runCatching{NexusVideoInputs.selectedCloudUri(checkedClip,
            "$scope:414:4096:1700000001000")}.isFailure)
        check(runCatching{NexusPlaybackHistory.boundCloudUri(pinned,NexusPlaybackHistory.Binding("cloud","$scope:415:4096:1700000000000"))}.isFailure)
        check(runCatching{NexusPlaybackHistory.boundCloudUri(legacy,NexusPlaybackHistory.Binding("cloud","other:414:4096:1700000000000"))}.isFailure)
        // Opening Assemble episodes must not collapse either alias, switch
        // source when restoring a saved selection or skip rows on Back.
        val page=registry.episodeSelectionPage("",0L,2)
        check(page.map{it.locationId}==listOf(alternate.locationId,second.locationId))
        val next=registry.episodeSelectionPage("",page.last().locationId,2)
        check(next.single().locationId==first.locationId)
        check(registry.episodeSelectionPage("",-next.first().locationId,2).reversed().map{it.locationId}==page.map{it.locationId})
        check(registry.episodeSelectionPage("alias selected",0L,2).single().locationId==alternate.locationId)
        check(registry.episodeSelectionPage("ＡＬＩＡＳ selected",0L,2).single().locationId==alternate.locationId)
        check(registry.episodeSelectionPage("%",0L,2).isEmpty())
        check(registry.episodeSelections(mapOf(first.sha256 to alternate.locationId))[first.sha256]?.locationId==alternate.locationId)
        check(registry.episodeSelections(mapOf(first.sha256 to second.locationId)).isEmpty())
        check(registry.episodeSelections(mapOf(first.sha256 to 0L)).isEmpty())
        val id="fixture-collection"
        registry.addCollectionMember(id,alternate.sha256,alternate.locationId)
        registry.addCollectionMember(id,second.sha256,second.locationId)
        fun media(item:NexusRegistry.Item):NexusFileOpen.PlaybackItem{
            val loc=NexusLibraryProvider.uriForItem(context,item)
            return NexusFileOpen.PlaybackItem(loc,item.mime,item.displayName,loc.toString())
        }
        val view=com.ailm.android.runtime.FusionCollectionOrder.View("Name A–Z","",null,null)
        val stamp=registry.collectionViewStamp()
        val selected=media(alternate)
        val token=checkNotNull(registry.collectionVideoQueue("manual",id,view,stamp,selected))
        val playlist=checkNotNull(NexusPlaybackQueueStore.readByWitness(context,token,NexusQueueParcel.witness(selected)))
        check(playlist.index()==1&&playlist.items()==listOf(media(second),selected))
        val binding=NexusPlaybackHistory.Binding("local",alternate.sha256)
        NexusPlaybackQueueStore.rememberHistory(context,token,1,selected,binding)
        check(NexusPlaybackQueueStore.resume(context,selected,binding).snapshot()==playlist)
        check(NexusPlaybackQueueStore.resume(context,media(first),binding).snapshot()==null)
        registry.removeCollectionMember(id,second.sha256)
        check(runCatching{registry.collectionVideoQueue("manual",id,view,stamp,selected)}.isFailure)
        check(registry.collectionVideoQueue("manual",id,view,registry.collectionViewStamp(),selected)==null)
    }

    fun run(instrumentation:Instrumentation,status:(String)->Unit){
        val context=instrumentation.targetContext
        val items=(0 until 121).map{index->
            NexusFileOpen.PlaybackItem(Uri.parse("content://nexus.queue.fixture/$index"),
                "video/mp4","Episode $index","fixture:$index")
        }
        val index=76
        val result=AtomicReference<String?>()
        val latch=CountDownLatch(1)
        NexusPlaybackQueueStore.persist(context,items,index){token->result.set(token);latch.countDown()}
        check(latch.await(10,TimeUnit.SECONDS)){"Queue snapshot callback timed out"}
        val token=checkNotNull(result.get()){"Queue snapshot was not persisted"}
        try{
            val restored=checkNotNull(NexusPlaybackQueueStore.read(context,token,items[index]))
            check(restored.index()==index&&restored.items()==items){"Playback queue or selection truncated"}
            check(NexusPlaybackQueueStore.read(context,token,items[index+1])==null){"Wrong selected URI accepted"}
            val wrongIdentity=NexusFileOpen.PlaybackItem(items[index].uri(),"video/mp4","Episode $index","wrong")
            check(NexusPlaybackQueueStore.read(context,token,wrongIdentity)==null){"Wrong selected identity accepted"}
            check(NexusPlaybackQueueStore.read(context,"../invalid",items[index])==null){"Invalid snapshot token accepted"}
            status("Playback queue: 121 items restored with URI and identity binding")
        }finally{
            File(context.noBackupFilesDir,"nexus-playback-queues/$token.json").delete()
        }
    }
}
