package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlocal.office.core.FgSearchIndex
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import kotlinx.coroutines.*
import org.json.JSONObject

/** Operational metadata/text search, separate from native semantic recognition.
 * Every source owns its cursor and its failure; private results never enter
 * the public search engine or its saved discovery seeds. */
internal object NexusFederationPolicy {
    fun contentKind(folder:Boolean,mime:String,book:Boolean)=when{
        folder->"Folder"
        mime.startsWith("video/")->"Video"
        mime.startsWith("image/")->"Image"
        mime.startsWith("audio/")->"Audio"
        book->"Book"
        else->"File"
    }
    fun emptyMessage(ready:Boolean,blocked:Boolean,pending:Boolean,more:Boolean)=when{
        !ready->"Searching connected sources"
        blocked->"No matches yet · coverage incomplete"
        pending->"Checking available sources"
        more->"More results available"
        else->"No matches"
    }
    fun nextOffset(offset:Int,count:Int,more:Boolean):Int?{
        require(offset>=0&&count>=0)
        if(!more)return null
        require(count>0){"Source page did not advance"}
        return Math.addExact(offset,count)
    }
    fun sameSnapshot(expectedGeneration:Int,expectedCount:Long,generation:Int,count:Long,mutable:Boolean):Boolean=
        expectedGeneration==generation&&(!mutable||expectedCount==count)
}
private data class LibraryHit(
    val key:String,val name:String,val mime:String,val bytes:Long,val modified:Long,
    val detail:String,val folder:Boolean=false,val sortTie:String=key,
    val cloud:FolderMatch?=null,val localPreview:(()->Bitmap?)?=null,
    val location:String="",val open:suspend ()->Unit
)
private fun LibraryHit.kind()=NexusFederationPolicy.contentKind(folder,mime,
    !folder&&NexusFolderPolicy.visible("Books",name,mime,false))
private fun LibraryHit.orderValue()=NexusSearchOrder.Value(name,bytes,modified,folder,sortTie)
private data class SearchFrontier(val id:String,val group:String,val label:String,val rows:List<LibraryHit>,val more:Boolean,
    val busy:Boolean,val pending:Boolean,val problem:String,val page:()->Unit,val retry:()->Unit,
    val orderedPage:NexusSearchOrder.Stream<LibraryHit> =
        if(problem.isBlank()) NexusSearchOrder.Stream(rows,more) else NexusSearchOrder.Stream(emptyList(),false))

private class LocalSearchPages(private val taskScope:CoroutineScope,private val stamp:()->String,
    private val load:(Int)->Pair<List<LibraryHit>,Int?>){
    var rows by mutableStateOf<List<LibraryHit>>(emptyList());private set
    var next by mutableStateOf<Int?>(0);private set
    var busy by mutableStateOf(false);private set
    var problem by mutableStateOf("");private set
    private var work:Job?=null
    private var revision:String?=null
    fun page(reset:Boolean=false){
        if(busy)return
        val offset=if(reset)0 else next?:return
        busy=true;problem=""
        work=taskScope.launch{
            try{
                val (result,pin)=runInterruptible(Dispatchers.IO){
                    val before=stamp()
                    check(offset==0||before==revision){"Catalogue changed · refresh results"}
                    val loaded=load(offset)
                    check(stamp()==before){"Catalogue changed during search · refresh results"}
                    loaded to before
                }
                val (incoming,following)=result
                rows=(if(reset)incoming else rows+incoming).distinctBy{it.key}
                next=following;revision=pin
            }catch(e:CancellationException){throw e}
            catch(e:Exception){problem=e.message?:"Search unavailable"}
            finally{busy=false}
        }
    }
    fun close(){work?.cancel()}
}

