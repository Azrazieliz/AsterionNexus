package com.azrael.galleryflow

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.asterion.nexus.*
import com.azrael.pixivdumpsync.NocturneDesign
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** GalleryFlow keeps receipt ownership. Reuse the same aspect-aware, pinchable
 * rows, preview admission, GIF turn and immersive original viewer as Library. */
class GalleryDetailActivity : ComponentActivity() {
    companion object {
        const val EXTRA_GALLERY_ID = "gallery_id"
        const val EXTRA_SOURCE = "gallery_source"
        const val EXTRA_TITLE = "gallery_title"
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id=intent.getStringExtra(EXTRA_GALLERY_ID).orEmpty()
        val source=runCatching{SourceId.fromWire(intent.getStringExtra(EXTRA_SOURCE).orEmpty())}.getOrNull()
        if(source==null||id.isBlank()){finish();return}
        val title=intent.getStringExtra(EXTRA_TITLE)?.takeIf{it.isNotBlank()}?:"Gallery"
        WindowCompat.setDecorFitsSystemWindows(window,false)
        setContent { NexusSkin { Archive(source,id,title) } }
    }

    @Composable private fun Archive(source:SourceId,id:String,title:String) {
        val scope=remember(source,id){GalleryArchive.key(source,id,"","","")}
        var refresh by remember{mutableIntStateOf(0)}
        val records=remember(refresh){mutableStateListOf<NexusGalleryItem>()}
        val receipts=remember(refresh){hashMapOf<String,GalleryArchive.Saved>()}
        val images=records.toList()
        var after by remember(refresh){mutableStateOf<GalleryArchive.After?>(null)}
        var unreadable by remember(refresh){mutableIntStateOf(0)}
        var busy by remember(refresh){mutableStateOf(true)}
        var next by remember(refresh){mutableStateOf(true)}
        var error by remember(refresh){mutableStateOf(false)}
        var request by remember(refresh){mutableIntStateOf(0)}
        var last by remember(refresh){mutableIntStateOf(-1)}
        var selected by rememberSaveable(scope){mutableStateOf<String?>(null)}
        var detail by rememberSaveable(scope){mutableStateOf<String?>(null)}
        var summary by rememberSaveable(scope){mutableStateOf(false)}
        var changed by remember{mutableStateOf(false)}
        var showPictures by rememberSaveable(scope){mutableStateOf(NocturneDesign.showPreviews(this))}
        var density by rememberSaveable(scope){mutableIntStateOf(if(NocturneDesign.largeCovers(this))2 else 3)}
        fun more(retry:Boolean=false){
            if(!busy&&next&&(!error||retry)){busy=true;request++}
        }
        LaunchedEffect(scope,refresh,request){
            try{
                val page=runInterruptible(Dispatchers.IO){GalleryArchive.page(applicationContext,source,id,after)}
                records.addAll(page.rows.mapNotNull{row->
                    if(receipts.putIfAbsent(row.key,row)==null)row.image() else null
                })
                unreadable+=page.unavailable
                after=page.next;next=page.next!=null
                error=false
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){error=true}
            finally{busy=false}
        }
        val opened=selected
        val inspected=detail
        val missing=(opened!=null&&images.none{it.key==opened})||(inspected!=null&&images.none{it.key==inspected})
        LaunchedEffect(last,images.size,next,busy,error,missing){
            if(!busy&&!error){
                if(next&&(missing||last>=images.size-8))more()
                if(!next&&missing){selected=null;detail=null;changed=true;summary=true}
            }
        }
        val count=if(next)"${images.size} loaded" else "${images.size} saved image"+if(images.size==1)"" else "s"
        val footer:@Composable ()->Unit={
            Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=12.dp)){
                Text(title,style=MaterialTheme.typography.titleMedium,modifier=Modifier.semantics{heading()})
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical=10.dp))
                if(error){
                    Text("Could not read this part of the gallery. Earlier images are still available.",color=NexusVisual.error)
                    TextButton(onClick={more(true)}){Text("Retry page")}
                }else if(!busy&&next)TextButton(onClick={more()}){Text("Load more · $count")}
                else if(!busy&&images.isEmpty()&&unreadable==0)
                    Text("No images saved yet. Return to the source to sync or backfill.",color=NexusVisual.muted)
                else Text(count,color=NexusVisual.muted)
                if(unreadable>0)Text("$unreadable saved locations unavailable",color=NexusVisual.muted)
                TextButton(onClick={summary=true}){Text(if(source==SourceId.COSPLAYTELE)"Gallery options and saved videos" else "Gallery options")}
            }
        }
        Box(Modifier.fillMaxSize().semantics {
            customActions=listOf(CustomAccessibilityAction("Gallery options"){summary=true;true})
        }){
            val bars=WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical).asPaddingValues()
            val viewport=Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            if(showPictures){
                NexusAdaptiveGallery(images,density,{density=it},viewport,
                    keyOf={it.key},anchorScope=scope,contentPadding=bars,onVisible={last=it},
                    entriesComplete=!busy&&!next&&!error,restoreCanPage=!busy&&next&&!error,
                    onMissingAnchor={more()},footer=footer,animationCandidate={
                        receipts[it.key]?.localChooser==true&&NexusAnimatedTile.isGif(it.mime,it.title)
                    },
                    allowAnimation=selected==null&&detail==null&&!summary){image,size,ratio->
                    Preview(image,receipts.getValue(image.key),size,ratio,{selected=image.key},{detail=image.key})
                }
            }else LazyColumn(viewport,contentPadding=bars){
                items(images.size,key={images[it].key}){i->
                    val image=images[i]
                    LaunchedEffect(image.key){last=i}
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        TextButton(modifier=Modifier.weight(1f),onClick={selected=image.key}){
                            Text(image.title,Modifier.fillMaxWidth(),maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                        NexusFloatingAction("More","Options for "+image.title){detail=image.key}
                    }
                }
                item{footer()}
            }
            // No app header or bottom bar. The same actions remain available in the footer.
            var introductory by remember{mutableStateOf(true)}
            LaunchedEffect(Unit){kotlinx.coroutines.delay(4000);introductory=false}
            if(images.isNotEmpty()&&(introductory||error))NexusFloatingPill(
                Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp)){
                NexusFloatingAction("More","Gallery options"){summary=true}
            }
        }
        if(summary){
            val videos=if(source==SourceId.COSPLAYTELE)rememberSavedVideos(source,id) else null
            AlertDialog(onDismissRequest={summary=false},title={Text(title,maxLines=2,overflow=TextOverflow.Ellipsis)},
                text={
                    LazyColumn {
                        item{
                            if(changed)Text("Saved image changed or unavailable. No substitute was opened.",color=NexusVisual.error)
                            Text(count)
                            TextButton(onClick={showPictures=!showPictures;summary=false}){
                                Text(if(showPictures)"Show filenames" else "Show image previews")
                            }
                            TextButton(onClick={refresh++;changed=false;summary=false}){Text("Refresh saved images")}
                        }
                        if(videos!=null){
                            item{
                                HorizontalDivider()
                                Text("Saved videos · "+videos.rows.size+(if(videos.more)"+" else ""),
                                    style=MaterialTheme.typography.titleSmall)
                            }
                            items(videos.rows,key={it.key}){entry->
                                Column(Modifier.fillMaxWidth()){
                                    Row(verticalAlignment=Alignment.CenterVertically){
                                        TextButton(modifier=Modifier.weight(1f),onClick={openSaved(entry,"video/*")}){
                                            Text(entry.title,maxLines=2,overflow=TextOverflow.Ellipsis)
                                        }
                                        if(entry.localChooser)TextButton(onClick={openSaved(entry,"video/*",true)}){Text("Open with…")}
                                        else if(!entry.observed.openable)TextButton(onClick={openSaved(entry,"video/*")}){Text("Check access")}
                                    }
                                    if(!entry.observed.openable)Text(entry.observed.detail,style=MaterialTheme.typography.bodySmall)
                                }
                            }
                            if(videos.loading)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
                            else if(videos.failed)item{
                                Text("Some saved videos could not be checked.",color=NexusVisual.error)
                                TextButton(onClick=videos.retry){Text("Retry videos")}
                            }
                            if(!videos.loading&&videos.more)item{TextButton(onClick=videos.load){Text("More saved videos")}}
                        }
                    }
                },confirmButton={TextButton(onClick={summary=false}){Text("Done")}},
                dismissButton={TextButton(onClick={finish()}){Text("Back to source")}})
        }
        if(inspected!=null)images.firstOrNull{it.key==inspected}?.let { item ->
            val record=receipts.getValue(item.key)
            AlertDialog(onDismissRequest={detail=null},title={Text(item.title,maxLines=3,overflow=TextOverflow.Ellipsis)},
                text={Text(record.observed.detail)},
                confirmButton={TextButton(onClick={detail=null;selected=item.key}){
                    Text(if(record.observed.openable)"View original" else "Check access")
                }},
                dismissButton={
                    if(record.localChooser)TextButton(onClick={detail=null;openSaved(record,item.mime,true)}){Text("Open with…")}
                    else TextButton(onClick={detail=null}){Text("Close")}
                })
        }
        if(opened!=null&&images.any{it.key==opened}){
            NexusGalleryDialog(images,opened,next,busy,error,{more()},{more(true)},{selected=null},
                pageProgress=after,checkReceipt={slot,accept->
                    val receipt=receipts.getValue(slot.key)
                    NexusSavedOriginalAccess.GallerySelection(this@GalleryDetailActivity,receipt.title,
                        {receipt.current(applicationContext)},{selected=null},accept)
                })
        }
    }

    private data class VideoState(val rows:List<GalleryArchive.Saved>,val loading:Boolean,val failed:Boolean,
                                  val more:Boolean,val load:()->Unit,val retry:()->Unit)

    @Composable private fun rememberSavedVideos(source:SourceId,id:String):VideoState {
        var retry by remember{mutableIntStateOf(0)}
        var after by remember(retry){mutableStateOf<GalleryArchive.After?>(null)}
        var next by remember(retry){mutableStateOf<GalleryArchive.After?>(null)}
        var loading by remember(retry){mutableStateOf(true)}
        val videos=remember(retry){mutableStateListOf<GalleryArchive.Saved>()}
        val keys=remember(retry){mutableSetOf<String>()}
        var failed by remember(retry){mutableStateOf(false)}
        LaunchedEffect(source,id,retry,after){
            try{
                val page=runInterruptible(Dispatchers.IO){GalleryArchive.relatedVideos(applicationContext,source,id,after)}
                videos.addAll(page.rows.filter{keys.add(it.key)})
                next=page.next
                if(page.unavailable>0)failed=true
            }
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){failed=true}
            finally{loading=false}
        }
        return VideoState(videos,loading,failed,next!=null,{
            if(!loading&&next!=null){loading=true;after=next;next=null}
        }){retry++}
    }

    private fun openSaved(entry:GalleryArchive.Saved,mime:String,chooser:Boolean=false){
        val app=applicationContext
        val local:((Uri)->Unit)?=if(chooser)({uri->external(uri,mime)})else null
        NexusSavedOriginalAccess.show(this,entry.title,mime,local){entry.current(app)}
    }

    private fun external(uri:Uri,mime:String){
        val open=Intent(Intent.ACTION_VIEW).setDataAndType(uri,mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(Intent.createChooser(open,"Open saved original")) }.onFailure{
            Toast.makeText(this,"No compatible viewer available",Toast.LENGTH_SHORT).show()
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable private fun Preview(image:NexusGalleryItem,receipt:GalleryArchive.Saved,size:Modifier,ratio:(Float)->Unit,
                                    open:()->Unit,actions:()->Unit){
        Box(size.background(NexusVisual.imageBackdrop)
            .combinedClickable(onClick=open,onLongClick=actions,onLongClickLabel="Saved image options")
            .semantics{contentDescription=image.title},contentAlignment=Alignment.Center){
            val local=receipt.observed.local?.uri?.takeIf{receipt.localChooser}
            if(local==null){
                Column(Modifier.padding(8.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    Text(image.title,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.labelMedium)
                    Text(if(receipt.observed.openable)"Open from TeraBox" else "Check access",
                        style=MaterialTheme.typography.labelSmall,color=NexusVisual.muted)
                }
            }else if(LocalNexusAnimatedTile.current&&NexusAnimatedTile.isGif(image.mime,image.title)){
                NexusAnimatedTile.Render(local,image.title,Modifier.fillMaxSize(),ratio)
            }else{
                val preview=homePreview(image.key,null){loaded,failed->
                    NexusMediaPreviews.observePreview(applicationContext,local,image.key,-1L,0L,
                        null,-1,"",null,true,failed,loaded)
                }
                val frame=preview.image
                when{
                    frame!=null->{
                        SideEffect{ratio(frame.width.toFloat()/frame.height.coerceAtLeast(1))}
                        Image(frame.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                    }
                    preview.loading->CircularProgressIndicator(Modifier.size(22.dp),strokeWidth=2.dp)
                    else->Column(horizontalAlignment=Alignment.CenterHorizontally){
                        Text(image.title,Modifier.padding(6.dp),maxLines=2,overflow=TextOverflow.Ellipsis,
                            color=NexusVisual.muted,style=MaterialTheme.typography.labelSmall)
                        TextButton(onClick=preview.retry){Text("Retry image")}
                    }
                }
            }
        }
    }
}
