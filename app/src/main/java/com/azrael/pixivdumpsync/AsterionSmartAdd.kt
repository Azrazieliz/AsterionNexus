package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.widget.*
import com.azrael.galleryflow.GalleryRequestLedger
import com.azrael.galleryflow.GalleryRequestScope
import com.azrael.galleryflow.GalleryListing
import com.azrael.galleryflow.GalleryDb
import com.azrael.galleryflow.SyncMode
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoWatchCommands
import com.asterion.videoflow.VideoEngine
import java.net.URI
import kotlin.concurrent.thread

/** One site intake; route to existing engines rather than opening separate site managers. */
object AsterionSmartAdd {
    private val ui=NocturneDesign
    private enum class Kind(val label:String){
        PIXIV("Pixiv artist"), X("X account"), COSPLAY("Cosplay / image gallery"),
        PHOTO_ALBUM("Photo gallery"),
        VIDEO("Video / performer"), COMICS("Manga / comics"),
        BOOKS("EPUB / novels"), TORRENTS("Games / torrents"),
        ASSETS("3D assets / Koikatsu"),
        STUDIO("Koikatsu Studio scenes"),
        MMD("MMD models and motions"),
        LIVE2D("Live2D source files"),
        ANIMATION("Animation project files"),
        MODS("Game mods and patches")
    }
    private fun guess(address:String):Kind? {
        val host=runCatching{URI(address).host.orEmpty().lowercase().removePrefix("www.")}
            .getOrDefault("")
        if (AdultGalleryActions.owns(address)) return Kind.PHOTO_ALBUM
        if(host=="pixiv.net"||host.endsWith(".pixiv.net"))return Kind.PIXIV
        if(host=="x.com"||host=="twitter.com"||host=="mobile.twitter.com")return Kind.X
        if(host in listOf("toonily.com","mangaread.org","sushiscan.net","nhentai.net","nhentai.xxx"))
            return Kind.COMICS
        if(host in listOf("koikatsucards.com","db.bepis.moe","gumroad.com"))return Kind.ASSETS
        if(host=="gamebanana.com")return Kind.MODS
        if(host=="bowlroll.net")return Kind.MMD
        if(host=="nizima.com")return Kind.LIVE2D
        if(host in listOf("sukebei.nyaa.si","nyaa.si","ggbases.com",
                "onejav.com","f95zone.to","nyaa.v300.eu.org"))
            return Kind.TORRENTS
        if(host in listOf("freewebnovel.com","novelbuddy.com","novelbuddy.me","readnovelfull.com",
                "mp4directs.com","shionlib.com","annas-archive.org"))
            return Kind.BOOKS
        // Multi-format creator platforms need a user-selected content module.
        // A creator's profile is not automatically a video source.
        if(host in listOf("patreon.com","fanbox.cc","fantia.jp","onlyfans.com",
                "fansly.com","pawchive.pw","kemono.cr","coomer.st"))return null
        val site=AlohaSources.all.firstOrNull{it.host==host.removePrefix("m.").removePrefix("fr.")}
        return when(site?.area){
            AlohaArea.COSPLAY,AlohaArea.ARTWORK->Kind.COSPLAY
            AlohaArea.VIDEOS,AlohaArea.ADULT,AlohaArea.HENTAI->Kind.VIDEO
            AlohaArea.COMICS->Kind.COMICS
            AlohaArea.BOOKS->Kind.BOOKS
            AlohaArea.GAMES->Kind.TORRENTS
            AlohaArea.ASSETS->Kind.ASSETS
            else->null
        }
    }
    private fun record(a:Activity,kind:Kind,address:String,status:String){
        // A transfer receipt, including a signed download or magnet, is never
        // authority to store that URL in the list of websites.
        if(!GalleryListing.retainable(address)||RegistrationMedia.removedGallerySource(address))return
        val p=a.getSharedPreferences("asterion_custom_site_enrollment",0)
        val key=kind.name+"|"+address
        val current=p.getStringSet("sites",emptySet()).orEmpty().toMutableSet()
        current.add(key)
        p.edit().putStringSet("sites",current).putString("status_"+key,status).apply()
        val area=when(kind){
            Kind.PIXIV->"ARTWORK"
            Kind.X->"X"
            Kind.COSPLAY->"COSPLAY"
            Kind.PHOTO_ALBUM->"ARTWORK"
            Kind.VIDEO->if(AlohaSources.all.any{
                SiteControls.key(it.url)==SiteControls.key(address) &&
                    it.area==AlohaArea.HENTAI
            })"HENTAI" else "ADULT"
            Kind.COMICS->"COMICS"
            Kind.BOOKS->"BOOKS"
            Kind.TORRENTS->"GAMES"
            Kind.ASSETS->"ASSETS"
            Kind.STUDIO->"STUDIO"
            Kind.MMD->"MMD"
            Kind.LIVE2D->"LIVE2D"
            Kind.ANIMATION->"ANIMATION"
            Kind.MODS->"MODS"
        }
        val native=when(kind){
            Kind.PIXIV,Kind.X,Kind.COSPLAY,Kind.VIDEO->true
            Kind.PHOTO_ALBUM->false
            Kind.COMICS->status.contains("ZIP queued")
            Kind.BOOKS->address.substringBefore('?').endsWith(".epub",true) ||
                NovelEpubParser.supportedSeries(address)
            Kind.TORRENTS->address.startsWith("magnet:",true) ||
                address.substringBefore('?').endsWith(".torrent",true) ||
                TorrentFeedParser.source(address)!=null
            Kind.ASSETS->{
                val host=runCatching{URI(address).host.orEmpty().removePrefix("www.")}.getOrDefault("")
                host=="db.bepis.moe" || host=="koikatsucards.com" ||
                    CreatorArchives.parseCreatorUrl(address)!=null
            }
            Kind.STUDIO,Kind.MMD,Kind.LIVE2D,Kind.ANIMATION,Kind.MODS->false
        }
        SourceIndex.enroll(a.applicationContext,address,area,
            URI(address).host.orEmpty(),native)
    }
    private enum class Action(val live:Boolean,val history:Boolean){
        SAVE(false,false),NEW(true,false),OLDER(false,true),FOLLOW_BACKFILL(true,true)
    }

