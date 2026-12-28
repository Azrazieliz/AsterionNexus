package com.asterion.nexus

import android.net.Uri
import android.widget.ImageView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
    fun active(section:String):String=when{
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
    var address by rememberSaveable{mutableStateOf(initialAddress)}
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
                        else->NexusDownloadV11Runtime.acquire(app,input,checkNotNull(chosen),title.ifBlank{null}){Thread.currentThread().isInterrupted}
                    }
                    NexusDownloadV11Runtime.kick(app)
                    result
                }
                if(register)done(chosen)
                else if(isMagnet)done("Torrents")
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
                                    runInterruptible(Dispatchers.IO){NexusDownloadV11Runtime.select(app,work){Thread.currentThread().isInterrupted}}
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
                                    val error:String?,val stagedBytes:Long)
private fun torrentWork(work:NexusDownloadV11Contract.Work)=work.module=="Torrents"||
    work.kind.contains("torrent",true)||work.members.any{it.method.contains("torrent",true)}
private fun downloadIssue(error:String):String{
    // Do not display signed provider URLs or internal serialized recipes.
    if(error.contains("http",true)||error.startsWith("{")||error.startsWith("["))return "The source or destination needs to be rechecked."
    return error.replace(Regex("[\r\n]+")," ").take(220)
}
@Composable internal fun NexusDownloadV11Pane(section:String,onRoute:(String)->Unit){
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val active=NexusDownloadRoutes.active(section)
    val directory=active=="Modules"
    val suggestions=active=="Suggestions"
    val global=active=="Search"
    val fixedModule=active.takeIf{it.startsWith("Download:")}?.substringAfter(':')
    var moduleFilter by rememberSaveable(section){mutableStateOf(fixedModule)}
    var view by rememberSaveable(section){mutableStateOf(NexusDownloadRoutes.subview(section)?:when(fixedModule){"Artworks"->"Pixiv";"Books"->"Written";"Audio"->"Music";else->"All"})}
    var entry by rememberSaveable(section){mutableStateOf<String?>(null)}
    var query by rememberSaveable(section){mutableStateOf("")}
    var localQuery by rememberSaveable(section){mutableStateOf("")}
    var register by remember{mutableStateOf(false)}
    var acquire by remember{mutableStateOf(false)}
    var recoveryAddress by remember{mutableStateOf("")}
    var recoveryModule by remember{mutableStateOf<String?>(null)}
    var custom by remember{mutableStateOf(false)}
    var naming by remember{mutableStateOf("")}
    var description by remember{mutableStateOf("")}
    var modules by remember{mutableStateOf(NexusDownloadV11Contract.modules)}
    var sites by remember{mutableStateOf<List<NexusDownloadV11Contract.Source>>(emptyList())}
    var workRows by remember{mutableStateOf<List<DownloadWorkCard>>(emptyList())}
    var searching by remember{mutableStateOf(false)}
    var searched by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    var refresh by remember{mutableIntStateOf(0)}
    var requested by rememberSaveable(section,moduleFilter,view,entry,localQuery){mutableIntStateOf(80)}
    var more by remember{mutableStateOf(false)}
    var selectedWork by remember{mutableStateOf<NexusDownloadV11Contract.Work?>(null)}
    var objectiveOpen by remember{mutableStateOf(false)}
    var editingObjective by remember{mutableStateOf<NexusDownloadV11Store.Objective?>(null)}
    var objectiveSubject by rememberSaveable{mutableStateOf("")}
    var objectiveScope by rememberSaveable{mutableStateOf("past+future")}
    var objectiveModule by rememberSaveable{mutableStateOf(fixedModule)}
    var objectives by remember{mutableStateOf<List<NexusDownloadV11Store.Objective>>(emptyList())}
    var artistMode by rememberSaveable(section){mutableStateOf(false)}
    var artists by remember{mutableStateOf<List<NexusDownloadV11ArtCatalogue.Artist>>(emptyList())}
    var artistRequested by rememberSaveable(view){mutableIntStateOf(80)}
    var moreArtists by remember{mutableStateOf(false)}
    var results by remember{mutableStateOf<Set<String>?>(null)}
    var lastQuery by remember{mutableStateOf("")}
    var paused by remember(moduleFilter){mutableStateOf(false)}
    LaunchedEffect(directory){
        if(directory)withContext(Dispatchers.IO){
            runCatching{NexusDownloadV11Migration.restore(app)}
        }
    }
    val tabs=when(fixedModule){"Artworks"->listOf("Pixiv","X","Other");"Books"->listOf("Written","Illustrated");"Audio"->listOf("Music","Sound");else->emptyList()}
    LaunchedEffect(fixedModule,refresh){
        if(fixedModule!=null)paused=withContext(Dispatchers.IO){NexusDownloadV11Runtime.paused(app,fixedModule)}
        objectives=withContext(Dispatchers.IO){NexusDownloadV11Store(app).use{it.objectives(moduleFilter)}}
    }
    LaunchedEffect(artistMode,view,sites,artistRequested,query){
        if(artistMode&&fixedModule=="Artworks"){
            val source=sites.firstOrNull{NexusDownloadRoutes.sourceView(it)==view}
            if(source==null){artists=emptyList();moreArtists=false;return@LaunchedEffect}
            val filtered=withContext(Dispatchers.IO){
                val shown=ArrayList<NexusDownloadV11ArtCatalogue.Artist>()
                var offset=0
                while(shown.size<=artistRequested){
                    val page=NexusDownloadV11Artworks.artists(app,source,offset,100)
                    shown+=page.filter{query.isBlank()||it.handle.contains(query,true)||it.id.contains(query,true)}
                    if(page.size<100)break
                    offset+=page.size
                }
                shown
            }
            moreArtists=filtered.size>artistRequested;artists=filtered.take(artistRequested)
        }
    }
    fun matchesView(work:NexusDownloadV11Contract.Work,sources:List<NexusDownloadV11Contract.Source>):Boolean{
        if(tabs.isEmpty())return true
        val meta=runCatching{JSONObject(work.metadata)}.getOrDefault(JSONObject())
        val source=sources.firstOrNull{it.id==work.sourceId}
        return when(fixedModule){
            "Artworks"->(source?.let(NexusDownloadRoutes::sourceView)?:"Other")==view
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
    LaunchedEffect(section,moduleFilter,view,entry,localQuery,requested,refresh,results){
        while(true){
            try{
                val snapshot=withContext(Dispatchers.IO){
                    NexusDownloadV11Store(app).use{store->
                        val ms=store.modules()
                        val ss=store.sources(moduleFilter)
                        val rows=mutableListOf<DownloadWorkCard>()
                        var offset=0
                        var exhausted=false
                        if(!directory){
                            // Page the actual index; filtered results do not impose a
                            // permanent cap and may span any number of catalogue pages.
                            val matched=results
                            if(matched!=null){
                                matched.asSequence().mapNotNull{store.work(it)}.filter{matchesView(it,ss)}.take(requested+1).forEach{work->
                                    val status=store.status(work.id)
                                    rows.add(DownloadWorkCard(work,status.state,status.total,status.verified,status.error,status.stagedBytes))
                                }
                                exhausted=true
                            }
                            while(rows.size<=requested&&!exhausted){
                                val page=store.works(moduleFilter,entry,localQuery.ifBlank{null},100,offset)
                                offset+=page.size
                                exhausted=page.size<100
                                page.forEach{work->
                                    if((results==null||work.id in checkNotNull(results))&&matchesView(work,ss)&&
                                        (!suggestions||work.score!=null)){
                                        val status=store.status(work.id)
                                        rows.add(DownloadWorkCard(work,status.state,status.total,status.verified,status.error,status.stagedBytes))
                                    }
                                }
                            }
                        }
                        Triple(ms,ss,rows)
                    }
                }
                modules=snapshot.first;sites=snapshot.second
                val rows=if(suggestions)snapshot.third.sortedByDescending{it.work.score}else snapshot.third
                more=rows.size>requested;workRows=rows.take(requested)
            }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
            catch(_:Exception){error="Catalogue unavailable. Retry without changing the saved work."}
            delay(3500L)
        }
    }
    fun search(){
        if(query.isBlank())return
        searching=true;error=null;searched=true
        val requestedQuery=query
        val selectedModule=moduleFilter;val selectedEntry=entry
        scope.launch{
            try{
                val found=runInterruptible(Dispatchers.IO){
                    NexusDownloadV11Runtime.search(app,selectedModule,selectedEntry,requestedQuery){Thread.currentThread().isInterrupted}
                }
                results=(if(lastQuery==requestedQuery)results.orEmpty()else emptySet())+found.map{it.id}
                lastQuery=requestedQuery;localQuery="";refreshData()
                if(found.isEmpty())error="No verified catalogue matches were found in this pass."
            }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
            catch(_:Exception){error="Search was interrupted. Existing catalogue results remain available."}
            finally{searching=false}
        }
    }
    val torrentImport=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null){
            scope.launch{
                try{
                    val imported=withContext(Dispatchers.IO){NexusDownloadV11Runtime.importTorrent(app,uri,moduleFilter?.takeUnless{it=="Torrents"}).also{NexusDownloadV11Runtime.kick(app)}}
                    if(imported.size==1&&imported.single().members.isNotEmpty())selectedWork=imported.single()
                    refreshData()
                }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                catch(_:Exception){error="Could not read the torrent descriptor."}
            }
        }
    }
    if(register)NexusDownloadV11PasteDialog(initialModule=moduleFilter,registerOnly=true,close={register=false},done={register=false;refreshData()})
    if(acquire)NexusDownloadV11PasteDialog(initialAddress=recoveryAddress,initialModule=recoveryModule?:moduleFilter,
        close={acquire=false;recoveryAddress="";recoveryModule=null},done={acquire=false;recoveryAddress="";recoveryModule=null;refreshData()})
    if(custom)AlertDialog(onDismissRequest={custom=false},title={Text("New module")},text={
        Column{
            OutlinedTextField(naming,{naming=it},label={Text("Name")},singleLine=true)
            OutlinedTextField(description,{description=it},label={Text("What should it acquire?")})
        }
    },confirmButton={TextButton(enabled=naming.isNotBlank()&&description.isNotBlank(),onClick={
        scope.launch{
            try{withContext(Dispatchers.IO){NexusDownloadV11Store(app).use{it.putModule(naming.trim(),description.trim())};NexusDownloadV11Runtime.kick(app)}
                custom=false;refreshData()
            }catch(_:Exception){error="Could not save this module."}
        }
    }){Text("Create")}},dismissButton={TextButton(onClick={custom=false}){Text("Cancel")}})
    selectedWork?.let{work->
        var selectedModule by remember(work.id){mutableStateOf(work.module.takeUnless{it=="Unassigned"})}
        val torrent=torrentWork(work)
        val checked=remember(work.id){mutableStateMapOf<String,Boolean>()}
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
                                        }
                                    }
                                    if(checked[member.id]==true){
                                        val target=destinations[member.id]?:member.destinationModule?.takeIf{it in receivingModules}
                                        if(target==null||member.destinationModule !in receivingModules)
                                            NexusDownloadModuleSelect(receivingModules,target,{choice->choice?.let{destinations[member.id]=it}})
                                        else Text("Library: "+target,style=MaterialTheme.typography.bodySmall)
                                    }
                                }else Text(member.name,maxLines=2)
                            }
                        }
                    }
                }else if(torrent)Text("Waiting for the torrent's verified file list. No files have been selected.",style=MaterialTheme.typography.bodySmall)
            }
        },confirmButton={TextButton(enabled=selectedModule!=null&&(!torrent||selectedIds.isNotEmpty()&&destinationReady&&work.completeInventory),onClick={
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
                        NexusDownloadV11Runtime.selectMembers(app,exact,selectedIds){Thread.currentThread().isInterrupted}
                    }else NexusDownloadV11Runtime.select(app,work.copy(module=chosen)){Thread.currentThread().isInterrupted}
                    NexusDownloadV11Runtime.kick(app)
                };refreshData()}
                catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                catch(_:Exception){error="Could not select the work. Retry from its catalogue."}
            }
        }){Text(if(torrent)"Acquire "+selectedIds.size+" selected" else if(work.module=="Games")"Select game" else "Acquire")}},dismissButton={TextButton(onClick={selectedWork=null}){Text("Close")}})
    }
    if(objectiveOpen)AlertDialog(onDismissRequest={objectiveOpen=false},title={Text("Ongoing acquisition")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            NexusDownloadModuleSelect(modules,objectiveModule,{objectiveModule=it})
            OutlinedTextField(objectiveSubject,{objectiveSubject=it},label={Text("Subject, title, artist or tags")})
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                FilterChip(selected=objectiveScope=="past+future",onClick={objectiveScope="past+future"},label={Text("Past and future")})
                FilterChip(selected=objectiveScope=="future",onClick={objectiveScope="future"},label={Text("Future only")})
            }
            Text("Applies this module's normal acquisition rules. New games still need selection.",style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={TextButton(enabled=objectiveSubject.isNotBlank()&&objectiveModule!=null,onClick={
        val chosen=checkNotNull(objectiveModule);val subject=objectiveSubject.trim()
        scope.launch{
            withContext(Dispatchers.IO){
                val id=editingObjective?.id?:NexusCorpusProtocol.digest("v11-objective:"+chosen+":"+subject.lowercase())
                NexusDownloadV11Store(app).use{it.putObjective(NexusDownloadV11Store.Objective(id,chosen,subject,editingObjective?.aliases.orEmpty(),objectiveScope,"maintain",editingObjective?.metadata?:"{}",editingObjective?.enabled?:true))}
                NexusDownloadV11Runtime.kick(app)
            };objectiveOpen=false;editingObjective=null;refreshData()
        }
    }){Text("Maintain")}},dismissButton={TextButton(onClick={objectiveOpen=false}){Text("Cancel")}})
    if(directory){
        LazyVerticalGrid(columns=GridCells.Adaptive(154.dp),contentPadding=PaddingValues(14.dp),
            horizontalArrangement=Arrangement.spacedBy(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            item(span={androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan)}){
                Column{
                    Text("Download",style=MaterialTheme.typography.headlineSmall)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        TextButton(onClick={register=true}){Text("Add website")}
                        TextButton(onClick={acquire=true}){Text("Acquire a work")}
                        TextButton(onClick={custom=true}){Text("New module")}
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
    LazyColumn(contentPadding=PaddingValues(14.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
        item(key="heading"){
            Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text(fixedModule?:if(global)"Search the internet" else "Suggestions",style=MaterialTheme.typography.headlineSmall)
                if(global||suggestions)NexusDownloadModuleSelect(modules,moduleFilter,{moduleFilter=it;entry=null;results=null;searched=false},all=true)
                if(tabs.isNotEmpty())Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    tabs.forEach{tab->FilterChip(selected=view==tab,onClick={view=tab;entry=null;results=null},label={Text(tab)})}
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
                    if(fixedModule=="Artworks")Row{
                        FilterChip(selected=!artistMode,onClick={artistMode=false},label={Text("Feed")})
                        Spacer(Modifier.width(6.dp));FilterChip(selected=artistMode,onClick={artistMode=true},label={Text("Artists")})
                    }
                    if(fixedModule=="Torrents")TextButton(onClick={torrentImport.launch(arrayOf("application/x-bittorrent","application/octet-stream"))}){Text("Import .torrent")}
                    var sourcesOpen by remember{mutableStateOf(false)}
                    val filtered=sites.filter{tabs.isEmpty()||NexusDownloadRoutes.sourceView(it)?.let{v->v==view}!=false}
                    Box{
                        OutlinedButton(onClick={sourcesOpen=true}){Text(sites.firstOrNull{it.id==entry}?.title?:"All websites")}
                        DropdownMenu(expanded=sourcesOpen,onDismissRequest={sourcesOpen=false}){
                            DropdownMenuItem(text={Text("All websites")},onClick={entry=null;sourcesOpen=false;results=null})
                            filtered.forEach{site->DropdownMenuItem(text={Text(site.title)},onClick={entry=site.id;sourcesOpen=false;results=null})}
                        }
                    }
                }
                TextButton(onClick={editingObjective=null;objectiveOpen=true;objectiveSubject=query;objectiveModule=moduleFilter}){Text("Maintain ongoing objective")}
                if(!suggestions){
                    OutlinedTextField(query,{query=it},label={Text(if(global)"Search the internet" else "Tags, names, titles…")},singleLine=true,modifier=Modifier.fillMaxWidth())
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Button(enabled=!searching&&query.isNotBlank(),onClick=::search){Text(if(searching)"Searching…" else if(searched&&lastQuery==query)"Search more" else "Search")}
                        if(!global)TextButton(onClick={localQuery=query;results=null;searched=false;refreshData()}){Text("Filter catalogue")}
                        if(searched||localQuery.isNotBlank())TextButton(onClick={results=null;localQuery="";searched=false;error=null}){Text("Clear")}
                    }
                }
                if(searching)LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
                if(workRows.isEmpty()&&!searching)Text(if(suggestions)"No suggestions backed by current evidence." else "No works in this view yet.",style=MaterialTheme.typography.bodyMedium)
            }
        }
        if(objectives.isNotEmpty())item(key="objectives"){
            Column{Text("Ongoing objectives",style=MaterialTheme.typography.titleMedium)
                objectives.forEach{objective->Row(verticalAlignment=Alignment.CenterVertically){
                    Text(objective.subject,Modifier.weight(1f))
                    if(objective.action=="review-legacy"){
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
                            }
                        }){Text(if(objective.action=="resume-exact")"Details" else "Edit")}
                        TextButton(onClick={
                            scope.launch{withContext(Dispatchers.IO){
                                NexusDownloadV11Store(app).use{it.putObjective(objective.copy(enabled=!objective.enabled))}
                                NexusDownloadV11Runtime.kick(app)
                            };refreshData()}
                        }){Text(if(objective.enabled)"Stop" else "Resume")}
                    }
                }}
            }
        }
        if(artistMode){
            items(artists,key={it.id}){artist->
                Card(Modifier.fillMaxWidth().clickable{
                    query=artist.id;artistMode=false;search()
                }){
                    Column(Modifier.padding(12.dp)){
                        Text(artist.handle,style=MaterialTheme.typography.titleMedium)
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
            if(moreArtists)item(key="more-artists"){TextButton(onClick={artistRequested+=80}){Text("Show more artists")}}
        }
        items(if(artistMode)emptyList()else workRows,key={it.work.id}){row->
            val work=row.work
            val meta=remember(work.metadata){runCatching{JSONObject(work.metadata)}.getOrDefault(JSONObject())}
            Card(Modifier.fillMaxWidth().clickable{selectedWork=work}){
                Column(Modifier.padding(12.dp)){
                    val cover=meta.optString("cover").ifBlank{meta.optString("preview")}
                    if(cover.startsWith("https://")){
                        AndroidView(factory={context->ImageView(context).apply{scaleType=ImageView.ScaleType.CENTER_INSIDE}},
                            update={image->com.azrael.pixivdumpsync.RemoteImageLoader.load(app,image,cover,meta.optString("workUrl").ifBlank{"https://www.pixiv.net/"})},
                            modifier=Modifier.fillMaxWidth().height(135.dp))
                    }
                    Text(work.title,style=MaterialTheme.typography.titleMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Text(sites.firstOrNull{it.id==work.sourceId}?.title?:work.module,style=MaterialTheme.typography.bodySmall)
                    if(row.total>0)Text("${row.verified} / ${row.total} originals verified",style=MaterialTheme.typography.bodySmall)
                    if(row.stagedBytes>0L)Text(android.text.format.Formatter.formatFileSize(app,row.stagedBytes)+" staged, awaiting delivery",style=MaterialTheme.typography.bodySmall)
                    row.error?.takeIf{it.isNotBlank()}?.let{Text(downloadIssue(it),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)}
                    val state=when(row.state.lowercase()){
                        "complete","saved","owned","verified"->"Saved to Library"
                        "queued","selected"->"Selected"
                        "running","retrieving","downloading","in-progress"->"Acquiring"
                        "publishing"->"Saving to Library"
                        "retry","failed","blocked","retry-wait"->"Waiting to recover"
                        "partial"->"Partially verified"
                        else->"In catalogue"
                    }
                    Row(verticalAlignment=Alignment.CenterVertically){Text(state,modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                        if(state!="Saved to Library")TextButton(onClick={selectedWork=work}){Text(if(work.module=="Games")"View game" else "View work")}}
                }
            }
        }
        if(more&&!artistMode)item(key="more"){TextButton(onClick={requested+=80}){Text("Show more")}}
    }
}
