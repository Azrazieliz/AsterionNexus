package com.asterion.nexus

import com.ailm.android.runtime.PersonalRating

import android.content.Context
import android.net.Uri
import android.widget.ImageView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collectLatest
import org.json.JSONArray
import org.json.JSONObject

/** All Download surfaces consume the same work identities, catalogue and
 * agent runtime. Legacy routes are interpreted as navigation only. */
internal object NexusDownloadRoutes {
    fun module(area:String):String?=when(area.uppercase()){
        "ARTWORK","ARTWORKS","PIXIV","X","SOCIAL"->"Artworks"
        "COSPLAY","COSPLAYS"->"Cosplays"
        "ADULT","ADULTVIDEO","PORN","MODELS","VIDEOS","VIDEO"->"Porn"
        "HENTAI","ANIMATEDVIDEO"->"Hentai"
        "COMICS","BOOKS"->"Books"
        "GAMES"->"Games"
        "TORRENTS"->"Torrents"
        "AUDIO"->"Audio"
        "ASSETS","3D ASSETS"->"3D Assets"
        else->null
    }
    fun sourceId(section:String):String?=section.substringAfter("|", "").takeIf{section.startsWith("Download:")&&it.matches(Regex("[0-9a-f]{64}"))}
    fun sourceRoute(source:NexusDownloadV11Contract.Source):String="Download:"+source.module+"|"+source.id
    fun workId(section:String):String?=section.substringAfter("|work:", "").takeIf{section.startsWith("Download:")&&it.matches(Regex("[0-9a-f]{64}"))}
    fun workRoute(work:NexusDownloadV11Contract.Work):String=
        if(work.id.matches(Regex("[0-9a-f]{64}")))"Download:"+work.module+"|work:"+work.id else "Download:"+work.module
    fun active(section:String):String=when{
        sourceId(section)!=null||workId(section)!=null->section.substringBefore("|")
        section in setOf("Transfers","Creators","Indexed sources","Acquire:Sources","Acquire:Creators","Acquire:Artwork","Acquire:Video")->"Modules"
        section.startsWith("Acquire:")->module(section.substringAfter(':'))?.let{"Download:"+it}?: "Modules"
        section.startsWith("Indexed sources:")->module(section.substringAfter(':'))?.let{"Download:"+it}?: "Modules"
        else->section
    }
    fun subview(section:String):String?=when(section){
        "Acquire:Pixiv","Indexed sources:ARTWORK"->"Pixiv"
        "Acquire:Social","Indexed sources:X"->"X"
        "Indexed sources:COMICS"->"Illustrated"
        "Indexed sources:BOOKS"->"Written"
        else->null
    }
    fun sourceView(source:NexusDownloadV11Contract.Source):String?{
        val meta=runCatching{JSONObject(source.metadata)}.getOrDefault(JSONObject())
        val host=runCatching{Uri.parse(source.url).host.orEmpty().lowercase()}.getOrDefault("")
        return when(source.module){
            "Artworks"->when{host.endsWith("pixiv.net")->"Pixiv";host=="x.com"||host.endsWith(".x.com")||host.endsWith("twitter.com")->"X";else->null}
            "Books"->when(meta.optString("bookFormat").lowercase()){"written"->"Written";"illustrated"->"Illustrated";else->null}
            "Audio"->when(meta.optString("audioFormat").lowercase()){"music"->"Music";"sound"->"Sound";else->null}
            else->null
        }
    }
}

/** Plain-language direct paste and website enrollment deliberately remain
 * separate actions. A job result never becomes an ongoing subscription. */
@Composable
internal fun NexusDownloadV11PasteDialog(initialAddress:String="",initialModule:String?=null,registerOnly:Boolean=false,
                                       close:()->Unit,done:(String?)->Unit,doneWork:((NexusDownloadV11Contract.Work)->Unit)?=null){
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var address by remember(initialAddress){mutableStateOf(initialAddress)}
    var module by rememberSaveable{mutableStateOf(initialModule)}
    var title by rememberSaveable{mutableStateOf("")}
    var error by remember{mutableStateOf<String?>(null)}
    var busy by remember{mutableStateOf(false)}
    var candidates by remember{mutableStateOf<List<NexusDownloadV11Contract.Work>>(emptyList())}
    var modules by remember{mutableStateOf(NexusDownloadV11Contract.modules)}
    LaunchedEffect(Unit){modules=withContext(Dispatchers.IO){NexusDownloadV11Store(app).use{it.modules()}}}
    val isMagnet=address.trim().startsWith("magnet:",true)
    fun act(register:Boolean){
        val chosen=module
        val input=address.trim()
        if(register&&isMagnet){error="A magnet is a work, not a website.";return}
        if(!register&&isMagnet&&initialAddress.isBlank()){error="Torrent works are discovered in Download.";return}
        if(!register&&!isMagnet&&chosen==null){error="Choose the work's module.";return}
        error=null;busy=true
        scope.launch{
            try{
                val found=runInterruptible(Dispatchers.IO){
                    val result=when{
                        register->{NexusDownloadV11Runtime.register(app,input,chosen,title.ifBlank{Uri.parse(input).host.orEmpty()});emptyList()}
                        isMagnet->NexusDownloadV11Runtime.importMagnet(app,input,chosen?.takeUnless{it=="Torrents"})
                        else->NexusDownloadV11Runtime.acquireUser(app,input,checkNotNull(chosen),title.ifBlank{null}){Thread.currentThread().isInterrupted}
                    }
                    result
                }
                if(register)done(chosen)
                else if(found.size==1){val exact=found.single();if(doneWork!=null)doneWork(exact)else done(exact.module)}
                else if(found.isEmpty())error="No exact work was resolved. Try another source."
                else candidates=found

            }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
            catch(_:Exception){error="Could not identify or admit this request. Nothing has been marked acquired."}
            finally{busy=false}
        }
    }
    var chooseModule by remember{mutableStateOf(false)}
    NexusDownloadFlatOverlay(if(registerOnly)"Add website" else "Acquire a shared work",{if(!busy)close()}){
        if(initialAddress.startsWith("magnet:",true))Text("Shared torrent release",color=NexusVisual.text)
        else NexusDownloadPlainField(address,{address=it},if(registerOnly)"Website address" else "Work link",!busy)
        if(!isMagnet){
            NexusDownloadSettingRow(module?:"Choose module"){if(!busy)chooseModule=!chooseModule}
            if(chooseModule)modules.forEach{item->NexusDownloadSettingRow(item,if(item==module)"✓" else ""){module=item;chooseModule=false}}
        }
        if(registerOnly)NexusDownloadPlainField(title,{title=it},"Website name (optional)",!busy)
        Text(if(registerOnly)"Future releases are tracked automatically." else "This request does not register the website or follow its creator.",color=NexusVisual.muted,fontSize=13.sp)
        if(candidates.isNotEmpty()){
            Text("Choose the exact work",color=NexusVisual.muted,fontSize=12.sp,modifier=Modifier.padding(top=10.dp))
            candidates.forEach{work->
                Row(Modifier.fillMaxWidth().clickable(enabled=!busy){
                    busy=true;scope.launch{
                        try{
                            runInterruptible(Dispatchers.IO){NexusDownloadV11Runtime.selectUser(app,work){Thread.currentThread().isInterrupted}}
                            if(doneWork!=null)doneWork(work)else done(module)
                        }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                        catch(_:Exception){error="Could not resolve this work."}
                        finally{busy=false}
                    }
                }.padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
                    NexusDownloadPreview(work,Modifier.size(74.dp))
                    Text(work.title,Modifier.weight(1f).padding(start=12.dp),color=NexusVisual.text,maxLines=2)
                }
            }
        }else NexusDownloadSettingRow(if(busy)"Resolving…" else if(registerOnly)"Add website" else "Resolve work","›"){if(!busy&&address.isNotBlank())act(registerOnly)}
        error?.let{Text(it,color=NexusVisual.error,fontSize=13.sp)}
    }
}

