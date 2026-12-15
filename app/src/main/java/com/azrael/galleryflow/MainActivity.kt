package com.azrael.galleryflow

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import com.asterion.nexus.NexusViewRoles
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.util.Size
import java.util.concurrent.Executors
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import android.view.View
import com.azrael.pixivdumpsync.NocturneDesign
import com.azrael.pixivdumpsync.SiteControls

class MainActivity : Activity() {
    private var siteFilter: String? = null
    private val thumbnailPool=java.util.concurrent.ThreadPoolExecutor(2,2,0L,java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.ArrayBlockingQueue<Runnable>(PAGE),java.util.concurrent.ThreadPoolExecutor.DiscardPolicy())
    private val catalogPool=Executors.newSingleThreadExecutor()
    private var siteSource:String?=null
    private var shownRegistration:SourceEntity?=null
    private var sourceKey:GalleryDb.DirectoryKey?=null
    private var sourceFilter=""
    private var seek:GalleryDb.GallerySeek?=null
    @Volatile private var revision=0L
    private var validating=false
    private var pageOffset=0
    private var libraryOffset=0
    private var directoryOffset=0
    private var draft=""
    private var entered=false
    private var pause:TextView?=null
    private var visibleToggle:Pair<String,Boolean>?=null
    private var stop:TextView?=null
    private lateinit var addressInput: EditText
    private var requestedSiteLayout: String = "auto"
    private lateinit var status: TextView
    private val handler = Handler(Looper.getMainLooper())

    private val poll = object : Runnable {
        override fun run() {
            val (snapshot,address) = SyncControl.notice()
            if(page==Page.TRANSFERS){
                status.text=snapshot.message
                pause?.text=if(snapshot.paused)"Resume" else "Pause"
                val visible=if(snapshot.running&&!snapshot.stopping)View.VISIBLE else View.GONE
                pause?.visibility=visible
                visibleToggle=address?.let{ it to snapshot.paused }
                stop?.visibility=visible
            }
            handler.postDelayed(this, 500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = NocturneDesign.background
        window.navigationBarColor = NocturneDesign.background
        if(savedInstanceState!=null){
            page=Page.entries.firstOrNull{it.name==savedInstanceState.getString("page")}?:Page.LIBRARY
            siteFilter=savedInstanceState.getString("site")
            siteSource=savedInstanceState.getString("provider")
            requestedSiteLayout=savedInstanceState.getString("layout")?:"auto"
            sourceFilter=savedInstanceState.getString("websites").orEmpty().take(180)
            savedInstanceState.getString("web_key_id")?.let{id->
                sourceKey=GalleryDb.DirectoryKey(savedInstanceState.getString("web_key_name").orEmpty(),
                    savedInstanceState.getString("web_key_source").orEmpty(),id,savedInstanceState.getBoolean("web_key_previous"))
            }
            pageOffset=savedInstanceState.getInt("scroll")
            directoryOffset=savedInstanceState.getInt("directory")
            libraryOffset=savedInstanceState.getInt("library")
            draft=savedInstanceState.getString("address").orEmpty()
            savedInstanceState.getString("album")?.let{
                seek=GalleryDb.GallerySeek(savedInstanceState.getLong("stamp"),it,savedInstanceState.getBoolean("newer"))
            }
        }else{
            siteFilter=intent.getStringExtra(EXTRA_SITE_ID)
            siteSource=intent.getStringExtra(EXTRA_SITE_SOURCE)
            if(intent.getBooleanExtra(EXTRA_ADD_SITE,false))page=Page.DISCOVER
        }
        NexusViewRoles.install(this,buildUi())
        if(page==Page.DISCOVER&&savedInstanceState==null)addressInput.requestFocus()
        requestNotificationPermission()
        Scheduler.ensure(this)
    }

    override fun onResume() {
        super.onResume()
        if(entered&&page==Page.LIBRARY){
            pageOffset=scroller.scrollY
            renderEntities()
        }
        entered=true
        handler.removeCallbacks(poll)
        handler.post(poll)
    }

    override fun onDestroy() {
        revision++
        catalogPool.shutdownNow()
        thumbnailPool.shutdownNow()
        super.onDestroy()
    }

    override fun onPause() {
        handler.removeCallbacks(poll)
        super.onPause()
    }

    private enum class Page { LIBRARY, DISCOVER, TRANSFERS, SETTINGS }
    private var page = Page.LIBRARY
    private lateinit var panel: LinearLayout
    private lateinit var scroller: ScrollView
    private val ui get() = NocturneDesign

    override fun onSaveInstanceState(state:Bundle){
        super.onSaveInstanceState(state)
        state.putString("page",page.name)
        state.putString("site",siteFilter)
        state.putString("provider",siteSource)
        state.putString("layout",requestedSiteLayout)
        state.putInt("scroll",scroller.scrollY)
        state.putInt("directory",directoryOffset)
        state.putInt("library",libraryOffset)
        if(sourceFilter.none{it in "?#@"})state.putString("websites",sourceFilter)
        sourceKey?.takeIf{sourceFilter.none{it in "?#@"}&&it.name.length<=512&&it.id.length<=512&&
            it.name.none{ch->ch in "?#@"}&&it.id.none{ch->ch in "?#@"}}?.let{key->
            state.putString("web_key_id",key.id);state.putString("web_key_source",key.source)
            state.putString("web_key_name",key.name);state.putBoolean("web_key_previous",key.previous)
        }
        seek?.let{state.putString("album",it.id);state.putLong("stamp",it.stamp);state.putBoolean("newer",it.newer)}
        val pending=if(page==Page.DISCOVER)addressInput.text.toString() else draft
        // Signed URLs and account fragments are not retained in Android view state.
        if(pending.length<=2048&&pending.none{it=='?'||it=='#'||it=='@'})state.putString("address",pending)
    }

    override fun onBackPressed(){
        when{
            page!=Page.LIBRARY->go(Page.LIBRARY)
            siteFilter!=null->directory()
            else->super.onBackPressed()
        }
    }

    private fun buildUi():ScrollView {
        scroller=ScrollView(this).apply {setBackgroundColor(ui.background)}
        panel=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(16),dp(8),dp(16),dp(24))
        }
        scroller.addView(panel)
        status=ui.text(this,"Idle",13f,ui.primary)
        renderCurrent()
        return scroller
    }

