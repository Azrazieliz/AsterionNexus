package com.asterion.nexus

import android.app.Activity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.azrael.pixivdumpsync.AsterionAccountPanels
import com.azrael.pixivdumpsync.AsterionAcquisitionPanels
import com.azrael.pixivdumpsync.AsterionAdultHub
import com.azrael.pixivdumpsync.AsterionCosplayGallery
import com.azrael.pixivdumpsync.AsterionUnifiedFollowing
import com.azrael.pixivdumpsync.AssetsPanel
import com.azrael.pixivdumpsync.NocturneDesign
import com.azrael.pixivdumpsync.LatestSuggestionWork
import com.azrael.pixivdumpsync.UnifiedVideoFlowFeatures

internal enum class AcquisitionModule(val title:String, val symbol:Int) {
    // The donor's eight primary identities and original ordering. The extra
    // approved routes remain accessible in this same directory.
    AdultVideo("Porn",com.azrael.pixivdumpsync.R.drawable.ic_source_video),
    AnimatedVideo("Hentai",com.azrael.pixivdumpsync.R.drawable.ic_source_video),
    Models("Models",com.azrael.pixivdumpsync.R.drawable.ic_source_creator),
    Pixiv("Pixiv",com.azrael.pixivdumpsync.R.drawable.ic_source_pixiv),
    Social("X",com.azrael.pixivdumpsync.R.drawable.ic_source_x),
    Cosplay("Cosplay",com.azrael.pixivdumpsync.R.drawable.ic_source_kyora),
    Books("Books",com.azrael.pixivdumpsync.R.drawable.ic_source_toonily),
    Torrents("Torrents & Games",com.azrael.pixivdumpsync.R.drawable.ic_source_video),
    Assets("3D Assets",com.azrael.pixivdumpsync.R.drawable.ic_nexus_asset_cube),
    Video("Video links & sites",com.azrael.pixivdumpsync.R.drawable.ic_nexus_video_links),
    Artwork("Art websites",com.azrael.pixivdumpsync.R.drawable.ic_nexus_art_sites),
    Audio("Audio websites",com.azrael.pixivdumpsync.R.drawable.ic_nexus_audio_sites),
    Sources("Monitored sources",com.azrael.pixivdumpsync.R.drawable.ic_source_site);

    val summary:String get()=when(this){
        AdultVideo->"Video sites and albums"
        AnimatedVideo->"Animated series and clips"
        Video->"Direct links and monitored sites"
        Models->"People, aliases and followed profiles"
        Pixiv->"Artists and followed artwork"
        Social->"Accounts and public photo watches"
        Artwork->"Independent art website catalogues"
        Audio->"Audio originals and sources"
        Cosplay->"Gallery sources and following"
        Books->"Reading sources and acquisitions"
        Torrents->"Torrent and game acquisitions"
        Assets->"Meshes and character assets"
        Sources->"Source management"
    }
    val route: String get() = "Acquire:$name"
    val indexedArea:String? get()=when(this){
        AdultVideo->"ADULT";AnimatedVideo->"HENTAI";Cosplay->"COSPLAY";Pixiv->"ARTWORK"
        Social->"X";Books->"BOOKS";Torrents->"GAMES";Assets->"ASSETS"
        Artwork->"ARTWORK";Audio->"AUDIO";Video->"VIDEOS";else->null
    }

    companion object {
        fun forRoute(route: String): AcquisitionModule? = if(route=="Acquire:Creators") Sources else entries.firstOrNull { it.route == route }
        val primary:List<AcquisitionModule> get()=entries.filterNot{it in setOf(Video,Artwork,Audio,Sources)}
        fun forAdaptiveArea(area:String):AcquisitionModule?=when(area){
            "ARTWORK"->Artwork;"VIDEOS"->Video;"AUDIO"->Audio
            "COSPLAY"->Cosplay;"ADULT"->AdultVideo;"HENTAI"->AnimatedVideo
            "BOOKS","COMICS"->Books;"GAMES"->Torrents;"ASSETS"->Assets
            else->null
        }
        // Account workflows (especially Pixiv) are always distinct from
        // owner-added websites. Show each additional route exactly once.
        private val additional get()=listOf(Video,Artwork,Audio)
        // A monitored page is already configured, even if its automatic
        // checks are paused. It is not an adaptive provider registration.
        fun directoryAreas(adaptiveAreas:Set<String>,monitoredVideo:Boolean):Set<String> =
            if(monitoredVideo)adaptiveAreas+requireNotNull(Video.indexedArea) else adaptiveAreas
        fun visible(adaptiveAreas:Set<String>):List<AcquisitionModule> =
            primary+additional.filter{module->module.indexedArea?.let{it in adaptiveAreas}==true}
        fun setup(adaptiveAreas:Set<String>):List<AcquisitionModule> =
            additional.filterNot{it in visible(adaptiveAreas)}
    }
}

