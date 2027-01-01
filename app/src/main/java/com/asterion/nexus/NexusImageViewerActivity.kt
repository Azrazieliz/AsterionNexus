package com.asterion.nexus

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.core.view.WindowCompat
import com.openlocal.office.core.FgTeraboxDocumentsProvider

class NexusImageViewerActivity : ComponentActivity() {
    private var cloudOriginal:Uri?=null

    override fun onSaveInstanceState(outState:Bundle){
        super.onSaveInstanceState(outState)
        val incoming=intent.data?:return
        cloudOriginal?.let{
            outState.putString("image.cloud.source",NexusOriginalStore.sourceKey(incoming.toString()))
            outState.putString("image.cloud.original",it.toString())
        }
    }

    override fun onDestroy(){
        if(isFinishing&&!isChangingConfigurations)NexusArchiveMemberProvider.release(this,intent.data)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val incoming=intent.data?:run{finish();return}
        val readOnly=NexusArchiveMemberProvider.owns(this,incoming)
        val cloud=incoming.authority==FgTeraboxDocumentsProvider.AUTHORITY
        if(cloud&&savedInstanceState?.getString("image.cloud.source")==NexusOriginalStore.sourceKey(incoming.toString())){
            val retained=savedInstanceState?.getString("image.cloud.original")?.let(Uri::parse)
            val scoped=runCatching{retained?.let{FgTeraboxDocumentsProvider.revisionForUri(it)}}.getOrNull()
            if(retained==null||scoped==null){finish();return}
            cloudOriginal=retained
        }
        val source=cloudOriginal?:incoming
        val observed=if(intent.hasExtra("observed_bytes")&&intent.hasExtra("observed_modified"))
            NexusObservedDeviceImage(intent.getLongExtra("observed_bytes",-1L),intent.getLongExtra("observed_modified",0L)) else null
        val item=NexusGalleryItem(source.toString(),source,intent.type?:"image/*",intent.getStringExtra("title")?:"Image",deviceImage=observed)
        configureNexusViewerWindow(window)
        setContent{
            NexusSkin{
                val usageSession=rememberSaveable{NexusUsageEvidence.session()}
                var chrome by rememberSaveable{mutableStateOf(false)}
                var metadata by rememberSaveable{mutableStateOf(false)}
                var pane by rememberSaveable{mutableStateOf(NexusViewerPane.Details)}
                var actionUri by remember(item.uri){mutableStateOf<Uri?>(null)}
                fun observe(){if(!readOnly&&!NexusFileOpen.reviewInspection(this@NexusImageViewerActivity))NexusUsageEvidence.observe(applicationContext,actionUri?:item.uri,null,"image","view-interaction",usageSession,-1L,-1L,false)}
                fun inspect(section:NexusViewerPane){if(!readOnly){pane=section;metadata=true;chrome=false}}
                var zoomed by remember{mutableStateOf(false)}
                androidx.activity.compose.BackHandler(metadata){metadata=false}
                val app=this@NexusImageViewerActivity.applicationContext
                val warm=remember(item.key){if(readOnly)null else NexusMediaPreviews.cachedSelection(app,item.uri)}
                val thumbnail by produceState<android.graphics.Bitmap?>(warm,item.key){
                    if(!readOnly&&warm==null)value=NexusMediaPreviews.thumbnailOnly(app,item.uri)
                }
                BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF0E1013))){
                    val panelHeight=(maxHeight*.45f).coerceAtLeast(100.dp).coerceAtMost(maxHeight)
                    Box(Modifier.fillMaxSize()
                        .nexusMetadataGesture(true,!readOnly&&!zoomed&&!metadata){inspect(NexusViewerPane.Details)}){
                        NexusImageSurface(item,Modifier.fillMaxSize(),preview=thumbnail,feedbackVisible=!metadata,
                            onTap={if(metadata)metadata=false else {observe();chrome=!chrome}},onZoom={zoomed=it},
                            onLongPress=if(readOnly)null else { {inspect(NexusViewerPane.Rating)} },
                            onCloudOriginal=if(cloud)({exact:Uri->
                                // A restored decoder starts with its original
                                // pin. Publish actions only after it readmits it.
                                if(actionUri==null){cloudOriginal=exact;actionUri=exact}
                            })else null)
                    }
                    if(chrome&&!metadata){
                        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha=.78f),Color.Transparent)))){
                            Row(Modifier.fillMaxWidth().statusBarsPadding().displayCutoutPadding(),verticalAlignment=Alignment.CenterVertically){
                                NexusImageChrome(item,1,1,false,Modifier.weight(1f),metadata=if(readOnly)null else { {inspect(NexusViewerPane.Details)} }){finish()}
                                if(!readOnly)NexusImageActions(item,onActions={inspect(NexusViewerPane.Actions)})
                            }
                        }
                    }
                    if(metadata){
                        val side=pane!=NexusViewerPane.Details&&maxWidth>=600.dp&&maxWidth>maxHeight
                        val position=if(side)Modifier.align(Alignment.CenterEnd).fillMaxHeight().width((maxWidth*.48f).coerceAtMost(380.dp))
                            else Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max=panelHeight)
                        val exact=if(cloud)actionUri else item.uri
                        if(exact!=null){
                            NexusViewerMetadata(this@NexusImageViewerActivity,item.copy(uri=exact),position,
                                !side,pane=pane,onPane={pane=it}){metadata=false}
                        }else androidx.compose.material3.Surface(position,color=NexusVisual.panel){
                            Column(Modifier.padding(12.dp)){
                                androidx.compose.material3.Text("File actions need the exact original. Close to check or retry opening the image.")
                                androidx.compose.material3.TextButton(onClick={metadata=false}){androidx.compose.material3.Text("Close")}
                            }
                        }
                    }
                }
            }
        }
    }
}
