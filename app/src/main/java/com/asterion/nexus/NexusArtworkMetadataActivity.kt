package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ailm.android.ui.screens.NexusCoreArtworkMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.ailm.android.runtime.NexusMetadataRead
import kotlinx.coroutines.withContext

/** Contextual metadata of the exact selected artwork. The Gallery stays in its
 * original task beneath this screen, and all edits use the native Core runtime. */
class NexusArtworkMetadataActivity:ComponentActivity(){
    companion object{
        fun open(activity:Activity,uri:Uri,mime:String,title:String){
            activity.startActivity(Intent(activity,NexusArtworkMetadataActivity::class.java)
                .setDataAndType(uri,mime).putExtra("title",title))
        }
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val uri=intent.data?:run{finish();return}
        val mime=intent.type?:"image/*"
        val title=intent.getStringExtra("title")?:"Artwork"
        if(!mime.startsWith("image/")){finish();return}
        window.statusBarColor=0xff0e1013.toInt()
        window.navigationBarColor=0xff0e1013.toInt()
        setContent{
            NexusSkin{
                var retry by remember{mutableIntStateOf(0)}
                var revision by remember{mutableIntStateOf(0)}
                var geometryRevision by remember{mutableIntStateOf(0)}
                var id by remember{mutableIntStateOf(0)}
                var error by remember{mutableStateOf<String?>(null)}
                var status by remember{mutableStateOf("")}
                var analysing by remember{mutableStateOf(false)}
                val scope=rememberCoroutineScope()
                val nativePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){file->
                    if(file!=null&&file.scheme=="content"&&file!=uri){
                        val open=Intent(this@NexusArtworkMetadataActivity,NexusNativeAsterionActivity::class.java)
                            .setData(file).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            .putExtra("title","Native Identification")
                            .putExtra("selectedArtwork",uri.toString()).putExtra("selectedArtworkMime",mime)
                            .putExtra("selectedArtworkName",title)
                        open.clipData=android.content.ClipData.newRawUri("Selected originals",file).apply{
                            addItem(android.content.ClipData.Item(uri))
                        }
                        startActivity(open)
                    }
                }
                var summary by remember(uri){mutableStateOf<String?>(null)}
                LaunchedEffect(retry,NexusFileDetails.ratingRevision.intValue){
                    summary=null
                    try{
                        summary=NexusMetadataRead.read(7_000L){
                            NexusFileDetails.ratingSummary(this@NexusArtworkMetadataActivity,uri,mime)
                        }
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception){summary="Personal rating unavailable"}
                }
                LaunchedEffect(retry){
                    id=0;error=null
                    try{
                        id=NexusMetadataRead.read(12_000L){
                            NexusArtworkAnalysis.register(this@NexusArtworkMetadataActivity,uri,mime,title)
                        }
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(failure:Exception){error=failure.message?:"Artwork metadata unavailable"}
                }
                // Original dimension inspection can require a remote read.
                // Present the registered metadata independently of that read.
                LaunchedEffect(id){
                    val registered=id
                    if(registered<=0)return@LaunchedEffect
                    try{
                        val recorded=NexusMetadataRead.read{
                            val host=this@NexusArtworkMetadataActivity
                            val geometry=NexusFileDetails.readImageGeometry(host,uri)
                                ?:return@read false
                            val source=if(uri.authority==com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY){
                                val live=NexusCloudIdentity.selected(host,uri,requireChecksum=false)
                                val stored=NexusCloudIdentity.boundArtwork(host,uri,live)
                                if(stored!=null&&stored.imageId!=registered)return@read false
                                stored?.uri?:uri.toString()
                            }else uri.toString()
                            if(Thread.currentThread().isInterrupted||host.isFinishing||host.isDestroyed)return@read false
                            com.ailm.android.runtime.StandaloneRuntime.nexusRecordImageGeometry(
                                registered,source,geometry.first,geometry.second)
                        }
                        if(recorded&&id==registered)geometryRevision++
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception){/* Keep unverified geometry unknown. */}
                }
                BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()){
                    val previewHeight=maxHeight*.30f
                    Column(Modifier.fillMaxSize()){
                    Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){
                        TextButton(onClick={finish()}){NexusActionMark("Back",NexusVisual.silver,22,"Return to artwork")}
                        Text(title,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
                        TextButton(enabled=!analysing,onClick={nativePicker.launch(arrayOf("*/*"))}){Text("Identify")}
                        TextButton(enabled=id>0&&!analysing,onClick={
                            analysing=true;status="Analysing original"
                            scope.launch{
                                try{
                                    status=withContext(Dispatchers.IO){NexusArtworkAnalysis.analyze(this@NexusArtworkMetadataActivity,uri,mime,title)}
                                    revision++
                                }catch(cancelled:CancellationException){throw cancelled}
                                catch(failure:Exception){status=failure.message?:"Analysis unavailable"}
                                finally{analysing=false}
                            }
                        }){Text("Legacy analysis")}
                    }
                    // Keep the selected artwork visible with its metadata,
                    // including while Core registration/analysis is pending.
                    MetadataArtworkPreview(uri,title,Modifier.fillMaxWidth().height(previewHeight))
                    if(analysing)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                    if(status.isNotBlank())Text(status,Modifier.padding(horizontal=12.dp,vertical=5.dp),
                        style=MaterialTheme.typography.bodySmall)
                    Box(Modifier.weight(1f).fillMaxWidth()){
                        if(id>0)NexusCoreArtworkMetadata(id,revision,geometryRevision){finish()}
                        else Column(Modifier.align(Alignment.Center),horizontalAlignment=Alignment.CenterHorizontally){
                            Text(mime,style=MaterialTheme.typography.bodySmall)
                            Text(summary?:"Reading personal rating…",style=MaterialTheme.typography.bodySmall)
                            if(error==null){
                                CircularProgressIndicator()
                                Text("Opening artwork metadata",Modifier.padding(12.dp),
                                    style=MaterialTheme.typography.bodySmall)
                            }else{
                                Text(error.orEmpty(),Modifier.padding(16.dp))
                                TextButton(onClick={retry++}){Text("Retry metadata")}
                            }
                        }
                    }
                }
                }
            }
        }
    }
}