    /** Adding a page to a module, following a verified profile and
     * requesting history are different grants, not three side effects of
     * pasting the same URL. Use the native source ledgers for each. */
    private fun saveSource(a:Activity,address:String,kind:Kind,action:Action,
                           result:(Boolean,String)->Unit){
        val app=a.applicationContext
        val pixivOwner=if(kind==Kind.PIXIV)SessionStore.verifiedAccount(app) else null
        thread(name="nexus-source-intent"){
            val outcome=runCatching{
                require(!RegistrationMedia.removedGallerySource(address)){RegistrationMedia.GALLERY_SOURCE_REMOVED}
                require(GalleryListing.retainable(address)&&!ProviderRetirement.isRetired(address))
                val creator=CreatorArchives.parseCreatorUrl(address)
                when{
                    creator!=null->{
                        CreatorArchiveStore.set(app,creator,true)
                        if(action.live)CreatorArchiveScheduler.enable(app,creator,true)
                        if(action.history)check(CreatorArchiveScheduler.backfill(app,creator))
                        when{
                            action.history->"Creator saved. Backfill requested for this profile only."
                            action.live->"Creator saved. Automatic new originals enabled."
                            else->"Creator saved. Automatic checks unchanged."
                        }
                    }
                    kind==Kind.PIXIV->{
                        val owner=checkNotNull(pixivOwner)
                        val profile=checkNotNull(CrossPlatformProfileParser.normalized(address))
                        require(profile.second=="PIXIV")
                        val artist=profile.first.substringAfterLast('/')
                        PixivProfileAdmission.save(app,owner,listOf(artist),
                            if(action.live)PixivProfileAdmission.Mode.ENABLE_LIVE
                            else PixivProfileAdmission.Mode.SAVE_PAUSED)
                        if(action.live)Scheduler.ensure(app)
                        if(action.history)PixivForegroundAdmission.launch(app,
                            android.content.Intent(app,SyncForegroundService::class.java)
                                .putExtra(SyncForegroundService.EXTRA_MODE,
                                    com.azrael.pixivdumpsync.SyncMode.BACKFILL.name)
                                .putExtra(SyncForegroundService.EXTRA_TARGET_ARTIST_ID,artist)
                                .putExtra(SyncForegroundService.EXTRA_SELECTED_ONLY,false),owner)
                        when{
                            action.history->"Pixiv artist saved. History requested for this artist only."
                            action.live->"Pixiv artist followed for new originals."
                            else->"Pixiv artist saved. Automatic checks unchanged."
                        }
                    }
                    kind==Kind.X->{
                        XProfileAdmission.save(app,address,action.live,action.history)
                        when{
                            action.history->"X photo history enabled for this profile. Check Downloads for progress."
                            action.live->"X profile followed for new photos."
                            else->"X profile saved. Automatic checks unchanged."
                        }
                    }
                    kind==Kind.COSPLAY->{
                        val entity=GalleryRequestScope.resolve(app,address)
                        val url=entity.canonicalUrl
                        val indexed=SourceIndexDb(app).use{it.retainGallerySource(url,entity.displayName)}
                        check(indexed.area=="COSPLAY"&&indexed.adapter=="native")
                        GalleryDb(app).use{db->
                            db.ensureManualEntity(entity)
                            if(action.live){
                                SiteControls.setSync(app,url,true)
                                db.setSelected(entity.source,entity.stableId,true)
                                db.setLiveEnabled(entity.source,entity.stableId,true)
                            }
                        }
                        if(action.live){
                            SourceIndexDb(app).use{it.enable(url,true)}
                            com.azrael.galleryflow.Scheduler.ensure(app)
                        }
                        if(action.history)GalleryRequestLedger.launch(app,SyncMode.BACKFILL,entity)
                        when{
                            action.history->"Gallery saved. Backfill requested for this selection."
                            action.live->"Gallery saved. New originals enabled for scheduled gallery checks."
                            else->"Gallery saved. Automatic checks unchanged."
                        }
                    }
                    kind==Kind.VIDEO->{
                        VideoDb(app).use{db->
                            val watch=VideoWatchCommands.save(app,db,address,
                                URI(address).host.orEmpty(),monitor=action.live)
                            when{
                                action.history&&VideoWatchCommands.backfill(app,db,watch)->
                                    "Video page saved. Older titles requested for review."
                                action.history->"Page saved. Reopen its history controls to resume."
                                action.live->{
                                    VideoEngine.launch(app,true,SiteControls.registrationKey(watch.address))
                                    "Monitoring new video cards. Choose originals to download."
                                }
                                else->"Video page saved. Automatic checks unchanged."
                            }
                        }
                    }
                    else->error("Unsupported source")
                }
            }
            a.runOnUiThread{
                if(!a.isFinishing&&!a.isDestroyed)outcome.fold({result(true,it)},{
                    result(false,"Could not confirm this source. Check its saved module and exact page before retrying.")
                })
            }
        }
    }