    private fun go(next:Page){
        if(page==Page.DISCOVER)draft=addressInput.text.toString()
        if(page==Page.LIBRARY)libraryOffset=scroller.scrollY
        pageOffset=if(next==Page.LIBRARY)libraryOffset else 0
        page=next
        renderCurrent()
    }

    private fun directory(){
        siteFilter=null;siteSource=null;shownRegistration=null;seek=null
        page=Page.LIBRARY;pageOffset=directoryOffset
        renderCurrent()
    }

    private fun renderCurrent(){
        if(!::panel.isInitialized)return
        revision++
        thumbnailPool.queue.clear()
        pause=null;stop=null
        panel.removeAllViews()
        when(page){
            Page.LIBRARY->renderLibrary()
            Page.DISCOVER->renderDiscover()
            Page.TRANSFERS->renderTransfers()
            Page.SETTINGS->renderSettings()
        }
        if(page!=Page.LIBRARY)restoreScroll(revision)
    }

    private fun restoreScroll(version:Long){
        val offset=pageOffset
        scroller.post {if(version==revision)scroller.scrollTo(0,offset)}
    }

    private fun pageActions(anchor:View){
        val menu=android.widget.PopupMenu(this,anchor,Gravity.END)
        for((route,label) in listOf(Page.LIBRARY to (if(siteFilter!=null)"Current website" else "Saved websites"),
            Page.DISCOVER to "Add a website",Page.TRANSFERS to "Gallery sync",Page.SETTINGS to "Settings")){
            if(page!=route)menu.menu.add(label).setOnMenuItemClickListener{go(route);true}
        }
        if(siteFilter!=null)menu.menu.add("All websites").setOnMenuItemClickListener{directory();true}
        else if(page==Page.LIBRARY)for(enable in listOf(true,false)){
            val label=if(enable)"Enable all sources" else "Disable all sources"
            menu.menu.add(label).setOnMenuItemClickListener{
                AlertDialog.Builder(this).setTitle("$label?")
                    .setMessage("This changes bulk selection and live eligibility for every saved website. Separate website permissions and global scheduling still apply. Existing files are untouched.")
                    .setNegativeButton("Cancel",null).setPositiveButton(label){_,_->
                        runCatching{
                            GalleryDb(this).use{db->
                                val target=db.writableDatabase
                                target.beginTransaction()
                                try{db.setAllSelected(enable);db.setAllLiveEnabled(enable);target.setTransactionSuccessful()}
                                finally{target.endTransaction()}
                            }
                        }.onFailure{Toast.makeText(this,"Could not update all websites",Toast.LENGTH_LONG).show()}
                        pageOffset=scroller.scrollY;renderCurrent()
                    }.show()
                true
            }
        }
        menu.show()
    }

    /** In-flow section title; no permanent donor header, path or bottom tabs. */
    private fun heading(title:String,description:String){
        val row=ui.row(this)
        row.addView(ui.text(this,title,20f,ui.white,true).apply{isAccessibilityHeading=true},LinearLayout.LayoutParams(0,-2,1f))
        row.addView(ui.action(this,"More"){pageActions(row)}.apply{contentDescription="Gallery source options"})
        panel.addView(row)
        if(description.isNotBlank())panel.addView(ui.text(this,description,13f,ui.secondary),ui.lp(this,0,14))
    }

    private fun section(title: String, extra: String = "") {
        val row = ui.row(this@MainActivity)
        row.addView(ui.text(this@MainActivity, title, 18f, ui.white, true),
            LinearLayout.LayoutParams(0, -2, 1f))
        if (extra.isNotBlank()) row.addView(ui.text(this@MainActivity, extra, 12f, ui.subdued))
        panel.addView(row, ui.lp(this@MainActivity, 25, 12))
    }

