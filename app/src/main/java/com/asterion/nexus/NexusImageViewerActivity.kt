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
        val item=NexusGalleryItem(source.toString(),source,intent.type?:"image/*",intent.getStringExtra("title")?:"Image")
        configureNexusViewerWindow(window)
        setContent{
            NexusSkin{
                var chrome by rememberSaveable{mutableStateOf(false)}
                var metadata by rememberSaveable{mutableStateOf(false)}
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
                        .nexusMetadataGesture(true,!zoomed&&!metadata){metadata=true;chrome=false}){
                        NexusImageSurface(item,Modifier.fillMaxSize(),preview=thumbnail,feedbackVisible=!metadata,
                            onTap={if(metadata)metadata=false else chrome=!chrome},onZoom={zoomed=it},
                            onLongPress={NexusFileDetails.showRating(this@NexusImageViewerActivity,item.uri,item.mime,item.title)})
                    }
                    if(chrome&&!metadata){
                        androidx.compose.material3.Surface(Modifier.align(Alignment.TopCenter).fillMaxWidth(),color=NexusVisual.panel){
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                NexusImageChrome(item,1,1,false,Modifier.weight(1f),metadata={metadata=true;chrome=false}){finish()}
                                NexusImageActions(item)
                            }
                        }
                    }
                    if(metadata)NexusViewerMetadata(this@NexusImageViewerActivity,item,
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max=panelHeight),true){metadata=false}
                }
            }
        }
    }
}