    private fun review(a:Activity,address:String,kind:Kind,report:(String)->Unit,done:()->Unit){
        val creator=CreatorArchives.parseCreatorUrl(address)
        if(!GalleryListing.retainable(address)){
            report("This is not a stable website address. Use Downloads → Add a link for this item.")
            return
        }
        if(creator==null&&CreatorArchiveHost.values().any{URI(it.origin).host==URI(address).host}){
            report("Choose the exact creator profile. A post does not authorize a whole archive.")
            return
        }
        if(creator==null&&kind !in setOf(Kind.COSPLAY,Kind.VIDEO,Kind.X,Kind.PIXIV)){
            register(a,address,kind,report,done)
            return
        }
        if(kind==Kind.PIXIV&&creator==null){
            if(CrossPlatformProfileParser.normalized(address)?.second!="PIXIV"){
                report("Choose a Pixiv artist profile, not an artwork or search.");return
            }
            if(SessionStore.verifiedAccount(a)==null){
                report("Connect your Pixiv account before saving this artist.");return
            }
        }
        if(kind==Kind.X&&XProfileUrlPolicy.parse(address)==null){
            report("Choose the exact X account, not a post or search.");return
        }
        val plan=com.asterion.nexus.NexusSelectedLink.plan(address)
        if(plan.route==com.asterion.nexus.NexusSelectedLink.Route.NATIVE&&plan.kind in setOf("gallery","video")){
            AlertDialog.Builder(a).setTitle("Download just this item?")
                .setMessage("This does not follow the creator or monitor the website.")
                .setNegativeButton("Cancel",null).setPositiveButton("Choose original"){_,_->
                    if(plan.kind=="video"){
                        if(!SelectedVideoRouter.request(a,address,"Selected video","VIDEOS"))
                            report("Use Downloads → Add a link for this item.")
                    }else thread(name="nexus-exact-gallery"){
                        val queued=runCatching{ApprovedCosplayActions.enqueueExactOriginal(
                            a.applicationContext,address,address,"Selected gallery")}.getOrDefault(false)
                        a.runOnUiThread{
                            if(!a.isFinishing&&!a.isDestroyed)report(
                                if(queued)"Selected gallery requested" else "Gallery not queued. Check the source.")
                        }
                    }
                }.show()
            return
        }
        val video=kind==Kind.VIDEO&&creator==null
        if(video&&!VideoWatchCommands.listing(address)){
            report("Choose a video listing, or use Downloads → Add a link for a single original.")
            return
        }
        val options=arrayOf("Save only",
            if(video)"Monitor new video cards" else "Follow and queue new originals",
            when{
                video->"Index older video cards now"
                kind==Kind.X->"Enable older photos until history is complete"
                else->"Queue older originals now"
            })
        AlertDialog.Builder(a).setTitle(if(creator!=null)"Creator profile" else kind.label)
            .setItems(options){_,which->
                val action=listOf(Action.SAVE,Action.NEW,Action.OLDER)[which]
                report("Saving this source…")
                saveSource(a,address,kind,action){accepted,message->
                    report(message)
                    if(accepted)done()
                }
            }.setNegativeButton("Cancel",null).show()
    }

