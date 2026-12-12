package com.asterion.nexus

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AnimatedImageDrawable
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import androidx.compose.ui.unit.IntSize
import com.openlocal.office.core.FgDerivedPreviewCache
import java.io.File
import java.io.IOException
import java.util.UUID

/** Executed by the existing isolated PhoneTest instrumentation runner.
 * No owner files, third-party accounts, or external provider requests. */
internal object NexusNativePreviewRestorationTest {
    fun verify(instrumentation:Instrumentation,status:(String)->Unit){
        val context=instrumentation.targetContext
        check(context.packageName=="com.asterion.nexus.testphone1111"){
            "Correction fixture must run in the isolated PhoneTest package"
        }
        val namespace=UUID.randomUUID().toString()
        val first=FgDerivedPreviewCache.identity("fixture",namespace,"revision-one")
        val other=FgDerivedPreviewCache.identity("fixture",namespace,"revision-two")
        fun produced(color:Int)=FgDerivedPreviewCache.Produced(
            Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888).apply{eraseColor(color)},true)
        val red=0xffff0000.toInt();val green=0xff00ff00.toInt();val blue=0xff0000ff.toInt()
        FgDerivedPreviewCache.load(context,first){produced(red)}
        FgDerivedPreviewCache.load(context,other){produced(blue)}
        try{
            FgDerivedPreviewCache.regenerate(context,first){throw IOException("Fixture unavailable")}
            error("Failed restoration must not be reported as success")
        }catch(expected:IOException){}
        check(Color.red(checkNotNull(FgDerivedPreviewCache.loadCached(context,first)).getPixel(0,0))>200)
        FgDerivedPreviewCache.regenerate(context,first){produced(green)}
        FgDerivedPreviewCache.clearMemory()
        check(Color.green(checkNotNull(FgDerivedPreviewCache.loadCached(context,first)).getPixel(0,0))>200)
        check(Color.blue(checkNotNull(FgDerivedPreviewCache.loadCached(context,other)).getPixel(0,0))>200)
        status("EXACT_PREVIEW_RESTORATION_OK replacement, failure retention, revision isolation, disk readback")

        // Authored 32x16 transparent GIF: red/green/blue rectangles,
        // frame durations 120/240/400 ms, two repetitions.
        val encoded="R0lGODlhIAAQAIEAAAAAAP8AAAAAAAAAACH/C05FVFNDQVBFMi4wAwECAAAh+QQJDAAAACwAAAAAIAAQAAAIPgABCBxIsKDBgwgTKlzIsKHDhwwDSJxIsaLFiQgvatyYcaNHih0/fgwpkuPBkiNPojRpcCVLiDBjypxJM2ZAACH5BAkYAAAALAQABAAYAAgAgQAAAAD/AAAAAAAAAAgZAAMIHEiwoMGDCBMqXMiwocOHECNKnCgwIAAh+QQJKAAAACwEAAQAGAAIAIEAAAAAAP8AAAAAAAAIGQADCBxIsKDBgwgTKlzIsKHDhxAjSpwoMCAAOw=="
        val file=File.createTempFile("nexus-neutral-animation-",".gif",context.cacheDir)
        try{
            file.writeBytes(Base64.decode(encoded,Base64.DEFAULT))
            NexusOriginalImage.decode(context,Uri.fromFile(file),IntSize(32,16)).use{decoded->
                check(decoded.width==32&&decoded.height==16){"Original animation dimensions changed"}
                val animation=decoded.drawable as? AnimatedImageDrawable
                    ?:error("Animated original was flattened to a bitmap")
                check(animation.repeatCount==2){"Finite GIF repeat metadata lost"}
                instrumentation.runOnMainSync{
                    val pixels=Bitmap.createBitmap(32,16,Bitmap.Config.ARGB_8888)
                    try{
                        animation.setBounds(0,0,32,16)
                        animation.draw(Canvas(pixels))
                        check(Color.alpha(pixels.getPixel(0,0))==0){"GIF transparency lost"}
                        check(Color.red(pixels.getPixel(16,8))>200){"Original first frame not decoded"}
                        animation.start()
                        check(animation.isRunning){"Animation did not start"}
                        animation.stop()
                        check(!animation.isRunning){"Animation did not stop"}
                    }finally{pixels.recycle()}
                }
            }
        }finally{check(file.delete())}
        status("NATIVE_GIF_DECODE_OK animated drawable, dimensions, transparency, first frame, finite repeat, start/stop")

        val uri=Uri.parse("content://"+context.packageName+".audio-policy/state")
        fun get()=checkNotNull(context.contentResolver.call(uri,"get",null,null)).getBoolean("muted")
        fun set(value:Boolean){
            check(checkNotNull(context.contentResolver.call(uri,"set",null,Bundle().apply{
                putBoolean("muted",value)
            })).getBoolean("muted")==value)
        }
        val before=get()
        try{
            set(!before)
            check(get()!=before)
            check(context.getSharedPreferences("nexus_application_audio",0)
                .getBoolean("muted",before)!=before){"Audio policy was not persisted"}
        }finally{set(before)}
        check(get()==before)
        status("APP_AUDIO_POLICY_OK persisted private policy and restored initial state")
    }
}
