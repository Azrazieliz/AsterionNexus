package com.azrael.pixivdumpsync

import android.content.Context
import android.graphics.Bitmap
import com.azrael.galleryflow.AdaptiveCandidate
import com.azrael.galleryflow.AdaptiveEvidence
import com.azrael.galleryflow.AdaptiveGalleryAdapter
import com.azrael.galleryflow.AdaptiveOriginal
import com.azrael.galleryflow.AdaptiveProviderEngine
import com.azrael.galleryflow.AdaptiveProviderTransport
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.AdaptiveRecipe
import com.azrael.galleryflow.AdaptiveRecipeHistory
import com.azrael.galleryflow.GalleryDb
import com.azrael.galleryflow.KyoraSelectedGalleryIdentity
import com.azrael.galleryflow.MediaKind
import com.azrael.galleryflow.MediaRef
import com.azrael.galleryflow.SourceId
import com.azrael.galleryflow.SyncControl
import com.azrael.galleryflow.SyncEngine
import com.azrael.galleryflow.SyncMode
import com.azrael.galleryflow.TransferState
import android.graphics.BitmapFactory
import android.net.Uri
import org.jsoup.Jsoup
import java.io.File

internal object NexusAdaptiveProviderSimulation {
    fun live(context: Context, status: (String) -> Unit) {
        val source = "https://commons.wikimedia.org/wiki/File:NASA-Apollo8-Dec24-Earthrise.jpg"
        val found = AdaptiveProviderActions.enroll(context,source,"ARTWORK",status)
        check(found.source==AdaptiveProviderUrl.parse(source).toString())
        check(found.area=="ARTWORK")
        val card = found.entries.single { it.url == source }
        val providerId = AdaptiveGalleryAdapter.entityId(source)
        check(SourceIndexDb(context).use { db -> db.sources().any { it.url == source && it.adapter == "adaptive" } })
        val receipt = SyncEngine(context).run(SyncMode.BACKFILL, providerId,
            targetSiteSource = SourceId.ADAPTIVE.wireName, targetGalleryUrl = card.url,
            targetGalleryTitle = card.title, progress = status)
        check(receipt.errors == 0 && receipt.incompleteGalleries == 0 && receipt.galleriesCompleted == 1) {
            "Public sample through GalleryFlow: $receipt (${SyncControl.snapshot().message})"
        }
        val galleryId = KyoraSelectedGalleryIdentity.galleryId(SourceId.ADAPTIVE, card.url)
        val files = GalleryDb(context).use { it.galleryMedia(SourceId.ADAPTIVE, galleryId) }
        check(files.isNotEmpty() && files.all { it.state == TransferState.COMPLETE && !it.sha256.isNullOrBlank() })
        val dimensions = files.map { file ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val uri = Uri.parse(requireNotNull(file.contentUri))
            checkNotNull(context.contentResolver.openInputStream(uri)).use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            bounds.outWidth to bounds.outHeight
        }
        check((2400 to 2400) in dimensions) { "Publisher image dimensions missing from the completed originals" }
        status("ADAPTIVE_PUBLIC_ORIGINAL_REOPENED_OK")
    }

