package com.asterion.nexus

import com.ailm.android.runtime.PersonalRating

import android.content.Context
import android.net.Uri
import android.widget.ImageView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
    fun active(section:String):String=when{
        sourceId(section)!=null->section.substringBefore("|")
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
                                       close:()->Unit,done:(String?)->Unit){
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
                else if(isMagnet||chosen=="Torrents")done("Torrents")
                else if(found.isEmpty())error="No exact work was resolved. Try another source."
                else candidates=found

            }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
            catch(_:Exception){error="Could not identify or admit this request. Nothing has been marked acquired."}
            finally{busy=false}
        }
    }
    AlertDialog(onDismissRequest={if(!busy)close()},title={Text(if(registerOnly)"Add website" else "Acquire a work")},text={
        Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
            OutlinedTextField(address,{address=it},label={Text(if(registerOnly)"Website address" else "Work link or magnet")},enabled=!busy,singleLine=true)
            NexusDownloadModuleSelect(modules,module,{module=it},!busy)
            if(registerOnly)OutlinedTextField(title,{title=it},label={Text("Website name (optional)")},enabled=!busy,singleLine=true)
            Text(if(registerOnly)"Future releases are tracked automatically." else "This request does not subscribe to the website.",style=MaterialTheme.typography.bodySmall)
            if(candidates.isNotEmpty()){
                Text("Choose the exact work",style=MaterialTheme.typography.titleSmall)
                LazyColumn(Modifier.heightIn(max=200.dp)){
                    items(candidates,key={it.id}){work->
                        TextButton(enabled=!busy,onClick={
                            busy=true;scope.launch{
                                try{
                                    runInterruptible(Dispatchers.IO){NexusDownloadV11Runtime.selectUser(app,work){Thread.currentThread().isInterrupted}}
                                    done(module)
                                }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                                catch(_:Exception){error="Could not resolve this work."}
                                finally{busy=false}
                            }
                        }){Text(work.title)}
                    }
                }
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        }
    },confirmButton={TextButton(enabled=!busy&&address.isNotBlank(),onClick={act(registerOnly)}){Text(if(registerOnly)"Add website" else "Acquire")}},
        dismissButton={TextButton(enabled=!busy,onClick=close){Text("Cancel")}})
}
@Composable private fun NexusDownloadModuleSelect(modules:List<String>,selected:String?,onChoice:(String?)->Unit,enabled:Boolean=true,all:Boolean=false){
    var menu by remember{mutableStateOf(false)}
    Box{
        OutlinedButton(enabled=enabled,onClick={menu=true}){Text(selected?:if(all)"All modules" else "Choose module")}
        DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
            if(all)DropdownMenuItem(text={Text("All modules")},onClick={menu=false;onChoice(null)})
            modules.forEach{module->DropdownMenuItem(text={Text(module)},onClick={menu=false;onChoice(module)})}
        }
    }
}

