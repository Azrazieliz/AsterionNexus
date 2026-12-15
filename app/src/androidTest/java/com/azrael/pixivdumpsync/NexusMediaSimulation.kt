package com.azrael.pixivdumpsync

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.MotionEvent
import android.view.InputDevice
import android.view.KeyEvent
import android.os.SystemClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.SeekBar
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.ui.unit.IntSize
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import com.asterion.nexus.*
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Exercises the actual platform codec and Filament renderer using original synthetic fixtures. */
internal object NexusMediaSimulation{
    private fun descendants(view:View):Sequence<View> = sequence {
        yield(view)
        if(view is ViewGroup)for(index in 0 until view.childCount)yieldAll(descendants(view.getChildAt(index)))
    }

    private fun comicReader(instrumentation:Instrumentation,status:(String)->Unit){
        val context=instrumentation.targetContext
        val horizontal=context.resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val buffer=java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(buffer).use{archive->
            for(page in 1..3){
                // Last page is shorter than its visible neighbour at the clamped end of either axis.
                val bitmap=Bitmap.createBitmap(if(page==3&&horizontal)60 else 240,
                    if(page==3&&!horizontal)60 else 360,Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(android.graphics.Color.rgb(24*page,115,208))
                try{
                    archive.putNextEntry(java.util.zip.ZipEntry("page-$page.png"))
                    check(bitmap.compress(Bitmap.CompressFormat.PNG,100,archive))
                    archive.closeEntry()
                }finally{bitmap.recycle()}
            }
        }
        val bytes=buffer.toByteArray()
        val item=bytes.inputStream().use{input->
            NexusRegistry(context).ingest(input,"Reader fixture.cbz","application/vnd.comicbook+zip",
                "ci-media-fixture","emulator","fixture:native-reader",bytes.size.toLong(),null)
        }
        fun open(first:Boolean)=instrumentation.startActivitySync(Intent(context,NexusReaderActivity::class.java)
            .setDataAndType(NexusLibraryProvider.uriFor(context,item.sha256),item.mime)
            .putExtra("title",item.displayName).apply{if(first)putExtra("chapter",0)}
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        var activity=open(true)
        fun waitFor(condition:(List<View>)->Boolean){
            repeat(80){
                var ready=false
                instrumentation.runOnMainSync{ready=condition(descendants(activity.window.decorView).toList())}
                if(ready)return
                Thread.sleep(100)
            }
            error("Reader did not render the requested native view")
        }
        fun showControls(){
            instrumentation.runOnMainSync{
                val root=activity.window.decorView
                if(descendants(root).filterIsInstance<TextView>().any{it.text.toString()=="Reader"&&it.isShown})
                    return@runOnMainSync
                val start=SystemClock.uptimeMillis()
                for(action in intArrayOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)){
                    val event=MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,root.width/2f,root.height/2f,0)
                    event.source=InputDevice.SOURCE_TOUCHSCREEN
                    try{activity.dispatchTouchEvent(event)}finally{event.recycle()}
                }
            }
            waitFor{views->views.filterIsInstance<SeekBar>().any{it.isShown&&it.max==2}}
        }
        fun switchMode(label:String){
            showControls()
            instrumentation.runOnMainSync{
                descendants(activity.window.decorView).filterIsInstance<TextView>()
                    .first{it.text.toString()=="Reader"&&it.isShown}.performClick()
            }
            // The real Reader popup now chooses Pages or Continuous. The device orientation
            // determines the axis; the old Vertical / Horizontal buttons no longer exist.
            repeat(40){
                val root=instrumentation.uiAutomation.rootInActiveWindow
                if(root!=null&&root.packageName?.toString()==context.packageName){
                    var node=root.findAccessibilityNodeInfosByText(label).firstOrNull{
                        it.isVisibleToUser&&(it.text?.toString()==label||it.text?.toString()=="$label (current)")
                    }
                    while(node!=null){
                        if(node.isClickable&&node.performAction(AccessibilityNodeInfo.ACTION_CLICK)){
                            instrumentation.waitForIdleSync()
                            return
                        }
                        node=node.parent
                    }
                }
                Thread.sleep(100)
            }
            error("Reader menu did not offer $label")
        }
        fun containsPagePixels(page:Int):Boolean {
            val bitmap=Bitmap.createBitmap(48,64,Bitmap.Config.ARGB_8888)
            val latch=CountDownLatch(1)
            val result=AtomicInteger(-1)
            try{
                instrumentation.runOnMainSync{
                    PixelCopy.request(activity.window,bitmap,{code->
                        result.set(code)
                        latch.countDown()
                    },Handler(Looper.getMainLooper()))
                }
                if(!latch.await(2,TimeUnit.SECONDS)||result.get()!=PixelCopy.SUCCESS)return false
                val pixels=IntArray(bitmap.width*bitmap.height)
                bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
                return pixels.count{pixel->
                    kotlin.math.abs(Color.red(pixel)-24*page)<=5 &&
                    kotlin.math.abs(Color.green(pixel)-115)<=5 &&
                    kotlin.math.abs(Color.blue(pixel)-208)<=5
                }>60
            }finally{
                if(latch.count==0L)bitmap.recycle()
            }
        }
        fun waitForPage(page:Int){
            waitFor{views->views.filterIsInstance<SeekBar>().any{it.max==2&&it.progress==page-1}&&
                views.filterIsInstance<TextView>().any{it.text.toString()=="$page / 3"}}
            repeat(30){
                if(containsPagePixels(page))return
                Thread.sleep(100)
            }
            error("Reader progress did not match actual CBZ page $page pixels")
        }
        try{
            waitForPage(1)
            switchMode("Pages")
            waitFor{views->views.filterIsInstance<NexusReaderImageView>().any{it.drawable!=null&&it.isShown}}
            waitForPage(1)
            switchMode("Continuous")
            waitFor{views->views.any{it is androidx.compose.ui.platform.ComposeView&&it.isShown}}
            waitForPage(1)
            showControls()
            instrumentation.runOnMainSync{
                val bar=descendants(activity.window.decorView).filterIsInstance<SeekBar>().single{it.isShown}
                check(bar.performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                    Bundle().apply{putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,2f)}))
            }
            waitForPage(3)
            val registry=NexusRegistry(context)
            val deadline=SystemClock.elapsedRealtime()+5000
            while(registry.readingPosition(item.sha256)!=2&&SystemClock.elapsedRealtime()<deadline)Thread.sleep(100)
            check(registry.readingPosition(item.sha256)==2){"Selected last page was not persisted"}
            instrumentation.runOnMainSync{activity.finish()}
            instrumentation.waitForIdleSync()
            activity=open(false)
            waitForPage(3)
            status("NATIVE_READER_MODES_OK exact CBZ pixels, page count, direct seek and resume in "+
                if(horizontal)"horizontal continuous mode" else "vertical continuous mode")
        }finally{instrumentation.runOnMainSync{activity.finish()}}
    }

    private fun originalImage(instrumentation:Instrumentation,status:(String)->Unit){
        val context=instrumentation.targetContext
        val source=Bitmap.createBitmap(5200,800,Bitmap.Config.ARGB_8888)
        val data=java.io.ByteArrayOutputStream()
        try {
            source.eraseColor(Color.rgb(195,41,38))
            android.graphics.Canvas(source).drawRect(3800f,0f,5100f,800f,
                android.graphics.Paint().apply{color=Color.BLUE})
            source.setPixel(2600,350,Color.GREEN)
            check(source.compress(Bitmap.CompressFormat.PNG,100,data))
        }finally{source.recycle()}
        val bytes=data.toByteArray()
        val item=bytes.inputStream().use{input->
            NexusRegistry(context).ingest(input,"Original image fixture.png","image/png",
                "ci-media-fixture","emulator","fixture:original-image",bytes.size.toLong(),null)
        }
        val fallback=File(context.cacheDir,"test-original-image.part")
        try {
            val decoded=NexusOriginalImage.decode(context,NexusLibraryProvider.uriFor(context,item.sha256),IntSize(400,550))
            val fitted=(decoded.drawable as BitmapDrawable).bitmap
            check(decoded.width==5200&&decoded.height==800&&fitted.width==400&&fitted.height<800)
            val request=checkNotNull(NexusImageRegion.request(decoded.width,decoded.height,
                400f,300f,-2400f,-200f,5200f,800f))
            val tile=NexusImageRegion.decode(decoded.source,request)
            try{
                check(tile.bitmap.width<decoded.width&&tile.bitmap.height<decoded.height)
                check(tile.bitmap.getPixel(2600-request.left,350-request.top)==Color.GREEN){
                    "Zoom crop did not preserve the exact original detail pixel"
                }
            }finally{tile.bitmap.recycle();decoded.close()}
            status("ORIGINAL_IMAGE_QUALITY_OK original 5200x800 / viewport width 400 / native zoom crop detail verified")
        }finally{fallback.delete()}
    }

    /** Compose the actual gallery dialog over a sentinel gallery surface. The
     * screenshot is of the composed display, not a component-only bitmap. */
    private fun integratedGalleryPresentation(instrumentation:Instrumentation,status:(String)->Unit){
        val context=instrumentation.targetContext
        val image=NexusRegistry(context).search("Original image fixture.png",10)
            .single{it.displayName=="Original image fixture.png"}
        val uri=NexusLibraryProvider.uriFor(context,image.sha256)
        val activity=instrumentation.startActivitySync(Intent(context,NexusImageViewerActivity::class.java)
            .setDataAndType(uri,image.mime).putExtra("title",image.displayName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NexusImageViewerActivity
        val item=NexusGalleryItem(image.sha256,uri,image.mime,image.displayName)
        fun pixels():Pair<Double,Double>{
            val frame=instrumentation.uiAutomation.takeScreenshot()?:return 0.0 to 0.0
            try{
                var total=0;var magenta=0;var original=0
                for(y in 0 until frame.height step 8)for(x in 0 until frame.width step 8){
                    val p=frame.getPixel(x,y);total++
                    val r=Color.red(p);val g=Color.green(p);val b=Color.blue(p)
                    if(r>170&&g<70&&b>170)magenta++
                    if(r in 160..225&&g in 20..70&&b in 15..80)original++
                }
                return magenta.toDouble()/total.coerceAtLeast(1) to original.toDouble()/total.coerceAtLeast(1)
            }finally{frame.recycle()}
        }
        try{
            instrumentation.runOnMainSync{
                activity.setContent{
                    var open by remember{mutableStateOf(true)}
                    Box(Modifier.fillMaxSize().background(ComposeColor.Magenta)){
                        if(open)NexusGalleryDialog(listOf(item),item.key,false,true,false,
                            {},{},{open=false})
                    }
                }
            }
            var frame=pixels()
            val until=SystemClock.elapsedRealtime()+15000L
            while((frame.first>.0005||frame.second<.015)&&SystemClock.elapsedRealtime()<until){
                Thread.sleep(150);frame=pixels()
            }
            check(frame.second>=.015){"Integrated gallery viewer never painted source pixels"}
            check(frame.first<=.0005){"Underlying gallery pixels leaked into the viewer: ${frame.first}"}
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            val backUntil=SystemClock.elapsedRealtime()+5000L
            var restored=pixels().first
            while(restored<.7&&SystemClock.elapsedRealtime()<backUntil){Thread.sleep(150);restored=pixels().first}
            check(restored>=.7){"Back failed to reveal the previous gallery surface"}
            status("INTEGRATED_VIEWER_OPACITY_OK original pixels visible; sentinel parent concealed; Back restored parent")
            val positions=java.util.concurrent.ConcurrentHashMap<Int,Triple<Int,Int,Int>>()
            val poster=Bitmap.createBitmap(640,360,Bitmap.Config.ARGB_8888).apply{eraseColor(Color.DKGRAY)}
            try{
                instrumentation.runOnMainSync{
                    activity.setContent{
                        NexusTwoColumnVideoGrid((0..3).toList(),Modifier.fillMaxSize(),keyOf={it.toString()}){index,_->
                            Box(Modifier.fillMaxWidth().onGloballyPositioned{coordinates->
                                val position=coordinates.positionInRoot()
                                positions[index]=Triple(position.x.toInt(),position.y.toInt(),coordinates.size.width)
                            }){NexusVideoTile("Video fixture "+index,poster,false,{},{})}
                        }
                    }
                }
                val layoutUntil=SystemClock.elapsedRealtime()+5000L
                while(positions.size<4&&SystemClock.elapsedRealtime()<layoutUntil)Thread.sleep(100)
                check(positions.size==4){"Four portrait video tiles were not laid out"}
                val a=positions.getValue(0);val b=positions.getValue(1)
                val c=positions.getValue(2);val d=positions.getValue(3)
                check(a.first<b.first&&a.second==b.second&&c.first==a.first&&d.first==b.first&&
                    c.second==d.second&&c.second>a.second&&kotlin.math.abs(a.third-b.third)<=1){
                    "Video grid is not two equal columns: "+positions
                }
                status("PORTRAIT_VIDEO_GRID_OK measured tile bounds "+positions)
                // Measure the production adaptive layout with a varied aspect
                // ratio set on the real device window, not a row-plan assertion.
                val aspects=listOf(.65f,.85f,.55f,2.1f,1f,1.35f,.48f,3.6f)
                val cells=java.util.concurrent.ConcurrentHashMap<Int,IntSize>()
                instrumentation.runOnMainSync{
                    activity.setContent{
                        NexusAdaptiveGallery(aspects.indices.toList(),3,{},Modifier.fillMaxSize(),
                            keyOf={"mixed:"+it},initialRatio={aspects[it]}){index,modifier,_->
                            Box(modifier.background(if(index%2==0)ComposeColor.Red else ComposeColor.Blue)
                                .onGloballyPositioned{cells[index]=it.size})
                        }
                    }
                }
                val mixedUntil=SystemClock.elapsedRealtime()+5000L
                while(!(0..3).all{cells.containsKey(it)}&&SystemClock.elapsedRealtime()<mixedUntil)Thread.sleep(100)
                check((0..3).all{cells.containsKey(it)}){"Mixed artwork rows never rendered"}
                for(index in 0..3){
                    val bounds=cells.getValue(index)
                    check(bounds.width>=90&&bounds.height>=90){"Artwork cell became tiny: "+bounds}
                    check(kotlin.math.abs(bounds.width.toFloat()/bounds.height-aspects[index])<.035f){"Artwork ratio distorted: "+index+" "+bounds}
                }
                check(cells.getValue(3).width>cells.getValue(0).width*2){"Landscape did not receive proportionate width"}
                status("MIXED_ARTWORK_LAYOUT_OK rendered portrait and landscape cell bounds "+cells)
            }finally{instrumentation.runOnMainSync{activity.finish()};instrumentation.waitForIdleSync();poster.recycle()}
        }finally{instrumentation.runOnMainSync{if(!activity.isFinishing)activity.finish()}}
    }

    private fun imageGestures(instrumentation:Instrumentation,status:(String)->Unit){
        val context=instrumentation.targetContext
        val image=NexusRegistry(context).search("Original image fixture.png",10).single{it.displayName=="Original image fixture.png"}
        val activity=instrumentation.startActivitySync(Intent(context,NexusImageViewerActivity::class.java)
            .setDataAndType(NexusLibraryProvider.uriFor(context,image.sha256),image.mime)
            .putExtra("title",image.displayName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        fun colorFraction(blue:Boolean=false):Double{
            val frame=Bitmap.createBitmap(72,128,Bitmap.Config.ARGB_8888)
            val latch=CountDownLatch(1)
            val result=AtomicInteger(-1)
            try{
                instrumentation.runOnMainSync{
                    PixelCopy.request(activity.window,frame,{result.set(it);latch.countDown()},Handler(Looper.getMainLooper()))
                }
                if(!latch.await(2,TimeUnit.SECONDS)||result.get()!=PixelCopy.SUCCESS)return 0.0
                val pixels=IntArray(72*128)
                frame.getPixels(pixels,0,72,0,0,72,128)
                return pixels.count{if(blue)Color.blue(it)>140&&Color.green(it)<85&&Color.red(it)<85
                    else Color.red(it)>140&&Color.green(it)<85&&Color.blue(it)<85}.toDouble()/pixels.size
            }finally{if(latch.count==0L)frame.recycle()}
        }
        try{
            var fitted=0.0
            val deadline=SystemClock.elapsedRealtime()+15000
            while(fitted<0.015&&SystemClock.elapsedRealtime()<deadline){
                fitted=colorFraction()
                if(fitted<0.015)Thread.sleep(150)
            }
            check(fitted>=0.015){"Original viewer did not paint the image"}
            val center=FloatArray(3)
            instrumentation.runOnMainSync{
                val view=activity.window.decorView
                val origin=IntArray(2);view.getLocationOnScreen(origin)
                center[0]=origin[0]+view.width/2f;center[1]=origin[1]+view.height/2f
                center[2]=minOf(view.width,view.height).toFloat()
            }
            val down=SystemClock.uptimeMillis()
            fun event(action:Int,positions:FloatArray){
                val props=Array(positions.size){i->MotionEvent.PointerProperties().apply{id=i;toolType=MotionEvent.TOOL_TYPE_FINGER}}
                val coords=Array(positions.size){i->MotionEvent.PointerCoords().apply{x=center[0]+positions[i];y=center[1];pressure=1f;size=0.1f}}
                val motion=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,positions.size,props,coords,0,0,1f,1f,0,0,InputDevice.SOURCE_TOUCHSCREEN,0)
                try{instrumentation.sendPointerSync(motion)}finally{motion.recycle()}
                Thread.sleep(35)
            }
            val start=center[2]*0.065f
            event(MotionEvent.ACTION_DOWN,floatArrayOf(-start))
            event(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),floatArrayOf(-start,start))
            for(step in 1..12){
                val spread=start*(1f+step*0.24f)
                event(MotionEvent.ACTION_MOVE,floatArrayOf(-spread,spread))
            }
            val spread=start*(1f+12*0.24f)
            event(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),floatArrayOf(-spread,spread))
            event(MotionEvent.ACTION_UP,floatArrayOf(-spread))
            var enlarged=0.0
            val zoomDeadline=SystemClock.elapsedRealtime()+7000
            while(enlarged<fitted*1.6&&SystemClock.elapsedRealtime()<zoomDeadline){enlarged=colorFraction();Thread.sleep(120)}
            check(enlarged>=fitted*1.6){"Real pinch gesture did not enlarge original: fitted=$fitted zoomed=$enlarged"}
            val blueBefore=colorFraction(true)
            repeat(3){
                val distance=center[2]*.32f
                event(MotionEvent.ACTION_DOWN,floatArrayOf(distance))
                for(step in 1..10)event(MotionEvent.ACTION_MOVE,floatArrayOf(distance*(1f-step*.2f)))
                event(MotionEvent.ACTION_UP,floatArrayOf(-distance))
            }
            var blueAfter=0.0
            val panDeadline=SystemClock.elapsedRealtime()+5000
            while(blueAfter<blueBefore+.04&&SystemClock.elapsedRealtime()<panDeadline){blueAfter=colorFraction(true);Thread.sleep(120)}
            check(blueAfter>=blueBefore+.04){"One-finger pan did not reveal the original blue region"}
            fun doubleTap(){
                repeat(2){
                    val startTap=SystemClock.uptimeMillis()
                    val press=MotionEvent.obtain(startTap,startTap,MotionEvent.ACTION_DOWN,center[0],center[1],0)
                    try{instrumentation.sendPointerSync(press)}finally{press.recycle()}
                    Thread.sleep(35)
                    val release=MotionEvent.obtain(startTap,SystemClock.uptimeMillis(),MotionEvent.ACTION_UP,center[0],center[1],0)
                    try{instrumentation.sendPointerSync(release)}finally{release.recycle()}
                    Thread.sleep(75)
                }
            }
            doubleTap()
            var reset=Double.MAX_VALUE
            val resetDeadline=SystemClock.elapsedRealtime()+5000
            while(reset>fitted*1.35&&SystemClock.elapsedRealtime()<resetDeadline){reset=colorFraction();Thread.sleep(120)}
            check(reset in fitted*.75..fitted*1.35){"Double tap did not restore fitted image and pan"}
            doubleTap()
            var doubled=0.0
            val doubleDeadline=SystemClock.elapsedRealtime()+5000
            while(doubled<fitted*1.6&&SystemClock.elapsedRealtime()<doubleDeadline){doubled=colorFraction();Thread.sleep(120)}
            check(doubled>=fitted*1.6){"Double tap did not zoom the original"}
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            val backDeadline=SystemClock.elapsedRealtime()+5000
            var finished=false
            while(!finished&&SystemClock.elapsedRealtime()<backDeadline){
                instrumentation.runOnMainSync{finished=activity.isFinishing||activity.isDestroyed}
                Thread.sleep(100)
            }
            check(finished){"Back failed to exit original viewer"}
            status("NEXUS_IMAGE_GESTURES_OK real pinch, double-tap zoom/reset, original-region pan pixels and Back verified")
        }finally{instrumentation.runOnMainSync{if(!activity.isFinishing)activity.finish()}}
    }

    private fun xAcquisitionAuthorization(instrumentation:Instrumentation,status:(String)->Unit){
        val context=instrumentation.targetContext
        val handle="nx"+java.util.UUID.randomUUID().toString().replace("-","").take(10)
        val source="https://x.com/"+handle
        val prefs=context.getSharedPreferences("asterion_x_live",0)
        val prefix="https://pbs.twimg.com/media/"+handle
        XPhotoQueue(context).use{queue->
            check(queue.addSource(source))
            try{
                check(queue.addPhoto(source,"1",prefix+"live.jpg",1))
                check(queue.addPhoto(source,"2",prefix+"history.jpg",2))
                check(queue.addPhoto(source,"3",prefix+"legacy.jpg",0))
                prefs.edit().putBoolean(source,false).commit()
                // Live-only and unclassified work must not run under a historical authorization.
                val history=checkNotNull(queue.next(source,true))
                check(history.photo==prefix+"history.jpg")
                queue.change(history.id,"running")
                queue.change(history.id,"paused")
                queue.markPublicationPending(history.id,"content://fixture/paused","fixture-scope")
                check(queue.recent().first{it.id==history.id}.state=="paused")
                queue.setMode(source,"backfill_enabled",false)
                check(queue.next(source,true)==null)
                prefs.edit().putBoolean(source,true).commit()
                val live=checkNotNull(queue.next(source,true))
                check(live.photo==prefix+"live.jpg")
                queue.change(live.id,"paused")
                check(queue.next(source,true)==null)
                // Rediscovery assigns real provenance without duplicating an existing row.
                check(!queue.addPhoto(source,"3",prefix+"legacy.jpg",1))
                val rediscovered=checkNotNull(queue.next(source,true))
                check(rediscovered.photo==prefix+"legacy.jpg")
                queue.setEnabled(source,false)
                check(queue.next(source,true)==null)
                check(!queue.sourceAllowsTransfer(source,true,rediscovered.id))
                queue.change(rediscovered.id,"running")
                var submitted=false
                val uri="content://fixture/late-authorization"
                check(runCatching{queue.commitPublication(rediscovered.id,uri,"fixture-scope",true){submitted=true}}.isFailure)
                check(!submitted){"Disabled source registered a late publication"}
                queue.setEnabled(source,true)
                queue.commitPublication(rediscovered.id,uri,"fixture-scope",true){submitted=true}
                check(submitted&&queue.publicationAllowed(uri,"fixture-scope"))
                queue.setMode(source,"live_enabled",false)
                check(!queue.publicationAllowed(uri,"fixture-scope"))
                queue.setMode(source,"live_enabled",true)
                check(queue.publicationAllowed(uri,"fixture-scope"))
                queue.change(rediscovered.id,"paused")
                check(!queue.publicationAllowed(uri,"fixture-scope"))
            }finally{
                queue.removeSource(source)
                prefs.edit().remove(source).commit()
            }
        }
        status("X_ACQUISITION_AUTHORIZATION_OK live/backfill isolation, legacy rediscovery, pause and source disable verified")
    }

    private fun highQualityPreview(status:(String)->Unit){
        val original=Bitmap.createBitmap(2000,1000,Bitmap.Config.ARGB_8888)
        val output=java.io.ByteArrayOutputStream()
        try{
            original.eraseColor(Color.rgb(123,45,213))
            check(original.compress(Bitmap.CompressFormat.PNG,100,output))
        }finally{original.recycle()}
        val preview=output.toByteArray().inputStream().use{
            com.openlocal.office.core.FgRounderOriginalPreviews.decodePreview(it)
        }
        try{
            check(preview.width==1440&&preview.height==720){"Preview lost detail through power-of-two sampling"}
            val pixel=preview.getPixel(720,360)
            check(kotlin.math.abs(Color.red(pixel)-123)<=1&&
                kotlin.math.abs(Color.green(pixel)-45)<=1&&kotlin.math.abs(Color.blue(pixel)-213)<=1)
        }finally{preview.recycle()}
        status("HIGH_QUALITY_PREVIEW_OK exact 1440x720 target and full-color pixels verified")
    }

    private fun publicationLedgerIsolation(instrumentation:Instrumentation,status:(String)->Unit){
        val context=instrumentation.targetContext
        val registry=NexusRegistry(context)
        val a=java.util.UUID.randomUUID().toString()
        val b=java.util.UUID.randomUUID().toString()
        val id=java.util.UUID.randomUUID().toString()
        val pixels=Bitmap.createBitmap(2,2,Bitmap.Config.ARGB_8888)
        val output=java.io.ByteArrayOutputStream()
        try{
            val random=java.util.Random()
            for(y in 0..1)for(x in 0..1)pixels.setPixel(x,y,random.nextInt() or 0xff000000.toInt())
            check(pixels.compress(Bitmap.CompressFormat.PNG,100,output))
        }finally{pixels.recycle()}
        val bytes=output.toByteArray()
        val name=id+".png"
        val first=registry.ingestForPublication(bytes.inputStream(),name,"image/png","downloader/x",a,"fixture:a:"+id,bytes.size.toLong(),null)
        val second=registry.ingestForPublication(bytes.inputStream(),name,"image/png","downloader/x",b,"fixture:b:"+id,bytes.size.toLong(),null)
        check(first.sha256==second.sha256)
        check(registry.findSourceFileScoped("downloader/x",name,a).accountKey==a)
        check(registry.findSourceFileScoped("downloader/x",name,b).accountKey==b)
        check(registry.recordedPublicationAccounts(first.sha256)==setOf(a,b))
        registry.ingestForPublication(bytes.inputStream(),name,"image/png","downloader/kuroha",a,"fixture:pixiv-a:"+id,bytes.size.toLong(),null)
        registry.ingestForPublication(bytes.inputStream(),name,"image/png","downloader/kuroha",b,"fixture:pixiv-b:"+id,bytes.size.toLong(),null)
        NduCloudQueue(context).use{queue->
            val uri=NexusLibraryProvider.uriFor(context,first.sha256)
            try{
            queue.enqueueScoped("x",name,uri,a)
            queue.enqueueScoped("x",name,uri,b)
            queue.enqueueScoped("kuroha",name,uri,a)
            val job=queue.nextBatchScoped(a,250,false).first{it.uri==uri.toString()&&it.category=="x"}
            check(queue.pinDestination(job,"/X")=="/X")
            val md5=java.security.MessageDigest.getInstance("MD5").digest(bytes).joinToString(""){"%02x".format(it.toInt()and 255)}
            check(runCatching{queue.completed(job,NduRemoteReceipt("/Wrong/"+name,bytes.size.toLong(),123,"bad",System.currentTimeMillis()))}.isFailure)
            queue.completed(job,NduRemoteReceipt("/X/"+name,bytes.size.toLong(),123,md5,System.currentTimeMillis(),readbackSha256=first.sha256,readbackAt=System.currentTimeMillis()))
            check(queue.receiptForPublication(uri.toString(),a,"x",name)!=null)
            check(queue.receiptForPublication(uri.toString(),a,"kuroha",name)==null)
            check(queue.receiptForPublication(uri.toString(),b,"x",name)==null)
            // Same content/account/name, independent destination obligation.
            queue.writableDatabase.execSQL("INSERT INTO jobs(category,name,content_uri,account_scope,destination_folder,obligation_key) VALUES(?,?,?,?,?,?)",
                arrayOf("x",name,uri.toString(),a,"/Other",java.util.UUID.randomUUID().toString()))
            check(queue.receiptForPublication(uri.toString(),a,"x",name)==null)
            val other=queue.nextBatchScoped(a,250,false).first{it.uri==uri.toString()&&it.destination=="/Other"}
            check(runCatching{queue.completed(other,NduRemoteReceipt("/X/"+name,bytes.size.toLong(),123,md5,System.currentTimeMillis(),readbackSha256=first.sha256,readbackAt=System.currentTimeMillis()))}.isFailure)
            queue.completed(other,NduRemoteReceipt("/Other/"+name,bytes.size.toLong(),124,md5,System.currentTimeMillis(),readbackSha256=first.sha256,readbackAt=System.currentTimeMillis()))
            check(queue.receiptForPublication(uri.toString(),a,"x",name)!=null)
            AppDb(context).use{db->
                try{
                    db.upsertWork(id,"fixture-creator",name,"DONE",1)
                    db.markPageSaved(id,0,name)
                    db.setWorkState(id,"DONE",bookmarkedMarked=true)
                    val pixivA=queue.nextBatchScoped(a,250,false).first{it.uri==uri.toString()&&it.category=="kuroha"}
                    queue.pinDestination(pixivA,"/Art/Artworks")
                    queue.completed(pixivA,NduRemoteReceipt("/Art/Artworks/"+name,bytes.size.toLong(),125,md5,System.currentTimeMillis(),readbackSha256=first.sha256,readbackAt=System.currentTimeMillis()))
                    queue.enqueueScoped("kuroha",name,uri,b)
                    check(FileStore.workPublicationVerified(context,db,id,a))
                    check(!FileStore.workPublicationVerified(context,db,id,b))
                    // A second account's incomplete sync must not erase the
                    // first account's verified saved label or owner bookmark.
                    db.markPagePending(id,0,name)
                    db.setWorkState(id,"PUBLICATION_PENDING")
                    check(!db.isWorkDoneAndBookmarked(id)&&!db.isPageSaved(id,0))
                    check(FileStore.workPublicationVerified(context,db,id,a))
                    check(!FileStore.workPublicationVerified(context,db,id,b))
                    val pixivB=queue.nextBatchScoped(b,250,false).first{it.uri==uri.toString()&&it.category=="kuroha"}
                    queue.pinDestination(pixivB,"/Art/Artworks")
                    queue.completed(pixivB,NduRemoteReceipt("/Art/Artworks/"+name,bytes.size.toLong(),126,md5,System.currentTimeMillis(),readbackSha256=first.sha256,readbackAt=System.currentTimeMillis()))
                    check(FileStore.workPublicationVerified(context,db,id,b))
                    check(db.isWorkBookmarked(id)&&!db.isPageSaved(id,0)&&!db.isWorkDoneAndBookmarked(id))
                    db.upsertWork(id,"fixture-creator",name,"PUBLICATION_PENDING",2)
                    check(!FileStore.workPublicationVerified(context,db,id,a)){"Missing required page was credited"}
                }finally{
                    db.writableDatabase.delete("pages","illust_id=?",arrayOf(id))
                    db.writableDatabase.delete("works","illust_id=?",arrayOf(id))
                }
            }
            }finally{
            // Fixture rows have no real remote media. Do not retain false receipts.
            queue.writableDatabase.delete("jobs","content_uri=? AND account_scope IN (?,?)",arrayOf(uri.toString(),a,b))
            }
        }
        status("PUBLICATION_LEDGER_ISOLATION_OK scoped hash/destination obligations / A-B-A saved status / bookmark history / required pages")
    }

    fun run(instrumentation:Instrumentation,status:(String)->Unit){
        NexusPlaybackQueueSimulation.run(instrumentation,status)
        publicationLedgerIsolation(instrumentation,status)
        highQualityPreview(status)
        NexusPreviewSimulation.run(instrumentation,status)
        NexusContinuationSimulation.run(instrumentation,status)
        NexusArtworkCatalogSimulation.run(instrumentation,status)
        xAcquisitionAuthorization(instrumentation,status)
        val frame=NexusNavigationFrame("Library","Images","test query",true,"account-a",true)
        check(NexusNavigationFrame.decode(frame.encode())==frame){"Navigation state lost on restoration"}
        comicReader(instrumentation,status)
        originalImage(instrumentation,status)
        imageGestures(instrumentation,status)
        integratedGalleryPresentation(instrumentation,status)
        val context=instrumentation.targetContext
        val registry=NexusRegistry(context)
        fun ingest(name:String,mime:String):NexusRegistry.Item =
            instrumentation.context.assets.open("nexus-fixtures/"+name).use{input->
                registry.ingest(input,name,mime,"ci-media-fixture","emulator","fixture:"+name,-1,null)
            }
        val a=ingest("clip-a.mp4","video/mp4")
        val b=ingest("clip-b.mp4","video/mp4")
        check(registry.searchDevicePage(" clip a ",0,10,"Videos").any{it.sha256==a.sha256})
        check(registry.searchDevicePage("clip a",0,10,"Images").isEmpty())
        status("DEVICE_FILENAME_SEARCH_OK")
        val episodeA=ingest("clip-a-assembly.mp4","video/mp4")
        val episodeB=ingest("clip-b-assembly.mp4","video/mp4")
        val stages=mutableListOf<Pair<String,Int>>()
        val order=NexusAssemblyRequest("CI episode assembly",listOf(episodeA.sha256,episodeB.sha256),
            locations=listOf(episodeA.locationId,episodeB.locationId))
        val assembled=NexusEpisodeAssembly.assemble(context,order.title,order.ids,{stage,episode,total,_ ->
            check(total==2)
            stages.add(stage to episode)
        },order.ids.zip(order.locations).toMap(),null)
        check(registry.verifyOriginal(assembled) && registry.verifyOriginal(episodeA) && registry.verifyOriginal(episodeB))
        check(stages.containsAll(listOf("checking" to 1,"checking" to 2,"assembling" to 1,
            "assembling" to 2,"verifying" to 2,"saving" to 2)))
        check(registry.related(assembled.sha256,10).map{it.sha256}.toSet()==setOf(episodeA.sha256,episodeB.sha256))
        val work=androidx.work.WorkManager.getInstance(context)
        val job=NexusEpisodeAssemblyWorker.submit(context,order,java.util.UUID.randomUUID(),true)
        val assemblyDeadline=SystemClock.elapsedRealtime()+45_000L
        var finished:androidx.work.WorkInfo?=null
        while(finished==null && SystemClock.elapsedRealtime()<assemblyDeadline){
            finished=work.getWorkInfoById(job).get(5,TimeUnit.SECONDS)?.takeIf{it.state.isFinished}
            if(finished==null)Thread.sleep(150)
        }
        check(finished!=null && finished.state==androidx.work.WorkInfo.State.SUCCEEDED &&
            finished.outputData.getString("original")==assembled.sha256){"Assembly worker finished as $finished"}
        val delivered=NexusEpisodeOutput.resolve(registry,finished)
        check(delivered.locationId==assembled.locationId)
        val data=finished.outputData
        val review=NexusEpisodeJoinReview.read(context,requireNotNull(data.getString("assembly_journal")),
            false,delivered,order,requireNotNull(data.getLongArray("source_locations")).toList(),
            data.getString("join_binding"))
        check(review.clips.map{it.sha}.distinct()==order.ids && order.ids.map{review.originals[it]?.locationId}==order.locations)
        check(review.output.locationId==assembled.locationId)
        status("EPISODE_ASSEMBLY_ORIGINAL_AND_PROGRESS_OK")
        registry.notePlaybackProgress(a.sha256, 750L, 2000L)
        check(registry.recentContinuation(true, 4).any { row ->
            row.uri() == NexusLibraryProvider.uriFor(context, a.sha256) && row.position() == 750L
        }) { "Registered video did not appear in playback continuation" }
        val firstScope = "9ef4f787-09a1-418e-9ef7-7824db860865"
        val secondScope = "139b932f-e8a9-4dda-9405-29a3eebd0038"
        val cloud = FgTeraboxDocumentsProvider.uriForAccount(firstScope, "/clip.mp4", 4096L)
        val other = FgTeraboxDocumentsProvider.uriForAccount(secondScope, "/clip.mp4", 4096L)
        registry.noteCloudProgress(cloud,"video/mp4","Clip.mp4","clip-v1",true,1250L,2000L)
        check(registry.cloudPlaybackPosition(cloud,"clip-v1")==1250L)
        check(registry.cloudPlaybackPosition(cloud,"different-object")==-1L)
        check(registry.cloudPlaybackPosition(other,"clip-v1")==-1L)
        check(registry.recentContinuation(true, 4).none { it.uri() == cloud || it.uri() == other })
        registry.noteCloudProgress(cloud,"video/mp4","Clip.mp4","clip-v2",true,0L,2000L)
        check(registry.cloudPlaybackPosition(cloud,"clip-v1")==-1L)
        status("PLAYBACK_CONTINUATION_OK verified registered offset, version replacement and scoped isolation")
        NexusVideoInputs.begin(context)
        try{
            val clips=listOf(NexusVideoExport.Clip(a.sha256,250,1750),NexusVideoExport.Clip(b.sha256,0,1500))
            val profile=NexusVideoExport.Profile(640,360,1_000_000,false,false,true)
            val item=NexusVideoExport.export(context,"CI media montage",clips,profile,AtomicBoolean(false)){ }
            check(registry.verifyOriginal(item)&&registry.verifyOriginal(a)&&registry.verifyOriginal(b))
            check(registry.search("CI media montage",10).any{it.sha256==item.sha256})
            check(registry.related(item.sha256,10).map{it.sha256}.toSet()==setOf(a.sha256,b.sha256)){"Export provenance missing"}
            val again=NexusVideoExport.export(context,"CI media montage",clips,profile,AtomicBoolean(false)){ }
            check(again.sha256==item.sha256){"Repeated export changed the output identity"}
            status("MEDIA_EXPORT_OK "+item.sha256+"; two real decoded and transcoded sources")
        }finally{NexusVideoInputs.end(context)}
        val model=ingest("textured-animation.glb","model/gltf-binary")
        val uri=NexusLibraryProvider.uriFor(context,model.sha256)
        val activity=instrumentation.startActivitySync(Intent(context,NexusGltfActivity::class.java)
            .setDataAndType(uri,"model/gltf-binary").putExtra("title",model.displayName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try{
            var surface:SurfaceView?=null
            var animated=false
            val deadline=android.os.SystemClock.elapsedRealtime()+45000
            while(android.os.SystemClock.elapsedRealtime()<deadline&&!animated){
                instrumentation.runOnMainSync{
                    val views=descendants(activity.window.decorView).toList()
                    surface=views.filterIsInstance<SurfaceView>().firstOrNull()
                    animated=views.filterIsInstance<TextView>().any{it.text.toString().contains("1 animation clips")}
                }
                if(!animated)Thread.sleep(250)
            }
            check(animated&&surface!=null){"Animated model did not reach rendered status"}
            // Inspect the native renderer surface itself, never a placeholder,
            // metadata text, or the activity background. PixelCopy waits for
            // real SurfaceView swapchain pixels and preserves strict RGB checks.
            fun capture(view:SurfaceView):Bitmap?{
                if(view.width<=0||view.height<=0||!view.holder.surface.isValid)return null
                val result=AtomicInteger(-1)
                val latch=CountDownLatch(1)
                val frame=Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888)
                return try {
                    PixelCopy.request(view,frame,{
                        result.set(it)
                        latch.countDown()
                    },Handler(Looper.getMainLooper()))
                    if(latch.await(5,TimeUnit.SECONDS)&&result.get()==PixelCopy.SUCCESS)
                        frame else {frame.recycle();null}
                }catch(error:Exception){frame.recycle();null}
            }
            var verified=false
            var lastBins=0
            var lastChannels=listOf(0,0,0)
            var lastFirstPixel=0
            var lastModelLabel=""
            var lastTextureDimensions=""
            val renderDeadline=android.os.SystemClock.elapsedRealtime()+90000
            while(!verified&&android.os.SystemClock.elapsedRealtime()<renderDeadline){
                Thread.sleep(1000)
                var bitmap:Bitmap?=null
                instrumentation.runOnMainSync{
                    val view=surface!!
                    lastTextureDimensions=view.width.toString()+"x"+view.height+
                        " available="+view.holder.surface.isValid
                    lastModelLabel=descendants(activity.window.decorView)
                        .filterIsInstance<TextView>()
                        .map{it.text.toString()}
                        .firstOrNull{it.contains("Model")||it.contains("Rendering stopped")}.orEmpty()
                    if(view.holder.surface.isValid&&view.width>0&&view.height>0)
                        bitmap=null // acquire from the real SurfaceView below
                }
                bitmap=capture(surface!!)
                bitmap?.let{frame->
                    try{
                        val pixels=IntArray(128*128);frame.getPixels(pixels,0,128,0,0,128,128)
                        lastFirstPixel=pixels.firstOrNull()?:0
                        lastBins=pixels.map{it and 0x00f0f0f0}.distinct().size
                        // The original fixture deliberately contains red, green,
                        // blue and yellow texels. Require all three primary color
                        // families so a uniform sky or loading layer cannot pass.
                        val counts=IntArray(3)
                        for(pixel in pixels){
                            val r=pixel ushr 16 and 255
                            val g=pixel ushr 8 and 255
                            val b=pixel and 255
                            if(r>g+18&&r>b+18)counts[0]++
                            if(g>r+18&&g>b+18)counts[1]++
                            if(b>r+18&&b>g+18)counts[2]++
                        }
                        lastChannels=counts.toList()
                        verified=lastBins>=3&&counts.all{it>=12}
                    }finally{frame.recycle()}
                }
            }
            var windowCopy="not requested"
            if(!verified){
                val evidence=java.io.File(context.filesDir,"nexus-gltf-evidence").apply{mkdirs()}
                capture(surface!!)?.let { frame ->
                    try{java.io.File(evidence,"native-surface.png").outputStream().use{
                        check(frame.compress(Bitmap.CompressFormat.PNG,100,it)){"Surface diagnostic PNG failed"}
                    }}finally{frame.recycle()}
                }
                val rect=Rect()
                instrumentation.runOnMainSync{
                    val view=surface!!
                    val offset=IntArray(2)
                    view.getLocationInWindow(offset)
                    rect.set(offset[0],offset[1],offset[0]+view.width,offset[1]+view.height)
                }
                if(rect.width()>0&&rect.height()>0){
                    val image=Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888)
                    try{
                        val latch=CountDownLatch(1)
                        var resultCode=-1
                        PixelCopy.request(activity.window,rect,image,{
                            resultCode=it
                            latch.countDown()
                        },Handler(Looper.getMainLooper()))
                        val finished=latch.await(8,TimeUnit.SECONDS)
                        val pixels=IntArray(128*128)
                        if(finished&&resultCode==PixelCopy.SUCCESS){
                            java.io.File(evidence,"composited-window.png").outputStream().use{
                                check(image.compress(Bitmap.CompressFormat.PNG,100,it)){"Window diagnostic PNG failed"}
                            }
                            image.getPixels(pixels,0,128,0,0,128,128)
                            val sample=pixels.firstOrNull()?:0
                            windowCopy="code="+resultCode+
                                " first="+Integer.toHexString(sample)+
                                " bins="+pixels.map{it and 0x00f0f0f0}.distinct().size
                        }else windowCopy="timeout="+!finished+" result="+resultCode
                    }catch(error:Exception){
                        windowCopy="error="+error.javaClass.simpleName+
                            " "+error.message.orEmpty().take(80)
                    }finally{image.recycle()}
                }
            }
            check(verified){"Rendered texture missing: bins="+lastBins+
                " primary pixels="+lastChannels+
                " first ARGB="+Integer.toHexString(lastFirstPixel)+
                " surface="+lastTextureDimensions+
                " label="+lastModelLabel+
                " windowPixelCopy="+windowCopy}
            fun seekFrame(position:Int){
                instrumentation.runOnMainSync{
                    val views=descendants(activity.window.decorView).toList()
                    val pause=views.filterIsInstance<Button>().firstOrNull{it.text.toString()=="Pause"}
                    pause?.performClick()
                    val slider=views.filterIsInstance<SeekBar>().single{it.contentDescription=="Animation position"}
                    if(slider.progress!=position){
                        check(slider.performAccessibilityAction(
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                            Bundle().apply{putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,position.toFloat())}
                        )){"Animation seek did not accept the requested position"}
                    }
                }
            }
            fun framePixels():IntArray?{
                val frame=capture(surface!!)?:return null
                return try {
                    IntArray(128*128).also{frame.getPixels(it,0,128,0,0,128,128)}
                }finally{frame.recycle()}
            }
            seekFrame(100)
            Thread.sleep(2500)
            val first=framePixels()?:error("First paused animation frame unavailable")
            seekFrame(500)
            val motionDeadline=android.os.SystemClock.elapsedRealtime()+30000
            var moved=false
            while(!moved&&android.os.SystemClock.elapsedRealtime()<motionDeadline){
                Thread.sleep(1000)
                val second=framePixels()?:continue
                val changed=first.indices.count{idx->
                    val a=first[idx];val b=second[idx]
                    val ar=a ushr 16 and 255;val ag=a ushr 8 and 255;val ab=a and 255
                    val br=b ushr 16 and 255;val bg=b ushr 8 and 255;val bb=b and 255
                    kotlin.math.abs(ar-br)+kotlin.math.abs(ag-bg)+kotlin.math.abs(ab-bb)>55
                }
                moved=changed>=40&&second.map{it and 0x00f0f0f0}.distinct().size>=3
            }
            check(moved){"Seeking animation did not change actual rendered pixels"}
            status("GLTF_RENDER_OK textured model, verified RGB texture pixels and real animation seek motion")
        }finally{instrumentation.runOnMainSync{activity.finish()}}
    }
}
