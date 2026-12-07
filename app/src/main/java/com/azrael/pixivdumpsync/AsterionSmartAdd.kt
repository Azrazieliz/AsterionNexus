package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.widget.*
import com.azrael.galleryflow.AdapterRegistry
import com.azrael.galleryflow.GalleryDb
import com.azrael.galleryflow.SiteLoginActivity
import com.azrael.galleryflow.SyncMode
import com.azrael.galleryflow.SyncForegroundService as GalleryService
import com.asterion.videoflow.VideoDb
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
        val p=a.getSharedPreferences("asterion_custom_site_enrollment",0)
        val key=kind.name+"|"+address
        val current=p.getStringSet("sites",emptySet()).orEmpty().toMutableSet()
        current.add(key)
        p.edit().putStringSet("sites",current).putString("status_"+key,status).apply()
        val area=when(kind){
            Kind.PIXIV->"ARTWORK"
            Kind.X->"X"
            Kind.COSPLAY->"COSPLAY"
            Kind.PHOTO_ALBUM->"ADULT"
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
    private fun register(a:Activity,url:String,kind:Kind,report:(String)->Unit,done:()->Unit){
        val address=url.trim()
        if(!SearchRanking.validUrl(address)){
            report("Enter an HTTP(S) profile, collection, or provider URL")
            return
        }
        val app=a.applicationContext
        report("Adding to "+kind.label+"…")
        when(kind){
            Kind.PIXIV->{
                val ids=InputParser.parseUserIds(address)
                if(ids.isEmpty()){report("A Pixiv artist profile or ID is required");return}
                AppDb(a).use{db->ids.forEach{db.addArtist(it)}}
                record(a,kind,address,"Pixiv artists imported")
                report("Added "+ids.size+" Pixiv artists; start their backfill in Pixiv")
                done()
            }
            Kind.X->{
                if(!XPhotoQueue(a).use{it.addSource(address)}){
                    report("Invalid or already followed X account")
                    return
                }
                XPhotoScheduler.ensure(a)
                XPhotoEngine.start(a)
                record(a,kind,address,"X photo backfill queued")
                report("X account followed · backfill started");done()
            }
            Kind.COSPLAY->thread(name="asterion-enroll-gallery"){
                val result=runCatching{
                    val entity=AdapterRegistry.forUrl(address).resolveEntity(address)
                    GalleryDb(app).use{db->
                        db.addEntity(entity)
                        db.setSelected(entity.source,entity.stableId,true)
                        db.setLiveEnabled(entity.source,entity.stableId,true)
                    }
                    app.startForegroundService(Intent(app,GalleryService::class.java).apply{
                        action=GalleryService.ACTION_START
                        putExtra(GalleryService.EXTRA_MODE,SyncMode.BACKFILL.name)
                        putExtra(GalleryService.EXTRA_SITE_ID,entity.stableId)
                    })
                    entity.displayName
                }
                a.runOnUiThread {
                    result.onSuccess{
                        record(a,kind,address,"Gallery followed; backfill queued")
                        report(it+" · following and backfill queued");done()
                    }.onFailure{report("Gallery adapter error: "+it.message)}
                }
            }
            Kind.PHOTO_ALBUM->thread(name = "nexus-adult-photo-source") {
                val result = runCatching {
                    if (AdultGalleryActions.isAlbum(address, address))
                        AdultGalleryActions.selectedGallery(a, address, address, URI(address).host.orEmpty())
                    else {
                        require(AdultGalleryActions.owns(address)) { "Enter a supported photo provider URL" }
                        AdultGalleryActions.ensureIndex(app, address)
                        if (AdultGalleryActions.automaticCatalogAllowed(address)) {
                            SourceIndex.refreshSitePreview(app, "ADULT", address)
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
            Kind.VIDEO->{
                val archived=CreatorArchives.parseCreatorUrl(address)
                if(archived!=null){
                    CreatorArchiveStore.set(a,archived,true)
                    CreatorArchiveScheduler.ensure(a)
                    CreatorArchiveScheduler.scanNow(a)
                    record(a,kind,address,"Creator archive follows · backfill queued")
                    report("Creator archive added; checking original attachments");done()
                    return
                }
                val saved=VideoDb(a).use{db->
                    val added=db.addWatch(address,Uri.parse(address).host.orEmpty())
                    val w=db.listWatches().firstOrNull{it.address==address}
                    if(w!=null)db.enableWatch(w.id,true)
                    added||w!=null
                }
                if(saved){
                    VideoEngine.launch(a,true)
                    record(a,kind,address,"Video monitoring and backfill queued")
                    report("Video source enabled; historical scan requested");done()
                } else report("Video site cannot be enrolled")
            }
            Kind.COMICS->{
                val domain=Uri.parse(address).host.orEmpty().removePrefix("www.")
                if(domain in setOf("nhentai.net","nhentai.xxx") &&
                    !NhentaiChapters.isGallery(address)){
                    report("Select an nHentai gallery /g/ID. Catalog listings cannot form one complete ZIP")
                    return
                }
                val path=Uri.parse(address).path.orEmpty().trim('/')
                if(path.isNotEmpty() && path !in listOf("","manga","serie","series","home")){
                    val title=path.substringAfterLast('/').ifBlank{"Series"}
                    ChapterQueue(a).use{it.enqueue(address,title)}
                    ChapterArchives.start(a)
                    record(a,kind,address,"Comic series ZIP queued")
                    report("Comic series added to chapter ZIP queue");done()
                }else{
                    record(a,kind,address,"Catalogued · a series URL is needed for backfill")
                    report("Saved as Comics. Provide a series URL to start a ZIP archive");done()
                }
            }
            Kind.BOOKS->{
                if(address.substringBefore('?').endsWith(".epub",true)){
                    ResourceDownloads.route(a,address,"Books")
                    record(a,kind,address,"EPUB download requested")
                    report("EPUB download queued");done()
                }else if(NovelEpubParser.supportedSeries(address)){
                    val series=Uri.parse(address).path.orEmpty().trim('/')
                        .substringAfterLast('/').replace('-', ' ').ifBlank{"Novel"}
                    NovelEpubService.enqueue(a,address,series)
                    record(a,kind,address,"Complete EPUB novel queued")
                    report("Novel chapters queued for EPUB assembly")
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
                    CreatorArchiveStore.set(a,archive,true)
                    CreatorArchiveScheduler.ensure(a)
                    CreatorArchiveScheduler.scanNow(a)
                    record(a,kind,address,"Creator archive followed · attachment backfill queued")
                    report("Creator archive added to 3D assets");done()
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
    fun followLinkedProfile(a:Activity,url:String,onDone:(String)->Unit){
        val parsed=CrossPlatformProfileParser.normalized(url)
        if(parsed==null){
            onDone("Not a supported creator-profile URL");return
        }
        val kind=guess(parsed.first)
        if(kind!=null){
            var status = ""
            register(a, parsed.first, kind, { status = it }) { onDone(status) }
            return
        }
        val archive=CreatorArchives.parseCreatorUrl(parsed.first)
        if(archive!=null){
            CreatorArchiveStore.set(a,archive,true)
            CreatorArchiveScheduler.ensure(a)
            CreatorArchiveScheduler.scanNow(a)
            onDone("Creator archive enrolled for backfill")
            return
        }
        // Creator platforms without a native API use the existing scoped
        // SourceIndex fallback and the account's already authorized session.
        SourceIndex.enroll(a.applicationContext,parsed.first,"CREATORS",
            Uri.parse(parsed.first).host.orEmpty(),false)
        CreatorNames.remember(a,parsed.first.substringAfterLast('/'),"CREATORS",true)
        onDone("Creator profile enrolled; originals and access checked by SourceIndex")
    }
    /** The Search input is also the sole Add input. No second tab or form. */
    fun enrollFromSearch(a:Activity,raw:String,status:TextView,done:()->Unit) =
        enrollFromSearch(a, raw, { status.text = it }, done)

    fun enrollFromSearch(a:Activity,raw:String,report:(String)->Unit,done:()->Unit){
            val url=raw.trim()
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
            val mediaFile=runCatching{
                com.azrael.galleryflow.AdaptiveProviderUrl.parse(url)?.let{
                    TeraBoxRemoteOriginals.hasKnownFileExtension(it.pathSegments.lastOrNull().orEmpty())
                }==true
            }.getOrDefault(false)
            if(mediaFile && !AdaptiveProviderActions.isMediaDescription(url)){
                val format=com.azrael.galleryflow.AdaptiveFileFormat.fromUrl(url)
                val path=URI(url).path.lowercase(java.util.Locale.ROOT)
                val folder=when{
                    format!=null->format.category
                    path.endsWith(".torrent")->"Games"
                    SourceIndexParser.kind(url,"")=="video"->"Videos"
                    SourceIndexParser.kind(url,"")=="image"->"Artwork"
                    SourceIndexParser.kind(url,"")=="audio"->"Audio"
                    SourceIndexParser.kind(url,"") in setOf("model","creative")->"Assets"
                    SourceIndexParser.kind(url,"")=="mod"->"Games"
                    else->null
                }
                if(folder==null){
                    report("Select the original's existing module; generic archives have no unique content type")
                    return
                }
                ResourceDownloads.route(a,url,folder.replaceFirstChar{it.uppercase()})
                report("File transfer requested in "+folder+" · see Downloads for results")
                return
            }
            val proposed=guess(url)
            if(proposed!=null)register(a,url,proposed,report,done)
            else if (AdaptiveProviderActions.supports(url)) {
                report("Discovering provider")
                thread(name = "nexus-provider-discovery") {
                    val result = runCatching { AdaptiveProviderActions.enroll(a.applicationContext, url) }
                    a.runOnUiThread {
                        if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                        result.onSuccess {
                            report("${it.area} · ${it.entries.size} items · provider procedure v${it.revision}")
                            done()
                        }.onFailure { report(it.message ?: "Provider discovery failed") }
                    }
                }
            }
            else if(SearchRanking.validUrl(url)){
                AlertDialog.Builder(a).setTitle("Choose content type")
                    .setItems(Kind.values().map{it.label}.toTypedArray()){_,which->
                        register(a,url,Kind.values()[which],report,done)
                    }.setNegativeButton("Cancel",null).show()
            }else report("Enter a valid site or profile URL")
    }
    fun render(a:Activity,p:LinearLayout,done:()->Unit){
        p.addView(ui.text(a,"Add a source",23f,ui.white,true),ui.lp(a,14))
        p.addView(ui.text(a,"Enter a creator or site URL. It stays in its category and syncs with that module.",
            12f,ui.secondary),ui.lp(a,5))
        val box=ui.card(a)
        val field=EditText(a).apply{
            hint="https://…";setSingleLine(true);textSize=16f
            setTextColor(ui.white);setHintTextColor(ui.secondary)
        }
        box.addView(field,ui.lp(a,0))
        val status=ui.text(a,"",12f,ui.secondary)
        box.addView(ui.action(a,"SAVE SOURCE & SYNC",true){
            enrollFromSearch(a,field.text.toString().trim(),status,done)
        },ui.lp(a,8))
        box.addView(status,ui.lp(a,8))
        p.addView(box,ui.lp(a,11))
    }
}
