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
        WindowCompat.setDecorFitsSystemWindows(window,false)
        window.statusBarColor=android.graphics.Color.TRANSPARENT
        window.navigationBarColor=android.graphics.Color.TRANSPARENT
        setContent{
            NexusSkin{
                var chrome by rememberSaveable{mutableStateOf(false)}
                Box(Modifier.fillMaxSize().background(Color.Black)){
                    NexusImageSurface(item,Modifier.fillMaxSize(),onTap={chrome=!chrome},
                        onLongPress={NexusFileDetails.showRating(this@NexusImageViewerActivity,item.uri,item.mime,item.title)})
                    if(chrome){
                        NexusImageChrome(item,1,1,false,Modifier.align(Alignment.TopCenter).statusBarsPadding()){finish()}
                        NexusImageActions(item,Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom=12.dp))
                    }
                }
            }
        }
    }
}