internal data class DownloadWorkCard(val work:NexusDownloadV11Contract.Work,val state:String,val total:Int,val verified:Int,
                                    val error:String?,val stagedBytes:Long,val torrentProgress:List<JSONObject> = emptyList(),
                                    val selectedTotal:Int=0,val selectedVerified:Int=0,val selectionComplete:Boolean=false,
                                    val retryAt:Long=0)
private fun torrentWork(work:NexusDownloadV11Contract.Work)=work.module=="Torrents"||
    work.kind.contains("torrent",true)||work.members.any{it.method.contains("torrent",true)}
private fun downloadIssue(error:String):String{
    // Do not display signed provider URLs or internal serialized recipes.
    if(error.contains("http",true)||error.startsWith("{")||error.startsWith("["))return "The source or destination needs to be rechecked."
    return error.replace(Regex("[\r\n]+")," ").take(220)
}
/** Download is an observer of the autonomous acquisition engine. No
 * ordinary catalogue route changes module scheduling or enrols a work. */
@Composable internal fun NexusDownloadV11Pane(
    section:String,onRoute:(String)->Unit,onOpen:(Uri,String,String,Int)->Unit,
    searchVisible:Boolean=false,searchQuery:String="",onCloseSearch:()->Unit={},settingsRequest:Int=0,onSearchFor:(String)->Unit={}
){
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val active=NexusDownloadRoutes.active(section)
    val root=active=="Modules"
    val suggestions=active=="Suggestions"
    val fixedModule=active.takeIf{it.startsWith("Download:")}?.substringAfter(':')
    var moduleFilter by rememberSaveable(section){mutableStateOf(fixedModule)}
    var view by rememberSaveable(section){mutableStateOf(NexusDownloadRoutes.subview(section)?:when(fixedModule){
        "Artworks"->"Pixiv";"Books"->"Written";"Audio"->"Music";"Cosplays"->"Gallery";"Porn"->"Videos";else->"All"})}
    var feed by rememberSaveable(section){mutableStateOf("Recommended")}
    var entry by rememberSaveable(section){mutableStateOf(NexusDownloadRoutes.sourceId(section))}
    var moduleRows by remember{mutableStateOf(NexusDownloadV11Contract.modules)}
    var sites by remember{mutableStateOf<List<NexusDownloadV11Contract.Source>>(emptyList())}
    var refresh by remember{mutableIntStateOf(0)}
    var error by rememberSaveable(section){mutableStateOf<String?>(null)}
    var selectedWorkId by rememberSaveable(section){mutableStateOf(NexusDownloadRoutes.workId(section))}
    var selectedSeriesKey by rememberSaveable(section){mutableStateOf<String?>(null)}
    var selectedSeriesName by rememberSaveable(section){mutableStateOf<String?>(null)}
    var seriesFromSearch by rememberSaveable(section){mutableStateOf(false)}
    var personFromSearch by rememberSaveable(section){mutableStateOf(false)}
    var drillQuery by rememberSaveable(section){mutableStateOf("")}
    var encodedPerson by rememberSaveable(section){mutableStateOf<String?>(null)}
    var selectedPerson by remember(section){mutableStateOf<NexusDownloadPerson?>(NexusDownloadPerson.decode(encodedPerson))}
    LaunchedEffect(selectedPerson){encodedPerson=selectedPerson?.encode()}
    var settings by rememberSaveable(section){mutableStateOf<String?>(null)}
    var observedSettings by rememberSaveable{mutableIntStateOf(0)}
    var pendingRemove by remember { mutableStateOf<NexusDownloadV11SourceReview.Recommendation?>(null) }
    var folderModule by rememberSaveable{mutableStateOf<String?>(null)}
    var accessSourceId by rememberSaveable{mutableStateOf<String?>(null)}
    var accessSourceModule by rememberSaveable{mutableStateOf<String?>(null)}
    var directLink by rememberSaveable{mutableStateOf(false)}
    var addWebsite by rememberSaveable{mutableStateOf(false)}
    var custom by rememberSaveable{mutableStateOf(false)}
    var localSearchTerms by rememberSaveable(section){mutableStateOf("")}
    var assetKind by rememberSaveable(section){mutableStateOf("All")}
    var assetFormat by rememberSaveable(section){mutableStateOf("All formats")}
    var assetCriterion by remember{mutableStateOf(false)}
    var searchCriteria by remember{mutableStateOf(false)}
    val tabs=when(fixedModule){
        "Artworks"->listOf("Pixiv","X");"Books"->listOf("Written","Illustrated");"Audio"->listOf("Music","Sound")
        "Cosplays"->listOf("Gallery","Cosplayers");"Porn"->listOf("Videos","Models");else->emptyList()}
    val states=rememberSaveableStateHolder()
    DisposableEffect(Unit){onDispose{NexusDownloadSamples.stop()}}
    fun chooseView(next:String){
        view=next;entry=null;selectedPerson=null;selectedSeriesKey=null;selectedSeriesName=null;personFromSearch=false;seriesFromSearch=false
    }
    fun openWork(id:String){selectedWorkId=id}
    fun closeInspection(){selectedWorkId=null;if(NexusDownloadRoutes.workId(section)!=null)onRoute("Back")}
    fun openVerified(id:String){
        scope.launch{
            try{
                val receipts=withContext(Dispatchers.IO){
                    NexusDownloadV11Store(app).use{store->
                        val exact=store.work(id)?:error("Work no longer available")
                        NexusDownloadV11Library.outputs(app,exact)
                    }
                }
                if(receipts.size!=1){openWork(id);return@launch}
                val opened=runInterruptible(Dispatchers.IO){NexusDownloadV11Library.open(app,receipts.single()){Thread.currentThread().isInterrupted}}
                onOpen(opened.uri,opened.mime,opened.name,-1)
            }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
            catch(_:Exception){error="The saved original could not be verified now. Nothing was reacquired."}
        }
    }
    val viewingPeople=!searchVisible&&selectedPerson==null&&selectedSeriesKey==null&&when(fixedModule){
        "Artworks"->feed=="Artists";"Cosplays"->view=="Cosplayers";"Porn"->view=="Models";"Audio"->view=="Music";else->false}
    val ordinaryCatalogue=(!root&&!suggestions)||searchVisible
    val personDrilldown=selectedPerson!=null&&(!searchVisible||personFromSearch)
    val activeSeries=selectedSeriesKey.takeIf{!searchVisible||seriesFromSearch}
    val actualCatalogue=ordinaryCatalogue&&!viewingPeople&&!personDrilldown
    val currentSource=entry
    val requestedQuery=if(searchVisible&&activeSeries==null&&!personDrilldown)listOf(searchQuery.trim(),localSearchTerms.trim()).filter{it.isNotBlank()}.joinToString(" ") else ""
    val searchScope=if(searchVisible)moduleFilter else fixedModule
    val concreteSearchSource=currentSource
    val scopeKey=listOf(if(searchVisible)"external" else "catalogue",searchScope.orEmpty(),view,entry.orEmpty(),feed,requestedQuery,assetKind,assetFormat,activeSeries.orEmpty()).joinToString("|")
    var workRows by remember{mutableStateOf<List<DownloadWorkCard>>(emptyList())}
    var frontier by remember{mutableStateOf<NexusDownloadV11Store.CatalogueCursor?>(null)}
    var pageBusy by remember{mutableStateOf(false)}
    var more by remember{mutableStateOf(false)}
    var pageRequest by remember{mutableIntStateOf(0)}
    var generation by remember{mutableIntStateOf(0)}
    var loadedKey by remember{mutableStateOf<String?>(null)}
    var loadedGeneration by remember{mutableIntStateOf(-1)}
    var searching by remember{mutableStateOf(false)}
    var searchIncomplete by remember{mutableStateOf(false)}
    val visibleRows=remember{mutableStateMapOf<String,Long>()}
    val catalogueIdentity=remember(scopeKey){scopeKey}
    LaunchedEffect(refresh,fixedModule){
        try{
            val observed=withContext(Dispatchers.IO){NexusDownloadV11Store(app).use{it.modules() to it.sources(fixedModule)}}
            moduleRows=observed.first;sites=observed.second
            if(entry!=null&&sites.none{it.id==entry})entry=null
            if(fixedModule=="Artworks"&&entry!=null){
                sites.firstOrNull{it.id==entry}?.let{source->view=NexusDownloadRoutes.sourceView(source)?:"Other";if(view=="Other")feed="Catalogue"}
            }
        }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
        catch(_:Exception){/* Preserve currently retained website selection and catalogue. */}
    }
    LaunchedEffect(settingsRequest){if(settingsRequest>0&&settingsRequest!=observedSettings){observedSettings=settingsRequest;settings="Download"}}
    LaunchedEffect(searchVisible){
        if(!searchVisible){localSearchTerms="";moduleFilter=fixedModule;error=null}

    }
    LaunchedEffect(searchQuery){if(searchVisible&&searchQuery!=drillQuery){
        if(personFromSearch){selectedPerson=null;personFromSearch=false}
        if(seriesFromSearch){selectedSeriesKey=null;selectedSeriesName=null;seriesFromSearch=false}
    }}
    fun matches(work:NexusDownloadV11Contract.Work,sources:List<NexusDownloadV11Contract.Source>):Boolean{
        val meta=runCatching{JSONObject(work.metadata)}.getOrDefault(JSONObject())
        if(meta.optString("resolvedTo").isNotBlank())return false
        if(fixedModule=="3D Assets"){
            val kind=meta.optString("assetKind").lowercase()
            val format=meta.optString("format").lowercase()
            val category=when(assetKind){
                "Characters"->listOf("character","avatar","koikatsu-card")
                "Clothing"->listOf("clothing","outfit","garment")
                "Accessories"->listOf("accessory","accessories")
                "Objects"->listOf("object","prop")
                "Environments"->listOf("environment","scene","landscape")
                "Animations"->listOf("animation","motion")
                else->emptyList()
            }
            if(category.isNotEmpty()&&category.none{kind.contains(it)})return false
            val wanted=assetFormat.lowercase()
            if(assetFormat!="All formats"&&format!=wanted&&!format.startsWith(wanted+"-"))return false
        }
        if(activeSeries!=null&&NexusDownloadCataloguePresentation.seriesKey(work)!=activeSeries)return false
        if(searchVisible)return true // Search scope is the actual registered website or receiving module, not a local feed.
        val source=sources.firstOrNull{it.id==work.sourceId}
        return when(fixedModule){
            "Artworks"->{
                val platform=source?.let(NexusDownloadRoutes::sourceView)?:meta.optString("site").takeIf{it in setOf("Pixiv","X")}
                    ?:runCatching{Uri.parse(meta.optString("workUrl")).host.orEmpty().lowercase()}.getOrDefault("").let{h->
                        when{h=="pixiv.net"||h.endsWith(".pixiv.net")->"Pixiv"
                            h=="x.com"||h.endsWith(".x.com")||h=="twitter.com"||h.endsWith(".twitter.com")->"X";else->"Other"}}
                val matchingFeed=entry!=null||when(feed){
                    "Recommended"->meta.optBoolean("platformRecommendation")||meta.optBoolean("observedPlatformRecommendation")||meta.optString("scope")=="recommendation"
                    "Following"->meta.optBoolean("observedFollowingFeed")||meta.optString("scope")=="following"||work.followed
                    else->true
                }
                (entry!=null||platform==view)&&matchingFeed
            }
            "Books"->{val format=meta.optString("bookFormat").ifBlank{meta.optString("format")}.lowercase()
                val inferred=when{format in setOf("written","epub","novel")->"Written";format in setOf("illustrated","zip","comic","manga")->"Illustrated";else->source?.let(NexusDownloadRoutes::sourceView)}
                inferred==null||inferred==view}
            "Audio"->{val format=meta.optString("audioFormat").lowercase()
                val inferred=when(format){"music"->"Music";"sound"->"Sound";else->source?.let(NexusDownloadRoutes::sourceView)}
                inferred==null||inferred==view}
            else->true
        }
    }
    fun statusCard(store:NexusDownloadV11Store,work:NexusDownloadV11Contract.Work):DownloadWorkCard{
        val status=store.status(work.id)
        return DownloadWorkCard(work,status.state,status.total,status.verified,status.error,status.stagedBytes,
            if(torrentWork(work))NexusDownloadV11Torrents.progress(app,work)else emptyList(),
            status.selectedTotal,status.selectedVerified,status.selectionComplete,status.retryAt)
    }
    LaunchedEffect(searchVisible,requestedQuery,searchScope,concreteSearchSource){
        if(!searchVisible||requestedQuery.isBlank()){searching=false;searchIncomplete=false;return@LaunchedEffect}
        delay(400L)
        searching=true;error=null
        var previous=emptyList<String>()
        var wait=250L
        try{
            while(true){
                try{
                    val found=runInterruptible(Dispatchers.IO){
                        NexusDownloadV11Runtime.search(app,searchScope,concreteSearchSource,requestedQuery){Thread.currentThread().isInterrupted}
                    }
                    searchIncomplete=withContext(Dispatchers.IO){NexusDownloadV11Runtime.searchCanContinue(app,searchScope,concreteSearchSource,requestedQuery)}
                    val ids=found.map{it.id}
                    error=null;searching=true
                    if(ids!=previous||!searchIncomplete){generation++;wait=250L}else wait=(wait*2).coerceAtMost(30_000L)
                    previous=ids
                    if(!searchIncomplete)break
                    delay(wait)
                }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                catch(_:Exception){
                    // Current search and exact catalogue frontier are durable.
                    // Retry genuine route/provider failures without spinning,
                    // losing the query or requiring the owner to reopen Download.
                    searching=false;searchIncomplete=true
                    error="Search is temporarily unavailable. Discovery will resume automatically."
                    wait=(wait*2).coerceIn(2_000L,30_000L);delay(wait)
                }
            }
            if(previous.isEmpty())error="No qualifying downloadable media found in the observed sources."
        }finally{searching=false}
    }
    LaunchedEffect(actualCatalogue,catalogueIdentity,pageRequest,generation){
        if(!actualCatalogue||searchVisible&&activeSeries==null&&requestedQuery.isBlank())return@LaunchedEffect
        val initial=loadedKey!=catalogueIdentity||loadedGeneration!=generation
        val append=!initial&&frontier!=null
        if(!initial&&!append&&workRows.isNotEmpty())return@LaunchedEffect
        val previous=if(loadedKey==catalogueIdentity)workRows else emptyList()
        val seen=if(append)previous.mapTo(hashSetOf()){it.work.id}else emptySet()
        val retainedFrontier=frontier
        val oldFrontier=if(append)frontier else null
        val refreshing=loadedKey==catalogueIdentity&&previous.isNotEmpty()&&!append
        pageBusy=true
        try{
            val window=runInterruptible(Dispatchers.IO){
                NexusDownloadV11Store(app).use{store->
                    val sourceRows=store.sources(searchScope)
                    val rows=mutableListOf<DownloadWorkCard>()
                    var next=oldFrontier
                    do{
                        if(Thread.currentThread().isInterrupted)throw InterruptedException()
                        val seriesSource=activeSeries?.let{runCatching{JSONObject(it).optString("source").ifBlank{null}}.getOrNull()}
                        val slice=store.catalogueSlice(searchScope,seriesSource?:entry,requestedQuery.ifBlank{null},searchVisible&&activeSeries==null,next,80)
                        for(work in slice.rows)if(work.id !in seen&&matches(work,sourceRows))rows.add(statusCard(store,work))
                        next=slice.next
                    }while(rows.size<80&&next!=null)
                    rows to next
                }
            }
            // Search refresh retains already loaded exact works and their
            // scroll identity, adding newly qualified matches, never replacing
            // the entire viewport merely because a provider publishes another page.
            workRows=when{
                append->(previous+window.first).distinctBy{it.work.id}
                loadedKey==catalogueIdentity&&previous.isNotEmpty()->{
                    val latest=window.first.associateBy{it.work.id}
                    (previous.map{latest[it.work.id]?:it}+window.first).distinctBy{it.work.id}
                }
                else->window.first
            }
            // Do not reset a deep continuation merely because the same
            // ordinary catalogue has a new status or newly published rows.
            // If the refreshed head overlaps the retained list, no unseen gap
            // was introduced ahead of that retained continuation.
            val previousIds=if(refreshing)previous.mapTo(hashSetOf()){it.work.id}else emptySet()
            val overlaps=refreshing&&window.first.any{it.work.id in previousIds}
            frontier=if(overlaps&&!searchVisible)retainedFrontier else window.second
            more=frontier!=null;loadedKey=catalogueIdentity;loadedGeneration=generation
        }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
        catch(_:Exception){error="Catalogue unavailable. Existing saved work is unchanged."}
        finally{pageBusy=false}
    }
    LaunchedEffect(actualCatalogue,catalogueIdentity){
        while(actualCatalogue){
            delay(1800L)
            val relevant=visibleRows.keys
            val wanted=workRows.filter{it.work.id in relevant}.ifEmpty{workRows.take(20)}
            if(wanted.isNotEmpty()){
                try{
                    val updated=withContext(Dispatchers.IO){NexusDownloadV11Store(app).use{store->
                        wanted.associate{row->row.work.id to statusCard(store,row.work)}
                    }}
                    workRows=workRows.map{updated[it.work.id]?:it}
                }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                catch(_:Exception){/* A failed status read never clears a verified prior receipt. */}
            }
        }
    }
    DisposableEffect(app,section){
        val uri=Uri.parse("content://"+app.packageName+".download-events/revision11")
        val handler=android.os.Handler(android.os.Looper.getMainLooper())
        var pending=false
        val update=Runnable{pending=false;refresh++;if(!pageBusy){generation++}}
        val observer=object:android.database.ContentObserver(handler){
            override fun onChange(selfChange:Boolean){if(!pending)pending=handler.postDelayed(update,3000L)}
        }
        runCatching{app.contentResolver.registerContentObserver(uri,false,observer)}
        onDispose{handler.removeCallbacks(update);runCatching{app.contentResolver.unregisterContentObserver(observer)}}
    }
    val siteAccess=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        val id=accessSourceId;val module=accessSourceModule;accessSourceId=null;accessSourceModule=null
        if(result.resultCode==android.app.Activity.RESULT_OK&&id!=null&&module!=null){
            scope.launch{withContext(Dispatchers.IO){NexusDownloadV11Runtime.refreshSource(app,id,module)};refresh++}
        }
    }
    fun connect(source:NexusDownloadV11Contract.Source){
        accessSourceId=source.id;accessSourceModule=source.module
        val intent=if(NexusDownloadRoutes.sourceView(source)=="Pixiv")android.content.Intent(app,com.azrael.pixivdumpsync.LoginActivity::class.java)
            else android.content.Intent(app,com.azrael.galleryflow.SiteLoginActivity::class.java).putExtra(com.azrael.galleryflow.SiteLoginActivity.EXTRA_URL,source.url)
        siteAccess.launch(intent.putExtra(NexusDownloadWebviewGuard.EXTRA_REQUIRED,true))
    }
    fun followPerson(person:NexusDownloadPerson,desired:Boolean){
        scope.launch{
            try{
                withContext(Dispatchers.IO){
                    if(person.module=="Artworks"&&person.platform in setOf("Pixiv","X")&&person.artistId!=null){
                        val source=NexusDownloadV11Store(app).use{store->
                            val registered=store.sources("Artworks")
                            registered.firstOrNull{it.id==person.sourceId}?:registered.firstOrNull{NexusDownloadRoutes.sourceView(it)==person.platform}
                        }?:error("Connect the corresponding website first.")
                        val profile=if(person.platform=="Pixiv")person.artistId else person.handle.removePrefix("@")
                        NexusDownloadV11Artworks.changeFollowing(app,source,profile,desired,person.artistId){Thread.currentThread().isInterrupted}
                    }else{
                        val mod=person.module
                        require(mod in setOf("Cosplays","Porn","Audio","Artworks"))
                        val id=person.objectiveId
                        val metadata=JSONObject().put("subjectKind","person").put("directoryKey",person.key)
                        person.bindings?.let{metadata.put("verifiedSubjectBindings",it)}
                        val objective=NexusDownloadV11Store.Objective(id,mod,person.name,
                            listOf(person.handle).filter{it.isNotBlank()&&it!=person.name},"past+future",NexusDownloadV11SubjectPolicy.MONITOR,metadata.toString(),desired)
                        NexusDownloadV11Store(app).use{it.putObjective(objective)}
                        NexusDownloadV11Runtime.objectiveChanged(app,objective)
                    }
                }
                refresh++
            }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
            catch(problem:Exception){error=problem.message?.let(::downloadIssue)?:"Could not change this relationship."}
        }
    }
    fun applySuggestion(item:NexusDownloadV11SourceReview.Recommendation,positive:Boolean){
        scope.launch{
            try{withContext(Dispatchers.IO){
                if(positive){
                    val source=NexusDownloadV11Store(app).use{it.source(checkNotNull(item.followSource),item.module)}?:error("Source unavailable")
                    NexusDownloadV11Artworks.changeFollowing(app,source,checkNotNull(item.followProfile),true,item.followId,
                        checkNotNull(item.relationshipAccount)){Thread.currentThread().isInterrupted}
                }else when{
                    item.key.startsWith("site:")->check(NexusDownloadV11Runtime.removeWebsite(app,
                        checkNotNull(NexusDownloadSourceReviewIdentity.websiteId(item.key,item.module)),item.module)){"Website registration is no longer available"}
                    item.key.startsWith("subject:")->{
                        val objective=NexusDownloadV11Store(app).use{store->store.objectives(item.module).firstOrNull{it.id==item.key.substringAfter(':')}}?:error("Subject unavailable")
                        val changed=objective.copy(enabled=false)
                        NexusDownloadV11Store(app).use{it.putObjective(changed)}
                        NexusDownloadV11Runtime.objectiveChanged(app,changed)
                    }
                    item.key.startsWith("artist:")->{
                        val source=NexusDownloadV11Store(app).use{store->store.source(checkNotNull(item.sourceId),item.module)}
                            ?:error("Account unavailable")
                        NexusDownloadV11Artworks.changeFollowing(app,source,checkNotNull(item.followProfile),
                            false,checkNotNull(item.followId),checkNotNull(item.relationshipAccount)){Thread.currentThread().isInterrupted}
                    }
                    else->error("The exact relationship is not available.")
                }
            };refresh++}
            catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
            catch(problem:Exception){error=problem.message?.let(::downloadIssue)?:"The change could not be verified."}
        }
    }
    fun back():Boolean=when{
        settings!=null->{settings=null;true}
        selectedWorkId!=null->{closeInspection();true}
        personDrilldown->{selectedPerson=null;personFromSearch=false;true}
        activeSeries!=null->{selectedSeriesKey=null;selectedSeriesName=null;seriesFromSearch=false;true}
        searchVisible->{onCloseSearch();true}
        selectedPerson!=null->{selectedPerson=null;personFromSearch=false;true}
        selectedSeriesKey!=null->{selectedSeriesKey=null;selectedSeriesName=null;seriesFromSearch=false;true}
        else->false
    }
    BackHandler(settings!=null||selectedWorkId!=null||selectedPerson!=null||selectedSeriesKey!=null||searchVisible){back()}
    if(directLink)NexusDownloadV11PasteDialog(initialModule=fixedModule,close={directLink=false},done={directLink=false;refresh++;generation++},doneWork={work->directLink=false;refresh++;generation++;selectedWorkId=work.id})
    if(addWebsite)NexusDownloadWebsiteRegistration(fixedModule,moduleRows,{addWebsite=false}){
        addWebsite=false;refresh++;generation++
    }
    if(custom)NexusDownloadCreateModule(moduleRows,{custom=false}){name->
        custom=false;folderModule=name;refresh++
    }
    folderModule?.let{module->NexusDownloadFolderPicker(module,{folderModule=null}){folderModule=null;refresh++}}
    pendingRemove?.let{item->
        NexusDownloadConfirm("Remove "+item.label+"?","Saved files remain unchanged.",{pendingRemove=null}){
            pendingRemove=null;applySuggestion(item,false)
        }
    }
    val contextualChrome=LocalNexusContextualChrome.current
    val inContext=selectedWorkId!=null||settings!=null
    DisposableEffect(inContext){contextualChrome(inContext);onDispose{contextualChrome(false)}}
    val route by rememberUpdatedState(onRoute)
    val swipeAction by rememberUpdatedState<(Int)->Unit>({direction->
        when{
            root||suggestions-> if(direction>0&&root)route("Suggestions") else if(direction<0&&suggestions)route("Modules")
            tabs.isNotEmpty()->{
                val i=tabs.indexOf(view)
                val adjacent=tabs.getOrNull(i+direction)
                if(adjacent!=null)chooseView(adjacent)
                else moduleRows.getOrNull(moduleRows.indexOf(fixedModule)+direction)?.let{route("Download:"+it)}
            }
            else->moduleRows.getOrNull(moduleRows.indexOf(fixedModule)+direction)?.let{route("Download:"+it)}
        }
    })
    val gestures=if(searchVisible||settings!=null||selectedWorkId!=null||selectedPerson!=null||selectedSeriesKey!=null)Modifier
        else Modifier.pointerInput(section,view){
            awaitEachGesture{
                val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                val recognizer=NexusAutomationNavigation.Swipe(maxOf(52.dp.toPx(),size.width*.15f),viewConfiguration.longPressTimeoutMillis)
                do{
                    val e=awaitPointerEvent(PointerEventPass.Final)
                    val point=e.changes.singleOrNull()
                    if(point==null||point.id!=down.id)recognizer.cancel()
                    else{
                        val delta=point.position-down.position
                        val direction=recognizer.observe(delta.x,delta.y,point.uptimeMillis-down.uptimeMillis,
                            point.isConsumed&&point.position!=point.previousPosition,false,!point.pressed&&e.type==PointerEventType.Release)
                        if(direction!=0)swipeAction(direction)
                    }
                }while(e.changes.any{it.pressed})
            }
        }
    val showChrome=LocalNexusChromeVisible.current||searchVisible
    val headerInset=when{
        root||suggestions->if(searchVisible)96.dp else 0.dp
        personDrilldown->0.dp
        fixedModule!=null->(54 + (if(tabs.isNotEmpty())45 else 0) +
            (if(fixedModule=="Artworks"&&!searchVisible)45 else 0) +
            (if(fixedModule=="3D Assets")44 else 0) + (if(entry!=null)22 else 0) +
            (if(searchVisible)38 else 0)).dp
        else->0.dp
    }
    Box(Modifier.fillMaxSize().background(NexusVisual.canvas).then(gestures)){
        Box(Modifier.fillMaxSize()){
            when{
                selectedWorkId!=null->NexusDownloadWorkInspection(checkNotNull(selectedWorkId),onOpen=onOpen,onClose=::closeInspection,
                    onViewArtist={work->scope.launch{
                        try{
                            val person=withContext(Dispatchers.IO){NexusDownloadPeopleIndex.personForWork(app,work.id)}
                            if(person!=null){selectedWorkId=null;personFromSearch=searchVisible;drillQuery=searchQuery;selectedPerson=person}
                            else error="No verified artist identity is available."
                        }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                        catch(_:Exception){error="The exact artist catalogue could not be opened."}
                    }},onFindSimilar={work->selectedWorkId=null;onSearchFor(work.title)})
                personDrilldown->states.SaveableStateProvider("person:"+selectedPerson!!.key){NexusDownloadPersonWorksPane(selectedPerson!!,entry,refresh,Modifier.fillMaxSize(),::openWork,::followPerson,{selectedPerson=null;personFromSearch=false},onVerified=::openVerified)}
                root&&!searchVisible->states.SaveableStateProvider("root-modules"){NexusDownloadModulesPane(Modifier.fillMaxSize()){onRoute("Download:"+it)}}
                suggestions&&!searchVisible->states.SaveableStateProvider("suggestions"){NexusDownloadSuggestionsPane(Modifier.fillMaxSize(),{openWork(it.id)},{applySuggestion(it,true)},{pendingRemove=it},actionRevision=refresh)}
                viewingPeople->states.SaveableStateProvider("people:"+view+":"+entry.orEmpty()){
                    NexusDownloadPeoplePane(checkNotNull(fixedModule),entry,view,"",refresh,Modifier.fillMaxSize(),
                        {selectedPerson=it},::openWork,::followPerson,onVerified=::openVerified,topInset=headerInset)
                }
                actualCatalogue->states.SaveableStateProvider("catalogue:"+catalogueIdentity){
                    val list=rememberLazyListState()
                    var selectedSoundId by rememberSaveable{mutableStateOf<String?>(null)}
                    val contentInteraction=LocalNexusContentInteraction.current
                    val loaded=loadedKey==catalogueIdentity
                    val keys=if(loaded)NexusDownloadCataloguePresentation.verticalKeys(workRows,searchScope,catalogueIdentity,activeSeries,more,pageBusy)else emptyList()
                    val exactPerson=remember(workRows,requestedQuery,searchVisible,loaded){
                        if(!loaded||!searchVisible||requestedQuery.isBlank())null else {
                            fun compact(name:String)=NexusDownloadPeopleIdentity.fold(name.removePrefix("@")).filter{it.isLetterOrDigit()}
                            val q=compact(searchQuery.trim())
                            workRows.flatMap{r->NexusDownloadPeopleIdentity.identities(r.work.module,r.work.sourceId,r.work.metadata)}
                                .distinctBy{it.key}.filter{person->
                                    q.isNotBlank()&&listOf(person.name,person.handle,person.artistId.orEmpty()).any{compact(it)==q}
                                }.singleOrNull()
                        }
                    }
                    val anchoredKeys=if(exactPerson!=null)listOf("exact-person:"+exactPerson.key)+keys else keys
                    val linked=rememberNexusLinkedAnchor("download-list:"+catalogueIdentity)
                    NexusRestoreListAnchor(list,anchoredKeys,"download-list:"+catalogueIdentity,
                        loaded&&!more&&!pageBusy,loaded&&more&&!pageBusy,{if(!pageBusy&&more)pageRequest++},linked,anchoredKeys)
                    LazyColumn(Modifier.fillMaxSize(),state=list,contentPadding=PaddingValues(top=headerInset,bottom=78.dp),verticalArrangement=Arrangement.spacedBy(2.dp)){
                        if(searchVisible&&requestedQuery.isBlank()&&activeSeries==null)item{Text("Search by name, title, handle or tag.",Modifier.padding(18.dp),color=NexusVisual.muted)}
                        else if(loadedKey==catalogueIdentity){
                            exactPerson?.let{candidate->item(key="exact-person:"+candidate.key){
                                val person by produceState(candidate,candidate.key,refresh){
                                    value=try{withContext(Dispatchers.IO){NexusDownloadPeopleIndex.find(app,candidate.module,candidate.key,candidate.name)}?:candidate}
                                    catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}catch(_:Exception){candidate}
                                }
                                Row(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                                    Column(Modifier.weight(1f).clickable{personFromSearch=true;drillQuery=searchQuery;selectedPerson=person}){
                                        Text(person.name,color=NexusVisual.text,fontWeight=FontWeight.SemiBold)
                                        Text(person.handle,color=NexusVisual.muted,fontSize=12.sp)
                                    }
                                    Text(if(person.followed)"Unfollow" else "Follow",Modifier.clickable{followPerson(person,!person.followed)}.padding(12.dp),color=NexusVisual.accent)
                                }
                            }}
                            if(workRows.isEmpty()&&!pageBusy&&!searching)item{Text("No works in this view yet.",Modifier.padding(18.dp),color=NexusVisual.muted)}
                            nexusDownloadCatalogue(workRows,searchScope,view,catalogueIdentity,more,pageBusy,
                                onMore={if(!pageBusy&&more)pageRequest++},onOpen=::openWork,onVerified=::openVerified,
                                onSeries={key,label->selectedSeriesKey=key;selectedSeriesName=label;seriesFromSearch=searchVisible;drillQuery=searchQuery},
                                onPerson={key,name->scope.launch{
                                    try{
                                        personFromSearch=searchVisible;drillQuery=searchQuery
                                        selectedPerson=withContext(Dispatchers.IO){
                                            NexusDownloadPeopleIndex.find(app,searchScope?:key.substringAfter("person:", "").substringBefore(':').ifBlank{"Artworks"},key,name)
                                        };if(selectedPerson==null)error="The exact identity is not available."
                                    }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                                    catch(_:Exception){error="The exact identity could not be opened."}
                                }},onPreviewShown={work->
                                    scope.launch{withContext(Dispatchers.IO){runCatching{NexusDownloadV11Preference.recordDisplayed(app,work)}}}
                                },selectedSeriesKey=activeSeries,onVisible={id,shown->
                                    if(shown)visibleRows[id]=System.currentTimeMillis() else visibleRows.remove(id)
                                },onPlayOwned=onOpen,selectedSoundId=selectedSoundId,onSoundSelect={id->
                                    selectedSoundId=if(selectedSoundId==id)null else id
                                    if(selectedSoundId!=null){
                                        contentInteraction()
                                        val position=anchoredKeys.indexOf("work:"+id)
                                        if(position>=0)scope.launch{list.animateScrollToItem(position)}
                                    }
                                })
                        }
                    }
                }
            }
        }

        if(settings!=null){
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha=.42f)).clickable{settings=null})
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(if(settings in setOf("Download","Websites")) .64f else .80f)){
                NexusDownloadSettingsScreen(settings!!,fixedModule,moduleRows,sites,
                    onPage={settings=it},onClose={settings=null},onWebsite={source->
                        if(source.module!=fixedModule){settings=null;onRoute(NexusDownloadRoutes.sourceRoute(source))}
                        else{entry=source.id;if(fixedModule=="Artworks")view=NexusDownloadRoutes.sourceView(source)?:"Other" else NexusDownloadRoutes.sourceView(source)?.let{view=it};settings=null;selectedPerson=null;selectedSeriesKey=null;feed=if(NexusDownloadRoutes.sourceView(source) in setOf("Pixiv","X"))"Recommended" else "Catalogue"}
                    },onAll={entry=null;settings=null;if(fixedModule=="Artworks")feed="Recommended"},onAdd={addWebsite=true},onConnect=::connect,
                    onRemove={source->pendingRemove=NexusDownloadV11SourceReview.Recommendation(NexusDownloadSourceReviewIdentity.websiteKey(source.module,source.id),source.title,source.module,
                        "Website",0,0,emptyList(),sourceId=source.id)},
                    onDestination={folderModule=it},onNewModule={custom=true},onRequest={directLink=true})
            }
        }
        if((showChrome&&selectedWorkId==null&&settings==null)||error!=null){
            Column(Modifier.align(Alignment.TopStart).fillMaxWidth().background(
                androidx.compose.ui.graphics.Brush.verticalGradient(listOf(NexusVisual.canvas.copy(alpha=.97f),NexusVisual.canvas.copy(alpha=.72f),Color.Transparent)))){
        // The global frame supplies exactly the Gallery magnifier and system
        // glyphs. Local selectors disappear with the same chrome authority.
        if(selectedWorkId==null&&settings==null&&showChrome&&!personDrilldown){
            if((root||suggestions)&&selectedPerson==null){
                Box(Modifier.padding(end=104.dp)){NexusDownloadTextTabs(listOf("Modules","Suggestions"),if(root)"Modules" else "Suggestions"){onRoute(it)}}
            }else if(fixedModule!=null){
                Row(Modifier.fillMaxWidth().padding(start=10.dp,end=104.dp),verticalAlignment=Alignment.CenterVertically){
                    NexusFloatingAction("Back","Back to Download"){if(!back())onRoute("Back")}
                    Text(if(searchVisible)fixedModule else selectedPerson?.name?:selectedSeriesName?:fixedModule,Modifier.weight(1f).clickable{settings="Websites"},color=NexusVisual.text,fontSize=18.sp,fontWeight=FontWeight.SemiBold)
                    NexusFloatingAction("Chevron","Websites"){settings="Websites"}
                }
                if(searchVisible||selectedPerson==null&&selectedSeriesKey==null){
                    if(tabs.isNotEmpty())NexusDownloadTextTabs(tabs,view,::chooseView)
                    if(fixedModule=="Artworks"&&!searchVisible){
                        val recommended=if(view=="X")"For You" else "Recommended"
                        val options=if(view=="Other")listOf("Catalogue","Artists")else if(feed=="Catalogue")listOf("Catalogue","Following","Artists")else listOf(recommended,"Following","Artists")
                        NexusDownloadTextTabs(options,if(feed=="Recommended")recommended else feed){chosen->feed=if(chosen==recommended)"Recommended" else chosen}
                    }
                    if(fixedModule=="3D Assets"){
                        Row(Modifier.fillMaxWidth().padding(horizontal=15.dp),horizontalArrangement=Arrangement.SpaceBetween){
                            Text(assetKind+" ⌄",Modifier.clickable{assetCriterion=true}.padding(vertical=10.dp),color=NexusVisual.text)
                            Text(assetFormat+" ⌄",Modifier.clickable{assetCriterion=true}.padding(vertical=10.dp),color=NexusVisual.muted)
                        }
                    }
                    entry?.let{id->sites.firstOrNull{it.id==id}?.let{source->Text(source.title,Modifier.padding(horizontal=16.dp,vertical=5.dp),color=NexusVisual.muted,fontSize=12.sp)}}
                }
            }
            if(searchVisible){
                Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(if(requestedQuery.isBlank())"External media search" else if(searching)"Finding downloadable media…" else "Downloadable media",
                        Modifier.weight(1f),color=NexusVisual.muted,fontSize=12.sp)
                    NexusFloatingAction("Filter","Search criteria"){searchCriteria=true}
                }
            }
        }
        error?.let{message->Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
            Text(message,Modifier.weight(1f),color=NexusVisual.error,fontSize=12.sp)
            NexusFloatingAction("Close","Dismiss message"){error=null}
        }}
            }
        }
    }
    if(assetCriterion)NexusDownloadFlatOverlay("Asset criteria",{assetCriterion=false}){
        Text("Category",color=NexusVisual.muted,fontSize=12.sp)
        listOf("All","Characters","Clothing","Accessories","Objects","Environments","Animations").forEach{kind->NexusDownloadSettingRow(kind,if(kind==assetKind)"✓" else ""){assetKind=kind;assetCriterion=false}}
        Text("Format",color=NexusVisual.muted,fontSize=12.sp)
        listOf("All formats","GLB","glTF","OBJ","STL","FBX","PMX","Koikatsu","Live2D").forEach{format->NexusDownloadSettingRow(format,if(format==assetFormat)"✓" else ""){assetFormat=format;assetCriterion=false}}
    }
    if(searchCriteria)NexusDownloadFlatOverlay("Search criteria",{searchCriteria=false}){
        if(fixedModule==null){
            NexusDownloadSettingRow("All modules",if(moduleFilter==null)"✓" else ""){moduleFilter=null;entry=null}
            moduleRows.forEach{mod->NexusDownloadSettingRow(mod,if(moduleFilter==mod)"✓" else ""){moduleFilter=mod;entry=null}}
        }
        NexusDownloadPlainField(localSearchTerms,{localSearchTerms=it},"Additional name or tags")
        NexusDownloadSettingRow("Done"){searchCriteria=false}
    }
}

