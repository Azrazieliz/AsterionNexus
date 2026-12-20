package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.widget.*
import com.azrael.galleryflow.SiteLoginActivity
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoEngine
import kotlin.concurrent.thread


/** One immutable selection per read. Module assignment only decides which
 * sources appear; each original remains bound to its verified recipe area. */
internal data class AdaptivePanelPage(val sources:List<IndexedSource>,val site:IndexedSource?,
                                     val page:Int,val query:String,val rows:List<IndexedItem>){
    companion object {
        fun read(registered:List<IndexedSource>,modules:Set<String>,focus:String?,selected:String?,
                 pages:Map<String,Int>,queries:Map<String,String>,
                 fetch:(IndexedSource,Int,String)->List<IndexedItem>):AdaptivePanelPage{
            val sources=registered.filter{it.moduleArea in modules&&AdaptiveProviderActions.isRegistration(it.adapter)}
                .distinctBy{it.url}
            val site=when{
                focus!=null->sources.singleOrNull{com.asterion.nexus.NexusWebsiteOpen.key(it.url)==focus}
                selected!=null->sources.singleOrNull{it.url==selected}
                else->sources.firstOrNull()
            }?:return AdaptivePanelPage(sources,null,0,"",emptyList())
            val page=pages[site.url]?:0
            val query=queries[site.url].orEmpty()
            val rows=if(site.adapter==AdaptiveProviderActions.PENDING)emptyList()
                else fetch(site,Math.multiplyExact(page,24),query)
            return AdaptivePanelPage(sources,site,page,query,rows)
        }
    }
}

/** Kuroha-style thumbnails and one set of controls per content module, never per web site. */
object SourceIndexPanel {
    private val ui=NocturneDesign
    fun render(a:Activity,parent:LinearLayout,area:String)=
        render(a,parent,listOf(area),area)

    /** One live provider panel, driven by the SAME cross-process journal
     * notifications used by Downloads. Preserve global navigation and
     * throttle catalog bursts so a 500-item backfill cannot thrash Android
     * layout or repeatedly load thumbnails on every source record.
     */
    fun render(a:Activity,parent:LinearLayout,areas:List<String>,label:String){
        renderLive<Unit>(a,parent,{_,_,done->done(Result.success(Unit))}){surface,refresh,_->
            renderSnapshot(a,surface,areas,label,refresh)
        }
    }

    /** Preserve distinct path identities without displaying private request paths. */
    internal fun websiteLabels(sources:List<IndexedSource>):Map<String,String>{
        val hosts=sources.associate{it.url to SiteControls.key(it.url)}
        val perHost=hosts.values.groupingBy{it}.eachCount()
        val perName=sources.groupingBy{it.name}.eachCount()
        return sources.associate{site->
            val host=hosts.getValue(site.url).ifBlank{"Website"}
            val name=site.name.takeIf{it.isNotBlank()&&!it.contains("://")&&!it.contains('?')&&
                !it.contains('@')&&!it.contains('=')}?.take(90)?:host
            val duplicate=perHost.getValue(hosts.getValue(site.url))>1||perName.getValue(site.name)>1
            site.url to if(duplicate){
                val key=com.asterion.nexus.NexusWebsiteOpen.key(site.url).take(8)
                (if(name==host)host else "$name · $host")+" · "+key
            }else name
        }
    }

