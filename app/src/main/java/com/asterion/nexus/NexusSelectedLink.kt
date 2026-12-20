package com.asterion.nexus

import com.asterion.videoflow.NexusDirectAcquisition
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.pixivdumpsync.*
import java.net.URI

/** Pasting a locator is not subscription, synchronization or authority to
 * discard its query or fragment. Only deliberately public, recognized item
 * addresses enter donor queues which persist the URL. */
internal object NexusSelectedLink {
    enum class Route { DIRECT_VIDEO, NATIVE, ONE_OFF, UNSUPPORTED }
    data class Plan(val route:Route,val area:String?=null,val kind:String="",val name:String?=null,
                    val issue:String?=null)
    private val publicArguments=Regex("""(?i)(?:id|v|video|episode|chapter|page|p|lang|format)=[a-z0-9_-]{1,48}""")
    private fun blocked(reason:String)=Plan(Route.UNSUPPORTED,issue=reason)
    fun plan(address:String):Plan{
        if(address.startsWith("magnet:?xt=urn:btih:",true)){
            val id=address.drop("magnet:?xt=urn:btih:".length).substringBefore('&')
            return if(id.matches(Regex("(?i)(?:[0-9a-f]{40}|[a-z2-7]{32})"))&&address.length<=4096&&
                !address.any{it.isISOControl()})Plan(Route.NATIVE,kind="torrent")
            else blocked("Check the selected magnet link.")
        }
        val web=AdaptiveProviderUrl.parse(address)
            ?:return blocked("Paste a public HTTPS item or a supported torrent link.")
        if(address.toByteArray(Charsets.UTF_8).size>=4096)
            return blocked("This item address is too long to retain safely.")
        if(RegistrationMedia.removedGallerySource(address))return blocked(RegistrationMedia.GALLERY_SOURCE_REMOVED)
        if(ProviderRetirement.isRetired(address))return blocked("This website is no longer supported.")
        val uri=runCatching{URI(address)}.getOrNull()
            ?:return blocked("Check the original address.")
        if(uri.host.isNullOrBlank()||uri.rawUserInfo!=null||uri.scheme!="https")
            return blocked("Choose a public HTTPS item without embedded credentials.")
        val file=SelectedOriginalDestination.exactFilename(address)
        val direct=NexusDirectAcquisition.admissionProblem(address)==null&&
            !AdaptiveProviderActions.isMediaDescription(address)
        if(uri.rawFragment!=null&&(direct||file!=null))
            return blocked("This file link selects a fragment. Choose the complete original or an item page.")
        if(direct)return Plan(Route.DIRECT_VIDEO,"VIDEOS")
        val public=uri.rawFragment==null&&uri.rawQuery?.split('&')?.all{publicArguments.matches(it)}!=false
        if(file!=null){
            if(file.endsWith(".torrent",true))
                return if(public)Plan(Route.NATIVE,kind="torrent",name=file)
                    else blocked("Use a public torrent descriptor or its magnet link.")
            // A PDF is an input: only the owner can decide whether to make
            // a written EPUB or an illustrated ZIP. Don't default to text.
            val detected=SelectedOriginalDestination.areaForName(file,"")
                .takeUnless{file.endsWith(".pdf",true)}
            if(!public){
                val ext=file.substringAfterLast('.').lowercase()
                if(com.azrael.galleryflow.AdaptiveFileFormat.fromName(file)==null&&
                    ext !in setOf("zip","rar","7z","jpg","jpeg","png","webp","gif","avif"))
                    return blocked("This signed format needs its provider’s original download route.")
                return Plan(Route.ONE_OFF,detected,"file",file)
            }
            return Plan(Route.NATIVE,detected,"file",file)
        }
        if(public){
            if(AdultGalleryActions.isAlbum(address,address))return Plan(Route.NATIVE,"ARTWORK","album")
            if(ApprovedCosplayActions.isApprovedSelection(address))return Plan(Route.NATIVE,"COSPLAY","gallery")
            if(SelectedVideoRouter.isSelectedVideo("VIDEOS",address))return Plan(Route.NATIVE,"VIDEOS","video")
            if(NovelEpubParser.supportedSeries(address))return Plan(Route.NATIVE,"BOOKS","epub")
            if(NhentaiChapters.isGallery(address)||BookEntryPolicy.series(address))
                return Plan(Route.NATIVE,"COMICS","comic_series")
            if(XXXClubTorrentSource.isDetail(address))return Plan(Route.NATIVE,"VIDEOS","torrent")
        }
        if(!AdaptiveProviderActions.supports(address))
            return blocked("Open the exact item in its provider module. This link cannot be safely added as a website.")
        if(web.encodedPath=="/"&&uri.rawQuery==null&&uri.rawFragment==null)
            return blocked("Choose a specific item, or index this website.")
        return Plan(Route.ONE_OFF)
    }

    fun modules(plan:Plan)=AdaptiveProviderRouting.modules.filterKeys{area->
        when(plan.kind){
            "torrent"->area in setOf("GAMES","VIDEOS","BOOKS","ASSETS")
            "file"->when(plan.name?.substringAfterLast('.')?.lowercase()){
                "pdf"->area=="BOOKS"||area=="COMICS"
                "zip"->area in setOf("ASSETS","GAMES","AUDIO","COMICS")
                "rar","7z"->area in setOf("ASSETS","GAMES","AUDIO")
                else->plan.name?.let{SelectedOriginalDestination.areaForName(it,area)==area}==true
            }
            else->true
        }
    }
    fun nativeEntry(address:String,area:String):NexusUnifiedEntry{
        val selected=plan(address)
        require(selected.route==Route.NATIVE&&
            (area==selected.area||selected.area==null&&area in modules(selected)))
        val uri=URI(address)
        val title=selected.name?:uri.path.orEmpty().trimEnd('/').substringAfterLast('/')
            .replace('-',' ').replace('_',' ').take(120).ifBlank{uri.host?:"Selected torrent"}
        return NexusUnifiedEntry(title,"",uri.host?:"Torrent",web=address,area=area,kind=selected.kind,
            origin=address,filename=selected.name)
    }
}