    private fun message(title: String, detail: String): LinearLayout =
        ui.card(this@MainActivity).apply {
            addView(ui.text(this@MainActivity, title, 18f, ui.white, true))
            addView(ui.text(this@MainActivity, detail, 13f, ui.secondary),
                ui.lp(this@MainActivity, 7))
        }

    private fun buttonPair(a: String, b: String, fa: () -> Unit, fb: () -> Unit) =
        ui.weighted(this@MainActivity, ui.action(this@MainActivity, a, true, fa), ui.action(this@MainActivity, b, false, fb))

    private fun switched(title: String, initial: Boolean,
                         onChange: (Boolean) -> Unit): LinearLayout =
        ui.row(this@MainActivity).apply {
            addView(ui.text(this@MainActivity, title, 14f, ui.white),
                LinearLayout.LayoutParams(0, -2, 1f))
            addView(Switch(this@MainActivity).apply {
                isChecked = initial
                contentDescription=title
                minHeight=dp(48);minWidth=dp(48)
                thumbTintList = android.content.res.ColorStateList.valueOf(ui.primary)
                var restoring=false
                setOnCheckedChangeListener { _, value ->
                    if(!restoring)try{onChange(value)}catch(_:Exception){
                        restoring=true;isChecked=!value;restoring=false
                        Toast.makeText(this@MainActivity,"This selection could not be retained for the source.",Toast.LENGTH_LONG).show()
                    }
                }
            })
        }

    private data class Snapshot(val directory:GalleryDb.DirectoryPage?,val selected:EntityRecord?,
        val cards:List<GalleryDb.GalleryCard>,val retries:Int)

    private fun renderLibrary(){
        val version=revision
        shownRegistration=null
        val chosen=siteFilter;val provider=siteSource;val boundary=seek
        val filter=sourceFilter;val key=sourceKey
        panel.addView(ui.text(this,"Reading saved websites…",14f,ui.secondary),ui.lp(this,12))
        catalogPool.execute{
            if(version!=revision)return@execute
            val result=runCatching{GalleryDb(applicationContext).use{db->
                db.seedCatalogOnce(applicationContext)
                val exact=chosen?.let{id->db.registrations(id,provider).singleOrNull()}
                if(chosen==null)Snapshot(db.directoryPage(filter,key,PAGE,ui.showPreviews(applicationContext)),null,emptyList(),0)
                else if(exact==null)Snapshot(null,null,emptyList(),0)
                else Snapshot(null,exact,db.galleryCards(exact.entityId,PAGE+1,exact.source,boundary),
                    db.retryCount(exact.source,exact.entityId))
            }}
            runOnUiThread{
                if(isFinishing||isDestroyed||version!=revision)return@runOnUiThread
                panel.removeAllViews()
                result.onSuccess { data->
                    val entity=data.selected
                    when{
                        entity!=null->{siteSource=entity.source.wireName;renderDetail(entity,data)}
                        chosen!=null->{
                            panel.addView(message("Website unavailable","The original source was removed or cannot be uniquely identified."))
                            panel.addView(ui.action(this,"All websites"){directory()})
                        }
                        else->renderDirectory(checkNotNull(data.directory))
                    }
                }.onFailure{
                    panel.addView(message("Saved websites unavailable","Could not read the local archive. No sources were changed."))
                    panel.addView(ui.action(this,"Retry"){renderCurrent()})
                }
                restoreScroll(version)
            }
        }
    }