    private fun register(a:Activity,url:String,kind:Kind,report:(String)->Unit,done:()->Unit){
        val address=url.trim()
        if(!SearchRanking.validUrl(address)){
            report("Enter an HTTP(S) profile, collection, or provider URL")
            return
        }
        val app=a.applicationContext
        report("Adding to "+kind.label+"…")
        when(kind){
            Kind.PIXIV,Kind.X,Kind.COSPLAY,Kind.VIDEO->review(a,address,kind,report,done)
            Kind.PHOTO_ALBUM->thread(name = "nexus-adult-photo-source") {
                val result = runCatching {
                    if (AdultGalleryActions.isAlbum(address, address))
                        AdultGalleryActions.selectedGallery(a, address, address, URI(address).host.orEmpty())
                    else {
                        require(AdultGalleryActions.owns(address)) { "Enter a supported photo provider URL" }
                        AdultGalleryActions.ensureIndex(app, address)
                        if (AdultGalleryActions.automaticCatalogAllowed(address)) {
                            SourceIndex.refreshSitePreview(app, "ARTWORK", address)
                            "Photo provider added"
                        } else AdultGalleryActions.AUTOMATION_RESTRICTED
                    }
                }
                a.runOnUiThread {
                    if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                    report(result.getOrElse { it.message ?: "Photo source could not be added" })
                    if (result.isSuccess) done()
                }
            }
            Kind.COMICS->{
                val domain=Uri.parse(address).host.orEmpty().removePrefix("www.")
                if(domain in setOf("nhentai.net","nhentai.xxx") &&
                    !NhentaiChapters.isGallery(address)){
                    report("Select an nHentai gallery /g/ID. Catalog listings cannot form one complete ZIP")
                    return
                }
                val path=Uri.parse(address).path.orEmpty().trim('/')
                if(BookEntryPolicy.series(address)||NhentaiChapters.isGallery(address)){
                    val title=path.substringAfterLast('/').ifBlank{"Series"}
                    fun queue(follow:Boolean){
                        thread(name="nexus-comic-selection"){
                            val accepted=runCatching{ChapterQueue(a.applicationContext).use{it.enqueue(address,title,follow)}}
                            if(accepted.getOrDefault(false)){
                                if(follow)ChapterRecovery.ensure(a.applicationContext)
                                ChapterArchives.start(a.applicationContext)
                            }
                            a.runOnUiThread{
                                if(a.isFinishing||a.isDestroyed)return@runOnUiThread
                                if(accepted.getOrDefault(false)){
                                    report(if(follow)"Series followed. Complete archive requested." else "Complete archive requested once.")
                                    done()
                                }else report("Could not add this title. Check Downloads for an existing archive.")
                            }
                        }
                    }
                    if(NhentaiChapters.isGallery(address))queue(false)
                    else AlertDialog.Builder(a).setTitle("Download complete series")
                        .setMessage("Save this title once, or also check for new chapters automatically.")
                        .setPositiveButton("Download once"){_,_->queue(false)}
                        .setNeutralButton("Follow & download"){_,_->queue(true)}
                        .setNegativeButton("Cancel",null).show()
                }else if(path.isEmpty()||path in setOf("manga","serie","series","home")){
                    record(a,kind,address,"Catalogued · a series URL is needed for backfill")
                    report("Saved as Comics. Provide a series URL to start an archive");done()
                }else report("Choose the complete comic title, not a chapter or a listing.")
            }
            Kind.BOOKS->{
                if(address.substringBefore('?').endsWith(".epub",true)){
                    ResourceDownloads.route(a,address,"Books")
                    record(a,kind,address,"EPUB download requested")
                    report("EPUB download queued");done()
                }else if(NovelEpubParser.supportedSeries(address)){
                    val series=Uri.parse(address).path.orEmpty().trim('/')
                        .substringAfterLast('/').replace('-', ' ').ifBlank{"Novel"}
                    val added=NovelEpubService.enqueue(a,address,series)
                    if(added)record(a,kind,address,"Complete EPUB novel queued")
                    report(if(added)"Novel chapters queued for EPUB assembly"
                        else "Already in Downloads · progress retained")
                    done()
                }else{
                    record(a,kind,address,"Provider indexed · EPUB original required")
                    report("Source indexed; only verified EPUB files or supported complete novel series are acquired")
                    done()
                }
            }
            Kind.TORRENTS->{
                if(address.startsWith("magnet:") || address.endsWith(".torrent",true)){
                    val categories=arrayOf("Games","Videos","Books")
                    AlertDialog.Builder(a).setTitle("Torrent content type")
                        .setItems(arrayOf("Game files","Adult / other videos","EPUB books")){_,which->
                            ResourceDownloads.route(a,address,categories[which])
                            record(a,kind,address,"Torrent metadata requested · "+categories[which])
                            report("Torrent file selection requested")
                            done()
                        }.setNegativeButton("Cancel",null).show()
                }else{
                    val feed=TorrentFeedParser.source(address)
                    if(feed!=null){
                        TorrentFeedDb(a).use{it.enroll(feed)}
                        record(a,kind,address,"Registered torrent feed; history requested")
                        TorrentSourceBackfill.startSite(a.applicationContext,feed)
                        report("Torrent feed added to native discovery; checking history")
                    }else {
                        record(a,kind,address,"Saved as torrent source; adapter unsupported")
                        report("Source saved, but this provider has no supported torrent parser")
                    }
                    done()
                }
            }
            Kind.STUDIO,Kind.MMD,Kind.LIVE2D,Kind.ANIMATION,Kind.MODS->{
                record(a,kind,address,"Enrolled in native source index; check source status")
                report("Saved under "+kind.label+
                    " · manage Sync and Backfill in that category")
                done()
            }
            Kind.ASSETS->{
                val archive=CreatorArchives.parseCreatorUrl(address)
                if(archive!=null){
                    review(a,address,kind,report,done)
                }else{
                    record(a,kind,address,"Saved under 3D assets · indexing supported originals")
                    report("3D assets source enrolled; previews will appear in Assets");done()
                }
            }
        }
    }
    /** Follow an explicit cross-platform creator profile using the same native
     * enrollment paths as Add Site. No new, parallel downloader is introduced.
     */
    fun followLinkedProfile(a:Activity,url:String,onDone:(Boolean,String)->Unit){
        val parsed=CrossPlatformProfileParser.normalized(url)
        if(parsed==null||!GalleryListing.retainable(parsed.first)){
            onDone(false,"Not a supported creator-profile URL");return
        }
        val address=parsed.first
        val kind=guess(address)
        if(kind in setOf(Kind.PIXIV,Kind.X,Kind.COSPLAY,Kind.VIDEO)||
            CreatorArchives.parseCreatorUrl(address)!=null){
            saveSource(a,address,kind?:Kind.ASSETS,Action.FOLLOW_BACKFILL,onDone)
            return
        }
        // A profile on a mixed-content provider does not establish an
        // asset feed, comic series, book or torrent grant by domain alone.
        val app=a.applicationContext
        thread(name="nexus-followed-creator"){
            val accepted=runCatching{
                check(SourceIndexParser.safe(address)&&!ProviderRetirement.isRetired(address))
                SourceIndexDb(app).use{db->
                    db.add(address,URI(address).host.orEmpty(),"CREATORS","generic")
                    val source=checkNotNull(db.exactSource(address))
                    check(source.area=="CREATORS"&&source.adapter=="generic")
                    SiteControls.setSync(app,address,true)
                    db.enable(address,true)
                }
                CreatorNames.remember(app,address.substringAfterLast('/'),"CREATORS",true)
                SiteRunControl.start(app,address,"CREATORS")
            }
            a.runOnUiThread{
                if(!a.isFinishing&&!a.isDestroyed)accepted.fold({started->
                    onDone(true,if(started)"Creator followed. History requested."
                        else "Creator followed. Check history in its source controls.")
                },{onDone(false,"Creator profile could not be confirmed")})
            }
        }
    }

