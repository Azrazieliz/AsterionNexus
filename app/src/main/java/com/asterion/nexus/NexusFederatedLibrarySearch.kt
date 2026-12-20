package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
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
    val choices=listOf("All sources","Registered originals","Book text","Device folders","TeraBox")
    /** Limit the query *before* creating indexes. A hidden source must
     * not scan its catalogue or contact its provider to answer a search. */
    fun folderKey(tree:String,epoch:String)=NexusOriginalStore.sourceKey("library-tree:"+tree.length+":"+tree+":"+epoch)
    data class Routes(private val selected:String,private val scope:String?){
        private val all=selected=="All sources" && scope==null
        val registered=all||selected=="Registered originals"&&scope==null
        val text=all||selected=="Book text"&&scope==null
        val device=all||selected=="Device folders"
        val terabox=all||selected=="TeraBox"
        fun permits(account:String)=terabox&&(scope==null||scope==account)
        fun permitsFolder(tree:String,epoch:String)=device&&(scope==null||scope==folderKey(tree,epoch))
    }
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
    fun sameSnapshot(expectedGeneration:Int,expectedCount:Long,generation:Int,count:Long,mutable:Boolean,
        previousPartial:Boolean=false):Boolean=
        expectedGeneration==generation&&(!(mutable||previousPartial)||expectedCount==count)
}
private data class LibrarySources<out T>(val entries:T,val epoch:Int=-1,val problem:String="")
private data class LibraryAccess(
    val cloud:LibrarySources<List<FgTeraboxClient.Account>>,
    val folders:LibrarySources<Map<Uri,String>>,
)

/** Enumerate only locally retained connections. Label discovery does not
 * start a scanner. Separate effects preserve healthy sources on failure. */
@Composable
private fun rememberLibraryAccess(epoch:Int,readAccounts:Boolean,readFolders:Boolean):LibraryAccess{
    val context=LocalContext.current.applicationContext
    var cloud by remember{mutableStateOf(LibrarySources(emptyList<FgTeraboxClient.Account>()))}
    var folders by remember{mutableStateOf(LibrarySources(emptyMap<Uri,String>()))}
    LaunchedEffect(epoch,readAccounts){
        if(!readAccounts){cloud=LibrarySources(emptyList());return@LaunchedEffect}
        cloud=try{
            LibrarySources(NexusCloudAccess(context,false).checked().accounts.toList(),epoch)
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){LibrarySources(emptyList(),epoch,"Could not read connected TeraBox accounts")}
    }
    LaunchedEffect(epoch,readFolders){
        if(!readFolders){folders=LibrarySources(emptyMap());return@LaunchedEffect}
        folders=try{
            LibrarySources(com.ailm.android.runtime.NexusMetadataRead.read{
                NexusSourceRegistry(context).connections().filterKeys{it.authority!=FgTeraboxDocumentsProvider.AUTHORITY}
            },epoch)
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){LibrarySources(emptyMap(),epoch,"Could not read connected device folders")}
    }
    return LibraryAccess(cloud,folders)
}

@Composable
private fun LibrarySourceChoices(access:LibraryAccess,choose:(String,String?)->Unit){
    NexusFederationPolicy.choices.forEach{choice->
        DropdownMenuItem(text={Text(choice)},onClick={choose(choice,null)})
    }
    access.cloud.entries.forEach{account->DropdownMenuItem(text={Text("TeraBox · "+account.label)},
        onClick={choose("TeraBox",account.scope)})}
    access.folders.entries.forEach{(root,epoch)->
        val label=remember(root){runCatching{NexusDeviceRootLabel.of(root).full}.getOrNull()}
        if(label!=null)DropdownMenuItem(text={Text(label,maxLines=3,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)},
            onClick={choose("Device folders",NexusFederationPolicy.folderKey(root.toString(),epoch))})
    }
    for(problem in listOf(access.cloud.problem,access.folders.problem))if(problem.isNotBlank())
        DropdownMenuItem(enabled=false,text={Text(problem)},onClick={})
}

/** Choose scope before typing. An explicit tree choice is retained by
 * opaque grant key, not by path and never by display name. */