    private fun durableAcquisition(context:Context){
        // Isolated fixture: no provider, account connection or upload is used.
        val registry=com.asterion.nexus.NexusRegistry(context)
        val nonce=java.util.UUID.randomUUID().toString()
        val accountA=java.util.UUID.randomUUID().toString()
        val accountB=java.util.UUID.randomUUID().toString()
        val origin="adaptive:fixture:$nonce"
        val firstRoute=registry.reserveGalleryRoute(origin,"images",accountA,"/Fixture A/Artwork")
        val laterRoute=registry.reserveGalleryRoute(origin,"images",accountB,"/Fixture B/Artwork")
        check(laterRoute.accountScope==accountA&&laterRoute.destination==firstRoute.destination)
        val payload=("fixture-"+nonce).toByteArray()
        // The hash is already in the device library. The new location still
        // requires a distinct publication obligation after a crash.
        val original=registry.ingest(payload.inputStream(),"fixture.bin","application/octet-stream",
            "local","device","local:"+nonce,payload.size.toLong(),null)
        val selected=registry.ingestForPublication(payload.inputStream(),"selected.bin","application/octet-stream",
            "downloader/images",accountA,origin,payload.size.toLong(),original.sha256)
        check(selected.sha256==original.sha256&&selected.locationId!=original.locationId)
        check(registry.pendingGalleryPublications(selected.locationId-1,10).any{it.locationId==selected.locationId})
        val uri=com.asterion.nexus.NexusLibraryProvider.uriFor(context,selected.sha256)
        NduCloudQueue(context).use{queue->
            try{
                // Crash after outbox commit but before the registry receipt.
                repeat(2){queue.enqueueScoped("images",selected.displayName,uri,accountA,firstRoute.destination)}
                val jobs=queue.nextBatchScoped(accountA,20,true)
                check(jobs.size==1&&jobs.single().destination==firstRoute.destination)
                check(queue.nextBatchScoped(accountB,20,true).isEmpty())
                queue.failed(jobs.single(),"Renew TeraBox access for this destination")
                check(queue.nextBatchScoped(accountA,20,true).isEmpty())
                check(queue.sessionRestored(accountB)==0)
                check(queue.sessionRestored(accountA)==1)
                val recovered=queue.nextBatchScoped(accountA,20,true).single()
                check(recovered.destination==firstRoute.destination&&recovered.obligationKey==jobs.single().obligationKey)
                check(queue.sessionRestored(accountA)==0)
                registry.markGalleryRouteQueued(firstRoute,selected.locationId)
                check(registry.pendingGalleryPublications(selected.locationId-1,10).none{it.locationId==selected.locationId})
                // Identical content/name on the same account may have two
                // distinct destination obligations. One completed original
                // must not be hidden by the other pending destination.
                val otherFolder="/Fixture A/Another Artwork"
                queue.enqueueScoped("images",selected.displayName,uri,accountA,otherFolder)
                val firstJob=queue.nextBatchScoped(accountA,20,true).single{it.destination==firstRoute.destination}
                val firstPath=firstRoute.destination+"/"+selected.displayName
                val movedPath="/Fixture A/Moved/"+selected.displayName
                val checksum="0123456789abcdef0123456789abcdef"
                val proof=NduRemoteReceipt(firstPath,selected.length,1234567L,checksum,System.currentTimeMillis())
                val observed=java.security.MessageDigest.getInstance("SHA-256").digest(payload)
                    .joinToString(""){"%02x".format(it.toInt() and 255)}
                check(observed==selected.sha256)
                check(queue.completed(firstJob,proof.withReadback(observed,System.currentTimeMillis())))
                check(queue.receiptForPublication(uri.toString(),accountA,"images",selected.displayName)==null)
                check(queue.receiptForPublication(uri.toString(),accountA,"images",selected.displayName,firstRoute.destination)?.path==firstPath)
                check(queue.receiptForPublication(uri.toString(),accountA,"images",selected.displayName,otherFolder)==null)
                check(queue.hasPublicationObligation(uri.toString(),accountA,"images",selected.displayName,otherFolder))
                check(!queue.hasPublicationObligation(uri.toString(),accountA,"images",selected.displayName,"/Unrelated"))
                queue.relocateVerified(accountA,proof.fsId,firstPath,movedPath,selected.length)
                check(queue.receiptForPublication(uri.toString(),accountA,"images",selected.displayName,firstRoute.destination)?.path==movedPath)
                check(queue.publicationState(uri.toString(),accountA,"images",selected.displayName,otherFolder)=="PENDING")
                val publication=com.asterion.nexus.NexusCloudPublication
                // No account or network is configured in this fixture.
                // The exact locally retained bytes and durable reservation
                // can still establish acquisition completeness.
                check(publication.galleryReceiptRecorded(context,origin,selected.sha256,selected.length)==true)
                check(publication.galleryReceiptRecorded(context,origin,selected.sha256,selected.length+1)==false)
                check(publication.galleryReceiptRecorded(context,origin,"0".repeat(64))==false)
                check(publication.galleryReceiptRecorded(context,"unrelated:"+nonce,selected.sha256)==null)
                val revision=(payload+byteArrayOf(42))
                val changed=registry.ingestForPublication(revision.inputStream(),"selected.bin","application/octet-stream",
                    "downloader/images",accountA,origin,revision.size.toLong(),null)
                check(changed.sha256!=selected.sha256)
                check(registry.pendingGalleryPublications(selected.locationId,10).any{it.locationId==changed.locationId})
                // Finish only this fixture's recovery marker; no actual transfer.
                registry.markGalleryRouteQueued(firstRoute,changed.locationId)
            }finally{
                queue.writableDatabase.delete("jobs","account_scope=?",arrayOf(accountA))
            }
        }

        val url="https://adaptive-receipt-fixture.example/$nonce.zip"
        val parent=com.azrael.galleryflow.MediaRef(SourceId.ADAPTIVE,"archive:$nonce",nonce,0,
            url,url,url,kind=MediaKind.ARCHIVE)
        val child=parent.copy(stableId="member:$nonce",index=1,kind=MediaKind.IMAGE,
            url="archive:$url#photo.png",normalizedUrl="archive:$url#photo.png")
        fun receipt(media:MediaRef,name:String,bytes:Long)=com.azrael.galleryflow.ExtractedDownload(media,
            com.azrael.galleryflow.DownloadResult(uri.toString(),name,"application/octet-stream",
                bytes,selected.sha256,null))
        GalleryDb(context).use{db->
            try{
                val bad=runCatching{db.commitVerifiedReceipts(nonce,
                    listOf(receipt(parent,"archive.zip",1),receipt(child,"photo.png",0)),parent,selected.sha256)}
                check(bad.isFailure&&db.media(parent.source,parent.stableId)==null&&db.archiveReceipt(parent,selected.sha256)==null)
                val valid=db.commitVerifiedReceipts(nonce,
                    listOf(receipt(parent,"archive.zip",1),receipt(child,"photo.png",1)),parent,selected.sha256)
                check(valid.accepted.size==2&&valid.held.isEmpty())
                check(db.archiveReceipt(parent,selected.sha256)==mapOf(child.stableId to selected.sha256))
                check(db.media(child.source,child.stableId)?.filename=="photo.png")
                db.setMediaState(child.source,child.stableId,TransferState.CANCELLED)
                val held=db.commitVerifiedReceipts(nonce,listOf(receipt(child,"photo.png",1)),parent,selected.sha256)
                check(held.held==setOf(child.stableId)&&db.media(child.source,child.stableId)?.state==TransferState.CANCELLED)
            }finally{
                db.writableDatabase.delete("archive_receipts","source=? AND media_id=?",arrayOf(parent.source.wireName,parent.stableId))
                db.writableDatabase.delete("media","source=? AND gallery_id=?",arrayOf(parent.source.wireName,nonce))
            }
        }
    }