    private fun renderDirectory(directory:GalleryDb.DirectoryPage){
        val entities=directory.rows
        heading("Saved websites",if(entities.isEmpty())"" else
            "${entities.size} here · ${entities.count{it.selected}} selected for bulk sync on this page")
        panel.addView(buttonPair("Add a website","Gallery sync",{go(Page.DISCOVER)},{go(Page.TRANSFERS)}),ui.lp(this,0,10))
        fun page(cursor:EntityRecord?,previous:Boolean=false){
            sourceKey=cursor?.let{GalleryDb.DirectoryKey(it.displayName,it.source.wireName,it.entityId,previous)}
            pageOffset=0;directoryOffset=0;renderCurrent()
        }
        val find=EditText(this).apply{
            setSingleLine(true);setTextColor(ui.white);setHintTextColor(ui.secondary)
            hint="Search saved names and websites";isSaveEnabled=false;minHeight=dp(48)
            filters=arrayOf(android.text.InputFilter.LengthFilter(180))
            setText(sourceFilter)
            imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener{_,action,_->
                if(action==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH){
                    sourceFilter=text.toString().trim();page(null);true
                }else false
            }
        }
        panel.addView(find,ui.lp(this,0,8))
        panel.addView(buttonPair("Find","All websites",{sourceFilter=find.text.toString().trim();page(null)},
            {sourceFilter="";page(null)}),ui.lp(this,0,8))
        if(entities.isEmpty()){
            panel.addView(when{
                sourceKey!=null->message("List changed","Use All websites to return to the beginning.")
                sourceFilter.isNotBlank()->message("No matching websites","Try a shorter name or another domain.")
                else->message("No websites yet","Add a creator page, image site or individual gallery.")
            })
            return
        }
        if(directory.previous)panel.addView(ui.action(this,"Previous websites"){page(entities.first(),true)})
        entities.forEach { entity ->
            val domain = runCatching {
                java.net.URI(entity.canonicalUrl).host.orEmpty().removePrefix("www.")
            }.getOrDefault(entity.source.wireName)
            val tile = ui.row(this@MainActivity).apply {
                setPadding(dp(15), dp(16), dp(15), dp(16))
                background = ui.touch(this@MainActivity, ui.surface, 19)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    directoryOffset=scroller.scrollY
                    siteFilter=entity.entityId;siteSource=entity.source.wireName
                    seek=null;pageOffset=0;renderCurrent()
                }
            }
            directory.covers[entity.source to entity.entityId]?.let{cover->
                val thumb=ImageView(this).apply{
                    scaleType=ImageView.ScaleType.CENTER_CROP
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    clipToOutline=true;visibility=View.GONE
                    background=ui.shape(this@MainActivity,ui.soft,9)
                }
                tile.addView(thumb,LinearLayout.LayoutParams(dp(62),dp(74)))
                val version=revision
                thumbnailPool.execute{
                    val image=runCatching{
                        val uri=Uri.parse(cover)
                        check(uri.scheme=="content"&&uri.authority==android.provider.MediaStore.AUTHORITY)
                        if(ui.showPreviews(applicationContext))contentResolver.loadThumbnail(uri,Size(168,202),null)else null
                    }.getOrNull()
                    if(image!=null)runOnUiThread{
                        if(!isFinishing&&!isDestroyed&&version==revision&&thumb.isAttachedToWindow&&ui.showPreviews(this)){
                            thumb.setImageBitmap(image);thumb.visibility=View.VISIBLE
                        }
                    }
                }
            }
            val content = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, dp(6), 0)
            }
            content.addView(ui.text(this@MainActivity, entity.displayName, 16f, ui.white, true).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            content.addView(ui.text(this@MainActivity,
                if (!entity.lastError.isNullOrBlank()) "Check connection"
                else if (entity.selected&&entity.liveEnabled&&Prefs.autoSync(this@MainActivity)&&
                    SiteControls.sync(this@MainActivity,entity.canonicalUrl)) domain+" · Automatic checks"
                else domain+" · Manual checks",
                12f, if (!entity.lastError.isNullOrBlank()) ui.danger else ui.secondary))
            tile.addView(content, LinearLayout.LayoutParams(0, -2, 1f))
            tile.addView(ui.text(this@MainActivity, "›", 27f, ui.primary))
            panel.addView(tile, ui.lp(this@MainActivity, 0, 10))
        }
        if(directory.next)panel.addView(ui.action(this,"Next websites"){page(entities.last())})
        val totals=ui.action(this,"Count all registered websites"){}
        totals.setOnClickListener{
            val version=revision
            totals.isEnabled=false;totals.text="Counting registered websites…"
            catalogPool.execute{
                val count=runCatching{GalleryDb(applicationContext).use{it.directoryTotals()}}.getOrNull()
                runOnUiThread{
                    if(!isFinishing&&!isDestroyed&&version==revision&&totals.isAttachedToWindow){
                        totals.isEnabled=true
                        totals.text=if(count==null)"Count unavailable · Retry"
                            else "${count.first} registered · ${count.second} selected overall"
                    }
                }
            }
        }
        panel.addView(totals,ui.lp(this,6))
    }

    private fun renderDetail(entity:EntityRecord,data:Snapshot){
        shownRegistration=GalleryRequestScope.saved(entity)
        val domain = runCatching { java.net.URI(entity.canonicalUrl).host.orEmpty() }
            .getOrDefault(entity.source.wireName)
        heading(entity.displayName, domain)
        val card = ui.card(this@MainActivity, 21)
        card.addView(buttonPair("Sync now", "Backfill",
            { startSync(SyncMode.LIVE) }, { startSync(SyncMode.BACKFILL) }))
        card.addView(ui.action(this@MainActivity, "Block tags for this website") {
            showSiteExcludedTagsDialog(GalleryRequestScope.saved(entity))
        }, ui.lp(this@MainActivity, 10))
        card.addView(switched("Include in bulk sync", entity.selected) {
            GalleryDb(this).use { db -> db.setSelected(entity.source, entity.entityId, it) }
        }, ui.lp(this@MainActivity, 14))
        card.addView(switched("Check new posts automatically",entity.liveEnabled&&SiteControls.sync(this,entity.canonicalUrl)) { enabled->
            val before=SiteControls.sync(this,entity.canonicalUrl)
            SiteControls.setSync(this,entity.canonicalUrl,enabled)
            try{
                GalleryDb(this).use { db -> db.setLiveEnabled(entity.source,entity.entityId,enabled) }
            }catch(failure:Exception){
                SiteControls.setSync(this,entity.canonicalUrl,before)
                throw failure
            }
        },ui.lp(this,6))
        card.addView(switched("Include in bulk backfill",SiteControls.backfill(this,entity.canonicalUrl)){ enabled->
            SiteControls.setBackfill(this,entity.canonicalUrl,enabled)
        },ui.lp(this,6))
        card.addView(ui.text(this,
            if(Prefs.autoSync(this))"Only selected sites take part in bulk checks. Sync now and Backfill above apply to this site only."
            else "Automatic checks are off in Gallery sync. You can still sync this website manually.",
            13f,ui.secondary),ui.lp(this,6))
        if (!entity.lastError.isNullOrBlank())
            card.addView(ui.text(this@MainActivity, "Last issue: " + entity.lastError, 12f, ui.danger),
                ui.lp(this@MainActivity, 11))
        card.addView(ui.action(this@MainActivity, "Remove website from library") {
            AlertDialog.Builder(this)
                .setTitle("Remove this website?")
                .setMessage("This stops tracking the website and hides it from Kyora. Existing downloaded files will not be deleted. You can add the URL again later.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Remove") { _, _ ->
                    runCatching{GalleryDb(this).use{it.archiveEntity(entity.source,entity.entityId)}}
                        .onSuccess{directory()}
                        .onFailure{Toast.makeText(this,"Could not remove this website",Toast.LENGTH_SHORT).show()}
                }.show()
        }, ui.lp(this@MainActivity, 12))
        panel.addView(card)
        if(data.retries>0)panel.addView(message("Incomplete galleries · "+data.retries,
            "Backfill retries earlier albums without deleting saved copies."),ui.lp(this,11))
        val newer=seek?.newer==true
        val adjacent=data.cards.take(PAGE)
        val galleries=if(newer)adjacent.asReversed() else adjacent
        section("Gallery history")
        if(galleries.isEmpty()){
            if(seek!=null)panel.addView(ui.action(this,"Return to latest galleries"){seek=null;pageOffset=0;renderCurrent()})
            else panel.addView(message("No albums recorded","Backfill older posts or check for new galleries."))
            return
        }
        fun turn(cursor:GalleryDb.GalleryCard,towardsNewer:Boolean){
            seek=GalleryDb.GallerySeek(cursor.retrievedAt,cursor.galleryId,towardsNewer)
            pageOffset=card.bottom+panel.paddingTop;renderCurrent()
        }
        if((newer&&data.cards.size>PAGE)||(!newer&&seek!=null))
            panel.addView(ui.action(this,"Newer galleries"){turn(galleries.first(),true)})
        val hosted=revision
        galleries.forEach { gallery ->
            val tile = ui.row(this@MainActivity).apply {
                setPadding(dp(10), dp(10), dp(12), dp(10))
                background = ui.touch(this@MainActivity, ui.surface, 18)
                isClickable = true
                isFocusable = true
            }
            val thumb = ImageView(this).apply {
                visibility=View.GONE
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = ui.shape(this@MainActivity, ui.raised, 12)
            }
            tile.addView(thumb, LinearLayout.LayoutParams(dp(84), dp(84)))
            val words = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            words.addView(ui.text(this@MainActivity, gallery.title, 15f, ui.white, true).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            words.addView(ui.text(this@MainActivity, gallery.count.toString() + " images · " +
                gallery.state, 12f, ui.secondary), ui.lp(this@MainActivity, 7))
            tile.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
            tile.setOnClickListener {
                startActivity(Intent(this, GalleryDetailActivity::class.java)
                    .putExtra(GalleryDetailActivity.EXTRA_GALLERY_ID, gallery.galleryId)
                    .putExtra(GalleryDetailActivity.EXTRA_SOURCE, gallery.source.wireName)
                    .putExtra(GalleryDetailActivity.EXTRA_TITLE, gallery.title))
            }
            panel.addView(tile, ui.lp(this@MainActivity, 0, 9))
            gallery.firstUri?.takeIf{ui.showPreviews(this)}?.let { url ->
                thumbnailPool.execute {
                    val bmp = runCatching {
                        contentResolver.loadThumbnail(Uri.parse(url), Size(220, 220), null)
                    }.getOrNull()
                    if (bmp != null) runOnUiThread {
                        if(!isFinishing&&!isDestroyed&&hosted==revision&&thumb.parent!=null){
                            thumb.setImageBitmap(bmp);thumb.visibility=View.VISIBLE
                        }
                    }
                }
            }
        }
        if((!newer&&data.cards.size>PAGE)||newer)
            panel.addView(ui.action(this,"Older galleries"){turn(galleries.last(),false)})
    }

    private fun renderDiscover() {
        heading("Add a website", "Add cosplay galleries or other image websites whenever you choose.")
        val entry = ui.card(this@MainActivity, 20)
        entry.addView(ui.eyebrow(this@MainActivity, "WEBSITE OR ALBUM URL"))
        addressInput = EditText(this).apply {
            hint="Website or album URL"
            setText(draft);setSelection(text.length)
            isSaveEnabled=false
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            textSize = 14f
            setTextColor(ui.white)
            setHintTextColor(ui.subdued)
            background = ui.shape(this@MainActivity, ui.background, 15)
            setPadding(dp(14), 0, dp(14), 0)
        }
        addressInput.minHeight=dp(54)
        entry.addView(addressInput, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(14)
        })
        entry.addView(ui.text(this@MainActivity,
            "Website structure", 14f, ui.secondary), ui.lp(this@MainActivity, 12, 7))
        val layoutChoices = android.widget.RadioGroup(this).apply {
            val stacked=resources.configuration.fontScale>=1.2f||resources.configuration.screenWidthDp<408
            orientation=if(stacked)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            for ((title, mode) in listOf("Auto" to "auto", "Gallery" to "gallery_only", "Albums" to "site")) {
                val choice = android.widget.RadioButton(this@MainActivity).apply {
                    id = View.generateViewId()
                    text = title
                    textSize = 13f
                    setTextColor(ui.white)
                    buttonTintList = android.content.res.ColorStateList.valueOf(ui.primary)
                    isChecked = requestedSiteLayout == mode
                    setOnClickListener { requestedSiteLayout = mode }
                }
                choice.minHeight=dp(48)
                addView(choice,if(stacked)LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f))
            }
        }
        entry.addView(layoutChoices, ui.lp(this@MainActivity, 5, 2))
        entry.addView(ui.text(this@MainActivity,"New sites and restored archived sites start paused. Existing choices stay unchanged.",
            13f,ui.secondary),ui.lp(this@MainActivity,10))
        entry.addView(ui.action(this@MainActivity, "Check and save website", true) {
            addSite()
        }, ui.lp(this@MainActivity, 12))
        panel.addView(entry)

        panel.addView(ui.text(this,
            "Auto detects the page structure. Choose Gallery for a flat image feed or Albums for a site containing multiple galleries.",
            13f,ui.secondary),ui.lp(this,12))
    }

    private fun addSite() {
        if (!::addressInput.isInitialized) return
        val raw = addressInput.text.toString().trim()
        if (raw.isBlank()) {
            Toast.makeText(this, "Enter a website or gallery URL.", Toast.LENGTH_SHORT).show()
            return
        }
        val version=revision
        Toast.makeText(this, "Checking source…", Toast.LENGTH_SHORT).show()
        val layout = requestedSiteLayout
        Thread {
            val result = runCatching {
                val adapter = AdapterRegistry.forUrl(raw)
                if (!adapter.enabled) throw AdapterException(adapter.statusLabel)
                adapter.resolveEntity(raw).let { discovered ->
                    // Keep each canonical site-specific adapter's own source semantics.
                    // The saved kind controls GenericSiteAdapter enumeration on future syncs.
                    val configured = if (adapter.source == SourceId.GENERIC)
                        discovered.copy(kind = if (layout == "auto") discovered.kind else layout)
                    else discovered
                    val requested=if("://" in raw)raw else "https://"+raw
                    check(GalleryRequestScope.sameSelection(requested,configured)){
                        "This address would save a different page. Open the exact website or gallery instead."
                    }
                    check(revision==version&&!isFinishing&&!isDestroyed){"Website selection changed"}
                    GalleryDb(this).use { db -> db.ensureManualEntity(configured,restoreSaved=true) }
                    configured
                }
            }
            runOnUiThread {
                if(isFinishing||isDestroyed||revision!=version)return@runOnUiThread
                result.onSuccess {
                    siteFilter=it.stableId;siteSource=it.source.wireName
                    addressInput.setText("");libraryOffset=0;seek=null
                    go(Page.LIBRARY)
                }.onFailure {
                    Toast.makeText(this, it.message ?: "Cannot add website",
                        Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun renderTransfers() {
        heading("Gallery sync", "Download new galleries and monitor scheduled checks.")
        val hero = ui.card(this@MainActivity, 21)
        status = ui.text(this@MainActivity,
            SyncControl.snapshot().message,
            13f, ui.primary)
        hero.addView(status, ui.lp(this@MainActivity, 9, 15))
        hero.addView(ui.text(this@MainActivity, if (siteFilter == null)
            "Scope: selected websites" else "Scope: current website",
            12f, ui.violet), ui.lp(this@MainActivity, 0, 15))
        hero.addView(buttonPair("Sync now", "Backfill",
            { startSync(SyncMode.LIVE) }, { startSync(SyncMode.BACKFILL) }))
        hero.addView(ui.weighted(this@MainActivity,
            ui.action(this@MainActivity, "Pause") {
                val (address,paused)=visibleToggle?:return@action
                val action=if(paused)SyncForegroundService.ACTION_RESUME else SyncForegroundService.ACTION_PAUSE
                runCatching{startService(Intent(this@MainActivity,SyncForegroundService::class.java)
                    .setAction(action).setData(android.net.Uri.parse(address)))}
                    .onFailure{Toast.makeText(this@MainActivity,"Could not reach this sync. Try again.",Toast.LENGTH_LONG).show()}
            }.also{pause=it;it.visibility=View.GONE},
            ui.action(this@MainActivity, "Stop gallery sync") {
                val address=visibleToggle?.first?:return@action
                fun submit(action:String){
                    if(SyncControl.notice().second!=address){
                        Toast.makeText(this@MainActivity,"The gallery run changed. Check again.",Toast.LENGTH_LONG).show()
                        return
                    }
                    runCatching{startService(Intent(this@MainActivity,SyncForegroundService::class.java)
                        .setAction(action).setData(android.net.Uri.parse(address)))}
                        .onFailure{Toast.makeText(this@MainActivity,"Could not reach this sync. Try again.",Toast.LENGTH_LONG).show()}
                }
                AlertDialog.Builder(this@MainActivity).setTitle("Stop gallery sync?")
                    .setMessage("Stop this pass and keep its request for recovery. Other requests and scheduled checks may continue. Cancel all also clears waiting gallery scan requests across all websites. Saved originals are kept.")
                    .setNegativeButton("Keep running",null)
                    .setPositiveButton("Stop pass"){_,_->submit(SyncForegroundService.ACTION_STOP_PASS)}
                    .setNeutralButton("Cancel all"){_,_->submit(SyncForegroundService.ACTION_STOP)}
                    .show()
            }.also{stop=it;it.visibility=View.GONE}), ui.lp(this@MainActivity, 10))
        panel.addView(hero)
        panel.addView(ui.action(this,"Downloads · Gallery records",false){
            runCatching{com.asterion.nexus.NexusDownloadNotice.show(this,com.asterion.nexus.NexusNoticeSource.GALLERY)}
                .onFailure{Toast.makeText(this,"Open Downloads from the main workspace.",Toast.LENGTH_LONG).show()}
        },ui.lp(this,8))
        panel.addView(message("Sync or backfill?",
            "Sync checks newly available content. Backfill retrieves older albums or posts where the site supports it."),
            ui.lp(this@MainActivity, 13))
        section("Automation")
        val auto = ui.card(this@MainActivity)
        auto.addView(switched("Automatic gallery checks", Prefs.autoSync(this)) {
            Prefs.setAutoSync(this, it)
            if (it) Scheduler.ensure(this) else Scheduler.cancel(this)
        })
        auto.addView(ui.text(this@MainActivity,
            "Android schedules checks in the background. Downloads can be paused or stopped above.",
            12f, ui.subdued), ui.lp(this@MainActivity, 7))
        panel.addView(auto)
    }

    private fun renderSettings() {
        heading("Preferences", "Download rules, exports and cloud destinations.")
        section("Content filters")
        val filters = ui.card(this@MainActivity)
        filters.addView(ui.text(this@MainActivity, "Exclude unwanted tags", 18f, ui.white, true))
        filters.addView(ui.text(this@MainActivity,
            "Skip exact matching tags before downloading. Existing files remain untouched.",
            13f, ui.secondary), ui.lp(this@MainActivity, 7, 13))
        filters.addView(ui.action(this@MainActivity, "Edit global blocked tags") {
            showExcludedTagsDialog()
        })
        filters.addView(ui.action(this@MainActivity, "Edit current website tags") {
            val site=shownRegistration
            if(site==null||site.stableId!=siteFilter||site.source.wireName!=siteSource)Toast.makeText(this,
                "Reopen the website from the Library first.",Toast.LENGTH_LONG).show()
            else showSiteExcludedTagsDialog(site)
        }, ui.lp(this@MainActivity, 10))
        panel.addView(filters)
        section("Cloud backup")
        val cloud = ui.card(this@MainActivity)
        cloud.addView(ui.text(this@MainActivity,"Direct TeraBox upload",18f,ui.white,true))
        cloud.addView(ui.text(this@MainActivity,
            "Manage the upload destination for saved images. Pending and existing files are separate choices.",
            13f,ui.secondary),ui.lp(this@MainActivity,7,13))
        cloud.addView(ui.action(this@MainActivity,"Configure TeraBox / NDUS") {
            com.azrael.pixivdumpsync.NduSettingsDialog.show(this)
        })
        cloud.addView(ui.action(this@MainActivity,"Upload pending images") {
            com.azrael.pixivdumpsync.NduSettingsDialog.start(this)
        },ui.lp(this@MainActivity,10))
        cloud.addView(ui.action(this@MainActivity,"Include existing downloads") {
            com.azrael.pixivdumpsync.NduSettingsDialog.start(this,true)
        },ui.lp(this@MainActivity,10))
        panel.addView(cloud)
        section("Data portability")
        val files = ui.card(this@MainActivity)
        files.addView(ui.text(this@MainActivity, "Catalog and backup", 18f, ui.white, true))
        files.addView(ui.text(this@MainActivity, "Review previous Kyora sources or export your catalog. Imported sites start paused.",
            13f, ui.secondary), ui.lp(this@MainActivity, 7, 13))
        files.addView(ui.action(this@MainActivity, "Import previous Kyora sources") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("application/json"), 708)
        })
        files.addView(ui.weighted(this@MainActivity,
            ui.action(this@MainActivity, "Save JSON on device") { export(true) },
            ui.action(this@MainActivity, "Save CSV on device") { export(false) }), ui.lp(this@MainActivity, 10))
        panel.addView(files)
    }

    private fun showSiteExcludedTagsDialog(site:SourceEntity) {
        val editor = EditText(this).apply {
            setText(Prefs.siteExcludedTags(this@MainActivity,site))
            hint = "One exact post/gallery tag per line"
            minLines = 6
            gravity = Gravity.TOP
        }
        AlertDialog.Builder(this)
            .setTitle("Block tags · "+site.displayName)
            .setMessage("Matching source and gallery tags are excluded. Global exclusions also apply. Previously downloaded images are not deleted.")
            .setView(editor)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val text=editor.text.toString()
                val version=revision
                catalogPool.execute{
                    val saved=runCatching{Prefs.setSiteExcludedTags(applicationContext,site,text)}.getOrDefault(false)
                    runOnUiThread{
                        if(!isFinishing&&!isDestroyed&&version==revision)
                            Toast.makeText(this,if(saved)"Website filters saved" else "Check the saved website and try again.",Toast.LENGTH_LONG).show()
                    }
                }
            }.show()
    }

    private fun showExcludedTagsDialog() {
        val editor = EditText(this).apply {
            setText(Prefs.excludedTags(this@MainActivity))
            hint = "One exact gallery tag per line"
            minLines = 6
            gravity = Gravity.TOP
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
            addView(label("One tag per line. No partial matches; old downloads are not deleted.", 13f, MUTED))
            addView(editor)
        }
        AlertDialog.Builder(this).setTitle("Excluded gallery tags").setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                Prefs.setExcludedTags(this, editor.text.toString())
                Toast.makeText(this, "Tag exclusions saved", Toast.LENGTH_SHORT).show()
            }.show()
    }

    @Deprecated("Legacy file picker callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 708 || resultCode != Activity.RESULT_OK) return
        LegacySourceReview.start(this,data){
            siteFilter=null;siteSource=null;shownRegistration=null;seek=null
            sourceKey=null;sourceFilter="";libraryOffset=0;directoryOffset=0
            go(Page.LIBRARY)
        }
    }

    private fun renderEntities() {
        if (::panel.isInitialized && page == Page.LIBRARY) renderCurrent()
    }

    private fun startSync(mode:SyncMode){
        if(!com.azrael.pixivdumpsync.AppPower.enabled(this)){
            Toast.makeText(this,"Resume Nexus before syncing",Toast.LENGTH_LONG).show();return
        }
        val target=siteFilter
        val displayed=shownRegistration
        val provider=siteSource
        if(target!=null&&(displayed==null||displayed.source.wireName!=provider||displayed.stableId!=target)){
            Toast.makeText(this,"Reopen the saved website before syncing",Toast.LENGTH_LONG).show();return
        }
        if(validating)return
        val version=revision
        validating=true
        catalogPool.execute{
            val eligible=runCatching{
                GalleryDb(applicationContext).use{db->
                    if(target!=null){
                        val shown=checkNotNull(displayed)
                        GalleryRequestScope.exact(db.registrations(target,provider),target,SiteControls.key(shown.canonicalUrl),provider)
                            ?.takeIf{it.canonicalUrl==shown.canonicalUrl&&it.kind==shown.kind}
                    }else db.firstSelected { entity->
                        entity.selected&&when(mode){
                            SyncMode.LIVE->entity.liveEnabled&&SiteControls.sync(applicationContext,entity.canonicalUrl)
                            SyncMode.BACKFILL->SiteControls.backfill(applicationContext,entity.canonicalUrl)
                        }
                    }
                }
            }
            runOnUiThread{
                validating=false
                if(isFinishing||isDestroyed||version!=revision)return@runOnUiThread
                when {
                    eligible.isFailure->Toast.makeText(this,"Could not check saved websites. Retry when available.",Toast.LENGTH_LONG).show()
                    eligible.getOrNull()==null->Toast.makeText(this,
                        if(target!=null)"The selected website changed or is no longer available. Reopen it before syncing."
                        else "Select a saved website with the corresponding bulk option first.",Toast.LENGTH_LONG).show()
                    !com.azrael.pixivdumpsync.AppPower.enabled(this)->Toast.makeText(this,"Resume Nexus first",Toast.LENGTH_SHORT).show()
                    else->runCatching{
                        val exact=if(target==null)null else GalleryRequestScope.saved(checkNotNull(eligible.getOrThrow()))
                        GalleryRequestLedger.launch(this,mode,exact)
                    }.onSuccess{Toast.makeText(this,"Request sent · follow progress in Downloads",Toast.LENGTH_SHORT).show()}
                     .onFailure{Toast.makeText(this,"Gallery sync could not start. Check Downloads.",Toast.LENGTH_LONG).show()}
                }
            }
        }
    }

    private fun export(json: Boolean) = GalleryCatalogExportActivity.open(this, json)

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 30)
        }
    }

    private fun label(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val PAGE=18
        const val EXTRA_SITE_SOURCE="extra_site_source"
        const val EXTRA_SITE_ID = "extra_site_id"
        const val EXTRA_ADD_SITE = "extra_add_site"
        private val BG = com.azrael.pixivdumpsync.NocturneDesign.background
        private val SURFACE = com.azrael.pixivdumpsync.NocturneDesign.surface
        private val MUTED = com.azrael.pixivdumpsync.NocturneDesign.secondary
        private val ACCENT = com.azrael.pixivdumpsync.NocturneDesign.primary
        private val ERROR = com.azrael.pixivdumpsync.NocturneDesign.danger
    }
}