@Composable
internal fun NexusPrivateSearchSources(group:String,selected:String?,choose:(String,String?)->Unit){
    var menu by remember{mutableStateOf(false)}
    val access=rememberLibraryAccess(if(menu)1 else 0,menu||selected!=null&&group=="TeraBox",
        menu||selected!=null&&group=="Device folders")
    val label=when{
        selected==null->group
        group=="TeraBox"->access.cloud.entries.firstOrNull{it.scope==selected}?.label?:"Selected TeraBox account"
        else->access.folders.entries.entries.firstOrNull{(root,epoch)->
            NexusFederationPolicy.folderKey(root.toString(),epoch)==selected
        }?.let{runCatching{NexusDeviceRootLabel.of(it.key).let{label->label.title+" · "+label.key}}.getOrNull()}
            ?:"Selected device folder"
    }
    Box{
        TextButton(onClick={menu=true}){Text("Search in · "+label,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)}
        DropdownMenu(menu,{menu=false}){
            LibrarySourceChoices(access){next,scope->choose(next,scope);menu=false}
        }
    }
}

private class LibraryOpening(private val tasks:CoroutineScope){
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf(""); private set
    private var job:Job?=null
    fun select(hit:LibraryHit){
        if(busy)return
        busy=true;error=""
        job=tasks.launch{
            try{hit.open()}catch(cancelled:CancellationException){throw cancelled}
            catch(e:Exception){error=e.message?:"Selected original unavailable"}
            finally{busy=false}
        }
    }
    fun cancel(){job?.cancel()}
}

/** Never let a matching digest silently replace a chosen name, owner or
 * location. Book text is private; its result previews cannot fetch cloud
 * originals just because a matching location is in the Registry. */
private fun currentRegistered(context:Context,item:NexusRegistry.Item):NexusRegistry.Item? =
    NexusRegistry(context).findLocation(item.locationId,item.sha256)
        ?.takeIf{it.registeredSelectionKey()==item.registeredSelectionKey()}

private fun registeredPreview(context:Context,item:NexusRegistry.Item):Bitmap?{
    if(item.sourceKind=="cloud-verified")return null
    val current=currentRegistered(context,item)?:return null
    val bitmap=NexusContentThumbnail.load(context,current)?:return null
    return bitmap.takeIf{currentRegistered(context,item)!=null}
}

