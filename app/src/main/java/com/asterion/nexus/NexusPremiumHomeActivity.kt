package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.LruCache
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items as staggeredItems
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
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
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.view.WindowCompat
import com.asterion.videoflow.NexusDirectAcquisition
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
    private val worker=Executors.newSingleThreadExecutor()
    private val queryHandler=Handler(Looper.getMainLooper())
    private var queryTask:Runnable?=null
    private val records=mutableStateListOf<NexusRegistry.Item>()
    private val generation=AtomicInteger()
    private var query by mutableStateOf("")
    private var error by mutableStateOf("")
    private var loading by mutableStateOf(false)
    private var hasMore by mutableStateOf(false)
    private var directDialog by mutableStateOf(false)
    private var category by mutableStateOf("All")
    private var activeSection by mutableStateOf("Home")
    private var previewEnabled by mutableStateOf(false)
    private val batch=80
    private val navigation by lazy { getSharedPreferences("nexus_library_navigation",MODE_PRIVATE) }

    private val openDocument=registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ){uri:Uri?->
        if(uri!=null)importDocument(uri)
    }

    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        activeSection=savedInstanceState?.getString("nexus_section") ?:
            navigation.getString("section","Home").orEmpty().ifBlank{"Home"}
        category=savedInstanceState?.getString("nexus_category") ?:
            navigation.getString("category","All").orEmpty().ifBlank{"All"}
        query=savedInstanceState?.getString("nexus_query") ?: navigation.getString("query","").orEmpty()
        if(intent?.action==com.ailm.android.MainActivity.ACTION_OPEN_AUTOMATION)activeSection="Activity"
        window.statusBarColor=0xff0e1013.toInt()
        window.navigationBarColor=0xff0e1013.toInt()
        WindowCompat.setDecorFitsSystemWindows(window,false)
        if(android.os.Build.VERSION.SDK_INT>=31){
            splashScreen.setOnExitAnimationListener{view->
                if(!android.animation.ValueAnimator.areAnimatorsEnabled())view.remove()
                else{
                    view.iconView?.animate()?.alpha(0f)?.setDuration(320L)?.start()
                    view.animate().alpha(0f).setDuration(320L).withEndAction{view.remove()}.start()
                }
            }
        }
        setContent{
            NexusSkin {
                NexusHome(
                    records=records,
                    section=activeSection,
                    query=query,
                    onQuery={ value-> onQueryChanged(value) },
                    category=category,
                    onCategory={ selected -> category=selected;loadPage(reset=true) },
                    loading=loading,
                    hasMore=hasMore,
                    status=error,
                    onMore={loadPage(reset=false)},
                    onImport={openDocument.launch(arrayOf("*/*"))},
                    onAcquire={directDialog=true},
                    onOpen={item->
                        runCatching{
                            val uri=NexusLibraryProvider.uriFor(this,item.sha256)
                            NexusFileOpen.open(this,uri,item.mime,item.displayName)
                        }.onFailure{error="Cannot open file: "+it.javaClass.simpleName}
                    },
                    onRoute={activeSection=it},
                    previewEnabled=previewEnabled,
                    onOpenAt={item,position->
                        runCatching{NexusFileOpen.openAt(this,NexusLibraryProvider.uriFor(this,item.sha256),
                            item.mime,item.displayName,position)}.onFailure{error="Cannot open video: "+it.javaClass.simpleName}
                    },
                    onLibraryRefresh={loadPage(reset=true)},
                    onWorkspaceOpen={uri,mime,title,chapter->
                        runCatching{
                            if(chapter>=0){
                                startActivity(Intent(this,NexusReaderActivity::class.java)
                                    .setDataAndType(uri,mime)
                                    .putExtra("title",title).putExtra("chapter",chapter))
                            }else NexusFileOpen.open(this,uri,mime,title)
                        }.onFailure{error="Cannot open selection: "+it.javaClass.simpleName}
                    }
                )
                if(directDialog)NexusAcquireDialog(
                    onCancel={directDialog=false},
                    onConfirm={url->
                        directDialog=false
                        acquireUrl(url)
                    }
                )
            }
        }
        loadPage(reset=true)
        // Reuse Core's once-per-process bootstrap and deferred native model installation.
        // Do not block the first Library frame or automatically start media automation.
        com.ailm.android.startup.AppBootstrap.initializeApplication(applicationContext)
        lifecycleScope.launch {
            kotlinx.coroutines.delay(1100)
            com.azrael.pixivdumpsync.AcquisitionBootstrap.start(applicationContext)
            com.ailm.android.startup.AppBootstrap.awaitInitialization()
            if(com.ailm.android.startup.AppBootstrap.isRuntimeInitialized()){
                kotlinx.coroutines.delay(8000)
                com.ailm.android.runtime.StandaloneRuntime.beginDeferredBundledModelSetup()
                withContext(Dispatchers.IO){NexusBookIndex(applicationContext).retryBlocked()}
            }
        }
    }

    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent)
        setIntent(intent)
        if(intent.action==com.ailm.android.MainActivity.ACTION_OPEN_AUTOMATION)activeSection="Activity"
    }

    override fun onResume(){
        super.onResume()
        previewEnabled=true
        com.azrael.pixivdumpsync.AuthenticatedItemDownloader.resumeIfConnected(this)
        if(records.isNotEmpty())loadPage(reset=true)
    }

    override fun onStop(){
        navigation.edit().putString("section",activeSection).putString("category",category)
            .putString("query",query).apply()
        super.onStop()
    }

    override fun onPause(){previewEnabled=false;super.onPause()}

    override fun onSaveInstanceState(outState:Bundle){
        outState.putString("nexus_section",activeSection)
        outState.putString("nexus_category",category)
        outState.putString("nexus_query",query)
        super.onSaveInstanceState(outState)
    }

    /** Debounce library index queries: one SQLite lookup after typing, not every keypress. */
    private fun onQueryChanged(value:String){
        query=value
        queryTask?.let(queryHandler::removeCallbacks)
        generation.incrementAndGet() // stale async search cannot overwrite newer text
        loading=true
        val task=Runnable{loadPage(reset=true)}
        queryTask=task
        queryHandler.postDelayed(task,220L)
    }

    private fun loadPage(reset:Boolean){
        val version=generation.incrementAndGet()
        val needle=query
        val chosenCategory=category
        val offset=if(reset)0 else records.size
        loading=true
        worker.execute{
            try{
                val found=NexusRegistry(applicationContext).searchDevicePage(needle,offset,batch,chosenCategory)
                runOnUiThread{
                    if(version!=generation.get()||isFinishing||isDestroyed)return@runOnUiThread
                    if(reset)records.clear()
                    records.addAll(found)
                    hasMore=found.size==batch
                    loading=false
                    error=records.size.toString()+" indexed originals loaded"
                }
            }catch(t:Exception){
                runOnUiThread{
                    if(version==generation.get()){
                        loading=false
                        error="Library index unavailable: "+t.javaClass.simpleName
                    }
                }
            }
        }
    }

    private fun importDocument(uri:Uri){
        error="Importing selected file"
        worker.execute{
            try{
                var name=uri.lastPathSegment?:"Selected original"
                var length=-1L
                val columns=arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
                contentResolver.query(uri,columns,null,null,null)?.use{cursor->
                    if(cursor.moveToFirst()){
                        val n=cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val s=cursor.getColumnIndex(OpenableColumns.SIZE)
                        if(n>=0&&!cursor.isNull(n))name=cursor.getString(n)
                        if(s>=0&&!cursor.isNull(s))length=cursor.getLong(s)
                    }
                }
                val result=contentResolver.openInputStream(uri)?.use{stream->
                    NexusRegistry(applicationContext).ingest(stream,name,
                        contentResolver.getType(uri),"document","device",
                        uri.toString(),length,null)
                }?:throw java.io.IOException("Selected file cannot be opened")
                runOnUiThread{
                    error="Indexed "+result.displayName
                    loadPage(reset=true)
                }
            }catch(e:Exception){
                runOnUiThread{error="Import failed: "+e.javaClass.simpleName+
                    ": "+e.message.orEmpty().take(120)}
            }
        }
    }

    private fun acquireUrl(url:String){
        error="Acquiring exact selected original"
        worker.execute{
            try{
                val result=NexusDirectAcquisition.acquire(applicationContext,url)
                runOnUiThread{
                    error=NexusCloudPublication.status(applicationContext,result)
                    loadPage(reset=true)
                }
            }catch(e:Exception){
                runOnUiThread{error="Acquisition failed: "+e.javaClass.simpleName+
                    ": "+e.message.orEmpty().take(120)}
            }
        }
    }
    override fun onDestroy(){
        queryTask?.let(queryHandler::removeCallbacks)
        worker.shutdownNow();super.onDestroy()
    }
}

