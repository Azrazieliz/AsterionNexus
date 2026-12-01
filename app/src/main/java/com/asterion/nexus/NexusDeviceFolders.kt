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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.foundation.lazy.staggeredgrid.items as deviceItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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

/** Actual authorized device folders, not another import or content registry.
 * Existing indexed/pinned originals remain accessible at the root. */
private data class DeviceChild(val id:String,val name:String,val mime:String,val size:Long,val modified:Long,val uri:Uri){
    val folder get()=mime==DocumentsContract.Document.MIME_TYPE_DIR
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
            return DevicePage(emptyList(),false)
        val index=fields.map{c.getColumnIndex(it)}
        check(index[0]>=0&&index[1]>=0&&index[2]>=0){"Folder metadata unavailable"}
        while(c.moveToNext()){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Folder browsing paused")
            if(rows.size==pageSize){more=true;break}
            val childId=c.getString(index[0])?:continue
            val name=c.getString(index[1])?:"File"
            val mime=c.getString(index[2])?:"application/octet-stream"
            val size=if(index[3]<0||c.isNull(index[3]))-1L else c.getLong(index[3])
            val modified=if(index[4]<0||c.isNull(index[4]))0L else c.getLong(index[4])
            rows.add(DeviceChild(childId,name,mime,size,modified,
                DocumentsContract.buildDocumentUriUsingTree(tree,childId)))
        }
    }
    return DevicePage(rows,more)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NexusDeviceFolders(
    category:String,query:String,modifier:Modifier=Modifier,
    onOpen:(Uri,String,String,Int)->Unit,
    indexedContent:@Composable ()->Unit
){
    val activity=LocalContext.current as Activity
    val registry=remember(activity){NexusSourceRegistry(activity)}
    var roots by remember{mutableStateOf(registry.roots().filter{it.authority!=FgTeraboxDocumentsProvider.AUTHORITY})}
    var treeText by rememberSaveable{mutableStateOf("")}
    var history by rememberSaveable{mutableStateOf(emptyList<String>())}
    var names by rememberSaveable{mutableStateOf(emptyList<String>())}
    var error by remember{mutableStateOf("")}
    var refresh by remember{mutableIntStateOf(0)}
    var menu by remember{mutableStateOf(false)}
    val tree=roots.firstOrNull{it.toString()==treeText}
    fun rootName(uri:Uri)=runCatching{DocumentsContract.getTreeDocumentId(uri).substringAfterLast('/').substringAfterLast(':')}
        .getOrNull()?.ifBlank{"Device folder"}?:"Device folder"
    fun select(uri:Uri){
        treeText=uri.toString()
        history=listOf(DocumentsContract.getTreeDocumentId(uri))
        names=listOf(rootName(uri))
        error=""
    }
    fun up(){
        if(history.size>1){history=history.dropLast(1);names=names.dropLast(1)}
        else{treeText="";history=emptyList();names=emptyList()}
        error=""
    }
    BackHandler(enabled=tree!=null&&history.isNotEmpty()){up()}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
        if(uri!=null){
            runCatching{
                require(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY){"Use Library's TeraBox account selector"}
                activity.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                registry.add(uri)
                roots=registry.roots().filter{it.authority!=FgTeraboxDocumentsProvider.AUTHORITY}
                select(uri)
            }.onFailure{error=it.message?:"Folder access unavailable"}
        }
    }
    Column(modifier.fillMaxSize()){
        if(tree==null||history.isEmpty()){
            Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=3.dp),
                verticalAlignment=Alignment.CenterVertically){
                Text("Device folders",modifier=Modifier.weight(1f),style=MaterialTheme.typography.labelLarge)
                TextButton(onClick={picker.launch(null)}){Text("Connect folder")}
            }
            if(roots.isNotEmpty())LazyRow(contentPadding=PaddingValues(horizontal=10.dp,vertical=4.dp),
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
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=2.dp),
                verticalAlignment=Alignment.CenterVertically){
                IconButton(onClick={up()}){NexusActionMark("Back",NexusVisual.silver,20,"Parent folder")}
                Text(names.joinToString(" / "),modifier=Modifier.weight(1f),fontSize=13.sp,
                    maxLines=1,overflow=TextOverflow.Ellipsis)
                Box{
                    IconButton(onClick={menu=true}){NexusActionMark("More",NexusVisual.silver,20,"Folder options")}
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                        DropdownMenuItem(text={Text("Refresh folder")},onClick={menu=false;refresh++})
                        DropdownMenuItem(text={Text("Connect another folder")},onClick={menu=false;picker.launch(null)})
                        DropdownMenuItem(text={Text("Disconnect folder")},onClick={
                            menu=false
                            registry.remove(tree);roots=registry.roots().filter{it.authority!=FgTeraboxDocumentsProvider.AUTHORITY}
                            treeText="";history=emptyList();names=emptyList()
                        })
                    }
                }
            }
            val id=history.last()
            var rows by remember(treeText,id,refresh){mutableStateOf<List<DeviceChild>>(emptyList())}
            var offset by remember(treeText,id,refresh){mutableIntStateOf(0)}
            var next by remember(treeText,id,refresh){mutableStateOf(true)}
            var busy by remember(treeText,id,refresh){mutableStateOf(false)}
            var problem by remember(treeText,id,refresh){mutableStateOf("")}
            var columns by rememberSaveable{mutableIntStateOf(3)}
            var selected by rememberSaveable(treeText,id){mutableStateOf(emptyList<String>())}
            val grid=key(treeText,id){rememberLazyStaggeredGridState()}
            LaunchedEffect(treeText,id,refresh,offset){
                if(!next)return@LaunchedEffect
                busy=true
                try{
                    val page=runInterruptible(Dispatchers.IO){children(activity.applicationContext,tree,id,offset)}
                    val combined=(rows+page.rows).distinctBy{it.id}
                    next=page.more&&combined.size>rows.size
                    rows=combined;problem=""
                }catch(e:CancellationException){throw e}
                catch(e:Exception){problem=e.message?:"Could not read folder";next=false}
                finally{busy=false}
            }
            val shown=rows.filter{it.folder||NexusFolderPolicy.visible(category,it.name,it.mime,false)}
                .filter{query.isBlank()||it.name.contains(query.trim(),ignoreCase=true)}
            val last by remember{derivedStateOf{grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}}
            LaunchedEffect(last,shown.size,busy,next){
                if(!busy&&next&&rows.isNotEmpty()&&(shown.isEmpty()||last>=shown.lastIndex-3))offset+=96
            }
            fun toggle(row:DeviceChild){selected=if(row.id in selected)selected-row.id else selected+row.id}
            if(selected.isNotEmpty())Row(Modifier.fillMaxWidth().padding(horizontal=10.dp),
                verticalAlignment=Alignment.CenterVertically){
                Text("${selected.size} selected",Modifier.weight(1f),fontSize=13.sp)
                val item=shown.singleOrNull{selected.size==1&&it.id==selected.first()}
                if(item!=null&&!item.folder)TextButton(onClick={
                    NexusFileDetails.show(activity,item.uri,item.mime,item.name)
                }){Text("Actions")}
                TextButton(onClick={selected=emptyList()}){Text("Clear")}
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            if(problem.isNotBlank())Row(verticalAlignment=Alignment.CenterVertically){
                Text(problem,Modifier.weight(1f).padding(10.dp),fontSize=12.sp)
                TextButton(onClick={refresh++}){Text("Retry")}
            }
            LazyVerticalStaggeredGrid(state=grid,columns=StaggeredGridCells.Fixed(columns),
                modifier=Modifier.weight(1f).fillMaxWidth().pointerInput(Unit){
                    awaitEachGesture{
                        var zoom=1f
                        do{
                            val event=awaitPointerEvent()
                            if(event.changes.count{it.pressed}>=2){
                                zoom*=event.calculateZoom()
                                if(zoom>=1.24f||zoom<=.81f){
                                    columns=(columns+if(zoom>=1.24f)-1 else 1).coerceIn(2,5);zoom=1f
                                }
                                event.changes.forEach{it.consume()}
                            }
                        }while(event.changes.any{it.pressed})
                    }
                },horizontalArrangement=Arrangement.spacedBy(2.dp),verticalItemSpacing=2.dp){
                deviceItems(shown,key={it.id}){row->
                    DeviceTile(row,row.id in selected,onLong={if(!row.folder)toggle(row)},onOpen={
                        if(row.folder){selected=emptyList();history=history+row.id;names=names+row.name}
                        else if(selected.isNotEmpty())toggle(row)
                        else onOpen(row.uri,row.mime,row.name,-1)
                    })
                }
                if(shown.isEmpty()&&!busy&&!next&&problem.isBlank())item(span=StaggeredGridItemSpan.FullLine){
                    Box(Modifier.fillMaxWidth().padding(32.dp),contentAlignment=Alignment.Center){
                        Text("No matching files",color=NexusVisual.muted)
                    }
                }
                if(next&&!busy)item(span=StaggeredGridItemSpan.FullLine){
                    TextButton(onClick={offset+=96},modifier=Modifier.fillMaxWidth()){Text("More files")}
                }
            }
        }
    }
}