private data class LibraryHit(
    val key:String,val name:String,val mime:String,val bytes:Long,val modified:Long,
    val detail:String,val folder:Boolean=false,val sortTie:String=key,
    val cloud:FolderMatch?=null,val localPreview:((CancellationSignal)->Bitmap?)?=null,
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
        if(reset){rows=emptyList();revision=null;next=0}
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
            catch(e:Exception){rows=emptyList();revision=null;next=null;problem=e.message?:"Search unavailable"}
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
    private val epochKey=NexusFederationPolicy.folderKey(root.toString(),epoch)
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
    // Grant discovery may call Android over Binder and persist an observed
    // revocation. Never perform it, start the index or close SQLite on Main.
    private val workers=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private var admission:Job?=null
    private var partial=false
    private class Request(val serial:Int,val offset:Int,val generation:Int,val seen:Long,val partial:Boolean,
        val prefix:List<LibraryHit>)
    private class Page(val rows:List<LibraryHit>,val next:Int?,val generation:Int,val count:Long,
        val partial:Boolean,val building:Boolean,val incomplete:Boolean)
    @Volatile private var pending:Request?=null
    private fun unavailable(message:String){
        pending=null
        rows=emptyList();next=null;busy=false;building=false;refreshPending=false
        generation=-1;seen=-1L;loadedOffset=0;partial=false
        problem=message
    }
    fun page(reset:Boolean=false,force:Boolean=false){
        if(closed||busy)return
        val offset=if(reset)0 else next?:return
        val request=Request(++token,offset,generation,seen,partial,if(offset==0) emptyList() else rows)
        pending=request
        if(reset){rows=emptyList();next=0;loadedOffset=0}
        busy=true;problem=""
        admission=workers.launch{
            try{
                if(!connected())return@launch reject(request,"Folder connection changed · refresh results")
                if(force)index.ensure(root,true)
                if(!closed&&pending===request)
                    index.search(root,query,"all",offset,request.serial,order,filter.name,filter.minimum,filter.maximum)
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){reject(request,"Folder search unavailable · retry this folder")}
        }
    }
    private fun reject(request:Request,message:String){
        main.post{if(!closed&&pending===request)unavailable(message)}
    }
    fun refresh()=page(true,true)
    private fun hit(row:JSONObject):LibraryHit{
        val id=row.getString("id")
        val uri=DocumentsContract.buildDocumentUriUsingTree(root,id)
        val name=row.getString("name")
        val mime=row.optString("mime","application/octet-stream")
        val size=row.optLong("size",-1)
        val modified=row.optLong("modified",0)
        val folder=row.optBoolean("folder")
        fun verified(signal:CancellationSignal):Uri{
            signal.throwIfCanceled()
            check(connected()){"Folder connection changed"}
            val fields=arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            context.contentResolver.query(uri,fields,null,null,null,signal)?.use{c->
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
                val count=c.extras.getInt(android.content.ContentResolver.EXTRA_TOTAL_COUNT,-1)
                check((count==-1||count==1)&&!c.moveToNext()&&!c.extras.getBoolean(DocumentsContract.EXTRA_LOADING,false)&&
                    c.extras.getString(DocumentsContract.EXTRA_ERROR).isNullOrBlank()){"File identity not confirmed"}
            }?:error("Selected original unavailable")
            check(connected()){"Folder connection changed"}
            return uri
        }
        val key=epochKey+":"+uri+":"+modified+":"+size
        return LibraryHit(key,name,mime,size,modified,label,
            folder=folder,sortTie="device:"+root+":"+id,location=row.optString("searchPath"),
            localPreview={signal->
                val source=verified(signal)
                val bitmap=if(NexusFolderPolicy.visible("Books",name,mime,false))
                    NexusBookCovers.load(context,source,name,size,modified,epochKey)
                else context.contentResolver.loadThumbnail(source,android.util.Size(192,192),signal)
                verified(signal)
                bitmap
            }){
            val signal=CancellationSignal()
            val exact=try{com.ailm.android.runtime.NexusMetadataRead.read{verified(signal)}}
                finally{signal.cancel()}
            check(!closed&&rows.any{it.key==key&&it.name==name&&it.mime==mime&&it.folder==folder}){
                "Folder result changed · refresh results"
            }
            if(folder)openFolder(root,id,name)else openFile(exact,mime,name,-1)
        }
    }
    /** FgSearchIndex calls listeners from its query and scanner workers.
     * Bind the page to its immutable prefix before doing any expensive work.
     * Only the bounded result assignment belongs on the UI thread. */
    override fun onResult(json:String){
        val request=pending?:return
        if(closed)return
        val result=try{JSONObject(json)}
            catch(_:Exception){return reject(request,"Could not read the folder search page")}
        if(result.optInt("token",-1)!=request.serial||result.optString("root")!=root.toString())return
        if(result.optBoolean("catalogueChanged")){
            if(!connected())return reject(request,"Folder connection changed · refresh results")
            val stillBuilding=result.optBoolean("building")
            main.post{
                if(closed||pending!==request)return@post
                val retryFirstPage=request.offset==0&&(!stillBuilding||refreshPending)
                unavailable(if(stillBuilding)"" else "Folder catalogue changed · refresh results")
                if(retryFirstPage)page(true) else building=stillBuilding
            }
            return
        }
        val page=try{
            if(!result.has("hasMore")||result.optInt("offset",-1)!=request.offset)
                return reject(request,"Could not read this folder · check access and retry")
            val gen=result.getInt("generation")
            val count=result.getLong("indexed")
            val scratch=result.getInt("active_generation")==0
            if(request.offset>0&&!NexusFederationPolicy.sameSnapshot(request.generation,request.seen,
                gen,count,scratch,request.partial)){
                return reject(request,"Folder catalogue changed · refresh results")
            }
            val items=result.getJSONArray("items")
            val incoming=List(items.length()){hit(items.getJSONObject(it))}
            NexusFolderViewPolicy.requireDisjoint(request.prefix.map{it.key},incoming.map{it.key})
            val following=NexusFederationPolicy.nextOffset(request.offset,incoming.size,result.getBoolean("hasMore"))
            Page(request.prefix+incoming,following,gen,count,scratch,result.getBoolean("building"),result.optString("error").isNotBlank())
        }catch(_:Exception){return reject(request,"Folder page changed · refresh results")}
        if(!connected())return reject(request,"Folder connection changed · refresh results")
        main.post{
            if(closed||pending!==request)return@post
            pending=null;busy=false
            building=page.building;partial=page.partial
            rows=page.rows;next=page.next;generation=page.generation;seen=page.count;loadedOffset=request.offset
            problem=if(page.incomplete)"Folder index incomplete · retry this folder" else ""
            if(refreshPending&&loadedOffset==0){refreshPending=false;this.page(true)}
        }
    }
    override fun onProgress(json:String){
        if(closed)return
        val state=runCatching{JSONObject(json)}.getOrNull()?:return
        if(state.optString("root")!=root.toString())return
        val allowed=connected()
        val indexing=state.optBoolean("building")
        val incomplete=state.optString("error").isNotBlank()
        main.post{
            if(closed)return@post
            if(!allowed){unavailable("Folder connection changed · refresh results");return@post}
            val wasBuilding=building
            building=indexing
            if(incomplete)problem="Folder index incomplete · retry this folder"
            if(wasBuilding&&!building){
                if(loadedOffset>0)problem="Folder catalogue updated · refresh results"
                else if(busy)refreshPending=true else page(true)
            }
        }
    }
    override fun close(){
        closed=true;pending=null
        admission?.cancel()
        workers.launch{try{index.close()}catch(_:Exception){}finally{workers.cancel()}}
    }
}