private val CanvasColor=NexusVisual.canvas
private val PaneColor=NexusVisual.panel
private val BorderColor=NexusVisual.border
private val SilverColor=NexusVisual.silver
private val IvoryColor=NexusVisual.text
private val MutedColor=NexusVisual.muted

@Composable
internal fun NexusSkin(content:@Composable ()->Unit){
    val palette=darkColorScheme(
        primary=SilverColor,onPrimary=CanvasColor,
        primaryContainer=PaneColor,onPrimaryContainer=IvoryColor,
        secondary=SilverColor,onSecondary=CanvasColor,secondaryContainer=PaneColor,onSecondaryContainer=IvoryColor,
        tertiary=SilverColor,onTertiary=CanvasColor,tertiaryContainer=PaneColor,onTertiaryContainer=IvoryColor,
        surface=CanvasColor,onSurface=IvoryColor,surfaceVariant=PaneColor,onSurfaceVariant=MutedColor,
        surfaceContainer=PaneColor,surfaceContainerHigh=PaneColor,surfaceContainerHighest=PaneColor,
        outline=BorderColor,background=CanvasColor,onBackground=IvoryColor
    )
    MaterialTheme(colorScheme=palette,typography=Typography(
        headlineLarge=TextStyle(fontSize=32.sp,lineHeight=38.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-1.1).sp),
        titleLarge=TextStyle(fontSize=23.sp,lineHeight=29.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-0.5).sp),
        titleMedium=TextStyle(fontSize=16.sp,lineHeight=22.sp,fontWeight=FontWeight.Medium),
        titleSmall=TextStyle(fontSize=14.sp,lineHeight=20.sp,fontWeight=FontWeight.Medium),
        bodyLarge=TextStyle(fontSize=16.sp,lineHeight=24.sp),bodyMedium=TextStyle(fontSize=14.sp,lineHeight=21.sp),
        bodySmall=TextStyle(fontSize=12.sp,lineHeight=18.sp),labelLarge=TextStyle(fontSize=13.sp,lineHeight=19.sp,fontWeight=FontWeight.Medium),
        labelSmall=TextStyle(fontSize=11.sp,lineHeight=16.sp,fontWeight=FontWeight.Medium)
    )){
        Surface(Modifier.fillMaxSize(),color=CanvasColor,contentColor=IvoryColor){content()}
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NexusHome(
    records:List<NexusRegistry.Item>,section:String,query:String,onQuery:(String)->Unit,
    category:String,onCategory:(String)->Unit,loading:Boolean,hasMore:Boolean,status:String,
    onMore:()->Unit,onImport:()->Unit,onAcquire:()->Unit,
    onOpen:(NexusRegistry.Item)->Unit,onRoute:(String)->Unit,
    previewEnabled:Boolean,onOpenAt:(NexusRegistry.Item,Long)->Unit,
    onLibraryRefresh:()->Unit,
    onWorkspaceOpen:(Uri,String,String,Int)->Unit
){
    val activity=LocalContext.current as Activity
    val destinations=listOf("Library","Organising","Downloading")
    val contexts=mapOf(
        "Library" to listOf("Home","Folders"),
        "Organising" to listOf("Activity","Review"),
        "Downloading" to listOf("Suggestions","Search")
    )
    val navigationPrefs=remember(activity){activity.getSharedPreferences("nexus_library_navigation",Context.MODE_PRIVATE)}
    var libraryContext by rememberSaveable { mutableStateOf(
        if(section=="Library"||section=="CoreGallery") "Folders" else if(section=="Home") "Home"
        else navigationPrefs.getString("library_context","Home").orEmpty().takeIf{it in contexts.getValue("Library")} ?: "Home") }
    var organisingContext by rememberSaveable { mutableStateOf(
        if(section in contexts.getValue("Organising")) section else
            navigationPrefs.getString("organising_context","Activity").orEmpty().takeIf{it in contexts.getValue("Organising")} ?: "Activity") }
    var downloadingContext by rememberSaveable { mutableStateOf(
        if(section in contexts.getValue("Downloading")) section else
            navigationPrefs.getString("downloading_context","Suggestions").orEmpty().takeIf{it in contexts.getValue("Downloading")} ?: "Suggestions") }
    LaunchedEffect(section){
        when(section){
            "Home" -> libraryContext="Home"
            "Library","CoreGallery" -> libraryContext="Folders"
            "Activity","Review" -> organisingContext=section
            "Suggestions","Search" -> downloadingContext=section
        }
    }
    LaunchedEffect(libraryContext,organisingContext,downloadingContext){
        navigationPrefs.edit().putString("library_context",libraryContext)
            .putString("organising_context",organisingContext)
            .putString("downloading_context",downloadingContext).apply()
    }
    val workspaceStates=rememberSaveableStateHolder()
    var showMore by remember { mutableStateOf(false) }
    var showMigration by remember { mutableStateOf(false) }
    var knowledgeImport by remember { mutableStateOf<String?>(null) }
    var importingKnowledge by remember { mutableStateOf(false) }
    val knowledgeScope=rememberCoroutineScope()
    val characterWorkbook=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null&&!importingKnowledge){
            importingKnowledge=true
            knowledgeScope.launch{
                try{
                    knowledgeImport=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
                        val resolver=activity.contentResolver
                        val name=resolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{
                            if(it.moveToFirst())it.getString(0) else null
                        }?:"Character Knowledge"
                        val rows=resolver.openInputStream(uri)?.use { NexusSpreadsheet.characterRows(it) }
                            ?:error("The selected workbook could not be opened")
                        val results=com.ailm.android.runtime.StandaloneRuntime.importCharacterWorkbook(name,rows)
                        val failure=results.firstOrNull{it["ok"]!=true}
                        if(failure!=null)failure["message"]?.toString()?.take(320)?:"Character import unavailable"
                        else {
                            val receipt=results.first()
                            "Added ${receipt["characters_imported"]} characters. Preserved ${receipt["characters_preserved"]} existing records."+
                                (receipt["character_conflicts_review"] as? Number)?.toInt()?.takeIf{it>0}
                                    ?.let{" Kept existing fields in $it conflicting records."}.orEmpty()
                        }
                    }
                }catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
                catch(failure:Exception){knowledgeImport=failure.message?.take(320)?:"Character import unavailable"}
                finally{importingKnowledge=false}
            }
        }
    }
    knowledgeImport?.let{ result ->
        AlertDialog(onDismissRequest={knowledgeImport=null},title={Text("Character Knowledge")},text={Text(result)},
            confirmButton={TextButton(onClick={knowledgeImport=null}){Text("Close")}})
    }
    if(showMigration)NexusMigrationDialog{showMigration=false}
    var cloudMedia by rememberSaveable { mutableStateOf(navigationPrefs.getBoolean("cloud_media",true)) }
    var showLocation by remember { mutableStateOf(false) }
    var showSearch by rememberSaveable { mutableStateOf(query.isNotBlank()) }
    var localFilter by remember{mutableStateOf(false)}
    var localMediaDeck by rememberSaveable{mutableStateOf(true)}
    val focus=LocalFocusManager.current
    val searchFocus=remember{FocusRequester()}
    var cloudAccountScope by rememberSaveable { mutableStateOf(navigationPrefs.getString("cloud_account_scope","").orEmpty()) }
    LaunchedEffect(cloudMedia,cloudAccountScope){
        navigationPrefs.edit().putBoolean("cloud_media",cloudMedia)
            .putString("cloud_account_scope",cloudAccountScope).apply()
    }
    val sourceAccounts=remember(section){com.openlocal.office.core.FgTeraboxClient.accounts(activity)}
    val effectiveCloudScope=cloudAccountScope.takeIf{candidate->sourceAccounts.any{it.scope==candidate}}.orEmpty()
    val coreContext=section.startsWith("Core:")
    val cloudContext=section=="Cloud"||section=="CloudConnect"
    val acquisitionModule = AcquisitionModule.forRoute(section)
    val coreInLibrary=section in setOf("Core:LibraryBrowser","Core:FolderBrowser","Core:Search","Core:AdvancedSearch","Core:SemanticSearch","Core:CharacterPage","Core:SeriesPage","Core:ImageViewer","Core:Collections")
    val cloudContent=cloudMedia&&(section=="CoreGallery"||section=="Library")
    val librarySearch=cloudContent||section=="Library"
    val episodeContext=section=="EpisodeAssembly"
    val destination=when{
        acquisitionModule != null -> "Downloading"
        coreContext->if(coreInLibrary)"Library" else "Organising"
        else->when(section){
        "Organize","Intelligence","Activity","Taxonomy","Review","Asterion Bridges"->"Organising"
        "Modules","Search","Suggestions","Transfers","Creators"->"Downloading"
        else->"Library"
        }
    }
    val context=when(destination){
        "Organising"->organisingContext
        "Downloading"->downloadingContext
        else->libraryContext
    }
    var specialistOrigin by rememberSaveable{mutableStateOf("")}
    fun openSpecialist(route:String){
        if(route!=section){
            if(!coreContext&&acquisitionModule==null)specialistOrigin=section
            onRoute(route)
        }
    }
    fun select(target:String,choice:String){
        specialistOrigin=""
        if(choice!=context){focus.clearFocus();showSearch=false;if(query.isNotEmpty())onQuery("")}
        when(target){
            "Library"->{
                libraryContext=choice
                onRoute(if(choice=="Home")"Home" else "Library")
            }
            "Organising"->{
                if(choice in contexts.getValue("Organising"))organisingContext=choice
                onRoute(choice)
            }
            "Downloading"->{downloadingContext=choice;onRoute(choice)}
        }
    }
    androidx.activity.compose.BackHandler(enabled=cloudContext||coreContext||showSearch||acquisitionModule!=null||
        episodeContext||section in setOf("Collections","Preference suggestions","Modules","Transfers","Creators","Taxonomy","Asterion Bridges")){
        if(specialistOrigin.isNotBlank()&&(acquisitionModule!=null||coreContext||episodeContext||cloudContext)){
            val previous=specialistOrigin;specialistOrigin="";onRoute(previous)
        }
        else if(acquisitionModule!=null||section in setOf("Modules","Transfers","Creators"))select("Downloading",downloadingContext)
        else if(episodeContext)select("Library","Folders")
        else if(section in setOf("Taxonomy","Asterion Bridges"))select("Organising",organisingContext)
        else if(section in setOf("Collections","Preference suggestions"))select("Library",libraryContext)
        else if(coreContext)select(destination,context)
        else if(cloudContext)select("Library",libraryContext)
        else{focus.clearFocus();showSearch=false;onQuery("")}
    }
    var hideNavigation by remember{mutableStateOf(false)}
    val lastScroll=remember{java.util.concurrent.atomic.AtomicLong()}
    val navigationScroll=remember{
        object:NestedScrollConnection{
            override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset{
                if(kotlin.math.abs(consumed.y)>1f){
                    lastScroll.set(android.os.SystemClock.elapsedRealtime())
                    hideNavigation=true
                }
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(hideNavigation){
        if(hideNavigation){
            do { kotlinx.coroutines.delay(240L) }
            while(android.os.SystemClock.elapsedRealtime()-lastScroll.get()<470L)
            hideNavigation=false
        }
    }
    LaunchedEffect(destination){hideNavigation=false}
    Column(Modifier.fillMaxSize().background(CanvasColor).systemBarsPadding().imePadding().nestedScroll(navigationScroll)){
            Column(Modifier.padding(horizontal=14.dp).padding(top=5.dp)){
                Row(Modifier.fillMaxWidth().heightIn(min=56.dp),verticalAlignment=Alignment.CenterVertically){
                    val swipeChoices=contexts.getValue(destination)
                    if(acquisitionModule!=null)IconButton(onClick={
                        if(specialistOrigin.isNotBlank()){val previous=specialistOrigin;specialistOrigin="";onRoute(previous)}
                        else select("Downloading",downloadingContext)
                    }){
                        NexusActionMark("Back",SilverColor,22,"Back to Downloading")
                    }
                    Text(acquisitionModule?.title ?: when{episodeContext->"Episode assembly";section=="Creators"->"Creators";else->destination},color=IvoryColor,fontSize=23.sp,
                        fontWeight=FontWeight.SemiBold,letterSpacing=(-0.7).sp,
                        maxLines=1,overflow=TextOverflow.Ellipsis,
                        modifier=Modifier.weight(1f).pointerInput(destination,context){
                            var dx=0f
                            detectHorizontalDragGestures(onDragStart={dx=0f},onDragEnd={
                                val next=swipeChoices.indexOf(context)+if(dx<0)1 else -1
                                if(acquisitionModule==null&&kotlin.math.abs(dx)>64.dp.toPx()&&next in swipeChoices.indices)select(destination,swipeChoices[next])
                            }){change,amount->change.consume();dx+=amount}
                        })
                    if(librarySearch&&!cloudContext){
                        Box{
                            TextButton(onClick={showLocation=true},modifier=Modifier.widthIn(max=124.dp),contentPadding=PaddingValues(horizontal=8.dp)){
                                Text(if(cloudMedia)sourceAccounts.firstOrNull{it.scope==effectiveCloudScope}?.label?:"TeraBox" else "On device",fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                                Spacer(Modifier.width(5.dp));NexusActionMark("Chevron",MutedColor,12)
                            }
                            DropdownMenu(expanded=showLocation,onDismissRequest={showLocation=false}){
                                DropdownMenuItem(text={Text("All TeraBox accounts")},onClick={showLocation=false;cloudMedia=true;cloudAccountScope=""})
                                sourceAccounts.forEach{account->DropdownMenuItem(text={Text(account.label)},onClick={showLocation=false;cloudMedia=true;cloudAccountScope=account.scope})}
                                DropdownMenuItem(text={Text("On device")},onClick={showLocation=false;cloudMedia=false})
                                DropdownMenuItem(text={Text("Manage accounts")},onClick={showLocation=false;onRoute("CloudConnect")})
                            }
                        }
                    }
                    if(cloudContext||coreContext||episodeContext)IconButton(onClick={
                        if(specialistOrigin.isNotBlank()){val previous=specialistOrigin;specialistOrigin="";onRoute(previous)}
                        else select(destination,context)
                    }){
                        NexusActionMark("Back",SilverColor,22,"Back to Library")
                    }
                    if(librarySearch)IconButton(onClick={
                        showSearch=!showSearch
                        if(!showSearch){focus.clearFocus();onQuery("")}
                    }){NexusActionMark(if(showSearch)"Close" else "Search",SilverColor,22,if(showSearch)"Close search" else "Search Library")}

                    if(destination=="Downloading"&&context=="Search")
                        IconButton(onClick=onAcquire){NexusActionMark("Add",SilverColor,22,"Acquire direct URL")}
                    Box{
                        IconButton(onClick={showMore=true}){NexusActionMark("More",SilverColor,22,"More actions")}
                        DropdownMenu(expanded=showMore,onDismissRequest={showMore=false}){
                            if(destination=="Organising")DropdownMenuItem(text={Text("Automatic cloud organization")},onClick={showMore=false;NexusOrganizationActions.show(activity)})
                            if(destination=="Organising")DropdownMenuItem(text={Text("Cloud move history")},onClick={showMore=false;NexusCloudActions.history(activity)})
                            if(destination=="Library")DropdownMenuItem(text={Text("Import file")},onClick={showMore=false;onImport()})
                            if(destination=="Library"){
                                DropdownMenuItem(text={Text("Collections")},onClick={showMore=false;onRoute("Collections")})
                                DropdownMenuItem(text={Text("Artwork preference suggestions")},onClick={showMore=false;onRoute("Preference suggestions")})
                                DropdownMenuItem(text={Text("Assemble episodes")},onClick={showMore=false;onRoute("EpisodeAssembly")})
                            }
                            if(destination=="Downloading"){
                                DropdownMenuItem(text={Text("Provider settings")},onClick={showMore=false;onRoute("Modules")})
                                DropdownMenuItem(text={Text("Acquisition activity")},onClick={showMore=false;onRoute("Transfers")})
                            }
                            if(destination=="Organising")DropdownMenuItem(text={Text("Migrate donor data")},onClick={showMore=false;showMigration=true})
                            if(destination=="Library"){
                                listOf("Indexed artwork" to "LibraryBrowser","Manage artwork folders" to "FolderBrowser",
                                    "Advanced artwork search" to "AdvancedSearch","Visual similarity search" to "SemanticSearch",
                                    "Characters" to "CharacterPage","Series" to "SeriesPage").forEach{(label,route)->
                                    DropdownMenuItem(text={Text(label)},onClick={showMore=false;onRoute("Core:"+route)})
                                }
                            }
                            if(destination=="Organising"){
                                DropdownMenuItem(text={Text("Taxonomy")},onClick={showMore=false;onRoute("Taxonomy")})
                                DropdownMenuItem(text={Text(if(importingKnowledge)"Importing Character Knowledge…" else "Import Character Knowledge")},
                                    enabled=!importingKnowledge,onClick={
                                        showMore=false
                                        characterWorkbook.launch(arrayOf(NexusSpreadsheet.XLSX,"application/zip","application/x-zip-compressed"))
                                    })
                                DropdownMenuItem(text={Text("Asterion integrations")},onClick={showMore=false;onRoute("Asterion Bridges")})
                                listOf("Recognition results" to "RecognitionResults","Fusion knowledge" to "FusionDatabase",
                                    "Bulk operations" to "BulkOperations","Models and learning" to "PluginManager",
                                    "Statistics" to "Statistics","Processing history" to "Logs","Settings" to "Settings").forEach{(label,route)->
                                    DropdownMenuItem(text={Text(label)},onClick={showMore=false;onRoute("Core:"+route)})
                                }
                            }
                        }
                    }
                }
                val choices=contexts.getValue(destination)
                if(!cloudContext&&!coreContext&&!episodeContext&&acquisitionModule==null&&section!="Creators")NexusSectionRail(choices,context){select(destination,it)}
                if(librarySearch&&showSearch){
                    LaunchedEffect(Unit){searchFocus.requestFocus()}
                    OutlinedTextField(value=query,onValueChange=onQuery,singleLine=true,
                        placeholder={Text("Search Library",fontSize=14.sp)},
                        leadingIcon={NexusActionMark("Search",MutedColor,18)},
                        trailingIcon={if(query.isNotEmpty())IconButton(onClick={onQuery("")}){NexusActionMark("Close",MutedColor,18,"Clear search")}},
                        modifier=Modifier.fillMaxWidth().padding(vertical=5.dp).focusRequester(searchFocus),
                        shape=RoundedCornerShape(15.dp))
                }
                if(section=="Library"&&!cloudMedia){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Box(Modifier.weight(1f)){
                            TextButton(onClick={localFilter=true}){
                                Text(if(category=="All")"All files" else category,fontSize=13.sp)
                                Spacer(Modifier.width(6.dp));NexusActionMark("Chevron",MutedColor,12)
                            }
                            DropdownMenu(expanded=localFilter,onDismissRequest={localFilter=false}){
                                listOf("All","Images","Books","Videos","Audio","Assets","Other").forEach{kind->
                                    DropdownMenuItem(text={Text(if(kind=="All")"All files" else kind)},onClick={
                                        localFilter=false;onCategory(kind)
                                    })
                                }
                            }
                        }
                        if(category=="Books"||category=="Videos")TextButton(onClick={localMediaDeck=!localMediaDeck}){
                            Text(if(localMediaDeck)"Files" else if(category=="Books")"Covers" else "Playback feed")
                        }
                    }
                    if(status.contains("failed",true)||status.contains("unavailable",true))
                        Text("The selected media could not be loaded. Retry from the Library.",color=MutedColor,fontSize=12.sp)
                }
            }
            workspaceStates.SaveableStateProvider(section+":"+cloudMedia+":"+effectiveCloudScope){
            if(section=="Home"){
                NexusLibraryHome(Modifier.weight(1f).fillMaxWidth(),previewEnabled,
                    onRoute={route->
                        when(route){
                            "Folders"->select("Library","Folders")
                            "Suggestions"->select("Downloading","Suggestions")
                            "Review"->select("Organising","Review")
                            else->onRoute(route)
                        }
                    },onRead=onWorkspaceOpen)
            }else if(cloudContent){
                Box(Modifier.weight(1f).fillMaxWidth()){
                    NexusCloudMediaPane(category,query,previewEnabled,effectiveCloudScope,onWorkspaceOpen,
                        onCategory=onCategory,
                        onClearQuery={focus.clearFocus();showSearch=false;onQuery("")}){onRoute("CloudConnect")}
                }
            }else if(section=="Library"){
            NexusDeviceFolders(category,query,Modifier.weight(1f).fillMaxWidth(),onWorkspaceOpen){
            BoxWithConstraints(Modifier.fillMaxSize()){
                val defaultColumns=when{
                    maxWidth>=1180.dp->5
                    maxWidth>=920.dp->4
                    else->3
                }
                var columns by rememberSaveable{mutableIntStateOf(defaultColumns)}
                var selected by rememberSaveable{mutableStateOf(emptyList<Long>())}
                val galleryState=rememberLazyStaggeredGridState()
                val visibleRecords=records.filter{categoryMatch(it.mime,category)}
                LaunchedEffect(visibleRecords.map{it.locationId}){
                    selected=selected.filter{id->visibleRecords.any{it.locationId==id}}
                }
                val choose:(NexusRegistry.Item)->Unit={item->
                    selected=if(item.locationId in selected)selected-item.locationId else selected+item.locationId
                }
                val details:(NexusRegistry.Item)->Unit={item->
                    NexusFileDetails.show(activity,NexusLibraryProvider.uriFor(activity,item.sha256),item.mime,item.displayName)
                }
                val visible=records.filter{categoryMatch(it.mime,category)}
                val lastVisible by remember{derivedStateOf{galleryState.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}}
                LaunchedEffect(lastVisible,visible.size,hasMore,loading,category){
                    if(lastVisible>=0&&lastVisible>=visible.lastIndex-5&&hasMore&&!loading&&(!localMediaDeck||category !in setOf("Videos","Books")))onMore()
                }
                if(category=="Videos"&&localMediaDeck&&visible.isNotEmpty()){
                    NexusVideoFeed(visible,previewEnabled,onOpenAt,hasMore,loading,onMore)
                }else if(category=="Books"&&localMediaDeck&&visible.isNotEmpty()){
                    NexusBookCoverFlow(visible,onOpen,hasMore,loading,onMore)
                }else Column(Modifier.fillMaxSize()){
                    if(selected.isNotEmpty()){
                        val chosen=visible.filter{it.locationId in selected}
                        Row(Modifier.fillMaxWidth().padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically){
                            Text("${chosen.size} selected",Modifier.weight(1f),color=IvoryColor)
                            if(chosen.size==1)TextButton(onClick={details(chosen.single())}){Text("Actions")}
                            if(chosen.size>1&&chosen.all{it.mime.startsWith("video/")}){
                                TextButton(onClick={
                                    val ordered=selected.mapNotNull{id->chosen.firstOrNull{it.locationId==id}}
                                    NexusVideoEditActivity.open(activity,ordered.map{it.sha256},"Compilation",true,true)
                                }){Text("Assemble")}
                            }
                            TextButton(onClick={selected=emptyList()}){Text("Clear")}
                        }
                    }
                    LazyVerticalStaggeredGrid(state=galleryState,columns=StaggeredGridCells.Fixed(columns),
                        modifier=Modifier.weight(1f).fillMaxWidth().pointerInput(Unit){
                            awaitEachGesture{
                                var zoom=1f
                                do{
                                    val event=awaitPointerEvent()
                                    if(event.changes.count{it.pressed}>=2){
                                        zoom*=event.calculateZoom()
                                        if(zoom>=1.24f||zoom<=.81f){
                                            columns=(columns+if(zoom>=1.24f)-1 else 1).coerceIn(2,5)
                                            zoom=1f
                                        }
                                        event.changes.forEach{it.consume()}
                                    }
                                }while(event.changes.any{it.pressed})
                            }
                        },
                        contentPadding=PaddingValues(bottom=12.dp),
                        horizontalArrangement=Arrangement.spacedBy(2.dp),verticalItemSpacing=2.dp){
                        staggeredItems(visible,key={it.locationId}){item->
                            NexusContentCard(item,selected=item.locationId in selected,onLongClick={choose(item)}){
                                if(selected.isNotEmpty())choose(item) else onOpen(item)
                            }
                        }
                        if(visible.isEmpty())item(span=StaggeredGridItemSpan.FullLine){
                            Box(Modifier.fillMaxWidth().padding(vertical=65.dp),contentAlignment=Alignment.Center){
                                Text("No matching indexed files",fontSize=15.sp,color=MutedColor)
                            }
                        }
                        if(loading)item(span=StaggeredGridItemSpan.FullLine){
                            LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                        }
                        if(hasMore&&!loading)item(span=StaggeredGridItemSpan.FullLine){
                            TextButton(onClick=onMore,modifier=Modifier.fillMaxWidth()){Text("More files")}
                        }
                    }
                }
            }
            }
            } else {
                Box(Modifier.weight(1f).fillMaxWidth()){
                    NexusWorkspace(section=section,onOpen=onWorkspaceOpen,
                        onLibraryRefresh=onLibraryRefresh,onCoreRoute={target->
                            when(target){
                                "CoreGallery"->select("Library","Folders")
                                "Collections"->onRoute("Collections")
                                "Cloud"->onRoute("Cloud")
                                "ReturnLibrary"->select("Library",libraryContext)
                                "Activity","Taxonomy","Review"->select("Organising",target)
                                "Creators"->onRoute("Creators")
                                "Suggestions","Search"->select("Downloading",target)
                                "Intelligence"->onRoute("Intelligence")
                                else->if(target.startsWith("Core:")||AcquisitionModule.forRoute(target)!=null)openSpecialist(target)
                            }
                        })
                }
            }
            }
            AnimatedVisibility(visible=!hideNavigation,modifier=Modifier.align(Alignment.CenterHorizontally),
                enter=fadeIn(tween(160)),exit=fadeOut(tween(140))){
            Surface(modifier=Modifier.widthIn(max=414.dp).fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp),
                shape=RoundedCornerShape(28.dp),color=PaneColor,
                border=BorderStroke(0.7.dp,BorderColor),shadowElevation=12.dp){
                Row(Modifier.fillMaxWidth().heightIn(min=54.dp).selectableGroup().padding(horizontal=5.dp,vertical=3.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    destinations.forEach{name->
                        val selected=destination==name
                        val tint by animateColorAsState(if(selected)NexusVisual.raisedPanel else Color.Transparent,tween(180),label="Navigation selection")
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(23.dp)).background(tint)
                            .selectable(selected=selected,role=Role.Tab,onClick={
                                select(name,when(name){
                                    "Library"->libraryContext
                                    "Organising"->organisingContext
                                    else->downloadingContext
                                })
                            }).heightIn(min=48.dp).padding(vertical=4.dp),
                            horizontalAlignment=Alignment.CenterHorizontally,
                            verticalArrangement=Arrangement.Center){
                            NexusNavigationMark(name,if(selected)SilverColor else MutedColor)
                            Spacer(Modifier.height(4.dp))
                            Text(name,fontSize=11.sp,fontWeight=if(selected)FontWeight.SemiBold else FontWeight.Normal,
                                color=if(selected)IvoryColor else MutedColor,maxLines=1)
                            Spacer(Modifier.height(4.dp))
                            Box(Modifier.width(if(selected)24.dp else 12.dp).height(2.dp).clip(RoundedCornerShape(2.dp))
                                .background(if(selected)SilverColor else Color.Transparent))
                        }
                    }
                }
            }
            }
    }
}