@Composable internal fun NexusDownloadTextTabs(choices:List<String>,selected:String,onChoose:(String)->Unit){
    Row(Modifier.fillMaxWidth().height(45.dp).selectableGroup().padding(horizontal=12.dp),
        horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
        choices.forEach{choice->Column(Modifier.weight(1f).fillMaxHeight().selectable(selected==choice,role=Role.Tab,onClick={onChoose(choice)}),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
            Text(choice,color=if(choice==selected)NexusVisual.text else NexusVisual.muted,fontSize=13.sp,fontWeight=if(choice==selected)FontWeight.SemiBold else FontWeight.Normal)
            Spacer(Modifier.height(5.dp));Canvas(Modifier.size(4.dp)){drawCircle(if(choice==selected)NexusVisual.accent else Color.Transparent)}
        }}
    }
}

/** Understand explicit ordinary-language acquisition intent as a suggested
 * module policy, then let the owner correct it. Unknown scope stays a
 * selection rather than silently starting exhaustive collection. */
internal object NexusDownloadModulePolicy {
    val labels=linkedMapOf("selection" to "Acquire selected works",
        "exhaustive" to "Acquire all complete works",
        "preference" to "Acquire according to my preferences",
        "storage-aware" to "Acquire all smaller works; preferences for costly ones")
    fun infer(description:String):String{
        val words=description.lowercase()
        return when{
            listOf("small files","storage cost","storage-aware","size and preference","low storage").any{it in words}->"storage-aware"
            listOf("my taste","my preferences","according to taste","prefer").any{it in words}->"preference"
            listOf("all works","all files","everything","every release","all releases","complete catalogue").any{it in words}->"exhaustive"
            else->"selection"
        }
    }
}

