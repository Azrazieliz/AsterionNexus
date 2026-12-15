package com.asterion.nexus

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.core.view.WindowCompat

class NexusImageViewerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val source=intent.data?:run{finish();return}
        val observed=if(intent.hasExtra("observed_bytes")&&intent.hasExtra("observed_modified"))
            NexusObservedDeviceImage(intent.getLongExtra("observed_bytes",-1L),intent.getLongExtra("observed_modified",0L)) else null
        val item=NexusGalleryItem(source.toString(),source,intent.type?:"image/*",intent.getStringExtra("title")?:"Image",deviceImage=observed)
        configureNexusViewerWindow(window)
        setContent{
            NexusSkin{
                var chrome by rememberSaveable{mutableStateOf(false)}
                var metadata by rememberSaveable{mutableStateOf(false)}
                var pane by rememberSaveable{mutableStateOf(NexusViewerPane.Details)}
                fun inspect(section:NexusViewerPane){pane=section;metadata=true;chrome=false}
                var zoomed by remember{mutableStateOf(false)}
                androidx.activity.compose.BackHandler(metadata){metadata=false}
                val app=this@NexusImageViewerActivity.applicationContext
                val warm=remember(item.key){NexusMediaPreviews.cachedSelection(app,item.uri)}
                val thumbnail by produceState<android.graphics.Bitmap?>(warm,item.key){
                    if(warm==null)value=NexusMediaPreviews.thumbnailOnly(app,item.uri)
                }
                BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()){
                    val panelHeight=(maxHeight*.45f).coerceAtLeast(100.dp).coerceAtMost(maxHeight)
                    Box(Modifier.fillMaxSize()
                        .nexusMetadataGesture(true,!zoomed&&!metadata){inspect(NexusViewerPane.Details)}){
                        NexusImageSurface(item,Modifier.fillMaxSize(),preview=thumbnail,feedbackVisible=!metadata,
                            onTap={if(metadata)metadata=false else chrome=!chrome},onZoom={zoomed=it},
                            onLongPress={inspect(NexusViewerPane.Rating)})
                    }
                    if(chrome&&!metadata){
                        androidx.compose.material3.Surface(Modifier.align(Alignment.TopCenter).fillMaxWidth(),color=NexusVisual.panel){
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                NexusImageChrome(item,1,1,false,Modifier.weight(1f),metadata={inspect(NexusViewerPane.Details)}){finish()}
                                NexusImageActions(item,onActions={inspect(NexusViewerPane.Actions)})
                            }
                        }
                    }
                    if(metadata){
                        val side=pane!=NexusViewerPane.Details&&maxWidth>=600.dp&&maxWidth>maxHeight
                        NexusViewerMetadata(this@NexusImageViewerActivity,item,
                            if(side)Modifier.align(Alignment.CenterEnd).fillMaxHeight().width((maxWidth*.48f).coerceAtMost(380.dp))
                            else Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max=panelHeight),
                            !side,pane=pane,onPane={pane=it}){metadata=false}
                    }
                }
            }
        }
    }
}