@Composable
private fun NexusSectionRail(choices:List<String>,selected:String,onSelect:(String)->Unit){
    val state=rememberLazyListState()
    LaunchedEffect(selected,choices){val i=choices.indexOf(selected);if(i>=0)state.animateScrollToItem((i-1).coerceAtLeast(0))}
    Column(Modifier.fillMaxWidth()){
        LazyRow(state=state,modifier=Modifier.fillMaxWidth().selectableGroup(),
            contentPadding=PaddingValues(horizontal=0.dp),horizontalArrangement=Arrangement.spacedBy(4.dp)){
            itemsIndexed(choices,key={_,value->value}){_,choice->
                val active=choice==selected
                val tint by animateColorAsState(if(active)NexusVisual.raisedPanel else Color.Transparent,tween(180),label="Section selection")
                Column(Modifier.heightIn(min=44.dp).clip(RoundedCornerShape(12.dp)).background(tint)
                    .selectable(selected=active,role=Role.Tab,onClick={onSelect(choice)})
                    .padding(horizontal=13.dp),horizontalAlignment=Alignment.CenterHorizontally,
                    verticalArrangement=Arrangement.Center){
                    Spacer(Modifier.height(3.dp))
                    Text(if(choice=="Suggestions")"Discover" else choice,fontSize=13.sp,fontWeight=if(active)FontWeight.SemiBold else FontWeight.Normal,
                        color=if(active)IvoryColor else MutedColor,maxLines=1)
                    Spacer(Modifier.height(9.dp))
                    Box(Modifier.width(24.dp).height(2.dp).clip(RoundedCornerShape(3.dp))
                        .background(if(active)SilverColor else Color.Transparent))
                }
            }
        }
        HorizontalDivider(color=BorderColor.copy(alpha=0.48f),thickness=0.5.dp)
    }
}

