package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.util.LruCache
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items as staggeredItems
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items as listItems
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.Velocity
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.view.WindowCompat
import com.asterion.videoflow.NexusDirectAcquisition
import com.azrael.pixivdumpsync.AdaptiveProviderActions
import com.azrael.pixivdumpsync.AdaptiveProviderRouting
import com.azrael.pixivdumpsync.IndexedSource
import kotlinx.coroutines.runInterruptible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

/** Primary Nexus shell. All media cards are backed by real indexed originals. */
class NexusPremiumHomeActivity : ComponentActivity() {
    internal val descriptors = NexusDescriptorPicker(this)
    private val worker=Executors.newSingleThreadExecutor()
    private val queryHandler=Handler(Looper.getMainLooper())
    private var queryTask:Runnable?=null
    private val records=mutableStateListOf<NexusRegistry.Item>()
    private val generation=AtomicInteger()
    private var query by mutableStateOf("")
    private var error by mutableStateOf("")
    private var loading by mutableStateOf(false)
    private var hasMore by mutableStateOf(false)
    private var indexComplete by mutableStateOf(false)
    private var indexFailure by mutableStateOf(false)
    private var loadedQuery:String?=null
    private var loadedCategory:String?=null
    private var registeredView by mutableStateOf(NexusRegisteredView())
    private var loadedView:NexusRegisteredView?=null
    private var nextOffset=0
    private var coldLaunch by mutableStateOf(false)
    internal var navigationKey by mutableIntStateOf(0)
        private set
    override fun dispatchTouchEvent(event:MotionEvent):Boolean{
        // Dismiss launch artwork without claiming the Home button's tap.
        // Forward this very DOWN and the rest of the gesture to the view.
        if(coldLaunch&&event.actionMasked==MotionEvent.ACTION_DOWN)coldLaunch=false
        return super.dispatchTouchEvent(event)
    }
    override fun onKeyDown(keyCode:Int,event:android.view.KeyEvent):Boolean{
        if((keyCode==android.view.KeyEvent.KEYCODE_F10||keyCode==android.view.KeyEvent.KEYCODE_MENU)&&event.hasNoModifiers()){
            if(event.repeatCount==0)navigationKey++
            return true
        }
        return super.onKeyDown(keyCode,event)
    }
    private var directDialog by mutableStateOf(false)
    private var directModuleHint by mutableStateOf<String?>(null)
    private val linkDraft by lazy{androidx.lifecycle.ViewModelProvider(this)[NexusLinkDraft::class.java]}
    internal val searchLinkDraft by lazy{
        androidx.lifecycle.ViewModelProvider(this)["search-link",NexusLinkDraft::class.java]
    }
    private fun closeLinkDraft(){linkDraft.discard();directDialog=false;directModuleHint=null}
    internal fun openDownloadV11(module:String){navigate("Download:"+module)}
    internal fun reviewDownloadV11(address:String,module:String?){
        if(directDialog){
            startActivity(Intent(this,NexusPremiumHomeActivity::class.java).setAction(NexusDownloadV11Ingress.ACTION)
                .putExtra(NexusDownloadV11Ingress.URL,address).putExtra(NexusDownloadV11Ingress.MODULE,module))
            return
        }
        directModuleHint=module
        reviewLink(address)
    }
    private fun receiveDownloadV11(source:Intent){
        val module=source.getStringExtra(NexusDownloadV11Ingress.MODULE)
        val address=source.getStringExtra(NexusDownloadV11Ingress.URL)
        if(!address.isNullOrBlank())reviewDownloadV11(address,module)
        else if(module!=null)openDownloadV11(module)
    }
    // Explicit navigation only. No setup, approval or automatic retry.
    internal fun manageUploadSources(){navigate("Cloud")}
    internal fun inspectNativeAdmission(marker:String){
        when(marker){
            "PIXIV"->navigate(AcquisitionModule.Pixiv.route)
            "X"->navigate(AcquisitionModule.Social.route)
            "DOWNLOADS"->{navigate("Transfers");selectDownload(null,history=true)}
        }
    }
    internal fun reviewLink(selected:String){
        if(directDialog)return
        homeHandoff.cancel()
        retryFocus=null
        linkDraft.address=selected
        directDialog=true
    }
    private fun reviewSharedLink(source:Intent){
        retryFocus=null
        linkDraft.address=NexusSharedLink.take(source)
        directDialog=true
        if(linkDraft.address.isBlank())android.widget.Toast.makeText(this,
            "Choose one complete link to review. Nothing was added.",android.widget.Toast.LENGTH_LONG).show()
    }
    private var category by mutableStateOf("All")
    private var activeSection by mutableStateOf("Library")
    private var cloudMedia by mutableStateOf(true)
    private var cloudAccountScope by mutableStateOf("")
    private var showSearch by mutableStateOf(false)
    private val routeHistory=mutableStateListOf<NexusNavigationFrame>()
    private fun frame()=NexusNavigationFrame(activeSection,category,query,cloudMedia,cloudAccountScope,showSearch,
        when{
            activeSection=="Transfers"->downloadFocus
            NexusNavigationFrame.websiteSection(activeSection)->websiteFocus
            else->null
        },registeredView)
    private fun recordFrame(){
        val current=frame()
        rememberPrimaryLibrary(current)
        if(routeHistory.lastOrNull()!=current)routeHistory.add(current)
    }
    private val homeHandoff=NexusHomeHandoff()
    private data class RegisteredOpen(val ticket:Any,val item:NexusRegistry.Item,val position:Long,
                                      val choice:NexusCopyChoice?,val failed:Boolean=false)
    private var registeredOpen by mutableStateOf<RegisteredOpen?>(null)
    private fun restore(frame:NexusNavigationFrame){
        val target=frame.withoutRetiredCollection()
        pickedDocument.cancel()
        localFile.supersede()
        homeHandoff.cancel()
        retryFocus=null
        val view=if(target.section=="Library:DeviceFolders")target.registered else NexusRegisteredView()
        val refresh=category!=target.category || query!=target.query || activeSection!=target.section||registeredView!=view
        val checked=NexusNavigationFrame.checkedFocus(target.section,target.focus)
        websiteFocus=checked?.takeIf{NexusNavigationFrame.websiteSection(target.section)}
        downloadFocus=if(target.section=="Transfers")checked?:"Board" else "Board"
        activeSection=target.section
        category=target.category
        registeredView=view
        query=target.query
        // Restore the owner's single cloud library, not the obsolete local
        // library destination retained by historical navigation snapshots.
        cloudMedia=true
        cloudAccountScope=if(target.cloud)target.account else ""
        showSearch=target.search
        if(refresh){queryTask?.let(queryHandler::removeCallbacks);loadPage(reset=true)}
        persistNavigation()
    }
    private val destinationContext by lazy { getSharedPreferences("nexus_destination_context",Context.MODE_PRIVATE) }
    private fun rememberDestination(current:NexusNavigationFrame){
        destinationContext.edit().putString(NexusNavigationFrame.destination(current.section),current.encode()).apply()
    }
    private fun rememberPrimaryLibrary(current:NexusNavigationFrame){
        if(NexusNavigationFrame.isLibraryBrowser(current))
            destinationContext.edit().putString("primary_library",current.encode()).apply()
    }
    private fun rememberDestinationTrail(current:NexusNavigationFrame){
        val destination=NexusNavigationFrame.destination(current.section)
        val frames=NexusNavigationFrame.destinationTrail(current.section,routeHistory)
        destinationContext.edit().putString("trail:"+destination,NexusNavigationFrame.encodeTrail(frames)).apply()
    }
    private fun loadDestinationTrail(target:NexusNavigationFrame){
        val destination=NexusNavigationFrame.destination(target.section)
        val frames=NexusNavigationFrame.destinationTrail(target.section,
            NexusNavigationFrame.decodeTrail(destinationContext.getString("trail:"+destination,"[]").orEmpty()))
        routeHistory.clear()
        routeHistory.addAll(frames)
    }
    private fun retainLegacyAstraRoute(route:String){
        val legacy=route.substringAfter("Astra:","")
        if(legacy in setOf("Art","Sound","Writer","Foundry","Knowledge","Executables")){
            getSharedPreferences("nexus_astra_workspaces",Context.MODE_PRIVATE).edit().putString("legacyRoute",legacy).apply()
        }
    }
    private fun navigate(requestedRoute:String){
        retainLegacyAstraRoute(requestedRoute)
        val route=NexusNavigationFrame.activeSection(requestedRoute)
        if(route==activeSection&&requestedRoute!="Search")return
        val previous=frame()
        val from=NexusNavigationFrame.destination(previous.section)
        val to=NexusNavigationFrame.destination(route)
        rememberDestination(previous)
        val retained=if(from!=to)NexusNavigationFrame.decode(destinationContext.getString(to,"").orEmpty())else null
        val target=NexusNavigationFrame.explicitRoute(previous,requestedRoute,retained)
        if(target==previous)return
        if(from==to){
            // Local switches are tabs, not a succession of screen pushes.
            if(requestedRoute!="Search"&&!NexusNavigationFrame.localTabSwitch(previous.section,target.section))recordFrame()
        }
        else{
            rememberPrimaryLibrary(previous)
            rememberDestinationTrail(previous)
            loadDestinationTrail(target)
            val former=retained?.takeIf{it!=target&&NexusNavigationFrame.destination(it.section)==to}
            if(former!=null&&routeHistory.lastOrNull()!=former)routeHistory.add(former)
        }
        restore(target)
    }
    private fun switchDestination(fallback:String){
        val current=frame()
        val target=if(fallback=="Library"){
            NexusNavigationFrame.primaryLibrary(current,
                NexusNavigationFrame.decode(destinationContext.getString("primary_library","").orEmpty()),
                NexusNavigationFrame.decode(destinationContext.getString("Library","").orEmpty()))
        }else{
            val requested=current.copy(section=fallback,query="",search=false,focus=null)
            val raw=destinationContext.getString(NexusNavigationFrame.destination(fallback),"").orEmpty()
            if(fallback.startsWith("Astra:"))runCatching{retainLegacyAstraRoute(org.json.JSONObject(raw).optString("section"))}
            val saved=NexusNavigationFrame.decode(raw)
            NexusNavigationFrame.resumeDestination(requested,saved)
        }
        rememberDestination(current)
        if(target!=current){
            rememberPrimaryLibrary(current)
            rememberDestinationTrail(current)
            loadDestinationTrail(target)
            restore(target)
        }
    }
    private fun changeStorage(cloud:Boolean,account:String){
        val target=frame().copy(section="Library",cloud=true,account=account,query="",search=false,focus=null)
        if(target==frame())return
        recordFrame();restore(target)
    }
    private fun changeCategory(value:String){
        if(value==category)return
        recordFrame();restore(frame().copy(category=value))
    }
    private fun changeRegisteredView(value:NexusRegisteredView){
        if(activeSection!="Library:DeviceFolders"||value==registeredView)return
        recordFrame();restore(frame().copy(registered=value))
    }
    private fun clearPhoneFilters(){
        val current=frame()
        val target=current.clearPhoneFilters()
        if(target!=current){recordFrame();restore(target)}
    }
    private fun returnToPrevious():Boolean{
        val current=frame()
        // Old releases recorded local Automation tab changes as Back entries.
        // Discard those stale trailing roots only from a root; returning
        // from an actual contextual Review/Settings still restores its owner.
        if(current.section in NexusAutomationNavigation.sections||current.section in setOf("Modules","Suggestions"))
            while(routeHistory.lastOrNull()?.section?.let{NexusNavigationFrame.localTabSwitch(current.section,it)}==true)
                routeHistory.removeAt(routeHistory.lastIndex)
        val previous=if(routeHistory.isEmpty())null else routeHistory.removeAt(routeHistory.lastIndex)
        val target=if(previous!=null)current.returnTarget(previous,::rememberDestination) else
            if(NexusNavigationFrame.destination(current.section)=="Library")current.returnTarget(null,::rememberDestination)
            else NexusNavigationFrame.primaryLibrary(current,
                NexusNavigationFrame.decode(destinationContext.getString("primary_library","").orEmpty()),
                NexusNavigationFrame.decode(destinationContext.getString("Library","").orEmpty()))
        if(target==null)return false
        rememberPrimaryLibrary(current)
        if(NexusNavigationFrame.destination(current.section)!=NexusNavigationFrame.destination(target.section)){
            rememberDestination(current)
            rememberDestinationTrail(current)
            loadDestinationTrail(target)
        }
        restore(target)
        return true
    }
    private fun nexusOriginalUri(raw:String):Uri?{
        if(raw.isBlank())return null
        if(raw.startsWith("/"))return Uri.fromFile(File(raw))
        return Uri.parse(raw).takeIf{it.scheme in setOf("content","file")}
    }
    // The host owns a single canonical drill-down. A provider tap, status
    // filter and explicit job cannot shadow each other after Back or a restart.
    private var downloadFocus by mutableStateOf("Board")
    internal val focusedDirectDownload:String? get()=NexusNavigationFrame.selectedJob(downloadFocus)
    internal val downloadView:String get()=if(focusedDirectDownload!=null)"Selected job" else downloadFocus
    internal var downloadOpenVersion by mutableStateOf(0L)
        private set
    internal fun showDownloadView(view:String){
        if(activeSection!="Transfers")return
        retryFocus=null
        downloadFocus=NexusNavigationFrame.checkedFocus("Transfers",view)?:"Board"
        persistNavigation()
    }
    /** A Home count selects one existing status, never a request to
     * resume a paused job. Do not retain an old sample's scroll position. */
    internal fun openDownloadStatus(view:String){
        if((activeSection!="Home"&&activeSection!=NEXUS_HOME_SHELVES)||view !in NexusDownloadBoardPolicy.filters)return
        navigate("Transfers")
        showDownloadView(view)
        downloadOpenVersion++
    }
    private fun selectDownload(id:String?,history:Boolean=false,source:NexusNoticeSource?=null){
        // A notification only selects the ledger underneath. It must not
        // erase a signed-link draft or cancel an in-flight admission.
        if(directDialog)android.widget.Toast.makeText(this,
            "Downloads opened behind your link. Finish or close it to view the record.",
            android.widget.Toast.LENGTH_LONG).show()
        retryFocus=null
        downloadFocus=NexusNavigationFrame.downloadTarget(id,history,source)
        downloadOpenVersion++
        persistNavigation()
    }
    internal fun openDirectDownload(id:String){
        closeLinkDraft()
        navigate("Transfers")
        selectDownload(id)
    }
    // A retry may finish after a different selection, new notification or
    // shared-link draft. Keep its durable result, never steal the new view.
    private var retryFocus:Any?=null
    internal fun claimDirectRetry():Any?{
        if(activeSection!="Transfers"||directDialog)return null
        return Any().also{retryFocus=it}
    }
    internal fun followDirectRetry(id:String,claim:Any){
        if(retryFocus===claim&&activeSection=="Transfers"&&!directDialog)selectDownload(id)
    }
    internal var websiteFocus by mutableStateOf<String?>(null)
        private set
    internal var websiteOpenVersion by mutableStateOf(0L)
        private set

    // Resolving a website and downloading a selected original are separate.
    // The host opens only the retained registration and never stores its URL
    // in the system instance state, navigation preferences, or a route name.
    internal fun openIndexedArtworkWebsites(){navigate("Indexed sources:ARTWORK")}

    internal fun openRegisteredWebsite(site:IndexedSource)=openWebsiteV11(site,false)

    internal fun openAcceptedWebsite(site:IndexedSource)=openWebsiteV11(site,true)

    private fun openWebsiteV11(site:IndexedSource,accepted:Boolean){
        val module=NexusDownloadRoutes.module(site.moduleArea)?:return
        if(NexusWebsiteOpen.savedRoute(site)==null)return
        closeLinkDraft()
        lifecycleScope.launch{
            try{
                val target=runInterruptible(Dispatchers.IO){
                    NexusDownloadV11Migration.restore(applicationContext)
                    val exact=java.net.URI(site.url.trim()).let{u->
                        java.net.URI(u.scheme.lowercase(),null,u.host.lowercase(),u.port,"/",null,null).toASCIIString()
                    }
                    val prior=NexusDownloadV11Store(applicationContext).use{store->
                        store.sources(module).firstOrNull{it.url==exact}
                    }
                    prior?:if(accepted)NexusDownloadV11Runtime.register(applicationContext,site.url,module,site.name) else null
                }
                navigate(target?.let(NexusDownloadRoutes::sourceRoute)?:("Download:"+module))
                if(target==null)android.widget.Toast.makeText(this@NexusPremiumHomeActivity,
                    "Retained website unavailable. Open its module to review the registration.",
                    android.widget.Toast.LENGTH_LONG).show()
            }catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
            catch(_:Exception){android.widget.Toast.makeText(this@NexusPremiumHomeActivity,
                "The website could not be opened. Existing registration retained.",android.widget.Toast.LENGTH_LONG).show()}
        }
    }
    private var previewEnabled by mutableStateOf(false)
    private val batch=80
    private val navigation by lazy { getSharedPreferences("nexus_library_navigation",MODE_PRIVATE) }
    private val trailStore by lazy { NexusNavigationSnapshotStore(java.io.File(noBackupFilesDir,"navigation-trails")) }
    private var trailSlot=java.util.UUID.randomUUID().toString()

    private val localFile by lazy{androidx.lifecycle.ViewModelProvider(this)[NexusLocalFile::class.java]}
    private val openDocument=registerForActivityResult(object:ActivityResultContracts.OpenDocument(){
        override fun createIntent(context:Context,input:Array<String>):Intent=
            super.createIntent(context,input).putExtra(Intent.EXTRA_LOCAL_ONLY,true)
    }){uri:Uri?->localFile.chosen(this,uri)}

    private fun chooseLocalFile(){
        if(activeSection!="Library:DeviceFolders"||!libraryWorkerActive()||!localFile.pick())return
        homeHandoff.cancel()
        try{openDocument.launch(arrayOf("*/*"))}
        catch(_:Exception){
            localFile.chosen(this,null)
            filePickerUnavailable()
        }
    }