private class DeviceSearchPages(private val context:Context,val root:Uri,private val epoch:String,
    private val query:String,private val order:String,private val filter:NexusFolderMetadataFilter,
    private val openFile:(Uri,String,String,Int)->Unit,
    private val openFolder:(Uri?,String,String)->Unit):FgSearchIndex.Listener,AutoCloseable {
    private val main=Handler(Looper.getMainLooper())
    @Volatile private var closed=false
    private fun connected()=!closed&&runCatching{
        NexusSourceRegistry.sameConnection(epoch,NexusSourceRegistry(context).connections()[root])
    }.getOrDefault(false)
    private val index=FgSearchIndex(context,this){tree->if(tree==root&&connected())epoch else null}
    private val epochKey=NexusOriginalStore.sourceKey(epoch)
    private var token=0
    private var generation=-1
    private var seen=-1L
    private var loadedOffset=0
    var rows by mutableStateOf<List<LibraryHit>>(emptyList());private set
    var next by mutableStateOf<Int?>(0);private set
    var busy by mutableStateOf(false);private set
    var building by mutableStateOf(true);private set
    var problem by mutableStateOf("");private set
    private var refreshPending=false
    val label=runCatching{NexusDeviceRootLabel.of(root).let{it.title+" · "+it.key}}.getOrDefault("Device folder")
    fun recheckAccess():Boolean{
        if(connected())return true
        token++
        rows=emptyList();next=null;busy=false;building=false;refreshPending=false
        problem="Folder connection changed · refresh results"
        return false
    }
    fun page(reset:Boolean=false){
        if(closed||!recheckAccess()||busy)return
        val offset=if(reset)0 else next?:return
        busy=true;problem=""
        index.search(root,query,"all",offset,++token,order,filter.name,filter.minimum,filter.maximum)
    }
    fun refresh(){
        if(closed||!recheckAccess()||busy)return
        index.ensure(root,true);page(true)
    }
    override fun onResult(json:String){
        main.post{
            if(closed)return@post
            val result=runCatching{JSONObject(json)}.getOrNull()?:return@post
            if(result.optInt("token",-1)!=token||result.optString("root")!=root.toString())return@post
            busy=false
            if(!recheckAccess())return@post
            problem=result.optString("error")
            if(!result.has("hasMore")){
                if(problem.isBlank())problem="Source query failed"
                return@post
            }
            val offset=result.optInt("offset")
            val gen=result.optInt("generation")
            val count=result.optLong("indexed")
            building=result.optBoolean("building")
            if(offset>0&&!NexusFederationPolicy.sameSnapshot(generation,seen,gen,count,result.optInt("active_generation")==0)){
                problem="Folder catalogue changed · refresh results";return@post
            }
            val items=result.optJSONArray("items")?:org.json.JSONArray()
            try{
                val incoming=(0 until items.length()).map{i->
                    val row=items.getJSONObject(i)
                    val id=row.getString("id")
                    val uri=DocumentsContract.buildDocumentUriUsingTree(root,id)
                    val name=row.getString("name")
                    val mime=row.optString("mime","application/octet-stream")
                    val size=row.optLong("size",-1)
                    val modified=row.optLong("modified",0)
                    val folder=row.optBoolean("folder")
                    fun verified():Uri{
                        check(connected()){"Folder connection changed"}
                        val fields=arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_MIME_TYPE,
                            DocumentsContract.Document.COLUMN_SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                        context.contentResolver.query(uri,fields,null,null,null)?.use{c->
                            val idColumn=c.getColumnIndexOrThrow(fields[0])
                            val mimeColumn=c.getColumnIndexOrThrow(fields[1])
                            val nameColumn=c.getColumnIndexOrThrow(fields[4])
                            check(c.moveToFirst()&&c.getString(idColumn)==id&&c.getString(mimeColumn)==mime&&
                                c.getString(nameColumn)==name){"Selected original changed"}
                            if(!folder&&size>=0){
                                val column=c.getColumnIndexOrThrow(fields[2])
                                check(!c.isNull(column)&&c.getLong(column)==size){"Selected original size changed"}
                            }
                            if(!folder&&modified>0){
                                val column=c.getColumnIndexOrThrow(fields[3])
                                check(!c.isNull(column)&&c.getLong(column)==modified){"Selected original version changed"}
                            }
                            check(!c.moveToNext()&&!c.extras.getBoolean(DocumentsContract.EXTRA_LOADING,false)&&
                                c.extras.getString(DocumentsContract.EXTRA_ERROR).isNullOrBlank()){"File identity not confirmed"}
                        }?:error("Selected original unavailable")
                        check(connected()){"Folder connection changed"}
                        return uri
                    }
                    LibraryHit(epochKey+":"+uri+":"+modified+":"+size,name,mime,size,modified,label,
                        folder=folder,sortTie="device:"+root+":"+id,location=row.optString("searchPath"),
                        localPreview={
                            val source=verified()
                            val bitmap=if(NexusFolderPolicy.visible("Books",name,mime,false))
                                NexusBookCovers.load(context,source,name,size,modified,"")
                            else context.contentResolver.loadThumbnail(source,android.util.Size(192,192),null)
                            verified()
                            bitmap
                        }){
                        val exact=runInterruptible(Dispatchers.IO){verified()}
                        check(recheckAccess()){"Folder connection changed"}
                        if(folder)openFolder(root,id,name)else openFile(exact,mime,name,-1)
                    }
                }
                if(offset>0)NexusFolderViewPolicy.requireDisjoint(rows.map{it.key},incoming.map{it.key})
                val following=NexusFederationPolicy.nextOffset(offset,items.length(),result.optBoolean("hasMore"))
                rows=if(offset==0)incoming else rows+incoming
                next=following;generation=gen;seen=count;loadedOffset=offset
            }catch(e:Exception){problem=e.message?:"Source page unavailable"}
            if(refreshPending&&loadedOffset==0){refreshPending=false;page(true)}
        }
    }
    override fun onProgress(json:String){
        main.post{
            if(closed)return@post
            val state=runCatching{JSONObject(json)}.getOrNull()?:return@post
            if(state.optString("root")!=root.toString())return@post
            if(!recheckAccess())return@post
            val wasBuilding=building
            building=state.optBoolean("building")
            if(state.optString("error").isNotBlank())problem=state.optString("error")
            if(wasBuilding&&!building){
                if(loadedOffset>0)problem="Folder catalogue updated · refresh results"
                else if(busy)refreshPending=true else page(true)
            }
        }
    }
    override fun close(){closed=true;index.close()}
}