@Composable
internal fun NexusActionMark(name:String,tint:Color,diameter:Int,description:String?=null){
    val label=if(description==null)Modifier else Modifier.semantics{contentDescription=description}
    Canvas(Modifier.size(diameter.dp).then(label)){
        val u=size.width/24f
        fun line(x1:Float,y1:Float,x2:Float,y2:Float)=drawLine(tint,
            androidx.compose.ui.geometry.Offset(x1*u,y1*u),androidx.compose.ui.geometry.Offset(x2*u,y2*u),
            1.8f*u,cap=androidx.compose.ui.graphics.StrokeCap.Round)
        when(name){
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

/** Functional, coherent navigation pictograms; launcher identity is owner-selected separately. */
@Composable
private fun NexusNavigationMark(name:String,tint:Color){
    Canvas(Modifier.size(24.dp)){
        val u=size.width/24f
        fun line(x1:Float,y1:Float,x2:Float,y2:Float){
            drawLine(tint,androidx.compose.ui.geometry.Offset(x1*u,y1*u),
                androidx.compose.ui.geometry.Offset(x2*u,y2*u),1.6f*u,
                cap=androidx.compose.ui.graphics.StrokeCap.Round)
        }
        fun rect(x:Float,y:Float,w:Float,h:Float){
            drawRoundRect(tint,androidx.compose.ui.geometry.Offset(x*u,y*u),
                androidx.compose.ui.geometry.Size(w*u,h*u),
                androidx.compose.ui.geometry.CornerRadius(1.3f*u),
                style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u))
        }
        when(name){
            "Library"->{rect(3f,3f,7f,17f);rect(12f,3f,7f,17f);line(6.5f,7f,6.5f,15f);line(15.5f,7f,15.5f,15f)}
            "Organising"->{rect(8f,3f,8f,5f);rect(2f,16f,8f,5f);rect(14f,16f,8f,5f);line(12f,8f,12f,12f);line(6f,12f,18f,12f);line(6f,12f,6f,16f);line(18f,12f,18f,16f)}
            else->{line(12f,3f,12f,15f);line(7f,10f,12f,15f);line(17f,10f,12f,15f);line(4f,17f,4f,21f);line(4f,21f,20f,21f);line(20f,21f,20f,17f)}
        }
    }
}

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
    items:List<NexusRegistry.Item>,enabled:Boolean,onOpen:(NexusRegistry.Item,Long)->Unit,
    hasMore:Boolean,loading:Boolean,onMore:()->Unit
){
    val pager=rememberPagerState(pageCount={items.size})
    LaunchedEffect(pager.settledPage,items.size,hasMore,loading){
        if(hasMore&&!loading&&pager.settledPage>=items.lastIndex-2)onMore()
    }
    VerticalPager(state=pager,modifier=Modifier.fillMaxSize(),pageSpacing=6.dp,
        key={items[it].locationId}){index->
        val item=items[index]
        val context=LocalContext.current
        val accessibility=context.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE)
            as? android.view.accessibility.AccessibilityManager
        val active=enabled&&!pager.isScrollInProgress&&index==pager.settledPage&&
            android.animation.ValueAnimator.areAnimatorsEnabled()&&
            accessibility?.isTouchExplorationEnabled!=true
        val poster by produceState<Bitmap?>(null,item.sha256){
            value=withContext(Dispatchers.IO){NexusContentThumbnail.load(context,item)}
        }
        var preview by remember(item.locationId){mutableStateOf<android.widget.VideoView?>(null)}
        var ready by remember(item.locationId,active){mutableStateOf(false)}
        var failed by remember(item.locationId,active){mutableStateOf(false)}
        val uri=remember(item.sha256){NexusLibraryProvider.uriFor(context,item.sha256)}
        Box(Modifier.fillMaxSize().background(NexusVisual.imageBackdrop)){
            if(poster!=null)Image(poster!!.asImageBitmap(),contentDescription=null,
                modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
            if(active&&!failed){
                AndroidView(factory={ctx->
                    android.widget.VideoView(ctx).apply{
                        preview=this
                        setOnPreparedListener{media->
                            media.setVolume(0f,0f)
                            media.isLooping=true
                            ready=true
                            start()
                        }
                        setOnErrorListener{_,_,_->failed=true;true}
                        setVideoURI(uri)
                    }
                },modifier=Modifier.fillMaxSize(),
                    onRelease={view->view.stopPlayback();if(preview===view)preview=null},
                    onReset=null,update={})
            }
            Box(Modifier.fillMaxSize().clickable{
                val position=runCatching{preview?.currentPosition?.toLong()?:0L}.getOrDefault(0L)
                preview?.pause()
                onOpen(item,position)
            }.semantics{contentDescription="Play "+item.displayName})
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(alpha=.94f))))
                .padding(start=18.dp,end=18.dp,top=44.dp,bottom=18.dp),
                verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(item.displayName,color=Color.White,fontSize=15.sp,maxLines=2,
                        overflow=TextOverflow.Ellipsis)
                    Text(if(ready&&!failed)"Muted preview" else "Open video",
                        color=SilverColor,fontSize=11.sp)
                }
                Text("▶",color=Color.White,fontSize=24.sp,modifier=Modifier.padding(8.dp))
            }
        }
    }
}