    /** The Search input is also the sole Add input. No second tab or form. */
    fun enrollFromSearch(a:Activity,raw:String,status:TextView,done:()->Unit) =
        enrollFromSearch(a, raw, { status.text = it }, done)

    fun enrollFromSearch(a:Activity,raw:String,report:(String)->Unit,done:()->Unit){
            val url=raw.trim()
            if(RegistrationMedia.removedGallerySource(url)){
                report(RegistrationMedia.GALLERY_SOURCE_REMOVED);return
            }
            if(url.startsWith("magnet:?xt=urn:btih:",true)){
                AlertDialog.Builder(a).setTitle("Select torrent content type")
                    .setItems(arrayOf("Game / visual novel","Video","EPUB book")){_,type->
                        val folder=arrayOf("Games","Videos","Books")[type]
                        ResourceDownloads.route(a,url,folder)
                        report("Torrent queued under "+folder+" · file selection")
                        done()
                    }.setNegativeButton("Cancel",null).show()
                return
            }
            if(!GalleryListing.retainable(url)){
                report("Use Downloads → Add a link to inspect this item without saving a website.")
                return
            }
            val filename=SelectedOriginalDestination.exactFilename(url)
            if(filename!=null){
                val area=SelectedOriginalDestination.areaForName(filename,"")
                if(area==null){
                    report("Select the original's existing module; generic archives have no unique content type")
                    return
                }
                val folder=ModuleOriginalAgents.folder(area)
                ResourceDownloads.route(a,url,folder)
                report("File transfer requested in "+folder+" · see Downloads for results")
                return
            }
            val proposed=guess(url)
            if(proposed!=null)review(a,url,proposed,report,done)
            else if(CreatorArchives.parseCreatorUrl(url)!=null)review(a,url,Kind.ASSETS,report,done)
            else if (AdaptiveProviderActions.supports(url)) {
                if(AdaptiveProviderActions.websiteAddress(url)==null){
                    report(AdaptiveProviderActions.CLEAN_WEBSITE);return
                }
                chooseProviderModule(a){area->
                    report("Finding original download route")
                    thread(name="nexus-provider-discovery"){
                        val result=runCatching{AdaptiveProviderActions.enroll(a.applicationContext,url,area)}
                        a.runOnUiThread{
                            if(a.isFinishing||a.isDestroyed)return@runOnUiThread
                            result.onSuccess{
                                report("${it.area} · ${it.entries.size} items registered");done()
                            }.onFailure{report(AdaptiveProviderActions.statusLabel(it.message))}
                        }
                    }
                }
            }
            else if(SearchRanking.validUrl(url)){
                AlertDialog.Builder(a).setTitle("Choose content type")
                    .setItems(Kind.values().map{it.label}.toTypedArray()){_,which->
                        review(a,url,Kind.values()[which],report,done)
                    }.setNegativeButton("Cancel",null).show()
            }else report("Enter a valid site or profile URL")
    }
    internal fun chooseProviderModule(a:Activity,onSelected:(String)->Unit){
        val modules=AdaptiveProviderRouting.modules.entries.toList()
        AlertDialog.Builder(a).setTitle("Add website to")
            .setItems(modules.map{it.value}.toTypedArray()){_,which->onSelected(modules[which].key)}
            .setNegativeButton("Cancel",null).show()
    }

    fun render(a:Activity,p:LinearLayout,done:()->Unit){
        p.addView(ui.text(a,"Add a source",23f,ui.white,true),ui.lp(a,14))
        p.addView(ui.text(a,"Enter a creator or website to review the available source and download choices.",
            12f,ui.secondary),ui.lp(a,5))
        val box=ui.card(a)
        val field=EditText(a).apply{
            hint="https://…";setSingleLine(true);textSize=16f
            setTextColor(ui.white);setHintTextColor(ui.secondary)
        }
        box.addView(field,ui.lp(a,0))
        val status=ui.text(a,"",12f,ui.secondary)
        box.addView(ui.action(a,"REVIEW SOURCE",true){
            enrollFromSearch(a,field.text.toString().trim(),status,done)
        },ui.lp(a,8))
        box.addView(status,ui.lp(a,8))
        p.addView(box,ui.lp(a,11))
    }
}