    // Opening an existing document is distinct from importing it into the library.
    private val pickedDocument by lazy{androidx.lifecycle.ViewModelProvider(this)[NexusPickedDocument::class.java]}
    private val openExistingDocument=registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ){uri:Uri?->
        if(uri!=null){
            homeHandoff.cancel()
            pickedDocument.choose(uri)
        }
    }

    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        NexusPhoneUploadActions.attach(this)
        localFile.attach(savedInstanceState?.getBoolean("nexus_local_copy")==true)
        val restoredSection=savedInstanceState?.getString("nexus_section") ?:
            navigation.getString("section","Library").orEmpty()
                .takeUnless{it.isBlank()||it==NEXUS_HOME_SHELVES}?:"Library"
        val retiredCollection=NexusNavigationFrame.retiredGalleryRoute(restoredSection)
        retainLegacyAstraRoute(restoredSection)
        activeSection=NexusNavigationFrame.activeSection(restoredSection)
        savedInstanceState?.getString("nexus_trail_slot")?.takeIf{NexusNavigationSnapshotStore.validSlot(it)}?.let{trailSlot=it}
        val savedDigest=savedInstanceState?.getString("nexus_trail_digest")
        val exactTrail=savedDigest?.let{trailStore.read(trailSlot,it)}
        routeHistory.addAll(savedInstanceState?.getStringArrayList("nexus_route_history")
            ?.mapNotNull(NexusNavigationFrame.Companion::decode)
            ?: NexusNavigationFrame.savedTrail(
                savedInstanceState?.getString("nexus_trail_inline"),
                savedDigest,
                exactTrail?:navigation.getString("route_history","[]").orEmpty()))
        val previousCloud=savedInstanceState?.getBoolean("nexus_cloud",true) ?: navigation.getBoolean("cloud_media",true)
        cloudMedia=true
        cloudAccountScope=if(previousCloud)
            savedInstanceState?.getString("nexus_account") ?: navigation.getString("cloud_account_scope","").orEmpty()
            else ""
        category=savedInstanceState?.getString("nexus_category") ?:
            navigation.getString("category","All").orEmpty().ifBlank{"All"}
        if(activeSection=="Library:DeviceFolders")registeredView=NexusRegisteredView.decode(
            if(savedInstanceState!=null)savedInstanceState.getString("nexus_registered_view")
            else navigation.getString("registered_view",null))
        query=savedInstanceState?.getString("nexus_query") ?: navigation.getString("query","").orEmpty()
        if(!NexusNavigationFrame.validQuery(query)){
            query=""
            android.widget.Toast.makeText(this,"The previous folder search could not be restored. Enter a shorter search.",
                android.widget.Toast.LENGTH_LONG).show()
        }
        showSearch=savedInstanceState?.getBoolean("nexus_search") ?: navigation.getBoolean("search",query.isNotBlank())
        if(retiredCollection||activeSection in NexusAutomationNavigation.sections){query="";showSearch=false}
        if(restoredSection=="Search")showSearch=true
        directDialog=savedInstanceState?.getBoolean("nexus_direct_dialog",false)?:false
        directModuleHint=savedInstanceState?.getString("nexus_v11_module_hint")
        // Capture the old destination before a notification changes it.
        if(NexusNavigationFrame.websiteSection(activeSection)){
            websiteFocus=(if(savedInstanceState!=null)savedInstanceState.getString("nexus_website_focus")
                else navigation.getString("website_focus",null))?.takeIf(NexusWebsiteOpen::validKey)
        }
        if(activeSection=="Transfers"){
            val selector=if(savedInstanceState==null)navigation.getString("download_focus",null)
                else savedInstanceState.getString("nexus_download_focus")?:
                    NexusNavigationFrame.downloadTarget(savedInstanceState.getString("nexus_direct_focus"),
                        savedInstanceState.getBoolean("nexus_download_history",false),
                        NexusNoticeSource.forAddress(savedInstanceState.getString("nexus_download_group")))
            downloadFocus=NexusNavigationFrame.checkedFocus("Transfers",selector)?:"Board"
        }
        if(savedInstanceState==null){
            // A new task has one Home: the physical Gallery. Preserve the
            // last destination separately so its ordinary menu resumes it.
            // A recreated task (savedInstanceState) keeps its exact screen.
            val prior=frame()
            if(!retiredCollection){rememberDestination(prior);rememberDestinationTrail(prior)}
            val gallery=NexusNavigationFrame.primaryLibrary(if(retiredCollection)prior.copy(section="Home") else prior,
                NexusNavigationFrame.decode(destinationContext.getString("primary_library","").orEmpty()),
                NexusNavigationFrame.decode(destinationContext.getString("Library","").orEmpty()))
            activeSection="Library"
            category=gallery.category
            cloudMedia=true;cloudAccountScope=gallery.account
            query=gallery.query;showSearch=gallery.search
            websiteFocus=null;downloadFocus="Board";registeredView=NexusRegisteredView()
            loadDestinationTrail(gallery)
        }else{
            // Historical saved trails may mix system switches. Preserve only
            // this system's own stack; the other system histories are durable.
            val destination=NexusNavigationFrame.destination(activeSection)
            routeHistory.removeAll{NexusNavigationFrame.destination(it.section)!=destination}
        }
        if(savedInstanceState!=null){
            // Never replay an old launch Intent over a later filter or retry.
            downloadOpenVersion=savedInstanceState.getLong("nexus_download_open",0L)
        }else if(intent?.action==NexusDownloadNotice.ACTION_OPEN){
            if(activeSection!="Transfers")rememberDestination(frame())
            if(activeSection!="Transfers")recordFrame()
            activeSection="Modules";query="";showSearch=false;websiteFocus=null;registeredView=NexusRegisteredView()
            selectDownload(NexusDownloadNotice.selectedJob(intent),NexusDownloadNotice.opensHistory(intent),NexusDownloadNotice.selectedSource(intent))
        }
        if(savedInstanceState==null&&intent?.action==Intent.ACTION_SEND)reviewSharedLink(intent)
        if(savedInstanceState==null&&intent?.action==NexusDownloadV11Ingress.ACTION)receiveDownloadV11(intent)
        if(savedInstanceState==null&&intent?.action==com.ailm.android.MainActivity.ACTION_OPEN_AUTOMATION)navigate("Activity")
        if(savedInstanceState==null&&intent?.action==NexusResearchReviewNotice.ACTION_OPEN_REVIEW){
            navigate("Review")
            NexusResearchReviewNotice.dismiss(this)
        }
        if(savedInstanceState==null&&intent?.action==NexusReferenceInbox.ACTION_OPEN_REVIEW){
            navigate("Review")
            NexusReferenceInbox.dismissNotification(this)
        }
        window.statusBarColor=android.graphics.Color.TRANSPARENT
        window.navigationBarColor=android.graphics.Color.TRANSPARENT
        WindowCompat.setDecorFitsSystemWindows(window,false)
        WindowCompat.getInsetsController(window,window.decorView).apply{
            isAppearanceLightStatusBars=false
            isAppearanceLightNavigationBars=false
            systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        coldLaunch=NexusColdLaunch.claim(intent,savedInstanceState!=null,activeSection)
        if(android.os.Build.VERSION.SDK_INT>=31){
            // The real surface is now ready to draw; don't add a second exit timer.
            splashScreen.setOnExitAnimationListener{view->view.remove()}
        }
        setContent{
            NexusSkin {
                val owner=this@NexusPremiumHomeActivity
                val opener=com.ailm.android.ui.screens.NexusArtworkOpener{raw,title->
                    val uri=nexusOriginalUri(raw)
                    if(uri==null)false else runCatching{NexusFileOpen.open(owner,uri,"image/*",title);true}.getOrElse{
                        android.widget.Toast.makeText(owner,"Original unavailable: "+it.javaClass.simpleName,android.widget.Toast.LENGTH_LONG).show();false
                    }
                }
                val renderer:com.ailm.android.ui.screens.NexusArtworkRenderer={raw,title,modifier,tap,zoom->
                    val uri=nexusOriginalUri(raw)
                    if(uri!=null)NexusImageSurface(NexusGalleryItem(raw,uri,"image/*",title),modifier,onTap=tap,onZoom=zoom)
                    else Box(modifier,contentAlignment=Alignment.Center){Text("Original location is unavailable")}
                }
                val previewRenderer:com.ailm.android.ui.screens.NexusArtworkPreviewRenderer={raw,title,modifier,scale,retry,aspect->
                    NexusSharedArtworkPreview(raw,title,modifier,scale,retry,aspect)
                }
                val comparison=remember(owner){
                    com.ailm.android.ui.screens.NexusArtworkComparison{id,source,exact->
                        if(!owner.isDestroyed && !owner.isFinishing &&
                            owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)){
                            if(exact)showNexusExactComparison(owner,id,source)
                            else showNexusVisualComparison(owner,id,source)
                        }
                    }
                }
                CompositionLocalProvider(com.ailm.android.ui.screens.LocalNexusArtworkOpener provides opener,
                    com.ailm.android.ui.screens.LocalNexusArtworkComparison provides comparison,
                    com.ailm.android.ui.screens.LocalNexusArtworkRenderer provides renderer,
                    com.ailm.android.ui.screens.LocalNexusArtworkPreviewRenderer provides previewRenderer){
                NexusHome(
                    records=records.toList(),
                    section=activeSection,
                    query=query,
                    onQuery={ value-> onQueryChanged(value) },
                    category=category,
                    onCategory=::changeCategory,
                    registeredView=registeredView,onRegisteredView=::changeRegisteredView,onShowAll=::clearPhoneFilters,
                    cloudMedia=cloudMedia,cloudAccountScope=cloudAccountScope,
                    onStorage=::changeStorage,searchSession=showSearch,onShowSearch={visible->
                        homeHandoff.cancel()
                        showSearch=visible
                        if(!visible&&NexusNavigationFrame.destination(activeSection)=="Downloading"){
                            val browseTrail=routeHistory.map{NexusNavigationFrame.clearDownloadSearch(it)}
                            query=""
                            routeHistory.clear();routeHistory.addAll(browseTrail)
                            persistNavigation()
                        }
                    },
                    loading=loading,
                    hasMore=hasMore,
                    indexComplete=indexComplete,indexFailure=indexFailure,
                    status=error,
                    onMore={loadPage(reset=false)},
                    onImport=::chooseLocalFile,
                    onOpenFile={
                        homeHandoff.cancel()
                        try{openExistingDocument.launch(arrayOf("*/*"))}
                        catch(_:Exception){android.widget.Toast.makeText(owner,
                            "The Android file picker is unavailable.",android.widget.Toast.LENGTH_LONG).show()}
                    },
                    onAcquire={homeHandoff.cancel();directDialog=true},
                    onOpen={item->openRegistered(item)},
                    onLocalCopy={item,choice->openRegistered(item,choice=choice)},
                    onRoute=::navigate,onSwitchDestination=::switchDestination,
                    onReturn=::returnToPrevious,
                    previewEnabled=previewEnabled,onLocalHomeReady={coldLaunch=false},
                    onOpenAt={item,position->openRegistered(item,position)},
                    onLibraryRefresh={loadPage(reset=true,preserveWindow=true)},
                    homeHandoff=homeHandoff,
                    onWorkspaceOpen={uri,mime,title,chapter->
                        homeHandoff.cancel()
                        runCatching{
                            if(chapter>=0){
                                startActivity(Intent(this,NexusReaderActivity::class.java)
                                    .setDataAndType(uri,mime)
                                    .putExtra("title",title).putExtra("chapter",chapter))
                            }else NexusFileOpen.open(this,uri,mime,title)
                        }.onFailure{android.widget.Toast.makeText(this,
                            "Could not open this selection. Check access and reopen the source.",android.widget.Toast.LENGTH_LONG).show()}
                    }
                )
                }
                NexusPickedDocumentProgress(owner,pickedDocument)
                if(activeSection=="Library:DeviceFolders"&&!directDialog)
                    NexusLocalFileReview(owner,localFile,::chooseLocalFile,
                        {loadPage(reset=true,preserveWindow=true)},{item,choice->openRegistered(item,choice=choice)})
                registeredOpen?.takeIf{homeHandoff.accepts(it.ticket)}?.let{attempt->
                    var show by remember(attempt.ticket){mutableStateOf(false)}
                    LaunchedEffect(attempt.ticket){
                        kotlinx.coroutines.delay(450)
                        show=true
                    }
                    fun dismissOpen(){homeHandoff.cancel();registeredOpen=null}
                    if(show||attempt.failed)AlertDialog(
                        onDismissRequest=::dismissOpen,
                        title={Text(if(attempt.failed)"Could not open this original" else "Opening original")},
                        text={Column{
                            Text(attempt.item.displayName,maxLines=2,overflow=TextOverflow.Ellipsis)
                            if(attempt.failed)Text("Check file access and available storage, then retry or refresh the list.")
                            else LinearProgressIndicator(Modifier.fillMaxWidth().padding(top=10.dp))
                        }},
                        confirmButton={
                            if(attempt.failed)TextButton(onClick={
                                if(homeHandoff.accepts(attempt.ticket))openRegistered(attempt.item,attempt.position,attempt.choice)
                            }){Text("Retry")}
                        },
                        dismissButton={TextButton(onClick=::dismissOpen){Text(if(attempt.failed)"Close" else "Cancel")}}
                    )
                }
                if(coldLaunch&&activeSection=="Home"&&!directDialog)NexusColdOpen{coldLaunch=false}
                if(directDialog)NexusDownloadV11PasteDialog(
                    initialAddress=linkDraft.address,
                    initialModule=directModuleHint?:NexusDownloadRoutes.active(activeSection).takeIf{it.startsWith("Download:")}?.substringAfter(':'),
                    close=::closeLinkDraft,
                    done={module->closeLinkDraft();navigate(module?.let{"Download:"+it}?:"Modules")},
                    doneWork={work->closeLinkDraft();navigate(NexusDownloadRoutes.workRoute(work))}
                )
            }
        }
        loadPage(reset=true)
        // Reuse Core's once-per-process bootstrap and deferred native model installation.
        // Do not block the first Library frame or automatically start media automation.
        com.ailm.android.startup.AppBootstrap.initializeApplication(applicationContext)
        lifecycleScope.launch {
            kotlinx.coroutines.delay(1100)
            try { com.azrael.pixivdumpsync.AcquisitionBootstrap.start(applicationContext) }
            catch(failure:Exception) {
                if(failure is kotlinx.coroutines.CancellationException)throw failure
                android.util.Log.e("NexusStartup","Acquisition services could not start",failure)
            }
            // Book and translation custody do not depend on Core's model
            // startup. Restore their own durable jobs and incremental seeds
            // even while intelligence is unavailable or still initializing.
            withContext(Dispatchers.IO){
                runCatching{NexusBookIndex(applicationContext).schedule()}
                runCatching{NexusTranslationQueue(applicationContext).resumePersisted()}
            }
            com.ailm.android.startup.AppBootstrap.awaitInitialization()
            if(com.ailm.android.startup.AppBootstrap.isRuntimeInitialized()){
                kotlinx.coroutines.delay(8000)
                withContext(Dispatchers.IO){
                    try { NexusBookIndex(applicationContext).retryBlocked() }
                    catch(failure:Exception) {
                        if(failure is kotlinx.coroutines.CancellationException)throw failure
                        android.util.Log.e("NexusStartup","Book indexing could not resume",failure)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent)
        pickedDocument.cancel()
        localFile.supersede()
        homeHandoff.cancel()
        coldLaunch=false
        if(intent.action==Intent.ACTION_SEND){
            // Do not overwrite an in-flight submission or reuse its saved receipt.
            if(directDialog)startActivity(NexusSharedLink.forward(this,intent))
            else reviewSharedLink(intent)
            return
        }
        setIntent(intent)
        if(intent.action==NexusDownloadV11Ingress.ACTION){receiveDownloadV11(intent);return}
        if(intent.action==NexusDownloadNotice.ACTION_OPEN){
            navigate("Transfers")
            selectDownload(NexusDownloadNotice.selectedJob(intent),NexusDownloadNotice.opensHistory(intent),NexusDownloadNotice.selectedSource(intent))
        }
        if(intent.action==com.ailm.android.MainActivity.ACTION_OPEN_AUTOMATION)navigate("Activity")
        if(intent.action==NexusReferenceInbox.ACTION_OPEN_REVIEW){navigate("Review");NexusReferenceInbox.dismissNotification(this)}
        if(intent.action==NexusResearchReviewNotice.ACTION_OPEN_REVIEW){navigate("Review");NexusResearchReviewNotice.dismiss(this)}
    }

    override fun onResume(){
        super.onResume()
        // Scheduling is independent of browsing and never waits on the catalogue.
        NexusLibraryInventoryJob.ensureMaintenance(applicationContext)
        previewEnabled=true
        // The common module agents receive the verified publisher session
        // changes. Never resume the independently queued donor downloader.
        if(!directDialog)kotlin.concurrent.thread(name="download-v11-resume",isDaemon=true){
            runCatching{NexusDownloadV11Runtime.kick(applicationContext)}
        }
        if(activeSection=="Library:DeviceFolders"&&records.isNotEmpty())loadPage(reset=true,preserveWindow=true)
    }

    private fun persistNavigation(trail:String=NexusNavigationFrame.encodeTrail(routeHistory)){
        rememberDestination(frame())
        rememberPrimaryLibrary(frame())
        rememberDestinationTrail(frame())
        navigation.edit().putString("section",activeSection).putString("category",category)
            .putString("registered_view",registeredView.takeIf{it.active}?.encode())
            .putString("query",query).putBoolean("cloud_media",cloudMedia)
            .putString("cloud_account_scope",cloudAccountScope).putBoolean("search",showSearch)
            .putString("website_focus",websiteFocus.takeIf{NexusNavigationFrame.websiteSection(activeSection)})
            .putString("download_focus",downloadFocus.takeIf{activeSection=="Transfers"})
            .putString("route_history",trail).apply()
    }
    override fun onStop(){
        persistNavigation()
        super.onStop()
    }

    override fun onPause(){
        com.azrael.pixivdumpsync.PublisherAccessReview.pause(this)
        homeHandoff.cancel();registeredOpen=null;retryFocus=null;coldLaunch=false
        previewEnabled=false;super.onPause()
    }

    override fun onSaveInstanceState(outState:Bundle){
        outState.putString("nexus_section",activeSection)
        // Never put a document grant, private URI or copy approval in saved state.
        outState.putBoolean("nexus_local_copy",localFile.state.value!=null)
        outState.putBoolean("nexus_direct_dialog",directDialog)
        outState.putString("nexus_v11_module_hint",directModuleHint)
        outState.putString("nexus_download_focus",downloadFocus.takeIf{activeSection=="Transfers"})
        outState.putString("nexus_website_focus",websiteFocus)
        outState.putLong("nexus_download_open",downloadOpenVersion)
        val trail=NexusNavigationFrame.encodeTrail(routeHistory)
        if(trail.length<=NexusNavigationFrame.INLINE_TRAIL_CHARS){
            outState.putString("nexus_trail_inline",trail)
        }else{
            val digest=trailStore.write(trailSlot,trail)
            // Fall back to the legacy digest-bound preferences only if private
            // disk storage genuinely failed. Never restore another task's trail.
            if(digest==null)persistNavigation(trail)
            outState.putString("nexus_trail_slot",trailSlot)
            outState.putString("nexus_trail_digest",digest?:NexusCorpusProtocol.digest(trail))
        }
        outState.putBoolean("nexus_cloud",cloudMedia)
        outState.putString("nexus_account",cloudAccountScope)
        outState.putBoolean("nexus_search",showSearch)
        outState.putString("nexus_category",category)
        outState.putString("nexus_registered_view",registeredView.takeIf{it.active}?.encode())
        outState.putString("nexus_query",query)
        super.onSaveInstanceState(outState)
    }

    /** Debounce library index queries: one SQLite lookup after typing, not every keypress. */
    private fun onQueryChanged(value:String){
        if(!NexusNavigationFrame.validQuery(value)){
            android.widget.Toast.makeText(this,
                "Use up to ${NexusNavigationFrame.QUERY_CHARACTERS} characters of plain text. Search unchanged.",
                android.widget.Toast.LENGTH_LONG).show()
            return
        }
        homeHandoff.cancel()
        query=value
        queryTask?.let(queryHandler::removeCallbacks)
        generation.incrementAndGet() // stale async search cannot overwrite newer text
        // The cloud catalogue owns Library search; a second local index
        // query on every keystroke is unrelated work and can replace its UI state.
        if(activeSection!="Library:DeviceFolders"){loading=false;return}
        records.clear();hasMore=false;indexComplete=false;indexFailure=false;nextOffset=0
        loading=true
        val task=Runnable{loadPage(reset=true)}
        queryTask=task
        queryHandler.postDelayed(task,220L)
    }

    /** Keep the loaded, filtered order. A fresh folder read could splice a new
     * result into the owner's queue. The provider rechecks each exact location
     * again on actual open; this list is navigation, not an access grant. */
    private fun openRegistered(item:NexusRegistry.Item,position:Long=-1L,choice:NexusCopyChoice?=null){
        val origin=frame()
        // Home and the private copy receipt are single-location choices, not
        // a tap on the filtered shelf. Never fall through to a cloud alias.
        val shown=if(choice!=null)listOf(item) else records.toList()
        homeHandoff.prepare(lifecycleScope){ticket->
            val attempt=RegisteredOpen(ticket,item,position,choice)
            registeredOpen=attempt
            try{
                val app=applicationContext
                val localUri=choice?.let{NexusLibraryProvider.uriForLocalReceipt(app,item)}
                val result=runInterruptible(Dispatchers.IO){
                    val current=if(localUri!=null)NexusLibraryProvider.selectedOriginal(app,localUri)
                        else NexusRegistry(app).findLocation(item.locationId,item.sha256)
                    check(current!=null&&NexusRegistry.sameDeviceChoice(item,current))
                    if(choice==NexusCopyChoice.ACTIONS)return@runInterruptible null
                    val resolved=NexusFileOpen.resolveMime(item.mime,item.displayName)
                    val family=resolved.substringBefore('/')
                    if(family!="video"&&family!="audio")return@runInterruptible null
                    val playlist=ArrayList<NexusFileOpen.PlaybackItem>()
                    var index=-1
                    for(entry in shown){
                        if(Thread.currentThread().isInterrupted)throw InterruptedException()
                        val mime=NexusFileOpen.resolveMime(entry.mime,entry.displayName)
                        if(!mime.startsWith(family+"/"))continue
                        if(entry.locationId==item.locationId&&entry.sha256==item.sha256)index=playlist.size
                        playlist.add(NexusFileOpen.PlaybackItem(localUri?:NexusLibraryProvider.uriForItem(app,entry),
                            mime,entry.displayName,entry.sha256))
                    }
                    check(index>=0)
                    playlist to index
                }
                if(!homeHandoff.accepts(ticket)||origin!=frame()||
                    !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))return@prepare
                if(result==null&&localUri!=null){
                    val owner=this@NexusPremiumHomeActivity
                    if(choice==NexusCopyChoice.ACTIONS||!NexusFileOpen.openNative(owner,localUri,item.mime,item.displayName,position))
                        NexusFileDetails.show(owner,localUri,item.mime,item.displayName)
                }else if(result==null)NexusFileOpen.open(this@NexusPremiumHomeActivity,
                    NexusLibraryProvider.uriForItem(app,item),item.mime,item.displayName)
                else check(awaitPlaybackDispatch{finished->
                    NexusFileOpen.openPlaybackQueue(this@NexusPremiumHomeActivity,result.first,result.second,position,null,
                        {homeHandoff.accepts(ticket)&&origin==frame()},finished)
                })
            }catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
            catch(_:Exception){
                if(homeHandoff.accepts(ticket)&&origin==frame())registeredOpen=attempt.copy(failed=true)
            }finally{if(registeredOpen===attempt)registeredOpen=null}
        }
    }

    // Submissions, UI publications and shutdown all run on the main thread.
    // A provider can finish after interruption; never attach its late result
    // to the Activity that closed the worker.
    private fun libraryWorkerActive():Boolean=!isFinishing&&!isDestroyed&&!worker.isShutdown

    private fun filePickerUnavailable(){
        if(libraryWorkerActive())android.widget.Toast.makeText(this,
            "The Android file picker is unavailable.",android.widget.Toast.LENGTH_LONG).show()
    }

    private fun loadPage(reset:Boolean,preserveWindow:Boolean=false){
        if(!libraryWorkerActive()||!reset&&(loading||!hasMore))return
        val version=generation.incrementAndGet()
        if(activeSection!="Library:DeviceFolders"){
            loading=false;hasMore=false;indexComplete=false;indexFailure=false
            records.clear();nextOffset=0;loadedQuery=null;loadedCategory=null;loadedView=null;return
        }
        val needle=query
        val chosenCategory=category
        val view=registeredView
        val sameScope=loadedQuery==needle&&loadedCategory==chosenCategory&&loadedView==view
        val retain=reset&&preserveWindow&&sameScope
        val target=if(retain)maxOf(batch,nextOffset) else batch
        if(reset&&!retain){
            records.clear();nextOffset=0;hasMore=false
        }
        val offset=if(reset)0 else nextOffset
        loading=true;indexComplete=false;indexFailure=false
        fun retryNotice(status:String)=runOnUiThread{
            if(version==generation.get()&&libraryWorkerActive()){
                loading=false;indexFailure=true;indexComplete=false
                error=status
            }
        }
        worker.execute{
            try{
                val registry=NexusRegistry(applicationContext)
                val found=ArrayList<NexusRegistry.Item>()
                var cursor=offset
                var more=true
                do{
                    if(version!=generation.get())return@execute
                    val page=registry.searchDevicePage(needle,cursor,batch,chosenCategory,view.order,
                        view.filter.name,view.filter.minimum,view.filter.maximum)
                    // Computing the displayed-version witness belongs on the
                    // index worker, not in every frame of a scrolling gallery.
                    page.forEach{it.registeredSelectionKey()}
                    found.addAll(page)
                    cursor=Math.addExact(cursor,page.size)
                    more=page.size==batch
                }while(more&&found.size<target)
                runOnUiThread{
                    if(version!=generation.get()||!libraryWorkerActive())return@runOnUiThread
                    androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot{
                        if(reset)records.clear()
                        val existing=records.mapTo(HashSet()){it.locationId}
                        records.addAll(found.filter{existing.add(it.locationId)})
                        nextOffset=cursor
                        loadedQuery=needle;loadedCategory=chosenCategory;loadedView=view
                        hasMore=more;indexComplete=!more;loading=false
                        error=records.size.toString()+" indexed originals loaded"
                    }
                }
            }catch(_:InterruptedException){
                Thread.currentThread().interrupt()
                retryNotice("Reading the index stopped. Retry to reload it.")
            }catch(_:kotlinx.coroutines.CancellationException){
                retryNotice("Reading the index stopped. Retry to reload it.")
            }catch(_:android.os.OperationCanceledException){
                retryNotice("Reading the index stopped. Retry to reload it.")
            }catch(_:Exception){
                retryNotice(if(Thread.currentThread().isInterrupted)"Reading the index stopped. Retry to reload it."
                    else "The registered-originals index is unavailable. Retry to reload it.")
            }
        }
    }

    override fun onDestroy(){
        queryTask?.let(queryHandler::removeCallbacks)
        queryTask=null
        generation.incrementAndGet()
        if(isFinishing&&!isChangingConfigurations)trailStore.remove(trailSlot)
        worker.shutdownNow();super.onDestroy()
    }
}