private data class DownloadWorkCard(val work:NexusDownloadV11Contract.Work,val state:String,val total:Int,val verified:Int,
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
private data class DownloadCatalogueScope(val module:String?,val view:String,val source:String?,
                                          val query:String?,val observed:Boolean,val feed:String)
private data class DownloadSourceCoverage(val history:NexusDownloadV11Store.Position,val releases:NexusDownloadV11Store.Position,
    val historyHealth:NexusDownloadV11SourceHealth.Observation?,val releaseHealth:NexusDownloadV11SourceHealth.Observation?)
private fun readDownloadSourceCoverage(app:Context,store:NexusDownloadV11Store,source:NexusDownloadV11Contract.Source)=DownloadSourceCoverage(
    store.position(source.id,source.module,NexusDownloadV11Contract.Scope.HISTORY),
    store.position(source.id,source.module,NexusDownloadV11Contract.Scope.RELEASES),
    NexusDownloadV11SourceHealth.observed(app,source,NexusDownloadV11Contract.Scope.HISTORY),
    NexusDownloadV11SourceHealth.observed(app,source,NexusDownloadV11Contract.Scope.RELEASES))
private fun sourceHealthLine(status:DownloadSourceCoverage?):String?{
    if(status==null)return null
    val current=listOfNotNull(
        status.historyHealth?.let{"History" to it},
        status.releaseHealth?.let{"New releases" to it})
    val unavailable=current.filter{it.second.state==NexusDownloadV11SourceHealth.State.UNAVAILABLE}
    val incomplete=current.filter{it.second.state==NexusDownloadV11SourceHealth.State.INCOMPLETE}
    return when{
        unavailable.isNotEmpty()->unavailable.joinToString(" and "){it.first}+" check unavailable · automatic retry"
        incomplete.isNotEmpty()->incomplete.joinToString(" and "){it.first}+" observation incomplete · will retry"
        else->null
    }
}
@Composable internal fun NexusDownloadV11Pane(section:String,onRoute:(String)->Unit,onOpen:(Uri,String,String,Int)->Unit){
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val active=NexusDownloadRoutes.active(section)
    val directory=active=="Modules"
    val suggestions=active=="Suggestions"
    val global=active=="Search"
    val fixedModule=active.takeIf{it.startsWith("Download:")}?.substringAfter(':')
    var moduleFilter by rememberSaveable(section){mutableStateOf(fixedModule)}
    var view by rememberSaveable(section){mutableStateOf(NexusDownloadRoutes.subview(section)?:when(fixedModule){"Artworks"->"Pixiv";"Books"->"Written";"Audio"->"Music";else->"All"})}
    var entry by rememberSaveable(section){mutableStateOf(NexusDownloadRoutes.sourceId(section))}
    var openingSource by rememberSaveable(section){mutableStateOf(NexusDownloadRoutes.sourceId(section)!=null)}
    var query by rememberSaveable(section){mutableStateOf("")}
    var localQuery by rememberSaveable(section){mutableStateOf("")}
    var register by remember{mutableStateOf(false)}
    var acquire by remember{mutableStateOf(false)}
    var recoveryAddress by remember{mutableStateOf("")}
    var recoveryModule by remember{mutableStateOf<String?>(null)}
    var custom by remember{mutableStateOf(false)}
    var editingModule by remember{mutableStateOf<NexusDownloadV11Store.EntryModule?>(null)}
    var customModules by remember{mutableStateOf<List<NexusDownloadV11Store.EntryModule>>(emptyList())}
    var customPolicy by remember{mutableStateOf<String?>(null)}
    var folderModule by remember{mutableStateOf<String?>(null)}
    var folderBinding by remember{mutableStateOf<NexusDownloadV11Store.Destination?>(null)}
    var torrentHold by remember{mutableStateOf(false)}
    var openingOutputs by remember{mutableStateOf<List<NexusDownloadV11Contract.Receipt>?>(null)}
    var openingBusy by remember{mutableStateOf(false)}
    var naming by remember{mutableStateOf("")}
    var description by remember{mutableStateOf("")}
    var modules by remember{mutableStateOf(NexusDownloadV11Contract.modules)}
    var sites by remember{mutableStateOf<List<NexusDownloadV11Contract.Source>>(emptyList())}
    var workRows by remember{mutableStateOf<List<DownloadWorkCard>>(emptyList())}
    var searching by remember{mutableStateOf(false)}
    var searched by rememberSaveable(section){mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    var refresh by remember{mutableIntStateOf(0)}
    var pageRequest by remember{mutableIntStateOf(0)}
    var catalogueReload by remember{mutableIntStateOf(0)}
    var loadedScope by remember{mutableStateOf<DownloadCatalogueScope?>(null)}
    var loadedGeneration by remember{mutableIntStateOf(-1)}
    var frontier by remember{mutableStateOf<NexusDownloadV11Store.CatalogueCursor?>(null)}
    var pageBusy by remember{mutableStateOf(false)}
    var updatesAvailable by remember{mutableStateOf(false)}
    var sourceCoverage by remember{mutableStateOf<Map<String,DownloadSourceCoverage>>(emptyMap())}
    var accessSourceId by rememberSaveable(section){mutableStateOf<String?>(null)}
    var sourceSelector by remember{mutableStateOf(false)}
    var feed by rememberSaveable(section){mutableStateOf("For you")}
    val catalogueList=rememberLazyListState()
    var more by remember{mutableStateOf(false)}
    var selectedWork by remember{mutableStateOf<NexusDownloadV11Contract.Work?>(null)}
    LaunchedEffect(Unit){withContext(Dispatchers.IO){NexusGameInstall.cleanup(app)}}
    var objectiveOpen by remember{mutableStateOf(false)}
    var editingObjective by remember{mutableStateOf<NexusDownloadV11Store.Objective?>(null)}
    var objectiveSubject by rememberSaveable{mutableStateOf("")}
    var objectiveAliases by rememberSaveable{mutableStateOf("")}
    var objectiveKind by rememberSaveable{mutableStateOf("person")}
    var objectiveBinding by remember{mutableStateOf<JSONArray?>(null)}
    var objectiveBoundName by remember{mutableStateOf<String?>(null)}
    var objectiveScope by rememberSaveable{mutableStateOf("past+future")}
    var objectiveModule by rememberSaveable{mutableStateOf(fixedModule)}
    var objectives by remember{mutableStateOf<List<NexusDownloadV11Store.Objective>>(emptyList())}
    var referenceSites by remember{mutableStateOf<Map<String,String>>(emptyMap())}
    var removalSuggestions by remember{mutableStateOf<List<NexusDownloadV11SourceReview.Recommendation>>(emptyList())}
    LaunchedEffect(suggestions,moduleFilter,refresh){
        if(suggestions){
            removalSuggestions=withContext(Dispatchers.IO){
                runCatching{NexusDownloadV11SourceReview.suggestions(app)}.getOrDefault(emptyList())
            }.filter{moduleFilter==null||it.module==moduleFilter}
        }
    }
    var followAddress by rememberSaveable(view){mutableStateOf("")}
    var followSourceId by remember{mutableStateOf<String?>(null)}
    var followExpectedArtist by remember{mutableStateOf<String?>(null)}
    var followOpen by remember{mutableStateOf(false)}
    var followDesired by remember{mutableStateOf(true)}
    var followBusy by remember{mutableStateOf(false)}
    var followRefresh by remember{mutableIntStateOf(0)}
    var artistMode by rememberSaveable(section){mutableStateOf(false)}
    var selectedArtistId by rememberSaveable(section){mutableStateOf<String?>(null)}
    var selectedArtistName by rememberSaveable(section){mutableStateOf<String?>(null)}
    var artists by remember{mutableStateOf<List<NexusDownloadV11ArtCatalogue.Artist>>(emptyList())}
    var artistSnapshot by remember{mutableStateOf<NexusDownloadV11Artworks.ArtistDirectorySnapshot?>(null)}
    var artistBusy by remember{mutableStateOf(false)}
    var artistScope by remember{mutableStateOf("")}
    var artistRequested by rememberSaveable(view){mutableIntStateOf(80)}
    var moreArtists by remember{mutableStateOf(false)}
    var lastQuery by rememberSaveable(section){mutableStateOf("")}
    var canContinueSearch by remember{mutableStateOf(true)}
    var searchAwaitingSources by remember{mutableStateOf(false)}
    var searchCoverage by remember{mutableStateOf<List<NexusDownloadV11Store.SearchCoverage>>(emptyList())}
    var paused by remember(moduleFilter){mutableStateOf(false)}
    LaunchedEffect(directory){
        if(directory)withContext(Dispatchers.IO){
            runCatching{NexusDownloadV11Migration.restore(app)}
        }
        if(directory)refresh++
    }
    val tabs=when(fixedModule){"Artworks"->listOf("Pixiv","X","Other");"Books"->listOf("Written","Illustrated");"Audio"->listOf("Music","Sound");else->emptyList()}
    LaunchedEffect(moduleFilter,refresh){
        val listings=withContext(Dispatchers.IO){NexusDownloadV11Store(app).use{store->
            val sources=store.sources(moduleFilter)
            Triple(store.modules(),sources,sources.associate{source->source.id to readDownloadSourceCoverage(app,store,source)})
        }}
        modules=listings.first;sites=listings.second;sourceCoverage=listings.third
        if(openingSource){
            sites.firstOrNull{it.id==entry}?.let{source->
                NexusDownloadRoutes.sourceView(source)?.let{view=it}
                if(fixedModule=="Artworks"&&NexusDownloadRoutes.sourceView(source)==null)view="Other"
                openingSource=false
            }
        }
        if(searched&&lastQuery.isNotBlank()){
            canContinueSearch=if(NexusDownloadV11WatchPolicy.isResultKey(lastQuery))false else withContext(Dispatchers.IO){
                NexusDownloadV11Runtime.searchCanContinue(app,moduleFilter,entry,lastQuery)
            }
            searchCoverage=withContext(Dispatchers.IO){NexusDownloadV11Store(app).use{it.searchCoverage(moduleFilter,entry,lastQuery)}}
        }else searchCoverage=emptyList()
        if(fixedModule!=null)paused=withContext(Dispatchers.IO){NexusDownloadV11Runtime.paused(app,fixedModule)}
        val objectiveSnapshot=withContext(Dispatchers.IO){NexusDownloadV11Store(app).use{store->
            val rows=store.objectives(moduleFilter).filterNot{o->
                if(o.action!="review-legacy-torrent")false else{
                    val retained=runCatching{JSONObject(o.metadata).optString("legacyTorrentWork")}.getOrDefault("")
                    retained.isNotBlank()&&store.status(retained).selectedTotal>0
                }
            }
            rows to rows.mapNotNull{o->store.referenceSite(o.id)?.siteUrl?.let{o.id to (runCatching{Uri.parse(it).host}.getOrNull()?:it)}}.toMap()
        }}
        objectives=objectiveSnapshot.first;referenceSites=objectiveSnapshot.second
        customModules=withContext(Dispatchers.IO){NexusDownloadV11Store(app).use{it.customModules()}}
        folderBinding=withContext(Dispatchers.IO){fixedModule?.let{module->NexusDownloadV11Store(app).use{it.destination(module,"default")}}}
        torrentHold=if(fixedModule=="Torrents")withContext(Dispatchers.IO){com.azrael.pixivdumpsync.TorrentSafetyGate.incidentHold(app)}else false
    }
    LaunchedEffect(artistMode,view,sites,query,followRefresh){
        if(!artistMode||fixedModule!="Artworks")return@LaunchedEffect
        val source=sites.firstOrNull{NexusDownloadRoutes.sourceView(it)==view}
        if(source==null){artists=emptyList();moreArtists=false;artistSnapshot=null;return@LaunchedEffect}
        val key=source.id+"|"+query
        if(artistScope!=key){artistScope=key;artists=emptyList();artistRequested=80;artistSnapshot=null}
        // Watch only the local authoritative complete roster head. A new
        // edition (including external unfollows) refreshes the directory;
        // unchanged roster and scroll position do not reread prior pages.
        while(true){
            val next=withContext(Dispatchers.IO){NexusDownloadV11Artworks.artistSnapshot(app,source)}
            if(next!=artistSnapshot){
                artistSnapshot=next;artists=emptyList();artistRequested=80;moreArtists=next!=null
            }
            kotlinx.coroutines.delay(3000)
        }
    }
    LaunchedEffect(artistMode,artistScope,artistSnapshot,artistRequested){
        val snapshot=artistSnapshot?:return@LaunchedEffect
        if(!artistMode||fixedModule!="Artworks")return@LaunchedEffect
        val source=sites.firstOrNull{NexusDownloadRoutes.sourceView(it)==view}?:return@LaunchedEffect
        val offset=artists.size
        val count=(artistRequested-offset).coerceAtLeast(0)
        if(count==0)return@LaunchedEffect
        artistBusy=true
        try{
            val rows=withContext(Dispatchers.IO){
                NexusDownloadV11Artworks.artists(app,source,offset,count+1,query.ifBlank{null},snapshot)
            }
            if(artistSnapshot==snapshot&&artists.size==offset){
                moreArtists=rows.size>count
                artists=artists+rows.take(count)
            }
        }finally{artistBusy=false}
    }
    fun matchesView(work:NexusDownloadV11Contract.Work,sources:List<NexusDownloadV11Contract.Source>):Boolean{
        val meta=runCatching{JSONObject(work.metadata)}.getOrDefault(JSONObject())
        if(meta.optString("resolvedTo").isNotBlank())return false
        if(searched&&NexusDownloadV11WatchPolicy.isResultKey(lastQuery))return true
        if(tabs.isEmpty())return true
        val source=sources.firstOrNull{it.id==work.sourceId}
        return when(fixedModule){
            "Artworks"->{
                val platform=source?.let(NexusDownloadRoutes::sourceView)?:meta.optString("site").takeIf{it in setOf("Pixiv","X")}
                    ?:runCatching{Uri.parse(meta.optString("workUrl")).host.orEmpty().lowercase()}.getOrDefault("").let{host->
                        when{host=="pixiv.net"||host.endsWith(".pixiv.net")->"Pixiv"
                            host=="x.com"||host.endsWith(".x.com")||host=="twitter.com"||host.endsWith(".twitter.com")->"X"
                            else->"Other"}
                    }
                val matchingArtist=selectedArtistId?.let{meta.optString("artistId")==it}?:true
                val matchingFeed=searched||localQuery.isNotBlank()||selectedArtistId!=null||when(feed){
                    "For you"->meta.optBoolean("platformRecommendation")||meta.optBoolean("observedPlatformRecommendation")||meta.optString("scope")=="recommendation"
                    "Following"->meta.optBoolean("observedFollowingFeed")||meta.optString("scope")=="following"
                    else->true
                }
                platform==view&&matchingFeed&&matchingArtist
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
    fun refreshData(){
        refresh++
    }
    fun resetCatalogue(){
        catalogueReload++;updatesAvailable=false
    }
    fun clearSearch(){
        searched=false;lastQuery="";localQuery="";selectedArtistId=null;selectedArtistName=null;error=null;resetCatalogue()
    }
    val catalogueScope=DownloadCatalogueScope(moduleFilter,view,entry,
        if(searched)lastQuery.ifBlank{null}else localQuery.ifBlank{null},searched,feed)
    fun statusCard(store:NexusDownloadV11Store,work:NexusDownloadV11Contract.Work):DownloadWorkCard{
        val state=store.status(work.id)
        return DownloadWorkCard(work,state.state,state.total,state.verified,state.error,state.stagedBytes,
            if(torrentWork(work))NexusDownloadV11Torrents.progress(app,work)else emptyList(),
            state.selectedTotal,state.selectedVerified,state.selectionComplete,state.retryAt)
    }
    // A changed scope starts an exact new catalogue frontier. Appending
    // older windows never rescans every previous row or decodes its members.
    LaunchedEffect(section,catalogueScope,pageRequest,catalogueReload){
        if(directory)return@LaunchedEffect
        val initial=loadedScope!=catalogueScope||loadedGeneration!=catalogueReload
        val append=!initial&&frontier!=null
        if(!initial&&!append&&workRows.isNotEmpty())return@LaunchedEffect
        if(initial){frontier=null;workRows=emptyList();more=false;updatesAvailable=false}
        pageBusy=true
        try{
            val seen=if(append)workRows.mapTo(hashSetOf()){it.work.id}else emptySet()
            val oldFrontier=if(append)frontier else null
            val window=runInterruptible(Dispatchers.IO){
                NexusDownloadV11Store(app).use{store->
                    val actualSources=store.sources(catalogueScope.module)
                    val rows=mutableListOf<DownloadWorkCard>()
                    var next=oldFrontier
                    do{
                        if(Thread.currentThread().isInterrupted)throw InterruptedException()
                        val slice=store.catalogueSlice(catalogueScope.module,catalogueScope.source,catalogueScope.query,
                            catalogueScope.observed,next,80)
                        slice.rows.forEach{work->
                            val meta=runCatching{JSONObject(work.metadata)}.getOrDefault(JSONObject())
                            if(work.id !in seen&&matchesView(work,actualSources)&&
                                (!suggestions||meta.optBoolean("preferenceExploration")||
                                    meta.optString("preferenceProjection")==NexusDownloadV11Preference.SCHEMA&&
                                        (meta.optBoolean("preferenceEligible")||PersonalRating.isScore(meta.optInt("suggestedRating",PersonalRating.UNRATED)))||
                                    work.module=="Games"))
                                rows.add(statusCard(store,work))
                        }
                        next=slice.next
                    }while(rows.size<80&&next!=null)
                    rows to next
                }
            }
            if(append)workRows=(workRows+window.first).distinctBy{it.work.id}
            else workRows=window.first
            frontier=window.second;more=window.second!=null;loadedScope=catalogueScope;loadedGeneration=catalogueReload
        }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
        catch(_:Exception){error="Catalogue unavailable. Retry without changing the saved work."}
        finally{pageBusy=false}
    }
    // Read only rows actually visible and refresh actual verification and
    // transfer receipts; a background page commit never moves the viewport.
    LaunchedEffect(section,catalogueScope){
        while(!directory){
            delay(3000L)
            val keys=catalogueList.layoutInfo.visibleItemsInfo.mapNotNull{(it.key as? String)?.takeIf{it.startsWith("work:")}?.removePrefix("work:")}
            val rows=workRows.filter{it.work.id in keys}
            if(rows.isNotEmpty()){
                try{
                    val updated=withContext(Dispatchers.IO){NexusDownloadV11Store(app).use{store->
                        rows.associate{row->row.work.id to statusCard(store,row.work)}
                    }}
                    workRows=workRows.map{updated[it.work.id]?:it}
                }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                catch(_:Exception){/* Retain last observed receipt; retry visible status next tick. */}
            }
            val focused=sites.firstOrNull{it.id==entry}?:if(fixedModule=="Artworks")sites.firstOrNull{NexusDownloadRoutes.sourceView(it)==view}else null
            if(focused!=null){
                val coverage=withContext(Dispatchers.IO){NexusDownloadV11Store(app).use{store->readDownloadSourceCoverage(app,store,focused)}}
                sourceCoverage=sourceCoverage+(focused.id to coverage)
            }
            if(fixedModule=="Torrents")torrentHold=withContext(Dispatchers.IO){com.azrael.pixivdumpsync.TorrentSafetyGate.incidentHold(app)}
        }
    }
    DisposableEffect(app,section){
        val uri=Uri.parse("content://"+app.packageName+".download-events/revision11")
        val handler=android.os.Handler(android.os.Looper.getMainLooper())
        var pending=false
        val update=Runnable{
            pending=false;updatesAvailable=true
            if(directory)refreshData()
            if(workRows.isEmpty()&&!pageBusy){loadedScope=null;frontier=null;pageRequest++}
        }
        val observer=object:android.database.ContentObserver(handler){
            override fun onChange(selfChange:Boolean){
                if(!pending)pending=handler.postDelayed(update,1200L)
            }
        }
        runCatching{app.contentResolver.registerContentObserver(uri,false,observer)}
        onDispose{handler.removeCallbacks(update);runCatching{app.contentResolver.unregisterContentObserver(observer)}}
    }
    LaunchedEffect(catalogueList,more,pageBusy,artistMode,moreArtists,artistBusy){
        snapshotFlow{catalogueList.layoutInfo.visibleItemsInfo.lastOrNull()?.key}.collectLatest{key->
            if(!pageBusy&&more&&!artistMode&&key=="more")pageRequest++
            else if(artistMode&&moreArtists&&!artistBusy&&key=="more-artists")artistRequested+=80
        }
    }
    fun openWork(id:String){
        scope.launch{
            try{
                val exact=withContext(Dispatchers.IO){NexusDownloadV11Store(app).use{it.work(id)}}
                    ?:error("Work no longer available")
                selectedWork=exact
            }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
            catch(_:Exception){error="The selected work changed. Reopen its catalogue entry."}
        }
    }
    fun search(){
        if(query.isBlank())return
        searching=true;searchAwaitingSources=false;error=null;searched=true
        val requestedQuery=query.trim()
        val selectedModule=moduleFilter;val selectedEntry=entry
        val continuing=lastQuery==requestedQuery
        lastQuery=requestedQuery;localQuery=""
        if(!continuing)resetCatalogue()
        scope.launch{
            try{
                var idleDelay=250L
                var previous=emptyList<String>()
                do {
                    val found=runInterruptible(Dispatchers.IO){
                        NexusDownloadV11Runtime.search(app,selectedModule,selectedEntry,requestedQuery){Thread.currentThread().isInterrupted}
                    }
                    if(moduleFilter!=selectedModule||entry!=selectedEntry||lastQuery!=requestedQuery||query.trim()!=requestedQuery)return@launch
                    canContinueSearch=withContext(Dispatchers.IO){NexusDownloadV11Runtime.searchCanContinue(app,selectedModule,selectedEntry,requestedQuery)}
                    searchAwaitingSources=canContinueSearch&&!withContext(Dispatchers.IO){
                        NexusDownloadV11Runtime.searchHasReadyWork(app,selectedModule,selectedEntry,requestedQuery)
                    }
                    val ids=found.map{it.id}
                    if(ids!=previous||!canContinueSearch){
                        resetCatalogue();refreshData()
                        idleDelay=250L
                    }else idleDelay=(idleDelay*2L).coerceAtMost(30_000L)
                    previous=ids
                    // A long or temporarily inaccessible catalogue remains
                    // resumable. No busy loop and no fixed page ceiling.
                    if(canContinueSearch)kotlinx.coroutines.delay(if(searchAwaitingSources)30_000L else idleDelay)
                }while(canContinueSearch&&moduleFilter==selectedModule&&entry==selectedEntry&&query.trim()==requestedQuery)
                if(previous.isEmpty())error="No qualifying downloadable media found in the observed sources."
            }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
            catch(_:Exception){error="Search was interrupted. Existing catalogue results remain available."}
            finally{searching=false}
        }
    }
    val siteAccess=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        val exact=sites.firstOrNull{it.id==accessSourceId}
        accessSourceId=null
        // Explicit sign-in success wakes only that source. Cancellation is
        // not an admission or permission to restart unrelated work.
        if(result.resultCode==android.app.Activity.RESULT_OK&&exact!=null){
            scope.launch{withContext(Dispatchers.IO){NexusDownloadV11Runtime.refreshSource(app,exact.id,exact.module)};refreshData()}
        }
    }
    val torrentImport=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null){
            scope.launch{
                try{
                    val imported=withContext(Dispatchers.IO){NexusDownloadV11Runtime.importTorrent(app,uri,moduleFilter?.takeUnless{it=="Torrents"})}
                    if(imported.size==1&&imported.single().members.isNotEmpty())selectedWork=imported.single()
                    refreshData();resetCatalogue()
                }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                catch(_:Exception){error="Could not read the torrent descriptor."}
            }
        }
    }
    if(register)NexusDownloadV11PasteDialog(initialModule=moduleFilter,registerOnly=true,close={register=false},done={register=false;refreshData();resetCatalogue()})
    if(acquire)NexusDownloadV11PasteDialog(initialAddress=recoveryAddress,initialModule=recoveryModule?:moduleFilter,
        close={acquire=false;recoveryAddress="";recoveryModule=null},done={acquire=false;recoveryAddress="";recoveryModule=null;refreshData();resetCatalogue()})
    fun openReceipt(receipt:NexusDownloadV11Contract.Receipt){
        openingBusy=true
        scope.launch{
            try{
                val opened=runInterruptible(Dispatchers.IO){
                    NexusDownloadV11Library.open(app,receipt){Thread.currentThread().isInterrupted}
                }
                openingOutputs=null;onOpen(opened.uri,opened.mime,opened.name,-1)
            }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
            catch(_:Exception){error="The saved original could not be verified now. Nothing was reacquired."}
            finally{openingBusy=false}
        }
    }
    openingOutputs?.let{receipts->
        AlertDialog(onDismissRequest={if(!openingBusy)openingOutputs=null},title={Text("Open saved originals")},text={
            LazyColumn(Modifier.heightIn(max=300.dp)){
                items(receipts,key={it.account+":"+it.remoteId}){receipt->
                    TextButton(enabled=!openingBusy,onClick={openReceipt(receipt)}){Text(receipt.path.substringAfterLast('/'))}
                }
            }
        },confirmButton={TextButton(enabled=!openingBusy,onClick={openingOutputs=null}){Text("Close")}})
    }
    folderModule?.let{module->NexusDownloadFolderPicker(module,{folderModule=null}){
        folderBinding=it;folderModule=null;refreshData()
        if(directory)onRoute("Download:"+module)
    }}
    if(custom)AlertDialog(onDismissRequest={custom=false},title={Text(if(editingModule==null)"New module" else "Edit module")},text={
        Column{
            OutlinedTextField(naming,{naming=it},enabled=editingModule==null,label={Text("Name")},singleLine=true)
            OutlinedTextField(description,{description=it},label={Text("Description (optional)")})
            val selection=customPolicy?:"selection"
            Text("Acquisition preference",style=MaterialTheme.typography.titleSmall)
            Column{NexusDownloadModulePolicy.labels.forEach{(policy,label)->
                Row(Modifier.fillMaxWidth().clickable{customPolicy=policy},verticalAlignment=Alignment.CenterVertically){
                    RadioButton(selected=selection==policy,onClick={customPolicy=policy});Text(label)
                }
            }}
        }
    },confirmButton={TextButton(enabled=naming.isNotBlank(),onClick={
        scope.launch{
            try{
                val existing=withContext(Dispatchers.IO){NexusDownloadV11Store(app).use{store->
                    store.putModule(naming.trim(),description.trim(),customPolicy?:"selection")
                    store.destination(naming.trim(),"default")
                }.also{NexusDownloadV11Runtime.kickReceiving(app,naming.trim())}}
                custom=false
                // Editing acquisition policy does not reopen or replace an
                // already owner-selected permanent receiving folder.
                if(existing==null)folderModule=naming.trim()
                refreshData()
            }catch(_:Exception){error="Could not save this module."}
        }
    }){Text("Create")}},dismissButton={TextButton(onClick={custom=false}){Text("Cancel")}})
    selectedWork?.let{work->
        var installable by remember(work.id){mutableStateOf<NexusGameInstall.Admission?>(null)}
        LaunchedEffect(work.id,refresh){installable=withContext(Dispatchers.IO){
            runCatching{NexusGameInstall.admission(app,work.id)}.getOrNull()
        }}
        var selectedModule by remember(work.id){mutableStateOf(work.module.takeUnless{it=="Unassigned"})}
        val torrent=torrentWork(work)
        val legacySelection=remember(work.id){
            runCatching{JSONObject(work.metadata).optJSONArray("legacySelectedIndices")?.let{a->(0 until a.length()).map{a.getInt(it)}.toSet()}.orEmpty()}.getOrDefault(emptySet())
        }
        val checked=remember(work.id){mutableStateMapOf<String,Boolean>().apply{
            if(legacySelection.isNotEmpty())work.members.forEach{member->
                if(runCatching{JSONObject(member.metadata).getInt("index") in legacySelection}.getOrDefault(false))put(member.id,true)
            }
        }}
        val destinations=remember(work.id){mutableStateMapOf<String,String>()}
        val selectedIds=work.members.filter{checked[it.id]==true}.map{it.id}
        val receivingModules=modules.filterNot{it=="Torrents"}
        val destinationReady=selectedIds.all{id->
            val original=work.members.first{it.id==id}
            (destinations[id]?:original.destinationModule) in receivingModules
        }
        AlertDialog(onDismissRequest={selectedWork=null},title={Text(work.title)},text={
            Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                if(work.module=="Unassigned")NexusDownloadModuleSelect(modules,selectedModule,{selectedModule=it})
                Text(if(work.completeInventory)"Complete source inventory" else "Source inventory is still being resolved")
                Text(work.edition.takeIf{it.isNotBlank()}?:"Edition not yet established")
                if(legacySelection.isNotEmpty())Text("Previous selection restored. Confirm the current Library destination for each file.",style=MaterialTheme.typography.bodySmall)
                if(work.members.isNotEmpty()){
                    Text(if(torrent)"Choose the files you want from this torrent" else work.members.size.toString()+" required originals")
                    // Torrent descriptors can contain unrelated and already
                    // owned files. No whole-descriptor selection is implied.
                    LazyColumn(Modifier.heightIn(max=280.dp)){
                        items(work.members,key={it.id}){member->
                            Column(Modifier.fillMaxWidth().padding(vertical=4.dp)){
                                if(torrent){
                                    Row(verticalAlignment=Alignment.CenterVertically){
                                        Checkbox(checked=checked[member.id]==true,onCheckedChange={checked[member.id]=it})
                                        Column(Modifier.weight(1f)){
                                            Text(member.relativePath,maxLines=3,overflow=TextOverflow.Ellipsis)
                                            member.bytes?.let{Text(android.text.format.Formatter.formatFileSize(app,it),style=MaterialTheme.typography.bodySmall)}
                                            NexusDownloadMemberEvidence(work.id,member)
                                        }
                                    }
                                    if(checked[member.id]==true){
                                        val target=destinations[member.id]?:member.destinationModule?.takeIf{it in receivingModules}
                                        if(target==null||member.destinationModule !in receivingModules)
                                            NexusDownloadModuleSelect(receivingModules,target,{choice->choice?.let{destinations[member.id]=it}})
                                        else Text("Library: "+target,style=MaterialTheme.typography.bodySmall)
                                    }
                                }else {
                                    Text(member.name,maxLines=2)
                                    NexusDownloadMemberEvidence(work.id,member)
                                }
                            }
                        }
                    }
                }else if(torrent){
                    Text("Waiting for the torrent's verified file list. No files have been selected.",style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick={
                        selectedWork=null
                        scope.launch{
                            try{
                                val resolved=runInterruptible(Dispatchers.IO){
                                    NexusDownloadV11Runtime.resolveTorrent(app,work,stop={Thread.currentThread().isInterrupted})
                                }
                                val exact=resolved.singleOrNull{it.completeInventory&&it.members.isNotEmpty()}
                                if(exact!=null)selectedWork=exact
                                else error="The file list is not yet available. Metadata recovery will continue."
                                refreshData()
                            }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                            catch(_:Exception){error="The torrent's file list is not yet available. Try again when peers respond."}
                        }
                    }){Text("Resolve file list")}
                }
            }
        },confirmButton={if(installable!=null){TextButton(onClick={
            try{NexusGameInstall.open(app,checkNotNull(installable));selectedWork=null}
            catch(problem:Exception){error=problem.message?:"Android installer unavailable"}
        }){Text("Install on this phone")}}else TextButton(enabled=selectedModule!=null&&(!torrent||selectedIds.isNotEmpty()&&destinationReady&&work.completeInventory),onClick={
            val chosen=checkNotNull(selectedModule)
            selectedWork=null
            scope.launch{
                try{runInterruptible(Dispatchers.IO){
                    if(torrent){
                        val exact=work.copy(members=work.members.map{member->
                            if(member.id in selectedIds&&destinations.containsKey(member.id))
                                member.copy(destinationModule=destinations[member.id])
                            else member
                        })
                        NexusDownloadV11Runtime.selectUserMembers(app,exact,selectedIds){Thread.currentThread().isInterrupted}
                    }else NexusDownloadV11Runtime.selectUser(app,work.copy(module=chosen)){Thread.currentThread().isInterrupted}
                };refreshData()}
                catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                catch(_:Exception){error="Could not select the work. Retry from its catalogue."}
            }
        }){Text(if(torrent)"Acquire "+selectedIds.size+" selected" else if(work.module=="Games")"Select game" else "Acquire")}},dismissButton={TextButton(onClick={selectedWork=null}){Text("Close")}})
    }
    if(followOpen)AlertDialog(onDismissRequest={if(!followBusy)followOpen=false},title={Text(if(followDesired)"Follow artist" else "Unfollow artist")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedTextField(followAddress,{followAddress=it},enabled=!followBusy,label={Text(if((sites.firstOrNull{it.id==followSourceId}?.let(NexusDownloadRoutes::sourceView)?:view)=="Pixiv")"Pixiv profile URL or user ID" else "X profile URL or handle")})
            Text("Applies to your actual connected account.",style=MaterialTheme.typography.bodySmall)
            if(followBusy)LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    },confirmButton={TextButton(enabled=followAddress.isNotBlank()&&!followBusy,onClick={
        val source=sites.firstOrNull{it.id==followSourceId}?:sites.firstOrNull{NexusDownloadRoutes.sourceView(it)==view}
        if(source==null){error="Website not connected";followOpen=false}
        else {
            followBusy=true
            scope.launch{
                try{
                    withContext(Dispatchers.IO){NexusDownloadV11Artworks.changeFollowing(app,source,followAddress,followDesired,followExpectedArtist){Thread.currentThread().isInterrupted}}
                    followOpen=false;followRefresh++;refreshData()
                }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                catch(problem:Exception){error=problem.message?:"The website relationship could not be verified"}
                finally{followBusy=false}
            }
        }
    }){Text(if(followDesired)"Follow" else "Unfollow")}},dismissButton={TextButton(enabled=!followBusy,onClick={followOpen=false}){Text("Cancel")}})

    if(objectiveOpen)AlertDialog(onDismissRequest={objectiveOpen=false},title={Text(if(objectiveModule=="Games")"Discover a game" else "Monitor a subject")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            NexusDownloadModuleSelect(modules,objectiveModule,{objectiveModule=it})
            OutlinedTextField(objectiveSubject,{objectiveSubject=it},label={Text(if(objectiveModule=="Games")"Game or series title" else "Name or title")})
            OutlinedTextField(objectiveAliases,{objectiveAliases=it},label={Text("Other names (optional)")},supportingText={Text("Separate names with commas.")})
            if(objectiveModule!="Games"){
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    listOf("person" to "Person","title" to "Title","character" to "Character","series" to "Series").forEach{(kind,label)->
                        FilterChip(selected=objectiveKind==kind,onClick={objectiveKind=kind},label={Text(label)})
                    }
                }
            }
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                FilterChip(selected=objectiveScope=="past+future",onClick={objectiveScope="past+future"},label={Text("Past and future")})
                FilterChip(selected=objectiveScope=="future",onClick={objectiveScope="future"},label={Text("Future only")})
            }
            Text(if(objectiveModule=="Games")"Find matching releases for review. New games require selection; only an already selected exact game receives compatible maintenance."
                else "Finds publications by this subject and considers them under the ordinary module acquisition rules. Monitoring does not select every work.",style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={TextButton(enabled=objectiveSubject.isNotBlank()&&objectiveModule!=null,onClick={
        val chosen=checkNotNull(objectiveModule);val subject=objectiveSubject.trim()
        scope.launch{
            withContext(Dispatchers.IO){
                val id=editingObjective?.id?:NexusCorpusProtocol.digest("v11-objective:"+chosen+":"+subject.lowercase())
                val facts=runCatching{JSONObject(editingObjective?.metadata?:"{}")}.getOrDefault(JSONObject())
                if(objectiveScope=="future"&&(editingObjective?.scope!="future"||editingObjective?.subject!=subject||facts.optLong("since",0L)<=0L))
                    facts.put("since",System.currentTimeMillis())
                val aliases=objectiveAliases.split(',').map(String::trim).filter(String::isNotBlank).distinct()
                if(chosen=="Games"){facts.remove("exceptions");facts.put("subjectKind","title")}
                else {
                    facts.put("subjectKind",objectiveKind)
                    val selected=objectiveBinding
                    if(objectiveKind=="person"&&selected!=null&&objectiveBoundName==subject)
                        facts.put("verifiedSubjectBindings",selected)
                    else if(editingObjective?.subject!=subject||objectiveKind!="person")facts.remove("verifiedSubjectBindings")
                }
                val maintained=editingObjective?.let{NexusDownloadV11SubjectPolicy.maintainsSelectedBook(it)}==true
                val action=when{
                    chosen=="Games"->NexusDownloadV11WatchPolicy.ACTION
                    maintained->"maintain"
                    else->NexusDownloadV11SubjectPolicy.MONITOR
                }
                val objective=NexusDownloadV11Store.Objective(id,chosen,subject,aliases,objectiveScope,action,facts.toString(),editingObjective?.enabled?:true)
                NexusDownloadV11Store(app).use{it.putObjective(objective)}
                NexusDownloadV11Runtime.objectiveChanged(app,objective)
            };objectiveOpen=false;editingObjective=null;refreshData()
        }
    }){Text(if(objectiveModule=="Games")"Discover" else "Save")}},dismissButton={TextButton(onClick={objectiveOpen=false}){Text("Cancel")}})
    if(directory){
        LazyVerticalGrid(columns=GridCells.Adaptive(154.dp),contentPadding=PaddingValues(14.dp),
            horizontalArrangement=Arrangement.spacedBy(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            item(span={androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan)}){
                Column{
                    Text("Download",style=MaterialTheme.typography.headlineSmall)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        TextButton(onClick={register=true}){Text("Add website")}
                        TextButton(onClick={acquire=true}){Text("Acquire a work")}
                        TextButton(onClick={editingModule=null;naming="";description="";customPolicy=null;custom=true}){Text("New module")}
                    }
                    error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
                }
            }
            items(modules,key={it}){name->
                Card(Modifier.fillMaxWidth().clickable{onRoute("Download:"+name)},shape=RoundedCornerShape(14.dp)){
                    Column(Modifier.padding(16.dp).heightIn(min=70.dp)){
                        Text(name,style=MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(when(name){"Artworks"->"Pixiv · X";"Books"->"Written · Illustrated";"Audio"->"Music · Sound";"Torrents"->"All Library destinations";else->sites.count{it.module==name}.toString()+" websites"},style=MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        return
    }
    LazyColumn(state=catalogueList,contentPadding=PaddingValues(14.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
        item(key="heading"){
            Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text(fixedModule?:if(global)"Search the internet" else "Suggestions",style=MaterialTheme.typography.headlineSmall)
                if(global||suggestions)NexusDownloadModuleSelect(modules,moduleFilter,{moduleFilter=it;entry=null;clearSearch()},all=true)
                if(tabs.isNotEmpty())Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    tabs.forEach{tab->FilterChip(selected=view==tab,onClick={view=tab;entry=null;clearSearch()},label={Text(tab)})}
                }
                if(fixedModule!=null){
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        TextButton(onClick={register=true}){Text("Add website")}
                        TextButton(onClick={acquire=true}){Text("Acquire link")}
                        TextButton(onClick={
                            val old=paused
                            scope.launch{withContext(Dispatchers.IO){NexusDownloadV11Runtime.pause(app,fixedModule,!old)};paused=!old;refreshData()}
                        }){Text(if(paused)"Resume" else "Pause")}
                    }
                    if(fixedModule=="Artworks"){
                        Row{
                            FilterChip(selected=!artistMode,onClick={artistMode=false},label={Text("Feed")})
                            Spacer(Modifier.width(6.dp));FilterChip(selected=artistMode,onClick={artistMode=true},label={Text("Artists")})
                        }
                        if(!artistMode)Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            listOf("For you","Following","Catalogue").forEach{which->
                                FilterChip(selected=feed==which,onClick={feed=which;clearSearch()},label={Text(which)})
                            }
                        }
                    }
                    if(fixedModule=="Torrents"){
                        TextButton(onClick={torrentImport.launch(arrayOf("application/x-bittorrent","application/octet-stream"))}){Text("Import .torrent")}
                        if(torrentHold){
                            Text("Recovering automatically after an interrupted native operation. Saved progress is retained.",color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    customModules.firstOrNull{it.name==fixedModule}?.let{definition->
                        Text(definition.description,style=MaterialTheme.typography.bodySmall)
                        Text(folderBinding?.path?:"Choose an existing Library folder.",style=MaterialTheme.typography.bodySmall)
                        Row{
                            TextButton(onClick={editingModule=definition;naming=definition.name;description=definition.description;customPolicy=definition.policy;custom=true}){Text("Edit module")}
                            TextButton(onClick={folderModule=fixedModule}){Text("Choose Library folder")}
                        }
                    }
                    val filtered=sites.filter{tabs.isEmpty()||NexusDownloadRoutes.sourceView(it)?.let{v->v==view}!=false}
                    OutlinedButton(onClick={sourceSelector=true}){Text(sites.firstOrNull{it.id==entry}?.title?:"All websites")}
                    if(sourceSelector)NexusDownloadSourcePicker(filtered,entry,sourceCoverage,{sourceSelector=false}){selected->
                        sourceSelector=false;entry=selected?.id;clearSearch()
                    }
                    val accessSource=sites.firstOrNull{it.id==entry}?:if(fixedModule=="Artworks")sites.firstOrNull{NexusDownloadRoutes.sourceView(it)==view}else null
                    accessSource?.let{source->
                        val coverage=sourceCoverage[source.id]
                        Text(downloadCoverage(coverage),style=MaterialTheme.typography.bodySmall)
                        if(!source.enabled||paused)Text("Automatic acquisition paused",style=MaterialTheme.typography.bodySmall)
                        sourceHealthLine(coverage)?.let{Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)}
                        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                            TextButton(onClick={
                                accessSourceId=source.id
                                val intent=if(NexusDownloadRoutes.sourceView(source)=="Pixiv")
                                    android.content.Intent(app,com.azrael.pixivdumpsync.LoginActivity::class.java)
                                else android.content.Intent(app,com.azrael.galleryflow.SiteLoginActivity::class.java)
                                    .putExtra(com.azrael.galleryflow.SiteLoginActivity.EXTRA_URL,source.url)
                                siteAccess.launch(intent)
                            }){Text("Website access")}
                            TextButton(onClick={
                                scope.launch{
                                    withContext(Dispatchers.IO){NexusDownloadV11Runtime.refreshSource(app,source.id,source.module)}
                                    refreshData()
                                }
                            }){Text("Retry website")}
                            TextButton(onClick={
                                scope.launch{
                                    try{
                                        withContext(Dispatchers.IO){
                                            val updated=NexusDownloadV11Store(app).use{store->
                                                store.toggleSource(source.id,source.module)
                                            }
                                            if(updated.enabled)NexusDownloadV11Runtime.refreshSource(app,updated.id,updated.module)
                                        }
                                        refreshData()
                                    }catch(_:Exception){error="Could not change this website's acquisition preference."}
                                }
                            }){Text(if(source.enabled)"Pause new works" else "Resume website")}
                        }
                    }
                }
                selectedArtistName?.let{name->
                    Row(verticalAlignment=Alignment.CenterVertically){Text(name,Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                        TextButton(onClick={clearSearch();query=""}){Text("Clear artist")}}
                }
                TextButton(onClick={
                    editingObjective=null;objectiveOpen=true;objectiveSubject=query;objectiveModule=moduleFilter;objectiveAliases="";objectiveKind="person"
                    val exact=artists.firstOrNull{it.id==selectedArtistId&&it.handle==selectedArtistName}
                    objectiveBinding=if(exact!=null&&view in setOf("Pixiv","X"))
                        NexusDownloadV11SubjectPolicy.artistBindings(view,exact.id,exact.metadata.optJSONArray("verifiedProfileLinks")) else null
                    objectiveBoundName=exact?.handle
                }){Text(if(fixedModule=="Games")"Discover a game" else "Monitor a subject")}
                if(!suggestions){
                    OutlinedTextField(query,{query=it},label={Text(if(global)"Search the internet" else if(fixedModule=="Games")"Game title or alternate name" else "Tags, names, titles…")},singleLine=true,modifier=Modifier.fillMaxWidth())
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Button(enabled=!searching&&query.isNotBlank()&&(!searched||lastQuery!=query.trim()||canContinueSearch),onClick=::search){Text(if(searching)"Searching…" else if(searched&&lastQuery==query.trim())if(canContinueSearch)"Search more" else "Observed pages complete" else "Search")}
                        if(!global)TextButton(onClick={localQuery=query;lastQuery="";searched=false;resetCatalogue()}){Text("Filter catalogue")}
                        if(searched||localQuery.isNotBlank())TextButton(onClick={clearSearch()}){Text("Clear")}
                    }
                }
                if(searched&&lastQuery.isNotBlank()){
                    val scoped=searchCoverage.filter{c->sites.any{it.id==c.sourceId}}
                    val complete=scoped.count{it.complete}
                    val observed=scoped.sumOf{it.observedWorks.toLong()}
                    if(scoped.isNotEmpty())Text("$complete / ${scoped.size} checked websites reached their observed end · $observed observed matches",
                        style=MaterialTheme.typography.bodySmall)
                    if(!canContinueSearch)Text("Current observed scope reached its end; later updates may add results.",style=MaterialTheme.typography.bodySmall)
                    else if(searchAwaitingSources)Text("Waiting for unavailable sources; discovery will retry automatically.",style=MaterialTheme.typography.bodySmall)
                }
                if(searching||pageBusy)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(updatesAvailable&&!artistMode)TextButton(onClick={resetCatalogue();refreshData()}){Text("Refresh catalogue")}
                error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
                if(workRows.isEmpty()&&!searching&&(!suggestions||removalSuggestions.isEmpty()))Text(if(suggestions)"No suggestions backed by current evidence." else "No works in this view yet.",style=MaterialTheme.typography.bodyMedium)
            }
        }
        if(suggestions&&removalSuggestions.isNotEmpty())item(key="source-removal-suggestions"){
            Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text("Source and artist suggestions",style=MaterialTheme.typography.titleMedium)
                removalSuggestions.forEach{item->
                    Text(item.label+" · "+item.kind+" · "+item.module,style=MaterialTheme.typography.titleSmall)
                    val follow=item.followSource!=null&&item.followProfile!=null
                    val evidenceLabel=if(item.suggestedCohorts==0)"personally rated works" else
                        "assessed works (${item.rated-item.suggestedCohorts} personal, ${item.suggestedCohorts} suggested)"
                    Text(item.poorlyRated.toString()+" of "+item.rated+" "+evidenceLabel+" were "+
                        if(follow)"above +50. Consider following this artist." else "below −50. Consider whether to remove this source or subject; nothing was removed.",
                        style=MaterialTheme.typography.bodySmall)
                    if(follow)TextButton(onClick={
                        followDesired=true;followAddress=checkNotNull(item.followProfile);followSourceId=item.followSource;followExpectedArtist=item.followId;followOpen=true
                    }){Text("Follow")}
                }
            }
        }
        if(objectives.isNotEmpty())item(key="objectives"){
            Column{Text("Ongoing objectives",style=MaterialTheme.typography.titleMedium)
                objectives.forEach{objective->Row(verticalAlignment=Alignment.CenterVertically){
                    val exactGameMaintenance=objective.module=="Games"&&objective.id.startsWith("game-maintenance:")&&
                        runCatching{JSONObject(objective.metadata).optString("gameMaintenanceBase").isNotBlank()}.getOrDefault(false)
                    Column(Modifier.weight(1f)){
                        Text(objective.subject)
                        if(objective.action==NexusDownloadV11SubjectPolicy.MONITOR)Text("Monitored subject",style=MaterialTheme.typography.bodySmall)
                        referenceSites[objective.id]?.let{Text("Reference: $it",style=MaterialTheme.typography.bodySmall)}
                    }
                    if(objective.action==NexusDownloadV11WatchPolicy.ACTION){
                        Column{
                            Text(if(exactGameMaintenance)"Selected game · compatible maintenance" else "Discovery only",style=MaterialTheme.typography.bodySmall)
                            TextButton(onClick={
                                artistMode=false;selectedArtistId=null;selectedArtistName=null;entry=null
                                query=objective.subject;localQuery="";lastQuery=NexusDownloadV11WatchPolicy.resultKey(objective.id)
                                searched=true;feed="Catalogue";canContinueSearch=false;resetCatalogue();refreshData()
                            }){Text("View matches")}
                            if(!exactGameMaintenance)TextButton(onClick={
                                editingObjective=objective;objectiveOpen=true;objectiveModule=objective.module
                                objectiveSubject=objective.subject;objectiveScope=objective.scope
                                objectiveAliases=objective.aliases.joinToString(", ");objectiveKind="person";objectiveBinding=null;objectiveBoundName=null
                            }){Text(if(objective.module=="Games")"Edit discovery" else "Monitor")}
                            TextButton(onClick={
                                scope.launch{withContext(Dispatchers.IO){
                                    val updated=objective.copy(enabled=!objective.enabled)
                                    NexusDownloadV11Store(app).use{it.putObjective(updated)}
                                    NexusDownloadV11Runtime.objectiveChanged(app,updated)
                                };refreshData()}
                            }){Text(if(objective.enabled)"Pause" else "Resume")}
                        }
                    }else if(objective.action=="review-legacy-torrent"){
                        val facts=runCatching{JSONObject(objective.metadata)}.getOrDefault(JSONObject())
                        val retainedWork=facts.optString("legacyTorrentWork")
                        if(retainedWork.isNotBlank())TextButton(onClick={openWork(retainedWork)}){Text("Review previous selection")}
                        else TextButton(onClick={torrentImport.launch(arrayOf("application/x-bittorrent","application/octet-stream"))}){Text("Choose descriptor again")}
                    }else if(objective.action=="review-legacy"){
                        TextButton(onClick={
                            recoveryAddress=runCatching{JSONObject(objective.metadata).optString("exactWorkUrl")}.getOrDefault("")
                            recoveryModule=objective.module;acquire=true
                        }){Text("Review request")}
                    }else{
                        TextButton(onClick={
                            if(objective.action=="resume-exact"){
                                recoveryAddress=runCatching{JSONObject(objective.metadata).optString("exactWorkUrl")}.getOrDefault("")
                                recoveryModule=objective.module;acquire=true
                            }else{
                                editingObjective=objective;objectiveOpen=true;objectiveModule=objective.module;objectiveSubject=objective.subject;objectiveScope=objective.scope
                                objectiveAliases=objective.aliases.joinToString(", ")
                                objectiveKind=runCatching{JSONObject(objective.metadata).optString("subjectKind","person")}.getOrDefault("person");objectiveBinding=null;objectiveBoundName=null
                            }
                        }){Text(if(objective.action=="resume-exact")"Details" else "Edit")}
                        TextButton(onClick={
                            scope.launch{withContext(Dispatchers.IO){
                                val updated=objective.copy(enabled=!objective.enabled)
                                NexusDownloadV11Store(app).use{it.putObjective(updated)}
                                NexusDownloadV11Runtime.objectiveChanged(app,updated)
                            };refreshData()}
                        }){Text(if(objective.enabled)"Stop" else "Resume")}
                    }
                }}
            }
        }
        if(artistMode){
            item(key="account-follow"){TextButton(onClick={followDesired=true;followAddress="";followSourceId=null;followExpectedArtist=null;followOpen=true}){Text("Follow an artist")}}
            items(artists,key={it.id}){artist->
                Card(Modifier.fillMaxWidth().clickable{
                    query=artist.handle;localQuery=artist.id;feed="Catalogue";searched=false;lastQuery="";
                    selectedArtistId=artist.id;selectedArtistName=artist.handle
                    artistMode=false;entry=sites.firstOrNull{NexusDownloadRoutes.sourceView(it)==view}?.id;resetCatalogue()
                }){
                    Column(Modifier.padding(12.dp)){
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Text(artist.handle,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                            TextButton(onClick={followDesired=false;followAddress=if(view=="Pixiv")artist.id else artist.handle;followSourceId=null;followExpectedArtist=artist.id;followOpen=true}){Text("Unfollow")}
                        }
                        val previews=artist.metadata.optJSONArray("previews")
                        val images=if(previews!=null)(0 until previews.length()).mapNotNull{previews.optJSONObject(it)?.optString("url")?.takeIf{u->u.startsWith("https://")}}
                            else listOf(artist.metadata.optString("image")).filter{it.startsWith("https://")}
                        if(images.isNotEmpty())Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            // A small preview strip is presentation, not a
                            // limit on the artist's retrievable catalogue.
                            images.take(3).forEach{url->
                                AndroidView(factory={context->ImageView(context).apply{scaleType=ImageView.ScaleType.CENTER_CROP}},
                                    update={image->com.azrael.pixivdumpsync.RemoteImageLoader.load(app,image,url,
                                        if(view=="Pixiv")"https://www.pixiv.net/" else "https://x.com/")},
                                    modifier=Modifier.weight(1f).height(86.dp))
                            }
                        }
                    }
                }
            }
            if(moreArtists)item(key="more-artists"){Text("Loading artists…",style=MaterialTheme.typography.bodySmall)}
        }
        items(if(artistMode)emptyList()else workRows,key={"work:"+it.work.id}){row->
            val work=row.work
            val meta=remember(work.metadata){runCatching{JSONObject(work.metadata)}.getOrDefault(JSONObject())}
            if(meta.optString("preferenceProjection")==NexusDownloadV11Preference.SCHEMA&&meta.has("suggestedRating")){
                LaunchedEffect(work.id,meta.optString("preferenceFingerprint")){
                    withContext(Dispatchers.IO){runCatching{NexusDownloadV11Preference.recordDisplayed(app,work)}}
                }
            }
            Card(Modifier.fillMaxWidth().clickable{openWork(work.id)}){
                Column(Modifier.padding(12.dp)){
                    val cover=meta.optString("cover").ifBlank{meta.optString("preview")}
                    if(cover.startsWith("https://")){
                        AndroidView(factory={context->ImageView(context).apply{scaleType=ImageView.ScaleType.CENTER_INSIDE}},
                            update={image->com.azrael.pixivdumpsync.RemoteImageLoader.load(app,image,cover,meta.optString("workUrl").ifBlank{"https://www.pixiv.net/"})},
                            modifier=Modifier.fillMaxWidth().height(135.dp))
                    }
                    Text(work.title,style=MaterialTheme.typography.titleMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Text(sites.firstOrNull{it.id==work.sourceId}?.title?:work.module,style=MaterialTheme.typography.bodySmall)
                    downloadWorkFacts(work,meta,row.total).takeIf{it.isNotBlank()}?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
                    if(row.selectedTotal>0&&torrentWork(work))Text("${row.selectedVerified} / ${row.selectedTotal} chosen files verified",style=MaterialTheme.typography.bodySmall)
                    if(row.total>0)Text("${row.verified} / ${row.total} originals verified",style=MaterialTheme.typography.bodySmall)
                    if(row.torrentProgress.isNotEmpty()){
                        row.torrentProgress.sortedByDescending{it.optLong("updated")}.forEach{progress->
                            val at=progress.optLong("updated")
                            val recent=at>0&&System.currentTimeMillis()-at<30_000L
                            val transferred=progress.optLong("verifiedBytes")
                            val wanted=progress.optLong("wantedBytes")
                            if(wanted>0)Text(android.text.format.Formatter.formatFileSize(app,transferred)+" / "+
                                android.text.format.Formatter.formatFileSize(app,wanted)+" pieces verified",style=MaterialTheme.typography.bodySmall)
                            if(recent)Text(progress.optInt("peers").coerceAtLeast(0).toString()+" peers · "+
                                android.text.format.Formatter.formatFileSize(app,progress.optLong("rate").coerceAtLeast(0L))+"/s",style=MaterialTheme.typography.bodySmall)
                            else Text("Last observed transfer state",style=MaterialTheme.typography.bodySmall)
                        }
                    }
                    if(row.stagedBytes>0L)Text(android.text.format.Formatter.formatFileSize(app,row.stagedBytes)+" staged, awaiting delivery",style=MaterialTheme.typography.bodySmall)
                    row.error?.takeIf{it.isNotBlank()}?.let{message->
                        val retirementNotice=row.state=="complete"&&message.startsWith("Earlier edition unavailable at its verified location")
                        Text(downloadIssue(message),color=if(retirementNotice)MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                    }
                    val waiting=row.retryAt>System.currentTimeMillis()&&row.error!=null
                    val sourcePaused=sites.firstOrNull{it.id==work.sourceId}?.enabled==false
                    val state=if(row.state=="removed")"Removed from Library"
                    else if(row.selectionComplete&&row.state!="complete")"Selected files saved"
                    else if(row.state=="complete")"Saved to Library"
                    else if((paused||sourcePaused)&&row.selectedTotal>0)"Selected · paused"
                    else if(waiting)"Waiting to recover"
                    else when(row.state.lowercase()){
                        "complete","saved","owned","verified"->"Saved to Library"
                        "queued","selected"->"Selected"
                        "running","retrieving","downloading","in-progress"->"Acquiring"
                        "publishing"->"Saving to Library"
                        "retry","failed","blocked","retry-wait"->"Waiting to recover"
                        "partial"->"Partially verified"
                        "removed"->"Removed from Library"
                        else->if(row.selectedTotal>0)"Selected · waiting to acquire" else "In catalogue"
                    }
                    if(waiting&&!paused&&!sourcePaused){
                        val whenText=android.text.format.DateFormat.getTimeFormat(app).format(java.util.Date(row.retryAt))
                        Text("Automatic retry after "+whenText,style=MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment=Alignment.CenterVertically){Text(state,modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                        if(row.verified>0)TextButton(enabled=!openingBusy,onClick={
                            scope.launch{
                                try{
                                    val exact=withContext(Dispatchers.IO){NexusDownloadV11Library.outputs(app,NexusDownloadV11Store(app).use{store->checkNotNull(store.work(work.id))})}
                                    if(exact.size==1)openReceipt(exact.single())else if(exact.isNotEmpty())openingOutputs=exact
                                    else error="The verified Library receipt is unavailable."
                                }catch(_:Exception){error="The saved Library receipt could not be opened."}
                            }
                        }){Text(if(row.state=="complete"||row.selectionComplete)"Open in Library" else "Open saved files")}
                        TextButton(onClick={openWork(work.id)}){Text(if(work.module=="Games")"View game" else "View work")}}
                }
            }
        }
        if(more&&!artistMode)item(key="more"){
            TextButton(enabled=!pageBusy,onClick={pageRequest++}){Text(if(pageBusy)"Loading…" else "Show more")}
        }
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
    LaunchedEffect(path,page){
        busy=true;failure=null
        try{
            val observed=runInterruptible(Dispatchers.IO){NexusDownloadV11Library.folderPage(app,path,page)}
            folders=if(page==1)observed.entries else (folders+observed.entries).distinctBy{it.path}
            more=observed.more
        }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
        catch(_:Exception){failure="Could not open this Library folder."}
        finally{busy=false}
    }
    AlertDialog(onDismissRequest={if(!busy)close()},title={Text("Library destination")},text={
        Column{
            Text(path,style=MaterialTheme.typography.bodySmall)
            if(path!="/")TextButton(enabled=!busy,onClick={path=path.substringBeforeLast('/').ifBlank{"/"};page=1;folders=emptyList()}){Text("Parent folder")}
            LazyColumn(Modifier.heightIn(max=280.dp)){
                items(folders,key={it.path}){folder->TextButton(enabled=!busy,onClick={path=folder.path;page=1;folders=emptyList()}){Text(folder.name)}}
                if(more)item{TextButton(enabled=!busy,onClick={page++}){Text("More folders")}}
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            failure?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        }
    },confirmButton={TextButton(enabled=!busy&&path!="/"&&failure==null,onClick={
        busy=true;scope.launch{
            try{
                val binding=runInterruptible(Dispatchers.IO){
                    NexusDownloadV11Library.bindFolder(app,module,path).also{NexusDownloadV11Runtime.kickReceiving(app,module)}
                }
                saved(binding)
            }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
            catch(_:Exception){failure="This existing folder could not be verified."}
            finally{busy=false}
        }
    }){Text("Use this folder")}},dismissButton={TextButton(enabled=!busy,onClick=close){Text("Cancel")}})
}

private fun downloadCoverage(status:DownloadSourceCoverage?):String{
    if(status==null)return "Coverage not yet observed"
    val history=when{
        status.history.updated==0L->"History awaiting observation"
        status.history.complete->"History reached the observed end"
        else->"History partially observed"
    }
    val releases=when{
        status.releases.updated==0L->"new releases awaiting first pass"
        status.releases.complete->"latest observed pass complete"
        else->"new release pass incomplete"
    }
    return "$history · $releases"
}

@Composable private fun NexusDownloadSourcePicker(sources:List<NexusDownloadV11Contract.Source>,selected:String?,
    coverage:Map<String,DownloadSourceCoverage>,close:()->Unit,choose:(NexusDownloadV11Contract.Source?)->Unit){
    var query by remember{mutableStateOf("")}
    val shown=remember(sources,query){sources.filter{it.title.contains(query,true)||it.url.contains(query,true)}}
    AlertDialog(onDismissRequest=close,title={Text("Websites")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedTextField(query,{query=it},label={Text("Find website")},singleLine=true,modifier=Modifier.fillMaxWidth())
            TextButton(onClick={choose(null)}){Text("All websites")}
            LazyColumn(Modifier.heightIn(max=340.dp)){
                items(shown,key={it.id}){source->
                    Row(Modifier.fillMaxWidth().clickable{choose(source)}.padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text(source.title,style=MaterialTheme.typography.titleSmall)
                            Text(downloadCoverage(coverage[source.id]),style=MaterialTheme.typography.bodySmall)
                            if(!source.enabled)Text("Automatic acquisition paused",style=MaterialTheme.typography.bodySmall)
                            else sourceHealthLine(coverage[source.id])?.let{Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)}
                        }
                        RadioButton(selected=selected==source.id,onClick={choose(source)})
                    }
                    HorizontalDivider()
                }
            }
        }
    },confirmButton={TextButton(onClick=close){Text("Close")}})
}

/** Actual source-declared facts only. Never present a catalogue title or
 * claimed edition as independently verified availability. */
private fun downloadWorkFacts(work:NexusDownloadV11Contract.Work,meta:JSONObject,total:Int):String{
    val facts=mutableListOf<String>()
    fun fact(key:String){meta.optString(key).takeIf{it.isNotBlank()&&it!="null"}?.let{facts.add(it)}}
    when(work.module){
        "Artworks"->{
            fact("artist")
            if(meta.optBoolean("platformRecommendation")||meta.optBoolean("observedPlatformRecommendation"))
                facts.add("Platform recommendation")
            else if(work.followed||meta.optBoolean("followedArtist")||meta.optBoolean("observedFollowingFeed"))facts.add("Followed artist")
            if(total>1)facts.add("$total attachments")
            if(!work.completeInventory)facts.add("Attachment list incomplete")
        }
        "Cosplays"->{fact("creator");if(total>1)facts.add("$total originals in set");if(!work.completeInventory)facts.add("Set inventory incomplete")}
        "Books"->{fact("bookKind");fact("bookFormat");fact("language");if(total>0)facts.add("$total required components");if(!work.completeInventory)facts.add("Edition inventory incomplete")}
        "Games"->{fact("platform");fact("gameType");fact("language");if(!work.explicit)facts.add("Choose game before acquisition")}
        "Audio"->{fact("artist");fact("audioFormat");fact("releaseTitle")}
        "3D Assets"->{fact("assetKind");fact("format");if(!work.completeInventory)facts.add("Dependency inventory incomplete")}
        "Torrents"->{if(total>0)facts.add("$total files in descriptor");if(!work.completeInventory)facts.add("File list not yet established")}
        else->{fact("creator");fact("language");if(!work.completeInventory)facts.add("Source inventory incomplete")}
    }
    if(meta.optString("preferenceProjection")==NexusDownloadV11Preference.SCHEMA){
        val actual=meta.optInt("personalRating",PersonalRating.UNRATED)
        val estimate=meta.optInt("suggestedRating",PersonalRating.UNRATED)
        val confidence=meta.optDouble("suggestedRatingConfidence",Double.NaN)
        when{
            PersonalRating.isScore(actual)->facts.add("Your rating: $actual/100")
            PersonalRating.isScore(estimate)&&confidence.isFinite()&&confidence in 0.0..1.0->
                facts.add("Suggested: $estimate/100 · "+(confidence*100).toInt()+"% confidence"+
                    if(meta.optDouble("preferenceCalibrationFactor",1.0)<1.0)" · feedback-adjusted"else "")
            meta.optBoolean("preferenceExploration")->facts.add("Exploration · rating unknown")
        }
    }else if(meta.optBoolean("preferenceExploration"))facts.add("Exploration · rating unknown")
    return facts.distinct().joinToString(" · ")
}

@Composable private fun NexusDownloadMemberEvidence(workId:String,member:NexusDownloadV11Contract.Member){
    val app=LocalContext.current.applicationContext
    val evidence by produceState<String?>(null,workId,member.id){
        value=try{
            withContext(Dispatchers.IO){NexusDownloadV11Store(app).use{store->
                if(store.memberReceipts(workId,member.id).isNotEmpty())"Verified in Library"
                else store.staged(workId,member.id)?.let{"Verified staging · "+android.text.format.Formatter.formatFileSize(app,it.bytes)}
            }}
        }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
        catch(_:Exception){null}
    }
    evidence?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
}