    private fun moduleRegistration(context:Context){
        val seed="https://adaptive-module-fixture.example/"+java.util.UUID.randomUUID()+"/"
        val first=seed+"book"
        val next=seed+"?page=2"
        val foreign=seed+"foreign"
        val native=seed+"native"
        val stamp=System.currentTimeMillis()
        fun item(url:String,area:String="BOOKS",title:String="Fixture")=IndexedItem(url,title,null,seed,area,"provider_file",stamp,false)
        SourceIndexDb(context).use{db->
            try{
                db.add(native,"Existing native","ARTWORK","native")
                db.upsert(IndexedItem(foreign,"Native original",null,native,"ARTWORK","original",stamp,true))
                db.add(seed,"Old generic route","ARTWORK")
                db.upsert(IndexedItem(first,"Old row",null,seed,"ARTWORK","original",stamp,false))
                db.markQueued(first)
                db.commitAdaptivePage(seed,"Book provider","BOOKS",listOf(item(first),item(foreign)),
                    register=true,rootObserved=true,firstNext=next)
                val registered=db.sources().single{it.url==seed}
                check(registered.area=="BOOKS"&&registered.adapter=="adaptive"&&registered.cursor==next)
                check(db.admittedAdaptiveItems(seed,listOf(first,foreign)).single().let{it.url==first&&it.queued})
                check(runCatching{db.commitAdaptivePage(seed,"Book provider","ASSETS",listOf(item(seed+"model","ASSETS")))}.isFailure)
                check(db.sources().single{it.url==seed}.area=="BOOKS")
                check(db.adaptiveBrowsePage(seed,"BOOKS",0,25).single().url==first)
                check(db.adaptiveBrowsePage(seed,"ARTWORK",0,25).isEmpty())
                val nextBook=seed+"next-book"
                check(db.commitAdaptivePage(seed,"Book provider","BOOKS",listOf(item(nextBook,title="100% edition")),
                    history=SourceIndexDb.AdaptiveHistoryStep(registered.historyEpoch,next,null)))
                check(db.sources().single{it.url==seed}.let{it.area=="BOOKS"&&it.historyComplete})
                check(db.sourcesForArea("ASSETS").none{it.url==seed})
                check(db.adaptiveBrowsePage(seed,"BOOKS",0,25,"100%").single().url==nextBook)
                check(db.adaptiveBrowsePage(seed,"BOOKS",0,25,"%").single().url==nextBook)
                check(db.adaptiveBrowsePage(seed,"BOOKS",0,25,"_").isEmpty())
                check(db.adaptiveBrowsePage(seed,"BOOKS",0,25,"fIxTuRe").single().url==first)
                check(db.adaptiveBrowsePage(seed,"ARTWORK",0,25,"Fixture").isEmpty())
                check(db.adaptiveBrowsePage(seed,"BOOKS",0,25,"Native original").isEmpty())
                val work=db.pendingAdaptiveAcquisition(seed,10)
                check(work.map{it.url}==listOf(first,nextBook))
                check(db.acknowledgeAdaptiveAcquisition(seed,work.first()))
                val fresh=seed+"000-new-book"
                check(db.commitAdaptivePage(seed,"Book provider","BOOKS",listOf(item(fresh))))
                check(db.pendingAdaptiveAcquisition(seed,10).map{it.url}==listOf(nextBook,fresh))
                check(!db.acknowledgeAdaptiveAcquisition(seed,work.first()))
            }finally{
                db.writableDatabase.delete("adaptive_acquisition","source=?",arrayOf(seed))
                db.writableDatabase.delete("adaptive_history_pages","source=?",arrayOf(seed))
                db.writableDatabase.delete("entries","source IN (?,?)",arrayOf(seed,native))
                db.writableDatabase.delete("sources","url IN (?,?)",arrayOf(seed,native))
            }
        }
    }

