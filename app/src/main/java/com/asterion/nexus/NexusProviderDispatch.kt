package com.asterion.nexus

import com.azrael.pixivdumpsync.*
import java.net.URI
import java.util.Locale

/** Dispatches existing provider adapters rather than introducing a second acquisition engine. */
internal object NexusProviderDispatch {
    enum class Route { ALREADY_TRACKED,TORRENT,GALLERY,BOOK_SERIES,COMIC_SERIES,NATIVE_VIDEO,WEB_VIDEO,MODEL_ORIGINAL,PUBLIC_FILE,AUTHORIZED_ITEM }
    // The existing Wikisource catalogue returns a real EPUB export endpoint
    // without an .epub path suffix. Admit only that exact public route;
    // OriginalFileReceipt still validates the downloaded payload.
    private fun wikiEpub(uri:URI,filename:String?):Boolean{
        if(uri.host!="ws-export.wmcloud.org"||uri.path!="/"||uri.port !in setOf(-1,443)||
            uri.fragment!=null||filename?.endsWith(".epub",true)!=true)return false
        val pairs=uri.rawQuery.orEmpty().split('&').map{it.substringBefore('=') to it.substringAfter('=',"")}
        return pairs.size==3&&pairs.map{it.first}.toSet()==setOf("lang","format","page")&&
            pairs.toMap()["lang"]=="en"&&pairs.toMap()["format"]=="epub"&&
            pairs.toMap()["page"].orEmpty().isNotBlank()
    }
    fun route(url:String,area:String,kind:String,filename:String?,queued:Boolean):Route {
        if(queued)return Route.ALREADY_TRACKED
        if(url.startsWith("magnet:?",true))return Route.TORRENT
        val uri=URI(url)
        require(uri.scheme.equals("https",true)&&uri.userInfo==null&&uri.host!=null){"Invalid selected HTTPS source"}
        val path=uri.path.orEmpty().lowercase(Locale.ROOT)
        if(path.endsWith(".torrent"))return Route.TORRENT
        if(kind.equals("torrent",true)||filename.orEmpty().endsWith(".torrent",true)){
            // A result without a concrete descriptor is not an automatic transfer.
            // The donor's metadata resolver opens the actual selection flow.
            return Route.TORRENT
        }
        if(area=="COSPLAY")return Route.GALLERY
        if(area=="BOOKS"&&NovelEpubParser.supportedSeries(url))return Route.BOOK_SERIES
        if(area=="BOOKS"&&kind.equals("epub",true)&&wikiEpub(uri,filename))return Route.PUBLIC_FILE
        if(area=="COMICS"&&!TeraBoxRemoteOriginals.verifiedPublicFileLink(url))return Route.COMIC_SERIES
        if(area=="ASSETS"&&kind=="model"&&!filename.isNullOrBlank())return Route.MODEL_ORIGINAL
        if(SelectedVideoRouter.isSelectedVideo(area,url,kind))return Route.NATIVE_VIDEO
        if(kind=="video"||area=="VIDEOS")return Route.WEB_VIDEO
        if(TeraBoxRemoteOriginals.verifiedPublicFileLink(url))return Route.PUBLIC_FILE
        require(area in setOf("ARTWORK","BOOKS","COMICS","GAMES","ASSETS","CREATORS","X","KOIKATSU","PIXIV","GALLERY","VIDEO","VIDEOS")){"No supported acquisition category"}
        return Route.AUTHORIZED_ITEM
    }
}