private val CanvasColor=NexusVisual.canvas
private val PaneColor=NexusVisual.panel
private val BorderColor=NexusVisual.border
private val SilverColor=NexusVisual.silver
private val IvoryColor=NexusVisual.text
private val MutedColor=NexusVisual.muted

@OptIn(ExperimentalMaterial3Api::class,ExperimentalFoundationApi::class)
@Composable
private fun NexusHome(
    records:List<NexusRegistry.Item>,section:String,query:String,onQuery:(String)->Unit,
    registeredView:NexusRegisteredView,onRegisteredView:(NexusRegisteredView)->Unit,onShowAll:()->Unit,
    category:String,onCategory:(String)->Unit,loading:Boolean,hasMore:Boolean,indexComplete:Boolean,indexFailure:Boolean,status:String,
    cloudMedia:Boolean,cloudAccountScope:String,onStorage:(Boolean,String)->Unit,
    searchSession:Boolean,onShowSearch:(Boolean)->Unit,
    onMore:()->Unit,onImport:()->Unit,onOpenFile:()->Unit,onAcquire:()->Unit,
    onOpen:(NexusRegistry.Item)->Unit,onRoute:(String)->Unit,onSwitchDestination:(String)->Unit,onReturn:()->Boolean,
    onLocalCopy:(NexusRegistry.Item,NexusCopyChoice)->Unit,
    previewEnabled:Boolean,onLocalHomeReady:()->Unit,onOpenAt:(NexusRegistry.Item,Long)->Unit,
    onLibraryRefresh:()->Unit,
    homeHandoff:NexusHomeHandoff,
    onWorkspaceOpen:(Uri,String,String,Int)->Unit
){
    val activity=LocalContext.current as Activity
    val contexts=mapOf(
        "Library" to listOf("Gallery"),
        "Organising" to NexusAutomationNavigation.sections,
        "Downloading" to listOf("Modules","Suggestions"),
        "Astra" to NexusAstraNavigation.creative
    )
    val navigationPrefs=remember(activity){activity.getSharedPreferences("nexus_library_navigation",Context.MODE_PRIVATE)}
    var libraryContext by rememberSaveable { mutableStateOf("Gallery") }
    var organisingContext by rememberSaveable { mutableStateOf(
        if(section in contexts.getValue("Organising")) section else
            navigationPrefs.getString("organising_context","Activity").orEmpty().takeIf{it in contexts.getValue("Organising")} ?: "Activity") }
    var downloadingContext by rememberSaveable { mutableStateOf(
        if(section in contexts.getValue("Downloading")) section else
            navigationPrefs.getString("downloading_context","Modules").orEmpty().takeIf{it in contexts.getValue("Downloading")} ?: "Modules") }
    var astraContext by rememberSaveable { mutableStateOf(
        section.takeIf{it.startsWith("Astra:")}?.substringAfter(":")
            ?: navigationPrefs.getString("astra_context","E01").orEmpty().takeIf{it in NexusAstraNavigation.creative} ?: "E01") }
    LaunchedEffect(section){
        if(section.startsWith("Astra:")&&section.substringAfter(":") in NexusAstraNavigation.creative)astraContext=section.substringAfter(":")
        when(section){
            "Home","Library:Series" -> libraryContext="Gallery"
            "Library","CoreGallery","Library:DeviceFolders","Library:RetainedSearch" -> libraryContext="Gallery"
            "Activity","Review","Tiers","Laboratory" -> organisingContext=section
            "Review:files" -> organisingContext="Review"
            "Modules","Suggestions" -> downloadingContext=section
            "Transfers"->downloadingContext="Modules"
            "Creators" -> downloadingContext="Modules" // Legacy route only; following belongs to its module.
        }
    }
    LaunchedEffect(libraryContext,organisingContext,downloadingContext,astraContext){
        navigationPrefs.edit().putString("library_context",libraryContext)
            .putString("organising_context",organisingContext)
            .putString("downloading_context",downloadingContext).putString("astra_context",astraContext).apply()
    }
    val workspaceStates=rememberSaveableStateHolder()
    // A window recreation is not a navigation. Keep an open popup and its
    // submenu only in the same workspace and account presentation.
    val (sectionsOpen,viewOptionsOpen,viewOptionsPage)=key(section,cloudAccountScope,category){
        Triple(rememberSaveable{mutableStateOf(false)},
            rememberSaveable{mutableStateOf(false)},rememberSaveable{mutableStateOf("")})
    }
    var showMore by sectionsOpen
    var showTools by viewOptionsOpen
    var toolGroup by viewOptionsPage
    var sectionMenuTarget by key(section,cloudAccountScope,category){
        rememberSaveable{mutableStateOf("")}
    }
    var chromeVisible by remember{mutableStateOf(true)}
    var afterMovement by remember{mutableStateOf(false)}
    var contextualChrome by remember(section){mutableStateOf(false)}
    var galleryRoot by remember(section){mutableStateOf(true)}
    var gallerySettings by rememberSaveable{mutableStateOf(false)}
    val chromeDensity=androidx.compose.ui.platform.LocalDensity.current.density
    val scrollContact=remember(chromeDensity){NexusChromeScrollContact(chromeDensity)}
    var pendingReverse by remember{mutableIntStateOf(0)}
    var reverseGeneration by remember{mutableIntStateOf(0)}
    // Only the idle timer observes these. Starting a press must not force a
    // fresh composition of the entire workspace under the user's finger.
    var interaction by remember{mutableIntStateOf(0)}
    var inContact by remember{mutableStateOf(false)}
    var hideAfterContact by remember{mutableStateOf(false)}
    val requestChrome:()->Unit=remember{{
        hideAfterContact=false
        afterMovement=false;chromeVisible=true;interaction++
    }}
    val applicationAudio=rememberNexusPlaybackAudio()
    var customizeHome by rememberSaveable { mutableStateOf(false) }
    var chooseLibraryStudy by key(section,cloudMedia,cloudAccountScope) {
        rememberSaveable { mutableStateOf(false) }
    }
    if(chooseLibraryStudy){
        if(cloudMedia&&(section=="CoreGallery"||section=="Library"))
            NexusLibraryNativeTrainingChoice(activity,cloudAccountScope){chooseLibraryStudy=false}
        else NexusLibraryTrainChoice(activity){chooseLibraryStudy=false}
    }
    var requestedFolderState by rememberSaveable{mutableStateOf(emptyList<String>())}
    val requestedFolder=NexusFolderRequest.restore(requestedFolderState)
    val deviceRequest=rememberFolderSelection("device-browser-jump:1",
        "The selected folder could not be restored. Choose it in search again.")
    var requestedDeviceFolder by deviceRequest
    LaunchedEffect(section,deviceRequest.restoring){
        if(section!="Library:DeviceFolders"&&!deviceRequest.restoring)requestedDeviceFolder=emptyList()
    }
    var localVideoFeed by rememberSaveable{mutableStateOf(false)}
    var feedPlaybackRequested by remember{mutableStateOf(false)}
    var localBookDeck by rememberSaveable{mutableStateOf(false)}
    var registeredVisible by remember(section){mutableStateOf(false)}
    var editRegistered by rememberSaveable(section){mutableStateOf(false)}
    if(editRegistered&&registeredVisible){
        NexusFolderMetadataFilterDialog(registeredView.filter,{editRegistered=false},
            title="Filter registered originals"){onRegisteredView(registeredView.copy(filter=it))}
    }
    val focus=LocalFocusManager.current
    val searchFocus=remember{FocusRequester()}
    // Editing occupies the keyboard. Looking at results does not: it must
    // leave folder actions usable without clearing the selected query.
    var editingSearch by rememberSaveable(section,searchSession){mutableStateOf(query.isEmpty())}
    val showSearch=searchSession&&editingSearch
     // A disconnected explicit account never silently expands into all accounts.
    val effectiveCloudScope=cloudAccountScope
    val coreContext=section.startsWith("Core:")
    val acquisitionModule = AcquisitionModule.forRoute(section)
    val cloudContent=cloudMedia&&(section=="CoreGallery"||section=="Library")
    val librarySearch=cloudContent||section=="Library:DeviceFolders"
    val episodeContext=section=="EpisodeAssembly"
    val compactHome=section=="Home"
    // The Library is a file picker, not an immersive viewer. Keep its basic
    // controls fixed outside the scrolling content and sized before touch.
    val fixedLibraryChrome=false
    val immersiveChrome=true
    val destination=NexusNavigationFrame.destination(section)
    fun workspaceLabel(target:String)=when(target){
        "Organising"->"Automation"
        "Downloading"->"Download"
        "Library"->"Gallery"
        else->target
    }
    fun openSections(target:String){
        showTools=false;toolGroup="";sectionMenuTarget=target;showMore=true
    }
    fun toggleSections(target:String){
        if(showMore&&sectionMenuTarget.ifEmpty{destination}==target)showMore=false
        else openSections(target)
    }
    val downloadSearch=destination=="Downloading"
    val workspaceSearch=librarySearch||downloadSearch
    val hasSearchAction=destination=="Library"||downloadSearch
    var downloadSettingsSerial by rememberSaveable{mutableIntStateOf(0)}
    var downloadSettingsOwner by remember{mutableStateOf("")}
    LaunchedEffect(section){if(downloadSettingsOwner!=section)downloadSettingsOwner="";if(section.startsWith("Astra:")){showMore=false;showTools=false;toolGroup=""}}
    fun requestDownloadSettings(){
        focus.clearFocus()
        showMore=false;showTools=false;toolGroup=""
        downloadSettingsOwner=section
        downloadSettingsSerial=if(downloadSettingsSerial==Int.MAX_VALUE)1 else downloadSettingsSerial+1
    }
    val context=NexusNavigationFrame.visibleChoice(section)
    var astraChooserSerial by rememberSaveable{mutableIntStateOf(0)}
    fun requestAstraChooser(){astraChooserSerial=if(astraChooserSerial==Int.MAX_VALUE)1 else astraChooserSerial+1;showMore=false;showTools=false;requestChrome()}
    var specialistOrigin by rememberSaveable{mutableStateOf("")}
    fun openSpecialist(route:String){
        if(route.startsWith("Core:")&&com.ailm.android.ui.navigation.AppDestination.entries.none{it.name==route.substringAfter(":")}){
            android.widget.Toast.makeText(activity,"Unavailable destination",android.widget.Toast.LENGTH_SHORT).show();return
        }
        if(route!=section){
            if(!coreContext&&acquisitionModule==null)specialistOrigin=section
            onRoute(route)
        }
    }
    fun select(target:String,choice:String,resume:Boolean=false){
        specialistOrigin=""
        focus.clearFocus() // Activity snapshots old query/filter/account before switching.
        fun route(value:String){if(resume)onSwitchDestination(value)else onRoute(value)}
        when(target){
            "Library"->{
                libraryContext=choice
                route("Library")
            }
            "Organising"->{
                if(choice in contexts.getValue("Organising"))organisingContext=choice
                route(choice)
            }
            "Downloading"->{downloadingContext=choice;route(choice)}
            "Astra"->{astraContext=choice;route("Astra:"+choice)}
        }
    }
    fun closeFolderSearch(){
        focus.clearFocus();onShowSearch(false)
        if(query.isNotEmpty())onQuery("")
        requestChrome()
    }
    fun openPhoneRoot(){
        homeHandoff.cancel()
        focus.clearFocus()
        requestedDeviceFolder=NexusDeviceTrail.rootRequest
        if(section=="Library:DeviceFolders")onShowAll()else onRoute("Library:DeviceFolders")
    }
    val currentReveal=rememberUpdatedState<()->Unit>{
        if(showSearch){
            focus.clearFocus()
            if(query.isEmpty())onShowSearch(false) else editingSearch=false
        }
        requestChrome()
    }
    // Long-press callbacks can live across recompositions of the media grid.
    val revealFolderActions=remember{ {currentReveal.value()} }
    // Close contextual navigation first. Back must not become a chrome toggle.
    androidx.activity.compose.BackHandler{
        when{
            gallerySettings->gallerySettings=false
            showMore->showMore=false
             showTools->{showTools=false;toolGroup=""}
            searchSession->closeFolderSearch()
            else->if(!onReturn()){
                if(section=="Library"){if(!activity.moveTaskToBack(false))activity.finish()}
                else select("Library","Gallery",resume=true)
            }
        }
    }
    val navigationKey=(activity as? NexusPremiumHomeActivity)?.navigationKey?:0
    LaunchedEffect(navigationKey){
        if(navigationKey>0){
            revealFolderActions();toolGroup=""
            if(destination=="Astra")requestAstraChooser()
        }
    }
    val searchOpen by rememberUpdatedState(searchSession)
    val popupOpen by rememberUpdatedState(showMore||showTools||contextualChrome||gallerySettings)
    val immersiveWorkspace by rememberUpdatedState(immersiveChrome)
    val scrollObserver=remember(scrollContact){
        object:NestedScrollConnection{
            override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset{
                if(!immersiveWorkspace||searchOpen||popupOpen)return Offset.Zero
                if(source==NestedScrollSource.UserInput&&inContact){
                    scrollContact.motion(consumed.x,consumed.y)
                    if(scrollContact.hide()){
                        hideAfterContact=true
                        afterMovement=true;chromeVisible=false
                    }
                } else if(pendingReverse!=0&&(kotlin.math.abs(consumed.y)>1f||kotlin.math.abs(consumed.x)>1f)){
                    // A fling or programmatic motion cannot reveal controls.
                    pendingReverse=0
                    afterMovement=true;chromeVisible=false
                }
                return Offset.Zero
            }
            override suspend fun onPreFling(available:Velocity):Velocity{
                if(!popupOpen&&!searchOpen&&(kotlin.math.abs(available.x)>60f*chromeDensity||kotlin.math.abs(available.y)>60f*chromeDensity)){
                    scrollContact.fling()
                    pendingReverse=0
                    afterMovement=true;chromeVisible=false
                }
                return Velocity.Zero
            }
        }
    }
    LaunchedEffect(pendingReverse){
        val generation=pendingReverse
        if(generation!=0){
            // The release arrives before all nested-fling callbacks on
            // some devices. Only expose after the short settling window.
            kotlinx.coroutines.delay(120L)
            if(pendingReverse==generation&&!inContact&&!popupOpen&&!searchOpen){pendingReverse=0;requestChrome()}
        }
    }
    LaunchedEffect(section){requestChrome()}
    LaunchedEffect(showSearch,section,searchSession){
        if(searchSession&&!workspaceSearch)onShowSearch(false)
        if(showSearch){showMore=false;showTools=false;toolGroup="";requestChrome()}
    }
    @Composable fun RegisteredFilterOptions(close:()->Unit){
        fun done(action:()->Unit){close();action()}
        NexusRegisteredView.categories.forEach{filter->
            DropdownMenuItem(text={Text(when(filter){
                "All"->"All files";"Asterion"->"Asterion files";else->filter
            })},
                trailingIcon=if(category==filter){{NexusActionMark("Review",NexusVisual.silver,18)}}else null,
                onClick={done{onCategory(filter)}})
        }
        HorizontalDivider()
        if(category=="Books"||category=="Videos")DropdownMenuItem(
            text={Text(if(category=="Books") {if(localBookDeck)"Files" else "Covers"} else {if(localVideoFeed)"Grid" else "Playback feed"})},
            onClick={done{if(category=="Books")localBookDeck=!localBookDeck else{localVideoFeed=!localVideoFeed;feedPlaybackRequested=localVideoFeed}}})
        DropdownMenuItem(text={Text("Filter by filename or size")},onClick={done{editRegistered=true}})
        if(registeredView.active)DropdownMenuItem(text={Text("Reset filename, size and order")},
            onClick={done{onRegisteredView(NexusRegisteredView())}})
        HorizontalDivider()
        Text("Sort registered originals",Modifier.padding(horizontal=12.dp,vertical=6.dp),
            style=MaterialTheme.typography.labelMedium,color=MutedColor)
        NexusRegisteredView.orders.forEach{order->
            DropdownMenuItem(text={Text(if(order=="Relevance"&&query.isBlank())"Recently added" else order)},
                trailingIcon=if(order==registeredView.order){{NexusActionMark("Review",NexusVisual.silver,18)}}else null,
                onClick={done{onRegisteredView(registeredView.copy(order=order))}})
        }
    }
    @Composable fun ViewOptions(){
        // Gallery has its own enduring settings and inline directory filters.
        // This legacy systems submenu is never mounted in Gallery.
        if(destination=="Library"||downloadSearch)return
        Box{
            fun open(){showMore=false;toolGroup="";showTools=true}
            NexusFloatingAction("Actions","Current view options",::open)
            NexusAnchoredMenu(expanded=showTools,onDismissRequest={showTools=false;toolGroup=""},
                title=if(toolGroup=="astra")"Astra" else "Current view options",page=toolGroup){
                fun done(action:()->Unit){showTools=false;toolGroup="";action()}
                if(toolGroup.isEmpty())DropdownMenuItem(
                    text={Text(applicationAudio.label)},enabled=!applicationAudio.saving,
                    onClick={done{applicationAudio.act()}})
                if(toolGroup.isNotEmpty()){
                    DropdownMenuItem(text={Text("Back")},onClick={toolGroup=""})
                }
                if(toolGroup.isEmpty())DropdownMenuItem(text={Text("Settings")},onClick={done{openSpecialist("Core:Settings")}})
                when(toolGroup){
                    "processing"->{
                        DropdownMenuItem(text={Text("Cloud move history")},onClick={done{NexusCloudActions.history(activity)}})
                        listOf("Processing history" to "Logs").forEach{(label,route)->
                            DropdownMenuItem(text={Text(label)},onClick={done{openSpecialist("Core:"+route)}})
                        }
                    }
                    else->when(destination){
                        "Library"->Unit
                        else->{
                            DropdownMenuItem(text={Text("Processing tools")},onClick={toolGroup="processing"})
                        }
                    }
                }
            }
        }
    }

    @Composable fun ContextActions(){
        Row(verticalAlignment=Alignment.CenterVertically){
            if(hasSearchAction){
                NexusFloatingAction("Search",if(destination=="Library")"Search all Gallery" else "Search Download"){
                    if(workspaceSearch){editingSearch=true;onShowSearch(true)}
                    else onRoute("Library:Search")
                }
            }
            if(destination=="Library"){
                if(galleryRoot)NexusFloatingAction("Settings","Gallery settings"){gallerySettings=true}
            }else if(downloadSearch)NexusFloatingAction("Settings","Download settings"){requestDownloadSettings()}
            else if(destination!="Astra"&&(destination!="Organising"||section !in NexusAutomationNavigation.sections))ViewOptions()
        }
    }
    @Composable fun SectionMenu(target:String){
        val expanded=showMore&&sectionMenuTarget.ifEmpty{destination}==target
        NexusAnchoredMenu(expanded=expanded,onDismissRequest={showMore=false},title="${workspaceLabel(target)} sections"){
            val menuChoices=contexts.getValue(target)
            menuChoices.forEach{choice->
                val current=if(target=="Library")choice==NexusNavigationFrame.libraryChoice(section) else choice==context
                // Home remains separate from the two Library presentations. Keep the durable Folders route key.
                val label=when(choice){"Search"->"External search";"Transfers"->"Downloads";"Activity"->"Automation";else->choice}
                DropdownMenuItem(text={Text(label,fontWeight=if(current)FontWeight.SemiBold else FontWeight.Normal)},
                    trailingIcon=if(current){{NexusActionMark("Review",NexusVisual.silver,18)}}else null,
                    onClick={showMore=false;select(target,choice,resume=target=="Library"&&choice=="Folders")})
            }
        }
    }
    val destinations=NexusLibraryNavigationMenu.choices.map{when(it){
        "Gallery"->"Library";"Automation"->"Organising";"Download"->"Downloading";else->it
    }}
    fun switchTo(target:String){
        showMore=false;showTools=false;toolGroup=""
        select(target,when(target){
            "Library"->"Gallery"
            "Organising"->organisingContext
            "Astra"->astraContext
            else->downloadingContext
        },resume=true)
    }
    @Composable fun DestinationNavigation(){
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),
            horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically){
            destinations.zip(listOf("Gallery","Automation","Astra","Download")).forEach{(target,mark)->
                val active=target==destination
                Box{
                    Column(Modifier.size(56.dp,56.dp).clickable(onClickLabel=workspaceLabel(target)){
                        if(active&&target=="Astra")requestAstraChooser()
                        else if(!active)switchTo(target)
                    }.semantics{selected=active},horizontalAlignment=Alignment.CenterHorizontally,
                        verticalArrangement=Arrangement.Center){
                        NexusActionMark(mark,if(active)NexusVisual.accent else NexusVisual.text,25,workspaceLabel(target))
                        Spacer(Modifier.height(6.dp))
                        Canvas(Modifier.size(4.dp)){if(active)drawCircle(NexusVisual.accent)}
                    }

                }
            }
        }
    }
    // Action rows in Astra, Review, Suggestions and Downloads are part of
    // the workspace, not floating media overlays. Never unmount those rows
    // when the user scrolls across a button rail, or while a menu is open.
    val setContextualChrome:(Boolean)->Unit=remember(section){{contextualChrome=it}}
    val setGalleryRoot:(Boolean)->Unit=remember(section){{galleryRoot=it}}
    CompositionLocalProvider(LocalNexusContextualChrome provides setContextualChrome,
        LocalNexusGalleryRoot provides setGalleryRoot,
        LocalNexusChromeVisible provides (!searchSession&&(if(destination=="Astra")chromeVisible else !workspaceSearch||fixedLibraryChrome||chromeVisible)),
        LocalNexusRequestChrome provides revealFolderActions,
        LocalNexusContentInteraction provides {
            if(immersiveWorkspace&&!searchOpen&&!showMore&&!showTools&&chromeVisible){
                if(inContact)hideAfterContact=true
                else{afterMovement=true;chromeVisible=false}
            }
        }){
    // Measure both pills and content inside the same system/cutout viewport.
    // Original viewer windows remain independently immersive.
    BoxWithConstraints(Modifier.fillMaxSize().background(CanvasColor)
        .pointerInput(section,searchSession,immersiveChrome){
            if(immersiveChrome&&!searchSession)awaitEachGesture{
                val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                inContact=true
                pendingReverse=0
                scrollContact.begin()
                hideAfterContact=false
                var released=false
                try{
                    val startedVisible=chromeVisible
                    // Final pass lets scroll/pager/AndroidView recognizers get
                    // first refusal. DOWN alone does not establish drag ownership.
                    val initial=awaitPointerEvent(PointerEventPass.Final)
                    val gesture=NexusNavigationGesture(down.position.x,size.width.toFloat(),1.dp.toPx(),
                        viewConfiguration.touchSlop,viewConfiguration.longPressTimeoutMillis,down.isConsumed)
                    if(initial.changes.size!=1)gesture.cancel()
                    do{
                        val event=awaitPointerEvent(PointerEventPass.Final)
                        val point=event.changes.singleOrNull()
                        if(point==null||point.id!=down.id||popupOpen||startedVisible!=chromeVisible){
                            gesture.cancel();if(point==null||point.id!=down.id||popupOpen)scrollContact.cancel()
                        }else{
                            val delta=point.position-down.position
                            when(gesture.observe(delta.x,delta.y,point.uptimeMillis-down.uptimeMillis,
                                point.isConsumed,point.pressed,
                                event.type==androidx.compose.ui.input.pointer.PointerEventType.Release,
                                allowInward=false)){
                                // All horizontal motion stays with the child. The
                                // historical inward action is not granted by this shell.
                                NexusNavigationGesture.Action.INWARD->Unit
                                NexusNavigationGesture.Action.EMPTY_TAP->{
                                    if(startedVisible){afterMovement=true;chromeVisible=false}
                                    else requestChrome()
                                }
                                NexusNavigationGesture.Action.NONE->Unit
                            }
                        }
                        if(event.changes.none{it.pressed}&&
                            event.type==androidx.compose.ui.input.pointer.PointerEventType.Release)released=true
                    }while(event.changes.any{it.pressed})
                }finally{
                    inContact=false
                    if(released&&!popupOpen&&scrollContact.release()){
                        reverseGeneration++
                        if(reverseGeneration==0)reverseGeneration++
                        pendingReverse=reverseGeneration
                    }else if(released&&hideAfterContact&&!popupOpen){
                        afterMovement=true;chromeVisible=false
                    }
                    hideAfterContact=false
                    interaction++
                }
            }
        }
        .semantics{customActions=buildList{
            if(!compactHome)add(CustomAccessibilityAction("Open navigation"){
                revealFolderActions();true
            })
            if(destination!="Astra"&&!showSearch)add(CustomAccessibilityAction("Open Astra"){
                switchTo("Astra");true
            })
            if(destination!="Astra")add(CustomAccessibilityAction(if(destination=="Library")"Open Gallery settings" else "Open current view options"){
                revealFolderActions();showMore=false;toolGroup=""
                if(destination=="Library")gallerySettings=true
                else if(downloadSearch)requestDownloadSettings()
                else if(destination=="Organising"&&section in NexusAutomationNavigation.sections)openSpecialist("Core:Settings")
                else showTools=true
                true
            })
        }}){
        val stackedChrome=maxWidth<520.dp
        // In immersive workspaces the pills float, without resizing content
        // during a gesture. Library instead reserves a permanent bottom row.
        val workspaceInsets=when{
            searchSession->Modifier.imePadding().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            destination!="Library"->Modifier.safeDrawingPadding()
            else->Modifier
        }
        Column(Modifier.fillMaxSize().then(workspaceInsets).nestedScroll(scrollObserver)){
            if(workspaceSearch&&searchSession){
                Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)).padding(horizontal=20.dp)){
                    Row(Modifier.fillMaxWidth().heightIn(min=56.dp),verticalAlignment=Alignment.CenterVertically){
                        NexusFloatingAction("Back",if(downloadSearch)"Close Download search" else "Back to preceding Gallery location",::closeFolderSearch)
                        BasicTextField(value=query,onValueChange=onQuery,singleLine=true,
                            textStyle=TextStyle(color=NexusVisual.text,fontSize=18.sp),
                            cursorBrush=SolidColor(NexusVisual.accent),
                            keyboardOptions=KeyboardOptions(imeAction=androidx.compose.ui.text.input.ImeAction.Search),
                            keyboardActions=KeyboardActions(onSearch={focus.clearFocus();editingSearch=false}),
                            modifier=Modifier.weight(1f).focusRequester(searchFocus),
                            decorationBox={field->Box{if(query.isEmpty())Text(if(downloadSearch)"Search Download" else "Search Gallery",color=NexusVisual.muted,fontSize=18.sp);field()}})
                        NexusFloatingAction("Close","Clear search"){onQuery("");editingSearch=true;searchFocus.requestFocus()}
                    }
                    Box(Modifier.fillMaxWidth().height(0.5.dp).background(NexusVisual.border))
                    if(librarySearch)Text("GALLERY",Modifier.padding(top=22.dp,bottom=12.dp),fontSize=11.sp,letterSpacing=1.5.sp,color=NexusVisual.muted)
                }
                LaunchedEffect(searchSession){if(editingSearch)searchFocus.requestFocus()}
            }
            // Automation observes the entire indexed Library. Its four local
            // scroll/selection states do not follow the Gallery account filter.
            workspaceStates.SaveableStateProvider(if(section in NexusAutomationNavigation.sections)
                "automation:"+section else if(downloadSearch)"download:"+section else if(destination=="Astra")"astra:creation" else section+":"+cloudMedia+":"+effectiveCloudScope){
            if(destination=="Astra"){
                NexusAstraPane(section.substringAfter("Astra:"),Modifier.weight(1f).fillMaxWidth(),effectiveCloudScope,astraChooserSerial){specialist->
                    select("Astra",specialist)
                }
            }else if(cloudContent){
                val seriesRouteKey="series-route:$effectiveCloudScope"
                val retainedSeries=remember(effectiveCloudScope){runCatching{
                    org.json.JSONArray(navigationPrefs.getString(seriesRouteKey,null)).takeIf{route->
                        val owner=route.getString(0);val path=route.getString(1)
                        (effectiveCloudScope.isEmpty()||owner==effectiveCloudScope)&&(path=="/"||NexusFolderVisits.valid(NexusFolderTarget(owner,path)))&&
                            com.openlocal.office.core.FgTeraboxClient.retainedScopeActive(activity,owner)
                    }
                }.getOrNull()}
                var seriesFolder by rememberSaveable(effectiveCloudScope){mutableStateOf(retainedSeries?.optString(1))}
                var seriesAccount by rememberSaveable(effectiveCloudScope){mutableStateOf(retainedSeries?.optString(0)?:effectiveCloudScope)}
                var seriesFilter by rememberSaveable(effectiveCloudScope){mutableStateOf(retainedSeries?.optString(2).orEmpty())}
                LaunchedEffect(seriesFolder,seriesAccount,seriesFilter,effectiveCloudScope){
                    val folder=seriesFolder
                    if(folder==null)navigationPrefs.edit().remove(seriesRouteKey).apply()
                    else navigationPrefs.edit().putString(seriesRouteKey,org.json.JSONArray(listOf(seriesAccount,folder,seriesFilter)).toString()).apply()
                }
                val physicalState=rememberSaveableStateHolder()
                val seriesState=rememberSaveableStateHolder()
                Box(Modifier.weight(1f).fillMaxWidth()){
                    if(seriesFolder!=null&&!searchSession){
                        androidx.activity.compose.BackHandler { seriesFolder=null }
                        seriesState.SaveableStateProvider("virtual:"+seriesAccount+":"+seriesFolder){
                            NexusSeriesLibrary(Modifier.fillMaxSize(),seriesAccount,previewEnabled,onWorkspaceOpen,
                                folderPath=seriesFolder, onClose={seriesFolder=null},filterDraft=seriesFilter,filenameQuery="")
                        }
                    }else physicalState.SaveableStateProvider("physical"){NexusCloudMediaPane(category,query,previewEnabled,effectiveCloudScope,onWorkspaceOpen,
                        handoff=homeHandoff,onCategory=onCategory,onAccount={scope->onStorage(true,scope)},requestedFolder=requestedFolder,
                        onFolderRequestConsumed={requestedFolderState=emptyList()},
                        searchVisible=searchSession,onClearQuery=::closeFolderSearch,onSeries={scope,path,filter->seriesAccount=scope;seriesFolder=path;seriesFilter=filter}){onRoute("Cloud")}}
                }
            }else if(section=="Library:DeviceFolders"){
            if(deviceRequest.restoring)LinearProgressIndicator(Modifier.fillMaxWidth())
            else NexusDeviceFolders(category,query,Modifier.weight(1f).fillMaxWidth(),onWorkspaceOpen,
                handoff=homeHandoff,searchVisible=searchSession,onClearQuery=::closeFolderSearch,previewEnabled=previewEnabled,
                requestedFolder=requestedDeviceFolder,onFolderRequestConsumed={requestedDeviceFolder=emptyList()}){connectFolder,rootStrip->
            DisposableEffect(Unit){
                registeredVisible=true
                onDispose{registeredVisible=false}
            }
            BoxWithConstraints(Modifier.fillMaxSize()){
                val defaultColumns=when{
                    maxWidth>=1180.dp->5
                    maxWidth>=920.dp->4
                    else->3
                }
                val densityPrefs=remember(activity){activity.getSharedPreferences("nexus_registered_gallery",Context.MODE_PRIVATE)}
                val densityKey="columns:"+category
                var columns by rememberSaveable(densityKey){
                    mutableIntStateOf(densityPrefs.getInt(densityKey,defaultColumns).coerceIn(2,5))
                }
                // A legacy ID + SHA cannot stand in for the name, type, owner
                // and byte length the user actually saw when selecting.
                val currentScope=remember(query,category,registeredView.filter){
                    org.json.JSONArray(listOf(query,category,NexusRegisteredView(filter=registeredView.filter).encode())).toString()
                }
                val anchorScope=remember(currentScope,registeredView.order){
                    NexusCorpusProtocol.digest(org.json.JSONArray(listOf("registered:2",currentScope,registeredView.order)).toString())
                }
                val linkedBooks=rememberNexusLinkedAnchor("registered:books:"+anchorScope)
                val linkedVideos=rememberNexusLinkedAnchor("registered:videos:"+anchorScope)
                val selectionState=rememberFolderSelection("registered:2:"+currentScope)
                var selected by selectionState
                val selectionLookup=remember(selected){selected.toHashSet()}
                var picking by rememberSaveable(currentScope){mutableStateOf(false)}
                val selecting=picking||selectionState.active
                DisposableEffect(selecting){
                    setContextualChrome(selecting)
                    onDispose{setContextualChrome(false)}
                }
                androidx.activity.compose.BackHandler(enabled=selecting){
                    picking=false;selected=emptyList()
                }
                var lastVisible by remember{mutableIntStateOf(-1)}
                val visibleRecords=records // SQL already applies the exact category policy.
                val loadedVersions=remember(visibleRecords){NexusFolderSelectionPolicy.index(emptyList(),visibleRecords,::registeredVersion)}
                val choose:(NexusRegistry.Item)->Unit={item->
                    if(!selectionState.restoring){
                        homeHandoff.cancel()
                        revealFolderActions()
                        picking=false
                        val version=registeredVersion(item)
                        selected=if(version in selected)selected-version else selected+version
                    }
                }
                val details:(NexusRegistry.Item)->Unit={item->
                    onLocalCopy(item,NexusCopyChoice.ACTIONS)
                }
                val visible=visibleRecords
                var gallerySelection by rememberSaveable(anchorScope){mutableStateOf<String?>(null)}
                fun openEntry(item:NexusRegistry.Item){
                    if(category=="Books"){
                        val mode=anchorScope+if(localBookDeck)":covers" else ":books-grid"
                        linkedBooks.choose(registeredIdentity(item),mode,NexusLinkedAnchorPolicy.offset(linkedBooks.point,registeredIdentity(item),mode),registeredVersion(item))
                    }
                    if(category=="Videos"){
                        val mode=anchorScope+if(localVideoFeed)":feed" else ":videos-grid"
                        linkedVideos.choose(registeredIdentity(item),mode,NexusLinkedAnchorPolicy.offset(linkedVideos.point,registeredIdentity(item),mode),registeredVersion(item))
                    }
                    homeHandoff.cancel()
                    if(item.mime.startsWith("image/")){
                        if(NexusCardMarker.possible(item.mime,item.displayName)){
                            val ticket=homeHandoff.begin()
                            fun current()=homeHandoff.accepts(ticket)&&!selectionState.active&&gallerySelection==null
                            NexusCardOpen.openIfCard(activity,NexusLibraryProvider.uriForItem(activity,item),item.displayName,
                                Runnable{if(current())gallerySelection=registeredVersion(item)},::current)
                        }else gallerySelection=registeredVersion(item)
                    }else onOpen(item)
                }
                gallerySelection?.let{chosen->
                    val imageRows=remember(visible){visible.filter{it.mime.startsWith("image/")}.associateBy(::registeredVersion)}
                    val images=remember(imageRows,activity){
                        imageRows.map{(key,item)->NexusGalleryItem(key,NexusLibraryProvider.uriForItem(activity,item),
                            item.mime,item.displayName,key)}
                    }
                    NexusGalleryDialog(images,chosen,hasMore,loading,indexFailure,
                        onMore=onMore,onRetry=onLibraryRefresh,onClose={gallerySelection=null},
                        pageProgress=visible.size,preview={entry->imageRows[entry.key]?.let{registeredPreview(it).image}})
                }
                val compact=NexusFolderPolicy.compactFiles(category,visible.count{
                    NexusFolderPolicy.technicalFile(it.displayName,it.mime)
                },visible.size)
                LaunchedEffect(lastVisible,visible.size,hasMore,loading,category){
                    if(lastVisible>=0&&lastVisible>=visible.lastIndex-5&&hasMore&&!loading&&!indexFailure&&(!(category=="Videos"&&localVideoFeed)&&!(category=="Books"&&localBookDeck)))onMore()
                }
                Column(Modifier.fillMaxSize()){
                    if(selectionState.restoring){
                        NexusSelectionBar(selectionState.menuKey,"Restoring selection…",
                            Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),null,emptyList()){
                            picking=false;selected=emptyList()
                        }
                    }else if(!selecting){
                        val narrowed=category!="All"||registeredView.filter.active||query.isNotBlank()
                        val filter=buildList{
                            if(query.isNotBlank())add("Search results")
                            if(category!="All")add(if(category=="Asterion")"Asterion files" else category)
                            if(registeredView.filter.active)add("Filtered")
                            if(registeredView.order!="Relevance")add(registeredView.order)
                        }.joinToString(" · ")
                        NexusPhoneFileActions(onImport,connectFolder,visible.isNotEmpty(),{
                            homeHandoff.cancel()
                            revealFolderActions()
                            picking=true
                        },showSearch,filter,if(narrowed)onShowAll else null){close->RegisteredFilterOptions(close)}
                        if(!showSearch&&query.isBlank())rootStrip()
                    }else if(picking){
                        NexusSelectionBar(selectionState.menuKey,"Tap a file",
                            Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),null,
                            options=if(loadedVersions.isEmpty())emptyList() else listOf(
                                NexusSelectionAction("Select all loaded files"){
                                    picking=false;selected=loadedVersions.keys.toList()
                                }
                            ),onClear={picking=false})
                    }
                    if(indexFailure)Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically){
                        Text(status,Modifier.weight(1f),fontSize=12.sp,color=MutedColor)
                        TextButton(onClick=onLibraryRefresh){Text("Retry")}
                    }
                    if(selected.isNotEmpty()){
                        NexusRegisteredSelectionBar(selectionState,loadedVersions,indexComplete,indexFailure,
                            loading,onLibraryRefresh,homeHandoff,details)
                    }
                Box(Modifier.weight(1f).fillMaxWidth()){
                if(visible.isEmpty()&&category=="All"&&!registeredView.filter.active&&query.isBlank()&&
                    selected.isEmpty()&&indexComplete&&!indexFailure&&!loading){
                    Column(Modifier.align(Alignment.Center).verticalScroll(rememberScrollState()).padding(16.dp),
                        horizontalAlignment=Alignment.CenterHorizontally){
                        Text("No files added yet",style=MaterialTheme.typography.titleMedium)
                        Text("Add a private copy or browse a folder without copying it.",
                            Modifier.padding(top=6.dp),color=MutedColor,
                            textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }else if(category=="Videos"&&localVideoFeed&&visible.isNotEmpty()){
                    NexusVideoFeed(visible,previewEnabled&&feedPlaybackRequested&&!selecting,selectionLookup,choose,
                        {item,position->if(selecting)choose(item)else {
                            val identity=registeredIdentity(item)
                            val mode=anchorScope+":feed"
                            linkedVideos.choose(identity,mode,NexusLinkedAnchorPolicy.offset(linkedVideos.point,identity,mode),registeredVersion(item))
                            onOpenAt(item,position)
                        }},
                        hasMore&&!indexFailure,loading,onMore,anchorScope+":feed",indexComplete,linkedVideos)
                }else if(category=="Books"&&localBookDeck&&visible.isNotEmpty()){
                    NexusCoverDeck(visible,::registeredVersion,{it.displayName},{false},
                        {registeredVersion(it) in selectionLookup},choose,
                        {item->if(selecting)choose(item)else openEntry(item)},
                        hasMore&&!indexFailure,loading,onMore,anchorScope+":covers",indexComplete,linkedAnchor=linkedBooks,identityOf=::registeredIdentity){registeredPreview(it)}
                }else if(category=="Videos"){
                    NexusTwoColumnVideoGrid(visible,Modifier.fillMaxSize(),
                        keyOf=::registeredVersion,onVisible={lastVisible=it},
                        autoplayEnabled=false, // regular Gallery is a retained-poster view
                        anchorScope=anchorScope+":videos-grid",entriesComplete=indexComplete,restoreCanPage=hasMore&&!loading&&!indexFailure,onMissingAnchor=onMore,
                        linkedAnchor=linkedVideos,identityOf=::registeredIdentity,footer={
                            if(visible.isEmpty()&&indexComplete&&!indexFailure&&!loading)
                                Text("No matching registered videos",fontSize=13.sp,color=MutedColor,modifier=Modifier.padding(12.dp))
                            if(loading)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                            if(hasMore&&!loading&&!indexFailure)TextButton(onClick=onMore){Text("More files")}
                            Spacer(Modifier.height(8.dp))}){item,active->
                        val ctx=LocalContext.current
                        val state=registeredPreview(item)
                        val phase=NexusVideoHandoff.phase(state.image!=null,!state.loading,state.failed)
                        NexusVideoTile(item.displayName,state.image,registeredVersion(item) in selectionLookup,
                            {if(selecting)choose(item)else openEntry(item)},{choose(item)},
                            uri=NexusLibraryProvider.uriForItem(ctx,item),autoplay=active,
                            onOpenAt={position->if(selecting)choose(item)else {
                                val identity=registeredIdentity(item)
                                val mode=anchorScope+":videos-grid"
                                linkedVideos.choose(identity,mode,NexusLinkedAnchorPolicy.offset(linkedVideos.point,identity,mode),registeredVersion(item))
                                onOpenAt(item,position)
                            }},
                            poster=NexusPosterControls(phase,state.retry),durationKey=NexusContentThumbnail.durationKey(item))
                    }
                }else if(category=="Books"&&visible.isNotEmpty()){
                    val grid=androidx.compose.foundation.lazy.grid.rememberLazyGridState()
                    NexusRestoreGridAnchor(grid,visible.map(::registeredVersion),anchorScope+":books-grid",
                        indexComplete,hasMore&&!loading&&!indexFailure,onMore,linkedBooks,visible.map(::registeredIdentity))
                    LaunchedEffect(grid,visible.size){
                        snapshotFlow{grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}.collect{lastVisible=it}
                    }
                    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                        columns=androidx.compose.foundation.lazy.grid.GridCells.Fixed(2),state=grid,
                        modifier=Modifier.fillMaxSize(),contentPadding=PaddingValues(8.dp),
                        horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                        items(visible.size,key={registeredVersion(visible[it])}){index->
                            val item=visible[index]
                            Column(Modifier.fillMaxWidth().combinedClickable(
                                onClick={if(selecting)choose(item)else openEntry(item)},onLongClick={choose(item)})){
                                val state=registeredPreview(item)
                                Box(Modifier.fillMaxWidth().aspectRatio(.70f).background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
                                    val pixels=state.image
                                    if(pixels!=null)Image(pixels.asImageBitmap(),item.displayName,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                                    else NexusPreviewRecovery(item.displayName,state)
                                    if(registeredVersion(item) in selectionLookup)Text("✓",Modifier.align(Alignment.TopEnd).padding(10.dp),color=NexusVisual.accent)
                                }
                                Text(item.displayName,Modifier.padding(5.dp),color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
                            }
                        }
                    }
                }else Box(Modifier.fillMaxSize()){
                    if(compact){
                        val list=rememberLazyListState()
                        NexusRestoreListAnchor(list,visible.map(::registeredVersion),anchorScope,indexComplete,hasMore&&!loading&&!indexFailure,onMore)
                        LaunchedEffect(list){
                            snapshotFlow{list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}
                                .collect{lastVisible=it}
                        }
                        LazyColumn(state=list,modifier=Modifier.fillMaxSize(),
                            contentPadding=PaddingValues(start=8.dp,end=8.dp,top=6.dp,bottom=8.dp)){
                            listItems(visible,key=::registeredVersion){item->
                                NexusCompactFileRow(item.displayName,item.mime,item.length,0L,
                                    png=if(NexusCardMarker.possible(item.mime,item.displayName))NexusLibraryProvider.uriForItem(activity,item) else null,
                                    audioKey=if(item.mime.startsWith("audio/"))
                                        NexusObservedAudio.registered(item.locationId,item.sha256) else null,
                                    selected=registeredVersion(item) in selectionLookup,
                                    onOpen={if(selecting)choose(item)else openEntry(item)},
                                    onSelect={choose(item)},onDetails=if(selecting)null else ({details(item)}))
                            }
                            if(visible.isEmpty()&&indexComplete&&!indexFailure&&!loading)item{Text("No matching registered originals",fontSize=13.sp,
                                color=MutedColor,modifier=Modifier.padding(12.dp))}
                            if(loading)item{LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))}
                            if(hasMore&&!loading&&!indexFailure)item{TextButton(onClick=onMore,modifier=Modifier.fillMaxWidth()){
                                Text("More files")
                            }}
                        }
                    }else NexusAdaptiveGallery(visible,columns,{value->
                        columns=value.coerceIn(2,5)
                        densityPrefs.edit().putInt(densityKey,columns).apply()
                    },Modifier.fillMaxSize(),
                        keyOf=::registeredVersion,
                        initialRatio={item->if(item.mime.startsWith("video/"))16f/9f else if(item.mime.startsWith("image/"))1f else 3.8f},
                        onVisible={lastVisible=it},anchorScope=anchorScope,entriesComplete=indexComplete,
                        restoreCanPage=hasMore&&!loading&&!indexFailure,onMissingAnchor=onMore,
                        allowAnimation=false,footer={
                            if(visible.isEmpty()&&indexComplete&&!indexFailure&&!loading)Text("No matching registered originals",fontSize=13.sp,color=MutedColor,modifier=Modifier.padding(12.dp))
                            if(loading)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                            if(hasMore&&!loading&&!indexFailure)TextButton(onClick=onMore,modifier=Modifier.fillMaxWidth()){Text("More files")}
                        }){item,cellSize,onRatio->
                            NexusContentCard(item,selected=registeredVersion(item) in selectionLookup,selecting=selecting,cellSize=cellSize,onRatio=onRatio,onLongClick={choose(item)}){
                                if(selecting)choose(item) else openEntry(item)
                            }
                    }

                }
                }
                }
            }
            }
            } else {
                Box(Modifier.weight(1f).fillMaxWidth()){
                    NexusWorkspace(section=section,onOpen=onWorkspaceOpen,
                        automationContextual=contextualChrome,
                        searchVisible=downloadSearch&&searchSession,
                        searchQuery=if(downloadSearch&&searchSession)query else "",
                        onCloseSearch=::closeFolderSearch,
                        settingsRequest=if(downloadSettingsOwner==section)downloadSettingsSerial else 0,
                        onSearchFor={term->
                            focus.clearFocus()
                            onQuery(term);onShowSearch(true);editingSearch=false
                        },
                        onLibraryRefresh=onLibraryRefresh,onSearchFolder={root,identity,label,folderId,epoch->
                            if(root==null){
                                requestedFolderState=NexusFolderRequest(NexusFolderTarget(identity,label),
                                    requireNotNull(folderId)).state()
                                libraryContext="Gallery"
                                onStorage(true,identity)
                            }else{
                                val grant=NexusDeviceFolderLink.source(root.toString(),requireNotNull(epoch))
                                requestedDeviceFolder=NexusDeviceFolderLink(grant,identity,label).record()
                                libraryContext="Gallery"
                                onRoute("Library:DeviceFolders")
                            }
                        },onCoreRoute={target->
                            when(target){
                                "CoreGallery"->select("Library","Folders")
                                "Library:DeviceFolders"->openPhoneRoot()
                                "Cloud"->onRoute("Cloud")
                                "CloudConnect","Review:files","Review:details","Review:rating"->onRoute(target)
                                "ReturnLibrary"->select("Library",libraryContext)
                                "Back"->{focus.clearFocus();if(!onReturn())select("Library","Home")}
                                "Activity","Review","Tiers","Laboratory"->select("Organising",target)
                                "Taxonomy"->openSpecialist("Core:Tags")
                                "Asterion Bridges","EpisodeAssembly"->onRoute(target)
                                "Creators"->onRoute("Creators")
                                "Search"->onRoute(target)
                                "Suggestions","Modules","Transfers"->select("Downloading",target)
                                "Intelligence"->onRoute("Intelligence")
                                else->if(NexusNavigationFrame.destination(target)=="Downloading")onRoute(target)
                                else if(target.startsWith("Core:")||AcquisitionModule.forRoute(target)!=null)openSpecialist(target)
                                else android.widget.Toast.makeText(activity,"Unavailable destination: "+target,android.widget.Toast.LENGTH_LONG).show()
                            }
                        })
                }
            }
            }

        }
        AnimatedVisibility(visible=immersiveChrome&&!searchSession&&chromeVisible&&!contextualChrome&&!gallerySettings,
            modifier=Modifier.align(Alignment.BottomCenter),
            enter=fadeIn(tween(100)),exit=androidx.compose.animation.ExitTransition.None){
            Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent,CanvasColor.copy(alpha=.88f))))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom+WindowInsetsSides.Horizontal))
                .padding(top=20.dp,bottom=18.dp)){DestinationNavigation()}
        }
        AnimatedVisibility(visible=immersiveChrome&&!searchSession&&chromeVisible&&!contextualChrome&&!gallerySettings,
            modifier=Modifier.align(Alignment.TopEnd)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top+WindowInsetsSides.Horizontal))
                .padding(start=8.dp,end=if(destination=="Library"&&!galleryRoot)48.dp else 8.dp,top=10.dp),
            enter=fadeIn(tween(100)),exit=androidx.compose.animation.ExitTransition.None){ContextActions()}
        if(gallerySettings){
            // The owning settings composable retains its display preferences.
            NexusGallerySettings(onClose={gallerySettings=false;requestChrome()})
        }

    }
    }
}