    // Synthetic proof metadata for local transaction tests, not a live site recipe.
    private val bookRoute=AdaptiveRecipe("article a","a[download]",MediaKind.FILE,"BOOKS")

    private fun explicitRegisteredProviderRepair(context:Context){
        val seed="https://adaptive-repair-fixture.example/"+java.util.UUID.randomUUID()+"/"
        val foreign=seed+"foreign-source/"
        val first=seed+"original"
        val untouched=seed+"legacy"
        val collision=foreign+"owned"
        val now=System.currentTimeMillis()
        fun candidate(url:String)=IndexedItem(url,"Verified file",null,seed,"BOOKS","provider_file",now,false)
        SourceIndexDb(context).use{db->
            try{
                db.add(seed,"Existing provider","BOOKS","native")
                db.add(foreign,"Other provider","BOOKS","native")
                db.upsert(IndexedItem(first,"Previously indexed",null,seed,"BOOKS","original",now,false))
                db.markQueued(first)
                db.upsert(IndexedItem(untouched,"Existing history",null,seed,"BOOKS","original",now,false))
                db.upsert(IndexedItem(collision,"Foreign original",null,foreign,"BOOKS","original",now,false))
                val before=db.sources().single{it.url==seed}
                check(runCatching{db.commitAdaptivePage(seed,"Existing provider","BOOKS",
                    listOf(candidate(first)),register=true,rootObserved=true)}.isFailure)
                check(runCatching{db.commitAdaptivePage(seed,"Existing provider","BOOKS",
                    listOf(candidate(collision)),register=true,rootObserved=true,repairExpected=before,
                    verifiedRoutes=mapOf(collision to bookRoute))}.isFailure)
                // The only verified card is already owned by a different
                // source. An unsampled same-source card must not save it.
                check(runCatching{db.commitAdaptivePage(seed,"Existing provider","BOOKS",
                    listOf(candidate(first),candidate(collision)),register=true,rootObserved=true,repairExpected=before,
                    verifiedRoutes=mapOf(collision to bookRoute))}.isFailure)
                check(db.sources().single{it.url==seed}==before)
                check(db.forSource(seed,100).single{it.url==first}.let{it.kind=="original"&&it.queued})
                check(db.commitAdaptivePage(seed,"Existing provider","BOOKS",
                    listOf(candidate(first),candidate(collision)),register=true,rootObserved=true,repairExpected=before,
                    verifiedRoutes=mapOf(first to bookRoute)))
                val after=db.sources().single{it.url==seed}
                check(db.adaptiveSelectionRecipe(after,first)==bookRoute)
                check(db.adaptiveSelectionRecipe(after,collision)==null)
                check(after.adapter=="adaptive"&&after.area=="BOOKS"&&after.historyEpoch>before.historyEpoch)
                check(db.admittedAdaptiveItems(seed,listOf(first,collision)).single().let{it.url==first&&it.queued})
                check(db.forSource(seed,100).any{it.url==untouched&&it.kind=="original"})
                check(db.forSource(foreign,100).any{it.url==collision&&it.kind=="original"})
                check(!db.commitAdaptivePage(seed,"Existing provider","BOOKS",
                    listOf(candidate(first)),register=true,rootObserved=true,repairExpected=before))
                db.setAdapter(seed,"native")
                db.migrateArea(seed,"VIDEOS")
                check(db.sources().single{it.url==seed}.let{it.adapter=="adaptive"&&it.area=="BOOKS"})
            }finally{
                db.writableDatabase.delete("adaptive_acquisition","source=?",arrayOf(seed))
                db.writableDatabase.delete("adaptive_history_pages","source=?",arrayOf(seed))
                db.writableDatabase.delete("entries","source IN (?,?)",arrayOf(seed,foreign))
                db.writableDatabase.delete("sources","url IN (?,?)",arrayOf(seed,foreign))
            }
        }
    }

