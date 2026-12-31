package com.asterion.nexus

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
internal data class DeviceChild(val id:String,val name:String,val mime:String,val size:Long,val modified:Long,val uri:Uri,
                                private val observedImageKey:String?=null,private val observedVersion:String?=null){
    val folder get()=mime==DocumentsContract.Document.MIME_TYPE_DIR
    val resolved=if(folder)mime else NexusFileOpen.resolveMime(mime,name)
    val version=observedVersion?:NexusDeviceChoice.key(uri.toString(),name,mime,size,modified)
    // A path-only or weak listing cannot reselect changed bytes after reload.
    // It may still be viewed for the lifetime of this one observation.
    val imageKey=if(folder||!resolved.startsWith("image/"))null
        else observedImageKey?:if(size<=0L||modified<=0L)"display:"+java.util.UUID.randomUUID()
        else galleryWitness(version)
    fun playback():NexusFileOpen.PlaybackItem{
        val revision=NexusDeviceRevision.Observation(size,modified).revision(uri)
        return NexusFileOpen.PlaybackItem(uri,resolved,name,revision?.identity()?:uri.toString())
    }
}
internal data class DevicePage(val rows:List<DeviceChild>,val more:Boolean)
private data class DeviceActionIssue(val message:String,val action:String="",val next:(()->Unit)?=null)
private enum class DeviceSelectionRead{ADD_LOADED,DETAILS,ORGANIZE,ASSEMBLE}

internal fun devicePageSize(tree:Uri)=if(tree.authority==FgTeraboxDocumentsProvider.AUTHORITY)
    NexusDevicePaging.CLOUD_PAGE else NexusDeviceSpan.PAGE

/** Some SAF providers apply LIMIT but neither offset nor EXTRA_HONORED_ARGS.
 * A later page needs a known cursor origin; don't apply a second offset to an
 * ambiguous cursor. The Nexus TeraBox provider has a different page contract. */
private fun deviceCursor(provider:ContentResolver,child:Uri,fields:Array<String>,offset:Int,pageSize:Int,
                         cloud:Boolean,signal:CancellationSignal?):Pair<android.database.Cursor,Boolean>{
    val args=Bundle().apply{
        if(cloud){
            putInt(FgTeraboxDocumentsProvider.PAGE_OFFSET,offset)
            putInt(FgTeraboxDocumentsProvider.PAGE_LIMIT,pageSize)
        }else{
            putInt(ContentResolver.QUERY_ARG_OFFSET,offset)
            putInt(ContentResolver.QUERY_ARG_LIMIT,pageSize+1)
        }
    }
    fun unrestricted()=checkNotNull(provider.query(child,fields,null,null,null,signal)){"Folder provider did not respond"}
    for(attempt in 0..5){
        signal?.throwIfCanceled()
        val cursor=try{provider.query(child,fields,args,signal)}
            catch(e:UnsupportedOperationException){if(cloud)throw e else return unrestricted() to false}
            catch(e:IllegalArgumentException){if(cloud)throw e else return unrestricted() to false}
            ?:error("Folder provider did not respond")
        var accepted=false
        try{
            val extras=cursor.extras
            check(extras.getString(DocumentsContract.EXTRA_ERROR).isNullOrBlank()){"Folder provider reported an error"}
            val loading=extras.getBoolean(DocumentsContract.EXTRA_LOADING,false)
            if(cloud){
                val ready=NexusDevicePaging.ready(offset,extras.getInt("asterion.page.number",-1),
                    extras.getInt("asterion.page.size",-1),extras.getBoolean("asterion.page.ready",false),loading)
                if(ready){accepted=true;return cursor to true}
            }else if(!loading){
                val honoured=extras.getStringArray(ContentResolver.EXTRA_HONORED_ARGS).orEmpty()
                if(offset==0||ContentResolver.QUERY_ARG_OFFSET in honoured){
                    accepted=true;return cursor to true
                }
                break
            }
        }finally{if(!accepted)cursor.close()}
        if(attempt==5)throw java.io.IOException("Folder listing is still being prepared. Retry this page.")
        // Never hold a cursor while waiting. The caller supplies its signal
        // and a worker thread; at most 2.5 seconds of cancellation-aware waits.
        repeat(5){
            signal?.throwIfCanceled()
            Thread.sleep(100L)
        }
    }
    signal?.throwIfCanceled()
    return unrestricted() to false
}

