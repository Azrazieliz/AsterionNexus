package com.asterion.nexus

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Durable display defaults only. Folder order/filters and reading positions
 * remain in the existing location/edition-specific stores. */
internal object NexusGalleryPreferences {
    const val FILE="nexus_folder_views"
    const val DENSITY="gallery_density"
    const val COVERS="gallery_book_covers"
    const val FEED="gallery_video_feed"
    private const val IMAGES="gallery_image_navigation"
    private const val READER="gallery_reader_layout"
    private const val SCALE="gallery_reader_text_scale"
    private val revision=mutableIntStateOf(0)
    private fun prefs(context:Context)=context.getSharedPreferences(FILE,Context.MODE_PRIVATE)
    @JvmStatic fun density(context:Context)=prefs(context).getInt(DENSITY,2).coerceIn(2,5)
    @JvmStatic fun bookCovers(context:Context)=prefs(context).getBoolean(COVERS,true)
    @JvmStatic fun videoFeed(context:Context)=prefs(context).getBoolean(FEED,false)
    @JvmStatic fun imageNavigation(context:Context)=prefs(context).getString(IMAGES,"Continuous").takeIf{it=="Pages"}?:"Continuous"
    @JvmStatic fun readerLayout(context:Context)=prefs(context).getInt(READER,1).coerceIn(0,1)
    @JvmStatic fun readerTextScale(context:Context)=prefs(context).getInt(SCALE,100).coerceIn(80,180)
    @Composable fun changeRevision():Int=revision.intValue
    fun cycleImages(context:Context){prefs(context).edit().putString(IMAGES,if(imageNavigation(context)=="Pages")"Continuous" else "Pages").apply();revision.intValue++}
    fun cycleDensity(context:Context){prefs(context).edit().putInt(DENSITY,if(density(context)==5)2 else density(context)+1).apply();revision.intValue++}
    fun cycleCovers(context:Context){prefs(context).edit().putBoolean(COVERS,!bookCovers(context)).apply();revision.intValue++}
    fun cycleFeed(context:Context){prefs(context).edit().putBoolean(FEED,!videoFeed(context)).apply();revision.intValue++}
    fun cycleReader(context:Context){prefs(context).edit().putInt(READER,1-readerLayout(context)).apply();revision.intValue++}
    fun adjustText(context:Context,direction:Int){prefs(context).edit().putInt(SCALE,(readerTextScale(context)+direction*5).coerceIn(80,180)).apply();revision.intValue++}
}

@Composable
internal fun NexusGallerySettings(onClose:()->Unit){
    val context=LocalContext.current
    val revision=NexusGalleryPreferences.changeRevision()
    val values=remember(revision){
        listOf(
            NexusGalleryPreferences.imageNavigation(context),
            when(NexusGalleryPreferences.density(context)){2->"Adaptive";3->"Medium";4->"Small";else->"Compact"},
            if(NexusGalleryPreferences.bookCovers(context))"Covers" else "Grid",
            if(NexusGalleryPreferences.videoFeed(context))"Feed" else "Stills",
            if(NexusGalleryPreferences.readerLayout(context)==0)"Pages" else "Continuous"
        )
    }
    val scale=remember(revision){NexusGalleryPreferences.readerTextScale(context)}
    BackHandler(onBack=onClose)
    Column(Modifier.fillMaxSize().background(NexusVisual.canvas).statusBarsPadding().displayCutoutPadding()
        .navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal=22.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            NexusFloatingAction("Back","Back to Gallery",onClose)
            Text("Gallery settings",fontSize=18.sp,fontWeight=FontWeight.Medium,color=NexusVisual.text)
        }
        Spacer(Modifier.height(64.dp))
        Text("BROWSING",fontSize=11.sp,letterSpacing=1.6.sp,color=NexusVisual.muted)
        Spacer(Modifier.height(18.dp))
        NexusGallerySettingRow("Images",values[0]){NexusGalleryPreferences.cycleImages(context)}
        NexusGallerySettingRow("Thumbnail size",values[1]){NexusGalleryPreferences.cycleDensity(context)}
        NexusGallerySettingRow("Books",values[2]){NexusGalleryPreferences.cycleCovers(context)}
        NexusGallerySettingRow("Videos",values[3]){NexusGalleryPreferences.cycleFeed(context)}
        Spacer(Modifier.height(70.dp))
        Text("READING",fontSize=11.sp,letterSpacing=1.6.sp,color=NexusVisual.muted)
        Spacer(Modifier.height(18.dp))
        NexusGallerySettingRow("Reader mode",values[4]){NexusGalleryPreferences.cycleReader(context)}
        Row(Modifier.fillMaxWidth().heightIn(min=56.dp),verticalAlignment=Alignment.CenterVertically){
            Text("Text size",Modifier.weight(1f),fontSize=15.sp,color=NexusVisual.text)
            Box(Modifier.size(48.dp).clickable{NexusGalleryPreferences.adjustText(context,-1)},contentAlignment=Alignment.Center){
                Text("−",fontSize=23.sp,color=NexusVisual.accent)
            }
            Text(((19*scale+50)/100).toString(),fontSize=16.sp,color=NexusVisual.accent)
            Box(Modifier.size(48.dp).clickable{NexusGalleryPreferences.adjustText(context,1)},contentAlignment=Alignment.Center){
                Text("+",fontSize=23.sp,color=NexusVisual.accent)
            }
        }
        Spacer(Modifier.height(28.dp))
        Text("The tide was coming in.",fontSize=(19f*scale/100).sp,fontFamily=FontFamily.Serif,color=NexusVisual.text)
        Spacer(Modifier.height(36.dp))
    }
}
@Composable
private fun NexusGallerySettingRow(label:String,value:String,change:()->Unit){
    Row(Modifier.fillMaxWidth().heightIn(min=56.dp).clickable(onClick=change),verticalAlignment=Alignment.CenterVertically){
        Text(label,Modifier.weight(1f),fontSize=15.sp,color=NexusVisual.text)
        Text(value,fontSize=15.sp,color=NexusVisual.accent)
    }
}