    private fun separateRegistrationAuthority(context:Context){
        val host=java.util.UUID.randomUUID().toString()+".example"
        val first="https://$host/feed/one"
        val second="https://$host/feed/two"
        val settings=context.getSharedPreferences("asterion_site_controls_v1",Context.MODE_PRIVATE)
        val urls=listOf(first,second)
        try{
            check(settings.edit().putBoolean("sync:$host",true).putBoolean("backfill:$host",true).commit())
            SourceIndexDb(context).use{db->
                db.registerPendingAdaptive(first,"One","ARTWORK")
                check(AdaptiveProviderActions.registeredWebsite(context,"https://$host/")==null)
                check(AdaptiveProviderActions.registeredWebsite(context,first)?.url==first)
                check(AdaptiveProviderActions.registeredWebsite(context,first+"/")==null)
                SiteControls.setSync(context,first,true)
                db.registerPendingAdaptive(second,"Two","ARTWORK")
                check(AdaptiveProviderActions.registeredWebsite(context,"https://$host/")==null)
                check(AdaptiveProviderActions.registeredWebsite(context,second)?.url==second)
                check(SiteControls.sync(context,first))
                check(!SiteControls.sync(context,second,true)&&!SiteControls.backfill(context,second,true))
                SiteControls.setBackfill(context,second,true)
                SiteControls.setSync(context,first,false)
                check(!SiteControls.backfill(context,first)&&SiteControls.backfill(context,second))
                check(!SiteControls.explicitlyEnabled(context,first)&&!SiteControls.explicitlyEnabled(context,second))
            }
        }finally{
            SourceIndexDb(context).use{db->urls.forEach{db.writableDatabase.delete("sources","url=?",arrayOf(it))}}
            val edit=settings.edit().remove("sync:$host").remove("backfill:$host")
            urls.forEach{address->
                val key=SiteControls.registrationKey(address)
                edit.remove("v2:sync:$key").remove("v2:backfill:$key")
            }
            edit.commit()
        }
    }

    private fun watchProjection(context:Context){
        val id=java.util.UUID.randomUUID().toString()
        val term="My watch $id"
        val item=IndexedItem("https://watch-fixture.example/$id","Match",null,"https://watch-fixture.example/",
            "BOOKS","epub",System.currentTimeMillis(),false,discoveryQuery=term)
        SourceIndexDb(context).use{db->
            try{
                db.writableDatabase.execSQL("INSERT INTO discovery_seeds(mode,term,due) VALUES(4,?,0)",arrayOf(term))
                check(db.watches(term).isEmpty()) // Old searches have no watch grant.
                check(db.dueDiscoverySeeds(listOf(4),8,true).none{it.term==term})
                val initial=AsterionSearchHub.Found("Book",item.url+"/initial","Book public index",
                    filename="exact.epub",kind="epub",referer=item.source)
                val confirmed=db.watchSearch(term,setOf(4),externalOnly=true){category->
                    check(category==4)
                    sequenceOf(initial,initial.copy(url=item.url+"/signed?s%69g=temporary"))
                }
                val old=db.watches(term).single()
                check(confirmed.single()==old)
                check(old.externalOnly&&old.checked==0L)
                val kept=db.watchedWindow(old,null){true}.rows.single()
                check(kept.filename==initial.filename&&kept.url==initial.url&&kept.referer==item.source&&!kept.queued)
                val unchanged=db.watchSearch(term,setOf(4)){error("An active watch must not be re-seeded")}
                check(unchanged.single()==old)
                check(db.watches(term).single()==old)
                db.unwatch(listOf(old))
                check(db.watchedMatch(old,initial.url)==null)
                check(runCatching{db.watchSearch(term,setOf(4)){sequence{
                    yield(initial)
                    error("Interrupted before storing all observations")
                }}}.isFailure)
                check(db.watches(term).isEmpty())
                db.watchSearch(term,setOf(4))
                val current=db.watches(term).single()
                check(current.watchId!=old.watchId&&!current.externalOnly)
                check(!db.stillWatching(old)&&db.stillWatching(current))
                db.finishDiscoverySeed(old,false)
                check(db.watches(term).single().failures==0)
                check(db.upsertDiscovery(listOf(item),old)==0)
                check(db.watchedWindow(current,null){true}.rows.isEmpty())
                check(db.upsertDiscovery(listOf(item),current)==1)
                check(db.watchedWindow(current,null){true}.rows.single().url==item.url)
                check(db.watchedMatch(current.copy(externalOnly=true),item.url)==null)
                db.watchSearch(term,setOf(6))
                val models=db.watches(term).single{it.mode==6}
                val alt=item.copy(title="Model",area="ASSETS",kind="model",filename="model.glb",
                    referer="https://watch-fixture.example/models/")
                db.upsertDiscovery(listOf(alt),models)
                check(db.watchedMatch(current,item.url)?.kind=="epub")
                check(db.watchedMatch(models,item.url)?.filename=="model.glb")
                check(db.watchedMatch(models,item.url)?.referer==alt.referer)
                val rows=(0..119).map{n->item.copy(url=item.url+"/"+n.toString().padStart(3,'0'))}
                db.upsertDiscovery(rows,current)
                val keep=rows.drop(71).map{it.url}
                val first=db.watchedWindow(current,null){it.url in keep}
                check(first.rows.map{it.url}==keep.take(24)&&first.previous==null)
                val latest=item.copy(url=item.url+"/new",discoveredAt=item.discoveredAt+1000)
                db.upsertDiscovery(listOf(latest),current)
                val next=db.watchedWindow(current,checkNotNull(first.next)){it.url in keep||it.url==latest.url}
                check(next.rows.map{it.url}==keep.drop(24).take(24))
                val before=db.watchedWindow(current,checkNotNull(next.previous)){it.url in keep||it.url==latest.url}
                check(before.rows==first.rows&&before.previous!=null)
                val end=db.watchedWindow(current,checkNotNull(next.next)){it.url in keep}
                check(end.rows.single().url==keep.last()&&end.next==null)
                check(AsterionSearchHub.savedMatch(AsterionSearchHub.Found("Test",item.url+"?s%69g=temp","Web"),
                    term,4,item.discoveredAt)==null)
                check(runCatching{db.unwatch(listOf(old))}.isFailure)
                check(db.stillWatching(current))
            }finally{
                db.unwatch(db.watches(term))
                db.writableDatabase.delete("discovery_seeds","term=?",arrayOf(term))
                db.writableDatabase.delete("entries","url=? OR url LIKE ?",arrayOf(item.url,item.url+"/%"))
            }
        }
    }