    /** The verified provider list lives in its specialist module, not a
     * second generic provider directory. Each saved source has its own
     * exact catalogue cursor and acquisition actions. */
    internal fun renderAdaptive(a:Activity,parent:LinearLayout,areas:List<String>,initialFocus:String?=null){
        var selectedSite:String?=null
        var focusKey=initialFocus
        var redrawAdaptive:(()->Unit)?=null
        val pages=mutableMapOf<String,Int>()
        val drafts=mutableMapOf<String,String>()
        val queries=mutableMapOf<String,String>()
        val continuing=mutableSetOf<String>()
        val continuationErrors=mutableMapOf<String,String>()
        val heading=ui.row(a)
        heading.addView(ui.text(a,"Websites",18f,ui.white,true),LinearLayout.LayoutParams(0,-2,1f))
        val add=ui.action(a,"Add website",false){}
        heading.addView(add,LinearLayout.LayoutParams(-2,-2))
        parent.addView(heading,ui.lp(a,10))
        fun enter(area:String){
            val field=EditText(a).apply{hint="HTTPS website URL";setSingleLine(true)}
            val dialog=AlertDialog.Builder(a).setTitle("Add to "+(AdaptiveProviderRouting.modules[area]?:area))
                .setView(field).setPositiveButton("Add",null).setNegativeButton("Cancel",null).create()
            dialog.setOnShowListener{
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                    val url=field.text.toString().trim()
                    if(AdaptiveProviderActions.websiteAddress(url)==null){
                        field.error=AdaptiveProviderActions.CLEAN_WEBSITE;return@setOnClickListener
                    }
                    if(!AdaptiveProviderActions.supports(url)){field.error="Enter a new supported HTTPS website";return@setOnClickListener}
                    dialog.dismiss();add.isEnabled=false
                    thread(name="nexus-module-enrollment"){
                        val app=a.applicationContext
                        val result=runCatching{
                            val receipt=AdaptiveProviderActions.prepareWebsite(app,url,area)
                            a.runOnUiThread{
                                if(!a.isFinishing&&!a.isDestroyed&&heading.isAttachedToWindow){
                                    focusKey=null
                                    selectedSite=receipt.url
                                    pages[receipt.url]=0
                                    drafts.remove(receipt.url);queries.remove(receipt.url)
                                    redrawAdaptive?.invoke()
                                }
                            }
                            AdaptiveProviderActions.resumeWebsite(app,receipt)
                        }
                        a.runOnUiThread{
                            if(!a.isFinishing&&!a.isDestroyed&&heading.isAttachedToWindow){
                                add.isEnabled=true
                                redrawAdaptive?.invoke()
                                Toast.makeText(a,result.fold(
                                    {if(it==null)"See the registered website below" else it.entries.size.toString()+" items indexed"},
                                    {AdaptiveProviderActions.statusLabel(it.message)}),Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
            dialog.show()
        }
        add.setOnClickListener{
            if(areas.size==1)enter(areas.first())
            else AlertDialog.Builder(a).setTitle("Select module")
                .setItems(areas.map{AdaptiveProviderRouting.modules[it]?:it}.toTypedArray()){_,which->enter(areas[which])}
                .setNegativeButton("Cancel",null).show()
        }
        val app=a.applicationContext
        val modules=areas.toSet()
        renderLive<AdaptivePanelPage>(a,parent,{loading,refresh,done->
            redrawAdaptive=refresh
            val requested=focusKey
            val chosen=selectedSite
            val positions=pages.toMap()
            val terms=queries.toMap()
            AsterionAccountPanels.readWhileAttached(loading,{
                AdaptivePanelPage.read(SourceIndex.status(app,"ALL"),modules,requested,chosen,positions,terms){site,offset,query->
                    SourceIndexDb(app).use{it.adaptiveBrowsePage(site.url,site.area,offset,25,query)}
                }
            },done)
        }){surface,refresh,snapshot->
            val sources=snapshot.sources
            val site=snapshot.site
            if(site==null&&(focusKey!=null||selectedSite!=null)){
                surface.addView(ui.text(a,"The selected website is no longer available",13f,ui.secondary),ui.lp(a,4))
                surface.addView(ui.action(a,"Show module websites",false){
                    selectedSite=null;focusKey=null;refresh()
                },ui.lp(a,6))
                return@renderLive
            }
            if(site==null){
                surface.addView(ui.text(a,"No added websites in this module",12f,ui.secondary),ui.lp(a,4))
                return@renderLive
            }
            selectedSite=site.url;focusKey=null
            val labels=websiteLabels(sources)
            if(sources.size>1)surface.addView(ui.action(a,labels.getValue(site.url)+" · Select website",false){
                AlertDialog.Builder(a).setTitle("Website catalogue")
                    .setItems(sources.map{labels.getValue(it.url)+" · "+AdaptiveProviderRouting.registrationLabel(it)}.toTypedArray()){_,which->
                        selectedSite=sources[which].url;refresh()
                    }.setNegativeButton("Cancel",null).show()
            },ui.lp(a,6))
            if(site.adapter==AdaptiveProviderActions.PENDING){
                val card=ui.card(a)
                card.addView(ui.text(a,labels.getValue(site.url),15f,ui.white,true))
                val phase=AdaptiveProviderActions.pendingLabel(site,AppPower.enabled(a))
                card.addView(ui.text(a,"Registered · "+phase,12f,ui.secondary),ui.lp(a,4))
                pendingControls(a,card,site,refresh)
                surface.addView(card,ui.lp(a,6))
                return@renderLive
            }
            run{
                val card=ui.card(a)
                card.addView(ui.text(a,labels.getValue(site.url),15f,ui.white,true))
                card.addView(ui.text(a,AdaptiveProviderRouting.registrationLabel(site)+" · "+site.discovered+" indexed · "+
                    (site.error?.let(AdaptiveProviderActions::statusLabel)?:when{
                        site.historyComplete->"Indexed through the last published page"
                        site.cursor!=null->"Partial history · more pages available"
                        else->"History check pending"
                    }),
                    12f,ui.secondary),ui.lp(a,4))
                val commands=ui.row(a)
                val page=snapshot.page
                commands.addView(ui.action(a,"Backfill site",false){
                    thread(name="nexus-registered-provider"){
                        val result=runCatching{AdaptiveProviderActions.backfill(a.applicationContext,site.url)}
                            .getOrElse{it.message?:"Provider backfill unavailable"}
                        a.runOnUiThread{if(!a.isFinishing&&!a.isDestroyed)
                            Toast.makeText(a,result,Toast.LENGTH_LONG).show()}
                    }
                },LinearLayout.LayoutParams(0,-2,1f))
                card.addView(commands,ui.lp(a,6))
                if(AdaptiveProviderActions.canRepair(site))
                    card.addView(ui.action(a,"Adapt downloads",false){adaptRegistered(a,site,refresh)},ui.lp(a,5))
                val sync=Switch(a).apply{
                    text="Sync new"
                    textSize=12f;setTextColor(ui.secondary)
                    isChecked=SiteControls.explicitlyEnabled(a,site.url)
                    setOnCheckedChangeListener{_,enabled->
                        SiteControls.setSync(a,site.url,enabled)
                        thread(name="nexus-provider-sync"){
                            reconcileSwitch(a,site.url)
                        }
                    }
                }
                card.addView(sync,ui.lp(a,4))
                val search=ui.row(a)
                val field=EditText(a).apply{
                    hint="Search indexed website titles";setSingleLine(true);textSize=13f
                    setText(drafts[site.url]?:queries[site.url].orEmpty())
                    addTextChangedListener(object:android.text.TextWatcher{
                        override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                        override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){
                            drafts[site.url]=s?.toString().orEmpty().take(240)
                        }
                        override fun afterTextChanged(s:android.text.Editable?){}
                    })
                }
                fun searchNow(){
                    queries[site.url]=field.text.toString().trim().take(240)
                    drafts[site.url]=queries[site.url].orEmpty();pages[site.url]=0;refresh()
                }
                search.addView(field,LinearLayout.LayoutParams(0,-2,1f))
                search.addView(ui.action(a,"Search",false){searchNow()},LinearLayout.LayoutParams(-2,-2))
                field.imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                field.setOnEditorActionListener{_,action,_->
                    if(action==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH){searchNow();true}else false
                }
                card.addView(search,ui.lp(a,6))
                val query=snapshot.query
                if(query.isNotEmpty())card.addView(ui.action(a,"Clear search",false){
                    queries.remove(site.url);drafts.remove(site.url);pages[site.url]=0;refresh()
                },ui.lp(a,4))
                val rows=snapshot.rows
                for(item in rows.take(24)){
                    val row=ui.row(a)
                    val title=ui.action(a,item.title,false){details(a,item)}
                    if(!item.preview.isNullOrBlank()){
                        val image=ImageView(a).apply{
                            scaleType=ImageView.ScaleType.CENTER_INSIDE
                            setBackgroundColor(ui.raised)
                            contentDescription=item.title
                            setOnClickListener{details(a,item)}
                        }
                        row.addView(image,LinearLayout.LayoutParams(ui.px(a,85),ui.px(a,85)))
                        val labels=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
                        labels.addView(title,ui.lp(a,4))
                        val state=ui.text(a,"Loading preview",11f,ui.secondary)
                        labels.addView(state,ui.lp(a,2))
                        row.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
                        RemoteImageLoader.loadAdaptive(a,image,item.preview,site.url,item.url,
                            requestedPx=ui.px(a,85)){status->
                            state.text=when(status){
                                RemotePreviewState.LOADING->"Loading preview"
                                RemotePreviewState.READY->""
                                RemotePreviewState.UNAVAILABLE->"Preview unavailable"
                            }
                        }
                    }else row.addView(title,LinearLayout.LayoutParams(0,-2,1f))
                    card.addView(row,ui.lp(a,5))
                }
                if(rows.isEmpty())card.addView(ui.text(a,if(query.isEmpty())"No indexed items on this page"
                    else "No indexed titles match this search",12f,ui.secondary),ui.lp(a,5))
                val navigation=ui.row(a)
                if(page>0)navigation.addView(ui.action(a,"Previous results",false){
                    pages[site.url]=page-1;refresh()
                },LinearLayout.LayoutParams(0,-2,1f))
                if(rows.size>24)navigation.addView(ui.action(a,"Next results",false){
                    pages[site.url]=page+1;refresh()
                },LinearLayout.LayoutParams(0,-2,1f))
                if(navigation.childCount>0)card.addView(navigation,ui.lp(a,5))
                if(!site.historyComplete){
                    card.addView(ui.text(a,"Catalogue coverage is incomplete. Search covers only indexed titles.",
                        12f,ui.secondary),ui.lp(a,4))
                    val more=ui.action(a,when{
                        site.url in continuing->"Checking website page…"
                        site.error!=null||site.url in continuationErrors->"Retry website page"
                        site.cursor==null->"Check website history"
                        else->"Index next website page"
                    },false){
                        if(continuing.add(site.url)){
                            continuationErrors.remove(site.url);refresh()
                            thread(name="nexus-catalogue-continuation"){
                                val result=runCatching{AdaptiveProviderActions.continueCatalogue(a.applicationContext,site.url)}
                                a.runOnUiThread{
                                    continuing.remove(site.url)
                                    result.exceptionOrNull()?.let{continuationErrors[site.url]=AdaptiveProviderActions.statusLabel(it.message)}
                                    if(!a.isFinishing&&!a.isDestroyed)refresh()
                                }
                            }
                        }
                    }
                    more.isEnabled=site.url !in continuing
                    card.addView(more,ui.lp(a,5))
                }
                continuationErrors[site.url]?.let{card.addView(ui.text(a,it,12f,ui.secondary),ui.lp(a,4))}
                surface.addView(card,ui.lp(a,7))
            }
        }
    }

    private fun pendingControls(a:Activity,card:LinearLayout,site:IndexedSource,refresh:()->Unit){
        if(AdaptiveProviderActions.adaptationRunning(site)){
            card.addView(android.widget.ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal).apply{
                isIndeterminate=true
            },ui.lp(a,2))
        }else card.addView(ui.action(a,"Retry adaptation",false){adaptRegistered(a,site,refresh)},ui.lp(a,5))
        if(!PendingAdaptation.stopped(site))
            card.addView(ui.action(a,"Stop adaptation",false){stopRegistered(a,site,refresh)},ui.lp(a,5))
    }

    internal fun stopRegistered(a:Activity,site:IndexedSource,refresh:()->Unit){
        val app=a.applicationContext
        thread(name="nexus-stop-pending-adaptation"){
            val result=runCatching{AdaptiveProviderActions.stopPending(app,site)}
            a.runOnUiThread{
                if(!a.isFinishing&&!a.isDestroyed){
                    if(result.isFailure)Toast.makeText(a,
                        "Stop not confirmed. Check the latest registration.",Toast.LENGTH_LONG).show()
                    refresh()
                }
            }
        }
    }

    internal fun adaptRegistered(a:Activity,site:IndexedSource,onSuccess:()->Unit={}){
        if(!AdaptiveProviderActions.canRepair(site))return
        AlertDialog.Builder(a).setTitle("Adapt downloads")
            .setMessage("Verify a fresh extraction procedure for "+site.name+" in "+
                (AdaptiveProviderRouting.modules[site.area]?:site.area)+
                ". Existing files and download history remain. No automatic download is started.")
            .setNegativeButton("Cancel",null)
            .setNeutralButton("Connect account"){_,_->
                a.startActivity(Intent(a,SiteLoginActivity::class.java)
                    .putExtra(SiteLoginActivity.EXTRA_URL,site.url))
            }
            .setPositiveButton("Adapt"){_,_->
                Toast.makeText(a,"Checking website original routes",Toast.LENGTH_SHORT).show()
                thread(name="nexus-adapt-registered-provider"){
                    val result=runCatching{AdaptiveProviderActions.repairExisting(a.applicationContext,site)}
                    a.runOnUiThread{
                        if(!a.isFinishing&&!a.isDestroyed){
                            Toast.makeText(a,result.fold(
                                {"Verified procedure v"+it.revision+" · "+it.entries.size+" selections indexed. Choose an original or Backfill."},
                                {AdaptiveProviderActions.statusLabel(it.message)}),Toast.LENGTH_LONG).show()
                            if(result.isSuccess||site.adapter==AdaptiveProviderActions.PENDING)onSuccess()
                        }
                    }
                }
            }.show()
    }

    private fun <T> renderLive(a:Activity,parent:LinearLayout,
                               request:(TextView,()->Unit,(Result<T>)->Unit)->Unit,
                               content:(LinearLayout,()->Unit,T)->Unit){
        val surface=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        parent.addView(surface)
        var loading:TextView?=null
        fun redraw():Unit{
            if(a.isFinishing||a.isDestroyed||surface.parent!==parent)return
            loading?.let{surface.removeView(it)}
            val marker=ui.text(a,"Reading saved catalogue…",12f,ui.secondary)
            loading=marker
            surface.addView(marker,0,ui.lp(a,4))
            fun complete(result:Result<T>):Unit{
                if(loading!==marker||a.isFinishing||a.isDestroyed||surface.parent!==parent)return
                val scroll=generateSequence(surface.parent as? android.view.View){it.parent as? android.view.View}
                    .filterIsInstance<ScrollView>().firstOrNull()
                val position=scroll?.scrollY
                val next=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
                // The observer and Retry do not run inside the module's
                // initial render guard. A failed read must remain actionable.
                try{
                    content(next,::redraw,result.getOrThrow())
                }catch(failure:Exception){
                    android.util.Log.w("AsterionSources","catalogue_read_failed type="+failure.javaClass.simpleName)
                    next.removeAllViews()
                    next.addView(ui.text(a,"Saved catalogue unavailable",14f,ui.white,true),ui.lp(a,4))
                    next.addView(ui.action(a,"Retry catalogue",false){redraw()},ui.lp(a,4))
                }
                if(loading!==marker)return
                loading=null
                surface.removeAllViews()
                surface.addView(next)
                if(scroll!=null&&position!=null)surface.post{
                    if(next.isAttachedToWindow&&next.parent===surface)scroll.scrollTo(scroll.scrollX,position)
                }
            }
            try{request(marker,::redraw,::complete)}catch(failure:Exception){complete(Result.failure(failure))}
        }
        redraw()
        val pending=java.util.concurrent.atomic.AtomicBoolean(false)
        val armed=java.util.concurrent.atomic.AtomicBoolean(false)
        var lastRefresh=android.os.SystemClock.elapsedRealtime()
        val pump=object:Runnable{
            override fun run(){
                if(a.isFinishing || a.isDestroyed ||
                    surface.parent!==parent || !surface.isAttachedToWindow){
                    pending.set(false)
                    return
                }
                // An event burst cannot starve the active local snapshot.
                if(loading!=null){surface.postDelayed(this,450L);return}
                val now=android.os.SystemClock.elapsedRealtime()
                val remaining=2500L-(now-lastRefresh)
                if(remaining>0L){
                    surface.postDelayed(this,remaining)
                    return
                }
                pending.set(false)
                lastRefresh=now
                redraw()
            }
        }
        val observer=object:android.database.ContentObserver(
            android.os.Handler(android.os.Looper.getMainLooper())){
            override fun onChange(selfChange:Boolean){
                if(armed.get() && pending.compareAndSet(false,true))
                    surface.postDelayed(pump,450L)
            }
        }
        fun arm(){
            if(!armed.compareAndSet(false,true))return
            runCatching{
                a.contentResolver.registerContentObserver(
                    DownloadStateSignals.catalogUri(a),false,observer)
            }.onFailure{
                armed.set(false)
                android.util.Log.w("AsterionSources",
                    "Catalog live observer registration unavailable",it)
            }
        }
        fun disarm(){
            surface.removeCallbacks(pump)
            pending.set(false)
            if(armed.getAndSet(false))runCatching{
                a.contentResolver.unregisterContentObserver(observer)
            }
        }
        surface.addOnAttachStateChangeListener(
            object:android.view.View.OnAttachStateChangeListener{
                override fun onViewAttachedToWindow(view:android.view.View){arm()}
                override fun onViewDetachedFromWindow(view:android.view.View){disarm()}
            })
        // Attached-before-listener pages still receive the event feed.
        surface.post{if(surface.isAttachedToWindow)arm()}
    }

    private fun renderSnapshot(
        a:Activity,parent:LinearLayout,areas:List<String>,label:String,refresh:()->Unit
    ){
        // Adaptive providers are shown directly in Nexus's specialist
        // module via renderAdaptive. Keep donor/native sections distinct.
        val moduleSources=areas.flatMap{SourceIndex.status(a,it)}.distinctBy{it.url}
        val adaptiveRoutes=moduleSources.filter{it.adapter==AdaptiveProviderActions.ADAPTER}
            .map{SiteControls.registrationKey(it.url)}.toSet()
        val sources=moduleSources.filter{!AdaptiveProviderActions.isRegistration(it.adapter)&&
            SiteControls.registrationKey(it.url) !in adaptiveRoutes}
        val sourceUrls=sources.mapTo(hashSetOf()){it.url}
        val items=areas.flatMap{area->
            val result=ArrayList<IndexedItem>()
            var cursor:SourceIndex.NexusCatalogueCursor?=null
            var scanned=0
            do{
                val page=SourceIndex.nexusCatalogueSlice(a,"",area,null,cursor,100)
                result.addAll(page.entries)
                scanned+=page.scanned
                cursor=page.next
            }while(cursor!=null&&result.size<500&&scanned<5*2048)
            result
        }
            .filter{entry->entry.source in sourceUrls && when(entry.area){
                "BOOKS","COMICS"->SourceIndexParser.safe(entry.url) && BookEntryPolicy.listedEdition(entry)
                else->AsterionAdultHub.realMedia(entry)
            }}
            .distinctBy{SearchRanking.canonicalKey(it.url)}
            .sortedByDescending{it.discoveredAt}.take(500)
        val reading=areas.isNotEmpty() && areas.all{it=="BOOKS" || it=="COMICS"}
        if(sources.isEmpty()){
            if(reading)parent.addView(ui.text(a,
                "No indexed reading sources yet. Use Links & queue for a supported series.",
                14f,ui.secondary),ui.lp(a,12))
            return
        }
        val card=ui.card(a)
        // A native adapter being installed does not establish a successful
        // provider backfill. Display separately from actually checked sources.
        val native=sources.count{it.enabled && it.adapter=="native"}
        val checked=sources.count{it.enabled &&
            it.adapter in SourceIndex.catalogAdapters && it.lastCheck>0 && it.error.isNullOrEmpty()}
        val problems=sources.count{!it.error.isNullOrEmpty()}
        val accounts=sources.count{it.enabled &&
            com.azrael.galleryflow.SiteSession.bound(a,it.url)}
        card.addView(ui.text(a,if(reading)"Browse "+label.lowercase()
            else "By website · "+label.lowercase().replaceFirstChar{it.uppercase()},
            17f,ui.white,true))
        if(reading)card.addView(ui.text(a,
            "Choose a title to queue its edition. Showing up to 500 recent index entries. Each source has its own sync and backfill.",
            12f,ui.secondary),ui.lp(a,5))
        card.addView(ui.text(a,
            sources.distinctBy{SiteControls.key(it.url)}.size.toString()+
                " sites · "+checked+" index-checked · "+problems+
                " catalog errors · "+items.size+" indexed items"+
                " · transfer failures are shown in Downloads",
            12f,if(problems>0)ui.secondary else ui.primary),ui.lp(a,4))
        if("BOOKS" in areas){
            val epub=NovelEpubQueue(a).use{it.snapshot()}
            card.addView(ui.text(a,"EPUB collections · "+epub.complete+
                " completed · "+epub.active+" active · "+epub.pending+
                " scheduled",12f,ui.secondary),ui.lp(a,7))
            if(epub.pending>0){
                card.addView(ui.action(a,"RESUME EPUB COLLECTIONS",false){
                    NovelEpubService.schedule(a)
                    Toast.makeText(a,"EPUB queue scheduled",
                        Toast.LENGTH_SHORT).show()
                },ui.lp(a,6))
            }
            epub.lastError?.let{message->
                card.addView(ui.text(a,"Last EPUB error: "+message.take(160),
                    11f,ui.secondary),ui.lp(a,5))
            }
        }
        if(items.isNotEmpty()){
            val groups=items.groupBy{SiteControls.key(it.source)}
                .filterKeys{it.isNotBlank()}
                .toList().sortedBy{(host,_) ->
                    AlohaSources.all.firstOrNull{SiteControls.key(it.url)==host}
                        ?.name?.lowercase()?:"zz"+host
                }
            val prefs=a.getSharedPreferences("asterion_grouped_media",0)
            val key="limit_"+areas.sorted().joinToString("_")
            val limit=prefs.getInt(key,10).coerceIn(5,500)
            for((host,owned) in groups.take(limit)){
                val group=ui.card(a,5)
                val display=AlohaSources.all.firstOrNull{
                    SiteControls.key(it.url)==host
                }?.name ?: sources.firstOrNull{
                    SiteControls.key(it.url)==host
                }?.name?:host
                val header=ui.row(a).apply{gravity=android.view.Gravity.CENTER_VERTICAL}
                val textBlock=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
                textBlock.addView(ui.text(a,display,14f,ui.white,true).apply{
                    maxLines=1
                })
                textBlock.addView(ui.text(a,
                    if(reading)owned.size.toString()+" titles · "+bookSession(a,owned.first().source)
                    else owned.size.toString()+" indexed · downloads unverified",
                    11f,ui.secondary),ui.lp(a,3))
                header.addView(textBlock,LinearLayout.LayoutParams(0,-2,1f))
                group.addView(header)
                val visual=owned.filter{
                    !it.preview.isNullOrBlank() &&
                        SearchRanking.validUrl(it.preview)
                }
                if(visual.isNotEmpty()){
                    KurohaMediaPreview.render(a,group,
                        "source:"+areas.joinToString("_")+":"+host,
                        visual.map{item->KurohaMediaPreview.Tile(
                            url=item.url,title=item.title,
                            thumbnail=item.preview.orEmpty(),
                            attribution=display,referer=item.url,
                            video=item.kind=="video"&&!RegistrationMedia.pictureResult(item.url)
                        )}){tile->
                        visual.firstOrNull{it.url==tile.url}
                            ?.let{details(a,it)}
                    }
                }else if(!reading){
                    group.addView(ui.text(a,
                        "No actual image previews indexed for this website.",
                        12f,ui.secondary),ui.lp(a,7))
                }
                val without=owned.filter{
                    it.preview.isNullOrBlank() ||
                        !SearchRanking.validUrl(it.preview)
                }
                if(without.isNotEmpty()){
                    val hidden=LinearLayout(a).apply{
                        orientation=LinearLayout.VERTICAL
                    }
                    fun showUnpreviewed(count:Int){
                        hidden.removeAllViews()
                        for(item in without.take(count))hidden.addView(ui.action(a,
                            item.title.take(80),false){details(a,item)},ui.lp(a,5))
                        if(count<without.size)hidden.addView(ui.action(a,
                            "More files · "+(without.size-count),false){showUnpreviewed(count+12)},ui.lp(a,7))
                    }
                    if(reading)showUnpreviewed(12)
                    else{
                        val button=ui.action(a,
                            "ITEMS WITHOUT PREVIEWS · "+without.size,false){
                            if(hidden.childCount>0)hidden.removeAllViews() else showUnpreviewed(12)
                        }
                        group.addView(button,ui.lp(a,7))
                    }
                    group.addView(hidden)
                }
                card.addView(group,ui.lp(a,4))
            }
            if(groups.size>limit){
                card.addView(ui.action(a,
                    "SHOW MORE WEBSITES · "+(groups.size-limit),false){
                    prefs.edit().putInt(key,(limit+10).coerceAtMost(500)).apply()
                    // Update just the provider section without asking the user
                    // to navigate through another browser or destination.
                    refresh()
                },ui.lp(a,8))
            }
        }else{
            card.addView(ui.text(a,
                if(reading)"No eligible editions in this selection. Use Manage websites to check the source or start a backfill."
                else "No site-owned media indexed here. Select Sources to manage "+
                    "individual Sync and Backfill; previews are never invented.",
                12f,ui.secondary),ui.lp(a,8))
        }
        if("COSPLAY" !in areas)card.addView(
            ui.action(a,"MANAGE WEBSITES · SYNC & BACKFILL",false){
                showStatus(a,areas,label)
            },ui.lp(a,9))
        if("COSPLAY" in areas){
            // Approved sources are always available, but source configuration
            // never buries real creator/gallery previews.
            val pref=a.getSharedPreferences("asterion_cosplay_manager",0)
            val key="websites_expanded"
            val approved=AlohaSources.by(AlohaArea.COSPLAY)
                .filter{SiteControls.registrationKey(it.url) !in adaptiveRoutes}
            val registered=sources.groupBy{SiteControls.key(it.url)}
            val manager=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
            fun repaint(){
                manager.removeAllViews()
                if(!pref.getBoolean(key,false))return
            for(site in approved){
                val known=registered[SiteControls.key(site.url)].orEmpty()
                    .filter{SiteControls.sameRegistration(it.url,site.url)}
                val record=known.firstOrNull{it.adapter=="native"}
                    ?:known.firstOrNull()
                val url=record?.url?:site.url
                val tile=LinearLayout(a).apply{
                    orientation=LinearLayout.VERTICAL
                    background=ui.shape(a,ui.raised,11)
                    setPadding(ui.px(a,10),ui.px(a,9),
                        ui.px(a,10),ui.px(a,9))
                }
                val title=ui.row(a)
                val name=ui.text(a,site.name,14f,ui.white,true)
                title.addView(name,LinearLayout.LayoutParams(0,-2,1f))
                val status=when{
                    record==null->"Not registered"
                    !record.error.isNullOrBlank()->"Needs repair"
                    record.lastCheck>0->"Checked · "+record.discovered+" indexed"
                    record.adapter=="native"->"Native source · not verified"
                    else->"Not checked yet"
                }
                title.addView(ui.text(a,status,11f,
                    if(record?.error.isNullOrBlank()==false)ui.danger else ui.secondary))
                tile.addView(title)
                val actions=ui.row(a).apply{
                    gravity=android.view.Gravity.CENTER_VERTICAL
                }
                val enabled=SiteControls.explicitlyEnabled(a,url)
                val sync=Switch(a).apply{
                    text="Sync new";textSize=12f;setTextColor(ui.secondary)
                    isChecked=enabled
                    contentDescription="Sync "+site.name
                    setOnCheckedChangeListener{_,on->
                        SiteControls.setSync(a,url,on)
                        thread(name="asterion-cosplay-site-pref"){
                            reconcileSwitch(a,url)
                        }
                    }
                }
                actions.addView(sync,LinearLayout.LayoutParams(0,-2,1f))
                actions.addView(ui.action(a,"BACKFILL",false){
                    if(!AppPower.enabled(a)){
                        Toast.makeText(a,"Resume downloads first",
                            Toast.LENGTH_SHORT).show()
                    }else{
                        thread(name="asterion-cosplay-"+site.host.take(14)){
                            // Existing site preview does not require the
                            // SourceIndex record to have been created yet.
                            val message=runCatching{
                                ApprovedCosplayActions.backfill(a,site.url)
                            }.getOrElse{it.message?:"Backfill failed"}
                            a.runOnUiThread{
                                if(!a.isFinishing)Toast.makeText(a,message,
                                    Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                },LinearLayout.LayoutParams(0,-2,1f))
                tile.addView(actions,ui.lp(a,6))
                if(record!=null&&AdaptiveProviderActions.canRepair(record))
                    tile.addView(ui.action(a,"Adapt downloads",false){adaptRegistered(a,record,refresh)},ui.lp(a,5))
                if(!record?.error.isNullOrBlank()){
                    tile.addView(ui.text(a,record?.error.orEmpty().take(125),
                        11f,ui.danger),ui.lp(a,4))
                }
                manager.addView(tile,ui.lp(a,5))
            }

            }
            lateinit var toggle:android.widget.TextView
            toggle=ui.action(a,
                if(pref.getBoolean(key,false))"HIDE WEBSITE CONTROLS"
                else "MANAGE WEBSITES · "+approved.size,false){
                val next=!pref.getBoolean(key,false)
                pref.edit().putBoolean(key,next).apply()
                toggle.text=if(next)"HIDE WEBSITE CONTROLS"
                    else "MANAGE WEBSITES · "+approved.size
                repaint()
            }
            card.addView(toggle,ui.lp(a,9))
            card.addView(manager)
            repaint()
        }
        parent.addView(card,ui.lp(a,10))
    }
    /** A media tap initiates the original-file path; it does not open
     * a website or an intermediary source-page dialog.
     */
    internal fun details(a:Activity,item:IndexedItem){
        if (AdaptiveProviderActions.isItem(item.kind)) {
            thread(name="asterion-selected-provider-original"){
                val message=try{AdaptiveProviderActions.acquire(a.applicationContext,item.source,item.url,item.title)}
                    catch(problem:Exception){com.asterion.nexus.NexusOriginalAdmission.failure(problem).detail}
                a.runOnUiThread{
                    if(!a.isDestroyed&&!a.isFinishing)Toast.makeText(a,message,Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        if(AdultGalleryActions.isAlbum(item.source,item.url)){
            thread(name="asterion-adult-selected-album"){
                val result=runCatching {
                    AdultGalleryActions.selectedGallery(a,item.source,item.url,item.title)
                }.getOrElse{it.message?:"Photo album selection failed"}
                a.runOnUiThread{
                    if(!a.isDestroyed && !a.isFinishing)
                        Toast.makeText(a,result,Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        if(item.area=="COSPLAY" &&
            ApprovedCosplayActions.isGalleryPage(item.url)){
            // Use a single first-party selected-gallery route for all indexed
            // Cosplay cards, not only the main gallery home. Previously these
            // went to the generic original resolver and failed as unindexed.
            thread(name="asterion-cosplay-selected-original"){
                val result=runCatching{
                    ApprovedCosplayActions.selectedGallery(a,item.source,
                        KurohaMediaPreview.Tile(
                            item.url,item.title,item.preview.orEmpty(),
                            "Cosplay",item.url))
                }.getOrElse{it.message?:"Gallery selection failed"}
                a.runOnUiThread{
                    if(!a.isDestroyed && !a.isFinishing)
                        Toast.makeText(a,result,Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        if(XXXClubTorrentSource.isDetail(item.url)){
            // The site's originals are torrents, not standalone MP4 streams.
            ResourceDownloads.openTorrentSource(a,item.url,"Videos")
            return
        }
        if(SelectedVideoRouter.isSelectedVideo(item.area,item.url,item.kind)){
            SelectedVideoRouter.request(a,item.url,item.title,item.area)
        }else if(item.queued){
            Toast.makeText(a,"Already queued · check Downloads",
                Toast.LENGTH_SHORT).show()
        }else if(item.area=="BOOKS" && NovelEpubParser.supportedSeries(item.url)){
            val created=NovelEpubService.enqueue(a,item.url,item.title)
            Toast.makeText(a,
                if(created)"EPUB queued in Downloads" else
                    "Already in Downloads · progress retained",Toast.LENGTH_SHORT).show()
        }else AuthenticatedItemDownloader.download(a,item)
    }
    private fun reconcileSwitch(a:Activity,registration:String){
        if(!SiteControls.applyToEngines(a.applicationContext,registration))a.runOnUiThread{
            if(!a.isFinishing&&!a.isDestroyed)Toast.makeText(a,
                "Sync choice saved. Check the registration and retry its engine update.",Toast.LENGTH_LONG).show()
        }
    }

    internal fun showStatus(a:Activity,areas:List<String>,label:String){
        // The host groups labels only. Every action is registration-scoped.
        val registrations=SourceIndex.status(a,"ALL").filter{
            ("ALL" in areas||it.moduleArea in areas)&&SiteControls.key(it.url).isNotBlank()
        }
        val labels=websiteLabels(registrations)
        val selected=mutableMapOf<String,String>()
        val sites=registrations
            .groupBy{SiteControls.key(it.url)}
            .toSortedMap().map{(host,entries)->
                host to entries
            }
        if(sites.isEmpty()){
            Toast.makeText(a,"No sources registered yet",Toast.LENGTH_SHORT).show()
            return
        }
        val list=ListView(a).apply{
            dividerHeight=ui.px(a,6)
            setPadding(ui.px(a,8),ui.px(a,8),ui.px(a,8),ui.px(a,8))
            clipToPadding=false
        }
        lateinit var statusDialog:AlertDialog
        list.adapter=object:BaseAdapter(){
            override fun getCount()=sites.size
            override fun getItem(position:Int):Any=sites[position]
            override fun getItemId(position:Int)=position.toLong()
            override fun getView(position:Int,convertView:android.view.View?,
                                 parent:android.view.ViewGroup?):android.view.View{
                val (host,siblings)=sites[position]
                val root=convertView as? LinearLayout?:ui.card(a)
                root.removeAllViews()
                val site=siblings.singleOrNull()?:siblings.singleOrNull{it.url==selected[host]}
                if(siblings.size>1){
                    root.addView(ui.action(a,"$host · choose registration ("+siblings.size+")",false){
                        AlertDialog.Builder(a).setTitle("Choose registration")
                            .setItems(siblings.map{labels.getValue(it.url)+" · "+AdaptiveProviderRouting.registrationLabel(it)}.toTypedArray()){_,index->
                                selected[host]=siblings[index].url
                                notifyDataSetChanged()
                            }.setNegativeButton("Cancel",null).show()
                    },ui.lp(a,3))
                }
                if(site==null)return root
                val name=when{
                    siblings.size>1->labels.getValue(site.url)
                    host=="4khd.com"->"4KHD"
                    else->AlohaSources.all.firstOrNull{SiteControls.key(it.url)==host}?.name?:labels.getValue(site.url)
                }
                val group=listOf(site)
                root.addView(ui.text(a,name,15f,ui.white,true),ui.lp(a,2))
                root.addView(ui.action(a,"Module: "+AdaptiveProviderRouting.registrationLabel(site),false){
                    val modules=AdaptiveProviderRouting.modules.toList().filter{(target,_)->
                        RegistrationMedia.mayPlace(site,target)
                    }
                    AlertDialog.Builder(a).setTitle("Assign "+name+" to module")
                        .setItems(modules.map{it.second}.toTypedArray()){_,position->
                            thread(name="nexus-website-module"){
                                val result=runCatching{SourceIndex.moveRegisteredWebsite(a.applicationContext,site.url,modules[position].first)}
                                a.runOnUiThread{
                                    if(!a.isDestroyed&&!a.isFinishing){
                                        result.onSuccess{
                                            statusDialog.dismiss()
                                            showStatus(a,areas,label)
                                        }.onFailure{
                                            Toast.makeText(a,it.message?:"Could not change module",Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            }
                        }.setNegativeButton("Cancel",null).show()
                },ui.lp(a,3))
                val issues=group.mapNotNull{it.error?.takeIf(String::isNotBlank)}
                val checked=group.filter{it.adapter in SourceIndex.catalogAdapters && it.lastCheck>0}
                val progress=when{
                    !AdultGalleryActions.automaticCatalogAllowed(site.url)->AdultGalleryActions.AUTOMATION_RESTRICTED
                    site.adapter==AdaptiveProviderActions.PENDING->
                        AdaptiveProviderActions.pendingLabel(site,AppPower.enabled(a))
                    issues.isNotEmpty()&&AdaptiveProviderActions.isRegistration(site.adapter)->
                        AdaptiveProviderActions.statusLabel(issues.first())
                    issues.isNotEmpty()->"ERROR · "+issues.first().take(110)
                    checked.isNotEmpty()->"Indexed "+
                        checked.sumOf{it.discovered}+" observed items · "+
                        if(checked.any{!it.cursor.isNullOrBlank()})
                            "older pages remain" else "no next page detected"
                    group.any{it.adapter=="native"}->
                        "Native download engine · history not verified"
                    else->"Not checked yet"
                }
                root.addView(ui.text(a,progress,11f,
                    if(issues.isNotEmpty())ui.danger else ui.secondary),
                    ui.lp(a,3))
                if(site.adapter==AdaptiveProviderActions.PENDING){
                    pendingControls(a,root,site){
                        if(statusDialog.isShowing){statusDialog.dismiss();showStatus(a,areas,label)}
                    }
                    return root
                }
                val flags=ui.row(a)
                val sync=Switch(a).apply{
                    text=if(siblings.size>1)"Sync this registration" else "Sync"
                    textSize=12f
                    setTextColor(ui.white)
                    isEnabled=AdultGalleryActions.automaticCatalogAllowed(site.url)
                    isChecked=SiteControls.explicitlyEnabled(a,site.url)
                    contentDescription="Sync new items on "+name
                    setOnCheckedChangeListener{_,enabled->
                        SiteControls.setSync(a,site.url,enabled)
                        thread(name="asterion-site-sync-pref"){
                            reconcileSwitch(a,site.url)
                        }
                    }
                }
                flags.addView(sync,LinearLayout.LayoutParams(0,-2,1f))
                root.addView(flags,ui.lp(a,3))
                val commands=ui.row(a)
                commands.addView(ui.action(a,"BACKFILL",false){
                    if(!AppPower.enabled(a)){
                        Toast.makeText(a,"App is paused in Settings",
                            Toast.LENGTH_SHORT).show()
                    }else {
                        // Acknowledge immediately instead of waiting for a
                        // database-wide Sync preference reconciliation, which
                        // may block the per-site Backfill for several minutes.
                        Toast.makeText(a,"Backfill requested · "+name,
                            Toast.LENGTH_SHORT).show()
                        thread(name="asterion-check-provider"){
                        val result=runCatching{
                            if(site.adapter==AdaptiveProviderActions.ADAPTER)
                                AdaptiveProviderActions.backfill(a,site.url)
                            else if(site.area=="COSPLAY" &&
                                AlohaSources.by(AlohaArea.COSPLAY).any{
                                    SiteControls.sameRegistration(it.url,site.url)
                                })
                                ApprovedCosplayActions.backfill(a,site.url)
                            else if(site.adapter=="generic"){
                                if(SiteRunControl.start(a,site.url,site.area))
                                    "Backfill started for "+name
                                else "Already checking "+name
                            }else ProviderBackfillActions.request(a,site)
                        }.getOrElse{it.message?:"Source request failed"}
                        a.runOnUiThread{
                            if(!a.isFinishing)Toast.makeText(a,result,
                                Toast.LENGTH_SHORT).show()
                        }
                        }
                    }
                },LinearLayout.LayoutParams(0,-2,1f))
                // A public source must never imply login is mandatory.
                // Only explicit publisher authentication evidence gets an
                // account action. HTTP 403 alone may be edge protection.
                val accountNeeded=group.any{record->
                    val problem=record.error.orEmpty().lowercase()
                    problem.contains("http 401") ||
                        problem.contains("sign in") ||
                        problem.contains("login required") ||
                        problem.contains("account required")
                }
                if(accountNeeded || com.azrael.galleryflow.SiteSession.bound(a,site.url))
                    commands.addView(ui.action(a,"ACCOUNT",false){
                        a.startActivity(Intent(a,SiteLoginActivity::class.java)
                            .putExtra(SiteLoginActivity.EXTRA_URL,site.url))
                    },LinearLayout.LayoutParams(0,-2,1f).apply{
                        leftMargin=ui.px(a,8)
                    })
                root.addView(commands,ui.lp(a,5))
                if(AdaptiveProviderActions.canRepair(site))
                    root.addView(ui.action(a,"Adapt downloads",false){
                        adaptRegistered(a,site){
                            if(statusDialog.isShowing){
                                statusDialog.dismiss()
                                showStatus(a,areas,label)
                            }
                        }
                    },ui.lp(a,5))
                return root
            }
        }
        // ListView virtualizes rows; no 50-card ScrollView allocation or
        // synchronous source rescan on every setting change.
        val maxHeight=(a.resources.displayMetrics.heightPixels*0.67f).toInt()
        list.layoutParams=LinearLayout.LayoutParams(-1,maxHeight)
        statusDialog=AlertDialog.Builder(a).setTitle(label+" · "+sites.size+" sites")
            .setView(list).setPositiveButton("Close",null).create()
        statusDialog.show()
    }
}