/** Browse actual existing folders in the one permanent Library. No path is
 * created or admitted by a typed string or account name. */
@Composable private fun NexusDownloadFolderPicker(module:String,close:()->Unit,saved:(NexusDownloadV11Store.Destination)->Unit){
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var path by rememberSaveable(module){mutableStateOf("/")}
    var page by remember{mutableIntStateOf(1)}
    var folders by remember{mutableStateOf<List<NexusDownloadV11Library.Folder>>(emptyList())}
    var more by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var failure by remember{mutableStateOf<String?>(null)}
    var retry by remember{mutableIntStateOf(0)}
    LaunchedEffect(path,page,retry){
        busy=true;failure=null
        try{
            val observed=runInterruptible(Dispatchers.IO){NexusDownloadV11Library.folderPage(app,path,page)}
            folders=if(page==1)observed.entries else (folders+observed.entries).distinctBy{it.path}
            more=observed.more
        }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
        catch(_:Exception){failure="Could not open this Library folder."}
        finally{busy=false}
    }
    Dialog(onDismissRequest={if(!busy)close()},properties=DialogProperties(usePlatformDefaultWidth=false)){
        Column(Modifier.fillMaxWidth().fillMaxHeight(.82f).background(NexusVisual.canvas)
            .windowInsetsPadding(WindowInsets.safeDrawing).padding(18.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text("Library destination",Modifier.weight(1f),fontSize=18.sp,color=NexusVisual.text,fontWeight=FontWeight.SemiBold)
                NexusFloatingAction("Close","Close destination picker"){if(!busy)close()}
            }
            Text(path,color=NexusVisual.muted,fontSize=13.sp)
            if(path!="/")NexusDownloadSettingRow("Parent folder"){if(!busy){path=path.substringBeforeLast('/').ifBlank{"/"};page=1;folders=emptyList();more=false}}
            LazyColumn(Modifier.weight(1f).fillMaxWidth()){
                items(folders,key={it.path}){folder->NexusDownloadSettingRow(folder.name){if(!busy){path=folder.path;page=1;folders=emptyList();more=false}}}
                if(more)item(key="folder-frontier"){LaunchedEffect(page,busy){if(!busy)page++};Text("Loading folders…",color=NexusVisual.muted)}
                if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth().height(1.dp))}
                failure?.let{message->item{Text(message,color=NexusVisual.error);NexusDownloadSettingRow("Retry"){page=1;folders=emptyList();failure=null;retry++}}}
            }
            if(!busy&&path!="/"&&failure==null)NexusDownloadSettingRow("Use this folder","✓"){
                busy=true;scope.launch{
                    try{
                        val binding=runInterruptible(Dispatchers.IO){NexusDownloadV11Library.bindFolder(app,module,path).also{NexusDownloadV11Runtime.kickReceiving(app,module)}}
                        saved(binding)
                    }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                    catch(_:Exception){failure="This existing folder could not be verified."}
                    finally{busy=false}
                }
            }
        }
    }
}
