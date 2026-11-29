package com.asterion.nexus

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import androidx.compose.ui.viewinterop.AndroidView
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Integrated original image viewer. Safe bounded decode, pinch/double-tap zoom,
 * native Back and responsive control targets. Original files are never altered.
 */
class NexusImageViewerActivity : ComponentActivity() {
    private var animation:AnimatedImageDrawable?=null
    override fun onStart(){super.onStart();animation?.start()}
    override fun onStop(){animation?.stop();super.onStop()}
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.statusBarColor=0xff0e1013.toInt()
        window.navigationBarColor=0xff0e1013.toInt()
        val source=intent.data
        if(source==null){finish();return}
        val title=intent.getStringExtra("title") ?: "Image"
        setContent{
            var reload by remember { mutableIntStateOf(0) }
            var failed by remember(source,reload){ mutableStateOf(false) }
            val animated=intent.type.equals("image/gif",true)||title.endsWith(".gif",true)
            val moving by produceState<AnimatedImageDrawable?>(null,source,reload){
                if(animated)value=withContext(Dispatchers.IO){
                    runCatching{
                        ImageDecoder.decodeDrawable(ImageDecoder.createSource(contentResolver,source)){decoder,info,_->
                            val w=info.size.width;val h=info.size.height
                            val ratio=minOf(1f,1920f/maxOf(w,h))
                            decoder.setTargetSize(maxOf(1,(w*ratio).toInt()),maxOf(1,(h*ratio).toInt()))
                        } as? AnimatedImageDrawable
                    }.getOrNull()
                }
            }
            DisposableEffect(moving){
                animation=moving
                moving?.repeatCount=AnimatedImageDrawable.REPEAT_INFINITE
                if(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))moving?.start()
                onDispose{moving?.stop();if(animation===moving)animation=null}
            }
            val bitmap by produceState<Bitmap?>(null,source,reload){
                value=withContext(Dispatchers.IO){
                    runCatching { boundedImage(source) }.getOrNull()
                }
                failed=value==null
            }
            var scale by remember(source,reload){ mutableFloatStateOf(1f) }
            var pan by remember(source,reload){ mutableStateOf(Offset.Zero) }
            Column(Modifier.fillMaxSize().background(NexusVisual.canvas)
                .systemBarsPadding()){
                Row(Modifier.fillMaxWidth().heightIn(min=56.dp)
                    .padding(horizontal=8.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    TextButton(onClick={finish()},
                        modifier=Modifier.heightIn(min=48.dp).widthIn(min=56.dp)){
                        Text("←",fontSize=24.sp,color=NexusVisual.silver)
                    }
                    Text(title,color=NexusVisual.text,fontSize=15.sp,
                        maxLines=1,overflow=TextOverflow.Ellipsis,
                        modifier=Modifier.weight(1f))
                    TextButton(onClick={NexusFileDetails.show(this@NexusImageViewerActivity,source,intent.type?:"image/*",title)}){
                        Text("Details",color=NexusVisual.silver,fontSize=12.sp)
                    }
                    Text((scale*100f).toInt().toString()+"%",
                        color=NexusVisual.muted,fontSize=12.sp,
                        modifier=Modifier.padding(horizontal=10.dp))
                }
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)
                    .clipToBounds().background(NexusVisual.imageBackdrop),
                    contentAlignment=Alignment.Center){
                    val boundsX=constraints.maxWidth.toFloat()
                    val boundsY=constraints.maxHeight.toFloat()
                    val transform=rememberTransformableState{zoomChange,panChange,_->
                        val next=(scale*zoomChange).coerceIn(1f,6f)
                        val limitX=((next-1f)*boundsX/2f).coerceAtLeast(0f)
                        val limitY=((next-1f)*boundsY/2f).coerceAtLeast(0f)
                        scale=next
                        pan=if(next<=1.01f)Offset.Zero else Offset(
                            (pan.x+panChange.x).coerceIn(-limitX,limitX),
                            (pan.y+panChange.y).coerceIn(-limitY,limitY))
                    }
                    when {
                        moving!=null->AndroidView(
                            factory={ctx->android.widget.ImageView(ctx).apply{scaleType=android.widget.ImageView.ScaleType.FIT_CENTER}},
                            update={it.setImageDrawable(moving)},
                            modifier=Modifier.fillMaxSize().graphicsLayer(scaleX=scale,scaleY=scale,translationX=pan.x,translationY=pan.y)
                                .transformable(transform).pointerInput(source){detectTapGestures(onDoubleTap={
                                    scale=if(scale>1.1f)1f else 2f;pan=Offset.Zero
                                })})
                        bitmap!=null->Image(
                            bitmap=bitmap!!.asImageBitmap(),
                            contentDescription=title,
                            contentScale=ContentScale.Fit,
                            modifier=Modifier.fillMaxSize()
                                .graphicsLayer(
                                    scaleX=scale,scaleY=scale,
                                    translationX=pan.x,translationY=pan.y)
                                .transformable(transform)
                                .pointerInput(source){
                                    detectTapGestures(onDoubleTap={
                                        scale=if(scale>1.1f)1f else 2f
                                        pan=Offset.Zero
                                    })
                                })
                        failed->Column(
                            horizontalAlignment=Alignment.CenterHorizontally){
                            Text("Image could not be decoded",
                                color=NexusVisual.text,fontSize=14.sp)
                            Spacer(Modifier.height(12.dp))
                            Button(onClick={reload++},
                                shape=RoundedCornerShape(12.dp)){
                                Text("Retry")
                            }
                        }
                        else->CircularProgressIndicator(color=NexusVisual.silver)
                    }
                }
            }
        }
    }

    private fun boundedImage(uri:Uri):Bitmap?{
        val direct=runCatching{decodeDescriptor(uri)}.getOrNull()
        if(direct!=null)return direct
        // The range proxy is not interchangeable with a sequential original stream.
        // Retry through the original account-bound reader, not the thumbnail URL.
        if(uri.authority!=com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY)return null
        val source=com.openlocal.office.core.FgTeraboxDocumentsProvider.scopedFile(uri)
        require(source.size in 1..128L*1024*1024){"Image exceeds safe temporary decoding budget"}
        val client=com.openlocal.office.core.FgTeraboxClient.forScope(this,source.scope)
        client.requireScope(source.scope)
        val temp=java.io.File.createTempFile("nexus-original-",".image",cacheDir)
        try{
            client.open(source.path).use{input->temp.outputStream().use{output->
                val buffer=ByteArray(65536);var count=0L
                while(true){
                    if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
                    val n=input.read(buffer);if(n<0)break;if(n==0)continue
                    count+=n;require(count<=source.size){"Cloud file length changed"};output.write(buffer,0,n)
                }
                require(count==source.size){"Incomplete cloud original"}
            }}
            client.requireScope(source.scope)
            val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeFile(temp.absolutePath,bounds)
            require(bounds.outWidth>0&&bounds.outHeight>0){"Original is not a supported image"}
            var sample=1
            while(bounds.outWidth/sample>4096||bounds.outHeight/sample>4096||
                (bounds.outWidth/sample).toLong()*(bounds.outHeight/sample)>12_000_000L)sample*=2
            return BitmapFactory.decodeFile(temp.absolutePath,BitmapFactory.Options().apply{inSampleSize=sample})
        }finally{temp.delete()}
    }

    private fun decodeDescriptor(uri:Uri):Bitmap?{
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        contentResolver.openFileDescriptor(uri,"r")?.use{
            BitmapFactory.decodeFileDescriptor(it.fileDescriptor,null,bounds)
        } ?: return null
        if(bounds.outWidth<=0||bounds.outHeight<=0)return null
        var sample=1
        while(bounds.outWidth/sample>3072||bounds.outHeight/sample>3072||
            (bounds.outWidth/sample).toLong()*(bounds.outHeight/sample)>10_000_000L){
            sample*=2
        }
        val decode=BitmapFactory.Options().apply{inSampleSize=sample}
        return contentResolver.openFileDescriptor(uri,"r")?.use{
            BitmapFactory.decodeFileDescriptor(it.fileDescriptor,null,decode)
        }
    }
}