internal val LocalNexusChromeVisible=compositionLocalOf{true}
internal val LocalNexusContextualChrome=staticCompositionLocalOf<(Boolean)->Unit>{{}}
internal val LocalNexusGalleryRoot=staticCompositionLocalOf<(Boolean)->Unit>{{}}
internal val LocalNexusRequestChrome=staticCompositionLocalOf<()->Unit>{{}}
internal val LocalNexusContentInteraction=staticCompositionLocalOf<()->Unit>{{}}

@Composable
internal fun NexusFloatingPill(modifier:Modifier=Modifier,content:@Composable RowScope.()->Unit){
    Row(modifier,verticalAlignment=Alignment.CenterVertically,content=content)
}

@Composable
internal fun NexusFloatingAction(name:String,description:String,onClick:()->Unit){
    IconButton(onClick=onClick,modifier=Modifier.size(48.dp)){
        NexusActionMark(name,NexusVisual.text,24,description)
    }
}

@Composable
internal fun NexusActionMark(name:String,tint:Color,diameter:Int,description:String?=null){
    val label=if(description==null)Modifier else Modifier.semantics{contentDescription=description}
    Canvas(Modifier.size(diameter.dp).then(label)){
        val u=size.width/24f
        fun line(x1:Float,y1:Float,x2:Float,y2:Float)=drawLine(tint,
            androidx.compose.ui.geometry.Offset(x1*u,y1*u),androidx.compose.ui.geometry.Offset(x2*u,y2*u),
            1.6f*u,cap=androidx.compose.ui.graphics.StrokeCap.Round)
        when(name){
            "Home"->{line(3f,11f,12f,3f);line(12f,3f,21f,11f);line(5f,10f,5f,21f);line(19f,10f,19f,21f);line(5f,21f,19f,21f);line(10f,21f,10f,15f);line(10f,15f,14f,15f);line(14f,15f,14f,21f)}
            "Gallery"->{
                line(3f,15f,3f,4f);line(3f,4f,16f,4f);line(21f,9f,21f,20f);line(21f,20f,7f,20f)
                line(3f,17f,10f,9f);line(10f,9f,15f,15f);line(15f,15f,18f,12f);line(18f,12f,21f,15f)
                drawCircle(tint,1.65f*u,Offset(20f*u,4f*u))
            }
            "Automation","Organise"->{
                val p=androidx.compose.ui.graphics.Path().apply{moveTo(3f*u,15f*u);cubicTo(4f*u,6f*u,17f*u,2f*u,21f*u,6f*u);cubicTo(25f*u,12f*u,13f*u,22f*u,6f*u,20f*u);cubicTo(3f*u,19f*u,2f*u,17f*u,3f*u,15f*u)}
                drawPath(p,tint,style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u,cap=androidx.compose.ui.graphics.StrokeCap.Round))
                drawCircle(tint,2f*u,Offset(12f*u,12f*u));line(5f,5f,8f,3f);line(17f,21f,20f,19f)
            }
            "Settings"->{
                val p=androidx.compose.ui.graphics.Path()
                for(i in 0 until 32){val a=i*Math.PI/16;val r=if(i%4==0||i%4==3)9.3f else 10.8f;val x=(12+r*kotlin.math.cos(a)).toFloat()*u;val y=(12+r*kotlin.math.sin(a)).toFloat()*u;if(i==0)p.moveTo(x,y)else p.lineTo(x,y)}
                p.close();drawPath(p,tint,style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u,join=androidx.compose.ui.graphics.StrokeJoin.Round))
                drawCircle(tint,3.8f*u,Offset(12f*u,12f*u),style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u))
            }
            "Refresh"->{line(5f,10f,7f,5f);line(7f,5f,15f,3f);line(15f,3f,21f,9f);line(21f,9f,17f,9f);line(21f,9f,21f,5f);line(19f,14f,17f,19f);line(17f,19f,9f,21f);line(9f,21f,3f,15f);line(3f,15f,7f,15f)}
            "Astra"->{val p=androidx.compose.ui.graphics.Path().apply{
                moveTo(12f*u,2f*u);quadraticBezierTo(12f*u,10f*u,22f*u,12f*u);quadraticBezierTo(12f*u,13f*u,12f*u,22f*u);quadraticBezierTo(11f*u,13f*u,2f*u,12f*u);quadraticBezierTo(11f*u,10f*u,12f*u,2f*u);close()}
                drawPath(p,tint,style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u,join=androidx.compose.ui.graphics.StrokeJoin.Round))}

            "Download"->{line(12f,2f,12f,16f);line(6f,10f,12f,16f);line(12f,16f,18f,10f);val p=androidx.compose.ui.graphics.Path().apply{moveTo(2f*u,15f*u);quadraticBezierTo(12f*u,30f*u,22f*u,15f*u)};drawPath(p,tint,style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u,cap=androidx.compose.ui.graphics.StrokeCap.Round))}

            "Menu"->{for(y in listOf(6f,12f,18f))line(4f,y,20f,y)}
            "Filter","Order"->{line(3f,8f,7f,8f);line(11f,8f,21f,8f);line(3f,16f,13f,16f);line(17f,16f,21f,16f);drawCircle(tint,2f*u,Offset(9f*u,8f*u),style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u));drawCircle(tint,2f*u,Offset(15f*u,16f*u),style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u))}
            "Actions","More"->{for(x in listOf(5f,12f,19f))drawCircle(tint,1.35f*u,Offset(x*u,12f*u))}

            "Review"->{line(4f,12f,9f,17f);line(9f,17f,20f,6f)}
            "Info"->{drawCircle(tint,9f*u,androidx.compose.ui.geometry.Offset(12f*u,12f*u),style=androidx.compose.ui.graphics.drawscope.Stroke(1.7f*u));line(12f,11f,12f,17f);drawCircle(tint,1.1f*u,androidx.compose.ui.geometry.Offset(12f*u,7f*u))}
            "Cloud"->{val p=androidx.compose.ui.graphics.Path().apply{moveTo(6f*u,19f*u);cubicTo(0f*u,19f*u,1f*u,9f*u,7f*u,10f*u);cubicTo(7f*u,2f*u,18f*u,2f*u,18f*u,11f*u);cubicTo(24f*u,11f*u,24f*u,19f*u,18f*u,19f*u);close()};drawPath(p,tint,style=androidx.compose.ui.graphics.drawscope.Stroke(1.7f*u))}
            "Search"->{drawCircle(tint,6.7f*u,androidx.compose.ui.geometry.Offset(10.3f*u,10.3f*u),style=androidx.compose.ui.graphics.drawscope.Stroke(1.8f*u));line(15.3f,15.3f,21f,21f)}
            "Close"->{line(5f,5f,19f,19f);line(19f,5f,5f,19f)}
            "Add"->{line(12f,4f,12f,20f);line(4f,12f,20f,12f)}
            "Folder"->{line(3f,6f,10f,6f);line(10f,6f,13f,9f);line(13f,9f,21f,9f);line(21f,9f,21f,20f);line(21f,20f,3f,20f);line(3f,20f,3f,6f)}
            "Back"->{line(20f,12f,4f,12f);line(4f,12f,11f,5f);line(4f,12f,11f,19f)}
            "Chevron"->{line(4f,8f,12f,16f);line(12f,16f,20f,8f)}
            else->{for(y in listOf(5f,12f,19f))drawCircle(tint,1.8f*u,androidx.compose.ui.geometry.Offset(12f*u,y*u))}
        }
    }
}