internal fun deviceChildren(context:Context,tree:Uri,id:String,offset:Int,signal:CancellationSignal?=null):DevicePage{
    val provider=context.contentResolver
    val child=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id)
    val fields=arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED)
    val pageSize=devicePageSize(tree)
    val cloud=tree.authority==FgTeraboxDocumentsProvider.AUTHORITY
    require(offset>=0&&(!cloud||offset%pageSize==0))
    val rows=ArrayList<DeviceChild>(pageSize)
    val ids=HashSet<String>()
    var more=false
    val (cursor,positioned)=deviceCursor(provider,child,fields,offset,pageSize,cloud,signal)
    cursor.use{c->
        // Some SAF providers ignore paging arguments. Advance their cursor
        // locally rather than returning the first page repeatedly.
        if(offset>0&&!positioned&&!c.moveToPosition(offset-1))
            throw java.io.IOException("Folder changed during paging; refresh the folder")
        val index=fields.map{c.getColumnIndex(it)}
        check(index[0]>=0&&index[1]>=0&&index[2]>=0){"Folder metadata unavailable"}
        while(c.moveToNext()){
            signal?.throwIfCanceled()
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Folder browsing paused")
            if(rows.size==pageSize){check(!cloud){"Invalid cloud folder page size"};more=true;break}
            val childId=c.getString(index[0])
            check(!childId.isNullOrBlank()&&childId!=id&&ids.add(childId)){"Folder contains an invalid document identity"}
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
        if(total>=0)check(offset.toLong()+rows.size<=total){"Folder changed during paging; refresh the folder"}
        if(total>=0&&offset.toLong()+rows.size<total){
            check(rows.size==pageSize){"Folder provider returned a short page; refresh the folder"}
            more=true
        }
        // A full TeraBox page can be followed by a ready empty page. Unlike
        // SAF lookahead this provider cannot attest exhaustion one row ahead.
        if(cloud)more=rows.size==pageSize
        else if(offset>0)check(rows.isNotEmpty()){"Folder changed during paging; refresh the folder"}
    }
    return DevicePage(rows,more)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NexusDeviceFolders(
    category:String,query:String,modifier:Modifier=Modifier,
    onOpen:(Uri,String,String,Int)->Unit,
    handoff:NexusHomeHandoff,
    searchVisible:Boolean,onClearQuery:()->Unit,previewEnabled:Boolean=false,
    requestedFolder:List<String> = emptyList(),
    onFolderRequestConsumed:()->Unit={},
    indexedContent:@Composable (connect:()->Unit,rootStrip:@Composable ()->Unit)->Unit
){
    val activity=LocalContext.current as Activity
    val registry=remember(activity){NexusSourceRegistry(activity)}
    val viewPrefs=remember(activity){activity.getSharedPreferences("nexus_device_folder_views",Context.MODE_PRIVATE)}
    var grants by remember{mutableStateOf<Map<Uri,String>>(emptyMap())}
    var writable by remember{mutableStateOf<Set<Uri>>(emptySet())}
    val roots=remember(grants){grants.keys.toList()}
    val rootLabels=remember(roots){roots.associateWith{NexusDeviceRootLabel.of(it)}}
    var loadingRoots by remember{mutableStateOf(true)}
    var rootsUnavailable by remember{mutableStateOf(false)}
    var readRoots by remember{mutableIntStateOf(0)}
    fun reload(){
        loadingRoots=true
        readRoots++
    }
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle,registry){
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME)reload()
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    // Permission inspection may persist observed revocations. Do not run
    // binder calls, preference commits or provider queries from composition.
    LaunchedEffect(registry,readRoots){
        try{
            val access=runInterruptible(Dispatchers.IO){
                val connected=registry.connections().filterKeys{uri->
                    uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY&&DocumentsContract.isTreeUri(uri)&&
                        runCatching{DocumentsContract.getTreeDocumentId(uri).isNotBlank()}.getOrDefault(false)
                }
                val writes=activity.contentResolver.persistedUriPermissions.filter{
                    it.uri in connected&&it.isReadPermission&&it.isWritePermission
                }.map{it.uri}.toSet()
                runCatching{NexusDevicePreviewPreparation.configure(activity.applicationContext)}
                connected to writes
            }
            grants=access.first;writable=access.second;rootsUnavailable=false
        }catch(e:CancellationException){throw e}
        catch(_:Exception){grants=emptyMap();writable=emptySet();rootsUnavailable=true}
        loadingRoots=false
    }
    // Providers often use the entire path as each ID. Deep navigation
    // must not send a quadratic-size path through Android saved state.
    val devicePath=rememberFolderSelection("device-browser-trail:1",
        "The previous device folder could not be restored. Choose it again.")
    var pathRecord by devicePath
    val trail=remember(pathRecord){NexusDeviceTrail.read(pathRecord)}
    val treeText=trail?.tree.orEmpty()
    val history=trail?.ids.orEmpty()
    val names=trail?.names.orEmpty()
    var menu by remember{mutableStateOf(false)}
    fun showPath(value:NexusDeviceTrail?){handoff.cancel();menu=false;pathRecord=value?.record().orEmpty()}
    var error by remember{mutableStateOf("")}
    var refresh by remember{mutableIntStateOf(0)}
    val folderStates=rememberSaveableStateHolder()
    var savedFolders by rememberSaveable{mutableStateOf(arrayListOf<String>())}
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
    val tree=roots.firstOrNull{it.toString()==treeText&&!loadingRoots&&grants[it]==trail?.connection}
    fun rootName(uri:Uri)=runCatching{DocumentsContract.getTreeDocumentId(uri).substringAfterLast('/').substringAfterLast(':')}
        .getOrNull()?.ifBlank{"Device folder"}?:"Device folder"
    fun select(uri:Uri,epoch:String?=grants[uri]){
        if(epoch==null){error="This connection changed. Reopen the device folder.";reload();return}
        val id=runCatching{DocumentsContract.getTreeDocumentId(uri)}.getOrNull()
        if(id.isNullOrBlank()){error="The selected provider did not return a valid folder.";return}
        if(searchVisible||query.isNotBlank())onClearQuery()
        showPath(NexusDeviceTrail(uri.toString(),epoch,listOf(id),listOf(rootName(uri))))
        error=""
    }
    // Home's direct shortcut should not strand the owner inside an old
    // subfolder. Keep each folder's own selection and scroll state intact.
    val openingRoot=requestedFolder==NexusDeviceTrail.rootRequest
    LaunchedEffect(openingRoot,devicePath.restoring){
        if(openingRoot&&!devicePath.restoring){
            showPath(null);error="";observationMessage=""
            onFolderRequestConsumed()
        }
    }
    val jump=remember(requestedFolder){CancellationSignal()}
    fun cancelJump(){jump.cancel();onFolderRequestConsumed()}
    DisposableEffect(jump,lifecycle){
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(!openingRoot&&requestedFolder.isNotEmpty()&&event==androidx.lifecycle.Lifecycle.Event.ON_PAUSE)cancelJump()
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer);jump.cancel()}
    }
    LaunchedEffect(requestedFolder,devicePath.restoring){
        if(openingRoot||requestedFolder.isEmpty()||devicePath.restoring)return@LaunchedEffect
        try{
            val chain=runInterruptible(Dispatchers.IO){
                // A pre-epoch jump, or one whose permission was replaced,
                // cannot inherit access from a newer grant on the same URI.
                val link=checkNotNull(NexusDeviceFolderLink.read(requestedFolder))
                val (root,connection)=NexusDeviceFolderLink.resolve(registry.connections(),link.grant)
                val target=link.id
                val base=DocumentsContract.getTreeDocumentId(root)
                val document=DocumentsContract.buildDocumentUriUsingTree(root,target)
                fun name(id:String)=NexusDeviceFolderLink.display(activity,root,id,jump)
                check(link.matches(target,name(target)))
                jump.throwIfCanceled()
                val path=runCatching{DocumentsContract.findDocumentPath(activity.contentResolver,document)?.path}.getOrNull()
                jump.throwIfCanceled()
                // If the provider cannot disclose ancestry, retain a direct
                // jump from the granted root, not a fabricated path of names.
                val ids=path?.dropWhile{it!=base}?.takeIf{it.firstOrNull()==base&&it.lastOrNull()==target}
                    ?:listOf(base,target).distinct()
                require(ids.all{it.isNotBlank()}&&ids.toSet().size==ids.size){"Folder path changed"}
                val labels=ids.map{if(it==base)rootName(root)else if(it==target)link.name else name(it)?:"Device folder"}
                check(link.matches(target,name(target)))
                require(registry.connections()[root]==connection){"Folder access changed"}
                NexusDeviceTrail(root.toString(),connection,ids,labels)
            }
            if(!jump.isCanceled){showPath(chain);error=""}
        }catch(e:CancellationException){throw e}
        catch(_:Exception){if(!jump.isCanceled){
            showPath(null)
            error="Folder or permission changed. Open the folder from its connected root."
        }}
        if(!jump.isCanceled)onFolderRequestConsumed()
    }
    fun up(){
        showPath(trail?.through(history.size-1))
        error=""
    }
    val openingFolder=!openingRoot&&requestedFolder.isNotEmpty()
    val back=NexusNavigationFrame.folderBack(searchVisible,query,treeText.isNotEmpty())
    BackHandler(enabled=openingFolder||back!=NexusNavigationFrame.FolderBack.DEFER){
        if(openingFolder)cancelJump()
        else if(back==NexusNavigationFrame.FolderBack.CLOSE_SEARCH)onClearQuery()
        else if(tree==null)showPath(null)else up()
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
        if(uri!=null)tasks.launch{
            try{
                require(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY){"Open TeraBox from Library"}
                require(DocumentsContract.isTreeUri(uri))
                val epoch=withContext(Dispatchers.IO){registry.connectReadOnly(uri)}
                select(uri,epoch)
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){error="Could not connect that device folder. Choose a readable folder in Android Files."}
            reload()
        }
    }
    fun connect(){
        try{picker.launch(null)}catch(_:Exception){error="Android’s folder picker is unavailable."}
    }
    var writeRequested by rememberSaveable{mutableStateOf("")}
    var writeEpoch by rememberSaveable{mutableStateOf("")}
    val writePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
        val expected=writeRequested
        val epoch=writeEpoch
        writeRequested="";writeEpoch=""
        if(uri!=null)tasks.launch{
            try{
                require(uri.toString()==expected&&uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY)
                val upgraded=withContext(Dispatchers.IO){registry.enableOrganization(uri,epoch)}
                NexusDeviceTrail.read(pathRecord)?.takeIf{it.tree==expected&&it.connection==epoch}
                    ?.let{showPath(it.copy(connection=upgraded))}
                refresh++
                error="";observationMessage="Organization enabled for this folder"
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){error="Choose the same connected folder and allow organization access."}
            reload()
        }
    }
    fun requestOrganizationAccess(root:Uri){
        val epoch=grants[root]?:return
        android.app.AlertDialog.Builder(activity).setTitle("Allow organization of this folder?")
            .setMessage(rootLabels.getValue(root).full+"\n\nSelect this connected root in Android Files. Organization applies to it and its subfolders, not just the current view. Copy, move and delete still require explicit actions. Granting access does not change any files.")
            .setNegativeButton("Cancel",null).setPositiveButton("Choose folder"){_,_->
                writeRequested=root.toString();writeEpoch=epoch
                try{writePicker.launch(root)}catch(_:Exception){
                    writeRequested="";writeEpoch="";error="Android’s folder picker is unavailable."
                }
            }.show()
    }
    val requestChrome=LocalNexusRequestChrome.current
    @Composable fun RowScope.DevicePath(){
        if(openingFolder||loadingRoots||devicePath.restoring)return
        Box(Modifier.weight(1f)){
                TextButton(onClick={menu=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),
                    contentPadding=PaddingValues(horizontal=4.dp,vertical=4.dp)){
                    Text(if(history.size==1&&tree!=null)rootLabels.getValue(tree).title else NexusDeviceRootLabel.literal(names.lastOrNull().orEmpty()),
                        Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
                    NexusActionMark("Chevron",NexusVisual.silver,18,"Device folders and actions")
                }
                NexusAnchoredMenu(expanded=menu,onDismissRequest={menu=false},title="Device folders and actions"){
                    DropdownMenuItem(text={Text("Connect folder")},onClick={menu=false;connect()})
                    if(tree!=null&&history.isNotEmpty()){
                        DropdownMenuItem(text={Text("Parent folder")},onClick={menu=false;up()})
                        DropdownMenuItem(text={Text("Refresh folder")},onClick={menu=false;refresh++})
                        if(tree !in writable)DropdownMenuItem(text={Text("Enable organization access")},onClick={
                            menu=false
                            requestOrganizationAccess(tree)
                        })
                        names.forEachIndexed{index,name->
                            DropdownMenuItem(text={Text(if(index==0)rootLabels.getValue(tree).full else NexusDeviceRootLabel.literal(name))},onClick={
                                menu=false;showPath(trail?.through(index+1))
                            })
                        }
                        DropdownMenuItem(text={Text("Disconnect folder")},onClick={
                            menu=false
                            val epoch=grants[tree].orEmpty()
                            android.app.AlertDialog.Builder(activity).setTitle("Disconnect this device folder?")
                                .setMessage(rootLabels.getValue(tree).full+"\n\nThis disconnects the entire connected folder and its subfolders from Nexus. No original files are deleted. You can reconnect it in Android Files.")
                                .setNegativeButton("Cancel",null).setPositiveButton("Disconnect"){_,_->
                                    tasks.launch{
                                        try{
                                            withContext(Dispatchers.IO){registry.disconnect(tree,epoch)}
                                            if(NexusDeviceTrail.read(pathRecord)?.let{it.tree==tree.toString()&&it.connection==epoch}==true)
                                                showPath(null)
                                            error="";observationMessage=""
                                        }catch(cancel:CancellationException){throw cancel}
                                        catch(_:Exception){error="The connection changed. Check the current folder before disconnecting."}
                                        reload()
                                    }
                                }.show()
                        })
                    }
                    roots.forEach{uri->DropdownMenuItem(text={Text(rootLabels.getValue(uri).full)},onClick={menu=false;select(uri)})}
                }
        }
    }
    previewTree?.let{chosen->NexusDevicePreviewDialog(chosen){previewTree=null}}
    Box(modifier.fillMaxSize()){
    Column(Modifier.fillMaxSize().safeDrawingPadding()){
        if(observationBusy)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        if(observationMessage.isNotBlank())Text(observationMessage,color=NexusVisual.muted,fontSize=12.sp,modifier=Modifier.padding(horizontal=10.dp,vertical=4.dp))
        if(error.isNotBlank())Text(error,color=NexusVisual.error,fontSize=12.sp,modifier=Modifier.padding(10.dp))
        if(rootsUnavailable&&!loadingRoots)TextButton(onClick=::reload){Text("Could not read connected folders · Retry")}
        if(openingFolder||openingRoot||loadingRoots||devicePath.restoring){
            LinearProgressIndicator(Modifier.fillMaxWidth())
            if(openingFolder)TextButton(onClick=::cancelJump){Text("Cancel opening folder")}
        }else if(tree==null&&treeText.isNotEmpty()){
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                Column(horizontalAlignment=Alignment.CenterHorizontally){
                    val replacement=roots.firstOrNull{it.toString()==treeText}
                    if(replacement!=null){
                        Text("This device folder has been reconnected",color=NexusVisual.muted)
                        TextButton(onClick={select(replacement)}){Text("Open the connected root")}
                    }else{
                        Text("This device folder is no longer connected",color=NexusVisual.muted)
                        TextButton(onClick=::connect){Text("Reconnect folder")}
                    }
                    TextButton(onClick={showPath(null);error=""}){Text("Return to device Library")}
                }
            }
        }else if(tree==null||history.isEmpty()){
            // Permission refresh temporarily removes this branch. Preserve
            // the gallery's private selection and scroll anchor across it.
            folderStates.SaveableStateProvider("device:registered"){
                val rootStrip:@Composable ()->Unit={
                    if(roots.isNotEmpty())LazyRow(contentPadding=PaddingValues(horizontal=10.dp,vertical=4.dp),
                        horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        items(roots,key={it.toString()}){uri->
                            val label=rootLabels.getValue(uri)
                            val access=if(uri in writable)"Organize" else "Browse"
                            Surface(shape=RoundedCornerShape(10.dp),color=NexusVisual.panel,
                                modifier=Modifier.widthIn(min=120.dp,max=225.dp).heightIn(min=48.dp)
                                    .semantics{contentDescription=label.full+" · "+access}
                                    .combinedClickable(onClick={select(uri)},onLongClick={select(uri);menu=error.isEmpty()})){
                                Row(Modifier.padding(horizontal=10.dp,vertical=5.dp),
                                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    NexusActionMark("Folder",NexusVisual.silver,20)
                                    Column(Modifier.weight(1f,fill=false)){
                                        Text(label.title,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                                        Text(label.detail,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=NexusVisual.muted)
                                        Text("$access · ${label.key}",fontSize=10.sp,color=NexusVisual.muted)
                                    }
                                }
                            }
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()){indexedContent(::connect,rootStrip)}
            }
        }else{
            val id=history.last()
            val folderKey=org.json.JSONArray(listOf(treeText,id)).toString()
            val folderStateKey=remember(folderKey,grants[tree]){
                NexusCorpusProtocol.digest(org.json.JSONArray(listOf(folderKey,grants[tree])).toString())
            }
            LaunchedEffect(folderStateKey){
                val retained=ArrayList(savedFolders.filterNot{it==folderStateKey}+folderStateKey)
                while(retained.size>6)folderStates.removeState(retained.removeAt(0))
                savedFolders=retained
            }
            // Keep the edit over configuration changes for this grant, but
            // don't put its open flag in the multi-folder cache.
            var filterDialog by key(folderStateKey){rememberSaveable{mutableStateOf(false)}}
            folderStates.SaveableStateProvider(folderStateKey){
            var columns by rememberSaveable{mutableIntStateOf(3)}
            var filterName by rememberSaveable{mutableStateOf(viewPrefs.getString("name:$folderKey","").orEmpty())}
            var filterMinimum by rememberSaveable{mutableStateOf(viewPrefs.getString("minimum:$folderKey","").orEmpty())}
            var filterMaximum by rememberSaveable{mutableStateOf(viewPrefs.getString("maximum:$folderKey","").orEmpty())}
            val metadataFilter=NexusFolderMetadataFilter(filterName,filterMinimum.toLongOrNull(),filterMaximum.toLongOrNull())
            val viewFilter=org.json.JSONArray(listOf(filterName,filterMinimum,filterMaximum)).toString()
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
            val selectionState=rememberFolderSelection(org.json.JSONArray(listOf("device",folderStateKey,query,viewFilter)).toString())
            var selected by selectionState
            var gallerySelection by rememberSaveable{mutableStateOf<String?>(null)}
            var selectionQuery by rememberSaveable{mutableStateOf(query)}
            var selectionFilter by rememberSaveable{mutableStateOf(viewFilter)}
            LaunchedEffect(query,viewFilter){
                if(selectionQuery!=query||selectionFilter!=viewFilter){
                    selectionQuery=query;selectionFilter=viewFilter;selected=emptyList();gallerySelection=null
                }
            }
            // Select is also a visible single-tap entry. Before a first
            // choice, no default item is picked and no operation is possible.
            var picking by rememberSaveable(folderStateKey,query,viewFilter){mutableStateOf(false)}
            val selecting=picking||selectionState.active
            BackHandler(enabled=selecting){picking=false;selected=emptyList()}
            val physicalPath=remember(names){names.joinToString("/",prefix="/")}
            val folderGrant=grants.getValue(tree)
            val spool=remember(tree,id,refresh,folderStateKey){
                NexusDeviceFolderSpool(activity.applicationContext,tree,id,physicalPath,folderGrant)
            }
            fun pick(row:DeviceChild)=NexusDeviceOrganization.Pick(row.id,row.name,row.mime,row.size,row.modified)
            fun retained(row:DeviceChild)=NexusDeviceOrganization.RetainedDocument(tree,id,pick(row),folderGrant)
            fun details(row:DeviceChild){
                val expected=selected
                NexusFileDetails.showDevice(activity,row.uri,row.resolved,row.name,retained(row),refresh={refresh++}){
                    if(selected==expected)selected=emptyList()
                }
            }
            DisposableEffect(spool){onDispose{spool.retire()}}
            val spec=NexusDeviceFolderSpool.View(query,metadataFilter,viewOrder)
            var window by remember(spool,spec){mutableStateOf<NexusDeviceFolderSpool.Window?>(null)}
            var requested by rememberSaveable(query,viewFilter,viewOrder){mutableIntStateOf(NexusDeviceSpan.PAGE)}
            var highWater by remember(spool,spec){mutableIntStateOf(0)}
            var busy by remember(spool,spec){mutableStateOf(true)}
            var problem by remember(spool,spec){mutableStateOf("")}
            var entriesRead by remember(spool,spec){mutableIntStateOf(0)}
            val shown=window?.rows.orEmpty()
            val span=window?.span
            val ready=span!=null&&!busy&&span.requested==requested&&problem.isBlank()
            val canPage=ready&&span?.hasMore==true
            val canReturn=ready&&span!=null&&span.before>0
            fun requestPage(){if(canPage&&span!=null&&span.requested==requested)requested=span.later}
            fun earlier(){if(canReturn&&span!=null&&span.requested==requested)requested=span.earlier}
            LaunchedEffect(spool,spec,requested){
                busy=true
                try{
                    val scoped=this
                    val page=spool.window(spec,requested){count->scoped.launch{entriesRead=count}}
                    window=page
                    highWater=maxOf(highWater,page.span.through)
                    entriesRead=page.seen
                    problem=""
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    if(e is SecurityException){window=null;gallerySelection=null}
                    problem=when(e){
                        is SecurityException->"Folder access changed. Reconnect the selected device folder."
                        is android.database.sqlite.SQLiteFullException->"Free some temporary storage and retry."
                        is java.io.IOException->e.message?:"Folder changed. Retry this view."
                        else->"This device folder could not be read. Reconnect it and retry."
                    }
                }finally{busy=false}
            }
            // Layout follows all observed physical files, not just a filtered slice.
            var adopted by rememberSaveable{mutableStateOf<NexusFolderPolicy.PhysicalLayout?>(null)}
            val automatic=NexusFolderPolicy.stableLayout(adopted,
                window?.layout?:NexusFolderPolicy.PhysicalLayout.MIXED,window?.hasFiles==true)
            SideEffect{if(window?.hasFiles==true)adopted=automatic}
            var listOnly by rememberSaveable{mutableStateOf(viewPrefs.getBoolean("list:$folderKey",false))}
            val layout=if(listOnly)NexusFolderPolicy.PhysicalLayout.COMPACT else automatic
            val anchorContext=org.json.JSONArray(listOf(query,viewOrder,viewFilter,layout.name)).toString()
            fun version(row:DeviceChild)=row.version
            val loadedVersions=remember(shown){NexusFolderSelectionPolicy.index(emptyList(),shown,::version)}
            val selectionLookup=remember(selected){selected.toHashSet()}
            // A failed open or action must not poison pagination or make
            // Retry refresh an unrelated folder read.
            var issue by remember(spool,spec,requested,selected){mutableStateOf<DeviceActionIssue?>(null)}
            fun recoverChoice(expected:List<String>,available:List<String>){
                if(expected==selected&&available.size<expected.size){
                    val missing=expected.size-available.size
                    issue=DeviceActionIssue("$missing of "+expected.size+" can no longer be matched exactly. Review the remaining selection.",
                        if(available.isEmpty())"Clear" else "Keep "+available.size){
                        if(selected==expected)selected=available
                    }
                }
            }
            LaunchedEffect(loadedVersions,ready,selectionState.restoring,selected){
                if(ready&&!selectionState.restoring&&span!=null&&span.before==0&&!span.hasMore)
                    recoverChoice(selected,NexusFolderSelectionPolicy.retain(selected,loadedVersions.keys,true))
            }
            fun toggle(row:DeviceChild){
                if(selectionState.restoring)return
                handoff.cancel()
                requestChrome()
                picking=false
                val k=version(row)
                selected=if(k in selected)selected-k else selected+k
            }
            gallerySelection?.let{chosen->
                DeviceGallery(spool,spec,chosen,::retained,{refresh++},{gallerySelection=null})
            }
            val openingScope=rememberCoroutineScope()
            val currentSpec by rememberUpdatedState(spec)
            val currentSpool by rememberUpdatedState(spool)
            var reading by remember(spool,spec,requested,selected){mutableStateOf<DeviceSelectionRead?>(null)}
            val opening=reading!=null
            var preparingQueue by remember(spool,spec){mutableStateOf<Any?>(null)}
            fun cancelPlaylist(){
                val ticket=preparingQueue?:return
                preparingQueue=null
                if(handoff.accepts(ticket))handoff.cancel()
            }
            // Cancel the selected action before changing the device folder.
            BackHandler(enabled=preparingQueue!=null,onBack=::cancelPlaylist)
            DisposableEffect(spool,spec){onDispose{handoff.cancel()}}
            fun stillHere()=currentSpec==spec&&currentSpool===spool&&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
            fun open(row:DeviceChild,position:Long=-1L){
                handoff.cancel()
                issue=null
                if(selectionState.restoring)return
                if(picking||selected.isNotEmpty()){toggle(row);return}
                if(row.folder){
                    if(row.id in history){issue=DeviceActionIssue("This folder links to an earlier parent.");return}
                    if(searchVisible||query.isNotBlank())onClearQuery()
                    showPath(trail?.child(row.id,row.name))
                    return
                }
                row.imageKey?.let{imageKey->
                    if(NexusCardMarker.possible(row.resolved,row.name)){
                        val ticket=handoff.begin()
                        fun current()=handoff.accepts(ticket)&&stillHere()&&!selectionState.active&&gallerySelection==null
                        NexusCardOpen.openIfCard(activity,row.uri,row.name,Runnable{if(current())gallerySelection=imageKey},::current)
                    }else gallerySelection=imageKey
                    return
                }
                val kind=row.resolved.substringBefore('/')
                if(kind!="video"&&kind!="audio"){onOpen(row.uri,row.resolved,row.name,-1);return}
                if(opening)return
                val extent=highWater
                handoff.prepare(openingScope){ticket->
                    preparingQueue=ticket
                    try{
                        val queue=spool.playback(spec,extent,row)
                        if(handoff.accepts(ticket)&&stillHere()&&selected.isEmpty()&&gallerySelection==null)
                            NexusFileOpen.openDeviceSnapshot(activity,queue.chosen,queue.token,position)
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){if(handoff.accepts(ticket)&&stillHere())
                        issue=DeviceActionIssue("The playback queue could not open. Check storage and folder access.","Retry"){
                            if(selected.isEmpty()&&stillHere())open(row,position)
                        }}
                    finally{if(preparingQueue===ticket)preparingQueue=null}
                }
            }
            fun addAllLoaded(){
                if(!opening&&highWater>0)reading=DeviceSelectionRead.ADD_LOADED
            }
            fun selectedAction(details:Boolean){
                if(!opening)reading=if(details)DeviceSelectionRead.DETAILS else DeviceSelectionRead.ORGANIZE
            }
            var episodes by remember(spool,spec,selected){mutableStateOf<List<DeviceChild>?>(null)}
            episodes?.let{chosen->
                NexusDeviceEpisodeDialog(activity,tree,folderGrant,physicalPath,chosen,
                    current={stillHere()&&episodes===chosen&&selected==chosen.map{it.version}},
                    close={episodes=null})
            }
            LaunchedEffect(spool,spec,selected,requested,reading){
                val action=reading?:return@LaunchedEffect
                val expected=selected
                issue=null
                try{
                    if(action==DeviceSelectionRead.ADD_LOADED){
                        val keys=spool.addLoaded(spec,highWater,expected)
                        if(stillHere()&&selected==expected)selected=keys
                    }else{
                        val result=spool.selected(spec,expected)
                        if(!stillHere()||selected!=expected)return@LaunchedEffect
                        val chosen=result.rows
                        if(result.missing!=0){
                            // A partial selection is never authorization for a
                            // smaller operation. Offer an explicit review step.
                            recoverChoice(expected,chosen.map{it.version})
                        }else if(action==DeviceSelectionRead.ASSEMBLE){
                            if(chosen.map{it.version}!=expected || !chosen.all(NexusDeviceEpisodes::eligible)){
                                issue=DeviceActionIssue("Choose at least two different videos with a known size and modification time.")
                            }else episodes=chosen
                        }else if(action==DeviceSelectionRead.DETAILS){
                            val item=chosen.single()
                            if(!item.folder)details(item)
                            else issue=DeviceActionIssue("Use Organize to manage a selected folder.","Organize"){
                                if(selected==expected)reading=DeviceSelectionRead.ORGANIZE
                            }
                        }else NexusDeviceOrganizationActions.show(activity,tree,id,chosen.map(::pick),
                            expectedEpoch=folderGrant,refresh={refresh++}){
                            if(selected==expected)selected=emptyList()
                        }
                    }
                }catch(cancelled:CancellationException){throw cancelled}
                catch(e:Exception){
                    if(stillHere()&&selected==expected){
                        issue=when{
                            e is SecurityException->DeviceActionIssue("Device access changed.","Check access"){reload()}
                            e is NexusDeviceFolderSpool.SelectionTooLarge->
                                DeviceActionIssue("This selection is too large to open at once. Choose fewer items or narrow the filter.")
                            else->DeviceActionIssue(if(action==DeviceSelectionRead.ADD_LOADED)
                                "Could not select the loaded files." else "This selection could not be opened.","Retry"){
                                    if(selected==expected)reading=action
                                }
                        }
                    }
                }finally{if(reading==action)reading=null}
            }
            if(busy||opening)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            if(opening)Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),
                verticalAlignment=Alignment.CenterVertically){
                Text("Checking selection…",Modifier.weight(1f),fontSize=12.sp,color=NexusVisual.muted)
                TextButton(onClick={reading=null}){Text("Cancel")}
            }
            issue?.let{failure->
                Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(failure.message,Modifier.weight(1f),fontSize=12.sp,color=NexusVisual.text)
                    failure.next?.let{retry->
                        TextButton(onClick={issue=null;retry()}){Text(failure.action)}
                    }
                    TextButton(onClick={issue=null}){Text("Dismiss")}
                }
            }
            if(preparingQueue!=null)Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),
                verticalAlignment=Alignment.CenterVertically){
                Text("Preparing playback queue…",Modifier.weight(1f),fontSize=12.sp,color=NexusVisual.muted)
                TextButton(onClick=::cancelPlaylist){Text("Cancel")}
            }
            if(problem.isNotBlank())Row(verticalAlignment=Alignment.CenterVertically){
                Text(problem,Modifier.weight(1f).padding(10.dp),fontSize=12.sp)
                TextButton(onClick={refresh++}){Text("Retry")}
            }
            if(spec.sorted&&window==null){
                Surface(Modifier.fillMaxWidth().padding(horizontal=8.dp),
                    shape=RoundedCornerShape(12.dp),color=NexusVisual.panel){
                    Row(Modifier.padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically){
                        Text(if(problem.isBlank())"Ordering folder · $entriesRead entries read" else "Sort pending: folder read incomplete",
                            Modifier.weight(1f),fontSize=12.sp,color=NexusVisual.text)
                        TextButton(onClick={viewOrder="Folder order"}){Text("Cancel sort")}
                    }
                }
            }
            if(selectionState.restoring){
                NexusSelectionBar(selectionState.menuKey,"Restoring selection…",
                    Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),null,emptyList()){
                    picking=false;selected=emptyList()
                }
            }else if(!selecting)Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),
                verticalAlignment=Alignment.CenterVertically){
                // Keep the folder controls in layout, never on top of the
                // first tile or its menu. They do not follow viewer timeout.
                NexusFloatingAction("Back","Parent folder"){
                    if(searchVisible||query.isNotBlank())onClearQuery()
                    up()
                }
                DevicePath()
                if(shown.isNotEmpty())TextButton(onClick={
                    handoff.cancel();requestChrome();menu=false;viewMenu=false;picking=true
                },modifier=Modifier.heightIn(min=48.dp)){Text("Select")}
                Box{
                    NexusFloatingAction("Filter","Folder filter and order"){viewMenu=true}
                    NexusAnchoredMenu(expanded=viewMenu,onDismissRequest={viewMenu=false},title="Folder filter and order"){
                        if(span!=null&&span.through>0)Text(
                            "${span.before+1}–${span.through} of ${span.matching}"+if(span.complete)"" else "+",
                            Modifier.padding(horizontal=12.dp,vertical=6.dp),fontSize=12.sp,color=NexusVisual.muted)
                        if(canReturn)DropdownMenuItem(text={Text("Earlier files")},onClick={viewMenu=false;earlier()})
                        if(automatic!=NexusFolderPolicy.PhysicalLayout.COMPACT||listOnly)DropdownMenuItem(
                            text={Text(if(listOnly)"Use media layout" else "Use compact list")},onClick={
                                viewMenu=false;listOnly=!listOnly
                                viewPrefs.edit().putBoolean("list:$folderKey",listOnly).apply()
                            })
                        DropdownMenuItem(text={Text(if(metadataFilter.active)"Edit active filter" else "Filter folder")},
                            onClick={viewMenu=false;handoff.cancel();filterDialog=true})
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
            }else if(picking){
                NexusSelectionBar(selectionState.menuKey,"Tap a file or folder",
                    Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),null,
                    options=if(shown.isEmpty())emptyList() else listOf(
                        NexusSelectionAction("Select all in view"){picking=false;selected=shown.map(::version).distinct()}
                    ),onClear={picking=false})
            }else{
                val visible=remember(loadedVersions,selectionLookup){loadedVersions.keys.count{it in selectionLookup}}
                val file=selected.size==1&&loadedVersions[selected.first()]?.folder!=true
                NexusSelectionBar(selectionState.menuKey,
                    if(visible==selected.size)"${selected.size} selected" else "${selected.size} selected · $visible in view",
                    Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),
                    primary=NexusSelectionAction("File actions",!opening){
                        selectedAction(false)
                    },options=buildList{
                        if(tree !in writable)add(NexusSelectionAction("Enable organization access",!opening){requestOrganizationAccess(tree)})
                        add(NexusSelectionAction("Select all in view",shown.isNotEmpty()&&!opening){
                            selected=(selected+shown.map(::version)).distinct()
                        })
                        if(highWater>shown.size)add(NexusSelectionAction("Select $highWater loaded",!opening){addAllLoaded()})
                        if(canReturn)add(NexusSelectionAction("Earlier files",!opening){earlier()})
                        if(canPage)add(NexusSelectionAction("More files",!opening){requestPage()})
                        if(problem.isNotBlank())add(NexusSelectionAction("Refresh folder",!opening){refresh++})
                    },onClear={reading=null;selected=emptyList()})
            }
            Box(Modifier.weight(1f).fillMaxWidth()){
            key(treeText,id){
            val complete=ready&&span?.hasMore==false
            val footer:@Composable ()->Unit={
                if(shown.isEmpty()&&complete)Text("No matching files",color=NexusVisual.muted,modifier=Modifier.padding(12.dp))
                if(canPage)TextButton(onClick={requestPage()},modifier=Modifier.fillMaxWidth()){Text("More files")}
            }
            when{
                layout==NexusFolderPolicy.PhysicalLayout.VIDEOS->{
                    NexusTwoColumnVideoGrid(shown,Modifier.fillMaxSize(),::version,
                        footer=footer,autoplayEnabled=gallerySelection==null&&previewEnabled&&!selecting,
                        anchorScope=anchorContext,entriesComplete=complete,restoreCanPage=canPage,onMissingAnchor={requestPage()},deviceEdges=if(ready)({first:Int,end:Int->
                            if(first<=3&&canReturn)earlier() else if(end>=shown.lastIndex-4)requestPage()
                        })else null){row,active->
                        if(row.folder)DeviceTile(row,row.version in selectionLookup,selecting,
                            Modifier.fillMaxWidth().aspectRatio(16f/9f),{},{toggle(row)},{open(row)})
                        else{
                            val state=devicePreview(row,gridPreviewEdge(activity,2))
                            val phase=NexusVideoHandoff.phase(state.image!=null,!state.loading,state.failed)
                            NexusVideoTile(row.name,state.image,row.version in selectionLookup,{open(row)},{toggle(row)},
                                row.uri,active,{position->open(row,position)},NexusPosterControls(phase,state.retry),
                                remember(row.uri,row.size,row.modified){NexusDevicePreviews.durationKey(row.uri,row.size,row.modified)})
                        }
                    }
                }
                layout==NexusFolderPolicy.PhysicalLayout.BOOKS&&shown.isNotEmpty()->{
                    NexusCoverDeck(shown,::version,{it.name},{it.folder},{it.version in selectionLookup},
                        {toggle(it)},{open(it)},canPage,busy,{requestPage()},anchorContext,complete,
                        firstOffset=span?.before?:0,onEarlier={earlier()}){devicePreview(it)}
                }
                layout==NexusFolderPolicy.PhysicalLayout.COMPACT->{
                    val list=rememberLazyListState()
                    val restoring=NexusRestoreListAnchor(list,shown.map(::version),anchorContext,complete,canPage){requestPage()}
                    LaunchedEffect(list,ready,span,restoring){
                        if(!ready||restoring)return@LaunchedEffect
                        snapshotFlow{
                            if(list.isScrollInProgress)null else list.layoutInfo.visibleItemsInfo
                                .filter{it.key==shown.getOrNull(it.index)?.version}
                                .takeIf{it.isNotEmpty()}?.let{it.first().index to it.last().index}
                        }.collect{edge->
                            if(edge!=null){
                                if(edge.first<=3&&canReturn)earlier()
                                else if(edge.second>=shown.lastIndex-4)requestPage()
                            }
                        }
                    }
                    LazyColumn(state=list,modifier=Modifier.fillMaxSize(),contentPadding=PaddingValues(vertical=4.dp)){
                        items(shown,key=::version){row->
                            NexusCompactFileRow(row.name,row.resolved,row.size,row.modified,row.folder,
                                png=if(!row.folder&&NexusCardMarker.possible(row.resolved,row.name))row.uri else null,
                                observed=NexusObservedDeviceImage(row.size,row.modified),
                                audioKey=if(row.resolved.startsWith("audio/"))remember(row.version){
                                    NexusObservedAudio.device(row.uri,row.size,row.modified)
                                }else null,
                                selected=row.version in selectionLookup,onOpen={open(row)},onSelect={toggle(row)},
                                onDetails=if(selecting||row.folder)null else ({details(row)}))
                        }
                        item{footer()}
                    }
                }
                else->NexusAdaptiveGallery(shown,columns,{columns=it},Modifier.fillMaxSize(),
                    keyOf=::version,
                    initialRatio={if(it.folder)1.3f else if(it.resolved.startsWith("video/"))16f/9f else if(it.resolved.startsWith("image/"))1f else 3.8f},
                    contentPadding=PaddingValues(bottom=4.dp),
                    anchorScope=anchorContext,entriesComplete=complete,
                    restoreCanPage=canPage,onMissingAnchor={requestPage()},deviceEdges=if(ready)({first:Int,end:Int->
                            if(first<=3&&canReturn)earlier() else if(end>=shown.lastIndex-4)requestPage()
                        })else null,
                    animationCandidate={!it.folder&&NexusAnimatedTile.isGif(it.resolved,it.name)},
                    allowAnimation=gallerySelection==null&&!selecting,footer=footer){row,cellSize,onRatio->
                        DeviceTile(row,row.version in selectionLookup,selecting,cellSize,onRatio,{toggle(row)},{open(row)})
                    }
            }
            }

            }
            }
        }
    }
    }
}