    private fun durableHistory(context:Context){
        watchProjection(context)
        separateRegistrationAuthority(context)
        val seed="https://adaptive-history-fixture.example/"+java.util.UUID.randomUUID()+"/"
        val second=seed+"?page=2"
        val third=seed+"?page=3"
        fun row(n:Int)=IndexedItem(seed+"item/$n","Fixture $n",null,seed,
            "ARTWORK","provider_album",System.currentTimeMillis(),false)
        fun step(epoch:Long,current:String,next:String?)=SourceIndexDb.AdaptiveHistoryStep(epoch,current,next)
        fun state()=SourceIndexDb(context).use{db->db.sources().single{it.url==seed}}
        try{
            SourceIndexDb(context).use{db->
                check(db.commitAdaptivePage(seed,"History fixture","ARTWORK",listOf(row(1)),register=true))
                val epoch=state().historyEpoch
                check(db.commitAdaptivePage(seed,"History fixture","ARTWORK",listOf(row(1)),history=step(epoch,seed,second)))
            }
            val saved=state()
            check(saved.cursor==second && saved.discovered==1 && !saved.historyComplete)
            SourceIndexDb(context).use{db->
                val repeated=runCatching{
                    db.commitAdaptivePage(seed,"History fixture","ARTWORK",listOf(row(2)),
                        history=step(saved.historyEpoch,second,seed))
                }
                check(repeated.isFailure)
                // The next URL is valid, but the actual membership repeats
                // a previously committed page, even with a changed caption.
                check(runCatching{
                    db.commitAdaptivePage(seed,"History fixture","ARTWORK",listOf(row(1).copy(title="New caption")),
                        history=step(saved.historyEpoch,second,null))
                }.isFailure)
                check(state().cursor==second&&!state().historyComplete)
                var checks=0
                check(!db.commitAdaptivePage(seed,"History fixture","ARTWORK",listOf(row(2)),
                    history=step(saved.historyEpoch,second,third),active={++checks<2}))
                for(invalid in listOf(third+"#another",third+"&sig=private",third.replace("https://","https://sibling."))){
                    check(runCatching{db.commitAdaptivePage(seed,"History fixture","ARTWORK",listOf(row(2)),
                        history=step(saved.historyEpoch,second,invalid))}.isFailure)
                }
                check(state().discovered==1 && state().cursor==second)
                check(db.commitAdaptivePage(seed,"History fixture","ARTWORK",listOf(row(2)),
                    history=step(saved.historyEpoch,second,third)))
                check(state().discovered==2 && state().cursor==third)
                db.reset(seed)
                check(!db.commitAdaptivePage(seed,"History fixture","ARTWORK",listOf(row(3)),
                    history=step(saved.historyEpoch,third,null)))
            }
            val reset=state()
            check(reset.cursor==null && reset.discovered==2 && reset.historyEpoch>saved.historyEpoch)
            SourceIndexDb(context).use{db->
                check(db.commitAdaptivePage(seed,"History fixture","ARTWORK",listOf(row(1),row(2)),
                    history=step(reset.historyEpoch,seed,null)))
            }
            check(state().historyComplete && state().discovered==2)
            val finished=state()
            SourceIndexDb(context).use{db->
                check(db.commitAdaptivePage(seed,"History fixture","ARTWORK",listOf(row(1)),
                    refreshHead=finished,continuationBlocked=true))
            }
            val blocked=state()
            check(!blocked.historyComplete && blocked.cursor==seed && blocked.discovered==2 &&
                blocked.error==AdaptiveProviderActions.CONTINUATION_BLOCKED)
            SourceIndexDb(context).use{db->
                check(!db.commitAdaptivePage(seed,"History fixture","ARTWORK",listOf(row(3)),
                    refreshHead=finished,firstNext=third))
                check(db.commitAdaptivePage(seed,"History fixture","ARTWORK",listOf(row(1)),
                    history=step(blocked.historyEpoch,seed,second)))
                check(db.commitAdaptivePage(seed,"History fixture","ARTWORK",listOf(row(3)),
                    history=step(blocked.historyEpoch,second,null),continuationBlocked=true))
            }
            check(!state().historyComplete && state().cursor==second && state().discovered==3)
            SourceIndexDb(context).use{db->
                check(db.commitAdaptivePage(seed,"History fixture","ARTWORK",listOf(row(3)),
                    history=step(blocked.historyEpoch,second,null)))
            }
            check(state().historyComplete && state().error==null && state().discovered==3)
        }finally{
            SourceIndexDb(context).use{db->
                db.writableDatabase.delete("adaptive_acquisition","source=?",arrayOf(seed))
                db.writableDatabase.delete("adaptive_history_pages","source=?",arrayOf(seed))
                db.writableDatabase.delete("entries","source=?",arrayOf(seed))
                db.writableDatabase.delete("sources","url=?",arrayOf(seed))
            }
        }
    }