/** Keep the specialist source controls inside the Downloading navigation stack. */
@Composable
internal fun NexusAcquisitionModule(module: AcquisitionModule) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var panel by remember(module) { mutableStateOf<AcquisitionPanelView?>(null) }
    if(module==AcquisitionModule.Pixiv||module==AcquisitionModule.Social){
        val visible=nexusCreatorPreviewsEnabled()
        var previous by remember(module){mutableStateOf(visible)}
        DisposableEffect(module,visible){
            if(previous!=visible){
                previous=visible
                panel?.refresh()
            }
            onDispose{}
        }
    }
    DisposableEffect(lifecycle, module) {
        var paused = false
        val listener = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) paused = true
            if (event == Lifecycle.Event.ON_RESUME && paused) {
                paused = false
                panel?.refresh()
            }
        }
        lifecycle.addObserver(listener)
        onDispose { lifecycle.removeObserver(listener) }
    }
    val context=androidx.compose.ui.platform.LocalContext.current
    val activity=remember(context){
        generateSequence(context){(it as? android.content.ContextWrapper)?.baseContext}
            .take(16).filterIsInstance<Activity>().firstOrNull()
    }
    if(activity==null){
        androidx.compose.material3.Text("Open this source from the Nexus Downloads screen.")
        return
    }
    val pixivState=rememberSaveable(module.name,saver=Saver<AsterionAccountPanels.PixivPanelState,String>(
        save={it.save()},restore={AsterionAccountPanels.PixivPanelState.restore(it)}
    )){AsterionAccountPanels.PixivPanelState()}
    val panelState=rememberSaveable(module.name,saver=Saver<AsterionAcquisitionPanels.State,String>(
        save={it.save()},restore={AsterionAcquisitionPanels.State.restore(it)}
    )){AsterionAcquisitionPanels.State()}
    var volume by rememberSaveable(module.name){mutableStateOf<Long?>(null)}
    volume?.let{id->NexusVolumeReview(id){volume=null;panel?.refresh()}}
    val host=activity as? NexusPremiumHomeActivity
    val focused=host?.websiteFocus
    androidx.compose.runtime.key(module,focused,host?.websiteOpenVersion){
        AndroidView(
            factory = { AcquisitionPanelView(activity,module,focused,pixivState,panelState){volume=it}.also { panel = it } },
            modifier = Modifier.fillMaxSize().nestedScroll(rememberNestedScrollInteropConnection()),
            onReset = null,
            onRelease = { if (panel === it) panel = null },
            update = {}
        )
    }
}

