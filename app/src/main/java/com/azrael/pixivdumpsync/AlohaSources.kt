package com.azrael.pixivdumpsync

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.*
import android.text.Editable
import android.text.TextWatcher
import com.azrael.galleryflow.AdapterRegistry
import com.azrael.galleryflow.GalleryDb
import com.azrael.galleryflow.MediaKind
import com.azrael.galleryflow.ProviderWebActivity
import com.azrael.galleryflow.SyncForegroundService
import com.azrael.galleryflow.SyncMode
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoEngine
import kotlin.concurrent.thread

/** User-approved provider subset (Pornhits, duplicate OMG, Porn Pics, Celeb.st and CamStreams retired) from the four identical Aloha exports.
 * Previously supported sources remain in their original native engines. Rejected
 * personal, utilities, reference and unrelated bookmarks are not registered.
 */
enum class AlohaArea { ARTWORK, COSPLAY, VIDEOS, ADULT, HENTAI, COMICS, BOOKS, GAMES, TORRENTS, ASSETS, REFERENCE, STUDY }
data class AlohaSite(val name:String,val url:String,val area:AlohaArea){
    internal val mediaKind:MediaKind? get()=RegistrationMedia.kind(url,area.name)
    internal val videoDefault:Boolean get()=host=="notfans.com" ||
        (mediaKind==MediaKind.VIDEO && (area==AlohaArea.ADULT || area==AlohaArea.HENTAI))
    val host:String get()=runCatching{java.net.URI(url).host.orEmpty().removePrefix("www.")}.getOrDefault("")
}
object AlohaSources {
    private val sourceRows="""4KHD|https://www.4khd.com/|COSPLAY
Everia|https://everia.club/cosplay-gallery/|COSPLAY
Buondua|https://buondua.com/|COSPLAY
CosplayTele|https://cosplaytele.com/|COSPLAY
Kiutaku|https://kiutaku.com/|COSPLAY
NotFans|https://notfans.com/|ADULT
Archivebate|https://archivebate.com/|ADULT
LiveCamRips|https://livecamrips.to/|ADULT
DSYSAV|https://dsysav.com/en|ADULT
PimpBunny Videos|https://pimpbunny.com/|ADULT
xChina|https://en.xchina.co/|ADULT
Bubblecum|https://www.bubblecum.lol/|ADULT
FreePornVideos|https://www.freepornvideos.xxx/|ADULT
Porneec|https://porneec.com/|ADULT
PornBuz|https://pornbuz.com/|ADULT
WatchPorn|https://watchporn.to/|ADULT
FullPorner|https://fullporner.com/|ADULT
Pornhub|https://www.pornhub.com/|ADULT
EPORNER|https://www.eporner.com/|ADULT
XXXi|https://xxxi.porn/|ADULT
HQPornerxxx|https://hqpornerxxx.com/|ADULT
Jav Guru|https://jav.guru/|ADULT
Roshy JAV|https://roshy.tv/category/decensored-6/|ADULT
TaiAV|https://taiav.com/cn/|ADULT
JAVIDEO|https://javideo.net/en/|ADULT
PornPics|https://www.pornpics.com/|ADULT
GirlsTop|https://en.girlstop.info/|ADULT
ErosBerry|https://erosberry.com/|ADULT
XXXClub|https://xxxclub.to/|TORRENTS
OneJAV|https://onejav.com/|TORRENTS
Hentai Bros|https://hentaibros.net/|HENTAI
OnlyHentai|https://www.onlyhentaistuff.com/|HENTAI
Uncensored Hentai|https://uncensoredhentai.xxx/|HENTAI
3DHentai|https://3dhentaix.com/|HENTAI
Rule34 videos|https://rule34video.com/|HENTAI
MangaDex (English)|https://mangadex.org/|COMICS
Freeweb Novel|https://freewebnovel.com/home|BOOKS
NovelBuddy|https://novelbuddy.me/home|BOOKS
ReadNovelFull|https://readnovelfull.com/|BOOKS
NHentai mirror|https://nhentai.xxx/language/english/|COMICS
Sukebei Nyaa|https://sukebei.nyaa.si/|TORRENTS
MP4Directs light novels|https://mp4directs.com/|BOOKS
NHentai|https://nhentai.net/language/english/|COMICS
BepisDB Koikatsu|https://db.bepis.moe/koikatsu|ASSETS""".trimIndent()
    val all:List<AlohaSite> by lazy{
        sourceRows.lines().filter{it.isNotBlank()}.map{line->
            val parts=line.split('|')
            require(parts.size==3){"Broken Aloha catalog row"}
            AlohaSite(parts[0],parts[1],AlohaArea.valueOf(parts[2]))
        }.also{sites->
            require(sites.size==44 && sites.distinctBy{it.url}.size==44){"Incorrect approved Aloha source set"}
            require(sites.none{it.url.contains("slot-id=")}){"Do not publish personal calendar URL"}
        }
    }
    // Native Pixiv, gallery, video, Koikatsu and torrent sources are not duplicated as
    // supplemental bookmark rows. Their original engines and saved data stay intact.
    internal val alreadyIntegratedHosts=setOf("4khd.com","buondua.com","cosplaytele.com",
        "kiutaku.com","everia.club","watchporn.to","pornhub.com","eporner.com",
        "sukebei.nyaa.si","db.bepis.moe")
    val additions:List<AlohaSite> get()=all.filterNot{
        val siteHost=it.host.removePrefix("m.").removePrefix("fr.")
        siteHost in alreadyIntegratedHosts
    }
    fun by(vararg areas:AlohaArea):List<AlohaSite> =
        all.filter{it.area in areas}.distinctBy{it.url}