    private fun pendingRegistration(context:Context){
        val seed="https://pending-"+java.util.UUID.randomUUID()+".example.invalid/"
        val original=seed+"original.epub"
        try{
            val pending=SourceIndexDb(context).use{it.registerPendingAdaptive(seed,"Pending fixture","BOOKS")}
            check(pending.adapter==AdaptiveProviderActions.PENDING&&!pending.enabled)
            SourceIndexDb(context).use{db->
                check(db.recordPendingAdaptation(pending,"Interrupted fixture"))
                check(runCatching{db.registerPendingAdaptive(seed,"Wrong module","ARTWORK")}.isFailure)
            }
            val reopened=SourceIndexDb(context).use{it.sources().single{site->site.url==seed}}
            check(reopened.area=="BOOKS"&&reopened.error=="Interrupted fixture"&&!reopened.historyComplete)
            check(AdaptiveProviderActions.registeredWebsite(context,seed)?.adapter==AdaptiveProviderActions.PENDING)
            SourceIndexDb(context).use{db->
                val item=IndexedItem(original,"Verified fixture",null,seed,"BOOKS","provider_file",
                    System.currentTimeMillis(),false)
                val hold=db.changePendingHold(reopened,stop=true)
                check(PendingAdaptation.stopped(hold)&&!hold.enabled)
                check(!db.recordPendingAdaptation(reopened,"Stale worker progress"))
                check(!db.commitAdaptivePage(seed,"Verified fixture","BOOKS",listOf(item),register=true,
                    rootObserved=true,repairExpected=reopened))
                db.failure(seed,"Unrelated old worker")
                db.reset(seed)
                val held=SourceIndexDb(context).use{it.sources().single{site->site.url==seed}}
                check(PendingAdaptation.stopped(held)&&held.historyEpoch==reopened.historyEpoch+1L)
                check(AdaptiveProviderActions.resumeWebsite(context,held)==null)
                check(runCatching{db.changePendingHold(reopened,stop=true)}.isFailure)
                val retry=db.changePendingHold(held,stop=false)
                check(!PendingAdaptation.stopped(retry)&&!retry.enabled&&retry.historyEpoch==held.historyEpoch+1L)
                check(!db.recordPendingAdaptation(held,"Stale worker progress"))
                check(runCatching{db.commitAdaptivePage(seed,"Provisional fixture","BOOKS",listOf(item),
                    register=true,rootObserved=true,repairExpected=retry)}.isFailure)
                check(db.sources().single{it.url==seed}.adapter==AdaptiveProviderActions.PENDING)
                check(db.commitAdaptivePage(seed,"Verified fixture","BOOKS",listOf(item),register=true,
                    rootObserved=true,repairExpected=retry,verifiedRoutes=mapOf(original to bookRoute)))
                val verified=db.sources().single{it.url==seed}
                check(verified.adapter==AdaptiveProviderActions.ADAPTER&&verified.area=="BOOKS"&&verified.historyComplete)
                check(db.admittedAdaptiveItems(seed,listOf(original)).size==1)
                check(!db.recordPendingAdaptation(reopened,"Stale worker failure"))
                check(db.sources().single{it.url==seed}.error==null)
                // A verified row is a no-network receipt. A first-page worker
                // racing an old pending screen must never trigger acquisition.
                val existing=AdaptiveProviderActions.prepareWebsite(context,seed,"BOOKS")
                check(existing.url==seed&&existing.adapter==AdaptiveProviderActions.ADAPTER)
                check(AdaptiveProviderActions.resumeWebsite(context,existing)==null)
                check(AdaptiveProviderActions.resumeWebsite(context,reopened)==null)
                check(runCatching{AdaptiveProviderActions.prepareWebsite(context,seed,"VIDEOS")}.isFailure)
                check(db.moveRegisteredWebsite(seed,"AUDIO")==1)
                val moved=db.sources().single{it.url==seed}
                check(moved.moduleArea=="AUDIO"&&moved.area=="BOOKS"&&moved.historyEpoch==existing.historyEpoch)
                check("AUDIO" in SourceIndex.adaptiveAreas(context))
                check(SourceIndex.status(context,"AUDIO").single{it.url==seed}.area=="BOOKS")
                check(runCatching{AdaptiveProviderActions.resumeWebsite(context,existing)}.isFailure)
                check(db.admittedAdaptiveItems(seed,listOf(original)).single().area=="BOOKS")
            }
        }finally{
            SourceIndexDb(context).use{db->
                db.writableDatabase.delete("adaptive_acquisition","source=?",arrayOf(seed))
                db.writableDatabase.delete("adaptive_history_pages","source=?",arrayOf(seed))
                db.writableDatabase.delete("entries","source=?",arrayOf(seed))
                db.writableDatabase.delete("sources","url=?",arrayOf(seed))
            }
        }
    }

