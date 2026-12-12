package com.asterion.nexus

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openlocal.office.core.FgDerivedPreviewCache
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NexusNativePreviewRestorationTest {
    @Test fun replacementUsesExactIdentityAndRetainsOtherRevision(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val namespace=java.util.UUID.randomUUID().toString()
        val first=FgDerivedPreviewCache.identity("fixture",namespace,"revision-one")
        val other=FgDerivedPreviewCache.identity("fixture",namespace,"revision-two")
        fun produced(color:Int)=FgDerivedPreviewCache.Produced(
            Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888).apply{eraseColor(color)},true)
        val red=0xffff0000.toInt();val green=0xff00ff00.toInt();val blue=0xff0000ff.toInt()
        FgDerivedPreviewCache.load(context,first){produced(red)}
        FgDerivedPreviewCache.load(context,other){produced(blue)}
        try{
            FgDerivedPreviewCache.regenerate(context,first){throw java.io.IOException("Fixture unavailable")}
            fail("Failed restoration must not be reported as success")
        }catch(expected:java.io.IOException){}
        assertTrue(android.graphics.Color.red(FgDerivedPreviewCache.loadCached(context,first).getPixel(0,0))>200)
        FgDerivedPreviewCache.regenerate(context,first){produced(green)}
        FgDerivedPreviewCache.clearMemory()
        assertTrue(android.graphics.Color.green(FgDerivedPreviewCache.loadCached(context,first).getPixel(0,0))>200)
        assertTrue(android.graphics.Color.blue(FgDerivedPreviewCache.loadCached(context,other).getPixel(0,0))>200)
    }
}