private val localPreviewSlots=Dispatchers.IO.limitedParallelism(2)
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeviceTile(row:DeviceChild,selected:Boolean,onLong:()->Unit,onOpen:()->Unit){
    val context=LocalContext.current
    val preview by produceState<Bitmap?>(null,row.uri,row.modified,row.size){
        if(!row.folder)value=withContext(localPreviewSlots){
            runCatching{
                context.contentResolver.loadThumbnail(row.uri,Size(512,640),null)
            }.getOrNull()?:if(row.mime.contains("epub")||row.mime.contains("comic")||row.mime.contains("pdf")){
                runCatching{ReaderCovers.open(context,row.uri,row.name,row.size,row.modified).use{BitmapFactory.decodeStream(it)}}.getOrNull()
            }else null
        }
    }
    val ratio=preview?.let{it.width.toFloat()/it.height.coerceAtLeast(1)}?.coerceIn(.35f,3.8f)
        ?:if(row.folder)1.3f else if(row.mime.startsWith("video/"))16f/9f else .85f
    Box(Modifier.fillMaxWidth().aspectRatio(ratio).background(NexusVisual.imageBackdrop)
        .combinedClickable(onClick=onOpen,onLongClick=onLong),contentAlignment=Alignment.Center){
        if(preview!=null)Image(preview!!.asImageBitmap(),row.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
        else Column(Modifier.padding(9.dp),horizontalAlignment=Alignment.CenterHorizontally){
            if(row.folder)NexusActionMark("Folder",NexusVisual.muted,24)
            else Text(row.name.substringAfterLast('.',"File").uppercase(),color=NexusVisual.muted,fontSize=11.sp)
            Text(row.name,fontSize=12.sp,maxLines=3,overflow=TextOverflow.Ellipsis)
        }
        if(selected)Surface(Modifier.align(Alignment.TopEnd).padding(5.dp),
            color=NexusVisual.raisedPanel,shape=RoundedCornerShape(12.dp)){
            Text("✓",Modifier.padding(horizontal=7.dp,vertical=2.dp),color=NexusVisual.silver)
        }
    }
}