private class AcquisitionPanelView(private val activity: Activity, private val module: AcquisitionModule,
                                   private val focusedWebsite:String?,
                                   private val pixivState:AsterionAccountPanels.PixivPanelState,
                                   panelState:AsterionAcquisitionPanels.State,
                                   reviewVolume:(Long)->Unit) : ScrollView(activity) {
    private val body = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        val inset = NocturneDesign.px(activity, 12)
        setPadding(inset, 0, inset, inset)
    }
    private val panels: AsterionAcquisitionPanels = AsterionAcquisitionPanels(activity, body, panelState, ::refresh, reviewVolume) { uri, mime, title ->
        NexusFileOpen.open(activity, uri, mime, title)
    }

    init {
        isFillViewport = true
        isNestedScrollingEnabled = true
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        body.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        addView(body)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refresh()
    }

    private var pixivLoad:LatestSuggestionWork?=null
    private var displayedArtistPage:Pair<String?,Int>?=null
    private var refreshPosted=false
    private enum class VideoSection(val title:String){DOWNLOAD("Download"),SITES("Sites"),SETTINGS("Settings")}
    private var videoSection=if(focusedWebsite==null)VideoSection.DOWNLOAD else VideoSection.SITES
    // A selected publisher link may include a private token. Retain the
    // unsubmitted draft only inside this live panel, never in saved state.
    private var videoDraft=""
    private fun alive()=isAttachedToWindow&&!activity.isFinishing&&!activity.isDestroyed

    override fun onScrollChanged(l:Int,t:Int,oldl:Int,oldt:Int){
        super.onScrollChanged(l,t,oldl,oldt)
        if(displayedArtistPage!=null)pixivState.position=t
    }

    override fun onDetachedFromWindow(){
        pixivLoad?.close();pixivLoad=null
        refreshPosted=false
        super.onDetachedFromWindow()
    }

    fun refresh(): Unit = activity.runOnUiThread {
        if(!alive()||refreshPosted)return@runOnUiThread
        refreshPosted=true
        if(body.childCount==0)body.addView(NocturneDesign.text(activity,"Opening "+module.title+"…",14f,NocturneDesign.secondary))
        post{
            refreshPosted=false
            if(!alive())return@post
            if(module==AcquisitionModule.Pixiv){
                val request=pixivLoad?:LatestSuggestionWork().also{pixivLoad=it}
                request.submit({AsterionAccountPanels.readPixivSnapshot(activity.applicationContext)}){token,result->
                    post{
                        if(alive()&&!refreshPosted&&pixivLoad===request&&request.isCurrent(token)){
                            // A busy catalogue must not snap back to the row
                            // the owner was reading before the query started.
                            result.onSuccess{renderPanel(scrollY,it)}.onFailure{renderFailure(it)}
                        }
                    }
                }
            }else renderPanel(scrollY,null)
        }
    }

    private fun renderFailure(failure:Throwable){
        if(!alive())return
        android.util.Log.w("NexusSpecialist","panel_failed module="+module.name+" type="+failure.javaClass.simpleName)
        body.removeAllViews()
        body.addView(NocturneDesign.text(activity,"Unable to open "+module.title,16f,NocturneDesign.white,true))
        body.addView(NocturneDesign.action(activity,"Retry",true){refresh()})
    }

    private fun renderPanel(position:Int,snapshot:AsterionAccountPanels.PixivSnapshot?){
        if(!alive())return
        try{
        body.removeAllViews()
        val adaptiveAreas=com.azrael.pixivdumpsync.AdaptiveProviderRouting.areas
            .filter{AcquisitionModule.forAdaptiveArea(it)==module}
        // Open the requested provider's real saved receipt before the
        // specialist's other controls, never an unrelated first result.
        val showCatalogue=module!=AcquisitionModule.Video||videoSection==VideoSection.SITES
        if(module==AcquisitionModule.Video){
            val sections=NocturneDesign.row(activity)
            VideoSection.entries.forEach{section->
                val chosen=section==videoSection
                sections.addView(NocturneDesign.action(activity,section.title,chosen){
                    if(alive()&&videoSection!=section){
                        videoSection=section
                        renderPanel(0,null)
                    }
                }.apply{isSelected=chosen},LinearLayout.LayoutParams(0,-2,1f))
            }
            body.addView(sections,NocturneDesign.lp(activity,8))
        }
        if(showCatalogue&&focusedWebsite!=null&&adaptiveAreas.isNotEmpty()){
            com.azrael.pixivdumpsync.SourceIndexPanel.renderAdaptive(activity,body,adaptiveAreas,focusedWebsite)
        }
        when (module) {
            AcquisitionModule.Pixiv -> AsterionAccountPanels.pixiv(activity,body,::refresh,
                checkNotNull(snapshot),pixivState)
            AcquisitionModule.Social -> AsterionUnifiedFollowing.x(activity, body, ::refresh)
            AcquisitionModule.Cosplay -> AsterionCosplayGallery.render(activity, body, ::refresh)
            AcquisitionModule.Video -> when(videoSection){
                VideoSection.DOWNLOAD -> UnifiedVideoFlowFeatures.urlEntry(activity,body,initial=videoDraft,
                    onDraft={videoDraft=it},onAccepted={videoDraft=""})
                VideoSection.SITES -> UnifiedVideoFlowFeatures.sources(activity,body,::refresh)
                VideoSection.SETTINGS -> UnifiedVideoFlowFeatures.settings(activity,body)
            }
            AcquisitionModule.Models -> AsterionUnifiedFollowing.adult(activity,body,::refresh)
            AcquisitionModule.AdultVideo -> AsterionAdultHub.render(activity, body, "ADULT", ::refresh, websitesOnly=true)
            AcquisitionModule.AnimatedVideo -> AsterionAdultHub.render(activity, body, "HENTAI", ::refresh, websitesOnly=true)
            AcquisitionModule.Books -> panels.books()
            AcquisitionModule.Torrents -> panels.torrents()
            AcquisitionModule.Assets -> AssetsPanel.render(activity, body, ::refresh)
            AcquisitionModule.Artwork -> {
                // Use the canonical indexed catalogue, not a second gallery
                // directory or a second set of source controls.
                val button=NocturneDesign.action(activity,"Browse indexed artwork",false){
                    val host=activity as? NexusPremiumHomeActivity
                    if(host!=null)host.openIndexedArtworkWebsites()
                    else com.azrael.pixivdumpsync.SourceIndexPanel.showStatus(activity,listOf("ARTWORK"),"Artwork")
                }.apply{visibility=android.view.View.GONE}
                body.addView(button,NocturneDesign.lp(activity,8))
                AsterionAccountPanels.readWhileAttached(button,{
                    com.azrael.pixivdumpsync.SourceIndex.status(activity.applicationContext,"ARTWORK")
                        .any(com.azrael.pixivdumpsync.RegistrationMedia::nativeArtworkWebsite)
                }){result->
                    button.visibility=if(result.getOrDefault(false))android.view.View.VISIBLE else android.view.View.GONE
                }
            }
            AcquisitionModule.Audio -> Unit
            AcquisitionModule.Sources -> panels.sources()
        }
        if(showCatalogue&&focusedWebsite==null&&adaptiveAreas.isNotEmpty())
            com.azrael.pixivdumpsync.SourceIndexPanel.renderAdaptive(activity,body,adaptiveAreas)
        check(body.childCount>0){"No available panel for "+module.name}
        val page=snapshot?.let{it.owner to it.page.page}
        val target=when{
            page==null->position
            page==displayedArtistPage->position
            displayedArtistPage==null&&page.second==pixivState.page->pixivState.position
            else->0
        }
        displayedArtistPage=page
        if(page!=null)pixivState.page=page.second
        post { if(alive()&&displayedArtistPage==page)scrollTo(0,target) }
        }catch(failure:Exception){renderFailure(failure)}
    }
}
