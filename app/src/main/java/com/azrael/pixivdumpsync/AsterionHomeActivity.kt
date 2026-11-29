package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoEngine
import com.asterion.videoflow.WebDiscovery
import com.azrael.galleryflow.AdapterRegistry
import com.azrael.galleryflow.GalleryDb
import com.azrael.galleryflow.GalleryRequestLedger
import com.azrael.galleryflow.SyncMode
import java.net.URI

/** One top-level application. Specialist engines remain; their competing UIs do not. */
class AsterionHomeActivity:Activity(){
    private val theme=NocturneDesign
    private lateinit var root:LinearLayout
    private lateinit var body:LinearLayout
    private lateinit var scroller:ScrollView
    private var page="Home"
    private var pendingChapterRetry:Long=-1L
    private val chapterSessionRequest=418
    private data class Overview(val pending:Int=0,val x:Int=0,val gallery:Int=0,
        val artists:Int=0,val coverage:UniversalBackfill.Coverage?=null,
        val loaded:Boolean=false)
    @Volatile private var overview=Overview()
    private val overviewBusy=java.util.concurrent.atomic.AtomicBoolean(false)
    private var lastOverviewRefresh=0L
    private var firstResume=true
    private var countsLabel:TextView?=null
    private var providerLabel:TextView?=null
    private lateinit var emergencyLabel:TextView
    private lateinit var backControl:TextView
    private lateinit var pageContext:TextView
    private val history=java.util.ArrayDeque<String>()

    private fun stopBackgroundNow(){
        AppPower.set(this,false)
        emergencyLabel.text="PAUSED"
        render()
        toast("Backfill and sync stopped; all queues and files preserved")
    }

