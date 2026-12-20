package com.asterion.nexus

import com.azrael.pixivdumpsync.*
import java.net.URI
import java.net.URLDecoder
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
    private fun wholeWatch(uri:URI,route:Route):Route {
        // VideoDb removes webpage fragments, so it cannot faithfully queue
        // a search result that explicitly selected a temporal excerpt.
        val timed=uri.rawFragment.orEmpty().split('&').any{field->
            val delimiter=field.indexOf('=')
            delimiter>0&&URLDecoder.decode(field.substring(0,delimiter),"UTF-8").equals("t",true)
        }
        require(!timed){"Choose the complete video file, not a fragment."}
        return route
    }

    fun route(url:String,area:String,kind:String,filename:String?,queued:Boolean,
              recordedOrigin:String?=null,indexedPublisher:String?=null):Route {
        if(queued)return Route.ALREADY_TRACKED
        require(!RegistrationMedia.removedGallerySource(url,recordedOrigin,indexedPublisher)){
            RegistrationMedia.GALLERY_SOURCE_REMOVED
        }
        if(url.startsWith("magnet:?",true))return Route.TORRENT
        val uri=URI(url)
        require(uri.scheme.equals("https",true)&&uri.userInfo==null&&uri.host!=null){"Invalid selected HTTPS source"}
        val path=uri.path.orEmpty().lowercase(Locale.ROOT)
        if(path.endsWith(".torrent"))return Route.TORRENT
        val exact=SelectedOriginalDestination.exactFilename(url)
        if(exact==null&&(kind.equals("torrent",true)||filename.orEmpty().endsWith(".torrent",true))){
            // A result without a concrete descriptor is not an automatic transfer.
            // The donor's metadata resolver opens the actual selection flow.
            return Route.TORRENT
        }
        val actual=if(exact==null)area else SelectedOriginalDestination.areaForName(exact,area)
            ?:error("Choose a specialist category for this original archive")
        if(actual=="COSPLAY"||exact==null&&ApprovedCosplayActions.isApprovedSelection(url))return Route.GALLERY
        // The selected original may live on a neutral CDN. Its retained
        // publisher still excludes picture-only records from all video lanes.
        // This is a denial check, not a way to authorize a different origin.
        val pictureOrigin=RegistrationMedia.pictureOnlyPublisher(recordedOrigin)||
            RegistrationMedia.pictureOnlyPublisher(indexedPublisher)
        if(exact!=null){
            // A signed URL with a known file suffix is still a file, even
            // when the public server-side URL-import policy rejects its token.
            if(RegistrationMedia.videoArea(actual)){
                require(!pictureOrigin&&RegistrationMedia.mayUseModule(url,actual)){RegistrationMedia.PICTURE_WEBSITE}
                // VideoDb stores a whole original, not an excerpt. Do not
                // silently strip an owner-visible fragment at normalization.
                require(uri.rawFragment==null){"Choose the complete video file, not a fragment."}
                return Route.WEB_VIDEO
            }
            if(actual=="ASSETS"&&kind=="model"&&!filename.isNullOrBlank())return Route.MODEL_ORIGINAL
            return Route.PUBLIC_FILE
        }
        if(actual=="BOOKS"&&NovelEpubParser.supportedSeries(url))return Route.BOOK_SERIES
        if(actual=="BOOKS"&&kind.equals("epub",true)&&wikiEpub(uri,filename))return Route.PUBLIC_FILE
        if(actual=="COMICS")return Route.COMIC_SERIES
        if(actual=="ASSETS"&&kind=="model"&&!filename.isNullOrBlank())return Route.MODEL_ORIGINAL
        require(!RegistrationMedia.videoArea(actual)||!pictureOrigin&&!RegistrationMedia.pictureResult(url)){
            RegistrationMedia.PICTURE_WEBSITE
        }
        if(SelectedVideoRouter.isSelectedVideo(actual,url,kind))return wholeWatch(uri,Route.NATIVE_VIDEO)
        if(kind=="video"||actual=="VIDEOS"){
            require(!pictureOrigin&&!RegistrationMedia.pictureOnlyPublisher(url)){RegistrationMedia.PICTURE_WEBSITE}
            return wholeWatch(uri,Route.WEB_VIDEO)
        }
        require(actual in ModuleOriginalAgents.MODULES||actual in setOf("KOIKATSU","GALLERY","VIDEO")){"No supported acquisition category"}
        return Route.AUTHORIZED_ITEM
    }
}
