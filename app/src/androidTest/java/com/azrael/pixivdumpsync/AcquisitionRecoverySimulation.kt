package com.azrael.pixivdumpsync

import android.app.Instrumentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.os.BatteryManager
import android.os.SystemClock
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoWatchCommands
import com.azrael.galleryflow.SelectedPageTransfer
import com.azrael.galleryflow.GalleryRangePin
import com.azrael.galleryflow.GalleryRangePolicy
import com.azrael.galleryflow.GalleryTransferJournal
import java.io.File
import java.util.UUID

/** Real durable state transitions in isolated databases/preferences. This
 * never starts libtorrent, reboots a device or changes owner safety state. */
internal object AcquisitionRecoverySimulation {
    internal class IsolatedContext(base:Context):ContextWrapper(base){
        private val prefix="acquisition-recovery-test-"+UUID.randomUUID()+"-"
        private val root=File(base.cacheDir,prefix).apply{check(mkdirs())}
        private val preferences=linkedSetOf<String>()
        var battery:Intent?=null
        override fun getApplicationContext():Context=this
        override fun getFilesDir():File=File(root,"files").also{check(it.isDirectory||it.mkdirs())}
        override fun getNoBackupFilesDir():File=File(root,"private").also{check(it.isDirectory||it.mkdirs())}
        override fun getDatabasePath(name:String):File=File(root,name)
        override fun openOrCreateDatabase(name:String,mode:Int,factory:SQLiteDatabase.CursorFactory?):SQLiteDatabase=
            SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name),factory)
        override fun openOrCreateDatabase(name:String,mode:Int,factory:SQLiteDatabase.CursorFactory?,errorHandler:DatabaseErrorHandler?):SQLiteDatabase=
            SQLiteDatabase.openDatabase(getDatabasePath(name).absolutePath,factory,SQLiteDatabase.CREATE_IF_NECESSARY,errorHandler)
        override fun getSharedPreferences(name:String,mode:Int):SharedPreferences{
            val isolated=prefix+name;preferences.add(isolated)
            return baseContext.getSharedPreferences(isolated,mode)
        }
        override fun registerReceiver(receiver:BroadcastReceiver?,filter:IntentFilter):Intent?{
            check(receiver==null && filter.hasAction(Intent.ACTION_BATTERY_CHANGED))
            return battery
        }
        override fun getSystemService(name:String):Any?=
            if(name==Context.POWER_SERVICE || name==Context.ACTIVITY_SERVICE)null
            else super.getSystemService(name)
        fun dispose(){
            preferences.forEach{baseContext.deleteSharedPreferences(it)}
            check(root.deleteRecursively())
        }
    }
    /** Exercise serialized, same-UID reader responses with synthetic sealed
     * values only. No Binder/Keystore/network operation or owner preference. */
    private fun readerGeneration(context:IsolatedContext){
        val primary="fg_terabox_secure"
        val directory="fg_terabox_account_slots"
        val scope="270ba1b0-70ec-4d19-8fd5-d64262ee0461"
        val other="c31934dd-1a17-4cb0-a305-452024ab11b9"
        val named=primary+"_"+scope
        val open="open-scoped-reader-v1"
        fun edit(name:String)=context.getSharedPreferences(name,Context.MODE_PRIVATE).edit()
        fun set(name:String,generation:String){
            check(edit(name).putString("preview_scope",scope).putString("iv","fixture-"+generation)
                .putString("ndus","synthetic-noncredential-"+generation).commit())
        }
        fun reply(method:String,account:String,args:android.os.Bundle?=null):android.os.Bundle{
            val parcel=android.os.Parcel.obtain()
            try{
                parcel.writeBundle(com.openlocal.office.core.FgCloudReaderAuthority.answer(context,method,account,args))
                parcel.setDataPosition(0)
                return checkNotNull(parcel.readBundle())
            }finally{parcel.recycle()}
        }
        fun permit(isPrimary:Boolean):String{
            val out=reply(open,scope)
            check(out.size()==4&&out.getString("scope")==scope&&out.getBoolean("primary")==isPrimary)
            val fields=listOf("asterion-cloud-reader-v1",scope,checkNotNull(out.getString("sealed")),
                checkNotNull(out.getString("iv")),isPrimary.toString())
            return java.security.MessageDigest.getInstance("SHA-256").digest(fields.joinToString("\n").toByteArray())
                .joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
        }
        fun current(account:String,value:String)=reply("check-scoped-reader-v1",account,
            android.os.Bundle().apply{putString("permit",value)}).getBoolean("current")
        val directoryRead=com.asterion.nexus.NexusCloudAccess(context,true)
        check(directoryRead.read().firstConnection(true,0))
        set(primary,"before")
        check(directoryRead.read().accounts.single().primary)
        val before=permit(true)
        check(current(scope,before)&&!current(other,before)&&reply(open,other).isEmpty)
        set(primary,"renewed")
        val after=permit(true)
        check(before!=after&&!current(scope,before)&&current(scope,after))
        set(named,"renewed")
        check(edit(directory).putString(scope,"fixture").commit())
        check(!current(scope,after)&&reply(open,scope).isEmpty)
        check(runCatching{directoryRead.read()}.isFailure)
        check(edit(primary).clear().commit())
        val reassigned=permit(false)
        check(!current(scope,after)&&current(scope,reassigned))
        val vault="nexus_upload_account_vault"
        check(edit(vault).putString("$scope:scope",other).commit())
        check(runCatching{directoryRead.read()}.isFailure)
        check(edit(vault).putString("$scope:cipher","synthetic-only")
            .putString("$scope:domain","www.terabox.com").commit())
        val manual=directoryRead.read()
        check(manual.previousUpload&&!manual.automatic&&manual.uploadScopes==mapOf(scope to other))
        check(edit(directory).clear().commit())
        check(!current(scope,reassigned)&&reply(open,scope).isEmpty)
        val detached=directoryRead.read()
        check(detached.accounts.isEmpty()&&detached.previousUpload&&!detached.firstConnection(true,0))
        check(edit(directory).putString(other,"incomplete named slot").commit())
        check(runCatching{directoryRead.read()}.isFailure)
    }
    /** Queue contract only. A marker URI here is not file evidence; the
     * provider fixture opens and checks the actual original separately. */
    private fun novelOwnership(context:Context){
        val url="https://freewebnovel.com/novel/neutral"
        val marker="content://test-only.invalid/completed"
        NovelEpubQueue(context).use{db->
            check(db.enqueue(url,"Neutral")&&!db.list().single().syncEnabled)
            val paused=checkNotNull(db.claimNext())
            check(db.pause(url)&&db.resumePaused(url))
            val replay=checkNotNull(db.claimNext())
            check(!db.interrupted(paused)&&!db.completed(paused,marker,"stale"))
            db.failure(paused,"stale")
            check(db.working(replay))
            db.recover()
            val current=checkNotNull(db.claimNext())
            db.continueLater(replay)
            check(db.working(current)&&db.interrupted(current))
            check(db.list().single().let{it.state=="PENDING"&&it.attempts==0&&it.error==null})
            val first=checkNotNull(db.claimNext())
            check(db.completed(first,marker,"first"))
            val due=System.currentTimeMillis()+7L*60*60_000L
            check(db.refreshDue(due)==0)
            db.setSync(url,true)
            check(db.refreshDue(due)==1)
            val automatic=checkNotNull(db.claimNext())
            db.setSync(url,false)
            check(!db.completed(automatic,marker+"/other","other"))
            check(db.list().single().let{it.state=="DONE"&&it.savedUri==marker&&!it.syncEnabled})
            check(db.requestedRefresh(url))
            val manual=checkNotNull(db.claimNext())
            db.setSync(url,true)
            db.setSync(url,false)
            check(db.working(manual)&&db.cancel(url))
            check(db.enqueue(url,"Replacement")&&!db.list().single().syncEnabled)
            val replacement=checkNotNull(db.claimNext())
            check(!db.completed(manual,marker,"stale")&&db.working(replacement))
        }
    }
    /** A separate private root per case, including on failure. No worker,
     * service, publisher, sign-in or remote readback is started here. */
    internal fun offlineRepairs(instrumentation:Instrumentation){
        fun isolated(run:(IsolatedContext)->Unit){
            val context=IsolatedContext(instrumentation.targetContext)
            try{run(context)}finally{context.dispose()}
        }
        isolated(::sourcePlacement)
        isolated(::readerGeneration)
        isolated(::renewalRecovery)
        isolated(SavedOwnerUpgradeSimulation::run)
        isolated(::savedReceiptRecovery)
        isolated(::managedZeroClockRecovery)
        isolated(::galleryReceiptRecovery)
        isolated(com.asterion.nexus.NexusDirectBookReceiptFixture::run)
    }

    /** Retain legacy registrations even when the monitor should no longer
     * render them. The destination panel and the sync recipe need not agree. */
    private fun sourcePlacement(context:IsolatedContext){
        val photos=AlohaSources.all.filter{it.name in setOf("ErosBerry","GirlsTop","PornPics")}
        check(photos.size==3)
        val custom="https://feeds.example.org/drawings"
        val moved="https://feeds.example.org/moved"
        val listing="https://feeds.example.org/regular"
        val alias="https://feeds.example.org:443/regular"
        val legacy=photos.map{it.url}+custom
        SourceIndexDb(context).use{sources->
            for(site in photos)sources.add(site.url,site.name,"ADULT",AdultGalleryActions.INDEX_ADAPTER)
            sources.add(custom,"Drawings","ARTWORK",AdaptiveProviderActions.ADAPTER)
            sources.add(moved,"Moved","VIDEOS","native")
            sources.writableDatabase.execSQL("UPDATE sources SET module_area='VIDEOS',enabled=0,"+
                "cursor='kept',last_check=41,history_epoch=7")
            sources.writableDatabase.execSQL("UPDATE sources SET module_area='ARTWORK' WHERE url=?",arrayOf(moved))
        }
        VideoDb(context).use{videos->
            for(address in legacy+moved){
                videos.writableDatabase.execSQL("INSERT INTO watches(address,label,enabled,last_check,cursor,revision) "+
                    "VALUES(?,'Legacy',0,41,'kept',hex(randomblob(16)))",arrayOf(address))
            }
            val saved=VideoWatchCommands.save(context,videos,listing,"Regular",monitor=false)
            check(!saved.enabled&&saved.address==listing)
            check(VideoWatchCommands.save(context,videos,alias,"Again",monitor=false)==saved)
        }
        // Cold reads, not the values the registration call just returned.
        SourceIndexDb(context).use{sources->
            check(sources.sources().size==legacy.size+2)
            check(sources.matchingRegistrations(alias).single().url==listing)
            for(address in legacy){
                val site=checkNotNull(sources.exactSource(address))
                check(site.moduleArea=="ARTWORK"&&!site.enabled&&site.cursor=="kept"&&
                    site.historyEpoch==7L&&site.lastCheck==41L&&!RegistrationMedia.videoRecipe(site))
            }
        }
        VideoDb(context).use{videos->
            check(videos.watchPage(0L,1,videoPanel=true).single().address==listing)
            check(videos.watchPage(0L,25,videoPanel=true).map{it.address}==listOf(listing))
            check(videos.watchPage(0L,25).map{it.address}==listOf(moved,listing))
            for(address in legacy+moved){
                val row=checkNotNull(videos.watchAt(address))
                check(!row.enabled&&row.cursor=="kept"&&row.lastCheck==41L)
            }
            check(videos.watchAt(alias)==null&&videos.listVideos().isEmpty())
        }
    }

    /** Exercise the outbox side of a verified renewal, not a substitute for
     * TeraBox accepting a login. Equal names/bytes do not widen its scope. */
    private fun renewalRecovery(context:IsolatedContext){
        val owner=UUID.randomUUID().toString()
        val other=UUID.randomUUID().toString()
        val uri=com.asterion.nexus.NexusLibraryProvider.uriFor(context,"e".repeat(64))
        val rejected=checkNotNull(NduTeraboxClient.SessionRejected(-6).message)
        val retained=NduCloudQueue(context).use{queue->
            for(folder in 1L..5L)queue.enqueueScoped("images","Same.png",uri,owner,"/Folder $folder",folder)
            queue.enqueueScoped("images","Same.png",uri,other,"/Folder 1",1L)
            val batch=queue.nextBatchScoped(owner,10,true)
            check(batch.size==5)
            for(job in batch)when(job.destinationFolderId){
                2L->queue.failed(job,rejected,Long.MAX_VALUE)
                3L->queue.failed(job,"TeraBox chunk integrity mismatch")
                else->queue.failed(job,rejected)
            }
            queue.failed(queue.nextBatchScoped(other,10,true).single(),rejected)
            check(queue.nexusPublications().all{it.retryAt>0L&&it.attempts==1})
            // Hold the retry clocks in this disposable DB. A long pause
            // between the cold opens must not age out a sibling's backoff.
            queue.writableDatabase.execSQL("UPDATE jobs SET retry_after=?",arrayOf(Long.MAX_VALUE))
            fun at(id:Long)=queue.nexusPublications().single{it.folderId==id&&it.scope==owner}
            check(queue.command(at(4L),NduCloudQueue.PublicationAction.PAUSE))
            check(queue.command(at(5L),NduCloudQueue.PublicationAction.CANCEL))
            check(NexusPublicationIssue.needsReconnect(at(1L).error))
            check(queue.nextBatchScoped(owner,10,true).isEmpty())
            queue.nexusPublications().associateBy{it.ledgerId}
        }
        NduCloudQueue(context).use{queue->
            check(queue.sessionRestored(owner)==2&&queue.sessionRestored(owner)==0)
        }
        NduCloudQueue(context).use{queue->
            val rows=queue.nexusPublications()
            check(rows.size==6&&retained.size==rows.size)
            for(row in rows){
                val old=retained.getValue(row.ledgerId)
                if(old.scope!=owner||(old.folderId!=1L&&old.folderId!=2L))check(row==old)
                else{
                    check(row.revision>old.revision)
                    check(row==old.copy(error=null,retryAt=old.providerHold,revision=row.revision))
                }
            }
            val ready=queue.nextBatchScoped(owner,10,true).single()
            check(ready.destinationFolderId==1L&&ready.destination=="/Folder 1"&&ready.attempts==1)
            check(rows.single{it.folderId==2L}.providerHold==Long.MAX_VALUE)
            check(queue.nextBatchScoped(other,10,true).isEmpty())
        }
        check(!NduSettings.enabled(context)&&NduSettings.oneOffEpoch(context)==0L)
    }
    private fun managedZeroClockRecovery(context:IsolatedContext){
        val id=701L
        val request=DirectRetryVault.Request(id,"https://example.invalid/original.webp","Artwork",
            "original.webp",null,0,0L,true)
        DirectDownloadTracker.recoverRetained(context,listOf(request))
        fun read()=DirectDownloadTracker.read(context).single()
        fun sample(job:DirectDownloadTracker.Tracked,bytes:Long)=DirectDownloadTracker.State(job,
            android.app.DownloadManager.STATUS_RUNNING,bytes,-1L,0,null)
        val cold=read()
        check(cold.created==0L&&cold.recoveredZeroSince==0L)
        check(DirectDownloadTracker.observeRecoveredZeros(context,listOf(cold),emptyMap(),1_000L).isEmpty())
        check(DirectDownloadTracker.observeRecoveredZeros(context,listOf(cold),mapOf(id to sample(cold,0L)),2_000L)
            .getValue(id).recoveredZeroSince==2_000L)
        val restored=read()
        check(restored.id==id&&restored.created==0L&&restored.recoveredZeroSince==2_000L)
        check(DirectDownloadTracker.observeRecoveredZeros(context,listOf(cold),mapOf(id to sample(cold,0L)),3_000L).isEmpty())
        check(read().recoveredZeroSince==2_000L)
        check(DirectDownloadTracker.observeRecoveredZeros(context,listOf(restored),mapOf(id to sample(restored,-1L)),3_000L)
            .getValue(id).recoveredZeroSince==0L)
        check(read().recoveredZeroSince==0L)
    }

    fun run(instrumentation:Instrumentation,status:(String)->Unit){
        offlineRepairs(instrumentation)
        val context=IsolatedContext(instrumentation.targetContext)
        try{
            batteryAndIncidentHold(context)
            xAttemptRecovery(context)
            monitoredSources(context)
            creatorTransfers(context)
            attachmentClaims(context)
            selectedQueues(context)
            episodeQueue(context)
            missingVideoEvidence(context)
            directProjection(context)
            selectedAttemptRecovery(context)
            galleryShortResume(context)
            publicSearchReceipts(context)
            watchEligibility(context)
            comicSelection(context)
            novelOwnership(context)
            publicationHistory(context)
            publicationIntake(context)
            confirmedPhoneOnly(context)
            heldTranslation(context)
            unicodeUploadHistory(context)
            com.asterion.nexus.NexusArtworkStorageSimulation.phoneStageOwnership(context)
            com.asterion.nexus.NexusDownloadV11SourceFrontierFixture.verify(context)
            com.asterion.nexus.NexusDownloadTorrentInspectionFixture.verify(context)
            com.asterion.nexus.NexusDownloadV11CatalogueSearchFixture.verify(context)
            com.asterion.nexus.NexusDownloadPreferenceFixture.verify(context)
            com.asterion.nexus.NexusLateCohortEligibilityFixture.verify()
            com.asterion.nexus.NexusPreferenceTiersFixture.verify()
            status("PREFERENCE_TIERS_PROJECTION_OK exact aggregate, correction, canonical association, duplicate and intersection")
            com.asterion.nexus.NexusLaboratoryFixture.verify(context)
            status("LABORATORY_OWNER_FEEDBACK_OK exact pair equality, question skip and signed feature history")
            val localStudy=com.asterion.nexus.NexusLocalMediaAvailabilityFixture.verify(context,instrumentation.targetContext)
            status("EXACT_LOCAL_PREFERENCE_RESTORE_QUEUE_OK study="+if(localStudy)"observed" else "deferred-by-device-readiness")
            com.asterion.nexus.NexusExactRasterReferenceFixture.verify(context)
            listingMigration(context)
            registeredBookOffer(context)
            temporaryOriginals(context)
            status("ACQUISITION_RECOVERY_POLICY_OK invalid battery readings held, durable reboot acknowledgement, X attempt/pause/cancel/source interleavings verified without native torrent execution")
        }finally{context.dispose()}
    }
    private fun listingMigration(context:IsolatedContext){
        val older=IsolatedContext(context)
        val site="https://gallery.example/history"
        try{
            older.openOrCreateDatabase("asterion_source_index.sqlite",Context.MODE_PRIVATE,null).use{db->
                db.execSQL("CREATE TABLE adaptive_history_pages(source TEXT NOT NULL,page TEXT NOT NULL,PRIMARY KEY(source,page))")
                db.execSQL("INSERT INTO adaptive_history_pages(source,page) VALUES(?,?)",arrayOf(site,site))
                db.execSQL("CREATE TABLE entries(url TEXT PRIMARY KEY,title TEXT,discovery_filename TEXT,queued INTEGER)")
                db.execSQL("INSERT INTO entries VALUES(?,'Claimed.zip','Watch.zip',1)",arrayOf(site))
                db.version=16
            }
            SourceIndexDb(older).use{db->
                check(db.visitedListing(site,site))
                db.readableDatabase.rawQuery("SELECT membership FROM adaptive_history_pages",null).use{
                    check(it.moveToFirst()&&it.isNull(0)&&!it.moveToNext())
                }
                db.readableDatabase.rawQuery("SELECT publisher_file,title,discovery_filename,queued,publisher_post FROM entries",null).use{
                    check(it.moveToFirst()&&it.isNull(0)&&it.getString(1)=="Claimed.zip"&&
                        it.getString(2)=="Watch.zip"&&it.getInt(3)==1&&it.isNull(4))
                }
            }
        }finally{older.dispose()}
    }

    private fun registeredBookOffer(context:IsolatedContext){
        val isolated=IsolatedContext(context)
        val site="https://books.example.org/series"
        val page=site+"/item/5"
        val link=page+"?part=2&part=1"
        val detail=IndexedItem(page,"Selected",null,site,"COMICS","comics",5L,false)
        try{
            SourceIndexDb(isolated).use{db->
                db.add(site,"Series","COMICS","generic")
                check(db.upsert(detail))
                db.upsertDiscovery(listOf(detail.copy(url=link,kind="archive",title="Old.zip",filename="Watch.zip")))
                val watch=db.nexusPage("","COMICS",site,0,10,false).single{it.url==link}
                check(watch.publisherBook==null&&!SourceIndexParser.autoOriginal(watch))
                val doc=org.jsoup.Jsoup.parse(
                    """<article><button data-download-url="?part=2&amp;part=1" data-filename="Real chapter.zip"></button></article>""",page)
                val offered=SourceIndexParser.detailOriginals(doc,detail,10L)
                check(offered.single().url==link)
                check(db.commitResolvedDetails(detail,offered,checkNotNull(db.exactSource(site)),false){true})
            }
            SourceIndexDb(isolated).use{db->
                val row=db.pendingForSource(site,false).single()
                val visible=db.nexusCatalogueSlice("Real chapter",setOf("COMICS"),site,null,10).entries.single()
                check(row.filename=="Real chapter.zip"&&row.publisherBook!=null&&row.publisherBook==visible.publisherBook)
                val authority=checkNotNull(visible.publisherBook)
                check(authority.post==page&&ResourceDownloads.privacyReferer(link,checkNotNull(authority.post))==page)
                val suggestion=db.discoveryRows(listOf("COMICS"),Long.MAX_VALUE,Long.MAX_VALUE,null,1,
                    emptyList(),includeConnected=true,selected=link).single().item
                check(suggestion.publisherBook==authority&&suggestion.discoveryQuery==null)
                check(visible.referer==site&&SourceIndexParser.stagingFilename(row)=="Real_chapter.zip")
                check(db.claimDirect(row.copy(publisherBook=authority.copy(post=site+"/another")))==null)
                check(SourceIndexParser.autoOriginal(row)&&!SourceIndex.originalRequested(isolated,row))
                check(db.claimDirect(row.copy(filename="Watch.zip"))==null)
                check(db.claimDirect(row.copy(source=site+"/sibling"))==null)
                db.reset(site)
                check(db.claimDirect(row)==null)
                val fresh=db.pendingForSource(site,false).single()
                val claim=checkNotNull(db.claimDirect(fresh))
                check(db.owns(claim,true)&&!db.owns(claim,false)&&db.claimDirect(fresh)==null)
                check(db.markQueued(claim)&&db.pendingForSource(site,false).isEmpty())
                check(db.nexusCatalogueSlice("",null,site,null,10).entries.single{it.url==link}.queued)
            }
        }finally{isolated.dispose()}
    }

    private fun temporaryOriginals(context:IsolatedContext){
        val isolated=IsolatedContext(context)
        val source="https://books.example.org/catalogue"
        val post=IndexedItem(source+"/book/5","Collected works",source+"/cover.jpg?sig=temporary",
            source,"BOOKS","books",5L,false)
        val stable=post.copy(url=source+"/sample.epub",title="Public edition",kind="epub")
        val temporary=post.copy(url=source+"/file.epub?token=temporary",title="Expiring edition",kind="epub")
        try{
            SourceIndexDb(isolated).use{db->
                db.add(source,"Books","BOOKS","generic")
                val site=checkNotNull(db.exactSource(source))
                val step=SourceIndexDb.AdaptiveHistoryStep(site.historyEpoch,source,source+"?page=2")
                val held=runCatching{db.commitListingPage(site,listOf(post,temporary),step,true){true}}
                check(held.exceptionOrNull()?.message==SourceIndexParser.TEMPORARY_LISTING)
                check(!db.visitedListing(source,source)&&db.exactSource(source)?.cursor==null)
                val current=db.nexusCatalogueSlice("",null,source,null,10).entries.single()
                check(current.url==post.url&&current.preview==null)
                check(db.commitResolvedDetails(current,listOf(stable,temporary),site,false){true})
            }
            SourceIndexDb(isolated).use{db->
                val visible=db.nexusCatalogueSlice("",null,source,null,10).entries
                val review=visible.single{it.reviewCurrentPost}
                check(review.url==post.url&&review.preview==null&&db.claimDirect(review)==null)
                check(db.forSource(source).single{it.reviewCurrentPost}.url==post.url)
                check(visible.size==2&&visible.any{it.url==stable.url&&it.preview==null})
                check(db.pendingForSource(source,true).isEmpty())
                check(db.pendingForSource(source,false).single().url==stable.url)
                db.readableDatabase.rawQuery("""SELECT COUNT(*) FROM entries WHERE url LIKE '%temporary%'
                    OR title LIKE '%temporary%' OR preview LIKE '%temporary%' OR publisher_file LIKE '%temporary%'
                    OR publisher_post LIKE '%temporary%'""",null).use{
                    check(it.moveToFirst()&&it.getLong(0)==0L)
                }
            }
        }finally{isolated.dispose()}
    }

    private fun publicationIntake(context:IsolatedContext){
        val registry=com.asterion.nexus.NexusRegistry(context)
        val scope=UUID.randomUUID().toString()
        val source="direct-test-"+UUID.randomUUID()
        val payload="approved original".toByteArray()
        val size=payload.size.toLong()
        fun intake(origin:String,bytes:ByteArray=payload)=registry.ingestForPublication(
            bytes.inputStream(),"clip.mp4","video/mp4","downloader-direct",scope,origin,bytes.size.toLong(),null)
        val first=intake(source)
        val start=first.locationId-1
        val fence=registry.publicationCeiling(false)
        fun page()=registry.pendingAcquisitions(start,fence,10)
        check(page().isEmpty())
        for(stage in listOf("QUEUED","RECEIVING","BYTES_COMPLETE","VERIFIED","FAILED","CANCELLED")){
            registry.job(source,stage,size,null)
            check(page().isEmpty())
        }
        registry.job(source,"INDEXED",size+1,null)
        check(page().isEmpty())
        registry.job(source,"INDEXED",size,null)
        val later=intake(source+"2")
        registry.job(source+"2","INDEXED",size,null)
        check(page().single().locationId==first.locationId)
        check(registry.pendingGalleryPublications(start,10).isEmpty())
        check(registry.pendingAcquisitions(fence,registry.publicationCeiling(false),10).single().locationId==later.locationId)
        // A second original under the same weak historical request is
        // ambiguous even when it has exactly the same byte count.
        intake(source,payload.copyOf().also{it[0]=42})
        check(page().isEmpty())
        check(scope in registry.recordedPublicationAccounts(first.sha256))
    }

    private fun publicationHistory(context:IsolatedContext){
        val sha="c".repeat(64)
        val uri=com.asterion.nexus.NexusLibraryProvider.uriFor(context,sha)
        val scope=UUID.randomUUID().toString()
        NduCloudQueue(context).use{queue->
            val previous=queue.publicationWork()
            queue.enqueueScoped("images","Sample.png",uri,scope,"/First",41L)
            queue.enqueueScoped("images","Sample.png",uri,scope,"/Second",42L)
            val batch=queue.nextBatchScoped(scope,10,true)
            val first=batch.single{it.destination=="/First"}
            val second=batch.single{it.destination=="/Second"}
            queue.failed(first,"Not ready")
            queue.failed(second,"Not ready")
            check(queue.publicationPage("ISSUES",null,"sample").rows.count{it.scope==scope}==2)
            check(queue.publicationWork()==previous.copy(problems=previous.problems+2L))
            val failed=queue.publicationPage("PENDING",null).rows.single{it.folderId==41L}
            check(queue.command(failed,NduCloudQueue.PublicationAction.RETRY))
            check(queue.publicationPage("ISSUES",null).rows.single{it.scope==scope}.folderId==42L)
            check(!queue.command(failed,NduCloudQueue.PublicationAction.CANCEL))
            val current=queue.nextBatchScoped(scope,10,true).single()
            check(current.destination=="/First"){"Retry revived a sibling destination"}
            fun displayed()=checkNotNull(queue.publication(failed.ledgerId))
            val before=displayed()
            check(queue.command(before,NduCloudQueue.PublicationAction.PAUSE))
            check(queue.publicationWork()==previous.copy(paused=previous.paused+1L,problems=previous.problems+1L))
            check(queue.command(displayed(),NduCloudQueue.PublicationAction.RESUME))
            check(!queue.isRunnable(current)&&!queue.command(before,NduCloudQueue.PublicationAction.PAUSE))
            val now=System.currentTimeMillis()
            val proof=NduRemoteReceipt("/First/Sample.png",7L,601L,"d".repeat(32),now,
                readbackSha256=sha,readbackAt=now)
            check(!queue.completed(current,proof))
            val fresh=queue.nextBatchScoped(scope,10,true).single()
            check(displayed().receiptValid&&displayed().state!="VERIFIED")
            check(queue.reverified(fresh,checkNotNull(queue.retainedPublication(fresh)),proof))
            check(displayed().state=="VERIFIED"&&displayed().receiptValid)
            val details=org.json.JSONObject().put("path",proof.path).put("size",proof.size).put("fs_id",proof.fsId)
                .put("server_mtime",1_800_000_000L).put("isdir",0).put("md5",proof.remoteMd5)
            fun selected()=com.asterion.nexus.NexusPublicationSelection.pin(displayed(),details)
            val saved=selected()
            check(saved.objectId==601L&&saved.md5==proof.remoteMd5)
            val opened=com.openlocal.office.core.FgTeraboxDocumentsProvider.uriForAccountSelection(scope,saved)
            check(com.openlocal.office.core.FgTeraboxDocumentsProvider.scopedFile(opened).scope==scope)
            val delayed=checkNotNull(com.openlocal.office.core.FgTeraboxDocumentsProvider.revisionForUri(opened))
            check(delayed.suffix()==saved.suffix()&&delayed.path==proof.path)
            delayed.requireDetails(details)
            details.put("fs_id",602L)
            check(runCatching{selected()}.isFailure)
            details.put("fs_id",601L).put("md5","e".repeat(32))
            check(runCatching{selected()}.isFailure)
            check(runCatching{delayed.requireDetails(details)}.isFailure)
            details.remove("md5")
            check(runCatching{delayed.requireDetails(details)}.isFailure)
            details.put("md5",proof.remoteMd5).remove("server_mtime")
            check(runCatching{selected()}.isFailure)
            val deadline=now+300_000L
            queue.failed(second,"Provider waiting",deadline)
            val other=queue.publicationPage("PENDING",null).rows.single{it.folderId==42L}
            check(!queue.command(other,NduCloudQueue.PublicationAction.RETRY))
            check(queue.command(other,NduCloudQueue.PublicationAction.PAUSE))
            check(queue.command(checkNotNull(queue.publication(other.ledgerId)),NduCloudQueue.PublicationAction.RESUME))
            check(queue.nextBatchScoped(scope,10,true).isEmpty())
            val start=checkNotNull(queue.sweep(NduCloudQueue.RecoveryKind.STAGING,scope){50L})
            val cursor=queue.advance(start,32L)
            check(runCatching{queue.advance(start,48L)}.isFailure)
            check(runCatching{queue.advance(cursor,51L)}.isFailure)
            val db=queue.writableDatabase
            db.beginTransactionNonExclusive()
            try{
                for(i in 1..530)db.execSQL("""INSERT INTO jobs(category,name,content_uri,account_scope,
                    obligation_key,state) VALUES('images',?,?,?,?,'CANCELLED')""",
                    arrayOf("History-$i.png",uri.toString(),scope,"row-$i"))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            // A completed copy and 530 later cancellations cannot mask or
            // inflate the one unfinished save represented on Home.
            check(queue.publicationWork().total==previous.total+1L)
            check(queue.publicationPage("OPEN",null,"Sample.png").rows.single{it.scope==scope}.folderId==42L)
            check(queue.publicationPage("OPEN",null,"History-").rows.none{it.scope==scope})
        }
        NduCloudQueue(context).use{queue->
            val retained=checkNotNull(queue.sweep(NduCloudQueue.RecoveryKind.STAGING,scope){error("Lost continuation")})
            check(retained.visited==32L&&retained.ceiling==50L)
            queue.finish(queue.advance(retained,50L))
            val next=checkNotNull(queue.sweep(NduCloudQueue.RecoveryKind.STAGING,scope){60L})
            check(next.visited==0L&&next.ceiling==60L&&next.run!=retained.run)
            check(runCatching{queue.finish(retained)}.isFailure)
            check(queue.publicationPage("CANCELLED",null,"History-500.png").rows.single().name=="History-500.png")
            check(queue.publicationPage("CANCELLED",null,"History-%.png").rows.isEmpty())
            val newest=queue.publicationPage("CANCELLED",null)
            val older=queue.publicationPage("CANCELLED",checkNotNull(newest.after))
            check(queue.publicationPage("CANCELLED",checkNotNull(older.before)).rows==newest.rows)
            val seen=mutableSetOf<Long>()
            var page=newest
            while(true){
                check(page.rows.size in 1..48)
                page.rows.forEach{check(seen.add(it.ledgerId))}
                val edge=page.after?:break
                page=queue.publicationPage("CANCELLED",edge)
            }
            check(seen.size==530)
            check(queue.nexusPublications().any{it.scope==scope&&it.state=="VERIFIED"})
        }
    }
    /** Private DB only: no scheduler, account request, provider or owner
     * preferences. Same SHA, same folder and even same name do not widen consent. */
    private fun confirmedPhoneOnly(context:IsolatedContext){
        val scope=UUID.randomUUID().toString()
        val other=UUID.randomUUID().toString()
        val uri=com.asterion.nexus.NexusLibraryProvider.uriFor(context,"d".repeat(64))
        val name="Only this.mp4"
        val epoch=NduSettings.policyEpoch(context)
        check(context.getSharedPreferences("nocturne_ndus_cloud",0).edit().putBoolean("enabled",false).commit())
        check(!NduSettings.enabled(context))
        NduCloudQueue(context).use{queue->
            queue.enqueueScoped("originals",name,uri,scope,"/Films",40L)
            queue.enqueueScoped("phone-upload",name,uri,scope,"/Other",41L)
            queue.enqueueScoped("phone-upload","Not this.mp4",uri,scope,"/Films",40L)
            queue.enqueueScoped("phone-upload",name,uri,other,"/Films",40L)
            check(queue.nextBatchScoped(scope,10,true,epoch).isEmpty())
            var reads=0
            check(runCatching{queue.approvePhoneUpload(scope,uri,name,"/Films",40L,epoch){
                if(++reads==2)throw SecurityException("Approval interrupted before commit")
            }}.exceptionOrNull() is SecurityException)
            check(!queue.approvedIntake(scope,uri,name,"/Films",40L,epoch))
            queue.approvePhoneUpload(scope,uri,name,"/Films",40L,epoch)
            check(queue.nextBatchScoped(scope,10,true,epoch).isEmpty())
            queue.enqueueScoped("phone-upload",name,uri,scope,"/Films",40L)
            check(runCatching{queue.approvePhoneUpload(scope,uri,name,"/Films",40L,epoch)}.isFailure)
            check(NduSettings.allowsPass(context,epoch)&&!NduSettings.enabled(context))
            val approved=queue.nextBatchScoped(scope,10,true,epoch).single()
            val first=checkNotNull(queue.phonePublication(uri.toString(),scope,name,40L))
            val wire=NduUploadWireMeter.Row(first.ledgerId,first.revision,epoch)
            check(queue.uploadWireRow(approved,epoch)==wire)
            check(queue.uploadWireRow(approved.copy(destinationFolderId=41L),epoch)==null)
            check(queue.uploadWireRow(approved.copy(editionLocation=(approved.editionLocation?:0L)+1L),epoch)==null)
            check(queue.observeTransfer(approved,epoch,NduCloudQueue.TransferPhase.ACCEPTED,7L,7L))
            val accepted=queue.transferPositions(listOf(first)).getValue(first.ledgerId)
            check(accepted.phase==NduCloudQueue.TransferPhase.ACCEPTED&&accepted.bytes==7L&&!first.receiptValid)
            check(queue.observeTransfer(approved,epoch,NduCloudQueue.TransferPhase.PARTS,3L,7L))
            // Observation writes must not invalidate a displayed control
            // or certify a receipt, even at the last byte.
            check(first==queue.publication(first.ledgerId)&&!first.receiptValid)
            check(queue.uploadWireRow(approved,epoch)==wire)
            check(!queue.observeTransfer(approved.copy(destinationFolderId=41L),epoch,NduCloudQueue.TransferPhase.PARTS,7L,7L))
        }
        NduCloudQueue(context).use{queue->
            val permitted=queue.nextBatchScoped(scope,10,true,epoch).single()
            val manualPass=NduCloudScheduler.Execution(context)
            check(manualPass.current(context)&&manualPass.oneOff==epoch)
            check(permitted.name==name&&permitted.category=="phone-upload"&&permitted.destinationFolderId==40L)
            check(queue.nextBatchScoped(other,10,true,epoch).isEmpty())
            check(queue.pendingScoped(scope,true,epoch)==1&&queue.pendingScoped(scope,true)==2)
            check(queue.waitingScoped(scope,true,epoch).dueAt==0L)
            check(queue.waitingScoped(other,true,epoch).dueAt==null)
            fun shown()=checkNotNull(queue.phonePublication(uri.toString(),scope,name,40L))
            val first=shown()
            val siblingBefore=checkNotNull(queue.phonePublication(uri.toString(),scope,name,41L))
            val position=queue.transferPositions(listOf(first,siblingBefore))
            check(position.keys==setOf(first.ledgerId)&&position.getValue(first.ledgerId).bytes==3L)
            check(first.oneOffEpoch==epoch&&queue.command(first,NduCloudQueue.PublicationAction.PAUSE))
            check(queue.uploadWireRow(permitted,epoch)==null)
            check(queue.waitingScoped(scope,true,epoch).dueAt==null)
            check(!queue.observeTransfer(permitted,epoch,NduCloudQueue.TransferPhase.FINAL,7L,7L))
            check(queue.transferPositions(listOf(first)).isEmpty())
            check(queue.transferPositions(listOf(shown()))==position)
            check(!queue.isRunnable(permitted,epoch)&&queue.nextBatchScoped(scope,10,true,epoch).isEmpty())
            check(queue.command(shown(),NduCloudQueue.PublicationAction.RESUME,epoch))
            check(!queue.isRunnable(permitted,epoch))
            val restarted=queue.nextBatchScoped(scope,10,true,epoch).single()
            check(queue.isRunnable(restarted,epoch))
            check(queue.uploadWireRow(permitted,epoch)==null)
            check(queue.uploadWireRow(restarted,epoch)==NduUploadWireMeter.Row(first.ledgerId,shown().revision,epoch))
            check(!queue.observeTransfer(permitted,epoch,NduCloudQueue.TransferPhase.PARTS,7L,7L))
            check(queue.observeTransfer(restarted,epoch,NduCloudQueue.TransferPhase.FINAL,7L,7L))
            check(!shown().receiptValid&&shown().state=="PENDING")
            // Model a settings revocation locally, never touch JobScheduler.
            check(context.getSharedPreferences("nocturne_ndus_cloud",0).edit()
                .putLong("publication-epoch",epoch+1).remove("confirmed-phone-wake").commit())
            check(!NduSettings.allowsPass(context,epoch))
            check(queue.uploadWireRow(restarted,epoch)==null)
            check(queue.nextBatchScoped(scope,10,true,epoch+1).isEmpty())
            check(queue.waitingScoped(scope,true,epoch+1).dueAt==null)
            check(queue.nextBatchScoped(scope,10,true,epoch).isEmpty()&&!queue.isRunnable(restarted))
            // Turning automatic saving back on revives ordinary obligations,
            // never a revoked direct upload, even one with the same SHA.
            val prefs=context.getSharedPreferences("nocturne_ndus_cloud",0)
            check(prefs.edit().putBoolean("enabled",true).commit())
            val automaticPass=NduCloudScheduler.Execution(context)
            check(!manualPass.current(context)&&automaticPass.current(context)&&automaticPass.oneOff==0L)
            check(queue.nextBatchScoped(scope,10,true).single().category=="originals")
            check(!queue.command(shown(),NduCloudQueue.PublicationAction.RETRY))
            check(!queue.command(shown(),NduCloudQueue.PublicationAction.RETRY,epoch))
            check(queue.command(shown(),NduCloudQueue.PublicationAction.RETRY,epoch+1))
            val current=queue.nextBatchScoped(scope,10,true).single{it.category=="phone-upload"}
            check(current.name==name&&current.destinationFolderId==40L&&queue.isRunnable(current))
            check(!queue.isRunnable(restarted))
            check(queue.nextBatchScoped(other,10,true).isEmpty())
            check(queue.command(shown(),NduCloudQueue.PublicationAction.PAUSE))
            check(prefs.edit().putLong("publication-epoch",epoch+2).commit())
            check(!automaticPass.current(context)&&NduCloudScheduler.Execution(context).current(context))
            check(queue.command(shown(),NduCloudQueue.PublicationAction.RESUME,epoch+2))
            val resumed=queue.nextBatchScoped(scope,10,true).single{it.category=="phone-upload"}
            check(!queue.isRunnable(current)&&queue.isRunnable(resumed))
            val now=System.currentTimeMillis()
            val proof=NduRemoteReceipt("/Films/$name",7L,701L,"e".repeat(32),now,
                readbackSha256="d".repeat(64),readbackAt=now)
            check(prefs.edit().putLong("publication-epoch",epoch+3).commit())
            check(!queue.completed(resumed,proof))
            check(shown().receiptValid&&shown().state=="VERIFY_PENDING")
            check(queue.nextBatchScoped(scope,10,true).single().category=="originals")
            check(prefs.edit().putBoolean("enabled",false).commit())
            check(queue.command(shown(),NduCloudQueue.PublicationAction.RETRY,epoch+3))
            val verify=queue.nextBatchScoped(scope,10,true,epoch+3).single()
            check(queue.reverified(verify,checkNotNull(queue.retainedPublication(verify)),proof))
            val verified=shown()
            check(verified.state=="VERIFIED"&&verified.receiptValid)
            check(queue.transferPositions(listOf(verified)).isEmpty())
            check(prefs.edit().putLong("publication-epoch",epoch+4).remove("confirmed-phone-wake").commit())
            check(!queue.renewPhoneCleanup(verified,epoch+3))
            check(queue.renewPhoneCleanup(verified,epoch+4))
            check(shown()==verified.copy(oneOffEpoch=epoch+4))
            check(queue.nextBatchScoped(scope,10,true,epoch+4).isEmpty())
            val sibling=checkNotNull(queue.phonePublication(uri.toString(),scope,name,41L))
            check(queue.command(sibling,NduCloudQueue.PublicationAction.CANCEL))
            check(queue.nextBatchScoped(scope,10,true,epoch+4).isEmpty())
        }
    }

    private fun heldTranslation(context:IsolatedContext){
        val uri=com.asterion.nexus.NexusLibraryProvider.uriFor(context,"1".repeat(64))
        val scope=UUID.randomUUID().toString()
        val name="English.epub"
        NduCloudQueue(context).use{queue->
            queue.enqueueScoped("books",name,uri,scope,"/Books",7L,91L)
            check(runCatching{queue.enqueueScoped("books",name,uri,scope,"/Books",7L,92L)}.isFailure)
            val first=queue.nextBatchScoped(scope,1,true).single()
            check(first.editionLocation==91L&&!queue.isRunnable(first.copy(editionLocation=92L)))
            var approved=true
            val lease=com.asterion.nexus.NexusCloudPublication.EditionLease(first){approved}
            check(lease.current(true))
            approved=false;check(!lease.current(true))
            approved=true;check(!lease.current(true))
            queue.holdEdition(first)
            check(queue.waitingScoped(scope,true).dueAt==null&&!queue.isRunnable(first))
        }
        NduCloudQueue(context).use{queue->
            queue.approvedBook(scope,uri.toString(),name,92L,true)
            check(queue.nextBatchScoped(scope,1,true).isEmpty())
            queue.approvedBook(scope,uri.toString(),name,91L,true)
            val restored=queue.nextBatchScoped(scope,1,true).single()
            check(restored.editionLocation==91L)
            queue.holdEdition(restored)
            val row=queue.publicationPage("PENDING",null).rows.single{it.scope==scope}
            check(queue.command(row,NduCloudQueue.PublicationAction.CANCEL))
            queue.approvedBook(scope,uri.toString(),name,91L,true)
            check(queue.nextBatchScoped(scope,1,true).isEmpty())
        }
    }

    private fun unicodeUploadHistory(context:IsolatedContext){
        val scope=UUID.randomUUID().toString()
        val uri=com.asterion.nexus.NexusLibraryProvider.uriFor(context,"f".repeat(64)).toString()
        // Legacy rows have no precomputed key. Interleaved decoys force
        // literal matching before both limits and before/after edge checks.
        NduCloudQueue(context).use{queue->
            val db=queue.writableDatabase
            db.beginTransactionNonExclusive()
            try{
                for(i in 0 until 210){
                    val name=when(i%4){
                        0->"Ｅ\u0301ＴÉ%_ΘΕΟΣ-$i.cbz"
                        2->"été%_θεος-$i.cbz"
                        else->"étéXXθεος-$i.cbz"
                    }
                    db.execSQL("""INSERT INTO jobs(category,name,content_uri,account_scope,
                        obligation_key,state) VALUES('comics',?,?,?,?,'CANCELLED')""",
                        arrayOf(name,uri,scope,"unicode-$i"))
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        NduCloudQueue(context).use{queue->
            val query="E\u0301té%_ΘΕΟΣ"
            fun page(edge:NduCloudQueue.PublicationEdge?)=queue.publicationPage("CANCELLED",edge,query)
            val newest=page(null)
            val middle=page(checkNotNull(newest.after))
            val oldest=page(checkNotNull(middle.after))
            check(newest.rows.size==48&&middle.rows.size==48&&oldest.rows.size==9)
            check(newest.before==null&&oldest.after==null&&page(checkNotNull(middle.before))==newest)
            val rows=newest.rows+middle.rows+oldest.rows
            check(rows.map{it.ledgerId}.distinct().size==105&&rows.all{it.scope==scope&&it.name.contains("%_")})
            check(rows.last().name=="Ｅ\u0301ＴÉ%_ΘΕΟΣ-0.cbz")
            check(queue.publicationPage("PENDING",null,query).rows.isEmpty())
            val cancelled=android.os.CancellationSignal().apply{cancel()}
            check(runCatching{queue.publicationPage(null,null,query,cancelled)}.exceptionOrNull() is android.os.OperationCanceledException)
        }
    }

    private fun comicSelection(context:IsolatedContext){
        ChapterQueue(context).use{queue->
            val address="https://toonily.com/serie/isolated-neutral-title/"
            check(queue.enqueue(address,"Example"))
            check(!checkNotNull(queue.next()).syncEnabled)
            val initial=checkNotNull(queue.claimNext())
            check(initial.edition?.startsWith("comic-selection:")==true)
            val originalRequest=queue.listForDownloads(listOf("working"),1).single()
            queue.setSync(initial.id,false)
            // A manual archive is not a grant for recurring acquisition,
            // and revoking a watch does not steal this manual request.
            check(queue.stillWorking(initial))
            queue.writableDatabase.execSQL("""UPDATE tasks SET state='done',last_check=0,
                saved_uri='content://example.invalid/retained' WHERE id=?""",arrayOf(initial.id))
            check(queue.refreshDue()==0)
            queue.setSync(initial.id,true)
            check(queue.refreshDue()==1)
            val automatic=checkNotNull(queue.claimNext())
            check(automatic.edition!=null&&automatic.edition!=initial.edition)
            queue.pause(automatic.id,originalRequest)
            check(queue.stillWorking(automatic))
            queue.setSync(automatic.id,false)
            check(!queue.stillWorking(automatic)&&!queue.setProgress(automatic,88))
            check(queue.next()==null&&queue.refreshDue()==0)
            queue.retry(automatic.id)
            val manual=checkNotNull(queue.claimNext())
            check(manual.lease!=automatic.lease&&manual.edition==automatic.edition&&queue.stillWorking(manual))
            check(!queue.dismiss(manual.id,originalRequest))
            queue.pause(manual.id)
            check(queue.dismiss(manual.id))
            queue.retry(manual.id)
            check(queue.next()==null&&queue.refreshDue()==0)
        }
    }
    private fun directProjection(context:IsolatedContext){
        val root=java.util.UUID.randomUUID()
        com.asterion.videoflow.DirectTransferIndex(context).use{index->
            index.offer(root,root,8L,"Neutral",null,publication=true)
            check(index.pending(root)&&index.exact(root)==null)
            check(runCatching{index.offer(java.util.UUID.randomUUID(),root,9L,"Other",null)}.isFailure)
            val sql=index.writableDatabase
            sql.execSQL("UPDATE attempts SET listed=1,phase='ACTIVE',selection_unit='Page 2 of 7' WHERE job=?",arrayOf(root.toString()))
            val sample=com.asterion.videoflow.DirectTransferIndex.Seen(40L,90L,"Page 2 of 7")
            index.lastObservation(root,root,sample)
            val receiving=checkNotNull(index.exact(root))
            check(receiving.publication==true&&receiving.unit=="Page 2 of 7"&&receiving.seen==null)
            sql.execSQL("UPDATE attempts SET finished=1,phase='FAILED',selection_unit=NULL WHERE job=?",arrayOf(root.toString()))
            val retry=java.util.UUID.randomUUID()
            index.offer(retry,root,9L,"Neutral",root)
            index.lastObservation(root,root,sample.copy(bytes=85L))
            check(index.pending(root)&&index.exact(root)?.phase=="FAILED"&&index.exact(retry)==null)
            check(index.exact(root)?.seen==sample)
            index.abandon(retry)
            check(!index.pending(root)&&index.exact(root)!=null)
            for(n in 1..80){
                val id=java.util.UUID.randomUUID()
                sql.execSQL("""INSERT INTO attempts(job,root,stamp,offered,name,listed,phase,finished)
                    VALUES(?,?,8,1,?,1,'DONE',1)""",arrayOf(id.toString(),id.toString(),"Neutral $n"))
            }
        }
        com.asterion.videoflow.DirectTransferIndex(context).use{index->
            val first=index.retainedPage(null,null)
            val second=index.retainedPage(null,checkNotNull(first.after))
            val third=index.retainedPage(null,checkNotNull(second.after))
            check(third.after==null)
            check((first.rows+second.rows+third.rows).map{it.root}.toSet().size==81)
            check(index.retainedPage(null,checkNotNull(third.before)).rows==second.rows)
            val failed=index.retainedPage("FAILED",null).rows.single()
            check(failed.root==root&&failed.publication==true&&failed.unit==null)
            check(failed.seen==com.asterion.videoflow.DirectTransferIndex.Seen(40L,90L,"Page 2 of 7"))
            check(!failed.receiving&&failed.received==-1L)
            check(index.retainedPage("DONE",null).rows.all{it.publication==null})
            val controls=com.asterion.videoflow.DirectTransferControl
            val candidates=List(38){n->
                val id=UUID.randomUUID()
                index.offer(id,id,100L+n,"Power fixture $n",null,publication=false)
                if(n!=0)controls.retain(context,id,id,"neutral")
                index.writableDatabase.execSQL("UPDATE attempts SET listed=1,phase='QUEUED' WHERE job=?",arrayOf(id.toString()))
                id
            }
            controls.pause(context,candidates[1])
            controls.markSourceWait(context,candidates[2],true)
            index.offer(UUID.randomUUID(),candidates[3],500L,"Unconfirmed successor",candidates[3])
            val observed=mutableListOf<UUID>()
            index.wakeCandidates({true}){observed+=it.id}
            check(observed==candidates.drop(4))
            var switchedOff=false
            index.wakeCandidates({!switchedOff}){check(!switchedOff);switchedOff=true}
            check(switchedOff)
        }
    }
    /** Isolated synthetic provider responses only. No account lookup,
     * provider network activity or background continuation. */
    private fun watchEligibility(context:IsolatedContext){
        SourceIndexDb(context).use{db->
            val blocked="See https%253A%252F%252Fexample.invalid%252Fprivate"
            val ordinary="public catalogue test"
            val now=System.currentTimeMillis()
            check(!AsterionSearchHub.watchable(blocked))
            db.writableDatabase.execSQL("INSERT INTO discovery_seeds(mode,term,due,watch_id) VALUES(0,?,0,?)",
                arrayOf(blocked,"legacy-watch"))
            check(db.watchDelay(now)==null)
            check(db.dueDiscoverySeeds(listOf(0),1,true).isEmpty())
            db.watchSearch(ordinary,setOf(0))
            check(checkNotNull(db.watchDelay(now))>=6L*60*60*1000)
            db.writableDatabase.execSQL("UPDATE discovery_seeds SET due=1 WHERE term=?",arrayOf(ordinary))
            check(db.dueDiscoverySeeds(listOf(0),1).single().term==ordinary)
            check(db.dueDiscoverySeeds(listOf(0),1,true).single().term==ordinary)
            db.unwatch(listOf(db.watchPage(0).single{it.term==blocked}))
            check(db.watches(blocked).isEmpty())
            db.unwatch(db.watches(ordinary))
        }
    }

    private fun publicSearchReceipts(context:IsolatedContext){
        val query="Public selection"
        val id=NexusPublicSearchJournal.newSession(context,query,0).id
        val mode=File(context.noBackupFilesDir,"nexus-public-search/$id/mode-0")
        val signed="https://publisher.example/show?signature=temporary"
        fun response(page:Int)=org.json.JSONObject().put("query",query).put("mode",0)
            .put("page",page).put("searched",1).put("has_more",true)
            .put("items",org.json.JSONArray().put(org.json.JSONObject().put("url",signed)))
        fun request(page:Int)=NexusPublicSearchJournal.request(context,id,query,0,page){engine->
            val first=checkNotNull(engine.cursor.first("web",page))
            check(first==1L+10L*page)
            response(page).put(SearchIndexCursor.FIELD,
                SearchIndexCursor.encode(mapOf("web" to SearchIndexStep(first,first+10L))))
        }
        check(runCatching{request(1)}.isFailure)
        request(0)
        val first=File(mode,"page-0.json")
        check(!first.readText().contains("temporary"))
        request(1)
        request(1) // repeat the observed second ordinal, never jump ahead to a third
        check(runCatching{
            NexusPublicSearchJournal.request(context,id,query,0,0){error("Synthetic failed retry")}
        }.isFailure)
        val rows=mutableListOf<NexusPublicSearchJournal.Page>()
        NexusPublicSearchJournal.replay(context,id,query,0){rows.add(it)}
        check(rows.map{it.number}==listOf(0,1))
        val failed=rows.first()
        check(failed.state=="FAILED"&&failed.order>rows.last().order&&failed.responseOrder<rows.last().responseOrder)
        check(checkNotNull(failed.response).getJSONArray("items").getJSONObject(0).getString("url")==signed)
        // Even a complete encrypted response from a different page is not
        // the authority to advance. No recovery request is made automatically.
        first.copyTo(File(mode,"page-1.json"),overwrite=true)
        check(runCatching{NexusPublicSearchJournal.replay(context,id,query,0){}}.isFailure)
    }

    private fun galleryShortResume(context:IsolatedContext){
        val address="https://publisher.example/file.png"
        val media=com.azrael.galleryflow.MediaRef(com.azrael.galleryflow.SourceId.ADAPTIVE,
            "original","page",0,address,address,address,"image/png",com.azrael.galleryflow.MediaKind.IMAGE,
            expectedOriginalBytes=88L,observedTag="\"page-v1\"")
        val pin=GalleryRangePin(0,88,"\"page-v1\"",GalleryRangePolicy.hash(address))
        val first="retained".toByteArray()
        val next=" suffix".toByteArray()
        fun sha(input:ByteArray)=java.security.MessageDigest.getInstance("SHA-256").digest(input)
        fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it)}
        GalleryTransferJournal.open(context,media).use{journal->
            journal.payload.outputStream().use{it.write(first);it.fd.sync()}
            journal.checkpoint(pin,emptyList(),first.size.toLong(),hex(sha(first)))
            journal.payload.appendBytes("unconfirmed".toByteArray())
        }
        GalleryTransferJournal.open(context,media).use{journal->
            val saved=checkNotNull(journal.partial{})
            val html="<html>Sign in</html>".toByteArray().inputStream().buffered()
            check(runCatching{GalleryRangePolicy.replacementPrefix(html,-1L,media.kind,null){}}.isFailure)
            check(runCatching{GalleryRangePolicy.requireSpace(1L,saved.pin.total,saved.pin.offset)}.isFailure)
            journal.discardUncommitted()
        }
        GalleryTransferJournal.open(context,media).use{journal->
            val saved=checkNotNull(journal.partial{})
            check(saved.pin.offset==first.size.toLong()&&saved.tailBytes==saved.pin.offset)
            check(saved.prefix.copyOf(first.size).contentEquals(first))
            check(journal.payload.readBytes().contentEquals(first))
            saved.digest.update(next);saved.tailDigest.update(next)
            val extended=saved.tailDigest.digest()
            check(extended.contentEquals(sha(first+next))&&extended.contentEquals(saved.digest.digest()))
            java.io.FileOutputStream(journal.payload,true).use{it.write(next);it.fd.sync()}
            journal.checkpoint(saved.pin,saved.chunks,(first.size+next.size).toLong(),hex(extended))
        }
        GalleryTransferJournal.open(context,media).use{journal->
            check(checkNotNull(journal.partial{}).pin.offset==(first.size+next.size).toLong())
            java.io.RandomAccessFile(journal.payload,"rw").use{it.write(0)}
            check(journal.partial{}==null&&!journal.payload.exists())
        }
    }

    private fun selectedAttemptRecovery(context:IsolatedContext){
        val ticket=UUID.randomUUID()
        val target=File(context.noBackupFilesDir,"nexus-selected-originals/$ticket.selection")
        val pool=java.util.concurrent.Executors.newSingleThreadExecutor()
        val seconds=java.util.concurrent.TimeUnit.SECONDS
        try{
            val after=SelectedPageTransfer.withSelection(context,ticket,{false}){
                // WorkManager may already have admitted the successor. A
                // cancelled waiter leaves the first writer's choice alone.
                val stopped=pool.submit<Boolean>{
                    try{SelectedPageTransfer.withSelection(context,ticket,{true}){false}}
                    catch(_:java.io.InterruptedIOException){true}
                }
                check(stopped.get(5,seconds))
                val waiting=java.util.concurrent.CountDownLatch(1)
                val retry=pool.submit<String>{
                    SelectedPageTransfer.withSelection(context,ticket,{waiting.countDown();false}){
                        target.readText()
                    }
                }
                check(waiting.await(5,seconds)&&!retry.isDone)
                check(target.parentFile!!.let{it.isDirectory||it.mkdirs()})
                target.writeText("one sealed choice")
                retry
            }
            check(after.get(5,seconds)=="one sealed choice")
            SelectedPageTransfer.releaseSelection(context,ticket,waitForWriter=true)
            check(!target.exists())
        }finally{pool.shutdownNow();pool.awaitTermination(5,seconds)}
    }

    private fun missingVideoEvidence(context:IsolatedContext){
        com.asterion.videoflow.VideoDb(context).use{db->
            val denied="content://unavailable.example/opaque/99"
            val missing=android.net.Uri.fromFile(context.getDatabasePath("absent-source.mp4")).toString()
            val kept=context.getDatabasePath("kept-source.mp4").apply{writeBytes(byteArrayOf(1,2,3))}
            val local=android.net.Uri.fromFile(kept).toString()
            for((i,uri) in listOf(denied,missing,local).withIndex()){
                db.writableDatabase.execSQL("""INSERT INTO videos(url,title,state,saved_uri,lease,updated)
                    VALUES(?,'Neutral evidence','done',?,10,999)""",
                    arrayOf("https://example.org/receipt/$i.mp4",uri))
            }
            val rows=db.listVideos().filter{it.title=="Neutral evidence"}.associateBy{it.savedUri}
            val uncertain=rows.getValue(denied)
            check(db.savedEvidence(uncertain)==com.asterion.videoflow.SavedVideoEvidence.UNAVAILABLE)
            check(!db.retryMissingSaved(uncertain)&&!db.acknowledgeMissingSaved(uncertain.id,uncertain))
            check(db.savedEvidence(rows.getValue(missing))==com.asterion.videoflow.SavedVideoEvidence.MISSING)
            check(db.savedEvidence(rows.getValue(local))==com.asterion.videoflow.SavedVideoEvidence.ON_DEVICE)
            check(db.missingSavedCount()==1&&db.acknowledgeAllMissingSaved()==1)
            check(db.missingSavedCount()==0&&kept.length()==3L)
            check(db.listVideos().any{it.savedUri==denied&&it.status=="done"})
        }
    }
    private fun savedReceiptRecovery(context:IsolatedContext){
        val registry=com.asterion.nexus.NexusRegistry(context)
        val source="https://example.org/saved-video-receipt.mp4"
        val data="synthetic original".toByteArray()
        val item=registry.ingestForPublication(data.inputStream(),"exact.mp4","video/mp4",
            "downloader/videos","device",source,data.size.toLong(),null)
        val uri=com.asterion.nexus.NexusLibraryProvider.uriFor(context,item.sha256)
        val original=registry.original(item)
        val first=UUID.randomUUID().toString()
        val second=UUID.randomUUID().toString()
        com.asterion.videoflow.VideoDb(context).use{db->
            db.writableDatabase.execSQL("INSERT INTO videos(url,title,state,saved_uri,lease,updated) VALUES(?,'Saved proof fixture','done',?,20,100)",
                arrayOf(source,uri.toString()))
            val row=db.listVideos().single{it.url==source}
            check(db.savedEvidence(row)==com.asterion.videoflow.SavedVideoEvidence.ON_DEVICE)
            // Same digest, two independent donors. The old gallery summary
            // collapsed these by URI and opened whichever alias won.
            val publisher=com.azrael.galleryflow.SourceId.COSPLAYTELE
            val album="saved-video-album"
            val origin=publisher.wireName+":"+album+":clip"
            val copy=registry.ingestForPublication(data.inputStream(),"clip.mp4","video/mp4",
                "downloader/kyora","device",origin,data.size.toLong(),null)
            check(copy.sha256==item.sha256&&copy.locationId!=item.locationId)
            com.azrael.galleryflow.GalleryDb(context).use{gallery->
                gallery.writableDatabase.execSQL("INSERT INTO galleries(source,gallery_id,entity_id,canonical_url,title) "+
                    "VALUES(?,?,'owner',?,'Video sample')",arrayOf(publisher.wireName,album,source))
                gallery.writableDatabase.execSQL("INSERT INTO media(source,gallery_id,media_id,entity_id,media_index,url,"+
                    "content_uri,filename,mime_type,bytes,sha256,state,updated_at) "+
                    "VALUES(?,?,'clip','owner',1,?,?,'clip.mp4','video/mp4',?,?,'complete',100)",
                    arrayOf(publisher.wireName,album,source,uri.toString(),data.size.toLong(),copy.sha256))
            }
            fun related()=com.azrael.galleryflow.GalleryArchive.relatedVideos(context,publisher,album,null)
            val entries=related().rows
            check(entries.size==2&&entries.all{it.localChooser})
            val galleryClip=entries.single{it.title=="clip.mp4"}
            val article=entries.single{it.key.startsWith("article:")}
            check(galleryClip.current(context).local?.uri?.getQueryParameter("location")==copy.locationId.toString())
            check(article.current(context).local?.uri?.getQueryParameter("location")==item.locationId.toString())
            db.writableDatabase.execSQL("UPDATE videos SET lease=lease+1 WHERE id=?",arrayOf(row.id))
            check(runCatching{article.current(context)}.exceptionOrNull() is com.asterion.nexus.NexusSavedOriginal.Changed)
            check(galleryClip.current(context).openable)
            db.writableDatabase.execSQL("UPDATE videos SET lease=? WHERE id=?",arrayOf(row.lease,row.id))
            // Fixture removes only its private synthetic bytes. A pending
            // or ambiguous old saving row is never eligible for reacquisition.
            check(original.delete())
            check(runCatching{galleryClip.current(context)}.exceptionOrNull() is com.asterion.nexus.NexusSavedOriginal.Changed)
            check(related().rows.none{it.localChooser||it.observed.openable})
            NduCloudQueue(context).use{queue->
                queue.enqueueScoped("videos",item.displayName,uri,first,"/Videos")
                check(db.savedEvidence(row)==com.asterion.videoflow.SavedVideoEvidence.PENDING)
                queue.enqueueScoped("videos",item.displayName,uri,second,"/Videos")
                check(db.savedEvidence(row)==com.asterion.videoflow.SavedVideoEvidence.UNAVAILABLE)
                check(queue.savedOriginalPublication(uri.toString(),first,"videos",item.displayName,"/Videos",null)?.scope==first)
                check(queue.savedOriginalPublication(uri.toString(),first,"videos",item.displayName,"/Different",null)==null)
            }
            check(!db.retryMissingSaved(row)&&!db.acknowledgeMissingSaved(row.id,row))
            check(db.listVideos().single{it.url==source}.status=="done")
        }
    }
    /** Synthetic app-private originals only. An inaccessible owner with
     * the same SHA as a readable neighbour remains a separate held tile. */
    private fun galleryReceiptRecovery(context:IsolatedContext){
        val registry=com.asterion.nexus.NexusRegistry(context)
        val publisher=com.azrael.galleryflow.SourceId.COSPLAYTELE
        val album="image-archive-review"
        val data="synthetic gallery bytes".toByteArray()
        val item=registry.ingestForPublication(data.inputStream(),"art.png","image/png",
            "downloader/kyora","device",publisher.wireName+":"+album+":first",data.size.toLong(),null)
        val oldUri=com.asterion.nexus.NexusLibraryProvider.uriFor(context,item.sha256)
        fun page()=com.azrael.galleryflow.GalleryArchive.page(context,publisher,album,null)
        com.azrael.galleryflow.GalleryDb(context).use{db->
            db.writableDatabase.execSQL("INSERT INTO entities(source,entity_id,display_name,canonical_url,kind) "+
                "VALUES(?,'archive','Saved archive','https://example.org/','site')",arrayOf(publisher.wireName))
            db.writableDatabase.execSQL("INSERT INTO galleries(source,gallery_id,entity_id,canonical_url,title,state) "+
                "VALUES(?,?,'archive','https://example.org/album','Archive (2 photos)','retrying')",arrayOf(publisher.wireName,album))
            val unsaved=db.galleryCards("archive",1,publisher).single()
            check(!unsaved.hasReceipt&&db.retryAddress(unsaved)=="https://example.org/album")
            for(media in listOf("first","second","cancelled")){
                val state=when(media){"first"->"retrying";"second"->"complete";else->"cancelled"}
                db.writableDatabase.execSQL("INSERT INTO media(source,gallery_id,media_id,entity_id,media_index,url,"+
                    "content_uri,filename,mime_type,bytes,sha256,state,updated_at) "+
                    "VALUES(?,?,?,'archive',1,'https://example.org/archived',?,?,'image/png',?,?,?,121)",
                    arrayOf(publisher.wireName,album,media,oldUri.toString(),if(media=="first")"art.png" else "copy.png",
                        data.size.toLong(),item.sha256,state))
            }
            check(db.retryAddress(unsaved)==null)
            val saved=db.galleryCards("archive",1,publisher).single()
            check(saved.hasReceipt&&saved.previewUrl==null&&saved.firstUrl=="https://example.org/archived")
            check(saved.firstUri!=oldUri.toString())
            val locator=android.net.Uri.parse(checkNotNull(saved.firstUri))
            check(locator.getQueryParameter("location")==item.locationId.toString()&&locator.getQueryParameter("localReceipt")=="1")
            check(db.latestSelectedGalleries().single{it.second.galleryId==album}.second==saved)
            check(db.retryAddress(saved)=="https://example.org/album")
            db.writableDatabase.execSQL("UPDATE galleries SET canonical_url='https://example.org/changed' "+
                "WHERE source=? AND gallery_id=?",arrayOf(publisher.wireName,album))
            check(db.retryAddress(saved)==null)
        }
        val shown=page().rows
        check(shown.size==2&&shown.map{it.key}.distinct().size==2)
        check(shown.all{it.image().uri==android.net.Uri.EMPTY&&!it.key.contains("content:")})
        val accepted=shown.first()
        val held=shown.last()
        check(accepted.current(context).local?.uri?.getQueryParameter("localReceipt")=="1")
        check(!held.current(context).openable&&!held.localChooser)
        check(page().rows.map{it.key}==shown.map{it.key})
        // A route that later appears must not authorize an earlier click.
        val sibling=registry.ingestForPublication(data.inputStream(),"copy.png","image/png",
            "downloader/kyora","device",publisher.wireName+":"+album+":second",data.size.toLong(),null)
        check(runCatching{held.current(context)}.exceptionOrNull() is com.asterion.nexus.NexusSavedOriginal.Changed)
        val fresh=page().rows
        check(fresh.first().key==accepted.key&&fresh.last().key!=held.key)
        check(fresh.last().current(context).local?.uri?.getQueryParameter("location")==sibling.locationId.toString())
        com.azrael.galleryflow.GalleryDb(context).use{db->
            db.readableDatabase.rawQuery("SELECT state,content_uri FROM media WHERE gallery_id=? AND media_id='first'",
                arrayOf(album)).use{c->check(c.moveToFirst()&&c.getString(0)=="retrying"&&c.getString(1)==oldUri.toString())}
        }
    }
    private fun episodeQueue(context:IsolatedContext){
        val watch="https://example.org/catalog"
        SiteControls.recurring(context,watch,true,false)
        com.asterion.videoflow.VideoDb(context).use{db->
            val sql=db.writableDatabase
            sql.execSQL("INSERT INTO watches(address,label,revision) VALUES(?,'Neutral',hex(randomblob(16)))",arrayOf(watch))
            val watchId=android.database.DatabaseUtils.longForQuery(sql,"SELECT id FROM watches WHERE address=?",arrayOf(watch))
            // Pre-index rows deliberately arrive in the wrong episode order.
            for(n in listOf(7,3)){
                sql.execSQL("""INSERT INTO videos(url,title,watch_id,request_origin,state,updated)
                     VALUES(?,?,?,'test-watch','queued',?)""",
                     arrayOf("$watch/$n.mp4","Neutral series S01E0$n",watchId,20L-n))
            }
            val first=checkNotNull(db.claimNext())
            check(first.url=="$watch/3.mp4")
            check(db.next()==null)
            check(db.pause(first.id))
            val second=checkNotNull(db.claimNext())
            check(second.url=="$watch/7.mp4")
            db.removeWatch(watchId)
            check(!db.ownsClaim(second.id,second.lease))
            check(db.next()==null)
        }
    }
    private fun selectedQueues(context:IsolatedContext){
        val paused="https://example.org/gallery/first"
        val active="https://example.org/gallery/second"
        SourceIndexDb(context).use{db->
            for(source in listOf(paused,active))db.add(source,"Neutral","ARTWORK")
            SiteControls.recurring(context,active,true,false)
            SiteControls.recurring(context,paused,false,false)
            val requests=context.getSharedPreferences("nexus_pending_source_checks_v1",Context.MODE_PRIVATE)
            check(requests.edit().putLong(active,21L).putLong("stamp:"+active,21L)
                .putLong("due:"+active,3000L).putLong(paused,20L).commit())
            check(!SourceIndex.stopCatalogue(context,active,20L))
            check(SourceIndex.catalogueRequest(context,active)==21L)
            check(SourceIndex.stopCatalogue(context,active,21L))
            check(!requests.contains("due:"+active)&&SourceIndex.catalogueRequest(context,active)==null)
            check(SourceIndex.catalogueRequest(context,paused)==20L&&SiteControls.sync(context,active))
            check(SourceIndex.stopCatalogue(context,paused,20L))
            val selected=checkNotNull(db.exactSource(active))
            db.failure(active,"old worker",selected.copy(historyEpoch=selected.historyEpoch+1))
            check(db.exactSource(active)?.error==null)
            val feed="https://example.org/catalogue"
            db.add(feed,"Catalogue","BOOKS")
            val site=checkNotNull(db.exactSource(feed))
            val cards=listOf(IndexedItem("$feed/1","One",null,feed,"BOOKS","post",1L,false))
            val step=SourceIndexDb.AdaptiveHistoryStep(site.historyEpoch,feed,null)
            check(db.commitListingPage(site,cards,step,false,blocked=true){true})
            val stopped=checkNotNull(db.exactSource(feed))
            check(!stopped.historyComplete&&stopped.cursor==null&&stopped.discovered==1&&
                stopped.error==SourceIndexParser.UNVERIFIED_CONTINUATION&&!db.visitedListing(feed,feed))
            val next="$feed?after=second"
            check(db.commitListingPage(stopped,cards,step.copy(next=next),false){true})
            val recovered=checkNotNull(db.exactSource(feed))
            check(recovered.cursor==next&&recovered.error==null&&recovered.discovered==1&&db.visitedListing(feed,feed))
            val fresh="$feed?after=third"
            val continuation=step.copy(current=next,next=fresh)
            check(runCatching{db.commitListingPage(recovered,cards,continuation,false){true}}.isFailure)
            check(checkNotNull(db.exactSource(feed)).cursor==next&&!db.visitedListing(feed,next))
            val overlap=cards+cards.single().copy(url="$feed/2")
            check(db.commitListingPage(recovered,overlap,continuation,false){true})
            val terminal=checkNotNull(db.exactSource(feed))
            check(terminal.cursor==fresh&&terminal.discovered==2)
            check(db.commitListingPage(terminal,overlap.reversed(),step.copy(current=fresh,explicitEnd=true),false){true})
            check(checkNotNull(db.exactSource(feed)).historyComplete)
            db.reset(feed)
            val typed=checkNotNull(db.exactSource(feed))
            val apiStep=SourceIndexDb.AdaptiveHistoryStep(typed.historyEpoch,feed,next,verifiedJson=true)
            check(db.commitListingPage(typed,cards,apiStep,false){true})
            check(db.commitListingPage(typed,cards,apiStep.copy(current=next,next=null),false){true})
            check(checkNotNull(db.exactSource(feed)).historyComplete)
            SiteControls.recurring(context,feed,false,false)
            val sql=db.writableDatabase
            sql.beginTransaction()
            try{
                repeat(140){i->
                    for(kind in listOf("original","post"))
                        sql.execSQL("""INSERT INTO entries(url,source,title,area,kind,discovered_at)
                            VALUES(?,?,'Neutral','ARTWORK',?,?)""",
                            arrayOf("$paused/$kind/$i",paused,kind,i))
                }
                sql.setTransactionSuccessful()
            }finally{sql.endTransaction()}
            val original=IndexedItem("$active/art.png","Neutral",null,active,"ARTWORK","original",200L,false)
            val detail=original.copy(url="$active/details",kind="post")
            db.upsert(original);db.upsert(detail)
            check(db.pendingDirect(1).single().url==original.url)
            check(db.pendingDetails(1).single().url==detail.url)
            val old=checkNotNull(db.claimDirect(original))
            check(db.pendingDirect(1).isEmpty()&&db.nextDirectRetryMs()!=null)
            check(db.releaseDirect(old))
            val current=checkNotNull(db.claimDirect(original))
            check(!db.releaseDirect(old)&&!db.markQueued(old)&&db.owns(current,false))
            db.defer(current)
            check(db.pendingDirect(1).isEmpty()&&db.pendingForSource(active,false,1).isEmpty())
            SiteControls.recurring(context,active,false,true)
            check(db.hasPendingDetails()&&db.nextDirectRetryMs()==null)
            SiteControls.recurring(context,active,false,false)
            check(!db.hasPendingDetails())
        }
    }
    private fun attachmentClaims(context:IsolatedContext){
        val address="https://example.org/data/neutral.png"
        val first=UUID.randomUUID()
        val next=UUID.randomUUID()
        CrossSourceDedup(context).use{claims->
            check(claims.offerWorker(address,first))
            check(!claims.alreadyHandled(address))
            check(!claims.offerWorker(address,next))
            check(!claims.acceptWorker(address,next))
            check(claims.acceptWorker(address,first))
            check(claims.alreadyHandled(address))
            check(!claims.abandonOffer(address,first))
            check(runCatching{claims.attach(address,901L)}.isFailure)
            claims.release(address)
        }
        CrossSourceDedup(context).use{claims->
            check(claims.claim(address)?.worker==first)
            claims.dismissWorker(first)
            check(claims.alreadyHandled(address)&&!claims.completeWorker(address,first))
            check(claims.requestDismissed(address))
            check(claims.offerWorker(address,next))
            check(!claims.completeWorker(address,first))
            check(claims.acceptWorker(address,next)&&claims.completeWorker(address,next))
            claims.dismissWorker(next)
            check(!claims.requestDismissed(address))
            check(claims.claim(address)?.state=="complete")
        }
    }
    private fun creatorTransfers(context:IsolatedContext){
        val creator=ArchiveCreator(CreatorArchiveHost.KEMONO,"patreon","123","Neutral")
        val other=creator.copy(id="124")
        val ticket=UUID.randomUUID().toString()
        val first=com.asterion.videoflow.VideoDb(context).use{videos->
            val live=CreatorTransferGrant.issue(videos,creator,false,null)
            val history=CreatorTransferGrant.issue(videos,creator,true,null)
            val manual=CreatorTransferGrant.issue(videos,creator,true,ticket)
            val sibling=CreatorTransferGrant.issue(videos,other,false,null)
            check(listOf(live,history,manual,sibling).distinct().size==4)
            check(!videos.allowed("archive:00")&&!videos.allowed("archive"))
            check(CreatorTransferGrant.state(videos,live,other)==CreatorTransferGrant.State.RETIRED)
            val db=videos.writableDatabase
            for(origin in listOf(live,history,manual,sibling,"user")){
                db.execSQL("INSERT INTO videos(url,title,state,request_origin,lease) VALUES(?,?,'running',?,7)",
                    arrayOf("https://example.invalid/"+origin,"Neutral",origin))
            }
            CreatorTransferGrant.set(videos,creator,false,false)
            check(!videos.allowed(live)&&videos.allowed(history)&&videos.allowed(sibling)&&videos.allowed(manual))
            check(runCatching{CreatorTransferGrant.issue(videos,creator,false,null)}.isFailure)
            db.rawQuery("SELECT request_origin,state,lease FROM videos WHERE title='Neutral'",null).use{c->
                while(c.moveToNext())if(c.getString(0)==live){
                    check(c.getString(1)=="paused"&&c.getLong(2)>7L)
                }else check(c.getString(1)=="running"&&c.getLong(2)==7L)
            }
            CreatorTransferGrant.stop(videos,creator,ticket)
            check(!videos.allowed(manual)&&videos.allowed(history))
            live
        }
        com.asterion.videoflow.VideoDb(context).use{videos->
            check(!videos.allowed(first))
            CreatorTransferGrant.set(videos,creator,false,true)
            check(videos.allowed(first))
            CreatorTransferGrant.retire(videos,creator)
            check(!videos.allowed(first))
            val replacement=CreatorTransferGrant.issue(videos,creator,false,null)
            check(first!=replacement&&videos.allowed(replacement)&&!videos.allowed(first))
        }
    }
    private fun monitoredSources(context:IsolatedContext){
        com.asterion.videoflow.VideoDb(context).use{db->
            val sql=db.writableDatabase
            // Reproduce legacy defaults in an isolated DB, before the first
            // ordinary watch. No access to a publisher or live transfer.
            val photos=AlohaSources.all.filter{it.name in setOf("ErosBerry","GirlsTop","PornPics")}
            check(photos.size==3)
            sql.beginTransaction()
            try{
                photos.forEachIndexed{i,site->
                    sql.execSQL("INSERT INTO watches(address,label,enabled,last_check,cursor,revision) VALUES(?,?,?,?,?,hex(randomblob(16)))",
                        arrayOf(site.url,"Neutral $i",i%2,42,"saved-$i"))
                }
                repeat(261){index->sql.execSQL("INSERT INTO watches(address,label,revision) VALUES(?,?,hex(randomblob(16)))",
                    arrayOf("https://source.invalid/"+index,"Source "+index))}
                sql.setTransactionSuccessful()
            }finally{sql.endTransaction()}
            var after=0L
            val seen=linkedSetOf<Long>()
            do{
                val page=db.watchPage(after)
                val rows=page.take(24)
                rows.forEach{check(seen.add(it.id))}
                if(page.size<=24)break
                after=rows.last().id
            }while(true)
            check(seen.size==261)
            check(db.listWatches().map{it.id}==seen.toList())
            photos.forEachIndexed{i,site->
                sql.rawQuery("SELECT id,enabled,last_check,cursor FROM watches WHERE address=?",arrayOf(site.url)).use{c->
                    check(c.moveToFirst() && c.getLong(0) !in seen && c.getInt(1)==i%2)
                    check(c.getLong(2)==42L && c.getString(3)=="saved-$i")
                    val stale=com.asterion.videoflow.Watch(c.getLong(0),site.url,"Neutral $i",i%2==1,42L,null)
                    check(!db.changeWatch(stale){removeWatch(it)})
                }
            }
            val original=db.watchPage(0L,1).single()
            check(original.address=="https://source.invalid/0")
            check(!db.changeWatch(original.copy(address="https://source.invalid/replaced")){removeWatch(it)})
            check(db.changeWatch(original){enableWatch(it,false)})
            check(!db.changeWatch(original){removeWatch(it)})
            check(!db.watchPage(0L,1).single().enabled)
            val url="https://videos.example.org/selected.mp4"
            val account=UUID.randomUUID().toString()
            val browser=UUID.randomUUID().toString()
            fun select(scope:String,path:String){
                check(context.getSharedPreferences("nocturne_ndus_cloud",0).edit()
                    .putBoolean("enabled",true).putString("account_scope",scope).commit())
                check(context.getSharedPreferences("nexus_cloud_binding",0).edit()
                    .putString("upload",scope).putString("browser",browser).commit())
                check(context.getSharedPreferences("nexus_publication_folders",0).edit()
                    .putString("$browser:videos",path).commit())
            }
            select(account,"/Originals/Videos")
            check(db.addVideo(url,"Selected original"))
            val row=db.listVideos(1).single()
            fun destination()=sql.rawQuery(
                "SELECT publication_request,publication_scope,publication_destination FROM videos WHERE id=?",
                arrayOf(row.id.toString())).use{
                check(it.moveToFirst());Triple(it.getString(0),it.getString(1),it.getString(2))
            }
            val snapshot=destination()
            check(!snapshot.first.isNullOrBlank()&&snapshot.second==account&&snapshot.third=="/Originals/Videos")
            select(UUID.randomUUID().toString(),"/Different")
            check(db.pause(row.id)&&db.retry(row.id))
            check(destination()==snapshot)
        }
    }
    private fun batteryAndIncidentHold(context:IsolatedContext){
        fun battery(level:Int,scale:Int?=100)=Intent(Intent.ACTION_BATTERY_CHANGED).apply{
            putExtra(BatteryManager.EXTRA_LEVEL,level)
            putExtra(BatteryManager.EXTRA_STATUS,BatteryManager.BATTERY_STATUS_CHARGING)
            if(scale!=null)putExtra(BatteryManager.EXTRA_SCALE,scale)
        }
        check(!TorrentSafetyGate.assess(context).allowed){"Unknown battery admitted native JNI"}
        for(reading in listOf(battery(29),battery(30,0),battery(30,-1),battery(30,null),battery(101))){
            context.battery=reading
            check(!TorrentSafetyGate.assess(context).allowed){"Unverified battery reading admitted native JNI"}
        }
        context.battery=battery(30)
        check(TorrentSafetyGate.assess(context).allowed)
        val prefs=context.getSharedPreferences("torrent_native_safety_v1",Context.MODE_PRIVATE)
        check(prefs.edit().putBoolean("native_request_running",true)
            .putLong("last_boot_epoch_ms",System.currentTimeMillis()-SystemClock.elapsedRealtime()-600_000L).commit())
        check(!TorrentSafetyGate.assess(context).allowed)
        check(prefs.getBoolean("suspected_device_restart",false))
        check(!TorrentSafetyGate.begin(context).allowed)
        check(prefs.getBoolean("native_request_running",false)){"Denied admission erased the interrupted request"}
        context.battery=battery(29)
        check(!TorrentSafetyGate.ownerReviewedRetry(context).allowed)
        check(prefs.getBoolean("suspected_device_restart",false)){"Unsafe retry cleared the reboot hold"}
        context.battery=battery(30)
        check(TorrentSafetyGate.ownerReviewedRetry(context).allowed)
        check(!prefs.getBoolean("suspected_device_restart",true))
        check(TorrentSafetyGate.begin(context).allowed)
        val failure=IllegalStateException("Fixture shutdown interruption")
        check(runCatching{
            TorrentServiceLifetimePolicy.completeNativeRequest({throw failure},{TorrentSafetyGate.finished(context)})
        }.exceptionOrNull()===failure)
        check(prefs.getBoolean("native_request_running",false)){"Failed shutdown cleared the reboot marker"}
        TorrentServiceLifetimePolicy.completeNativeRequest({
            check(prefs.getBoolean("native_request_running",false)){"Shutdown was outside the incident marker"}
        },{TorrentSafetyGate.finished(context)})
        check(!prefs.getBoolean("native_request_running",true))
    }
    private fun xAttemptRecovery(context:Context){
        val source="https://x.com/nexusfixture"
        val photo="https://pbs.twimg.com/media/nexus-fixture.jpg"
        XPhotoQueue(context).use{worker->XPhotoQueue(context).use{owner->
            check(worker.addSource(source))
            check(worker.addPhoto(source,"1",photo,1))
            val snapshot=checkNotNull(worker.next(source,false))
            check(owner.change(snapshot.id,"paused"))
            check(!worker.claim(snapshot.id,snapshot.attempts)){"Stale discovery undid explicit pause"}
            check(worker.retryDueFailures()==0)
            check(owner.retry(snapshot.id))
            check(worker.claim(snapshot.id,0))
            check(worker.isRunning(snapshot.id,1))
            check(owner.change(snapshot.id,"paused"))
            check(!worker.finishAttempt(snapshot.id,1,"error","late transfer failure"))
            check(owner.retry(snapshot.id))
            check(worker.claim(snapshot.id,1))
            check(!worker.finishAttempt(snapshot.id,1,"error","superseded attempt"))
            check(worker.isRunning(snapshot.id,2))

            owner.setEnabled(source,false)
            var submitted=false
            val uri="content://fixture/x-publication"
            check(runCatching{worker.commitPublication(snapshot.id,uri,"fixture-account",false,2){submitted=true}}.isFailure)
            check(!submitted)
            worker.deferAuthorization(snapshot.id,2)
            check(worker.recent().single().state=="queued")
            check(worker.next(source,false)==null)
            owner.setEnabled(source,true)
            check(worker.claim(snapshot.id,2))
            check(runCatching{worker.commitPublication(snapshot.id,uri,"fixture-account",false,2){submitted=true}}.isFailure)
            check(!submitted){"Superseded attempt registered publication"}
            worker.commitPublication(snapshot.id,uri,"fixture-account",false,3){submitted=true}
            check(submitted)
            check(!worker.finishAttempt(snapshot.id,3,"error","late publication callback"))
            check(worker.recent().single().state=="publication_pending")
            worker.recover()
            check(worker.recent().single().state=="publication_pending"){"Missing receipt was reported complete"}

            check(owner.change(snapshot.id,"paused"))
            check(owner.dismiss(snapshot.id))
            check(!worker.finishAttempt(snapshot.id,3,"paused","late pause callback"))
            check(!worker.change(snapshot.id,"paused"))
            check(!worker.retry(snapshot.id)){"Resume revived an individually dismissed acquisition"}
            owner.setEnabled(source,false)
            owner.setEnabled(source,true)
            worker.retryDueFailures()
            worker.recover()
            check(worker.recent().isEmpty())
            check(worker.next(source,false)==null)
            check(!worker.publicationAllowed(uri,"fixture-account"))
        }}
    }
}
