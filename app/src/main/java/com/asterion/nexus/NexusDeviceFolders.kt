package com.asterion.nexus

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.foundation.lazy.staggeredgrid.items as deviceItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.ReaderCovers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect

/** Actual authorized device folders, not another import or content registry.
 * Existing indexed/pinned originals remain accessible at the root. */
private data class DeviceChild(val id:String,val name:String,val mime:String,val size:Long,val modified:Long,val uri:Uri){
    val folder get()=mime==DocumentsContract.Document.MIME_TYPE_DIR
    val resolved=if(folder)mime else NexusFileOpen.resolveMime(mime,name)
    val version=uri.toString()+":"+modified+":"+size
    // A path-only or weak listing cannot reselect changed bytes after reload.
    // It may still be viewed for the lifetime of this one observation.
    val imageKey=if(folder||!resolved.startsWith("image/"))null
        else if(size<=0L||modified<=0L)"display:"+java.util.UUID.randomUUID()
        else galleryWitness(version)
    fun playback():NexusFileOpen.PlaybackItem{
        val revision=NexusDeviceRevision.Observation(size,modified).revision(uri)
        return NexusFileOpen.PlaybackItem(uri,resolved,name,revision?.identity()?:uri.toString())
    }
}
private data class DevicePage(val rows:List<DeviceChild>,val more:Boolean)