private data class MetadataPreviewState(val bitmap:Bitmap?=null,val unavailable:Boolean=false)

/** Use the same account-scoped, revision-checked preview pipeline as browsing. */
@Composable
private fun MetadataArtworkPreview(uri:Uri,title:String,modifier:Modifier){
    val app=LocalContext.current.applicationContext
    var retry by remember(uri){mutableIntStateOf(0)}
    val preview by key(uri,retry){produceState(MetadataPreviewState(),uri,retry){
        try{
            // The metadata pane only needs a small attributable image.
            // Reuse a warm thumbnail before asking the existing bounded
            // original-preview service to recover a missing thumbnail.
            val thumbnail=NexusMediaPreviews.thumbnailOnly(app,uri)
            if(thumbnail!=null)value=MetadataPreviewState(bitmap=thumbnail)
            else NexusMediaPreviews.progressive(app,uri,onPreview={value=MetadataPreviewState(bitmap=it)})
            if(value.bitmap==null)value=MetadataPreviewState(unavailable=true)
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){if(value.bitmap==null)value=MetadataPreviewState(unavailable=true)}
        catch(_:OutOfMemoryError){if(value.bitmap==null)value=MetadataPreviewState(unavailable=true)}
    }}
    Box(modifier.background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
        val bitmap=preview.bitmap
        when{
            bitmap!=null->Image(bitmap.asImageBitmap(),title,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
            preview.unavailable->TextButton(onClick={retry++}){Text("Retry artwork preview")}
            else->Column(horizontalAlignment=Alignment.CenterHorizontally){
                CircularProgressIndicator(Modifier.size(24.dp),strokeWidth=2.dp)
                Text("Loading artwork",style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(6.dp))
            }
        }
    }
}