@Composable
private fun NexusBookCoverFlow(
    items:List<NexusRegistry.Item>,onOpen:(NexusRegistry.Item)->Unit,
    hasMore:Boolean,loading:Boolean,onMore:()->Unit
){
    val pager=rememberPagerState(pageCount={items.size})
    LaunchedEffect(pager.settledPage,items.size,hasMore,loading){
        if(hasMore&&!loading&&pager.settledPage>=items.lastIndex-2)onMore()
    }
    Column(Modifier.fillMaxSize(),horizontalAlignment=Alignment.CenterHorizontally){
        HorizontalPager(state=pager,contentPadding=PaddingValues(horizontal=18.dp),
            pageSpacing=8.dp,modifier=Modifier.weight(1f).fillMaxWidth(),
            key={items[it].locationId}){index->
            val item=items[index]
            val ctx=LocalContext.current
            val preview by produceState<Bitmap?>(null,item.sha256){
                value=withContext(Dispatchers.IO){NexusContentThumbnail.load(ctx,item)}
            }
            Box(Modifier.fillMaxSize().graphicsLayer{
                    val offset=kotlin.math.abs((pager.currentPage-index)+pager.currentPageOffsetFraction).coerceIn(0f,1f)
                    scaleX=1f-.08f*offset;scaleY=1f-.08f*offset
                }.padding(vertical=8.dp)
                .clip(RoundedCornerShape(14.dp)).background(NexusVisual.imageBackdrop)
                .clickable{onOpen(item)}.semantics{contentDescription="Open "+item.displayName},
                contentAlignment=Alignment.Center){
                if(preview!=null)Image(preview!!.asImageBitmap(),
                    contentDescription=item.displayName,modifier=Modifier.fillMaxSize(),
                    contentScale=ContentScale.Fit)
                else Column(horizontalAlignment=Alignment.CenterHorizontally,
                    modifier=Modifier.padding(24.dp)){
                    Text(item.displayName,color=IvoryColor,fontSize=20.sp)
                    Text("Cover unavailable",color=MutedColor,fontSize=12.sp)
                }
            }
        }
        Text(items.getOrNull(pager.currentPage)?.displayName.orEmpty(),color=IvoryColor,
            fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis,
            modifier=Modifier.padding(horizontal=16.dp,vertical=5.dp))
        Text((pager.currentPage+1).toString()+" / "+items.size,color=MutedColor,fontSize=11.sp)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NexusContentCard(
    item:NexusRegistry.Item,featured:Boolean=false,selected:Boolean=false,onLongClick:(()->Unit)?=null,onClick:()->Unit
){
    val context=LocalContext.current
    val thumbnail by produceState<Bitmap?>(null,item.sha256){
        value=withContext(Dispatchers.IO){
            NexusContentThumbnail.load(context,item)
        }
    }
    val image=item.mime.startsWith("image/")
    val video=item.mime.startsWith("video/")
    val visual=image||video
    val ratio=thumbnail?.let{
        val native=it.width.toFloat()/it.height.coerceAtLeast(1)
        native.coerceIn(.35f,3.8f)
    } ?: if(video)16f/9f else if(item.mime.contains("epub")||item.mime.contains("comic")||item.mime.contains("pdf")) .70f else .88f
    Card(
        modifier=Modifier.fillMaxWidth().combinedClickable(onClick=onClick,onLongClick=onLongClick)
            .semantics{contentDescription="Open "+item.displayName},
        shape=RoundedCornerShape(2.dp),
        colors=CardDefaults.cardColors(containerColor=PaneColor)
    ){
        Column{
            Box(
                Modifier.fillMaxWidth().aspectRatio(ratio)
                    .background(NexusVisual.imageBackdrop),
                contentAlignment=Alignment.Center
            ){
                if(thumbnail!=null){
                    Image(bitmap=thumbnail!!.asImageBitmap(),
                        contentDescription="Original thumbnail: "+item.displayName,
                        modifier=Modifier.fillMaxSize(),
                        contentScale=ContentScale.Fit)
                }else{
                    Text(
                        when {
                            video->"VIDEO"
                            image->"IMAGE"
                            item.mime.contains("pdf")->"PDF"
                            item.mime.contains("epub")->"EPUB"
                            item.mime.startsWith("audio/")->"AUDIO"
                            else->item.mime.substringBefore('/').uppercase()
                        },
                        color=SilverColor,fontSize=if(featured)16.sp else 12.sp,
                        fontWeight=FontWeight.Medium,letterSpacing=1.5.sp)
                }
                if(selected)Surface(Modifier.align(Alignment.TopEnd).padding(5.dp),
                    shape=RoundedCornerShape(14.dp),color=NexusVisual.raisedPanel){
                    Text("✓",Modifier.padding(horizontal=7.dp,vertical=2.dp),color=NexusVisual.silver)
                }
                if(video){
                    Box(Modifier.align(Alignment.Center)
                        .background(Color.Black.copy(alpha=0.46f),
                            RoundedCornerShape(50))
                        .padding(horizontal=13.dp,vertical=7.dp)){
                        Text("▶",color=Color.White,fontSize=23.sp)
                    }
                    Text("VIDEO",color=Color.White,fontSize=10.sp,
                        modifier=Modifier.align(Alignment.BottomEnd).padding(7.dp)
                            .background(Color.Black.copy(alpha=0.70f),
                                RoundedCornerShape(5.dp))
                            .padding(horizontal=7.dp,vertical=4.dp))
                }
            }
            // File labels stay readable but never overwhelm the visual gallery.
            if(!image||thumbnail==null)Column(Modifier.padding(horizontal=8.dp,vertical=7.dp)){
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

@Composable
private fun NexusAcquireDialog(onCancel:()->Unit,onConfirm:(String)->Unit){
    var url by remember{mutableStateOf("")}
    AlertDialog(
        onDismissRequest=onCancel,
        title={Text("Acquire selected original")},
        text={
            Column{
                Text("Direct HTTPS video file; complete bytes must be verified before library publication.",
                    color=MutedColor,fontSize=13.sp)
                OutlinedTextField(
                    value=url,onValueChange={url=it},
                    singleLine=true,label={Text("Original URL")},
                    modifier=Modifier.fillMaxWidth().padding(top=14.dp),
                    shape=RoundedCornerShape(12.dp)
                )
            }
        },
        confirmButton={
            TextButton(
                enabled=url.startsWith("https://",true)&&url.length<4096,
                onClick={onConfirm(url.trim())}
            ){Text("Acquire")}
        },
        dismissButton={TextButton(onClick=onCancel){Text("Cancel")}}
    )
}

internal object NexusContentThumbnail {
    private val cache=object:LruCache<String,Bitmap>(20*1024*1024){
        override fun sizeOf(key:String,value:Bitmap)=value.byteCount
    }
    private fun sampledImage(open:()->java.io.InputStream?):Bitmap?{
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        val source=open()?:return null
        source.use{BitmapFactory.decodeStream(it,null,bounds)}
        if(bounds.outWidth<=0||bounds.outHeight<=0)return null
        var sample=1
        while(bounds.outWidth/sample>640||bounds.outHeight/sample>840)sample*=2
        return open()?.use{BitmapFactory.decodeStream(it,null,
            BitmapFactory.Options().apply{inSampleSize=sample})}
    }
    @Synchronized fun load(context:android.content.Context,item:NexusRegistry.Item):Bitmap?{
        if(!item.mime.startsWith("image/")&&!item.mime.startsWith("video/")&&!item.mime.startsWith("audio/")&&
            !item.mime.contains("pdf")&&!item.mime.contains("comic")&&!item.mime.contains("epub"))return null
        cache.get(item.sha256)?.let{return it}
        return runCatching{
            val uri=NexusLibraryProvider.uriFor(context,item.sha256)
            val image=if(item.mime.startsWith("image/")){
                sampledImage{context.contentResolver.openInputStream(uri)}
            }else if(item.mime.startsWith("video/")){
                MediaMetadataRetriever().use{retriever->
                    retriever.setDataSource(context,uri)
                    retriever.getScaledFrameAtTime(900000L,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,640,840)
                }
            }else if(item.mime.startsWith("audio/")){
                MediaMetadataRetriever().use{retriever->
                    retriever.setDataSource(context,uri)
                    retriever.embeddedPicture?.takeIf{it.size<=16*1024*1024}?.let{data->
                        sampledImage{data.inputStream()}
                    }
                }
            }else if(item.mime.contains("epub")){
                com.openlocal.office.core.ReaderCovers.open(context,
                    uri,item.displayName,item.length,0L).use{
                    BitmapFactory.decodeStream(it)
                }
            }else if(item.mime.contains("pdf")){
                val fd=context.contentResolver.openFileDescriptor(uri,"r")?:return@runCatching null
                val pdf=try{android.graphics.pdf.PdfRenderer(fd)}catch(error:Exception){fd.close();throw error}
                pdf.use{renderer->
                    if(renderer.pageCount==0)null else renderer.openPage(0).use{page->
                        val scale=minOf(640f/page.width,840f/page.height)
                        Bitmap.createBitmap(max(1,(page.width*scale).toInt()),
                            max(1,(page.height*scale).toInt()),Bitmap.Config.ARGB_8888).also{bitmap->
                            bitmap.eraseColor(android.graphics.Color.WHITE)
                            page.render(bitmap,null,null,android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                }
            }else if(NexusRarBook.supported(item.mime)){
                NexusCloudRetention.openRar(context,item).use{archive->
                    if(archive.count()==0)null else{
                        val first=archive.page(0)
                        sampledImage{first.inputStream()}
                    }
                }
            }else if(item.mime.contains("comic")){
                com.openlocal.office.core.BookArchive(context,uri,false).use{archive->
                    if(archive.imageCount()==0)null else{
                        val first=Uri.parse(archive.archiveEntry(0)).encodedPath
                        sampledImage{archive.response(first)?.data}
                    }
                }
            }else null
            if(image!=null){
                val result=if(image.width>640||image.height>840){
                    val ratio=minOf(640f/image.width,840f/image.height)
                    Bitmap.createScaledBitmap(image,
                        max(1,(image.width*ratio).toInt()),
                        max(1,(image.height*ratio).toInt()),true).also{
                            if(it!==image)image.recycle()
                        }
                }else image
                cache.put(item.sha256,result);result
            }else null
        }.getOrNull()
    }
}