private fun registeredVersion(item:NexusRegistry.Item)=item.registeredSelectionKey()
private fun registeredIdentity(item:NexusRegistry.Item)="registered:location:"+item.locationId

private fun categoryMatch(mime:String,category:String):Boolean{
    val m=mime.lowercase()
    val book=m.contains("pdf")||m.contains("epub")||m.contains("comic")||
        m.contains("wordprocessingml")||m=="text/plain"
    return when(category){
        "Images"->m.startsWith("image/")
        "Videos"->m.startsWith("video/")
        "Books"->book
        "Audio"->m.startsWith("audio/")
        "Assets"->!m.startsWith("image/")&&!m.startsWith("video/")&&!book
        "Other"->!m.startsWith("image/")&&!m.startsWith("video/")&&
            !m.startsWith("audio/")&&!book
        else->true
    }
}

@Composable
private fun NexusVideoFeed(
    items:List<NexusRegistry.Item>,enabled:Boolean,selection:Set<String>,onSelect:(NexusRegistry.Item)->Unit,
    onOpen:(NexusRegistry.Item,Long)->Unit,hasMore:Boolean,loading:Boolean,onMore:()->Unit,
    anchorScope:String,indexComplete:Boolean,linkedAnchor:NexusLinkedAnchor?=null
){
    val pager=rememberPagerState(pageCount={items.size})
    val restoring=NexusRestorePagerAnchor(pager,items.map(::registeredVersion),anchorScope,indexComplete,hasMore&&!loading,onMore,linkedAnchor,items.map(::registeredIdentity))
    val allowed=NexusInlinePreviewAllowed(enabled)&&!restoring
    LaunchedEffect(pager.settledPage,items.size,hasMore,loading){
        if(hasMore&&!loading&&pager.settledPage>=items.lastIndex-2)onMore()
    }
    VerticalPager(state=pager,modifier=Modifier.fillMaxSize(),pageSpacing=6.dp,
        key={registeredVersion(items[it])}){index->
        val item=items[index]
        val context=LocalContext.current
        val active=allowed&&!pager.isScrollInProgress&&index==pager.settledPage
        val uri=remember(item.locationId,item.accountKey,item.sha256){NexusLibraryProvider.uriForItem(context,item)}
        NexusVideoPage(item.displayName,uri,registeredPreview(item),active,registeredVersion(item) in selection,
            onLong={onSelect(item)},durationKey=NexusContentThumbnail.durationKey(item),onOpen={onOpen(item,it)})
    }
}