@Composable
private fun DeviceGallery(spool:NexusDeviceFolderSpool,spec:NexusDeviceFolderSpool.View,chosen:String,
                          retained:(DeviceChild)->NexusDeviceOrganization.RetainedDocument,
                          refresh:()->Unit,onClose:()->Unit){
    var current by rememberSaveable(chosen){mutableStateOf(chosen)}
    var result by remember(spool,spec,chosen){mutableStateOf<NexusDeviceFolderSpool.Images?>(null)}
    var failed by remember(spool,spec,chosen){mutableStateOf(false)}
    var loading by remember(spool,spec,chosen){mutableStateOf(true)}
    var retry by remember{mutableIntStateOf(0)}
    LaunchedEffect(spool,spec,chosen,current,retry){
        val page=result
        val index=page?.rows?.indexOfFirst{it.imageKey==current}?:-1
        val ahead=page!=null&&page.more&&index>=page.rows.lastIndex-3
        if(index>=0&&page!=null&&!failed&&!(index<4&&page.before>0)&&!ahead)return@LaunchedEffect
        loading=true
        try{
            if(ahead)spool.nextImages(spec,current)
            result=spool.images(spec,current)
            failed=false
        }catch(cancelled:CancellationException){throw cancelled}
        catch(e:Exception){if(e is SecurityException)result=null;failed=true}
        finally{loading=false}
    }
    val source=remember(result){result?.rows.orEmpty().associateBy{requireNotNull(it.imageKey)}}
    val refreshFolder by rememberUpdatedState(refresh)
    val images=remember(source,spool){
        source.map{(key,row)->NexusGalleryItem(key,row.uri,row.resolved,row.name,row.version,
            NexusObservedDeviceImage(row.size,row.modified),retained(row),{refreshFolder()})}
    }
    NexusGalleryDialog(images,chosen,result?.more?:true,loading,failed,
        onMore={if(!failed)retry++},onRetry={retry++},onClose=onClose,
        pageProgress=result?.before,indexOffset=result?.before?:0,onCurrent={current=it},
        preview={item->source[item.key]?.let{devicePreview(it).image}})
}