/** Pixels are decorations only. Selecting the row always reopens its original
 * through the source-specific revision/scope checks, never a preview URI. */
@Composable
private fun LibraryResultRow(hit:LibraryHit,tile:Boolean=false,choose:()->Unit){
    val bitmap=when{
        hit.folder->null
        hit.cloud!=null->searchPreview(hit.cloud)
        hit.localPreview!=null->{
            val signal=remember(hit.key){CancellationSignal()}
            DisposableEffect(signal){onDispose{signal.cancel()}}
            val image by key(hit.key){produceState<Bitmap?>(null,hit.key){
                value=try{runInterruptible(Dispatchers.IO){hit.localPreview.invoke(signal)}}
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
    onFolder:(Uri?,String,String,Long?,String?)->Unit,sourceFilter:String,selectedScope:String?,chooseSource:(String,String?)->Unit){
    val activity=LocalContext.current as android.app.Activity
    val context=activity.applicationContext
    val tasks=rememberCoroutineScope()
    val open by rememberUpdatedState(onOpen)
    val folder by rememberUpdatedState(onFolder)
    val routes=NexusFederationPolicy.Routes(sourceFilter,selectedScope)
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
    val access=rememberLibraryAccess(epoch,routes.terabox||menu,routes.device||menu)
    val cloudResult=access.cloud
    val folderResult=access.folders
    val accounts=if(cloudResult.epoch==epoch)cloudResult.entries else emptyList()
    val roots=remember(routes,folderResult.entries){
        folderResult.entries.filter{(tree,grant)->routes.permitsFolder(tree.toString(),grant)}
    }
    val sourceError=listOfNotNull(
        cloudResult.problem.takeIf{routes.terabox&&it.isNotBlank()},
        folderResult.problem.takeIf{routes.device&&it.isNotBlank()},
    ).joinToString(" · ")
    val sourcesReady=(!routes.terabox||cloudResult.epoch==epoch)&&(!routes.device||folderResult.epoch==epoch)
    val opening=remember(query,order,metadata,sourceFilter,selectedScope,epoch){LibraryOpening(tasks)}
    DisposableEffect(lifecycle,opening){
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_PAUSE)opening.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer);opening.cancel()}
    }
    val local:LocalSearchPages?=remember(query,order,metadata,routes.registered){
        if(!routes.registered)return@remember null
        LocalSearchPages(tasks,{NexusRegistry(context).searchViewStamp()}){offset->
            val items=NexusRegistry(context).searchDevicePage(query,offset,64,"All",order,metadata.name,metadata.minimum,metadata.maximum)
            items.map{item->
                LibraryHit("registry:"+item.locationId+":"+item.sha256,item.displayName,item.mime,item.length,0,"Registered original",
                    sortTie="registry:"+item.locationId.toString().padStart(19,'0'),localPreview={
                        registeredPreview(context,item)
                    }){
                    val uri=runInterruptible(Dispatchers.IO){
                        val current=currentRegistered(context,item)
                        check(current!=null){"Selected registered location changed"}
                        NexusLibraryProvider.uriForItem(context,current)
                    }
                    open(uri,item.mime,item.displayName,-1)
                }
            } to NexusFederationPolicy.nextOffset(offset,items.size,items.size==64)
        }
    }
    val texts:LocalSearchPages?=remember(query,order,metadata,routes.text){
        if(!routes.text)return@remember null
        LocalSearchPages(tasks,{NexusBookIndex(context).searchViewStamp()}){offset->
            val matches=NexusBookIndex(context).searchPage(query,offset,64,order,metadata.name,metadata.minimum,metadata.maximum)
            val registry=NexusRegistry(context)
            matches.mapNotNull{hit->hit.displayedItem(registry)?.let{item->
                LibraryHit("text:"+item.locationId+":"+hit.sha256+":"+hit.chapter,item.displayName,item.mime,item.length,0,
                    (if(hit.boundary)"Text sections "+(hit.chapter+1)+"–"+(hit.chapter+2)
                     else "Chapter "+(hit.chapter+1))+" · "+hit.excerpt,sortTie="text:"+hit.sha256+":"+hit.chapter.toString().padStart(10,'0'),
                    localPreview={registeredPreview(context,item)}){
                    runInterruptible(Dispatchers.IO){
                        val selected=currentRegistered(context,item)
                        check(selected!=null && selected.sha256==hit.sha256){"Selected original unavailable"}
                        check(NexusBookIndex(context).resolveHit(hit.sha256,hit.chapter,query)?.crossesSection()==hit.boundary){
                            "Indexed match changed; refresh the results"
                        }
                        check(currentRegistered(context,item)!=null){"Selected original unavailable"}
                    }
                    NexusFileOpen.openIndexedMatch(activity,item,hit,query)
                }
            }} to NexusFederationPolicy.nextOffset(offset,matches.size,matches.size==64)
        }
    }
    DisposableEffect(local){local?.page();onDispose{local?.close()}}
    DisposableEffect(texts){texts?.page();onDispose{texts?.close()}}
    val devices=remember(roots,query,order,metadata){roots.map{(root,epoch)->DeviceSearchPages(context,root,epoch,query,order,metadata,
        {u,m,n,p->open(u,m,n,p)},{r,i,n->folder(r,i,n,null,epoch)})}}
    DisposableEffect(devices){devices.forEach{it.page()};onDispose{devices.forEach{it.close()}}}
    // The shared resume snapshot verifies all retained tree epochs in one
    // worker read. Hide pages until that check returns; on a changed grant
    // the remembered source is replaced, not reopened under its old key.
    val visibleDevices=if(folderResult.epoch==epoch)devices else emptyList()
    var cloudRetry by remember{mutableIntStateOf(0)}
    val selectedAccounts=accounts.filter{routes.permits(it.scope)}
    val clouds=remember(selectedAccounts.map{it.scope},query,cloudRetry,order,metadata){
        selectedAccounts.mapNotNull{account->runCatching{ScopedFolderSearch(context,account,"All",order,metadata)}.getOrNull()}
    }
    DisposableEffect(clouds){clouds.forEach{it.search(query)};onDispose{clouds.forEach{it.close()}}}
    RecheckBrowseAccess(clouds)
    fun choose(hit:LibraryHit){
        if(!activity.isFinishing && !activity.isDestroyed &&
            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))opening.select(hit)
    }
    fun cloudHit(match:FolderMatch)=LibraryHit("cloud:"+match.version,match.name,match.mime,match.size,
        com.openlocal.office.core.FgCloudRevision.canonicalMillis(match.modified),match.account.label,folder=match.directory,
        sortTie="cloud:"+match.account.scope+":"+match.path,cloud=match,location=match.parent){
        val source=clouds.firstOrNull{it.account.scope==match.account.scope}?:error("Account disconnected")
        val exact=try{runInterruptible(Dispatchers.IO){match.selection(context)}}
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){error("Original changed or unavailable. Refresh this source.")}
        check(source.recheckAccess()&&source.rows.any{it.version==match.version&&it.directory==match.directory}){"Result changed. Refresh this source."}
        when(exact){
            is NexusSearchTarget.Folder->folder(null,match.account.scope,match.path,exact.objectId,null)
            is NexusSearchTarget.Original->open(exact.uri,match.mime,match.name,-1)
        }
    }
    val cloudPages=clouds.map{source->key(source.account.scope){
        remember(source,source.rows){source.rows.map(::cloudHit)}
    }}
    val frontiers=buildList{
        if(local!=null)add(SearchFrontier("registry","Registered originals","Registered originals",local.rows,local.next!=null,
            local.busy,false,local.problem,{local.page()},{local.page(true)}))
        if(texts!=null)add(SearchFrontier("text","Book text","Book text",texts.rows,texts.next!=null,
            texts.busy,false,texts.problem,{texts.page()},{texts.page(true)}))
        visibleDevices.forEach{d->add(SearchFrontier("device:"+d.root,"Device folders",d.label,d.rows,d.next!=null,
            d.busy,d.building,d.problem,{d.page()},{d.refresh()}))}
        clouds.forEachIndexed{index,c->
            val hits=cloudPages[index]
            val snapshot=NexusSearchOrder.cloudStream(c.account.scope,c.observedScope,hits,c.hasMore,c.loading,c.catalogueChanged)
            add(SearchFrontier("cloud:"+c.account.scope,"TeraBox",c.account.label,hits,c.canPage||c.loading,
                c.loading,c.building,c.problem.ifBlank{
                    if(c.catalogueChanged)"Catalogue changed · refresh results" else c.coverageGap?.explanation.orEmpty()
                },
                {c.more()},{c.retryResults()},snapshot))
        }
    }
    // Scanner progress and thumbnail arrivals do not change a loaded page.
    // Avoid rebuilding every media group or merging every prefix on redraw.
    val streams=frontiers.map{it.orderedPage}
    val ordered=remember(order,sourcesReady,requested,streams){
        if(order=="Relevance"||!sourcesReady)null else runCatching{
            NexusSearchOrder.prefix(order,streams,requested){it.orderValue()}
        }
    }
    val grouped=remember(order,frontiers.map{it.id to it.rows}){
        if(order=="Relevance")frontiers.flatMap{f->f.rows.map{f.id to it}}.groupBy{(_,hit)->hit.kind()}
        else emptyMap()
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
                    val sourceLabel=when{
                        selectedScope==null->sourceFilter
                        routes.device->visibleDevices.singleOrNull()?.label?:if(sourcesReady)"Check device folder" else sourceFilter
                        !sourcesReady||cloudResult.problem.isNotBlank()->sourceFilter
                        else->selectedAccounts.firstOrNull()?.label?:"Disconnected account"
                    }
                    Text(sourceLabel+(if(order!="Relevance")" · "+order else "")+(if(metadata.active)" · Filtered" else ""),
                        maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                DropdownMenu(menu,{menu=false}){
                    LibrarySourceChoices(access){group,slot->opening.cancel();chooseSource(group,slot);menu=false}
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
                opening.cancel()
                epoch++
                frontiers.filterNot{it.busy}.forEach{it.retry()}
                if((sourceFilter=="TeraBox"||sourceFilter=="All sources")&&clouds.size!=selectedAccounts.size)cloudRetry++
            }
        }
        if(sourceError.isNotBlank()||opening.error.isNotBlank())Text(listOf(sourceError,opening.error).filter{it.isNotBlank()}.joinToString(" · "),color=MaterialTheme.colorScheme.error,modifier=Modifier.padding(8.dp))
        if(opening.busy||!sourcesReady&&frontiers.isEmpty())LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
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
                            chooseSource("TeraBox",verified.scope)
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
                grouped.forEach{(kind,matches)->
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
                if(grouped.isEmpty()&&frontiers.isNotEmpty())item{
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
            if(visible("Device folders")&&devices.isEmpty()&&folderResult.epoch==epoch&&folderResult.problem.isBlank()&&
                (showEvidence||sourceFilter=="Device folders"))item{
                Text(if(selectedScope!=null)"Selected folder changed or disconnected. Choose it again."
                    else "No authorized device folders.",modifier=Modifier.padding(8.dp),color=NexusVisual.muted)
            }
            if(visible("TeraBox")&&selectedAccounts.isEmpty()&&cloudResult.epoch==epoch&&cloudResult.problem.isBlank()&&
                (showEvidence||sourceFilter=="TeraBox"))item{
                Text(if(selectedScope!=null)"Selected account disconnected. Choose another source." else "No connected TeraBox account.",
                    modifier=Modifier.padding(8.dp),color=NexusVisual.muted)
            }
            if(visible("TeraBox")&&clouds.size!=selectedAccounts.size)item{TextButton(onClick={cloudRetry++}){Text("Retry unavailable TeraBox accounts")}}
        }
    }
}
