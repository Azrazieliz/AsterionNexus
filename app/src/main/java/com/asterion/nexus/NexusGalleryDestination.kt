package com.asterion.nexus

import android.app.Activity
import android.graphics.Bitmap
import android.view.ViewGroup
import androidx.activity.ComponentDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.azrael.pixivdumpsync.NduSettings
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** A real account-scoped picker, not an alternative catalogue. Browsing
 * does not authorize an operation; existing exact receipts still own writes. */
internal fun showNexusGalleryDestination(
    a:Activity,scope:String,mode:String,chosen:(String,String,Long)->Unit
){
    val dialog=ComponentDialog(a)
    dialog.setOwnerActivity(a)
    dialog.setContentView(ComposeView(a).apply{
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        setContent{
            NexusSkin{
                val client=remember(scope){FgTeraboxClient.forScope(a.applicationContext,scope)}
                var path by remember{mutableStateOf(listOf("/" to 0L))}
                val current=path.last()
                val saved=rememberSaveableStateHolder()
                fun back(){
                    if(path.size>1)path=path.dropLast(1)else dialog.dismiss()
                }
                BackHandler(onBack={back()})
                Column(Modifier.fillMaxSize().background(NexusVisual.canvas).safeDrawingPadding()){
                    Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
                        NexusFloatingAction("Back","Back to preceding destination",::back)
                        Text(if(current.first=="/") "TeraBox" else current.first.substringAfterLast('/'),
                            Modifier.weight(1f),fontSize=18.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=NexusVisual.text)
                        NexusFloatingAction("Close","Cancel destination"){dialog.dismiss()}
                    }
                    saved.SaveableStateProvider(current.first){
                        key(current.first,current.second){
                            val listing=rememberLazyListState()
                            var rows by remember{mutableStateOf(emptyList<Pair<String,Long>>())}
                            var page by remember{mutableIntStateOf(1)}
                            var busy by remember{mutableStateOf(true)}
                            var retry by remember{mutableIntStateOf(0)}
                            var failed by remember{mutableStateOf(false)}
                            var available by remember{mutableStateOf(false)}
                            var full by remember{mutableStateOf(true)}
                            LaunchedEffect(page,retry){
                                busy=true;failed=false
                                try{
                                    val next=runInterruptible(Dispatchers.IO){
                                        val account=NduSettings.uploadAccounts(a).single{it.browserScope==scope}
                                        client.requireScope(scope)
                                        check(NduSettings.stillAuthorized(a,account))
                                        check(client.directoryIdentity(scope,current.first)==current.second)
                                        val response=client.refreshDirectoryPage(current.first,page)
                                        client.requireScope(scope)
                                        check(client.directoryIdentity(scope,current.first)==current.second)
                                        check(NduSettings.stillAuthorized(a,account))
                                        NexusCloudPickerPage.read(current.first,response,FgTeraboxClient.pageSize())
                                    }
                                    // Repeated pages are a provider error, not
                                    // an invitation to loop without progress.
                                    val merged=rows+next.folders
                                    check(merged.map{it.first}.distinct().size==merged.size&&merged.map{it.second}.distinct().size==merged.size){"Directory changed"}
                                    rows=merged;full=next.full;available=true
                                }catch(cancelled:CancellationException){throw cancelled}
                                catch(_:Exception){failed=true;available=false}
                                finally{busy=false}
                            }
                            // The last visible row triggers another page; a folder-free
                            // provider page also advances automatically. No More button.
                            val nearEnd by remember{derivedStateOf{
                                rows.isEmpty()||(listing.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:0)>=rows.size-4
                            }}
                            LaunchedEffect(nearEnd,busy,failed,full,page){
                                if(nearEnd&&!busy&&!failed&&full&&page<Int.MAX_VALUE)page++
                            }
                            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()){
                                val band=(maxHeight/6).coerceAtLeast(64.dp)
                                LazyColumn(state=listing,modifier=Modifier.fillMaxSize()){
                                    items(rows,key={it.second}){folder->
                                        NexusDestinationBand(scope,folder.first,band){path=path+folder}
                                    }
                                    if(busy||failed||(!full&&rows.isEmpty())){
                                        item{
                                            Box(Modifier.fillMaxWidth().heightIn(min=56.dp).clickable(enabled=failed){retry++},
                                                contentAlignment=Alignment.Center){
                                                Text(if(failed)"Could not check this folder · Retry" else if(busy)"Opening folders…" else "Empty folder",
                                                    color=NexusVisual.muted,fontSize=14.sp)
                                            }
                                        }
                                    }
                                }
                            }
                            Row(Modifier.fillMaxWidth().padding(horizontal=20.dp),
                                verticalAlignment=Alignment.CenterVertically){
                                Text(current.first,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis,
                                    fontSize=13.sp,color=NexusVisual.muted)
                                Box(Modifier.heightIn(min=52.dp).clickable(enabled=available){
                                    // No action unless the existing scope and exact
                                    // current directory identity were verified.
                                    dialog.dismiss();chosen(scope,current.first,current.second)
                                }.padding(horizontal=10.dp),contentAlignment=Alignment.Center){
                                    Text("$mode here",color=if(available)NexusVisual.accent else NexusVisual.muted,fontSize=15.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    })
    dialog.show()
    dialog.window?.apply{
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
    }
}
@Composable
private fun NexusDestinationBand(scope:String,path:String,height:androidx.compose.ui.unit.Dp,open:()->Unit){
    val context=androidx.compose.ui.platform.LocalContext.current.applicationContext
    val pixels by produceState<Bitmap?>(null,scope,path){
        // Destination selection can remain open while the independent
        // preview worker finishes a previously unprepared directory. Keep
        // the watcher installed before the first local lookup so no ready
        // transition can be lost between the scan and waiting for changes.
        NexusPreviewPreparation.watch(scope,path.trimEnd('/')+"/").use{watch->
            while(value==null){
                val observed=watch.version()
                value=try{runInterruptible(Dispatchers.IO){
                    var after=""
                    while(true){
                        val paths=NexusPreviewPreparation.bannerReadyPaths(context,scope,path,after,64)
                        if(paths.isEmpty())return@runInterruptible null
                        for(row in FgTeraboxSearchIndex.cachedPreparedFolderBanners(context,scope,path,paths)){
                            val uri=FgTeraboxDocumentsProvider.uriForAccountVersion(scope,row.path,row.size,row.objectId,row.modified,row.checksum)
                            val bitmap=NexusMediaPreviews.cachedCloudDisk(context,uri,NexusMediaPreviews.bookCover(row.path),
                                row.size,row.modified,row.objectId,queueMissing=false)
                            if(bitmap!=null)return@runInterruptible bitmap
                        }
                        after=paths.last()
                    }
                    @Suppress("UNREACHABLE_CODE")
                    null
                }}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
                if(value==null)watch.awaitChange(observed)
            }
        }
    }
    Box(Modifier.fillMaxWidth().height(height).background(NexusVisual.canvas).clickable(onClick=open)){
        pixels?.let{Image(it.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)}
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent,Color(0xB30E1013)))))
        Text(path.substringAfterLast('/'),Modifier.align(Alignment.BottomStart).padding(horizontal=18.dp,vertical=13.dp),
            color=NexusVisual.text,fontSize=17.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
    }
}