    fun run(context: Context, status: (String) -> Unit) {
        pendingRegistration(context)
        val seed = "https://nexus-test-gallery.example/fixture/"
        val item = seed + "album"
        val id = AdaptiveGalleryAdapter.entityId(seed)
        val image = File.createTempFile("adaptive-test-original-", ".png", context.cacheDir)
        val prefs = context.getSharedPreferences("nexus_verified_provider_recipes_v1", Context.MODE_PRIVATE)
        try {
            val bitmap = Bitmap.createBitmap(960, 720, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(0xff224466.toInt())
                image.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
            var layout = "original"
            val evidence = object : AdaptiveEvidence {
                override fun page(address: String) = Jsoup.parse(
                    if (address == seed)
                        """<main id="catalog-$layout"><a href="$item"><img alt="Album" src="/thumbnail.png"></a></main>"""
                    else """<main><article id="gallery-$layout"><img data-full="/$layout.png"></article></main>""",
                    address
                )
                override fun verify(candidate: AdaptiveCandidate): AdaptiveOriginal {
                    check(candidate.kind == MediaKind.IMAGE && candidate.url.endsWith("/$layout.png"))
                    val original = MediaRef(SourceId.ADAPTIVE, "fixture", "album", 0,
                        candidate.url, candidate.url, item, "image/png",
                        expectedOriginalWidth = 960, expectedOriginalHeight = 720)
                    AdaptiveProviderTransport.verifyFile(image, original)
                    return AdaptiveOriginal(candidate, "image/png", 960, 720, image.length())
                }
            }
            val engine = AdaptiveProviderEngine(evidence) { AdaptiveProviderUrl.sameProvider(seed, it) }
            val initial = engine.catalog(seed, emptyList())
            AdaptiveRecipeHistory.verified(context, id, seed, null, initial.recipe, initial.samples)
            GalleryDb(context).use { db ->
                val entity = com.azrael.galleryflow.SourceEntity(SourceId.ADAPTIVE, id, initial.title, seed, "site")
                db.addEntity(entity, liveByDefault = false)
                try {
                    val parent = checkNotNull(KyoraSelectedGalleryIdentity.parent(db.listEntities(), id,
                        item, "nexus-test-gallery.example", SourceId.ADAPTIVE.wireName))
                    check(parent.selected && !parent.liveEnabled)
                } finally { db.archiveEntity(SourceId.ADAPTIVE, id) }
            }
            val read = checkNotNull(AdaptiveRecipeHistory.read(context, id))
            check(read.revision == 1L && read.current == initial.recipe)
            layout = "revised"
            val replacement = engine.catalog(seed, listOf(read.current))
            val installed = AdaptiveRecipeHistory.verified(context, id, seed, read,
                replacement.recipe, replacement.samples)
            check(installed.revision == 2L && installed.previous == initial.recipe)
            check(engine.album(seed, item, listOf(installed.current)).originals.size == 1)
            check(AdaptiveRecipeHistory.verified(context, id, seed, read, initial.recipe, 1) == installed)
            layout = "original"
            val recovered = engine.catalog(seed, listOfNotNull(installed.current, installed.previous))
            val rolledBack = AdaptiveRecipeHistory.verified(context, id, seed, installed,
                recovered.recipe, recovered.samples)
            check(rolledBack.current == initial.recipe && rolledBack.previous == replacement.recipe)
            durableHistory(context)
            moduleRegistration(context)
            explicitRegisteredProviderRepair(context)
            durableAcquisition(context)
            status("ADAPTIVE_PROVIDER_RECIPE_AND_ORIGINAL_OK")
        } finally {
            prefs.edit().remove(id).commit()
            image.delete()
        }
    }
}
