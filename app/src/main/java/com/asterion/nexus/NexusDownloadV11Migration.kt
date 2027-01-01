package com.asterion.nexus

import android.app.job.JobScheduler
import android.content.Context
import com.azrael.pixivdumpsync.*
import org.json.JSONObject
import org.json.JSONArray
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

/** Revision 11 cutover. Retired job classes are never given another
 * acquisition grant. Original records, credentials, outbox, library and
 * partials are not removed. Only exact proof can become owned in the new DB. */
internal object NexusDownloadV11Migration {
    private val running=AtomicBoolean(false)
    private const val PREFS="nexus_download_v11_migration"
    private const val VERSION=4
    private val jobs=setOf(
        "com.azrael.pixivdumpsync.SyncJobService","com.azrael.pixivdumpsync.DirectRetryJob",
        "com.azrael.pixivdumpsync.KoikakuFollowJob","com.azrael.pixivdumpsync.KoikakuFollowingJob",
        "com.azrael.pixivdumpsync.KoikatsuFollowJob","com.azrael.pixivdumpsync.SiteRunJob",
        "com.azrael.pixivdumpsync.SourceIndexJob","com.azrael.pixivdumpsync.NovelEpubJob",
        "com.azrael.pixivdumpsync.Mp4VolumeJob","com.azrael.pixivdumpsync.Mp4SeriesJob",
        "com.azrael.pixivdumpsync.TorrentFeedJob","com.azrael.pixivdumpsync.CreatorArchiveJob",
        "com.azrael.pixivdumpsync.XPhotoJob","com.azrael.pixivdumpsync.ChapterArchiveJobService",
        "com.azrael.pixivdumpsync.ChapterRecoveryService",
        "com.azrael.galleryflow.SyncJobService","com.asterion.videoflow.PollJobService",
        "com.asterion.videoflow.SecondaryPollJobService"
    )
    fun retiredJob(service:String)=service in jobs
    fun retiredDirectWorker()=true
    private fun stopOldSchedules(c:Context){
        val scheduler=c.getSystemService(JobScheduler::class.java)?:return
        scheduler.allPendingJobs.forEach{job->
            if(job.service.packageName==c.packageName&&retiredJob(job.service.className))scheduler.cancel(job.id)
        }
    }
    private fun website(url:String):String?=runCatching{
        val uri=URI(url.trim())
        require(uri.scheme.equals("https",true)||uri.scheme.equals("http",true))
        require(uri.host!=null&&uri.userInfo==null)
        // Site-specific section paths are meaningful. Do not retain URL
        // fragments or credentials as transferable registration metadata.
        URI(uri.scheme.lowercase(),null,uri.host.lowercase(),uri.port,
            "/",null,null).toASCIIString()
    }.getOrNull()
    private fun identity(module:String,url:String)=NexusCorpusProtocol.digest("site\u0000$module\u0000$url")
    private fun sourceMethod(url:String,module:String)=if(module=="Torrents")"torrent" else when(URI(url).host.lowercase().removePrefix("www.")){
        "pixiv.net"->"pixiv"
        "x.com","twitter.com"->"x"
        else->"adaptive"
    }
    private fun module(raw:String)=NexusDownloadRoutes.module(raw)?:when(raw.uppercase()){
        "KOIKATSU"->"3D Assets"
        "IMAGES"->"Artworks"
        else->null
    }
    private fun sections(store:NexusDownloadV11Store,prior:NexusDownloadV11Contract.Source,url:String,enabled:Boolean):NexusDownloadV11Contract.Source{
        val meta=runCatching{JSONObject(prior.metadata)}.getOrDefault(JSONObject())
        val configured=linkedSetOf<String>()
        meta.optJSONArray("entryUrls")?.let{a->for(i in 0 until a.length())a.optString(i).takeIf{it.isNotBlank()}?.let(configured::add)}
        meta.optString("entryUrl").takeIf{it.isNotBlank()}?.let(configured::add)
        val retained=linkedSetOf<String>()
        meta.optJSONArray("legacySectionUrls")?.let{a->for(i in 0 until a.length())a.optString(i).takeIf{it.isNotBlank()}?.let(retained::add)}
        // Disabled historical sections remain evidence, not automatically
        // reopened acquisition routes. Never copy credential-bearing queries.
        val section=url.trim().takeIf(::publicExact)
        if(section!=null){
            retained.add(section)
            if(enabled)configured.add(section)
        }
        if(configured.isEmpty())configured.add(prior.url)
        val next=prior.copy(metadata=meta.put("entryUrls",JSONArray(configured.toList()))
            .put("legacySectionUrls",JSONArray(retained.toList())).toString())
        if(next!=prior)store.putSource(next)
        return next
    }
    private fun source(store:NexusDownloadV11Store,url:String,name:String,module:String,enabled:Boolean,meta:JSONObject):NexusDownloadV11Contract.Source?{
        val address=website(url)?:return null
        val active=!NexusDownloadV11WebsitePolicy.historicalRemoval(address)
        store.sources(module,includeRemoved=true).firstOrNull{website(it.url)==address}?.let{
            if(NexusDownloadV11WebsitePolicy.removed(it))return it
            return sections(store,it,url,active)
        }
        val selected=url.trim().takeIf(::publicExact)?:address
        return NexusDownloadV11Contract.Source(identity(module,address),address,name.ifBlank{URI(address).host},module,
            sourceMethod(address,module),meta.put("websiteIdentity",address).put("entryUrl",selected)
                .put("entryUrls",JSONArray(listOf(selected))).toString(),active).let(NexusDownloadV11WebsitePolicy::continuous).also(store::putSource)
    }
    private fun publicExact(url:String):Boolean=runCatching{
        val value=URI(url)
        SearchRanking.validUrl(url)&&value.userInfo==null&&value.rawFragment==null&&value.rawQuery==null
    }.getOrDefault(false)
    /** A replay objective retains the exact source only when the old
     * request bound the same verified account and destination mapping.
     * Sealed or unbound requests remain represented as review, not replayed. */
    private fun recoverPending(c:Context,store:NexusDownloadV11Store){
        val current=NduSettings.currentAccountScope(c)
        fun migrate(key:String,title:String,module:String,url:String?,upload:String?,destination:String?,category:String?,
                    active:Boolean,bookFormat:String?=null,maintain:Boolean=false){
            if(store.migrationRecord("pending",key)!=null)return
            val exactAccount=current.isNotBlank()&&upload==current&&NduSettings.configured(c)
            val exactMapping=exactAccount&&destination!=null&&category!=null&&NexusPublicationFolders.configuredForJob(c,current,category)==destination
            val exactUrl=url!=null&&publicExact(url)
            val replay=active&&exactAccount&&exactMapping&&exactUrl
            val metadata=JSONObject().put("legacyRequest",key).put("legacyDestinationVerified",exactMapping)
                .put("legacyAccountVerified",exactAccount).put("legacyIntent",if(maintain)"maintained-series" else "explicit-work")
                .put("reviewRequired",!replay)
            if(exactUrl)metadata.put("exactWorkUrl",url)
            if(exactAccount)metadata.put("uploadScope",upload)
            if(exactMapping)metadata.put("legacyDestination",destination).put("legacyCategory",category)
            bookFormat?.let{metadata.put("bookFormat",it)}
            store.putObjective(NexusDownloadV11Store.Objective(key,module,title.ifBlank{"Retained acquisition request"},
                emptyList(),if(maintain)"past+future" else "once",
                if(maintain&&replay)"maintain" else if(replay)"resume-exact" else "review-legacy",metadata.toString(),replay))
            store.rememberMigration("pending",key,metadata.toString())
        }
        // The retry vault's scoped destination and encrypted source remain
        // the authority. Never copy credentials or signed URL queries.
        DirectRetryVault.all(c).forEach{request->
            val receiving=module(request.folder)?:return@forEach
            migrate("retry:"+request.id,request.name,receiving,request.url,request.uploadScope,
                request.destination,CloudOriginalRouting.category(request.folder),true)
        }
        com.asterion.videoflow.DirectTransferIndex(c).use{index->
            index.wakeCandidates({!Thread.currentThread().isInterrupted}){record->
                val submission=runCatching{
                    val sealed=com.asterion.videoflow.DirectTransferControl.read(c,record.id,record.root)
                    com.asterion.videoflow.DirectSubmission.decode(record.root,DirectRetryVault.reveal(sealed))
                }.getOrNull()
                val shared=submission?.shared
                // The old generic page plan may have held a frozen roster;
                // only the explicit whole-video shared form has exact path,
                // account and original URL evidence for automatic replay.
                migrate("direct:"+record.root,record.name,"Porn",shared?.url,shared?.upload,
                    shared?.path,"videos",shared!=null)
            }
            for(phase in listOf("PAUSED","FAILED","HELD")){
                var edge:com.asterion.videoflow.DirectTransferIndex.Edge?=null
                do{
                    val page=index.retainedPage(phase,edge)
                    for(record in page.rows){
                        if(com.asterion.videoflow.DirectTransferControl.hidden(c,record.root))continue
                        val selection=runCatching{
                            val sealed=com.asterion.videoflow.DirectTransferControl.read(c,record.id,record.root)
                            com.asterion.videoflow.DirectSubmission.decode(record.root,DirectRetryVault.reveal(sealed))
                        }.getOrNull()
                        migrate("direct:"+record.root,record.name,"Porn",selection?.address,
                            selection?.destination,selection?.shared?.path,"videos",false)
                    }
                    edge=page.after
                }while(edge!=null)
            }
        }
        NovelEpubQueue(c).use{db->
            // Read the complete retained queue (not its UI's recent window).
            db.readableDatabase.rawQuery("SELECT url,title,state,sync_enabled,upload_scope,destination FROM novels",null).use{rows->
                while(rows.moveToNext()){
                    val url=rows.getString(0);val state=rows.getString(2)
                    if(state.equals("dismissed",true)||state.equals("cancelled",true))continue
                    val maintain=rows.getInt(3)==1
                    if(maintain||state.lowercase() in setOf("pending","working","running","retry","queued")){
                        migrate("written:"+NexusCorpusProtocol.digest(url),rows.getString(1),"Books",url,
                            rows.getString(4),rows.getString(5),"books",maintain||state.lowercase() in setOf("pending","working","running","retry","queued"),
                            "written",maintain)
                    }
                }
            }
        }
        ChapterQueue(c).use{db->db.visitSeries{series->
            // This projection lacks a scoped destination receipt. Preserve
            // the maintained title, but require a deliberate new selection.
            migrate("illustrated:"+series.id,series.title,"Books",series.url,null,null,"comics",
                series.syncEnabled,"illustrated",true)
        }}
    }
    /** Retain exact legacy torrent choices without reviving their service,
     * trusting partial payload, or assigning a new permanent destination. */
    private fun recoverRetainedTorrents(c:Context,store:NexusDownloadV11Store){
        val prefs=c.getSharedPreferences("torrent_transfers",Context.MODE_PRIVATE).all
        for(job in TorrentTransfers.allSnapshots(c)){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Torrent migration paused")
            if(job.stage in setOf("EXPORTED","CANCELLED")||TorrentTransfers.isMarkedCancelled(c,job.id))continue
            val key="torrent:"+job.id
            if(store.migrationRecord("pending",key)!=null)continue
            val choice=TorrentDeferredSelection.read(job.id,prefs,deferred=false)
            val exact=if(choice!=null)runCatching{
                NexusDownloadV11Torrents.importRetained(c,job.id,choice.folder,choice.indices)
            }.getOrNull()else null
            val work=exact?.second?.works?.singleOrNull()
            val facts=JSONObject().put("legacyRequest",key).put("legacyTorrentJob",job.id)
                .put("legacyStatus",job.stage).put("legacyVerifiedBytes",job.verifiedBytes)
                .put("legacyWantedBytes",job.wantedBytes).put("reviewRequired",true)
                .put("legacyDestinationVerified",false).put("legacyAccountVerified",false)
            if(choice!=null)facts.put("legacyFolder",choice.folder).put("legacySelectedIndices",choice.indices)
            if(exact!=null&&work!=null){
                if(store.work(work.id)==null)store.recordPage(exact.first,NexusDownloadV11Contract.Scope.SEARCH,null,exact.second)
                facts.put("legacyTorrentWork",work.id)
            }
            // No replay authority: the old category is not a verified
            // current TeraBox account or folder. Editing is not automatic.
            if(store.objectives("Torrents").none{it.id==key})
                store.putObjective(NexusDownloadV11Store.Objective(key,"Torrents",
                    work?.title?:"Retained torrent "+job.id.take(8),emptyList(),"once",
                    "review-legacy-torrent",facts.toString(),false))
            store.rememberMigration("pending",key,facts.toString())
        }
    }
    /** An upgrade wake can precede Activity bootstrap. Reconcile old
     * authority before the ordinary agents begin, independently of the
     * potentially long catalogue migration. */
    fun repairSearchWatchAuthority(c:Context){
        NexusDownloadV11Store(c).use{store->
            if(c.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getInt("version",0)<VERSION){
                // Recover a missing provenance write only for the exact
                // old watch identity retained on disk (interrupted v1–v3).
                val unmarked=store.objectives().filter{it.id.startsWith("search:")&&it.action=="maintain"&&
                    store.migrationRecord("objective",it.id)==null}.associateBy{it.id}
                if(unmarked.isNotEmpty())SourceIndexDb(c).use{db->
                    var offset=0
                    while(true){
                        val page=db.watchPage(offset);if(page.isEmpty())break
                        for(watch in page){
                            val row=unmarked["search:"+watch.watchId]?:continue
                            val facts=JSONObject().put("legacyMode",watch.mode).put("externalOnly",watch.externalOnly)
                            store.rememberMigration("objective",row.id,facts.toString())
                        }
                        offset+=page.size
                    }
                }
                store.repairLegacySearchWatches()
            }
            store.repairSubjectObjectives()
        }
    }
    private fun recoverSearchWatches(c:Context,store:NexusDownloadV11Store){
        store.repairLegacySearchWatches()
        val existing=store.objectives().mapTo(hashSetOf()){it.id}
        SourceIndexDb(c).use{db->
            var offset=0
            while(true){
                val page=db.watchPage(offset)
                if(page.isEmpty())break
                for(watch in page){
                    val m=module(AsterionSearchHub.modeArea(watch.mode))?:continue
                    val key="search:"+watch.watchId
                    val meta=JSONObject().put("legacyMode",watch.mode).put("externalOnly",watch.externalOnly)
                    if(store.migrationRecord("objective",key)==null){
                        // Preserve an existing user-authored objective if a
                        // crash occurred between its write and the marker.
                        if(existing.add(key))
                            store.putObjective(NexusDownloadV11Store.Objective(key,m,watch.term,emptyList(),"past+future",
                                NexusDownloadV11WatchPolicy.ACTION,meta.toString()))
                        store.rememberMigration("objective",key,meta.toString())
                    }
                    if(store.migrationRecord("watch-history",key)!=null)continue
                    var edge:SourceIndexDb.WatchEdge?=null
                    val hosts=if(watch.externalOnly)NexusSourceScope.registeredHosts(db)+store.sources().map{SiteControls.key(it.url)} else emptySet()
                    do{
                        val window=db.watchedWindow(watch,edge){item->
                            AsterionSearchHub.stablePublicLink(item.url)&&(!watch.externalOnly||!NexusSourceScope.covered(hosts,item.url,item.referer))
                        }
                        for(item in window.rows)
                            NexusDownloadV11Runtime.retainLegacyWatchMatch(store,key,m,item)
                        edge=window.next
                    }while(edge!=null)
                    store.rememberMigration("watch-history",key,meta.toString())
                }
                offset+=page.size
            }
        }
        store.repairLegacySearchWatches()
    }
    private fun importLegacy(c:Context){
        val prefs=c.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        val previous=prefs.getInt("version",0)
        if(previous>=VERSION)return
        repairSearchWatchAuthority(c)
        if(previous in 1..3){
            // Preserve already adopted records; these upgrades only repair
            // missing evidence and never replay the complete old catalogue.
            NexusDownloadV11Store(c).use{store->
                if(previous==1)SourceIndex.status(c,"ALL").forEach{old->
                    val m=module(old.moduleArea)?:return@forEach
                    val address=website(old.url)?:return@forEach
                    val prior=store.sources(m).firstOrNull{website(it.url)==address}?:return@forEach
                    sections(store,prior,old.url,!NexusDownloadV11WebsitePolicy.historicalRemoval(old.url))
                }
                if(previous<3)recoverRetainedTorrents(c,store)
                recoverSearchWatches(c,store)
            }
            check(prefs.edit().putInt("version",VERSION).commit())
            return
        }
        SourceIndex.seedCatalogue(c)
        NexusDownloadV11Store(c).use{store->
            // The rolling legacy index remains intact, including old
            // coverage/frontier and owner settings. Migration is idempotent.
            source(store,"https://www.pixiv.net/","Pixiv","Artworks",true,JSONObject())
            source(store,"https://x.com/","X","Artworks",true,JSONObject())
            val oldSources=SourceIndex.status(c,"ALL")
            for(old in oldSources){
                val scope=module(old.moduleArea)?:continue
                val meta=JSONObject().put("legacyAdapter",old.adapter).put("legacyArea",old.area)
                    .put("legacyCursor",old.cursor).put("legacyHistoryComplete",old.historyComplete)
                    .put("legacyHistoryEpoch",old.historyEpoch).put("legacyDiscovered",old.discovered)
                if(old.moduleArea=="COMICS")meta.put("bookFormat","illustrated")
                if(old.moduleArea=="BOOKS")meta.put("bookFormat","written")
                val added=source(store,old.url,old.name,scope,old.enabled,meta)?:continue
                store.rememberMigration("website",NexusCorpusProtocol.digest(old.url),meta.put("entryUrl",old.url).toString())
                // A legacy opaque cursor is not a valid new adapter's
                // continuation. Keep it as provenance. No false completion.
            }
            // Existing followings stay in their exact account-bound
            // directories. The new Artwork adapters consume these originals.
            AppDb(c).use{db->db.visitArtistDirectory{artist->
                store.rememberMigration("pixiv-following",artist.pixivAccount+":"+artist.userId,
                    JSONObject().put("artistId",artist.userId).put("label",artist.label).put("liveCursor",artist.liveCursor)
                        .put("selected",artist.selected).put("liveEnabled",artist.liveEnabled).toString())
            }}
            XPhotoQueue(c).use{db->db.visitSources{artist->
                store.rememberMigration("x-following",artist.userId?:artist.handle,JSONObject().put("handle",artist.handle)
                    .put("cursor",artist.cursor).put("enabled",artist.enabled).put("liveEnabled",artist.liveEnabled)
                    .put("historyComplete",artist.historyComplete).toString())
                true
            }}
            // Saved names remain acquisition memory, not website entries.
            NameWatchDb(c).use{db->db.visitDirectory{watch->
                val key="name:"+watch.id
                val meta=JSONObject().put("legacySource",watch.source).put("legacyCursor",watch.cursor)
                    .put("legacyHistoryComplete",watch.exhausted)
                if(store.migrationRecord("objective",key)==null){
                    store.putObjective(NexusDownloadV11Store.Objective(key,"Porn",watch.name,emptyList(),
                        if(watch.history)"past+future" else "future",NexusDownloadV11SubjectPolicy.MONITOR,meta.put("subjectKind","person").toString(),watch.enabled&&(watch.live||watch.history)))
                    store.rememberMigration("objective",key,meta.toString())
                }
            }}
            recoverSearchWatches(c,store)
            recoverPending(c,store)
            recoverRetainedTorrents(c,store)
            // WorkManager has no input replay authority after the cutover.
            // Its encrypted receipts remain available for contextual recovery.
            val manager=androidx.work.WorkManager.getInstance(c)
            manager.cancelAllWorkByTag(com.asterion.videoflow.NexusDirectAcquisitionWorker.TAG).result.get()
            manager.cancelAllWorkByTag(com.asterion.videoflow.NexusDirectAcquisitionWorker.LEGACY_TAG).result.get()
            // Start the newly registered module agents without waiting
            // for a potentially extensive historical presentation index.
            if(AppPower.enabled(c))NexusDownloadV11Runtime.kick(c)
            // Historical inventory and its explicit selection records remain
            // native read-only evidence. Migrate catalogue views without
            // granting file ownership or declaring a partial work complete.
            val newSites=store.sources().associateBy{it.module to website(it.url)}
            for(old in oldSources){
                val m=module(old.moduleArea)?:continue
                val site=newSites[m to website(old.url)]?:continue
                val migrationQuery="legacy-catalogue:"+NexusCorpusProtocol.digest(old.url)
                val checkpoint=store.position(site.id,site.module,NexusDownloadV11Contract.Scope.SEARCH,migrationQuery)
                if(checkpoint.complete)continue
                var offset=checkpoint.cursor?.toIntOrNull()?:0
                while(true){
                    val rows=SourceIndexDb(c).use{it.nexusPage("",old.moduleArea,old.url,offset,100,false)}
                    if(rows.isEmpty()){
                        store.recordPage(site,NexusDownloadV11Contract.Scope.SEARCH,migrationQuery,NexusDownloadV11Contract.Page(emptyList(),null,true))
                        break
                    }
                    val work=rows.map{item->
                        val id=NexusCorpusProtocol.digest("legacy-catalogue:"+site.id+":"+item.url)
                        val meta=JSONObject().put("workUrl",item.url).put("preview",item.preview)
                            .put("legacyKind",item.kind).put("legacyQueued",item.queued)
                            .put("legacyDiscovered",item.discoveredAt)
                        NexusDownloadV11Contract.Work(id,site.id,site.module,item.title.ifBlank{"Catalogue work"},id,
                            "unresolved",emptyList(),false,meta.toString(),kind="legacy-catalogue")
                    }
                    // Search scope is non-acquiring; this is a read-only
                    // historical index slice, not a new automatic download.
                    store.recordPage(site,NexusDownloadV11Contract.Scope.SEARCH,migrationQuery,
                        NexusDownloadV11Contract.Page(work,if(rows.size<100)null else (offset+rows.size).toString(),rows.size<100))
                    offset+=rows.size
                    if(rows.size<100)break
                }
            }
        }
        check(prefs.edit().putInt("version",VERSION).commit())
    }
    @Synchronized private fun reconcileContinuousPolicy(c:Context){
        val migration=c.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        if(migration.getBoolean("continuous-policy-1",false))return
        NexusDownloadV11Store(c).use{it.restoreContinuousWebsites()}
        val runtime=c.getSharedPreferences("nexus_download_revision11",Context.MODE_PRIVATE)
        val edit=runtime.edit()
        runtime.all.keys.filter{it.startsWith("paused:")}.forEach{edit.remove(it)}
        check(edit.commit())
        check(migration.edit().putBoolean("continuous-policy-1",true).commit())
    }
    fun prepareAgents(c:Context){
        if(c.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getInt("version",0)<VERSION)restore(c)
        reconcileContinuousPolicy(c)
    }
    fun restoreAsync(context:Context){
        val c=context.applicationContext
        kotlin.concurrent.thread(name="nexus-download-recovery",isDaemon=true){
            runCatching{restore(c)}.onFailure{
                android.util.Log.w("NexusDownload","Download registration recovery deferred",it)
                if(AppPower.enabled(c))runCatching{NexusDownloadV11Runtime.kick(c)}
            }
        }
    }
    fun restore(context:Context){
        val c=context.applicationContext
        stopOldSchedules(c)
        if(!running.compareAndSet(false,true))return
        try{
            importLegacy(c)
            reconcileContinuousPolicy(c)
            if(AppPower.enabled(c))NexusDownloadV11Runtime.kick(c)
        }finally{running.set(false)}
    }
}