private val localPreviewSlots=Dispatchers.IO.limitedParallelism(2)

/** A directory is a physical directory, never a book source. Persist
 * the exact descendant selected as its representative so reopening does
 * not list the same folder and decode the same original again. */
private fun deviceFolderRepresentative(context:Context,folder:DeviceChild,rotate:Boolean=false):Bitmap?{
    val tree=DocumentsContract.buildTreeDocumentUri(checkNotNull(folder.uri.authority),
        DocumentsContract.getTreeDocumentId(folder.uri))
    check(NexusDeviceOrganization.hasRead(context,tree))
    val prefs=context.getSharedPreferences("nexus_device_folder_banners_v1",Context.MODE_PRIVATE)
    val key=NexusCorpusProtocol.digest(folder.uri.toString())
    val week=System.currentTimeMillis()/604800000L
    val previous=runCatching{org.json.JSONObject(prefs.getString(key,null).orEmpty())}.getOrNull()
    val retained=previous?.takeIf{it.optString("folder")==folder.version}?.let{record->
        runCatching{
            val uri=Uri.parse(record.getString("uri"))
            if(uri.authority!=tree.authority||DocumentsContract.getTreeDocumentId(uri)!=DocumentsContract.getTreeDocumentId(tree))return@runCatching null
            val observed=NexusDeviceRevision.Observation(record.getLong("size"),record.getLong("modified")).revision(uri)
                ?:return@runCatching null
            // A previous exact file revision may have changed without a
            // reliable directory clock. Recheck just this selected file,
            // not the folder's entire inventory.
            if(NexusDeviceRevision.read(context,uri)!=observed)return@runCatching null
            NexusDevicePreviews.cached(context,uri,record.getString("name"),record.getString("mime"),
                observed.size(),observed.modified())
        }.getOrNull()
    }
    if(retained!=null&&(!rotate||previous?.optLong("week",-1L)==week))return retained
    // Walk only authorized child listings, with cycle rejection and
    // cancellable pages. A prepared real descendant is preferred; if its
    // preview is new, only one selected local original is decoded.
    data class Pending(val id:String,val offset:Int)
    val pending=java.util.ArrayDeque<Pending>()
    val visited=hashSetOf(folder.id)
    pending.add(Pending(folder.id,0))
    val preferred=previous?.optString("uri").orEmpty()
    var fallback:DeviceChild?=null
    while(pending.isNotEmpty()){
        if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Folder representative paused")
        check(NexusDeviceOrganization.hasRead(context,tree))
        val next=pending.removeFirst()
        val page=deviceChildren(context,tree,next.id,next.offset)
        for(item in page.rows){
            if(item.folder){
                if(visited.add(item.id))pending.addLast(Pending(item.id,0))
                continue
            }
            if(NexusDevicePreviews.kind(item.name,item.resolved)==null||item.uri.toString()==preferred&&retained!=null)continue
            val pixels=try{NexusDevicePreviews.cached(context,item.uri,item.name,item.resolved,item.size,item.modified)}
                catch(interrupted:java.io.InterruptedIOException){throw interrupted}catch(_:Exception){null}
            if(pixels!=null){
                prefs.edit().putString(key,org.json.JSONObject().put("folder",folder.version).put("week",week)
                    .put("uri",item.uri.toString()).put("name",item.name).put("mime",item.resolved)
                    .put("size",item.size).put("modified",item.modified).toString()).apply()
                return pixels
            }
            if(fallback==null)fallback=item
        }
        // First actual candidate is enough to prepare one real representative
        // locally; don't open every unknown original to choose a banner.
        if(fallback!=null&&retained==null)break
        if(page.more)pending.addFirst(Pending(next.id,Math.addExact(next.offset,devicePageSize(tree))))
        // Keep the existing cover during rotation. A queued subtree will be
        // covered by automatic full-library preparation independently.
        if(retained!=null&&fallback!=null)break
    }
    val chosen=fallback?:run{
        if(retained!=null&&previous!=null)prefs.edit().putString(key,previous.put("week",week).toString()).apply()
        return retained
    }
    val image=NexusDevicePreviews.load(context,chosen.uri,chosen.name,chosen.resolved,chosen.size,chosen.modified,false)
        ?:return retained
    if(chosen.size>0&&chosen.modified>0)prefs.edit().putString(key,org.json.JSONObject()
        .put("folder",folder.version).put("week",week).put("uri",chosen.uri.toString())
        .put("name",chosen.name).put("mime",chosen.resolved).put("size",chosen.size).put("modified",chosen.modified).toString()).apply()
    return image
}