private fun children(context:Context,tree:Uri,id:String,offset:Int):DevicePage{
    val provider=context.contentResolver
    val child=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id)
    val fields=arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED)
    val pageSize=96
    val args=Bundle().apply{
        putInt(ContentResolver.QUERY_ARG_OFFSET,offset)
        putInt(ContentResolver.QUERY_ARG_LIMIT,pageSize+1)
    }
    val rows=ArrayList<DeviceChild>(pageSize)
    var more=false
    var cursor=provider.query(child,fields,args,null)?:error("Folder provider did not respond")
    val initialHonoured=cursor.extras.getStringArray(ContentResolver.EXTRA_HONORED_ARGS).orEmpty().toSet()
    if(offset>0&&ContentResolver.QUERY_ARG_OFFSET !in initialHonoured&&ContentResolver.QUERY_ARG_LIMIT in initialHonoured){
        // A provider that honors limit but not offset needs a fresh unrestricted
        // cursor; local advancement still returns only one bounded UI page.
        cursor.close()
        cursor=provider.query(child,fields,null,null,null)?:error("Folder provider did not respond")
    }
    cursor.use{c->
        val honoured=c.extras.getStringArray(ContentResolver.EXTRA_HONORED_ARGS).orEmpty().toSet()
        // Some SAF providers ignore paging arguments. Advance their cursor
        // locally rather than returning the first page repeatedly.
        if(offset>0&&ContentResolver.QUERY_ARG_OFFSET !in honoured&&!c.moveToPosition(offset-1))
            throw java.io.IOException("Folder changed during paging; refresh the folder")
        val index=fields.map{c.getColumnIndex(it)}
        check(index[0]>=0&&index[1]>=0&&index[2]>=0){"Folder metadata unavailable"}
        while(c.moveToNext()){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Folder browsing paused")
            if(rows.size==pageSize){more=true;break}
            val childId=c.getString(index[0])
            check(!childId.isNullOrBlank()&&childId!=id){"Folder contains an invalid document identity"}
            val name=c.getString(index[1])?:"File"
            val mime=c.getString(index[2])?:"application/octet-stream"
            val size=if(index[3]<0||c.isNull(index[3]))-1L else c.getLong(index[3])
            val modified=if(index[4]<0||c.isNull(index[4]))0L else c.getLong(index[4])
            rows.add(DeviceChild(childId,name,mime,size,modified,
                DocumentsContract.buildDocumentUriUsingTree(tree,childId)))
        }
        val extras=c.extras
        check(!extras.getBoolean(DocumentsContract.EXTRA_LOADING,false)&&
            extras.getString(DocumentsContract.EXTRA_ERROR).isNullOrBlank()){"Folder provider returned an incomplete page"}
        val total=extras.getInt(ContentResolver.EXTRA_TOTAL_COUNT,-1)
        if(total>=0&&offset.toLong()+rows.size<total){
            check(rows.size==pageSize){"Folder provider returned a short page; refresh the folder"}
            more=true
        }
        if(offset>0)check(rows.isNotEmpty()){"Folder changed during paging; refresh the folder"}
    }
    return DevicePage(rows,more)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NexusDeviceFolders(
    category:String,query:String,modifier:Modifier=Modifier,
    onOpen:(Uri,String,String,Int)->Unit,
    searchVisible:Boolean,onClearQuery:()->Unit,previewEnabled:Boolean=false,
    requestedFolder:List<String> = emptyList(),
    onFolderRequestConsumed:()->Unit={},
    indexedContent:@Composable ()->Unit
){
    val activity=LocalContext.current as Activity
    val registry=remember(activity){NexusSourceRegistry(activity)}
    val viewPrefs=remember(activity){activity.getSharedPreferences("nexus_device_folder_views",Context.MODE_PRIVATE)}
    var roots by remember{mutableStateOf(registry.roots().filter{it.authority!=FgTeraboxDocumentsProvider.AUTHORITY})}
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle,registry){
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME)
                roots=registry.roots().filter{it.authority!=FgTeraboxDocumentsProvider.AUTHORITY}
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    var treeText by rememberSaveable{mutableStateOf("")}
    var history by rememberSaveable{mutableStateOf(emptyList<String>())}
    var names by rememberSaveable{mutableStateOf(emptyList<String>())}
    var error by remember{mutableStateOf("")}
    var refresh by remember{mutableIntStateOf(0)}
    val folderStates=rememberSaveableStateHolder()
    var savedFolders by rememberSaveable{mutableStateOf(arrayListOf<String>())}
    var menu by remember{mutableStateOf(false)}
    var previewTree by remember{mutableStateOf<Uri?>(null)}
    val tasks=rememberCoroutineScope()
    var observationBusy by remember{mutableStateOf(false)}
    var observationMessage by remember{mutableStateOf("")}
    fun observe(tree:Uri,folder:String?){
        if(observationBusy)return
        observationBusy=true;observationMessage=""
        tasks.launch{
            try{
                runInterruptible(Dispatchers.IO){NexusLibraryInventory.observeDevice(activity.applicationContext,tree,folder)}
                observationMessage=if(folder==null)"Whole device-tree observation queued" else "Selected subtree observation queued; other metadata remains historical"
            }catch(cancelled:CancellationException){throw cancelled}
            catch(e:Exception){observationMessage=e.message?:"Device observation unavailable"}
            finally{observationBusy=false}
        }
    }
    val chromeVisible=LocalNexusChromeVisible.current
    LaunchedEffect(chromeVisible){if(!chromeVisible)menu=false}
    val tree=roots.firstOrNull{it.toString()==treeText}
    fun rootName(uri:Uri)=runCatching{DocumentsContract.getTreeDocumentId(uri).substringAfterLast('/').substringAfterLast(':')}
        .getOrNull()?.ifBlank{"Device folder"}?:"Device folder"
    fun select(uri:Uri){
        if(searchVisible||query.isNotBlank())onClearQuery()
        treeText=uri.toString()
        history=listOf(DocumentsContract.getTreeDocumentId(uri))
        names=listOf(rootName(uri))
        error=""
    }
    LaunchedEffect(requestedFolder){
        if(requestedFolder.size!=3)return@LaunchedEffect
        val root=Uri.parse(requestedFolder[0])
        val target=requestedFolder[1]
        try{
            val chain=runInterruptible(Dispatchers.IO){
                require(root in registry.roots()){"Folder access revoked"}
                val base=DocumentsContract.getTreeDocumentId(root)
                val document=DocumentsContract.buildDocumentUriUsingTree(root,target)
                val fields=arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE)
                fun name(id:String):String{
                    val uri=DocumentsContract.buildDocumentUriUsingTree(root,id)
                    return activity.contentResolver.query(uri,fields,null,null,null)?.use{c->
                        check(c.moveToFirst()&&c.getString(0)==id&&c.getString(2)==DocumentsContract.Document.MIME_TYPE_DIR){"Folder changed"}
                        c.getString(1)
                    }?:throw java.io.IOException("Folder unavailable")
                }
                val last=name(target)
                val path=runCatching{DocumentsContract.findDocumentPath(activity.contentResolver,document)?.path}.getOrNull()
                // If the provider cannot disclose ancestry, retain a direct
                // jump from the granted root, not a fabricated path of names.
                val ids=path?.dropWhile{it!=base}?.takeIf{it.firstOrNull()==base&&it.lastOrNull()==target}
                    ?:listOf(base,target).distinct()
                val labels=ids.map{if(it==base)rootName(root)else if(it==target)last else name(it)}
                require(root in registry.roots()){"Folder access revoked"}
                ids to labels
            }
            treeText=root.toString();history=chain.first;names=chain.second;error=""
        }catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.message?:"Selected folder unavailable"}
        finally{onFolderRequestConsumed()}
    }
    fun up(){
        if(history.size>1){history=history.dropLast(1);names=names.dropLast(1)}
        else{treeText="";history=emptyList();names=emptyList()}
        error=""
    }
    val back=NexusNavigationFrame.folderBack(searchVisible,query,treeText.isNotEmpty())
    BackHandler(enabled=back!=NexusNavigationFrame.FolderBack.DEFER){
        if(back==NexusNavigationFrame.FolderBack.CLOSE_SEARCH)onClearQuery()
        else if(tree==null){treeText="";history=emptyList();names=emptyList()}else up()
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
        if(uri!=null){
            runCatching{
                require(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY){"Open TeraBox from Library"}
                activity.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                registry.add(uri)
                roots=registry.roots().filter{it.authority!=FgTeraboxDocumentsProvider.AUTHORITY}
                select(uri)
            }.onFailure{error=it.message?:"Folder access unavailable"}
        }
    }
    var writeRequested by rememberSaveable{mutableStateOf("")}
    val writePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
        if(uri!=null)runCatching{
            require(uri.toString()==writeRequested){"Select the same connected folder to enable organization"}
            activity.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            check(NexusDeviceOrganization.hasWrite(activity,uri)){"Write permission was not granted"}
            refresh++
        }.onFailure{error=it.message?:"Organization access unavailable";observationMessage=error}
        writeRequested=""
    }
    val requestChrome=LocalNexusRequestChrome.current
    val atRoots=tree==null||history.isEmpty()
    @Composable fun BoxScope.DevicePath(){
        if(chromeVisible)NexusFloatingPill(Modifier.align(Alignment.TopEnd).padding(8.dp)){
            Box{
                NexusFloatingAction("Folder","Device folders and path"){menu=true}
                DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                    DropdownMenuItem(text={Text("Connect folder")},onClick={menu=false;picker.launch(null)})
                    if(tree!=null&&history.isNotEmpty()){
                        DropdownMenuItem(text={Text("Parent folder")},onClick={menu=false;up()})
                        names.forEachIndexed{index,name->
                            DropdownMenuItem(text={Text(name)},onClick={
                                menu=false;history=history.take(index+1);names=names.take(index+1)
                            })
                        }
                        DropdownMenuItem(text={Text("Refresh folder")},onClick={menu=false;refresh++})
                        if(NexusDeviceOrganization.hasWrite(activity,tree)){
                            DropdownMenuItem(text={Text("Create folder")},onClick={menu=false;NexusDeviceOrganizationActions.createFolder(activity,tree,history.last()){refresh++}})
                        }else DropdownMenuItem(text={Text("Enable organization access")},onClick={
                            menu=false
                            android.app.AlertDialog.Builder(activity).setTitle("Allow organization of this folder?")
                                .setMessage("Select this same folder to authorize explicit move, rename, copy and folder creation operations. Existing files are not changed by granting access.")
                                .setNegativeButton("Cancel",null).setPositiveButton("Choose folder"){_,_->writeRequested=tree.toString();writePicker.launch(tree)}.show()
                        })
                        if(NexusDeviceOrganization.hasRead(activity,tree))
                            DropdownMenuItem(text={Text("Device organization history")},onClick={menu=false;NexusDeviceOrganizationActions.history(activity,tree){refresh++}})
                        DropdownMenuItem(text={Text("Cross-storage copy history")},onClick={menu=false;NexusMixedStorageActions.history(activity){refresh++}})
                        DropdownMenuItem(text={Text("Prepare device-tree previews")},onClick={menu=false;previewTree=tree})
                        DropdownMenuItem(text={Text("Observe selected subtree incrementally")},enabled=!observationBusy,onClick={menu=false;observe(tree,history.last())})
                        DropdownMenuItem(text={Text("Observe entire device tree")},enabled=!observationBusy,onClick={menu=false;observe(tree,null)})
                        DropdownMenuItem(text={Text("Disconnect folder")},onClick={
                            menu=false;registry.remove(tree)
                            roots=registry.roots().filter{it.authority!=FgTeraboxDocumentsProvider.AUTHORITY}
                            treeText="";history=emptyList();names=emptyList()
                        })
                    }
                    roots.forEach{uri->DropdownMenuItem(text={Text(rootName(uri))},onClick={menu=false;select(uri)})}
                }
            }
        }
    }
    previewTree?.let{chosen->NexusDevicePreviewDialog(chosen){previewTree=null}}
    Box(modifier.fillMaxSize()){
    Column(Modifier.fillMaxSize().safeDrawingPadding()){
        if(observationBusy)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        if(observationMessage.isNotBlank())Text(observationMessage,color=NexusVisual.muted,fontSize=12.sp,modifier=Modifier.padding(horizontal=10.dp,vertical=4.dp))
        if(tree==null&&treeText.isNotEmpty()){
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                Column(horizontalAlignment=Alignment.CenterHorizontally){
                    Text("This device folder is no longer connected",color=NexusVisual.muted)
                    TextButton(onClick={picker.launch(null)}){Text("Reconnect folder")}
                    TextButton(onClick={treeText="";history=emptyList();names=emptyList();error=""}){Text("Return to device Library")}
                }
            }
        }else if(tree==null||history.isEmpty()){
            if(roots.isNotEmpty())LazyRow(contentPadding=PaddingValues(start=10.dp,end=72.dp,top=4.dp,bottom=4.dp),
                horizontalArrangement=Arrangement.spacedBy(8.dp)){
                items(roots,key={it.toString()}){uri->
                    Surface(shape=RoundedCornerShape(10.dp),color=NexusVisual.panel,
                        modifier=Modifier.widthIn(min=110.dp,max=190.dp).combinedClickable(
                            onClick={select(uri)},onLongClick={select(uri);menu=true})){
                        Column(Modifier.padding(12.dp)){
                            NexusActionMark("Folder",NexusVisual.silver,24)
                            Text(rootName(uri),fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            if(error.isNotBlank())Text(error,color=NexusVisual.muted,fontSize=12.sp,modifier=Modifier.padding(10.dp))
            Box(Modifier.weight(1f).fillMaxWidth()){indexedContent()}
        }else{
            val id=history.last()
            val folderKey=org.json.JSONArray(listOf(treeText,id)).toString()
            LaunchedEffect(folderKey){
                val retained=ArrayList(savedFolders.filterNot{it==folderKey}+folderKey)
                while(retained.size>6)folderStates.removeState(retained.removeAt(0))
                savedFolders=retained
            }
            folderStates.SaveableStateProvider(folderKey){
            var rows by remember(treeText,id,refresh){mutableStateOf<List<DeviceChild>>(emptyList())}
            var offset by remember(treeText,id,refresh){mutableIntStateOf(0)}
            var next by remember(treeText,id,refresh){mutableStateOf(true)}
            var busy by remember(treeText,id,refresh){mutableStateOf(false)}
            var problem by remember(treeText,id,refresh){mutableStateOf("")}
            var loadedOffset by remember(treeText,id,refresh){mutableIntStateOf(-1)}
            fun requestPage(){
                // Until the requested offset has actually returned, further
                // viewport/anchor callbacks must not advance another page.
                if(!busy&&next&&rows.isNotEmpty()&&loadedOffset==offset)offset+=96
            }
            var columns by rememberSaveable{mutableIntStateOf(3)}
            var filterName by rememberSaveable{mutableStateOf(viewPrefs.getString("name:$folderKey","").orEmpty())}
            var filterMinimum by rememberSaveable{mutableStateOf(viewPrefs.getString("minimum:$folderKey","").orEmpty())}
            var filterMaximum by rememberSaveable{mutableStateOf(viewPrefs.getString("maximum:$folderKey","").orEmpty())}
            val metadataFilter=NexusFolderMetadataFilter(filterName,filterMinimum.toLongOrNull(),filterMaximum.toLongOrNull())
            val viewFilter=org.json.JSONArray(listOf(filterName,filterMinimum,filterMaximum)).toString()
            var filterDialog by remember{mutableStateOf(false)}
            var viewOrder by rememberSaveable{mutableStateOf(viewPrefs.getString("order:$folderKey","Folder order")
                ?.takeIf{it in NexusFolderViewPolicy.orders}?:"Folder order")}
            LaunchedEffect(viewOrder,viewFilter){
                viewPrefs.edit().putString("order:$folderKey",viewOrder).putString("name:$folderKey",filterName)
                    .putString("minimum:$folderKey",filterMinimum).putString("maximum:$folderKey",filterMaximum).apply()
            }
            if(filterDialog)NexusFolderMetadataFilterDialog(metadataFilter,{filterDialog=false}){value->
                filterName=value.name;filterMinimum=value.minimum?.toString().orEmpty();filterMaximum=value.maximum?.toString().orEmpty()
            }
            var viewMenu by remember{mutableStateOf(false)}
            val selectionState=rememberFolderSelection(org.json.JSONArray(listOf("device",folderKey,query,viewFilter)).toString())
            var selected by selectionState
            var gallerySelection by rememberSaveable{mutableStateOf<String?>(null)}
            var selectionQuery by rememberSaveable{mutableStateOf(query)}
            var selectionFilter by rememberSaveable{mutableStateOf(viewFilter)}
            LaunchedEffect(query,viewFilter){
                if(selectionQuery!=query||selectionFilter!=viewFilter){
                    selectionQuery=query;selectionFilter=viewFilter;selected=emptyList();gallerySelection=null
                }
            }
            BackHandler(enabled=selected.isNotEmpty()){selected=emptyList()}
            var last by remember(treeText,id){mutableIntStateOf(-1)}
            LaunchedEffect(treeText,id,refresh,offset){
                if(!next)return@LaunchedEffect
                busy=true
                try{
                    val requestedOffset=offset
                    val page=runInterruptible(Dispatchers.IO){children(activity.applicationContext,tree,id,requestedOffset)}
                    NexusFolderViewPolicy.requireDisjoint(rows.map{it.id},page.rows.map{it.id})
                    val combined=rows+page.rows
                    if(page.more&&page.rows.isEmpty())
                        throw java.io.IOException("Folder page did not advance; retry the folder")
                    next=page.more
                    rows=combined;loadedOffset=requestedOffset;problem=""
                }catch(e:CancellationException){throw e}
                catch(e:Exception){problem=e.message?:"Could not read folder";next=false}
                finally{busy=false}
            }
            // Physical folders retain all actual children; a text query only narrows the view.
            val orderReady=!next&&problem.isBlank()
            val physicalPath=remember(names){names.joinToString("/",prefix="/")}
            val observed=remember(rows,physicalPath){
                val files=rows.filterNot{it.folder}.map{physicalPath+"/"+it.name to it.resolved}
                NexusFolderPolicy.physicalLayout(physicalPath,files,rows.size-files.size)
            }
            var adopted by rememberSaveable{mutableStateOf<NexusFolderPolicy.PhysicalLayout?>(null)}
            val automatic=NexusFolderPolicy.stableLayout(adopted,observed,rows.any{!it.folder})
            SideEffect{if(rows.any{!it.folder})adopted=automatic}
            var listOnly by rememberSaveable{mutableStateOf(viewPrefs.getBoolean("list:$folderKey",false))}
            val layout=if(listOnly)NexusFolderPolicy.PhysicalLayout.COMPACT else automatic
            val shown=remember(rows,query,metadataFilter,viewOrder,orderReady){
                val filtered=rows.filter{row->
                    (query.isBlank()||row.name.contains(query.trim(),ignoreCase=true))&&
                        metadataFilter.accepts(row.name,row.size,row.folder)
                }
                NexusFolderViewPolicy.ordered(filtered,viewOrder,orderReady,{it.name},{it.modified},{it.size},{it.uri.toString()},{it.folder})
            }
            val anchorContext=org.json.JSONArray(listOf(query,viewOrder,viewFilter,layout.name)).toString()
            LaunchedEffect(last,shown.size,busy,next,viewOrder,offset,loadedOffset){
                if(!busy&&next&&rows.isNotEmpty()&&(viewOrder!="Folder order"||shown.isEmpty()||last>=shown.lastIndex-3))requestPage()
            }
            fun version(row:DeviceChild)=row.version
            val loadedVersions=remember(rows){NexusFolderSelectionPolicy.index(emptyList(),rows,::version)}
            val selectionLookup=remember(selected){selected.toHashSet()}
            LaunchedEffect(loadedVersions,busy,next,problem,selectionState.restoring){
                selected=NexusFolderSelectionPolicy.retain(selected,loadedVersions.keys,!busy&&!next&&problem.isBlank())
            }
            fun toggle(row:DeviceChild){requestChrome();val k=version(row);selected=if(k in selected)selected-k else selected+k}

            gallerySelection?.let{chosen->
                val source=remember(shown){shown.filter{it.imageKey!=null}.associateBy{requireNotNull(it.imageKey)}}
                val images=remember(source){
                    source.map{(key,row)->NexusGalleryItem(key,row.uri,row.resolved,row.name,row.version,
                        NexusObservedDeviceImage(row.size,row.modified))}
                }
                NexusGalleryDialog(images,chosen,next,busy||next&&loadedOffset!=offset,problem.isNotBlank(),
                    onMore={requestPage()},onRetry={refresh++},onClose={gallerySelection=null},
                    pageProgress=loadedOffset,preview={item->source[item.key]?.let{devicePreview(it).image}})
            }
            val openingScope=rememberCoroutineScope()
            var opening by remember{mutableStateOf(false)}
            fun open(row:DeviceChild,position:Long=-1L){
                if(selected.isNotEmpty()){toggle(row);return}
                if(row.folder){
                    if(row.id in history){problem="This folder links to an earlier parent";return}
                    if(searchVisible||query.isNotBlank())onClearQuery()
                    history=history+row.id;names=names+row.name
                    return
                }
                row.imageKey?.let{gallerySelection=it;return}
                val kind=row.resolved.substringBefore('/')
                if(kind!="video"&&kind!="audio"){onOpen(row.uri,row.resolved,row.name,-1);return}
                if(opening)return
                opening=true
                openingScope.launch{
                    try{
                        val queue=runInterruptible(Dispatchers.IO){
                            check(NexusDeviceOrganization.hasRead(activity,tree))
                            val entries=shown.filter{!it.folder&&it.resolved.substringBefore('/')==kind}
                            val index=entries.indexOfFirst{it.version==row.version}
                            check(index>=0)
                            entries.map{it.playback()} to index
                        }
                        NexusFileOpen.openPlaybackQueue(activity,queue.first,queue.second,position)
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){problem="The selected media is no longer accessible. Refresh this folder."}
                    finally{opening=false}
                }
            }
            if(busy||opening)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            if(problem.isNotBlank())Row(verticalAlignment=Alignment.CenterVertically){
                Text(problem,Modifier.weight(1f).padding(10.dp),fontSize=12.sp)
                TextButton(onClick={refresh++}){Text("Retry")}
            }
            if(viewOrder!="Folder order"&&!orderReady){
                Surface(Modifier.fillMaxWidth().padding(horizontal=8.dp),
                    shape=RoundedCornerShape(12.dp),color=NexusVisual.panel){
                    Row(Modifier.padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically){
                        Text(if(problem.isBlank())"Ordering folder · ${rows.size} entries read" else "Sort pending: folder read incomplete",
                            Modifier.weight(1f),fontSize=12.sp,color=NexusVisual.text)
                        TextButton(onClick={viewOrder="Folder order"}){Text("Cancel sort")}
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()){
            key(treeText,id){
            val complete=!busy&&!next&&problem.isBlank()
            val canPage=next&&!busy&&rows.isNotEmpty()
            val footer:@Composable ()->Unit={
                if(shown.isEmpty()&&complete)Text("No matching files",color=NexusVisual.muted,modifier=Modifier.padding(12.dp))
                if(canPage)TextButton(onClick={requestPage()},modifier=Modifier.fillMaxWidth()){Text("More files")}
            }
            when{
                layout==NexusFolderPolicy.PhysicalLayout.VIDEOS->{
                    NexusTwoColumnVideoGrid(shown,Modifier.fillMaxSize(),::version,
                        onVisible={last=it},footer=footer,autoplayEnabled=gallerySelection==null&&previewEnabled&&selected.isEmpty(),
                        anchorScope=anchorContext,entriesComplete=complete,restoreCanPage=canPage,onMissingAnchor={requestPage()}){row,active->
                        if(row.folder)DeviceTile(row,row.version in selectionLookup,
                            Modifier.fillMaxWidth().aspectRatio(16f/9f),{},{toggle(row)},{open(row)})
                        else{
                            val state=devicePreview(row)
                            val phase=NexusVideoHandoff.phase(state.image!=null,!state.loading,state.failed)
                            NexusVideoTile(row.name,state.image,row.version in selectionLookup,{open(row)},{toggle(row)},
                                row.uri,active,{position->open(row,position)},NexusPosterControls(phase,state.retry),
                                remember(row.uri,row.size,row.modified){NexusDevicePreviews.durationKey(row.uri,row.size,row.modified)})
                        }
                    }
                }
                layout==NexusFolderPolicy.PhysicalLayout.BOOKS&&shown.isNotEmpty()->{
                    NexusCoverDeck(shown,::version,{it.name},{it.folder},{it.version in selectionLookup},
                        {toggle(it)},{open(it)},next,busy,{requestPage()},anchorContext,complete){devicePreview(it)}
                }
                layout==NexusFolderPolicy.PhysicalLayout.COMPACT->{
                    val list=rememberLazyListState()
                    NexusRestoreListAnchor(list,shown.map(::version),anchorContext,complete,canPage){requestPage()}
                    LaunchedEffect(list){
                        snapshotFlow{list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}.collect{last=it}
                    }
                    LazyColumn(state=list,modifier=Modifier.fillMaxSize(),contentPadding=PaddingValues(vertical=4.dp)){
                        items(shown,key=::version){row->
                            NexusCompactFileRow(row.name,row.resolved,row.size,row.modified,row.folder,
                                audioKey=if(row.resolved.startsWith("audio/"))remember(row.version){
                                    NexusObservedAudio.device(row.uri,row.size,row.modified)
                                }else null,
                                selected=row.version in selectionLookup,onOpen={open(row)},onSelect={toggle(row)},
                                onDetails=if(row.folder)null else ({NexusFileDetails.show(activity,row.uri,row.resolved,row.name)}))
                        }
                        item{footer()}
                    }
                }
                else->NexusAdaptiveGallery(shown,columns,{columns=it},Modifier.fillMaxSize(),
                    keyOf=::version,
                    initialRatio={if(it.folder)1.3f else if(it.resolved.startsWith("video/"))16f/9f else if(it.resolved.startsWith("image/"))1f else 3.8f},
                    onVisible={last=it},contentPadding=PaddingValues(bottom=4.dp),
                    anchorScope=anchorContext,entriesComplete=complete,
                    restoreCanPage=canPage,onMissingAnchor={requestPage()},
                    animationCandidate={!it.folder&&NexusAnimatedTile.isGif(it.resolved,it.name)},
                    allowAnimation=gallerySelection==null&&selected.isEmpty(),footer=footer){row,cellSize,onRatio->
                        DeviceTile(row,row.version in selectionLookup,cellSize,onRatio,{toggle(row)},{open(row)})
                    }
            }
            }
            if(selected.isEmpty()&&chromeVisible)NexusFloatingPill(Modifier.align(Alignment.TopStart).padding(8.dp)){
                Box{
                    NexusFloatingAction("Filter","Folder filter and order"){viewMenu=true}
                    DropdownMenu(expanded=viewMenu,onDismissRequest={viewMenu=false}){
                        if(automatic!=NexusFolderPolicy.PhysicalLayout.COMPACT||listOnly)DropdownMenuItem(
                            text={Text(if(listOnly)"Use media layout" else "Use compact list")},onClick={
                                viewMenu=false;listOnly=!listOnly
                                viewPrefs.edit().putBoolean("list:$folderKey",listOnly).apply()
                            })
                        DropdownMenuItem(text={Text(if(metadataFilter.active)"Edit active filter" else "Filter folder")},
                            onClick={viewMenu=false;filterDialog=true})
                        if(metadataFilter.active)DropdownMenuItem(text={Text("Clear filter")},onClick={
                            viewMenu=false;filterName="";filterMinimum="";filterMaximum=""
                        })
                        HorizontalDivider()
                        Text("Sort folder",Modifier.padding(horizontal=12.dp,vertical=6.dp),fontSize=11.sp,color=NexusVisual.muted)
                        NexusFolderViewPolicy.orders.forEach{order->
                            DropdownMenuItem(text={Text(order)},trailingIcon=if(order==viewOrder){{NexusActionMark("Review",NexusVisual.silver,18)}}else null,
                                onClick={viewOrder=order;viewMenu=false})
                        }
                    }
                }
            }

            if(selected.isNotEmpty()&&chromeVisible)NexusFloatingPill(
                Modifier.align(Alignment.TopStart).padding(start=8.dp,top=8.dp,end=64.dp)){
                Row(Modifier.horizontalScroll(rememberScrollState())){
                    NexusFloatingAction("Close","Clear selection"){selected=emptyList()}
                    NexusFloatingAction("Review",selected.size.toString()+" selected; select all loaded items"){selected=shown.map(::version)}
                    val chosen=remember(loadedVersions,selected){selected.mapNotNull{loadedVersions[it]}}
                    Text(if(chosen.size==selected.size)"${selected.size} selected" else "${chosen.size} of ${selected.size} loaded",
                        color=NexusVisual.text,fontSize=12.sp)
                    if(chosen.size!=selected.size&&next&&!busy)TextButton(onClick={requestPage()}){Text("Load more")}
                    if(chosen.size==selected.size&&NexusDeviceOrganization.hasRead(activity,tree))
                        NexusFloatingAction("Folder","Organize selected originals"){
                            NexusDeviceOrganizationActions.show(activity,tree,id,chosen.map{
                                NexusDeviceOrganization.Pick(it.id,it.name,it.mime,it.size,it.modified)
                            }){selected=emptyList();refresh++}
                        }
                    val item=if(selected.size==1)chosen.singleOrNull() else null
                    if(item!=null&&!item.folder)NexusFloatingAction("More","File actions"){
                        NexusFileDetails.show(activity,item.uri,item.mime,item.name)
                    }
                }
            }
            DevicePath()

            }
            }
        }
    }
    if(atRoots)DevicePath()
    }
}

private val localPreviewSlots=Dispatchers.IO.limitedParallelism(2)

@Composable
private fun devicePreview(row:DeviceChild):HomePreview{
    val context=LocalContext.current.applicationContext
    val restored=NexusPreviewRestoration.version(row.uri)
    return homePreview("device:"+row.version+":restore:"+restored,null){publish,_->
        val image=runInterruptible(localPreviewSlots){
            val source=if(row.folder){
                // Read at most the first direct page, only for a visible
                // folder under the existing grant. Never walk descendants.
                val tree=DocumentsContract.buildTreeDocumentUri(checkNotNull(row.uri.authority),
                    DocumentsContract.getTreeDocumentId(row.uri))
                check(NexusDeviceOrganization.hasRead(context,tree))
                children(context,tree,row.id,0).rows.firstOrNull{
                    !it.folder&&NexusDevicePreviews.kind(it.name,it.resolved)!=null
                }
            }else row
            source?.let{NexusDevicePreviews.load(context,it.uri,it.name,it.resolved,it.size,it.modified,false)}
        }
        image?.let(publish)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeviceTile(row:DeviceChild,selected:Boolean,cellSize:Modifier,onRatio:(Float)->Unit,onLong:()->Unit,onOpen:()->Unit){
    val animate=LocalNexusAnimatedTile.current&&!row.folder&&NexusAnimatedTile.isGif(row.resolved,row.name)
    val canPreview=row.folder||NexusDevicePreviews.kind(row.name,row.resolved)!=null
    val state=if(!animate&&canPreview)devicePreview(row)else null
    val preview=state?.image
    if(!row.folder&&preview!=null)SideEffect{onRatio(preview.width.toFloat()/preview.height.coerceAtLeast(1))}
    Box(cellSize.background(NexusVisual.imageBackdrop)
        .combinedClickable(onClick=onOpen,onLongClick=onLong),contentAlignment=Alignment.Center){
        if(animate)NexusAnimatedTile.Render(row.uri,row.name,Modifier.fillMaxSize(),onRatio,
            NexusObservedDeviceImage(row.size,row.modified))
        else if(preview!=null)Image(preview.asImageBitmap(),row.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
        else if(!row.folder&&state!=null&&!selected)NexusPreviewRecovery(row.name,state)
        else if(!row.folder)Column(Modifier.padding(6.dp),horizontalAlignment=Alignment.CenterHorizontally){
            Text(row.name,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
        if(row.folder){
            Row(Modifier.fillMaxWidth().align(if(preview==null)Alignment.Center else Alignment.BottomCenter)
                .background(NexusVisual.canvas.copy(alpha=.88f)).padding(horizontal=7.dp,vertical=6.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                NexusMediaGlyph("folder",NexusVisual.silver,Modifier.size(20.dp))
                Text(row.name,Modifier.weight(1f),fontSize=12.sp,color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
            }
            if(state?.loading==true)LinearProgressIndicator(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp))
        }
        if(selected)Surface(Modifier.align(Alignment.TopEnd).padding(5.dp),
            color=NexusVisual.raisedPanel,shape=RoundedCornerShape(12.dp)){
            Text("✓",Modifier.padding(horizontal=7.dp,vertical=2.dp),color=NexusVisual.silver)
        }
    }
}