    private fun updateOverview(){
        if(!overviewBusy.compareAndSet(false,true))return
        if(System.currentTimeMillis()-lastOverviewRefresh<4500L && overview.loaded){
            overviewBusy.set(false);return
        }
        kotlin.concurrent.thread(name="asterion-ui-metrics"){
            try{
                val app=applicationContext
                val next=runCatching{
                    val video=VideoDb(app).use{db->
                        db.count("queued")+db.count("running")+db.count("retry_wait")
                    }
                    val chapters=ChapterQueue(app).use{db->
                        db.list().count{it.state=="working"||it.state=="queued"}
                    }
                    val direct=DirectDownloadTracker.states(app,60).count{
                        it.status in setOf(android.app.DownloadManager.STATUS_PENDING,
                            android.app.DownloadManager.STATUS_RUNNING,
                            android.app.DownloadManager.STATUS_PAUSED)
                    }
                    Overview(video+chapters+direct,
                        XPhotoQueue(app).use{it.allSources().size},
                        GalleryDb(app).use{it.listEntities().size},
                        AppDb(app).use{it.listArtists().size},
                        SourceIndexDb(app).use{db->
                            val sources=db.sources()
                            UniversalBackfill.Coverage(sources.size,
                                sources.count{it.adapter=="native"},
                                sources.count{it.adapter=="generic"&&it.lastCheck>0L&&
                                    it.error.isNullOrBlank()},
                                sources.count{it.adapter=="generic"&&it.lastCheck==0L},
                                sources.count{!it.error.isNullOrBlank()},
                                sources.count{!it.enabled})
                        },true)
                }.getOrNull()
                if(next!=null)runOnUiThread{
                    if(isFinishing||isDestroyed)return@runOnUiThread
                    overview=next
                    lastOverviewRefresh=System.currentTimeMillis()
                    navButtons["Queue"]?.text="Downloads"
                    countsLabel?.text="${next.artists} Pixiv artists · ${next.x} X accounts · ${next.gallery} cosplay sources"
                    next.coverage?.let{c->
                        providerLabel?.text="${c.registered} registered providers · ${c.specialized} native-managed · ${c.checkedGeneric} index-checked · ${c.awaitingFirstCheck} awaiting first scan · ${c.errors} errors"
                    }
                }
            }finally{overviewBusy.set(false)}
        }
    }
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==708){
            val source=data?.data
            if(resultCode==RESULT_OK && source!=null){
                kotlin.concurrent.thread(name="asterion-unified-kyora-import"){
                    val result=runCatching{
                        com.azrael.galleryflow.LegacySourceImporter(
                            applicationContext).importSites(source)
                    }
                    runOnUiThread{
                        if(isFinishing||isDestroyed)return@runOnUiThread
                        result.onSuccess{toast("Imported $it Kyora source settings; saved files unchanged")}
                            .onFailure{toast("Kyora import failed: "+it.message)}
                        render()
                    }
                }
            }
            return
        }
        if(requestCode==551){
            val source=data?.data
            if(resultCode==RESULT_OK && source!=null){
                kotlin.concurrent.thread(name="asterion-unified-video-cookie-import"){
                    val result=runCatching{
                        val folder=java.io.File(filesDir,"videoflow").apply{mkdirs()}
                        val dest=java.io.File(folder,"cookies.txt")
                        val staged=java.io.File(folder,"cookies.txt.new")
                        contentResolver.openInputStream(source)?.use{input->
                            staged.outputStream().use{out->
                                val bytes=ByteArray(16_384)
                                var total=0L
                                while(true){
                                    val n=input.read(bytes)
                                    if(n<0)break
                                    total+=n
                                    require(total<=4_000_000L){"Cookie file too large"}
                                    out.write(bytes,0,n)
                                }
                            }
                        }?:error("Selected file cannot be opened")
                        require(staged.length()>0L){"Cookie file was empty"}
                        val header=staged.bufferedReader().use{it.readLine().orEmpty()}
                        require(header.startsWith("# Netscape HTTP Cookie File") ||
                            header.startsWith("# HTTP Cookie File") ||
                            header.startsWith("# Netscape") ||
                            header.contains("cookies.txt",ignoreCase=true)){
                            "Expected Netscape cookies.txt format"
                        }
                        check(staged.renameTo(dest) || run{
                            staged.copyTo(dest,overwrite=true);staged.delete();true
                        }){"Private cookie import failed"}
                        "Authenticated video cookie file imported privately"
                    }
                    runOnUiThread{
                        if(isFinishing||isDestroyed)return@runOnUiThread
                        result.onSuccess{toast(it)}
                            .onFailure{toast("Video cookie import: "+it.message)}
                    }
                }
            }
            return
        }
        if(requestCode==5221){
            if(resultCode==RESULT_OK && data?.data!=null){
                val result=runCatching{
                    RounderTreeScanner.selectTree(this,data.data!!)
                    RounderTreeScanner.scanAsync(this)
                }
                result.onSuccess{toast("Rounder document tree connected; indexing started")}
                    .onFailure{toast("Unable to read Rounder tree: "+it.message)}
            }
            if(::body.isInitialized)render()
            return
        }
        if(requestCode==5220){
            val document=data?.data
            if(resultCode==RESULT_OK && document!=null){
                kotlin.concurrent.thread(name="asterion-rounder-inventory-import"){
                    val result=runCatching{
                        contentResolver.openInputStream(document)?.use{
                            RounderInventoryIndex.importSnapshot(this,it)
                        }?:error("Cannot read selected inventory")
                    }
                    runOnUiThread{
                        result.onSuccess{count->
                            toast("Rounder confirmed cloud records: "+count)
                            Mp4SeriesSync.scanNow(this)
                        }.onFailure{toast("Inventory import failed: "+it.message)}
                        if(::body.isInitialized)render()
                    }
                }
            }
            return
        }
        if(requestCode==5210) {
            if(resultCode==RESULT_OK && data?.data!=null)
                GamePortPlanner.inspect(this,data.data!!,
                    importedFileName(data.data!!))
            return
        }
        if(requestCode==5222){
            if(resultCode==RESULT_OK && data?.data!=null){
                val folder=getSharedPreferences("asterion_torrent_search",0)
                    .getString("local_torrent_target_folder","Videos")
                    .orEmpty().takeIf{it in setOf("Games","Books","Videos","Assets")}
                    ?:"Videos"
                ResourceDownloads.onTorrentPicked(this,data.data!!,folder)
            }
            return
        }
        if(requestCode==5204) {
            if(resultCode==RESULT_OK)AssetsPanel.localFile(this,data?.data)
            return
        }
        if(requestCode in listOf(5201,5202,5203)) {
            if(resultCode==RESULT_OK)
                ResourceDownloads.onFilePicked(this,requestCode,data?.data)
            return
        }
        if(requestCode!=chapterSessionRequest)return
        val id=pendingChapterRetry
        pendingChapterRetry=-1L
        if(resultCode==RESULT_OK && id>=0){
            ChapterQueue(this).use{it.retry(id)}
            ChapterArchives.start(this)
            toast("Saved browser session. Retrying the chapter ZIP.")
        }else if(id>=0) toast("Browser connection was not saved; ZIP retry remains paused.")
        if(::body.isInitialized)render()
    }
    /** Document-provider URIs often use numeric IDs, not filenames. Resolve
     * the real DISPLAY_NAME before deciding whether the game is a ZIP.
     */
    private fun importedFileName(source:Uri):String =
        runCatching{
            contentResolver.query(source,arrayOf(OpenableColumns.DISPLAY_NAME),
                null,null,null)?.use{cursor->
                if(cursor.moveToFirst())cursor.getString(0) else null
            }
        }.getOrNull()?.takeIf{it.isNotBlank()}
            ?:source.lastPathSegment.orEmpty()

    private val pages=listOf("Home","Search","Queue")
    private val navButtons=linkedMapOf<String,TextView>()
    private val navIcons=linkedMapOf<String,ImageView>()
    private val navSurfaces=linkedMapOf<String,LinearLayout>()
    private val pageScroll=linkedMapOf<String,Int>()
    private fun dp(v:Int)=theme.px(this,v)
    private fun text(v:String,size:Float=14f,tint:Int=theme.white,bold:Boolean=false)=
        theme.text(this,v,size,tint,bold)
    private fun button(label:String,action:()->Unit)=theme.action(this,label,false,action)
    private fun moduleAccent():Int=when(page){
        "Pixiv"->theme.pixivBlue
        "X"->theme.xCyan
        "Site"->theme.cosplayRose
        "Books","Toonily"->theme.booksGold
        "Torrents"->theme.gamesTeal
        "Assets"->theme.assetsLilac
        "Porn","Hentai"->theme.violet
        else->theme.primary
    }
    private fun section(title:String,subtitle:String=""){
        val row=theme.row(this)
        val indicator=View(this).apply{
            background=theme.shape(this@AsterionHomeActivity,moduleAccent(),3,moduleAccent())
        }
        row.addView(indicator,LinearLayout.LayoutParams(dp(4),dp(26)).apply{
            rightMargin=dp(10)
        })
        row.addView(text(title,22f,theme.white,true),
            LinearLayout.LayoutParams(0,-2,1f))
        body.addView(row,theme.lp(this,16,3))
        if(subtitle.isNotBlank())
            body.addView(text(subtitle,12f,theme.secondary),theme.lp(this,2,3))
    }
    private fun card():LinearLayout=theme.card(this)
    private fun put(parent:LinearLayout,v:View,top:Int=9){
        parent.addView(v,theme.lp(this,top))
    }
    private fun edit(hint:String):EditText=EditText(this).apply{
        this.hint=hint;setSingleLine(true);textSize=15f
        setTextColor(theme.white);setHintTextColor(theme.subdued)
        background=theme.shape(this@AsterionHomeActivity,theme.raised,12)
        setPadding(dp(12),dp(9),dp(12),dp(9))
    }
    private fun toast(s:String)=Toast.makeText(this,s,Toast.LENGTH_LONG).show()
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        CrashDiagnostics.install(this)
        window.statusBarColor=theme.background
        window.navigationBarColor=theme.background
        val requested=intent?.getStringExtra("asterion_page")
        val contextual=intent?.getBooleanExtra("nexus_module_context",false)==true
        page=requested?.takeIf{it in setOf(
            "Home","Pixiv","Site","Porn","Hentai","Sources","Queue","Settings","Books","Toonily","Torrents","Assets","Search","Recommend","CreatorDiscovery","X")}
            ?:getSharedPreferences("asterion_display",MODE_PRIVATE)
                .getString("start_page","Home").orEmpty().takeIf{it in pages} ?: "Home"
        root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(theme.background)}
        val head=theme.row(this).apply{setPadding(dp(14),dp(12),dp(14),dp(12))}
        backControl=text("‹",29f,theme.white,true).apply {
            gravity=Gravity.CENTER
            visibility=View.GONE
            contentDescription="Go back"
            isClickable=true
            isFocusable=true
            setOnClickListener{navigateBack()}
        }
        head.addView(backControl,LinearLayout.LayoutParams(dp(38),dp(48)))
        if(!contextual)head.addView(theme.brandMark(this,47),LinearLayout.LayoutParams(dp(47),dp(47)))
        val label=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(11),0,0,0)}
        if(!contextual)label.addView(text("ASTERION",19f,theme.white,true))
        pageContext=text("Downloader · Home",11f,theme.secondary)
        label.addView(pageContext)
        head.addView(label,LinearLayout.LayoutParams(0,-2,1f))
        root.addView(head)
        val settings=ImageView(this).apply{
            setImageResource(android.R.drawable.ic_menu_preferences)
            imageTintList=android.content.res.ColorStateList.valueOf(theme.secondary)
            scaleType=ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9),dp(11),dp(9),dp(11))
            isClickable=true
            isFocusable=true
            contentDescription="Settings"
            setOnClickListener{open("Settings")}
        }
        head.addView(settings,LinearLayout.LayoutParams(dp(43),dp(47)))
        emergencyLabel=text(if(AppPower.enabled(this))"PAUSE" else "RESUME",
            11f,if(AppPower.enabled(this))theme.secondary
                else android.graphics.Color.rgb(105,212,162),true).apply{
            contentDescription="Pause all sync or resume downloads"
            isClickable=true;isFocusable=true
            setPadding(dp(7),dp(11),dp(7),dp(11))
            setOnClickListener{
                if(AppPower.enabled(this@AsterionHomeActivity)){
                    stopBackgroundNow()
                }else {
                    AppPower.set(this@AsterionHomeActivity,true)
                    GalleryRequestLedger.recoverOnAppOpen(this@AsterionHomeActivity)
                    render()
                }
            }
        }
        head.addView(emergencyLabel)
        scroller=ScrollView(this).apply{isFillViewport=true}
        body=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            setPadding(dp(17),dp(5),dp(17),dp(34))
        }
        scroller.addView(body)
        root.addView(scroller,LinearLayout.LayoutParams(-1,0,1f))
        val tabs=theme.row(this).apply{
            setPadding(dp(5),dp(5),dp(5),dp(5))
            setBackgroundColor(theme.surface)
        }
        pages.forEach{tab->
            val title=when(tab){
                "Home"->"Home";"Search"->"Search"
                else->"Downloads"
            }
            val resource=when(tab){
                "Home"->R.drawable.ic_nav_home
                "Search"->R.drawable.ic_nav_search
                else->R.drawable.ic_nav_downloads
            }
            val item=LinearLayout(this).apply{
                orientation=LinearLayout.VERTICAL
                gravity=Gravity.CENTER
                minimumHeight=dp(60)
                setPadding(dp(2),dp(7),dp(2),dp(7))
                background=theme.touch(this@AsterionHomeActivity,theme.surface,14)
                isClickable=true;isFocusable=true
                contentDescription=title
                setOnClickListener{open(tab)}
            }
            val image=ImageView(this).apply{
                setImageResource(resource)
                scaleType=ImageView.ScaleType.FIT_CENTER
            }
            item.addView(image,LinearLayout.LayoutParams(dp(23),dp(23)))
            val t=text(title,10f,theme.secondary,true).apply{
                gravity=Gravity.CENTER
                maxLines=1
                isSingleLine=true
                setPadding(0,dp(3),0,0)
            }
            item.addView(t,LinearLayout.LayoutParams(-1,-2))
            navButtons[tab]=t
            navIcons[tab]=image
            navSurfaces[tab]=item
            tabs.addView(item,LinearLayout.LayoutParams(0,-2,1f).apply{
                leftMargin=dp(2);rightMargin=dp(2)
            })
        }
        if(!contextual)root.addView(tabs) else tabs.visibility=View.GONE
        // Android 15+ enforces edge-to-edge: keep the status/navigation bars clear.
        if(android.os.Build.VERSION.SDK_INT>=30){
            root.setOnApplyWindowInsetsListener{_,insets->
                val status=insets.getInsets(android.view.WindowInsets.Type.statusBars())
                val navigation=insets.getInsets(android.view.WindowInsets.Type.navigationBars())
                head.setPadding(dp(14),dp(12)+status.top,dp(14),dp(12))
                if(contextual)body.setPadding(dp(17),dp(5),dp(17),dp(34)+navigation.bottom)
                else tabs.setPadding(dp(5),dp(7),dp(5),dp(7)+navigation.bottom)
                insets
            }
        }
        setContentView(root)
        if(AppPower.enabled(this))BackfillStatusNotification.show(this)
        window.decorView.systemUiVisibility=0
        when(intent?.action){
            Intent.ACTION_SEND->intent.getStringExtra(Intent.EXTRA_TEXT)?.let{submitInput(it)}
        }
        render()
        // Never perform catalogue seeding, scheduler registration or cloud tree
        // scans while constructing the first frame. Existing jobs stay persisted.
        root.postDelayed({
            kotlin.concurrent.thread(name="asterion-background-bootstrap"){
                // Pausing sync must also pause catalogue seeding and source
                // initialization; otherwise opening the app is still laggy.
                if(!AppPower.enabled(applicationContext))return@thread
                android.os.Process.setThreadPriority(
                    android.os.Process.THREAD_PRIORITY_BACKGROUND)
                runCatching{
                    GalleryDb(applicationContext).use{it.seedCatalogOnce(applicationContext)}
                }
                runCatching{GalleryRequestLedger.recoverOnAppOpen(applicationContext)}
                runCatching{AlohaDefaults.ensure(applicationContext)}
                runCatching{SourceIndex.ensure(applicationContext)}
                runCatching{KoikatsuFollowing.ensure(applicationContext)}
                runCatching{RounderDispatch.ensure(applicationContext)}
                runCatching{Mp4SeriesSync.ensure(applicationContext)}
                runCatching{TorrentSourceBackfill.ensure(applicationContext)}
                runCatching{DirectDownloadRetry.ensure(applicationContext)}
                runCatching{AsterionDownloadWorker.ensure(applicationContext)}
                if(AppPower.enabled(applicationContext)){
                    runCatching{RounderDispatch.scanAsync(applicationContext)}
                    if(RounderTreeScanner.tree(applicationContext)!=null)
                        runCatching{RounderTreeScanner.scanAsync(applicationContext)}
                }
                runCatching{CreatorNames.seed(applicationContext)}
                runCatching{ChapterRecovery.ensure(applicationContext)}
                runCatching{CreatorArchiveScheduler.ensure(applicationContext)}
                runCatching{XPhotoScheduler.ensure(applicationContext)}
            }
        },1100L)
    }
    override fun onNewIntent(next:Intent){
        super.onNewIntent(next)
        setIntent(next)
        // When Downloader is already open, Android delivers shared video URLs
        // to this existing task through onNewIntent, not onCreate. Without
        // this branch the Share action silently does nothing and genuine
        // owner-selected retries never reach VideoDb/VideoEngine.
        if(next.action==Intent.ACTION_SEND) {
            next.getStringExtra(Intent.EXTRA_TEXT)?.let{submitInput(it)}
            return
        }
        val requested=next.getStringExtra("asterion_page")
        if(requested in setOf("Home","Pixiv","Site","Porn","Hentai",
                "Sources","Queue","Settings")){
            history.clear()
            page=requested!!
            if(::body.isInitialized)render()
        }
    }
    override fun onResume(){
        super.onResume()
        if(::body.isInitialized){
            if(firstResume)firstResume=false else render()
            AuthenticatedItemDownloader.resumeIfConnected(this)
        }
    }
    @Suppress("DEPRECATION")
    override fun onBackPressed(){
        if(intent?.getBooleanExtra("nexus_module_context",false)==true&&history.isEmpty())finish()
        else if(history.isNotEmpty() || page!="Home")navigateBack() else super.onBackPressed()
    }
    private fun navigateBack(){
        if(intent?.getBooleanExtra("nexus_module_context",false)==true&&history.isEmpty()){finish();return}
        val previous=if(history.isNotEmpty())history.removeLast() else "Home"
        if(::scroller.isInitialized)pageScroll[page]=scroller.scrollY
        page=previous
        render()
        scroller.post{scroller.scrollTo(0,pageScroll[previous]?:0)}
    }
    /** Genuine destination for module-scoped management. Downloads remains
     * the one global Control Center; existing module pages own artist,
     * gallery, source and torrent selection state.
     */
    fun openDownloadsModule(source:String){
        val destination=when(source){
            "Pixiv"->"Pixiv"
            "Gallery"->"Site"
            "X"->"X"
            "Torrents"->"Torrents"
            "Video"->"Porn"
            "Comic ZIP","EPUB","Novel ZIP"->"Books"
            "Assets"->"Assets"
            "Creators"->"CreatorDiscovery"
            else->null
        }
        if(destination!=null)open(destination)
    }
    private fun open(target:String){
        if(target==page){
            if(::scroller.isInitialized)scroller.smoothScrollTo(0,0)
            return
        }
        if(::scroller.isInitialized)pageScroll[page]=scroller.scrollY
        if(target in pages)history.clear() else history.addLast(page)
        page=target
        if(::body.isInitialized){
            render()
            scroller.post{scroller.scrollTo(0,pageScroll[target]?:0)}
        }
    }
    private fun render(){
        navButtons["Queue"]?.text="Downloads"
        if(::emergencyLabel.isInitialized){
            val isActive=AppPower.enabled(this)
            emergencyLabel.text=if(isActive)"PAUSE" else "RESUME"
            emergencyLabel.setTextColor(if(isActive)theme.secondary
                else android.graphics.Color.rgb(105,212,162))
            emergencyLabel.contentDescription=if(isActive)
                "Pause all downloads and sync" else "Resume downloads and sync"
        }
        backControl.visibility=if(intent?.getBooleanExtra("nexus_module_context",false)==true)View.VISIBLE else if(page in pages && history.isEmpty())View.GONE else View.VISIBLE
        pageContext.text=when(page){
            "Queue"->"Downloads"
            "Add"->"Add source"
            "CreatorDiscovery"->"Creators"
            "Site"->"Cosplay"
            else->page
        }
        val selectedTab=if(page in pages)page
            else history.lastOrNull{it in pages} ?: "Home"
        navButtons.forEach{(tab,view)->
            val selected=tab==selectedTab
            view.setTextColor(if(selected)theme.primary else theme.secondary)
            view.setTypeface(null,if(selected)android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            navIcons[tab]?.imageTintList=android.content.res.ColorStateList.valueOf(
                if(selected)theme.primary else theme.secondary)
            navSurfaces[tab]?.background=theme.touch(this,
                if(selected)theme.soft else theme.surface,14,
                if(selected)theme.soft else theme.surface)
        }
        body.removeAllViews()
        val power = Switch(this).apply {
            text=if(AppPower.enabled(this@AsterionHomeActivity))
                "APP ON · Downloads and background sync enabled"
                else "APP OFF · All downloads and scheduled sync suspended"
            textSize=13f
            setTextColor(theme.white)
            isChecked=AppPower.enabled(this@AsterionHomeActivity)
            setOnCheckedChangeListener{_,turnOn->
                AppPower.set(this@AsterionHomeActivity,turnOn)
                render()
            }
        }
        if(page=="Settings")put(body,power,4)
        if(!AppPower.enabled(this)){
            put(body,text("Sync paused · enable in Settings to resume",12f,theme.danger),5)
        }
        when(page){
            "Home"->renderHome()
            "Pixiv"->AsterionAccountPanels.pixiv(this,body){render()}
            "X"->AsterionUnifiedFollowing.x(this,body){render()}
            "Site"->AsterionCosplayGallery.render(this,body){render()}
            "Porn"->AsterionAdultHub.render(this,body,"ADULT"){render()}
            "Hentai"->AsterionAdultHub.render(this,body,"HENTAI"){render()}
            "Books"->renderBooks()
            "Toonily"->renderToonily()
            "Torrents"->renderTorrents()
            "Assets"->AssetsPanel.render(this,body){render()}
            "Search"->AsterionSearchHub.render(this,body,{render()})
            "Recommend"->AsterionSuggestedUi.render(this,body)
            "CreatorDiscovery"->AsterionRecommendations.render(this,body){render()}
            "Queue"->UnifiedDownloadsUi.render(this,body){render()}
            "Library"->renderLibrary()
            "Sources"->renderSources()
            else->renderSettings()
        }
    }
    private fun sourceTile(label:String,subtitle:String,icon:Int,tint:Int,
                           target:String,system:String?=null):LinearLayout=LinearLayout(this).apply{
        orientation=LinearLayout.VERTICAL
        gravity=Gravity.CENTER_HORIZONTAL
        minimumHeight=dp(138)
        setPadding(dp(11),dp(15),dp(11),dp(12))
        background=theme.touch(this@AsterionHomeActivity,theme.surface,19)
        isClickable=true
        isFocusable=true
        contentDescription="$label. $subtitle"
        setOnClickListener{
            if(system!=null)ContentVerticalsPanel.select(this@AsterionHomeActivity,system)
            when(target){
                "Pixiv"->open("Pixiv")
                "Kyora"->open("Site")
                "Koikatsu"->open("Assets")
                "Site"->open("Site")
                else->open(target)
            }
        }
        val symbol=ImageView(this@AsterionHomeActivity).apply{
            setImageResource(icon)
            imageTintList=android.content.res.ColorStateList.valueOf(tint)
            scaleType=ImageView.ScaleType.FIT_CENTER
            setPadding(dp(11),dp(11),dp(11),dp(11))
            background=theme.shape(this@AsterionHomeActivity,theme.raised,18)
            contentDescription="$label icon"
        }
        addView(symbol,LinearLayout.LayoutParams(dp(52),dp(52)))
        addView(text(label,16f,theme.white,true).apply{
            gravity=Gravity.CENTER
            setPadding(0,dp(10),0,0)
            maxLines=2
        },LinearLayout.LayoutParams(-1,-2))
        addView(text(subtitle,11f,theme.secondary).apply{
            gravity=Gravity.CENTER
            setPadding(0,dp(6),0,0)
            maxLines=2
        },LinearLayout.LayoutParams(-1,-2))
        // Navigation icon only; media belongs to each individual creator card.
    }
    private fun tileRow(left:View,right:View){
        val row=theme.row(this)
        row.gravity=Gravity.TOP
        row.addView(left,LinearLayout.LayoutParams(0,-2,1f))
        row.addView(right,LinearLayout.LayoutParams(0,-2,1f).apply{leftMargin=dp(11)})
        put(body,row,12)
    }
    private var bookMode="EPUB"
    private var torrentMode=TorrentArea.GAMES
    private fun renderHome(){
        section("Your library","Choose what to follow or download.")
        tileRow(
            sourceTile("Porn","Video sites · Performers · Sync",
                R.drawable.ic_source_video,theme.violet,"Porn"),
            sourceTile("Hentai","Animated videos · Sources · History",
                R.drawable.ic_source_video,theme.violet,"Hentai")
        )
        tileRow(
            sourceTile("Pixiv","Artwork · Artists · Backfill",
                R.drawable.ic_source_pixiv,theme.pixivBlue,"Pixiv"),
            sourceTile("X","Following · Photos · Backfill",
                R.drawable.ic_source_x,theme.xCyan,"X")
        )
        tileRow(
            sourceTile("Cosplay","Kyora · Galleries · Videos",
                R.drawable.ic_source_kyora,theme.cosplayRose,"Kyora"),
            sourceTile("Books","EPUB novels · Comic ZIPs",
                R.drawable.ic_source_toonily,theme.booksGold,"Books")
        )
        tileRow(
            sourceTile("Torrents & Games","Torrents · Releases · Mods",
                R.drawable.ic_source_video,theme.gamesTeal,"Torrents"),
            sourceTile("3D Assets","Koikatsu · MMD · Live2D",
                R.drawable.ic_source_koikatsu,theme.assetsLilac,"Assets")
        )
    }
    private fun renderBooks(){
        section("Books","EPUB novels · comics and doujin galleries as ZIP.")
        val switches=theme.row(this)
        val modes=listOf("NOVELS · EPUB" to "EPUB","COMICS & DOUJIN · ZIP" to "COMICS")
        for((label,mode) in modes){
            switches.addView(theme.chip(this,label,bookMode==mode){
                bookMode=mode;render()
            },LinearLayout.LayoutParams(0,-2,1f).apply{
                rightMargin=dp(5)
            })
        }
        put(body,switches,10)
        // The primary book task remains above website/backfill management.
        val bookUi=getSharedPreferences("asterion_books_compact_ui",MODE_PRIVATE)
        when(bookMode){
            "EPUB"->{
                val archive=card()
                put(archive,text("Download a novel · EPUB",16f,theme.white,true),0)
                put(archive,text("All verified chapters in reading order; partial books remain queued.",12f,theme.secondary),5)
                val link=edit("Paste a complete novel series URL")
                put(archive,link,8)
                put(archive,button("QUEUE COMPLETE EPUB"){
                    val raw=link.text.toString().trim()
                    if(!NovelEpubParser.supportedSeries(raw)){
                        toast("Enter a supported novel series page; forum and individual chapter links are not complete books")
                        return@button
                    }
                    val title=Uri.parse(raw).path.orEmpty().trim('/')
                        .substringAfterLast('/').replace('-',' ').ifBlank{"Novel"}
                    val added=NovelEpubService.enqueue(this,raw,title)
                    toast(if(added)"Novel EPUB queued" else
                        "Series already followed; use its existing Sync controls")
                    render()
                },9)
                val snapshot=NovelEpubQueue(this).use{it.snapshot()}
                put(archive,text(snapshot.complete.toString()+" EPUBs saved · "+
                    snapshot.active+" collecting · "+snapshot.pending+" queued",
                    12f,if(snapshot.active>0)android.graphics.Color.rgb(105,212,162)
                        else theme.secondary),9)
                if(snapshot.pending>0)put(archive,button("RESUME EPUB DOWNLOADS"){
                    NovelEpubService.schedule(this)
                    toast("EPUB queue requested; see Downloads for verified file status")
                },5)
                val recent=NovelEpubQueue(this).use{it.list(12)}
                if(recent.isNotEmpty())
                    put(archive,text("YOUR EPUB DOWNLOADS · "+recent.size,12f,
                        theme.secondary,true),13)
                val showAll=bookUi.getBoolean("all_recent",false)
                for(item in recent.take(if(showAll)12 else 3)){
                    val cached=NovelEpubService.cachedCount(this,item.url)
                    val publisherCooling=item.state=="RETRY" &&
                        item.error.orEmpty().contains("HTTP 429") &&
                        item.retryAfter>System.currentTimeMillis()
                    val key="expanded:"+item.url.hashCode()
                    val expanded=bookUi.getBoolean(key,
                        item.state in setOf("WAIT_LOGIN","WORKING") ||
                            !item.error.isNullOrBlank())
                    val stateColor=when(item.state){
                        "DONE"->android.graphics.Color.rgb(105,212,162)
                        "WAIT_LOGIN"->theme.danger
                        "WORKING"->theme.white
                        else->theme.secondary
                    }
                    put(archive,theme.action(this,
                        (if(expanded)"▾ " else "▸ ")+item.title+
                        " · "+item.state+" · "+cached+" chapters",false){
                        bookUi.edit().putBoolean(key,!expanded).apply()
                        render()
                    },7)
                    if(!expanded)continue
                    put(archive,text("Current state: "+item.state,12f,
                        stateColor,true),4)
                    val control=theme.row(this)
                    val sync=Switch(this).apply{
                        text="Sync new chapters"
                        textSize=12f
                        setTextColor(theme.white)
                        isChecked=item.syncEnabled
                        setOnCheckedChangeListener{_,enabled->
                            NovelEpubQueue(this@AsterionHomeActivity).use{
                                it.setSync(item.url,enabled)
                            }
                            if(enabled)NovelEpubService.schedule(this@AsterionHomeActivity)
                        }
                    }
                    control.addView(sync,LinearLayout.LayoutParams(0,-2,1f))
                    control.addView(button("CHECK NEW"){
                        if(publisherCooling){
                            toast("Novel publisher asked for a cooldown; "+
                                "saved chapters resume automatically after "+
                                java.text.DateFormat.getDateTimeInstance()
                                    .format(java.util.Date(item.retryAfter)))
                        }else{
                            val requested=NovelEpubQueue(this).use{
                                it.requestedRefresh(item.url)
                            }
                            if(requested)NovelEpubService.schedule(this)
                            else if(item.state=="WAIT_LOGIN")
                                toast("Reconnect the website account")
                            else toast("Novel already queued or running")
                        }
                    })
                    put(archive,control,4)
                    if(item.lastCheck>0L)
                        put(archive,text("Last successful chapter check: "+
                            java.text.DateFormat.getDateTimeInstance()
                                .format(java.util.Date(item.lastCheck)),
                            11f,theme.secondary),3)
                    if(publisherCooling)
                        put(archive,text("Publisher cooldown until "+
                            java.text.DateFormat.getDateTimeInstance()
                                .format(java.util.Date(item.retryAfter))+
                            " · $cached original chapters cached",
                            11f,theme.secondary),3)
                    else if(!item.error.isNullOrBlank())
                        put(archive,text(item.error.take(160),11f,theme.danger),3)
                    if(item.state=="WAIT_LOGIN")
                        put(archive,button("CONNECT ACCOUNT & RESUME"){
                            startActivity(Intent(this,
                                com.azrael.galleryflow.SiteLoginActivity::class.java)
                                .putExtra(com.azrael.galleryflow.SiteLoginActivity.EXTRA_URL,item.url))
                        },5)
                    if(item.state=="DONE" && item.savedUri!=null)
                        put(archive,button("OPEN EPUB"){
                            runCatching{
                                startActivity(Intent(Intent.ACTION_VIEW).apply{
                                    setDataAndType(Uri.parse(item.savedUri),
                                        "application/epub+zip")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                })
                            }.onFailure{toast("No compatible archive reader found")}
                        },5)
                }
                if(recent.size>3)put(archive,button(
                    if(showAll)"SHOW FEWER DOWNLOADS" else
                        "VIEW ALL "+recent.size+" EPUB DOWNLOADS"){
                    bookUi.edit().putBoolean("all_recent",!showAll).apply()
                    render()
                },8)
                put(body,archive,12)
                val lightNovelOpen=bookUi.getBoolean("light_novels",false)
                put(body,button(if(lightNovelOpen)"HIDE LIGHT NOVEL LIBRARY"
                    else "LIGHT NOVEL LIBRARY · MP4DIRECTS"){
                    bookUi.edit().putBoolean("light_novels",!lightNovelOpen).apply()
                    render()
                },4)
                if(lightNovelOpen)Mp4SeriesPanel.render(this,body){render()}
            }
            else->{
                AsterionComicFollowing.render(this,body){render()}
                DoujinGalleryPanel.render(this,body){render()}
            }
        }
        val showSources=bookUi.getBoolean("sources",false)
        put(body,button(if(showSources)"HIDE WEBSITE SYNC & BACKFILL"
            else "WEBSITES · SYNC & BACKFILL"){
            bookUi.edit().putBoolean("sources",!showSources).apply()
            render()
        },10)
        if(showSources)SourceIndexPanel.render(this,body,
            if(bookMode=="EPUB")"BOOKS" else "COMICS")
    }
    private fun renderTorrents(){
        section("Torrents & Games","Search actual releases, inspect files, then transfer.")
        val choices=listOf("GAMES" to TorrentArea.GAMES,
            "ADULT VIDEO" to TorrentArea.ADULT,"BOOKS" to TorrentArea.BOOKS)
        val line=theme.row(this)
        for((label,area) in choices){
            line.addView(theme.chip(this,label,torrentMode==area){
                torrentMode=area;render()
            },LinearLayout.LayoutParams(0,-2,1f).apply{rightMargin=dp(6)})
        }
        put(body,line,9)
        TorrentSearchUi.render(this,body,torrentMode){render()}
        val showingMods=getSharedPreferences("asterion_extra_categories",MODE_PRIVATE)
            .getBoolean("mods",false)
        put(body,button(if(showingMods)"HIDE GAME MODS"
            else "GAME MODS & PATCHES"){
            getSharedPreferences("asterion_extra_categories",MODE_PRIVATE)
                .edit().putBoolean("mods",!showingMods).apply()
            render()
        },8)
        if(showingMods)ContentVerticalsPanel.render(
            this,body,ContentVerticalsPanel.Group.GAMES){render()}
    }
    private fun renderToonily(){
        section("Comics · Toonily / MangaRead",
            "Archive accessible Toonily or MangaRead chapters into one flat, ordered ZIP.")
        val inputCard=card()
        put(inputCard,text("Full series download",18f,theme.white,true),0)
        put(inputCard,text("Paste a Toonily or mangaread.org manga series URL. Chapter order and decimal chapters are preserved.",
            12f,theme.secondary))
        val input=edit("https://toonily.com/serie/...")
        put(inputCard,input)
        put(inputCard,theme.action(this,"SAVE ALL CHAPTERS AS ZIP",true){
            val url=input.text.toString().trim()
            if(!WebDiscovery.isUrl(url)){toast("Enter a valid series or chapter URL");return@action}
            val slug=runCatching{
                val pieces=URI(url).path.trim('/').split('/')
                if(pieces.firstOrNull() in listOf("serie","series","manga","manhwa"))
                    pieces.getOrNull(1) else pieces.lastOrNull()
            }.getOrNull().orEmpty().ifBlank{"Manhwa series"}
            val added=ChapterQueue(this).use{it.enqueue(url,slug)}
            if(added)ChapterArchives.start(this)
            toast(if(added)"Series ZIP queued" else "Series is already in downloads")
            render()
        })
        put(body,inputCard,12)
        section("Series downloads","Progress and site-specific access errors are shown here.")
        val jobs=ChapterQueue(this).use{it.list().take(25)}
        if(jobs.isEmpty())put(body,text("No manhwa series queued yet.",13f,theme.secondary),10)
        for(job in jobs){
            val c=card()
            put(c,text(job.title,16f,theme.white,true),0)
            put(c,text(job.state.uppercase()+" · "+job.progress+"% · "+
                job.attempts+" attempt(s)",12f,theme.secondary))
            if(!job.error.isNullOrBlank())
                put(c,text(job.error.take(330),12f,theme.danger))
            if(job.state=="error"){
                put(c,button("RETRY ZIP"){
                    ChapterQueue(this).use{it.retry(job.id)}
                    ChapterArchives.start(this)
                    render()
                })
                if(job.error.orEmpty().contains("403") ||
                    job.error.orEmpty().contains("browser verification",true)){
                    put(c,button("OPEN SOURCE BROWSER & RETRY"){
                        pendingChapterRetry=job.id
                        startActivityForResult(
                            Intent(this,com.azrael.galleryflow.SiteLoginActivity::class.java)
                                .putExtra(com.azrael.galleryflow.SiteLoginActivity.EXTRA_URL,job.url),
                            chapterSessionRequest)
                    })
                }
            }
            if(job.state=="done" && !job.savedUri.isNullOrBlank())
                put(c,text("ZIP saved to Downloads / AsterionDownloader / Comics",
                    12f,theme.primary))
            put(body,c,10)
        }
    }
    private fun renderAdd(){
        section("Video tools","Performer search, monitored sources, native torrent downloads and direct video transfers.")
        val byLink=card()
        put(byLink,text("Download a video URL",18f,theme.white,true),0)
        put(byLink,text("Video sites and direct files. Other supported links are routed automatically.",
            12f,theme.secondary))
        val input=edit("Paste a video URL")
        val clip=getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        put(byLink,input)
        put(byLink,theme.action(this,"DOWNLOAD LINK",true){
            submitInput(input.text.toString().trim())
        })
        put(byLink,button("PASTE FROM CLIPBOARD"){
            val value=clip.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            if(value.isNotBlank())input.setText(value) else toast("Clipboard is empty")
        })
        put(byLink,button("SIGN IN TO A VIDEO WEBSITE"){
            val address=input.text.toString().trim()
            if(!com.azrael.galleryflow.SiteSession.validLoginUrl(address)){
                toast("Paste the HTTPS website or video URL first");return@button
            }
            startActivity(Intent(this,com.azrael.galleryflow.SiteLoginActivity::class.java)
                .putExtra(com.azrael.galleryflow.SiteLoginActivity.EXTRA_URL,address))
        })
        put(byLink,text("Signed-in downloads can use the access already available to your account. The app cannot unlock another website's paid content.",12f,theme.secondary))
        put(body,byLink,12)
        GeneralVideoSearch.render(this,body)
        CreatorArchiveUi.render(this,body,ArchiveSection.VIDEOS)

        val general=card()
        put(general,text("VIDEOFLOW · URL AND CUSTOM SOURCE LISTS",17f,theme.white,true))
        put(general,text("For general video downloads, paste a direct video URL or follow a specific channel. Adult provider searches are in Porn & Hentai.",12f,theme.secondary))
        UnifiedVideoFlowFeatures.urlEntry(this,general)
        put(general,button("VIDEO SITE SOURCES"){
            page="Sources";render()
        })
        put(body,general,10)
    }
    private fun renderPorn(){
        section("Porn & Hentai","Adult site libraries, performer tracking, creator video archives and torrent search.")
        WatchPornPanel.render(this,body)
        CreatorArchiveUi.render(this,body,ArchiveSection.VIDEOS)
        TorrentSearchUi.render(this,body,TorrentArea.ADULT){render()}
        val byName=card()
        put(byName,text("Search videos by name",18f,theme.white,true),0)
        put(byName,text("Search anime videos, adult videos or torrent indexes; torrent results can open in a BitTorrent client.",
            12f,theme.secondary))
        val searchPrefs=getSharedPreferences("asterion_video_search",MODE_PRIVATE)
        val query=edit("Creator, title or keywords")
        query.setText(searchPrefs.getString("last_query",""))
        put(byName,query)
        put(byName,text("SEARCH AREA",12f,theme.secondary,true),9)
        val scopes=listOf(
            "Hentai" to VideoSearchArea.HENTAI,
            "Porn" to VideoSearchArea.PORN,
            "Piracy / Darkweb" to VideoSearchArea.PIRACY_DARKWEB
        )
        val selectedArea=searchPrefs.getString("area","PORN").orEmpty()
            .takeIf{it in listOf("HENTAI","PORN","PIRACY_DARKWEB")} ?: "PORN"
        if(selectedArea!=searchPrefs.getString("area",""))
            searchPrefs.edit().putString("area",selectedArea).apply()
        val activeArea=text("Selected: "+scopes.firstOrNull{it.second.name==selectedArea}
            ?.first.orEmpty().ifBlank{"Porn"},12f,theme.primary)
        put(byName,activeArea,3)
        for(group in scopes.chunked(3)){
            val r=theme.row(this)
            group.forEachIndexed { index,pair ->
                val b=button(pair.first) {
                    searchPrefs.edit().putString("area",pair.second.name).apply()
                    activeArea.text="Selected: "+pair.first
                }
                r.addView(b,LinearLayout.LayoutParams(0,-2,1f).apply{
                    if(index>0)leftMargin=dp(5)
                })
            }
            put(byName,r,6)
        }
        val follow=CheckBox(this).apply{
            text="Keep checking for new videos"
            setTextColor(theme.secondary)
            isChecked=false
        }
        put(byName,follow)
        put(byName,theme.action(this,"SEARCH VIDEOS",true){
            val value=query.text.toString().trim()
            if(value.isBlank()){toast("Enter a name or keywords");return@action}
            val area=runCatching{VideoSearchArea.valueOf(
                searchPrefs.getString("area","PORN") ?: "PORN")}
                .getOrDefault(VideoSearchArea.PORN)
            val queryKey=area.name+":"+value
            searchPrefs.edit().putString("last_query",value)
                .remove("last_error").apply()
            if(follow.isChecked)NameWatchDb(this).use{it.add(value)}
            toast("Searching your saved video sources…")
            Thread {
                val outcome=runCatching{KeywordSources.searchDetailed(applicationContext,value,
                    area)}
                outcome.onSuccess { result->
                    SearchResultsDb(applicationContext).use{it.save(queryKey,result.hits)}
                    val failures=result.failures.take(5).joinToString(" | ")
                    searchPrefs.edit().putString("last_error",failures).apply()
                    runOnUiThread{
                        toast("${result.hits.size} matches from ${result.checked} sources")
                        render()
                    }
                }.onFailure{error->
                    searchPrefs.edit().putString("last_error",error.message).apply()
                    runOnUiThread{toast("Search error: ${error.message}");render()}
                }
            }.start()
        })
        put(body,byName,12)

        val lastQuery=searchPrefs.getString("last_query","").orEmpty()
        val queryKey=selectedArea+":"+lastQuery
        val hits=if(lastQuery.isBlank())emptyList() else
            SearchResultsDb(this).use{it.listForQuery(queryKey,60)}
        val sourceErrors=searchPrefs.getString("last_error","").orEmpty()
        if(lastQuery.isNotBlank()){
            section("Results for: "+lastQuery,
                "${hits.size} saved candidates · ranked by match. Results are not completed downloads.")
            if(sourceErrors.isNotBlank())put(body,
                text("Source errors: "+sourceErrors.take(350),12f,theme.danger))
            if(hits.isEmpty())put(body,
                text("No matching videos indexed yet. Check the source errors or search another name.",
                    13f,theme.secondary))
            for(hit in hits.take(25)){
                val c=card()
                val thumbnail=ImageView(this).apply{
                    minimumHeight=dp(124)
                    setBackgroundColor(theme.raised)
                    adjustViewBounds=true
                    layoutParams=LinearLayout.LayoutParams(-1,dp(160))
                }
                put(c,thumbnail,0)
                VideoSearchPreviews.display(this,thumbnail,hit.thumbnail,hit.url)
                put(c,text(hit.title,16f,theme.white,true),8)
                val isIndex=SearchRanking.isIndexPage(hit.url)
                put(c,text(hit.source+" · "+(if(isIndex)"Indexed source page" else "Video result"),
                    12f,theme.primary))
                put(c,text(hit.url.take(120),11f,theme.subdued))
                if(isIndex){
                    put(c,button("OPEN TORRENT SOURCE"){
                        ResourceDownloads.openTorrentSource(this,hit.url)
                    })
                }else if(!hit.queued){
                    put(c,button("DOWNLOAD THIS RESULT"){
                        if(com.asterion.videoflow.HentaiHavenEpisodeSource.isSeries(hit.url)){
                            SelectedVideoRouter.request(this,hit.url,hit.title,"HENTAI")
                            return@button
                        }
                        val added=VideoDb(this).use{
                            it.addVideo(hit.url,hit.title,origin="user")
                        }
                        if(added){
                            SearchResultsDb(this).use{it.markQueued(hit.query,hit.url)}
                            VideoEngine.launch(this,false)
                        }
                        toast(if(added)"Resolving selected original" else "Already in downloads")
                        open("Queue")
                    })
                }else put(c,text("Already added to downloads",12f,theme.primary))
                put(body,c,8)
            }
        }
    }
    private fun submitInput(raw:String){
        val value=raw.trim()
        if(!WebDiscovery.isUrl(value)){
            toast("Enter a valid HTTP(S) link");return
        }
        // A deliberately retired video publisher must NEVER fall through to
        // the generic Gallery path when its VideoSiteProfile is removed.
        if(ProviderRetirement.isRetired(value)){
            toast("Provider removed from Asterion Downloader")
            return
        }
        when(SourceRouter.classify(value)){
            DownloadKind.PIXIV->{
                val id=SourceRouter.pixivArtistId(value)
                if(id==null){toast("Add a Pixiv artist profile URL");return}
                AppDb(this).use{it.addArtist(id)}
                val sync=Intent(this,SyncForegroundService::class.java).apply{
                    action=SyncForegroundService.ACTION_START
                    putExtra(SyncForegroundService.EXTRA_MODE,"BACKFILL")
                    putExtra(SyncForegroundService.EXTRA_TARGET_ARTIST_ID,id)
                }
                startForegroundService(sync)
                toast("Pixiv artist added")
            }
            DownloadKind.X->{
                val ok=XPhotoQueue(this).use{it.addSource(value)}
                if(ok){XPhotoScheduler.ensure(this);XPhotoEngine.start(this)}
                toast(if(ok)"X images queued" else "X account/post already saved")
            }
            DownloadKind.COMIC->{
                val ok=ChapterQueue(this).use{it.enqueue(value,URI(value).path.takeLast(70))}
                if(ok)ChapterArchives.start(this)
                toast(if(ok)"Chapter ZIP queued" else "Archive already in queue")
            }
            DownloadKind.VIDEO->{
                val ok=VideoDb(this).use{it.addVideo(value,value)}
                if(ok)VideoEngine.launch(this,false)
                toast(if(ok)"Video queued" else "Already in video history")
            }
            DownloadKind.GALLERY->{
                toast("Resolving gallery…")
                Thread{
                    val result=runCatching{
                        val adapter=AdapterRegistry.forUrl(value)
                        val entity=adapter.resolveEntity(value)
                        GalleryDb(this).use{it.addEntity(entity)}
                        val service=Intent(this,com.azrael.galleryflow.SyncForegroundService::class.java)
                            .setAction(com.azrael.galleryflow.SyncForegroundService.ACTION_START)
                            .putExtra(com.azrael.galleryflow.SyncForegroundService.EXTRA_MODE,SyncMode.BACKFILL.name)
                            .putExtra(com.azrael.galleryflow.SyncForegroundService.EXTRA_SITE_ID,entity.stableId)
                        startForegroundService(service)
                    }
                    runOnUiThread{toast(if(result.isSuccess)"Gallery queued" else
                        "Gallery error: ${result.exceptionOrNull()?.message}")}
                }.start()
            }
        }
        page="Queue";render()
    }
    private fun renderQueue(){
        section("Downloads","Queued, downloading, completed and failed files in one place.")
        val videos=VideoDb(this).use{db->
            db.listVideos(200).filterNot{ProviderRetirement.isRetired(it.url)}
        }
        val comics=ChapterQueue(this).use{it.list()}
        val xphotos=XPhotoQueue(this).use{it.recent(100)}
        val artists=AppDb(this).use{it.listArtists()}
        val galleries=GalleryDb(this).use{it.listEntities()}
        put(body,text("${videos.count{it.status=="running"||it.status=="queued"}+
            comics.count{it.state=="working"||it.state=="queued"}+
            xphotos.count{it.state=="running"||it.state=="queued"}} pending   •   "+
            "${videos.count{it.status=="error"}+comics.count{it.state=="error"}+xphotos.count{it.state=="error"}} failed",
            14f,theme.primary,true))
        DirectDownloadTracker.render(this,body)
        val actions=theme.row(this)
        actions.addView(button("RETRY VIDEOS"){VideoEngine.launch(this,false)},
            LinearLayout.LayoutParams(0,-2,1f))
        actions.addView(button("RETRY CHAPTERS"){ChapterArchives.start(this)},
            LinearLayout.LayoutParams(0,-2,1f).apply{leftMargin=dp(8)})
        put(body,actions)
        put(body,button("RETRY X IMAGES"){XPhotoEngine.start(this)})
        xphotos.take(35).forEach{photo->
            val c=card()
            put(c,text("X IMAGE · ${photo.state.uppercase()}",13f,theme.primary,true),0)
            put(c,text(photo.photo,11f,theme.secondary))
            if(photo.error!=null)put(c,text(photo.error,11f,theme.danger))
            if(photo.state=="error")put(c,button("RETRY"){
                XPhotoQueue(this).use{it.retry(photo.id)}
                XPhotoEngine.start(this);render()
            })
            if(photo.saved!=null)put(c,button("OPEN"){openFile(photo.saved,"image/*")})
            put(body,c,9)
        }
        videos.take(70).forEach{v->
            val c=card()
            put(c,text("VIDEO  ·  ${v.status.uppercase()}  ·  ${v.progress}%",13f,theme.primary,true),0)
            put(c,text(v.title.take(120),13f))
            if(v.error!=null)put(c,text(v.error.take(150),11f,theme.danger))
            if(v.status=="error")put(c,button("RETRY"){
                VideoDb(this).use{it.retry(v.id)}
                VideoEngine.launch(this,false);render()
            })
            if(v.savedUri!=null)put(c,button("OPEN"){
                openFile(v.savedUri,"video/*")
            })
            put(body,c,9)
        }
        comics.take(70).forEach{v->
            val c=card()
            put(c,text("CHAPTER ZIP  ·  ${v.state.uppercase()}  ·  ${v.progress}%",13f,theme.violet,true),0)
            put(c,text(v.title,13f))
            if(v.error!=null)put(c,text(v.error.take(150),11f,theme.danger))
            if(v.state=="error")put(c,button("RETRY"){
                ChapterQueue(this).use{it.retry(v.id)}
                ChapterArchives.start(this);render()
            })
            if(v.savedUri!=null)put(c,button("OPEN"){openFile(v.savedUri,"application/zip")})
            put(body,c,9)
        }
        put(body,text("${artists.size} Pixiv artists  ·  ${galleries.size} image sources",13f,theme.secondary))
        artists.take(20).forEach{a->put(body,text("PIXIV  ·  ${a.label?:a.userId}  ·  ${a.archiveStatus}",12f))}
        galleries.take(20).forEach{g->put(body,text("IMAGES  ·  ${g.displayName}",12f))}
    }
    private fun openFile(uri:String,mime:String){
        runCatching{startActivity(Intent(Intent.ACTION_VIEW).apply{
            setDataAndType(Uri.parse(uri),mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })}.onFailure{toast("No app is available to open this file")}
    }
    private fun renderLibrary(){
        section("My files","Downloaded images, videos and chapter ZIPs.")
        val projection=arrayOf(MediaStore.Downloads._ID,MediaStore.Downloads.DISPLAY_NAME,
            MediaStore.Downloads.RELATIVE_PATH,MediaStore.Downloads.SIZE)
        runCatching{
            contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,projection,
                null,null,"${MediaStore.Downloads.DATE_ADDED} DESC")?.use{c->
                var count=0
                while(c.moveToNext()&&count<100){
                    val dir=c.getString(2).orEmpty()
                    if(!listOf("VideoFlow","Kuroha","NocturnePixiv","GalleryFlow",
                            "NocturneGallery","AsterionDownloader").any{dir.contains(it,true)})
                        continue
                    val item=card()
                    val name=c.getString(1).orEmpty()
                    val id=c.getLong(0)
                    val uri=ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,id)
                    put(item,text(name,14f,theme.white,true),0)
                    put(item,text("${dir} · ${c.getLong(3)/1024} KB",11f,theme.secondary))
                    put(item,button("OPEN"){
                        openFile(uri.toString(),if(name.endsWith(".zip",true))
                            "application/zip" else if(name.endsWith(".mp4",true))
                            "video/*" else "image/*")
                    })
                    put(body,item,8);count++
                }
                if(count==0)put(body,text("No visible downloaded media yet.",13f,theme.secondary))
            }
        }.onFailure{put(body,text("Library could not be read: ${it.message}",12f,theme.danger))}
    }
    private fun renderSources(){
        section("Monitored sources","Pixiv artists, image sites, video accounts and name searches.")
        put(body,button("SCAN X PHOTOS"){XPhotoEngine.start(this)})
        // The original VideoFlow watch DB and scheduler now live here.
        UnifiedVideoFlowFeatures.sources(this,body){render()}
        NameWatchDb(this).use{db->
            for(w in db.list()){
                val c=card()
                put(c,text("NAME · ${w.name}",14f,theme.white,true),0)
                put(c,text(if(w.source.isBlank())"Internet Archive public search"
                    else w.source,11f,theme.secondary))
                if(w.lastError!=null)put(c,text(w.lastError,11f,theme.danger))
                put(c,button(if(w.enabled)"PAUSE SEARCH" else "ENABLE SEARCH"){
                    db.setEnabled(w.id,!w.enabled);render()
                })
                put(body,c,9)
            }
        }
        val discoveries=SearchResultsDb(this).use{it.list(60)}
        if(discoveries.isNotEmpty()){
            put(body,text("SEARCH RESULTS",17f,theme.white,true),21)
            put(body,text("Candidates include original source URLs. A result is not a completed download.",12f,theme.secondary))
            for(hit in discoveries){
                val c=card()
                put(c,text(hit.title,14f,theme.white,true),0)
                put(c,text("${hit.source} · ${hit.query} · relevance ${hit.score}",
                    11f,theme.secondary))
                put(c,text(hit.url,11f,theme.subdued))
                if(!hit.queued)put(c,button("QUEUE THIS VIDEO"){
                    val added=VideoDb(this).use{it.addVideo(hit.url,hit.title)}
                    if(added){
                        SearchResultsDb(this).use{it.markQueued(hit.query,hit.url)}
                        VideoEngine.launch(this,false)
                    }
                    toast(if(added)"Video queued" else "Already in video download history")
                    render()
                })
                put(body,c,9)
            }
        }
    }
    private fun renderSettings(){
        section("Settings","Appearance, downloads, privacy and source controls.")
        AsterionInAppUpdater.render(this,body){render()}
        AsterionPeerTrust.render(this,body)
        val appearance=getSharedPreferences("asterion_display",MODE_PRIVATE)
        val visual=card()
        put(visual,text("DISPLAY & NAVIGATION",16f,theme.white,true),0)
        fun appearanceSwitch(label:String,key:String,default:Boolean){
            val switch=Switch(this).apply{
                text=label
                textSize=13f
                setTextColor(theme.white)
                isChecked=appearance.getBoolean(key,default)
                setOnCheckedChangeListener{_,value->
                    appearance.edit().putBoolean(key,value).apply()
                    render()
                }
            }
            put(visual,switch,8)
        }
        appearanceSwitch("Compact cards (less scrolling)","compact",true)
        appearanceSwitch("Show image and video previews","previews",true)
        appearanceSwitch("Larger preview covers","large_covers",false)
        val start=appearance.getString("start_page","Home").orEmpty()
        put(visual,button("START PAGE: "+when(start){
            "Queue"->"Downloads";"Search"->"Search";else->"Home"
        }){
            val choices=arrayOf("Home","Search","Downloads")
            val keys=arrayOf("Home","Search","Queue")
            AlertDialog.Builder(this).setTitle("Open Asterion on")
                .setSingleChoiceItems(choices,keys.indexOf(start).coerceAtLeast(0)){dialog,index->
                    appearance.edit().putString("start_page",keys[index]).apply()
                    dialog.dismiss();render()
                }.setNegativeButton("Cancel",null).show()
        },9)
        put(body,visual,10)
        // Owner-only, signed two-sided authorization. No Control access until
        // expressly enabled here AND independently approved in Control.
        val diagnostics=card()
        put(diagnostics,text("Asterion Control diagnostics",15f,theme.white,true),0)
        val enabled=AsterionControlDiagnosticsProvider.approved(this)
        put(diagnostics,text(if(enabled)
            "Authorized: Control may inspect read-only failures, job queues, worker stages and verified bytes."
            else "Disabled: no other app may inspect your Downloader engine. No media or credentials are exported.",
            11f,theme.secondary),6)
        put(diagnostics,button(if(enabled)"REVOKE CONTROL DIAGNOSTICS" else "AUTHORIZE CONTROL DIAGNOSTICS"){
            if(enabled){
                AlertDialog.Builder(this).setTitle("Revoke Control diagnostics?")
                    .setMessage("All future cross-app requests will be denied. Downloads and saved files remain untouched.")
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton("Revoke"){_,_->
                        runCatching{AsterionControlDiagnosticsProvider.authorizeLocally(this,false)}
                            .onSuccess{toast("Control diagnostic access revoked");render()}
                            .onFailure{toast("Authorization change failed: "+it.javaClass.simpleName)}
                    }.show()
            }else{
                AlertDialog.Builder(this).setTitle("Authorize Asterion Control?")
                    .setMessage("Pin the installed Control application's current signing certificate. Only its authenticated, approved requests may read sanitized crash, queue and worker diagnostics. No URLs, cookies, media files, private keys or download commands are exposed. You must separately approve Downloader in Control.")
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton("Authorize"){_,_->
                        runCatching{AsterionControlDiagnosticsProvider.authorizeLocally(this,true)}
                            .onSuccess{toast("Read-only diagnostics authorized for installed Control signer");render()}
                            .onFailure{toast("Control authorization unavailable: "+it.javaClass.simpleName)}
                    }.show()
            }
        },9)
        put(body,diagnostics,12)
        section("Storage & cloud backup","Local saved files and confirmed cloud inventory.")
        RounderDispatch.render(this,body)
        val inventory=card()
        put(inventory,text("ROUNDER INVENTORY",14f,theme.white,true),0)
        val tree=RounderTreeScanner.status(this)
        put(inventory,text("${tree.files} indexed files · ${tree.pendingDirectories} folders remaining"+
            (tree.lastError?.let{" · "+it}?:""),12f,theme.secondary),6)
        put(inventory,button("CONNECT ROUNDER COLLECTION FOLDER"){
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply{
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            },5221)
        },8)
        put(inventory,button("IMPORT VERIFIED ROUNDER INVENTORY"){
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
                type="application/json"
                addCategory(Intent.CATEGORY_OPENABLE)
            },5220)
        },6)
        put(body,inventory,10)
        // Every original VideoFlow configuration, diagnostic and session
        // command is available in Asterion. Competing legacy MainActivities
        // remain internally compiled only for data/engine compatibility.
        UnifiedVideoFlowFeatures.settings(this,body)
        put(body,text("Cloud uploads are not marked verified without confirmation from the destination. Originals are retained.",12f,theme.secondary))
    }
}