@Composable
private fun devicePreview(row:DeviceChild,targetEdge:Int=0):HomePreview{
    val context=LocalContext.current.applicationContext
    val restored=NexusPreviewRestoration.version(row.uri)
    val warm=remember(row.version,restored,targetEdge){
        if(row.folder)null else runCatching{NexusDevicePreviews.cached(context,row.uri,row.name,row.resolved,row.size,row.modified,memoryOnly=true,targetEdge=targetEdge)}.getOrNull()
    }
    return homePreview("device:"+row.version+":restore:"+restored+":"+targetEdge,warm){publish,_->
        if(warm==null){
            val image=runInterruptible(localPreviewSlots){
                if(row.folder)deviceFolderRepresentative(context,row)
                else NexusDevicePreviews.cached(context,row.uri,row.name,row.resolved,row.size,row.modified,targetEdge=targetEdge)
                    ?:NexusDevicePreviews.load(context,row.uri,row.name,row.resolved,row.size,row.modified,false)
            }
            image?.let(publish)
            if(row.folder&&image!=null){
                // The old exact cover is already on screen before the
                // weekly alternate is prepared. A failed rotation retains it.
                val week=System.currentTimeMillis()/604800000L
                val prefs=context.getSharedPreferences("nexus_device_folder_banners_v1",Context.MODE_PRIVATE)
                val old=runCatching{org.json.JSONObject(prefs.getString(NexusCorpusProtocol.digest(row.uri.toString()),null).orEmpty())}.getOrNull()
                if(old?.optLong("week",-1L)!=week){
                    val replacement=runInterruptible(localPreviewSlots){deviceFolderRepresentative(context,row,rotate=true)}
                    replacement?.let(publish)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeviceTile(row:DeviceChild,selected:Boolean,selecting:Boolean,cellSize:Modifier,onRatio:(Float)->Unit,onLong:()->Unit,onOpen:()->Unit){
    val animate=LocalNexusAnimatedTile.current&&!row.folder&&NexusAnimatedTile.isGif(row.resolved,row.name)
    val canPreview=row.folder||NexusDevicePreviews.kind(row.name,row.resolved)!=null
    val state=if(!animate&&canPreview)devicePreview(row,if(row.folder)0 else gridPreviewEdge(LocalContext.current,3))else null
    val preview=state?.image
    if(!row.folder&&preview!=null)SideEffect{onRatio(preview.width.toFloat()/preview.height.coerceAtLeast(1))}
    Box(cellSize.background(NexusVisual.imageBackdrop)
        .combinedClickable(onClick=onOpen,onLongClick=onLong,
            onClickLabel=if(selecting){if(selected)"Deselect" else "Select"}else "Open",
            onLongClickLabel=if(selected)"Deselect" else "Select"),contentAlignment=Alignment.Center){
        if(animate)NexusAnimatedTile.Render(row.uri,row.name,Modifier.fillMaxSize(),onRatio,
            NexusObservedDeviceImage(row.size,row.modified))
        else if(preview!=null)Image(preview.asImageBitmap(),row.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
        else if(!row.folder&&state!=null&&!selecting)NexusPreviewRecovery(row.name,state)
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
        if(!row.folder&&!selected&&NexusCardMarker.possible(row.resolved,row.name))
            NexusCardMarker.badge(row.uri,Modifier.align(Alignment.BottomStart).padding(4.dp),NexusObservedDeviceImage(row.size,row.modified))
        if(selected)Surface(Modifier.align(Alignment.TopEnd).padding(5.dp),
            color=NexusVisual.raisedPanel,shape=RoundedCornerShape(12.dp)){
            Text("✓",Modifier.padding(horizontal=7.dp,vertical=2.dp),color=NexusVisual.silver)
        }
    }
}