@Composable
internal fun NexusPreviewRecovery(name:String,state:HomePreview){
    BoxWithConstraints(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
        val showTitle=maxHeight>=72.dp
        val status=if(state.failed)"Failed" else "Unavailable"
        val retryLabel=if(maxWidth>=142.dp)"$status · Retry" else "Retry"
        Column(horizontalAlignment=Alignment.CenterHorizontally){
            if(showTitle)Text(name,color=SilverColor,fontSize=12.sp,
                maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(horizontal=4.dp))
            if(state.loading)LinearProgressIndicator(Modifier.fillMaxWidth(.6f).height(2.dp))
            else TextButton(onClick=state.retry,contentPadding=PaddingValues(horizontal=4.dp),
                modifier=Modifier.semantics{contentDescription="Preview $status. Retry: "+name}){
                Text(retryLabel,maxLines=1,fontSize=12.sp)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NexusContentCard(
    item:NexusRegistry.Item,featured:Boolean=false,selected:Boolean=false,selecting:Boolean=false,
    cellSize:Modifier?=null,onRatio:(Float)->Unit={},onLongClick:(()->Unit)?=null,onClick:()->Unit
){
    val context=LocalContext.current
    val state=registeredPreview(item)
    val thumbnail=state?.image
    val image=item.mime.startsWith("image/")
    val video=item.mime.startsWith("video/")
    val visual=image||video
    val ratio=thumbnail?.let{
        val native=it.width.toFloat()/it.height.coerceAtLeast(1)
        native.coerceIn(.35f,3.8f)
    } ?: if(video)16f/9f else if(item.mime.contains("epub")||item.mime.contains("comic")||item.mime.contains("pdf")) .70f else .88f
    thumbnail?.let{bitmap->SideEffect{onRatio(bitmap.width.toFloat()/bitmap.height.coerceAtLeast(1))}}
    Card(
        modifier=(cellSize?:Modifier.fillMaxWidth()).combinedClickable(onClick=onClick,onLongClick=onLongClick)
            .semantics{
                contentDescription=(if(selected)"Deselect " else if(selecting)"Select " else "Open ")+item.displayName
                if(selecting)stateDescription=if(selected)"Selected" else "Not selected"
            },
        shape=RoundedCornerShape(2.dp),
        colors=CardDefaults.cardColors(containerColor=PaneColor)
    ){
        Column{
            Box(
                (if(cellSize!=null)Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(ratio))
                    .background(NexusVisual.imageBackdrop),
                contentAlignment=Alignment.Center
            ){
                if(thumbnail!=null){
                    Image(bitmap=thumbnail.asImageBitmap(),
                        contentDescription="Original thumbnail: "+item.displayName,
                        modifier=Modifier.fillMaxSize(),
                        contentScale=ContentScale.Fit)
                }else if(visual&&!selecting&&!selected&&state!=null){
                    NexusPreviewRecovery(item.displayName,state)
                }else{
                    Text(item.displayName,color=SilverColor,fontSize=12.sp,maxLines=3,
                        overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(6.dp))
                }
                if(!selected&&cellSize!=null&&NexusCardMarker.possible(item.mime,item.displayName))
                    NexusCardMarker.badge(NexusLibraryProvider.uriForItem(context,item),Modifier.align(Alignment.BottomStart).padding(4.dp))
                if(selected)Text("✓",Modifier.align(Alignment.TopEnd).padding(10.dp),color=NexusVisual.accent)
            }
            // File labels stay readable but never overwhelm the visual gallery.
            if(cellSize==null&&(!image||thumbnail==null))Column(Modifier.padding(horizontal=8.dp,vertical=7.dp)){
                Text(item.displayName,color=IvoryColor,fontSize=12.sp,
                    fontWeight=FontWeight.Medium,maxLines=1,
                    overflow=TextOverflow.Ellipsis)
                if(!visual){
                    Text(formatSize(item.length),
                        color=MutedColor,fontSize=11.sp,
                        modifier=Modifier.padding(top=3.dp),
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private fun formatSize(bytes:Long):String=when{
    bytes>=1024L*1024L*1024L->"%.1f GiB".format(bytes/1073741824.0)
    bytes>=1024L*1024L->"%.1f MiB".format(bytes/1048576.0)
    else->(bytes/1024L).toString()+" KiB"
}

internal object NexusWebsiteOpen {
    private val digest=Regex("[0-9a-f]{64}")
    fun validKey(value:String):Boolean=digest.matches(value)
    fun key(url:String):String=java.security.MessageDigest.getInstance("SHA-256")
        .digest(url.toByteArray(Charsets.UTF_8)).joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}

    internal fun savedRoute(site:IndexedSource):String?{
        if(com.azrael.pixivdumpsync.ProviderRetirement.isRetired(site.url)||
            com.azrael.pixivdumpsync.RegistrationMedia.removedGallerySource(site.url))return null
        if(AdaptiveProviderActions.isRegistration(site.adapter))
            return AcquisitionModule.forAdaptiveArea(site.moduleArea)?.route
        if(site.adapter !in setOf("generic","native",com.azrael.pixivdumpsync.AdultGalleryActions.INDEX_ADAPTER))return null
        if(site.moduleArea !in AdaptiveProviderRouting.areas&&site.moduleArea !in setOf("X","KOIKATSU","TORRENTS"))return null
        return "Indexed sources:"+site.moduleArea
    }
    internal fun exactIndexed(rows:List<IndexedSource>,area:String,focus:String):IndexedSource?=
        rows.singleOrNull{savedRoute(it)=="Indexed sources:"+area&&key(it.url)==focus}
    internal fun sameTarget(previous:IndexedSource,current:IndexedSource):Boolean=
        previous.url==current.url&&previous.area==current.area&&previous.moduleArea==current.moduleArea&&
            previous.adapter==current.adapter&&savedRoute(current)!=null
    internal fun retainedAddress(address:String,websiteMode:Boolean):String?{
        if(!websiteMode||com.azrael.pixivdumpsync.RegistrationMedia.removedGallerySource(address)||
            NexusDirectAcquisition.admissionProblem(address)==null||
            com.azrael.pixivdumpsync.SelectedOriginalDestination.exactFilename(address)!=null)return null
        return AdaptiveProviderActions.websiteAddress(address)?.toString()
    }

    // A site may enter a persistent source registry, unlike a short-lived
    // signed file link. Never copy credentials, fragments or query arguments.
    fun website(address:String):String?{
        if(NexusDirectAcquisition.admissionProblem(address)==null)return null
        val parsed=AdaptiveProviderActions.websiteAddress(address)?:return null
        if(!AdaptiveProviderActions.supports(parsed.toString()))return null
        return parsed.toString()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NexusAcquireDialog(onCancel:()->Unit,onDownloads:(String)->Unit,
                               onWebsite:(IndexedSource)->Unit,onRetained:(IndexedSource)->Unit,
                               initialAddress:String="",draft:NexusLinkDraft){
    val activity=LocalContext.current as android.app.Activity
    val app=activity.applicationContext
    val jobScope=androidx.compose.runtime.rememberCoroutineScope()
    var submitting by remember{mutableStateOf(false)}
    var receipt by rememberSaveable{mutableStateOf<String?>(null)}
    var confirmed by rememberSaveable{mutableStateOf(false)}
    var submitProblem by rememberSaveable{mutableStateOf<String?>(null)}
    // Never serialize a signed URL into the Activity state. Only the
    // proposed UUID and its separately confirmed admission survive.
    var url by remember{mutableStateOf(initialAddress)}
    var attempted by remember{mutableStateOf(false)}
    var refusedPaste by rememberSaveable{mutableStateOf(false)}
    val selected=if(refusedPaste)"" else url.trim()
    var accessNeeded by remember(selected){mutableStateOf(false)}
    var accessSheet by remember(selected){mutableStateOf(false)}
    var accessReady by remember(selected){mutableStateOf(false)}
    var requirement by remember(selected){mutableStateOf<NexusDownloadRequirement?>(null)}
    var resumePower by remember(selected){mutableStateOf(false)}
    var changingPower by remember{mutableStateOf(false)}
    fun blocked(failure:Exception,fallback:String){
        val issue=NexusDownloadRecovery.requirement(failure)
        requirement=issue
        submitProblem=issue?.guidance?:fallback
        accessNeeded=issue==NexusDownloadRequirement.ACCOUNT
        accessReady=false
    }
    if(accessSheet)NexusDownloadAccess({accessSheet=false}){
        accessSheet=false;accessReady=true;accessNeeded=false;requirement=null;submitProblem=null
    }
    if(resumePower)AlertDialog(
        onDismissRequest={resumePower=false}, title={Text("Resume acquisition?")},
        text={Text("Re-enable scheduled sources, background downloads and authorized cloud uploads. This link won’t be submitted automatically.")},
        confirmButton={TextButton(onClick={
            resumePower=false
            if(changingPower)return@TextButton
            changingPower=true
            jobScope.launch{
                try{
                    withContext(Dispatchers.IO){
                        com.azrael.pixivdumpsync.AppPower.set(app,true)
                        NexusDownloadRecovery.power(app)
                    }
                    requirement=null
                    submitProblem="Acquisition resumed. Review your selection and tap Acquire."
                }catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
                catch(_:Exception){submitProblem="Could not confirm resume. Check Downloads before retrying."}
                finally{changingPower=false}
            }
        }){Text("Resume acquisition")}},
        dismissButton={TextButton(onClick={resumePower=false}){Text("Cancel")}}
    )
    var module by remember(selected){mutableStateOf(draft.selection(selected)?.area)}
    var choosing by remember(selected){mutableStateOf(false)}
    val registerable=remember(selected){
        try{NexusWebsiteOpen.website(selected)}catch(_:Exception){null}
    }
    val route=remember(selected){
        try{NexusSelectedLink.plan(selected)}catch(_:Exception){
            NexusSelectedLink.Plan(NexusSelectedLink.Route.UNSUPPORTED,issue="Check the original address.")
        }
    }
    val profile=remember(selected){NexusSharedLink.profile(selected)}
    var owner by remember(profile){mutableStateOf<String?>(null)}
    LaunchedEffect(profile){
        if(profile?.pixiv==true)owner=withContext(Dispatchers.IO){
            runCatching{NexusSharedLink.owner(app)}.getOrNull()
        }
    }
    var index by remember(selected){mutableStateOf(registerable!=null&&
        (route.route==NexusSelectedLink.Route.UNSUPPORTED||draft.selection(selected)?.website==true))}
    val retainedAddress=remember(selected,index,route){
        NexusWebsiteOpen.retainedAddress(selected,index||route.route==NexusSelectedLink.Route.UNSUPPORTED)
    }
    var retainedRead by remember(retainedAddress){mutableStateOf<Result<List<IndexedSource>>?>(null)}
    var retainedRetry by remember(retainedAddress){mutableIntStateOf(0)}
    LaunchedEffect(retainedAddress,retainedRetry){
        val address=retainedAddress?:return@LaunchedEffect
        retainedRead=try{
            Result.success(runInterruptible(Dispatchers.IO){AdaptiveProviderActions.registeredChoices(app,address)})
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){Result.failure(e)}
    }
    val checkingRetained=retainedAddress!=null&&retainedRead==null
    val known=retainedRead?.getOrNull()
    val retainedSite=known?.singleOrNull()?.takeIf{NexusWebsiteOpen.savedRoute(it)!=null}
    val retainedProblem=when{
        retainedRead?.isFailure==true->"Saved websites could not be read. Check again."
        known!=null&&known.size>1->AdaptiveProviderActions.AMBIGUOUS_REGISTRATION
        !known.isNullOrEmpty()&&retainedSite==null->"This saved website is unavailable in its current module."
        else->null
    }
    val website=registerable?.takeIf{index&&!checkingRetained&&retainedSite==null&&retainedProblem==null}
    // A donor may have accepted work before a rotation or process loss.
    // Store only its view selector in Android state. Never replay a native
    // submission, or serialize an arbitrary provider response or locator.
    var nativeAction by rememberSaveable{mutableStateOf<String?>(null)}
    var nativeResult by remember{mutableStateOf(draft.response)}
    val nativeReview=nativeAction?.takeUnless{submitting}
    val needsModule=retainedSite==null&&!checkingRetained&&retainedProblem==null&&(website!=null||
        route.area==null&&route.route in setOf(NexusSelectedLink.Route.ONE_OFF,NexusSelectedLink.Route.NATIVE))
    val moduleChoices=if(website!=null)AdaptiveProviderRouting.modules else
        NexusSelectedLink.modules(route)
    val selectedModule=module?.takeIf{it in moduleChoices}
    val selectedArea=if(website!=null)selectedModule else route.area?:selectedModule
    SideEffect{draft.store(url,index,selectedModule);draft.response=nativeResult}
    // Capture only the one-way identity before an interruptible write. A
    // recreated dialog can check a committed row, never repeat a submission.
    var checkingKey by rememberSaveable{mutableStateOf<String?>(null)}
    var checkingArea by rememberSaveable{mutableStateOf<String?>(null)}
    var reread by remember{mutableIntStateOf(0)}
    val restoring=checkingKey!=null&&!submitting
    LaunchedEffect(restoring,reread){
        if(!restoring)return@LaunchedEffect
        val pin=checkingKey?:return@LaunchedEffect
        val area=checkingArea?:return@LaunchedEffect
        val site=try{
            runInterruptible(Dispatchers.IO){
                com.azrael.pixivdumpsync.SourceIndex.status(app,area).singleOrNull{
                    it.moduleArea==area&&AdaptiveProviderActions.isRegistration(it.adapter)&&
                        NexusWebsiteOpen.key(it.url)==pin
                }
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){null}
        if(checkingKey!=pin)return@LaunchedEffect
        if(site!=null)onRetained(site)
        else submitProblem="Website registration not confirmed. Check again or close and inspect the module."
    }
    val problem=if(refusedPaste)"Paste one complete address up to 4,096 characters. The previous address was not selected."
        else retainedProblem?:if(attempted&&website==null&&retainedSite==null)route.issue else null
    val showModules=choosing&&needsModule&&!submitting&&receipt==null&&nativeReview==null&&
        checkingKey==null&&moduleChoices.isNotEmpty()
    val linkFormScroll=rememberScrollState()
    fun closeLinkPage(){
        if(submitting)return
        if(showModules)choosing=false else onCancel()
    }
    AlertDialog(
        onDismissRequest=::closeLinkPage,
        title={Text(when{
            showModules->"Choose a module"
            receipt!=null||nativeReview!=null->"Selected item"
            retainedSite!=null->"Saved website"
            website!=null||checkingKey!=null->"Index a website"
            else->"Add a link"
        })},
        text=dialogBody@{
            // Keep the choices in the same measured dialog viewport, not a
            // separately focused menu window anchored beside the keyboard.
            // Switching pages does not save/register the selected address.
            if(showModules){
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())){
                    moduleChoices.forEach{(area,label)->
                        DropdownMenuItem(
                            text={Text(label)},
                            trailingIcon=if(area==selectedModule){{NexusActionMark("Review",NexusVisual.silver,18)}}else null,
                            onClick={module=area;choosing=false;submitProblem=null}
                        )
                    }
                }
                return@dialogBody
            }
            val linkFocus=androidx.compose.ui.platform.LocalFocusManager.current
            Column(Modifier.fillMaxWidth().verticalScroll(linkFormScroll)){
                if(receipt==null&&nativeReview==null)Text(when{
                    checkingKey!=null->"Checking the selected website in "+(checkingArea?.let{AdaptiveProviderRouting.modules[it]}?:"its module")+"…"
                    checkingRetained->"Checking for this saved website…"
                    retainedSite!=null->"Open this website’s saved catalogue in "+(AdaptiveProviderRouting.modules[retainedSite.moduleArea]?:retainedSite.moduleArea)+". Nothing will be indexed or downloaded."
                    website!=null->"Choose a module to inspect this website and index verified results. This does not start a download or enable sync."
                    route.route==NexusSelectedLink.Route.ONE_OFF->"Check the selected item and retrieve its verified originals once. No website or automatic sync will be added. Requires a TeraBox download destination."
                    route.route==NexusSelectedLink.Route.NATIVE->"Use this provider’s original download route. This does not enable automatic sync."
                    route.route==NexusSelectedLink.Route.DIRECT_VIDEO->"Download the selected video using Android’s connection."
                    else->"Paste an HTTPS item, website or supported torrent link."
                },color=MutedColor,fontSize=13.sp)
                if(receipt!=null)Text(
                    (if(submitting)"Confirming job " else if(confirmed)"Accepted job " else "Could not confirm admission for job ")+receipt+
                        ". Open Downloads to see this job and its outcome.",
                    modifier=Modifier.padding(top=10.dp)
                ) else if(nativeReview!=null){
                    Text(nativeResult?:submitProblem?:
                        "The previous request could not be confirmed after reopening. Check its status before trying again. Nexus did not submit it again.")
                }else if(checkingKey==null){
                    OutlinedTextField(
                        value=url,onValueChange={
                            refusedPaste=it.length>4096
                            if(!refusedPaste){url=it;draft.address=it}
                            submitProblem=null;attempted=false;requirement=null;accessNeeded=false
                        },enabled=!submitting,
                        singleLine=true,label={Text("Item or website link")},isError=problem!=null,
                        modifier=Modifier.fillMaxWidth().padding(top=14.dp),
                        shape=RoundedCornerShape(12.dp)
                    )
                    if(profile!=null){
                        val pin=owner
                        Text(if(profile.pixiv&&pin==null)"Connect Pixiv to save this artist."
                            else profile.title+" · saving adds no new automatic checks or downloads.",
                            style=MaterialTheme.typography.bodySmall)
                        TextButton(enabled=!submitting&&(!profile.pixiv||pin!=null),onClick={
                            submitting=true;submitProblem=null;nativeAction=if(profile.pixiv)"PIXIV" else "X"
                            jobScope.launch{
                                try{
                                    nativeResult=withContext(Dispatchers.IO){
                                        NexusSharedLink.save(app,selected,profile,pin)
                                    }
                                }catch(stop:kotlinx.coroutines.CancellationException){throw stop}
                                catch(_:Exception){submitProblem="Could not confirm this profile. Check its source before retrying."}
                                finally{submitting=false}
                            }
                        }){Text("Save profile without syncing")}
                    }
                    if(registerable!=null&&route.route!=NexusSelectedLink.Route.UNSUPPORTED){
                        FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            FilterChip(selected=!index,enabled=!submitting,onClick={
                                if(index){index=false;module=null;choosing=false;submitProblem=null}
                            },
                                label={Text("This item")})
                            FilterChip(selected=index,enabled=!submitting,onClick={
                                if(!index){index=true;module=null;choosing=false;submitProblem=null}
                            },
                                label={Text("Index website")})
                        }
                    }
                    if(!index&&route.area!=null)Text("Module: "+(AdaptiveProviderRouting.modules[route.area]?:route.area),
                        fontSize=13.sp,modifier=Modifier.padding(top=8.dp))
                    if(needsModule){
                        if(!index&&route.name?.endsWith(".pdf",true)==true&&
                            "BOOKS" in moduleChoices&&"COMICS" in moduleChoices){
                            Text("For this PDF, choose Books for a text EPUB or Comics for an illustrated ZIP.",
                                style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(top=8.dp))
                        }
                        if(website?.endsWith(".")==true)Text("The address ends in a period. Check that the page path is correct.",
                            color=MutedColor,fontSize=12.sp,modifier=Modifier.padding(top=6.dp))
                        OutlinedButton(enabled=!submitting&&moduleChoices.isNotEmpty(),onClick={
                            linkFocus.clearFocus()
                            choosing=true
                        },modifier=Modifier.fillMaxWidth().padding(top=8.dp)){
                            Text(selectedModule?.let{moduleChoices[it]}?:"Choose a module")
                        }
                    }
                }
                if(receipt==null&&submitting)LinearProgressIndicator(Modifier.fillMaxWidth().padding(top=10.dp))
                if(nativeReview==null)submitProblem?.let{Text(it,color=MaterialTheme.colorScheme.error)}
                if(receipt==null&&nativeReview==null&&!index){
                    val issue=requirement
                    if(accessNeeded){
                        val owner=com.openlocal.office.core.FgPermanentStorage.current(app)
                        if(owner==null||owner.expired)TextButton(enabled=!submitting,onClick={accessSheet=true}){
                            Text(if(owner==null)"Connect" else "Reconnect")
                        }else if(owner.paused)TextButton(enabled=!submitting,onClick={
                            jobScope.launch{
                                try{
                                    withContext(Dispatchers.IO){com.azrael.pixivdumpsync.NduSettings.setPaused(app,false)}
                                    accessReady=true;accessNeeded=false;requirement=null;submitProblem=null
                                }catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
                                catch(_:Exception){submitProblem="Couldn’t resume uploads. Try again."}
                            }
                        }){Text("Resume uploads")}
                    }
                    if(issue?.needsNetwork==true)TextButton(enabled=!submitting,onClick={
                        NexusNetworkRouteDialog.show(activity,com.asterion.videoflow.NetworkRoute.siteKey(selected))
                    }){Text("Network route")}
                    if(issue==NexusDownloadRequirement.POWER)
                        TextButton(enabled=!submitting&&!changingPower,onClick={resumePower=true}){
                            Text(if(changingPower)"Resuming…" else "Resume acquisition")
                        }
                    if(issue==NexusDownloadRequirement.FOLDER)
                        TextButton(enabled=!submitting,onClick={
                            jobScope.launch{
                                val account=try{withContext(Dispatchers.IO){NexusCloudPublication.publicationScope(app)}}
                                catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
                                catch(_:Exception){""}
                                if(account.isBlank())accessSheet=true
                                else NexusPublicationFolders.showMappings(activity,account)
                            }
                        }){Text("Download destinations")}
                }
                if(accessReady&&receipt==null&&nativeReview==null&&!index&&!submitting)
                    Text("Review your selection and tap Acquire when ready.",style=MaterialTheme.typography.bodySmall)
                if(problem!=null)Text(problem,color=MaterialTheme.colorScheme.error,
                    modifier=Modifier.padding(top=6.dp),fontSize=12.sp)
            }
        },
        confirmButton={
            if(showModules)Unit
            else if(receipt!=null)TextButton(enabled=!submitting,onClick={receipt?.let(onDownloads)}){Text("Open Downloads")}
            else if(nativeReview!=null)TextButton(onClick={
                val host=activity as? NexusPremiumHomeActivity
                onCancel()
                host?.inspectNativeAdmission(nativeReview)
            }){Text(when(nativeReview){"PIXIV"->"Open Pixiv";"X"->"Open X";else->"Open Downloads"})}
            else if(checkingKey!=null)TextButton(enabled=restoring&&submitProblem!=null,onClick={
                submitProblem=null;reread++
            }){Text(if(submitting)"Saving…" else "Check again")}
            else if(checkingRetained)TextButton(enabled=false,onClick={}){Text("Checking website…")}
            else if(retainedRead?.isFailure==true)TextButton(onClick={
                retainedRead=null;retainedRetry++
            }){Text("Retry website check")}
            else if(retainedProblem!=null)Unit
            else if(retainedSite!=null)TextButton(enabled=!submitting,onClick={
                val address=retainedAddress?:return@TextButton
                submitting=true;submitProblem=null
                jobScope.launch{
                    try{
                        val current=runInterruptible(Dispatchers.IO){
                            AdaptiveProviderActions.registeredChoices(app,address).singleOrNull()
                        }
                        if(current!=null&&NexusWebsiteOpen.sameTarget(retainedSite,current))onRetained(current)
                        else submitProblem="This registration changed. Re-enter the exact website address."
                    }catch(e:kotlinx.coroutines.CancellationException){throw e}
                    catch(_:Exception){submitProblem="Could not open this saved website. Retry or check Sources."}
                    finally{submitting=false}
                }
            }){Text("Open saved website")}
            else if(website!=null)TextButton(enabled=!submitting&&selectedModule!=null,onClick={
                val area=module?:return@TextButton
                if(area !in moduleChoices)return@TextButton
                val seed=website?:return@TextButton
                submitting=true;submitProblem=null
                checkingArea=area;checkingKey=NexusWebsiteOpen.key(seed)
                jobScope.launch{
                    try{
                        val site=runInterruptible(Dispatchers.IO){
                            AdaptiveProviderActions.prepareWebsite(app,seed,area)
                        }
                        checkingKey=null;checkingArea=null
                        onWebsite(site)
                    }catch(e:kotlinx.coroutines.CancellationException){throw e}
                    catch(e:Exception){
                        checkingKey=null;checkingArea=null
                        submitProblem=when{
                            e.message==AdaptiveProviderActions.AMBIGUOUS_REGISTRATION->AdaptiveProviderActions.AMBIGUOUS_REGISTRATION
                            e is IllegalArgumentException||e is IllegalStateException->
                                "Cannot add this website to the chosen module. Check existing registrations or choose its saved module."
                            else->"Could not confirm website registration. Check the module before retrying."
                        }
                    }finally{submitting=false}
                }
            }){Text("Index website")}
            else TextButton(enabled=!submitting&&!changingPower&&selected.isNotEmpty()&&(!needsModule||selectedArea!=null),onClick={
                attempted=true;submitProblem=null;accessReady=false;accessNeeded=false;requirement=null
                if(route.route==NexusSelectedLink.Route.NATIVE){
                    val area=selectedArea?:return@TextButton
                    submitting=true;nativeAction="DOWNLOADS"
                    jobScope.launch{
                        try{
                            nativeResult=withContext(Dispatchers.IO){
                                acquireNexusEntry(activity,NexusSelectedLink.nativeEntry(selected,area))
                            }
                        }catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(e:Exception){
                            if(NexusDownloadRecovery.requirement(e)!=null)nativeAction=null
                            blocked(e,"Couldn’t confirm this original. Check access and Downloads before retrying.")
                        }
                        finally{submitting=false}
                    }
                }else if(route.route==NexusSelectedLink.Route.DIRECT_VIDEO||route.route==NexusSelectedLink.Route.ONE_OFF){
                    val proposed=java.util.UUID.randomUUID()
                    submitting=true;receipt=proposed.toString();confirmed=false
                    jobScope.launch{
                        try{
                            val id=withContext(Dispatchers.IO){
                                if(route.route==NexusSelectedLink.Route.ONE_OFF)
                                    com.asterion.videoflow.NexusDirectAcquisitionWorker.submitSelected(
                                        app,selected,requireNotNull(selectedArea),proposed)
                                else com.asterion.videoflow.NexusDirectAcquisitionWorker.submit(app,selected,proposed)
                            }
                            receipt=id.toString();confirmed=true
                        }catch(e:com.asterion.videoflow.NexusDirectAcquisitionWorker.Unconfirmed){
                            receipt=e.job.toString();confirmed=false
                        }catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(e:Exception){
                            receipt=null
                            blocked(e,"Could not submit this download. Check Downloads before retrying.")
                        }
                        finally{submitting=false}
                    }
                }
            }){Text(if(submitting)"Submitting…" else if(route.kind=="torrent")"Choose files" else "Acquire")}
        },
        dismissButton={TextButton(enabled=!submitting,onClick=::closeLinkPage){
            Text(if(showModules)"Back" else if(receipt==null&&nativeReview==null)"Cancel" else "Close")
        }}
    )
}

internal object NexusContentThumbnail {
    fun durationKey(item:NexusRegistry.Item)="retained-video:"+item.locationId+":"+item.sha256
    private fun sampledImage(context:android.content.Context,open:()->java.io.InputStream?):Bitmap?{
        val source=open()?:return null
        try{
            return source.use{com.openlocal.office.core.FgRounderOriginalPreviews.decodePreview(it)}
        }catch(interrupted:java.io.InterruptedIOException){throw interrupted}
        catch(unavailable:java.io.IOException){
            // Real archive/embedded cover bytes can exceed the encoded
            // preview limit. Use the existing bounded temporary decoder,
            // not power-of-two undersampling or an upscaled thumbnail.
            return open()?.use{com.openlocal.office.core.FgRounderOriginalPreviews.decodeOriginalPreview(context,it,-1L)}
        }
    }
    internal fun identity(item:NexusRegistry.Item)=com.openlocal.office.core.FgDerivedPreviewCache.withLegacyAlias(
        com.openlocal.office.core.FgDerivedPreviewCache.identity("registry-content-v3",item.accountKey,item.sha256,item.mime),
        com.openlocal.office.core.FgDerivedPreviewCache.identity(
            if(item.mime.startsWith("video/"))"registry-location-video-quality-v2" else "registry-location-v1",
            item.accountKey,item.locationId.toString(),item.sha256,item.mime))

    private fun signalIdentity(item:NexusRegistry.Item,retainedPin:Boolean=false)=
        com.openlocal.office.core.FgDerivedPreviewCache.identity(
            if(retainedPin)"registry-retained-audio-signal-v1" else "registry-content-audio-signal-v1",
            item.accountKey,item.sha256,item.mime,if(retainedPin)item.locationId.toString() else "")
    internal fun localReady(c:android.content.Context,item:NexusRegistry.Item):Boolean{
        val key=identity(item)
        if(com.openlocal.office.core.FgDerivedPreviewCache.hasVerifiedDurable(c,key)){
            if(!item.mime.startsWith("video/"))return true
            if(com.openlocal.office.core.FgDerivedPreviewCache.loadValidated(c,key,null,false){
                    com.openlocal.office.core.FgRounderVideoPreviews.usableFrame(it)}!=null)return true
        }
        return item.mime.startsWith("audio/")&&com.openlocal.office.core.FgDerivedPreviewCache.hasVerifiedDurable(c,signalIdentity(item))
    }
    private fun cachedSignal(c:android.content.Context,item:NexusRegistry.Item,retainedPin:Boolean=false):Bitmap?=
        if(item.mime.startsWith("audio/"))com.openlocal.office.core.FgDerivedPreviewCache.loadCached(c,signalIdentity(item,retainedPin)) else null

    fun load(context:android.content.Context,item:NexusRegistry.Item):Bitmap?=
        runCatching{loadChecked(context,item)}.getOrNull()

    private class AbsentArtwork:java.io.IOException()

    private fun sharedCloud(c:android.content.Context,item:NexusRegistry.Item):NexusCloudPreviewSource{
        val registry=NexusRegistry(c)
        val selected=registry.findLocation(item.locationId,item.sha256)?:throw java.io.IOException("Selected catalogue location no longer exists")
        require(selected.accountKey==item.accountKey&&selected.sourceKind=="cloud-verified"&&selected.length==item.length&&selected.mime==item.mime)
        val exact=registry.exactVerifiedCloudLocation(selected)?:throw java.io.IOException("Selected verified cloud location unavailable")
        require(exact.account==item.accountKey&&exact.sha256==item.sha256&&exact.length==item.length&&
            com.openlocal.office.core.FgTeraboxClient.retainedScopeActive(c,exact.account))
        val indexed=com.openlocal.office.core.FgTeraboxSearchIndex.cachedPreviewMetadata(c,exact.account,exact.path,exact.length)
            ?.takeIf{it.objectId==exact.fsId.toString()&&it.checksum==exact.md5}
        val book=item.mime.contains("pdf")||item.mime.contains("epub")||item.mime.contains("comic")||
            NexusRarBook.supported(item.mime)||NexusFolderPolicy.visible("Books",exact.path,item.mime,false)
        return NexusCloudPreviewSource(exact.account,exact.path,exact.path.substringAfterLast('/'),
            exact.length,indexed?.modified?:0L,exact.fsId.toString(),exact.md5,book)
    }

    /** Registry and provider catalogues must never schedule two decodes of
     * the same immutable remote original. Older independent SHA-keyed
     * pixels remain readable while the exact provider key catches up. */
    internal fun sharedCloudReady(c:android.content.Context,item:NexusRegistry.Item):Boolean{
        val source=sharedCloud(c,item)
        if(source.hasDurable(c))return true
        if(source.linkedModel||source.textPage)return false
        return localReady(c,item)
    }

    internal fun adoptRegisteredCloudPreview(c:android.content.Context,source:NexusCloudPreviewSource):Boolean{
        if(!source.canAdoptRegistered||source.checksum==null)return false
        val fsId=source.objectId.toLongOrNull()?:return false
        val registry=NexusRegistry(c)
        val remote=registry.remote(source.scope,fsId)?:return false
        if(remote.path!=source.path||remote.length!=source.size||remote.md5!=source.checksum||
            !registry.hasVerifiedCloudLocation(remote))return false
        val item=registry.findSourceRevision("cloud-verified",source.scope,"terabox:"+source.scope+":"+fsId,remote.sha256)?:return false
        val mediaMatches=when(source.kind){
            "original-still"->item.mime.startsWith("image/")||NexusUgoiraDrawable.supports(item.displayName,item.mime)
            "visible"->item.mime.startsWith("video/")
            "audio-cover"->item.mime.startsWith("audio/")
            else->false
        }
        if(!mediaMatches||item.length!=source.size)return false
        fun current():Boolean{
            val fresh=registry.findLocation(item.locationId,item.sha256)?:return false
            val selected=registry.exactVerifiedCloudLocation(fresh)?:return false
            return fresh.accountKey==item.accountKey&&fresh.mime==item.mime&&fresh.length==item.length&&
                selected.account==remote.account&&selected.path==remote.path&&selected.fsId==remote.fsId&&
                selected.sha256==remote.sha256&&selected.md5==remote.md5&&selected.length==remote.length&&
                com.openlocal.office.core.FgTeraboxClient.retainedScopeActive(c,source.scope)
        }
        if(!current())return false
        val primary=identity(item)
        val cover=com.openlocal.office.core.FgDerivedPreviewCache.hasVerifiedDurable(c,primary)
        val old=if(cover)primary else if(source.kind=="audio-cover")signalIdentity(item) else return false
        val target=if(cover)source.key else source.audioSignalKey?:return false
        if(!com.openlocal.office.core.FgDerivedPreviewCache.hasVerifiedDurable(c,old))return false
        val bitmap=com.openlocal.office.core.FgDerivedPreviewCache.loadCached(c,old)?:return false
        if(!source.valid(bitmap)||!current())return false
        // The alias machinery moves only the verified derived WebP. It
        // does not fetch, re-encode, or retain any source original.
        val alias=com.openlocal.office.core.FgDerivedPreviewCache.withLegacyAlias(target,old)
        val adopted=com.openlocal.office.core.FgDerivedPreviewCache.loadCached(c,alias)
        if(adopted==null||!source.valid(adopted)||!com.openlocal.office.core.FgDerivedPreviewCache.hasVerifiedDurable(c,target)||!current())
            throw java.io.IOException("Existing original-quality preview could not be rebound")
        return true
    }

    private fun loadSharedCloud(c:android.content.Context,item:NexusRegistry.Item,regenerate:Boolean,cachedOnly:Boolean):Bitmap?{
        var source=sharedCloud(c,item)
        if(!regenerate){
            source.durable(c)?.let{return it}
            if(!source.linkedModel&&!source.textPage){
                // Exact old registration bytes, not a different SHA donor.
                // Where producer semantics agree, move the durable pixels
                // into the same provider key used by every Gallery screen.
                if(!cachedOnly&&source.canAdoptRegistered&&adoptRegisteredCloudPreview(c,source))
                    source.durable(c)?.let{return it}
                if(com.openlocal.office.core.FgDerivedPreviewCache.hasVerifiedDurable(c,identity(item)))
                    com.openlocal.office.core.FgDerivedPreviewCache.loadCached(c,identity(item))?.takeIf(source::valid)?.let{return it}
                cachedSignal(c,item)?.let{return it}
            }
            if(cachedOnly){
                if(source.modified>0)return NexusMediaPreviews.cachedCloudDisk(c,source.uri(),source.book)
                return null
            }
        }
        val client=com.openlocal.office.core.FgTeraboxClient.forScope(c,source.scope)
        if(source.modified<=0){
            // An exact independently verified registration may precede its
            // provider catalogue row. Ordinary independent media can obtain
            // the missing clock from exact metadata (never a directory scan)
            // and still write the same stable key; linked/text projections
            // retain their current-catalogue dependency and stay pending.
            require(!source.linkedModel&&!source.textPage){"Waiting for the exact indexed cloud original"}
            val details=client.selectedFileMetadata(source.path)
            val revision=com.openlocal.office.core.FgCloudRevision.Selection(
                source.path,source.objectId.toLong(),source.size,
                com.openlocal.office.core.FgCloudRevision.fromProviderSeconds(
                    com.openlocal.office.core.FgCloudRevision.number(details,"server_mtime",0)),source.checksum)
            revision.requireDetails(details);client.requireScope(source.scope)
            source=source.copy(modified=revision.modified)
        }
        val produced=source.produce(c,client,regenerate)?:return null
        if(!source.hasDurable(c))throw java.io.IOException("Persistent shared cloud preview unavailable")
        val fresh=sharedCloud(c,item)
        require(fresh.scope==source.scope&&fresh.objectId==source.objectId&&fresh.path==source.path&&
            fresh.size==source.size&&fresh.checksum==source.checksum&&
            (fresh.modified==0L||fresh.modified==source.modified)){"Shared preview selection changed"}
        client.requireScope(source.scope)
        return produced
    }

    private fun illustratedZip(c:android.content.Context,item:NexusRegistry.Item):Boolean{
        if(item.mime.contains("comic")||item.mime=="application/x-cbz"||item.displayName.endsWith(".cbz",true))return true
        if(!item.displayName.endsWith(".zip",true))return false
        if(item.sourceKind=="nexus-comic-release")return true
        if(item.sourceKind!="cloud-verified")return false
        val exact=NexusRegistry(c).exactVerifiedCloudLocation(item)?:return false
        return exact.account==item.accountKey&&exact.sha256==item.sha256&&exact.length==item.length&&
            NexusFolderPolicy.visible("Books",exact.path,item.mime,false)
    }
    /** Return null for absent artwork. A failed authorization or decode is not an empty cover. */
    internal fun loadChecked(context:android.content.Context,item:NexusRegistry.Item,regenerate:Boolean=false,retainedPin:Boolean=false,cachedOnly:Boolean=false):Bitmap?{
        if(!item.mime.startsWith("image/")&&!item.mime.startsWith("video/")&&!item.mime.startsWith("audio/")&&
            !NexusUgoiraDrawable.supports(item.displayName,item.mime)&&!item.mime.contains("pdf")&&!illustratedZip(context,item)&&!item.mime.contains("epub")&&!NexusRarBook.supported(item.mime)&&!com.openlocal.office.core.FgEmbeddedPackagePreview.supported(item.displayName)&&!NexusMeshPreview.supports(item.displayName)&&!NexusFilamentPreview.supports(item.displayName)&&!NexusTextPagePreview.supports(item.displayName,item.mime))return null
        return try{
            val selected=NexusRegistry(context).findLocation(item.locationId,item.sha256)
                ?:throw java.io.IOException("Selected catalogue location no longer exists")
            check(selected.accountKey==item.accountKey&&selected.sourceKind==item.sourceKind)
            if(item.sourceKind=="cloud-verified"&&!retainedPin)return loadSharedCloud(context,item,regenerate,cachedOnly)
            if(cachedOnly){
                if(item.sourceKind=="cloud-verified"&&!com.openlocal.office.core.FgTeraboxClient.retainedScopeActive(context,item.accountKey))return null
                val pinKey=if(retainedPin)com.openlocal.office.core.FgDerivedPreviewCache.identity(
                    "registry-retained-pin-v1",item.accountKey,item.locationId.toString(),item.sha256,item.mime)else null
                fun retained(key:String)=if(item.mime.startsWith("video/"))
                    com.openlocal.office.core.FgDerivedPreviewCache.loadValidated(context,key,null,false){
                        com.openlocal.office.core.FgRounderVideoPreviews.usableFrame(it)}
                    else com.openlocal.office.core.FgDerivedPreviewCache.loadCached(context,key)
                return pinKey?.let(::retained)?:retained(identity(item))?:cachedSignal(context,item,retainedPin)
            }
            // Authorization must precede even a decoded memory hit.
            val uri=NexusLibraryProvider.uriForCollection(context,item.sha256,item.locationId,retainedPin)
            if(retainedPin)NexusLibraryProvider.selectedOriginal(context,uri)
            val remote=if(!retainedPin&&item.sourceKind=="cloud-verified")NexusRegistry(context).exactVerifiedCloudLocation(item)
                ?:throw java.io.IOException("Selected verified cloud location unavailable") else null
            val client=remote?.let{com.openlocal.office.core.FgTeraboxClient.forScope(context,it.account)}
            remote?.let{client!!.requireScope(it.account)}
            var duration=-1L
            val generator=com.openlocal.office.core.FgDerivedPreviewCache.Generator{
            val image=if(NexusUgoiraDrawable.supports(item.displayName,item.mime)){
                NexusUgoiraDrawable.preview(context,uri)
            }else if(NexusFilamentPreview.supports(item.displayName)){
                NexusFilamentPreview.extract(context,uri,item.displayName)
            }else if(NexusMeshPreview.supports(item.displayName)){
                NexusMeshPreview.extract(context,uri,item.displayName,item.mime,item.sha256,item.length)
            }else if(com.openlocal.office.core.FgEmbeddedPackagePreview.supported(item.displayName)){
                com.openlocal.office.core.FgEmbeddedPackagePreview.extract(context,uri,item.displayName,item.length)?:
                    NexusTextPagePreview.extract(context,uri,item.displayName,item.mime,item.length,item,remote)
            }else if(NexusTextPagePreview.supports(item.displayName,item.mime)){
                NexusTextPagePreview.extract(context,uri,item.displayName,item.mime,item.length,item,remote)
            }else if(item.mime.startsWith("image/")){
                com.openlocal.office.core.FgRounderOriginalPreviews.decodeSelectedPreview(context,uri,item.displayName,item.length)
            }else if(item.mime.startsWith("video/")){
                MediaMetadataRetriever().use{retriever->
                    retriever.setDataSource(context,uri)
                    com.openlocal.office.core.FgRounderVideoPreviews.frame(retriever){duration=it}
                }
            }else if(item.mime.startsWith("audio/")){
                MediaMetadataRetriever().use{retriever->
                    retriever.setDataSource(context,uri)
                    retriever.embeddedPicture?.takeIf{it.size<=16*1024*1024}?.let{data->
                        sampledImage(context){data.inputStream()}
                    }
                }
            }else if(item.mime.contains("epub")){
                com.openlocal.office.core.ReaderCovers.generateBitmap(context,uri,item.displayName,item.length)
            }else if(item.mime.contains("pdf")){
                val fd=context.contentResolver.openFileDescriptor(uri,"r")?:throw java.io.IOException("No PDF source")
                val pdf=try{android.graphics.pdf.PdfRenderer(fd)}catch(error:Exception){fd.close();throw error}
                pdf.use{renderer->
                    if(renderer.pageCount==0)null else renderer.openPage(0).use{page->
                        val scale=minOf(1080f/page.width,1440f/page.height)
                        Bitmap.createBitmap(max(1,(page.width*scale).toInt()),
                            max(1,(page.height*scale).toInt()),Bitmap.Config.ARGB_8888).also{bitmap->
                            bitmap.eraseColor(android.graphics.Color.WHITE)
                            page.render(bitmap,null,null,android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                }
            }else if(NexusRarBook.supported(item.mime)){
                (if(retainedPin)NexusRarBook.scopedDocument(context,uri)
                    else NexusCloudRetention.openRar(context,item,true)).use(NexusBookCovers::raster)
            }else if(illustratedZip(context,item)){
                val archiveName=if(item.displayName.endsWith(".cbz",true)||item.displayName.endsWith(".zip",true))item.displayName
                    else item.displayName+".cbz"
                com.openlocal.office.core.ReaderCovers.generateBitmap(context,uri,archiveName,item.length)
            }else null
            remote?.let{client!!.requireScope(it.account)}
            com.openlocal.office.core.FgDerivedPreviewCache.Produced(image?:throw AbsentArtwork(),true)
            }
            val key=if(retainedPin)com.openlocal.office.core.FgDerivedPreviewCache.identity(
                "registry-retained-pin-v1",item.accountKey,item.locationId.toString(),item.sha256,item.mime)
                else identity(item)
            val preview=try{
                if(regenerate)com.openlocal.office.core.FgDerivedPreviewCache.regenerate(context,key,generator)
                else if(item.mime.startsWith("video/"))
                    com.openlocal.office.core.FgDerivedPreviewCache.loadValidated(context,key,generator,false){
                        com.openlocal.office.core.FgRounderVideoPreviews.usableFrame(it)}
                else {
                    com.openlocal.office.core.FgDerivedPreviewCache.loadCached(context,key)
                        ?: (if(item.mime.startsWith("audio/"))cachedSignal(context,item,retainedPin)else null)
                        ?:com.openlocal.office.core.FgDerivedPreviewCache.load(context,key,generator)
                }
            }catch(absent:AbsentArtwork){
                if(!item.mime.startsWith("audio/"))throw absent
                val signalKey=signalIdentity(item,retainedPin)
                val signalGenerator=com.openlocal.office.core.FgDerivedPreviewCache.Generator{
                    val image=com.openlocal.office.core.FgAudioSignalPreview.local(context,uri,item.length)?:throw absent
                    com.openlocal.office.core.FgDerivedPreviewCache.Produced(image,true)
                }
                if(regenerate)com.openlocal.office.core.FgDerivedPreviewCache.regenerate(context,signalKey,signalGenerator)
                else com.openlocal.office.core.FgDerivedPreviewCache.load(context,signalKey,signalGenerator)
            }
            if(retainedPin)NexusLibraryProvider.selectedOriginal(context,uri)
            val after=NexusRegistry(context).findLocation(item.locationId,item.sha256)
                ?:throw java.io.IOException("Selected catalogue location no longer exists")
            check(after.accountKey==item.accountKey&&after.sourceKind==item.sourceKind)
            remote?.let{client!!.requireScope(it.account)}
            if(duration>0L)com.openlocal.office.core.FgVideoTiming.remember(durationKey(item),duration)
            preview
        }catch(_:AbsentArtwork){null}
    }
}
