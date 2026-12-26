package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import java.io.File

/** A one-pixel source feature must survive native-resolution sampling even
 * when a whole-canvas 256-pixel preview would lose the feature. */
internal object NexusE08VisualDetailFixture {
    fun verify(context:Context){
        val source=File.createTempFile("recognition-detail-",".png",context.cacheDir)
        try{
            val w=2048;val h=1536;val rx=1234;val ry=987
            val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
            try{
                bitmap.eraseColor(Color.BLACK)
                bitmap.setPixel(rx+17,ry+29,Color.RED)
                source.outputStream().use{check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
            }finally{bitmap.recycle()}
            val rgb=NexusE08VisualSamples.aperture(source,w,h,NexusE08VisualApertures.Rect(rx,ry,64,64))
            check((rgb[29*64+17].toInt() and 255)==255)
            check(rgb[29*64+16].toInt()==0)
            check(rgb[4096+29*64+17].toInt()==0)
        }finally{source.delete()}
    }
}
