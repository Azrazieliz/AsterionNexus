package com.asterion.nexus

import android.app.Instrumentation
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import com.azrael.pixivdumpsync.R
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlin.math.abs

/** Disconnected neutral bytes exercise the real verified-output decoder
 * and its display caption, not generation, preference saving or quality. */
internal object NexusArtOutputFixture {
    private val LEFT=0xffbd3d45.toInt()
    private val RIGHT=0xff3368be.toInt()

    private fun encoded(width:Int,height:Int,format:Bitmap.CompressFormat):ByteArray{
        val bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        return try{
            bitmap.eraseColor(LEFT)
            Canvas(bitmap).drawRect((width/2).toFloat(),0f,width.toFloat(),height.toFloat(),Paint().apply{color=RIGHT})
            ByteArrayOutputStream().use{output->
                check(bitmap.compress(format,95,output))
                output.toByteArray()
            }
        }finally{bitmap.recycle()}
    }

    private fun sha(bytes:ByteArray):String=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){
        (it.toInt() and 255).toString(16).padStart(2,'0')
    }

    fun run(i:Instrumentation,args:Bundle,status:(String)->Unit){
        val c=i.targetContext
        require(args.keySet().filter{it.startsWith("nexus_")}.toSet()==
            setOf("nexus_art_output_fixture","nexus_expected_revision") &&
            args.getString("nexus_art_output_fixture")=="true" &&
            c.packageName=="com.asterion.nexus.testphone1111" &&
            i.context.packageName==c.packageName+".test" &&
            c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0 &&
            Build.HARDWARE in setOf("ranchu","goldfish") && Build.PRODUCT.startsWith("sdk") &&
            Build.SUPPORTED_ABIS.firstOrNull()=="x86_64")
        val revision=args.getString("nexus_expected_revision").orEmpty()
        check(revision.matches(Regex("[0-9a-f]{40}"))&&c.getString(R.string.nexus_source_revision)==revision)
        val network=checkNotNull(c.getSystemService(ConnectivityManager::class.java))
        fun offline(){
            check(network.activeNetwork==null&&network.allNetworks.none{
                network.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)!=false
            }&&Settings.Global.getInt(c.contentResolver,Settings.Global.AIRPLANE_MODE_ON,0)==1)
        }
        offline()
        status("ART_OUTPUT_VERIFIED_PREVIEW_BEGIN")
        val wide=encoded(1921,513,Bitmap.CompressFormat.PNG)
        val digest=sha(wide)
        val measured=NexusImageComparison.decodeVerifiedOutput(wide,digest,previewOriginal=false)
        check(measured.originalPreview==null&&measured.artPreviewCaption()==null&&measured.pixels.size==1024)
        val displayed=NexusImageComparison.decodeVerifiedOutput(wide,digest,previewOriginal=true)
        val preview=checkNotNull(displayed.originalPreview)
        try{
            check(displayed.sha==digest&&displayed.width==1921&&displayed.height==513)
            check(displayed.pixels.contentEquals(measured.pixels))
            check(preview.width<=NexusArtPreviewExtent.MAX_EDGE&&preview.width>preview.height*3)
            check(abs(513L*preview.width-1921L*preview.height)<1921L)
            check(preview.getPixel(preview.width/4,preview.height/2)==LEFT)
            check(preview.getPixel(preview.width*3/4,preview.height/2)==RIGHT)
            check(displayed.artPreviewCaption()=="1921 × 513 output · Reduced picture preview")
        }finally{preview.recycle()}
        status("ART_OUTPUT_SAME_MEASUREMENTS_VERIFIED_WIDE_PIXELS_AND_LABEL")

        val tiny=encoded(32,32,Bitmap.CompressFormat.PNG)
        val nativeSize=NexusImageComparison.decodeVerifiedOutput(tiny,sha(tiny),previewOriginal=true)
        val small=checkNotNull(nativeSize.originalPreview)
        try{
            check(small.width==32&&small.height==32&&small.getPixel(8,16)==LEFT&&small.getPixel(24,16)==RIGHT)
            check(nativeSize.artPreviewCaption()=="32 × 32 · Verified output")
        }finally{small.recycle()}
        status("ART_OUTPUT_ACTUAL_32_PIXEL_INPUT_SIZE_LABELED")

        val changed=runCatching{NexusImageComparison.decodeVerifiedOutput(wide,"0".repeat(64),previewOriginal=true)}
        check(changed.exceptionOrNull()?.message=="The verified output changed")
        val wrongMime=encoded(32,32,Bitmap.CompressFormat.JPEG)
        val rejected=runCatching{NexusImageComparison.decodeVerifiedOutput(wrongMime,sha(wrongMime),previewOriginal=true)}
        check(rejected.exceptionOrNull()?.message=="The verified output is not a PNG")
        offline()
        status("ART_OUTPUT_UNVERIFIED_HASH_AND_MISLABELED_RASTER_REFUSED")
    }
}