    fun browse(a:Activity,site:AlohaSite){
        if(site.area==AlohaArea.ASSETS && site.host=="gumroad.com"){
            a.startActivity(Intent(a,AssetMarketplaceActivity::class.java)
                .putExtra(AssetMarketplaceActivity.EXTRA_URL,site.url))
            return
        }
        val destination=when(site.area){
            AlohaArea.ARTWORK->"Artwork"
            AlohaArea.COSPLAY->"Cosplay"
            AlohaArea.VIDEOS->"Videos"
            AlohaArea.ADULT,AlohaArea.HENTAI->if(site.mediaKind==MediaKind.IMAGE)"Artwork" else "Videos"
            AlohaArea.COMICS->"Comics"
            AlohaArea.BOOKS->"Books"
            AlohaArea.GAMES->"Games"
            AlohaArea.TORRENTS->"Torrents"
            AlohaArea.ASSETS->"Assets"
            AlohaArea.REFERENCE,AlohaArea.STUDY->"References"
        }
        a.startActivity(Intent(a,ProviderWebActivity::class.java)
            .putExtra(ProviderWebActivity.EXTRA_URL,site.url)
            .putExtra(ProviderWebActivity.EXTRA_FOLDER,destination))
    }

    private fun monitorVideo(a:Activity,site:AlohaSite,status:TextView){
        val app=a.applicationContext
        thread(name="nexus-selected-video-monitor"){
            val message=runCatching{
                val watched=VideoDb(app).use{
                    com.asterion.videoflow.VideoWatchCommands.save(app,it,site.url,site.name,monitor=true)
                }
                if(VideoEngine.launch(app,true,SiteControls.registrationKey(watched.address)))
                    site.name+" monitored. New video check requested."
                else site.name+" monitored. Resume checks in Downloads."
            }.getOrElse{"Could not confirm this listing. Reopen its source settings."}
            a.runOnUiThread{if(!a.isFinishing&&!a.isDestroyed)status.text=message}
        }
    }

    private fun monitor(a:Activity,site:AlohaSite,status:TextView){
        when(site.area){
            AlohaArea.COSPLAY,AlohaArea.ARTWORK->{
                // Pixiv is an account-specific native engine, not a generic GalleryFlow site.
                if(site.host=="pixiv.net"){browse(a,site);return}
                status.text="Connecting "+site.name+" to existing Kyora source adapters…"
                thread(name="aloha-follow-gallery"){
                    val result=runCatching{
                        val entity=com.azrael.galleryflow.GalleryRequestScope.resolve(a.applicationContext,site.url)
                        GalleryDb(a).use{it.ensureManualEntity(entity)}
                        entity
                    }
                    a.runOnUiThread{
                        result.onSuccess{entity->
                            status.text=runCatching{
                                com.azrael.galleryflow.GalleryRequestLedger.launch(a,SyncMode.BACKFILL,entity)
                                site.name+" backfill requested. See Downloads for results."
                            }.getOrElse{"Could not start this backfill. Open Downloads to retry."}
                        }.onFailure{status.text="Site could not be indexed: "+it.message}
                    }
                }
            }
            AlohaArea.ADULT->{
                if(AdultGalleryActions.owns(site.url)){
                    status.text=AdultGalleryActions.checkNew(a,site.url)
                    return
                }
                monitorVideo(a,site,status)
            }
            AlohaArea.VIDEOS,AlohaArea.HENTAI->monitorVideo(a,site,status)
            AlohaArea.ASSETS->{
                if(site.host=="db.bepis.moe"){
                    a.startActivity(Intent(a,KoikatsuCardActivity::class.java))
                    status.text="Native Koikatsu card search opened"
                }else{browse(a,site);status.text="Browse and select any accessible original asset"}
            }
            AlohaArea.COMICS->{
                browse(a,site)
                status.text="Chapter ZIP download for this site requires a verified adapter; existing Toonily/MangaRead downloads are preserved."
            }
            AlohaArea.TORRENTS->{
                val feed=when(site.host){
                    "xxxclub.to"->"XXXCLUB"
                    "onejav.com"->"ONEJAV"
                    "sukebei.nyaa.si"->"SUKEBEI"
                    else->null
                }
                if(feed==null)status.text="Unsupported torrent source"
                else {
                    val started=TorrentSourceBackfill.startSite(a.applicationContext,feed)
                    status.text=if(started)"Torrent catalog check started · "+site.name
                        else "Torrent catalog already running or paused · "+site.name
                }
            }
            AlohaArea.BOOKS,AlohaArea.GAMES->{
                browse(a,site)
                status.text="Browse source; native EPUB/game transfer requires a directly resolved original URL."
            }
            AlohaArea.REFERENCE,AlohaArea.STUDY->{
                browse(a,site)
                status.text="Reference opened; this is not a download provider"
            }
        }
    }

    /** All approved provider entries feed one preview-first native surface.
     * No site spinner, provider-by-provider list UI, or browser redirection.
     * Source/login maintenance remains available through its dedicated dialog.
     * Original integrated downloader components stay intact.
     */
    fun render(a:Activity,parent:LinearLayout,areas:List<AlohaArea>,heading:String){
        val scope=areas.filter{it !in setOf(AlohaArea.REFERENCE,AlohaArea.STUDY)}
            .map{it.name}.distinct()
        if(scope.isEmpty())return
        SourceIndexPanel.render(a,parent,scope,heading)
    }

}
