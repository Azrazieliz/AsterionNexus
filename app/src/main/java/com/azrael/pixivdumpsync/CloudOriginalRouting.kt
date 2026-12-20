package com.azrael.pixivdumpsync

import android.content.Context

/** Single honest contract for selected public originals.
 *
 * Cloud-only means no Android DownloadManager, MediaStore or hidden local
 * fallback may be used. The remote-import queue owns an encrypted canonical
 * reservation and only credits full receipt after TeraBox confirms the file.
 * Publisher pages, HLS, protected sources and generated archives require a
 * separate cloud-capable resolver; they must not be mislabeled as saved.
 */
internal object CloudOriginalRouting {
    // Older native acquisition paths persist folder labels rather than
    // module IDs. Normalize those exact known labels before resolving the
    // account's existing configured destination category.
    fun category(module:String):String=when(module.trim().uppercase(java.util.Locale.ROOT).trim('/')){
        "VIDEO","VIDEOS","ADULT","HENTAI","PORN"->"videos"
        "COSPLAY","KYORA","GALLERY","GALLERYFLOW"->"kyora"
        "PIXIV","KUROHA"->"kuroha"
        "X"->"x"
        "COMICS","COMIC","MANGA","DOUJIN"->"comics"
        "BOOKS","BOOK","EPUB","NOVELS","NOVEL","LIGHT NOVELS"->"books"
        "GAMES","GAME","MODS","GAMES/MODS"->"games"
        "TORRENT","TORRENTS"->"torrents"
        "AUDIO","MUSIC","SOUND","VOICE","AUDIO/DOUJIN VOICE"->"audio"
        "IMAGE","IMAGES","ART","ARTWORK","ARTWORKS","ILLUSTRATIONS"->"images"
        "KOIKATSU"->"koikatsu"
        "CREATORS","CREATOR"->"creators"
        "ASSETS","3D","STUDIO","MMD","LIVE2D","ANIMATION",
        "ASSETS/KOIKATSU STUDIO","ASSETS/MMD","ASSETS/LIVE2D","ASSETS/ANIMATION"->"assets"
        else->"originals"
    }
    fun enqueue(context:Context,url:String,module:String,filename:String?=null,
                pinRemote:(id:String,accountScope:String)->Unit):Boolean{
        check(NduSettings.cloudOnly(context)){
            "Cloud original route requires cloud-only download mode"
        }
        check(NduSettings.configured(context)){
            "Connect TeraBox before queuing a cloud original"
        }
        // A server-side URL receipt cannot verify actual EPUB/ZIP chapter
        // structure. Reuse the existing private verified transfer path for
        // book outputs, without storing a second permanent copy.
        if(NexusBookOutputPolicy.required(module)!=null){
            val name=filename?:SelectedOriginalDestination.exactFilename(url)
                ?:throw IllegalArgumentException("Select the complete EPUB or illustrated ZIP/CBZ")
            NexusBookOutputPolicy.requireInputName(module,name)
            return NexusDownloadStaging.enqueue(context,url,module,name,null)!=null
        }
        require(TeraBoxRemoteOriginals.verifiedPublicFileLink(url)){
            "This selected source is not a public original HTTPS file URL; "+
                "it needs a cloud-capable source resolver, not a local fallback"
        }
        val account=NduSettings.accountScope(context)
        check(account.isNotBlank()){"Cloud account identity unavailable"}
        pinRemote(TeraBoxRemoteOriginals.identity(url),account)
        TeraBoxRemoteQueue(context).use{
            it.enqueue(context,url,category(module),filename,account)
        }
        // If Android delays JobScheduler, the encrypted durable row remains
        // available to the existing periodic retry and read-after-write pass.
        NduCloudScheduler.requestImmediate(context)
        return true
    }
}
