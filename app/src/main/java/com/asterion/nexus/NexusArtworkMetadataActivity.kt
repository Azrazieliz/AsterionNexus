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
import androidx.compose.runtime.saveable.rememberSaveable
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
import kotlinx.coroutines.ensureActive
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
        window.statusBarColor=NexusViewRoles.CANVAS
        window.navigationBarColor=NexusViewRoles.CANVAS
        setContent{
            NexusSkin{
                var retry by remember{mutableIntStateOf(0)}
                var revision by remember{mutableIntStateOf(0)}
                var geometryRevision by remember{mutableIntStateOf(0)}
                var selection by remember(uri){mutableStateOf<NexusArtworkAnalysis.Selection?>(null)}
                var error by remember{mutableStateOf<String?>(null)}
                var status by remember{mutableStateOf("")}
                var analysing by remember{mutableStateOf(false)}
                val scope=rememberCoroutineScope()
                var identification by remember { mutableStateOf<android.os.CancellationSignal?>(null) }
                var savedIdentification by rememberSaveable(uri.toString()) { mutableStateOf<String?>(null) }
                DisposableEffect(Unit) { onDispose { identification?.cancel() } }
                fun identify(){
                    val opened = selection ?: return
                    if(identification != null) return
                    val signal = android.os.CancellationSignal()
                    identification = signal
                    savedIdentification = null
                    status = "Reading the exact original for Identification…"
                    scope.launch {
                        try {
                            val observed = kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                                NexusCoreSignedIdentification.observe(applicationContext, opened, signal)
                            }
                            signal.throwIfCanceled()
                            if (identification === signal) {
                                savedIdentification = NexusResultReference.save(applicationContext, observed.output)
                                status = observed.message
                            }
                        } catch (cancel: CancellationException) {
                            signal.cancel()
                            throw cancel
                        } catch (_: LinkageError) {
                            status = "The native Identification runtime is unavailable."
                        } catch (problem: Exception) {
                            status = if (signal.isCanceled) "Identification stopped. The original is unchanged."
                                else problem.message?.take(250) ?: "Identification is unavailable."
                        } finally {
                            if (identification === signal) identification = null
                        }
                    }
                }
                val cloud=uri.authority==com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY
                var summary by remember(uri,retry){mutableStateOf<String?>(null)}
                LaunchedEffect(retry,NexusFileDetails.ratingRevision.intValue){
                    if(cloud)return@LaunchedEffect
                    summary=null
                    try{
                        summary=NexusMetadataRead.read(7_000L){
                            NexusFileDetails.ratingSummary(this@NexusArtworkMetadataActivity,uri,mime)
                        }
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception){summary="Personal rating unavailable"}
                }
                LaunchedEffect(retry){
                    selection=null;error=null
                    try{
                        // Launch status delivery on this attempt's UI scope, not
                        // the worker thread or an Activity-wide scope. A timed-out
                        // or disposed registration must not overwrite a retry.
                        val attempt=this@LaunchedEffect
                        val registered=NexusMetadataRead.read(12_000L){
                            NexusArtworkAnalysis.registerSelection(this@NexusArtworkMetadataActivity,uri,mime,title,{ retained->
                                attempt.launch { if(selection==null&&error==null)summary=retained }
                            })
                        }
                        check(registered.id>0){"The selected artwork has no current catalogue entry."}
                        selection=registered
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(failure:Exception){
                        if(cloud)summary=null
                        error=failure.message?:"Artwork metadata unavailable"
                    }
                }
                // Original dimension inspection can require a remote read.
                // Present the registered metadata independently of that read.
                LaunchedEffect(selection){
                    val opened=selection?:return@LaunchedEffect
                    val registered=opened.id
                    try{
                        val recorded=NexusMetadataRead.read{
                            val host=this@NexusArtworkMetadataActivity
                            val geometry=NexusFileDetails.readImageGeometry(host,uri)
                                ?:return@read false
                            val source=if(uri.authority==com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY){
                                val live=NexusCloudIdentity.selected(host,uri,requireChecksum=false)
                                if(live!=opened.remote)return@read false
                                val stored=NexusCloudIdentity.boundArtwork(host,uri,live)
                                if(stored!=null&&stored.imageId!=registered)return@read false
                                stored?.uri?:uri.toString()
                            }else uri.toString()
                            if(source!=opened.pin.uri||Thread.currentThread().isInterrupted||
                                host.isFinishing||host.isDestroyed)return@read false
                            com.ailm.android.runtime.StandaloneRuntime.nexusRecordImageGeometry(
                                registered,opened.pin,geometry.first,geometry.second)
                        }
                        if(recorded&&selection==opened)geometryRevision++
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception){/* Keep unverified geometry unknown. */}
                }
                BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()){
                    var previewRatio by remember(uri){mutableFloatStateOf(1f)}
                    val wide=maxWidth>=600.dp&&maxWidth>maxHeight
                    val previewWidth=(maxHeight*previewRatio).coerceIn(maxWidth*.24f,maxWidth*.49f)
                    val previewHeight=(maxWidth/previewRatio).coerceIn(maxHeight*.2f,maxHeight*.50f)
                    Column(Modifier.fillMaxSize()){
                    Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){
                        TextButton(onClick={finish()}){NexusActionMark("Back",NexusVisual.silver,22,"Return to artwork")}
                        Text(title,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
                        if(identification!=null)TextButton(onClick={identification?.cancel()}){Text("Stop")}
                        else TextButton(enabled=selection!=null&&!analysing,onClick={identify()}){Text("Identify")}
                        TextButton(enabled=selection!=null&&!analysing&&identification==null,onClick=analyse@{
                            val opened=selection?:return@analyse
                            analysing=true;status="Analysing original"
                            scope.launch{
                                try{
                                    status=withContext(Dispatchers.IO){NexusArtworkAnalysis.analyze(this@NexusArtworkMetadataActivity,uri,mime,title,opened)}
                                    revision++
                                }catch(cancelled:CancellationException){throw cancelled}
                                catch(failure:Exception){status=failure.message.orEmpty().ifBlank{"Analysis unavailable"}.take(250)}
                                catch(_:OutOfMemoryError){status="Analysis stopped: insufficient memory. Original retained."}
                                finally{analysing=false}
                            }
                        }){Text("Asterion Analysis")}
                    }
                    if(analysing||identification!=null)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                    savedIdentification?.let{token->
                        TextButton(onClick={
                            scope.launch {
                                try {
                                    val exact=readResultWindow{NexusResultReference.reopen(applicationContext,"E08",token)}
                                    startActivity(NexusExecutableResultsActivity.focus(this@NexusArtworkMetadataActivity,
                                        NexusResultIndex.media(exact)))
                                }catch(cancel:CancellationException){throw cancel}
                                catch(_:Exception){status="The exact saved Identification result is unavailable."}
                            }
                        }){Text("Open saved Identification")}
                    }
                    if(status.isNotBlank())Text(status,Modifier.padding(horizontal=12.dp,vertical=5.dp),
                        style=MaterialTheme.typography.bodySmall,maxLines=3,overflow=TextOverflow.Ellipsis)
                    val details:@Composable (Modifier)->Unit={extent->
                    Box(extent){
                        val opened=selection
                        if(opened!=null)NexusCoreArtworkMetadata(opened.id,revision,geometryRevision,opened.pin){finish()}
                        else Column(Modifier.align(Alignment.Center),horizontalAlignment=Alignment.CenterHorizontally){
                            Text(mime,style=MaterialTheme.typography.bodySmall)
                            Text(summary?:(if(error==null)"Reading personal rating…" else "Personal rating unavailable"),
                                style=MaterialTheme.typography.bodySmall)
                            if(error==null){
                                CircularProgressIndicator()
                                Text("Opening artwork metadata",Modifier.padding(12.dp),
                                    style=MaterialTheme.typography.bodySmall)
                            }else{
                                Text(error.orEmpty().ifBlank{"Metadata unavailable. Check the source and retry."},
                                    Modifier.padding(16.dp),maxLines=3,overflow=TextOverflow.Ellipsis)
                                TextButton(onClick={retry++}){Text("Retry metadata")}
                            }
                        }
                    }
                    }
                    if(wide){
                        Row(Modifier.fillMaxWidth().weight(1f)){
                            MetadataArtworkPreview(uri,title,Modifier.width(previewWidth).fillMaxHeight()){previewRatio=it}
                            details(Modifier.fillMaxHeight().weight(1f))
                        }
                    }else{
                        MetadataArtworkPreview(uri,title,Modifier.fillMaxWidth().height(previewHeight)){previewRatio=it}
                        details(Modifier.weight(1f).fillMaxWidth())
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
private fun MetadataArtworkPreview(uri:Uri,title:String,modifier:Modifier,onRatio:(Float)->Unit){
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
        }catch(_:CancellationException){
            // A cancelled source request is not always a cancelled screen.
            // Retire a disposed producer without touching its successor;
            // otherwise retain any good frame or offer a fresh attempt.
            coroutineContext.ensureActive()
            if(value.bitmap==null)value=MetadataPreviewState(unavailable=true)
        }catch(_:Exception){if(value.bitmap==null)value=MetadataPreviewState(unavailable=true)}
        catch(_:OutOfMemoryError){if(value.bitmap==null)value=MetadataPreviewState(unavailable=true)}
    }}
    LaunchedEffect(preview.bitmap){
        preview.bitmap?.let{onRatio(it.width.coerceAtLeast(1).toFloat()/it.height.coerceAtLeast(1))}
    }
    Box(modifier.background(MaterialTheme.colorScheme.background),contentAlignment=Alignment.Center){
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