/** Pixels are decorations only. Selecting the row always reopens its original
 * through the source-specific revision/scope checks, never a preview URI. */
@Composable
private fun LibraryResultRow(hit:LibraryHit,tile:Boolean=false,choose:()->Unit){
    val bitmap=when{
        hit.folder->null
        hit.cloud!=null->searchPreview(hit.cloud)
        hit.localPreview!=null->{
            val image by key(hit.key){produceState<Bitmap?>(null,hit.key){
                value=try{runInterruptible(Dispatchers.IO){hit.localPreview.invoke()}}
                catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){null}
                catch(_:OutOfMemoryError){null}
            }}
            image
        }
        else->null
    }
    NexusSearchOriginal(hit.name,hit.kind(),hit.detail,hit.location,hit.mime,hit.bytes,hit.modified,bitmap,tile,choose)
}

@Composable
internal fun NexusFederatedLibraryResults(query:String,onOpen:(Uri,String,String,Int)->Unit,
    onFolder:(Uri?,String,String,Long?)->Unit){
    val activity=LocalContext.current as android.app.Activity
    val context=activity.applicationContext
    val tasks=rememberCoroutineScope()
    val open by rememberUpdatedState(onOpen)
    val folder by rememberUpdatedState(onFolder)
    var accounts by remember{mutableStateOf(emptyList<FgTeraboxClient.Account>())}
    var roots by remember{mutableStateOf(emptyMap<Uri,String>())}
    var sourceError by remember{mutableStateOf("")}
    var opening by remember{mutableStateOf(false)}
    var openError by remember{mutableStateOf("")}
    var sourceFilter by rememberSaveable{mutableStateOf("All sources")}
    var selectedScope by rememberSaveable{mutableStateOf<String?>(null)}
    var showEvidence by rememberSaveable(query,sourceFilter,selectedScope){mutableStateOf(false)}
    var menu by remember{mutableStateOf(false)}
    val viewPrefs=remember{context.getSharedPreferences("nexus_library_search_view_v1",Context.MODE_PRIVATE)}
    val orders=listOf("Relevance")+com.openlocal.office.core.FgDirectoryOrder.ORDERS.drop(1)
    var order by rememberSaveable{mutableStateOf(viewPrefs.getString("order","Relevance").takeIf{it in orders}?:"Relevance")}
    var metadata by remember{mutableStateOf(runCatching{NexusFolderMetadataFilter(viewPrefs.getString("name","").orEmpty(),
        viewPrefs.getString("minimum",null)?.toLongOrNull(),viewPrefs.getString("maximum",null)?.toLongOrNull())}.getOrDefault(NexusFolderMetadataFilter()))}
    var orderMenu by remember{mutableStateOf(false)}
    var filterDialog by remember{mutableStateOf(false)}
    var requested by remember(query,order,metadata,sourceFilter,selectedScope){mutableIntStateOf(64)}
    var sourcesReady by remember{mutableStateOf(false)}
    LaunchedEffect(order,metadata){viewPrefs.edit().putString("order",order).putString("name",metadata.name)
        .putString("minimum",metadata.minimum?.toString()).putString("maximum",metadata.maximum?.toString()).apply()}
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var epoch by remember{mutableIntStateOf(0)}
    DisposableEffect(lifecycle){
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME)epoch++
        }
        lifecycle.addObserver(observer);onDispose{lifecycle.removeObserver(observer)}
    }
    LaunchedEffect(epoch){
        try{
            val sources=runInterruptible(Dispatchers.IO){
                FgTeraboxClient.accounts(context) to NexusSourceRegistry(context).connections()
                    .filterKeys{it.authority!=FgTeraboxDocumentsProvider.AUTHORITY}
            }
            accounts=sources.first;roots=sources.second;sourceError="";sourcesReady=true
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            accounts=emptyList();roots=emptyMap()
            sourceError="Unable to enumerate connected sources";sourcesReady=true
        }
    }
    val local=remember(query,order,metadata){
        LocalSearchPages(tasks,{NexusRegistry(context).searchViewStamp()}){offset->
            val items=NexusRegistry(context).searchDevicePage(query,offset,64,"All",order,metadata.name,metadata.minimum,metadata.maximum)
            items.map{item->
                LibraryHit("registry:"+item.locationId+":"+item.sha256,item.displayName,item.mime,item.length,0,"Registered original",
                    sortTie="registry:"+item.locationId.toString().padStart(19,'0'),localPreview={
                        NexusRegistry(context).findLocation(item.locationId,item.sha256)?.let{NexusContentThumbnail.load(context,it)}
                    }){
                    val uri=runInterruptible(Dispatchers.IO){
                        val current=NexusRegistry(context).findLocation(item.locationId,item.sha256)
                        check(current!=null){"Selected registered location changed"}
                        NexusLibraryProvider.uriForItem(context,current)
                    }
                    open(uri,item.mime,item.displayName,-1)
                }
            } to NexusFederationPolicy.nextOffset(offset,items.size,items.size==64)
        }
    }
    val texts=remember(query,order,metadata){
        LocalSearchPages(tasks,{NexusBookIndex(context).searchViewStamp()}){offset->
            val matches=NexusBookIndex(context).searchPage(query,offset,64,order,metadata.name,metadata.minimum,metadata.maximum)
            val registry=NexusRegistry(context)
            matches.mapNotNull{hit->hit.displayedItem(registry)?.let{item->
                LibraryHit("text:"+item.locationId+":"+hit.sha256+":"+hit.chapter,item.displayName,item.mime,item.length,0,
                    (if(hit.boundary)"Text sections "+(hit.chapter+1)+"–"+(hit.chapter+2)
                     else "Chapter "+(hit.chapter+1))+" · "+hit.excerpt,sortTie="text:"+hit.sha256+":"+hit.chapter.toString().padStart(10,'0'),
                    localPreview={NexusRegistry(context).findLocation(item.locationId,hit.sha256)?.let{NexusContentThumbnail.load(context,it)}}){
                    runInterruptible(Dispatchers.IO){
                        val selected=NexusRegistry(context).findLocation(item.locationId,hit.sha256)
                        check(selected!=null && selected.displayName==item.displayName){"Selected original unavailable"}
                        check(NexusBookIndex(context).resolveHit(hit.sha256,hit.chapter,query)?.crossesSection()==hit.boundary){
                            "Indexed match changed; refresh the results"
                        }
                    }
                    NexusFileOpen.openIndexedMatch(activity,item,hit,query)
                }
            }} to NexusFederationPolicy.nextOffset(offset,matches.size,matches.size==64)
        }
    }
    DisposableEffect(local,texts){local.page();texts.page();onDispose{local.close();texts.close()}}
    val devices=remember(roots,query,order,metadata){roots.map{(root,epoch)->DeviceSearchPages(context,root,epoch,query,order,metadata,
        {u,m,n,p->open(u,m,n,p)},{r,i,n->folder(r,i,n,null)})}}
    DisposableEffect(devices){devices.forEach{it.page()};onDispose{devices.forEach{it.close()}}}
    DisposableEffect(lifecycle,devices){
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME)devices.forEach{it.recheckAccess()}
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    var cloudRetry by remember{mutableIntStateOf(0)}
    val selectedAccounts=accounts.filter{selectedScope==null||it.scope==selectedScope}
    val clouds=remember(selectedAccounts.map{it.scope},query,cloudRetry,order,metadata){
        selectedAccounts.mapNotNull{account->runCatching{ScopedFolderSearch(context,account,"All",order,metadata)}.getOrNull()}
    }
    DisposableEffect(clouds){clouds.forEach{it.search(query)};onDispose{clouds.forEach{it.close()}}}
    RecheckBrowseAccess(clouds)
    val choices=listOf("All sources","Registered originals","Book text","Device folders","TeraBox")
    fun choose(hit:LibraryHit){
        if(opening)return
        opening=true;openError=""
        tasks.launch{
            try{hit.open()}catch(e:CancellationException){throw e}
            catch(e:Exception){openError=e.message?:"Selected original unavailable"}
            finally{opening=false}
        }
    }
    fun cloudHit(match:FolderMatch)=LibraryHit("cloud:"+match.version,match.name,match.mime,match.size,
        com.openlocal.office.core.FgCloudRevision.canonicalMillis(match.modified),match.account.label,folder=match.directory,
        sortTie="cloud:"+match.account.scope+":"+match.path,cloud=match,location=match.parent){
        val source=clouds.firstOrNull{it.account.scope==match.account.scope}?:error("Account disconnected")
        val exact=try{runInterruptible(Dispatchers.IO){match.selection(context)}}
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){error("Original changed or unavailable. Refresh this source.")}
        check(source.recheckAccess()&&source.rows.any{it.version==match.version}){"Result changed. Refresh this source."}
        when(exact){
            is NexusSearchTarget.Folder->folder(null,match.account.scope,match.path,exact.objectId)
            is NexusSearchTarget.Original->open(exact.uri,match.mime,match.name,-1)
        }
    }
    val frontiers=buildList{
        add(SearchFrontier("registry","Registered originals","Registered originals",local.rows,local.next!=null,
            local.busy,false,local.problem,{local.page()},{local.page(true)}))
        add(SearchFrontier("text","Book text","Book text",texts.rows,texts.next!=null,
            texts.busy,false,texts.problem,{texts.page()},{texts.page(true)}))
        devices.forEach{d->add(SearchFrontier("device:"+d.root,"Device folders",d.label,d.rows,d.next!=null,
            d.busy,d.building,d.problem,{d.page()},{d.refresh()}))}
        clouds.forEach{c->
            val hits=c.rows.map(::cloudHit)
            val snapshot=NexusSearchOrder.cloudStream(c.account.scope,c.observedScope,hits,c.hasMore,c.loading,c.catalogueChanged)
            add(SearchFrontier("cloud:"+c.account.scope,"TeraBox",c.account.label,hits,c.hasMore||c.loading,
                c.loading,c.building,c.problem.ifBlank{if(c.catalogueChanged)"Catalogue changed · refresh results" else ""},
                {c.more()},{c.refreshCatalogue()},snapshot))
        }
    }.filter{sourceFilter=="All sources"||sourceFilter==it.group}
    val ordered=if(order=="Relevance"||!sourcesReady)null else runCatching{
        NexusSearchOrder.prefix(order,frontiers.map{it.orderedPage},requested){it.orderValue()}
    }
    val prefix=ordered?.getOrNull()
    LaunchedEffect(query,order,metadata,sourceFilter,requested,sourcesReady,
        frontiers.map{listOf(it.id,it.orderedPage.rows.size,it.orderedPage.more,it.busy,it.problem)}){
        if(order!="Relevance"&&sourcesReady)prefix?.hungry?.forEach{index->
            frontiers[index].let{if(!it.busy&&it.orderedPage.more)it.page()}
        }
    }
    if(filterDialog)NexusFolderMetadataFilterDialog(metadata,{filterDialog=false},"Filter results"){metadata=it}
    val width=androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
    val loaded=if(order=="Relevance")frontiers.sumOf{it.rows.size} else prefix?.rows?.size?:0
    Column(Modifier.fillMaxSize()){
        if(LocalNexusChromeVisible.current)Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){
            Box(Modifier.weight(1f)){
                TextButton(onClick={menu=true}){
                    val sourceLabel=if(selectedScope==null)sourceFilter else selectedAccounts.firstOrNull()?.label?:"Disconnected account"
                    Text(sourceLabel+(if(order!="Relevance")" · "+order else "")+(if(metadata.active)" · Filtered" else ""),
                        maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                DropdownMenu(menu,{menu=false}){
                    choices.forEach{choice->DropdownMenuItem(text={Text(choice)},onClick={sourceFilter=choice;selectedScope=null;menu=false})}
                    accounts.forEach{account->DropdownMenuItem(text={Text("TeraBox · "+account.label)},
                        onClick={sourceFilter="TeraBox";selectedScope=account.scope;menu=false})}
                    HorizontalDivider()
                    DropdownMenuItem(text={Text("Sort · "+order)},onClick={menu=false;orderMenu=true})
                    if(metadata.active)DropdownMenuItem(text={Text("Clear filters")},onClick={menu=false;metadata=NexusFolderMetadataFilter()})
                }
                DropdownMenu(orderMenu,{orderMenu=false}){orders.forEach{value->
                    DropdownMenuItem(text={Text(value)},onClick={order=value;orderMenu=false})
                }}
            }
            NexusFloatingAction("Filter",if(metadata.active)"Edit active search filters" else "Filter results"){filterDialog=true}
            NexusFloatingAction("Refresh","Refresh displayed sources"){
                epoch++
                frontiers.filterNot{it.busy}.forEach{it.retry()}
                if((sourceFilter=="TeraBox"||sourceFilter=="All sources")&&clouds.size!=selectedAccounts.size)cloudRetry++
            }
        }
        if(sourceError.isNotBlank()||openError.isNotBlank())Text(listOf(sourceError,openError).filter{it.isNotBlank()}.joinToString(" · "),color=MaterialTheme.colorScheme.error,modifier=Modifier.padding(8.dp))
        if(opening)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(start=6.dp,end=6.dp,bottom=72.dp)){
            fun visible(group:String)=sourceFilter=="All sources"||sourceFilter==group
            val unavailable=visible("TeraBox")&&clouds.size!=selectedAccounts.size
            val blocked=unavailable||sourceError.isNotBlank()||frontiers.any{it.problem.isNotBlank()}
            val searching=!sourcesReady||frontiers.any{it.busy}
            val incomplete=frontiers.any{it.pending}
            val failedSources=frontiers.filter{it.problem.isNotBlank()}
            val affected=failedSources.singleOrNull()
            val signIn=clouds.firstOrNull{it.needsSession&&"cloud:"+it.account.scope==affected?.id}
            val summary=when{
                signIn!=null->signIn.account.label+" · verify access"
                affected!=null->affected.label+" · coverage incomplete"
                blocked->"Some sources are unavailable"
                searching->"Checking connected sources"
                incomplete->"Indexing · available matches shown"
                else->"Source details"
            }
            if(frontiers.isNotEmpty())item(key="coverage"){
                NexusSearchReadout(loaded,summary,blocked,searching||incomplete&&!blocked,showEvidence,
                    {showEvidence=!showEvidence}){
                    if(!showEvidence&&affected!=null)TextButton(enabled=!affected.busy,onClick=affected.retry){Text("Retry")}
                }
            }
            if(visible("TeraBox")&&selectedAccounts.isNotEmpty()&&
                (sourceFilter=="TeraBox"||unavailable||clouds.any{it.problem.isNotBlank()||it.blockedPages>0}))
                item(key="browse-reconnect"){
                    BrowseReconnectAction(selectedAccounts){previous,verified->
                        if(previous==verified.scope){
                            clouds.firstOrNull{it.account.scope==previous}?.refreshCatalogue()?:run{cloudRetry++}
                        }else{
                            sourceFilter="TeraBox"
                            selectedScope=verified.scope
                        }
                        epoch++
                    }
                }
            // Keep zero-result sources and separate scanner evidence available
            // on disclosure, never as empty sections above the real matches.
            if(showEvidence)frontiers.forEach{f->item(key="evidence:"+f.id){
                val cloud=clouds.firstOrNull{"cloud:"+it.account.scope==f.id}
                Column(Modifier.padding(horizontal=8.dp,vertical=4.dp)){
                    Text(f.label+" · "+f.rows.size+" loaded"+
                        (if(f.busy)" · searching" else if(f.pending)" · partial" else ""),
                        style=MaterialTheme.typography.labelMedium)
                    if(cloud!=null)Text(cloud.coverage.caption(),color=NexusVisual.muted,fontSize=12.sp)
                    if(f.problem.isNotBlank()){
                        Text(f.problem,color=MaterialTheme.colorScheme.error,fontSize=12.sp)
                        Row{
                            TextButton(enabled=!f.busy,onClick=f.retry){Text("Retry "+f.label)}
                        }
                    }
                }
            }}
            if(order=="Relevance"){
                // Group only nonempty content. The owning frontier and exact
                // open closure survive grouping; no shared source cursor.
                val groups=frontiers.flatMap{f->f.rows.map{f.id to it}}.groupBy{(_,hit)->hit.kind()}
                groups.forEach{(kind,matches)->
                    val visual=kind in setOf("Image","Video","Book")
                    val targetWidth=when(kind){"Video"->244;"Book"->150;else->166}
                    val columns=if(visual)(width/targetWidth).coerceIn(1,5) else 1
                    val heading=when(kind){"Audio"->"Audio";else->kind+"s"}
                    item(key="kind:"+kind){
                        Row(Modifier.fillMaxWidth().padding(horizontal=6.dp,vertical=8.dp),
                            verticalAlignment=Alignment.CenterVertically){
                            Text(heading,color=NexusVisual.text,fontSize=18.sp,fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold)
                            Spacer(Modifier.width(9.dp))
                            Text(matches.size.toString(),color=NexusVisual.muted,fontSize=13.sp)
                        }
                    }
                    items(matches.chunked(columns),key={line->line.first().first+":"+line.first().second.key}){line->
                        Row(Modifier.fillMaxWidth().padding(bottom=6.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            line.forEach{(id,hit)->key(id,hit.key){
                                Box(Modifier.weight(1f)){LibraryResultRow(hit,tile=visual){choose(hit)}}
                            }}
                            repeat(columns-line.size){Spacer(Modifier.weight(1f))}
                        }
                    }
                }
                if(groups.isEmpty()&&frontiers.isNotEmpty())item{
                    Text(NexusFederationPolicy.emptyMessage(!searching,blocked,incomplete,frontiers.any{it.more}),
                        modifier=Modifier.padding(8.dp),color=NexusVisual.muted)
                }
                frontiers.filter{it.more&&!it.busy}.forEach{f->item(key="more:"+f.id){
                    TextButton(onClick=f.page){Text("More "+f.label+" results")}
                }}
            }else{
                if(order in listOf("Newest first","Oldest first"))item(key="unknown-dates"){
                    Text("Unknown original dates appear last.",fontSize=12.sp,color=NexusVisual.muted,modifier=Modifier.padding(horizontal=8.dp))
                }
                ordered?.exceptionOrNull()?.let{error->item(key="ordered-error"){
                    Text(error.message?:"Source order changed · refresh results",color=MaterialTheme.colorScheme.error,modifier=Modifier.padding(8.dp))
                }}
                prefix?.let{result->
                    items(result.rows,key={it.key}){hit->LibraryResultRow(hit){choose(hit)}}
                    if(result.more)item(key="ordered-more"){
                        TextButton(enabled=frontiers.none{it.busy},onClick={requested=Math.addExact(requested,64)}){Text("More ordered results")}
                    }
                    if(result.rows.isEmpty()&&frontiers.isNotEmpty())item{
                        Text(NexusFederationPolicy.emptyMessage(!searching,blocked,incomplete,result.more),
                            modifier=Modifier.padding(8.dp),color=NexusVisual.muted)
                    }
                }
            }
            if(visible("Device folders")&&devices.isEmpty()&&sourcesReady&&sourceError.isBlank()&&
                (showEvidence||sourceFilter=="Device folders"))item{
                Text("No authorized device folders.",modifier=Modifier.padding(8.dp),color=NexusVisual.muted)
            }
            if(visible("TeraBox")&&selectedAccounts.isEmpty()&&sourcesReady&&sourceError.isBlank()&&
                (showEvidence||sourceFilter=="TeraBox"))item{
                Text(if(selectedScope!=null)"Selected account disconnected. Choose another source." else "No connected TeraBox account.",
                    modifier=Modifier.padding(8.dp),color=NexusVisual.muted)
            }
            if(visible("TeraBox")&&clouds.size!=selectedAccounts.size)item{TextButton(onClick={cloudRetry++}){Text("Retry unavailable TeraBox accounts")}}
        }
    }
}
