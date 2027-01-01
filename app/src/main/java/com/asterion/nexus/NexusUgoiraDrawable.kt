package com.asterion.nexus

import android.content.Context
import android.graphics.*
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.JsonReader
import androidx.compose.ui.unit.IntSize
import com.openlocal.office.core.FgRounderOriginalPreviews
import com.openlocal.office.core.SeekableZip
import java.io.*
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.Executors
import kotlin.math.*

/** Plays the actual retained Pixiv package: exact nested original ZIP,
 * publisher frame names and delays. Not a slideshow of archive order. */
internal class NexusUgoiraDrawable private constructor(
    private val cache:File,private val innerLease:FgRounderOriginalPreviews.OriginalSourceLease,
    private val pipe:ParcelFileDescriptor,private val zip:SeekableZip,private val indexFile:File,
    private val frames:List<Frame>,private val viewport:IntSize,private val authorized:()->Unit
):Drawable(),Animatable,Closeable,NexusTimedAnimation{
    private data class Frame(val name:String,val delay:Long)
    private data class Manifest(val bytes:Long,val sha:String,val frames:List<Frame>)
    companion object{
        fun supports(name:String)=name.endsWith(".ugoira.zip",true)||name.endsWith(".ugoira",true)
        fun supports(name:String,mime:String)=supports(name)||mime.equals("image/x-ugoira",true)
        /** A prepared tile uses the very same verified archive and publisher
         * frame roster as ordinary playback, never ImageDecoder on a ZIP or
         * a server-provided thumbnail. The returned bitmap owns its pixels. */
        fun preview(context:Context,uri:android.net.Uri):Bitmap{
            var owned:Bitmap?=null
            try{return NexusOriginalImage.decode(context,uri,IntSize(1920,1920),ugoiraExpected=true).use{decoded->
                decoded.withSource{
                    val animation=decoded.drawable as? NexusUgoiraDrawable?:throw IOException("Original Ugoira frame unavailable")
                    animation.firstFrame().also{owned=it}
                }
            }}catch(e:Throwable){owned?.recycle();throw e}
        }
        private fun manifest(input:InputStream):Manifest{
            var schema="";var extent=-1L;var sha="";val frames=ArrayList<Frame>();val names=hashSetOf<String>()
            JsonReader(input.reader(Charsets.UTF_8)).use{r->
                r.beginObject()
                while(r.hasNext())when(r.nextName()){
                    "schema"->schema=r.nextString()
                    "originalBytes"->extent=r.nextLong()
                    "originalSha256"->sha=r.nextString()
                    "frames"->{r.beginArray();while(r.hasNext()){
                        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Ugoira manifest interrupted")
                        var name="";var delay=0L
                        r.beginObject();while(r.hasNext())when(r.nextName()){
                            "file"->name=r.nextString();"delay"->delay=r.nextLong();else->r.skipValue()
                        };r.endObject()
                        require(name.matches(Regex("[A-Za-z0-9_.-]+"))&&name !in setOf(".","..")&&names.add(name)&&delay>0){
                            "Invalid publisher frame name or delay"}
                        frames.add(Frame(name,delay))
                    };r.endArray()}
                    else->r.skipValue()
                };r.endObject()
                require(r.peek()==android.util.JsonToken.END_DOCUMENT)
                // Force the underlying verified ZIP member to reach EOF.
                while(input.read()!=-1){}
            }
            require(schema=="nexus.pixiv-ugoira/1"&&extent>0&&sha.matches(Regex("[0-9a-f]{64}"))&&frames.isNotEmpty()){
                "The archive does not contain an exact retained Ugoira timing manifest"}
            return Manifest(extent,sha,frames)
        }
        fun open(context:Context,outerFd:ParcelFileDescriptor,viewport:IntSize,authorized:()->Unit):NexusUgoiraDrawable{
            var lease:FgRounderOriginalPreviews.OriginalSourceLease?=null
            var handle:ParcelFileDescriptor?=null;var indexed:SeekableZip?=null;var directory:File?=null
            try{
                authorized()
                val timing=outerFd.use{descriptor->
                    SeekableZip.modelPackage(descriptor).use{outer->
                        val files=outer.entries().toList()
                        require(files.size==2&&files.map{it.name}.toSet()==setOf("timing.json","original.zip"))
                        val meta=checkNotNull(outer.getEntry("timing.json"))
                        val plan=outer.verifiedMember(meta).use{manifest(it)}
                        val original=checkNotNull(outer.getEntry("original.zip"))
                        require(original.size==plan.bytes){"Ugoira original extent differs"}
                        val hash=MessageDigest.getInstance("SHA-256")
                        lease=DigestInputStream(outer.verifiedMember(original),hash).use{
                            FgRounderOriginalPreviews.stageSelectedOriginal(context,it,plan.bytes)
                        }
                        val observed=hash.digest().joinToString(""){"%02x".format(it.toInt()and 255)}
                        require(observed==plan.sha){"Nested Ugoira original checksum differs"}
                        plan
                    }
                }
                val innerFd=checkNotNull(lease).readDescriptor().also{handle=it}
                val index=File.createTempFile("ugoira-index-",".sqlite",context.cacheDir).also{directory=it}
                val archive=SeekableZip(innerFd,index).also{indexed=it}
                require(archive.fileCount()==timing.frames.size.toLong()&&archive.imageCount()==timing.frames.size.toLong()){
                    "Ugoira original frame roster differs"}
                timing.frames.forEach{frame->
                    val entry=archive.getEntry(frame.name)
                    require(entry!=null&&!entry.isDirectory&&entry.size>0&&entry.crc>=0){"A timed frame is missing"}
                }
                authorized()
                return NexusUgoiraDrawable(context.cacheDir,checkNotNull(lease),innerFd,archive,index,timing.frames,viewport,authorized)
            }catch(t:Throwable){
                runCatching{indexed?.close()};runCatching{handle?.close()};directory?.delete();runCatching{lease?.close()};throw t
            }
        }
    }
    private val main=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var width=0;private var height=0
    private var current:Bitmap?=null
    private var position=0;private var running=false;@Volatile private var loading=false
    private var failed=false
    @Volatile private var closed=false
    private var remaining=frames.first().delay;private var target=0L
    private var pending:Bitmap?=null;private var pendingIndex=0
    private var generation=0L
    private val frameEnds=LongArray(frames.size).also{ends->
        var total=0L;frames.forEachIndexed{i,frame->total=Math.addExact(total,frame.delay);ends[i]=total}
    }
    private val tick=Runnable{present()}
    init{current=decode(0)}
    private fun decode(at:Int):Bitmap{
        authorized()
        val entry=checkNotNull(zip.getEntry(frames[at].name));val temporary=File.createTempFile("ugoira-frame-",".image",cache)
        try{
            zip.verifiedMember(entry).use{input->temporary.outputStream().use{output->
                val buffer=ByteArray(128*1024)
                while(true){
                    if(closed||Thread.currentThread().isInterrupted)throw InterruptedIOException()
                    val n=input.read(buffer);if(n<0)break;if(n>0)output.write(buffer,0,n)
                }
            }}
            val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeFile(temporary.path,bounds)
            require(bounds.outWidth>0&&bounds.outHeight>0){"Invalid Ugoira frame"}
            if(width==0){width=bounds.outWidth;height=bounds.outHeight}
            require(width==bounds.outWidth&&height==bounds.outHeight){"Ugoira frame dimensions differ"}
            val area=NexusDecodeBudget.pixels(false,false)
            val factor=maxOf(1.0,sqrt(width.toDouble()*height/max(1.0,area)))
            var sample=1
            while(sample<factor&&sample<=Int.MAX_VALUE/2)sample*=2
            val bitmap=checkNotNull(BitmapFactory.decodeFile(temporary.path,BitmapFactory.Options().apply{
                inSampleSize=sample;inScaled=false;inPreferredConfig=Bitmap.Config.ARGB_8888
            }))
            authorized()
            // Keep detail up to the device presentation bounds. The source
            // archive itself remains immutable, exact and unrecompressed.
            val ratio=minOf(1.0,viewport.width.toDouble()/bitmap.width,viewport.height.toDouble()/bitmap.height)
            if(ratio>=1.0)return bitmap
            val scaled=Bitmap.createScaledBitmap(bitmap,max(1,(bitmap.width*ratio).roundToInt()),max(1,(bitmap.height*ratio).roundToInt()),true)
            if(scaled!==bitmap)bitmap.recycle()
            return scaled
        }finally{temporary.delete()}
    }
    /** The replacement gate consumes every exact nested frame member
     * through the same provider-independent archive as ordinary playback.
     * The constructor already reopened the first actual native image;
     * complete CRC-checked extent plus publisher roster closes the rest. */
    internal fun verifyCompletePublisherMembers(stop:()->Boolean){
        val block=ByteArray(128*1024)
        for(frame in frames){
            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Ugoira proof paused")
            authorized()
            val entry=checkNotNull(zip.getEntry(frame.name))
            var bytes=0L;val prefix=ByteArray(512);var used=0
            zip.verifiedMember(entry).use{input->
                while(true){
                    if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Ugoira proof paused")
                    val n=input.read(block);if(n<0)break
                    if(n>0){
                        bytes=Math.addExact(bytes,n.toLong())
                        if(used<prefix.size){val m=minOf(n,prefix.size-used);block.copyInto(prefix,used,0,m);used+=m}
                    }
                }
            }
            check(bytes==entry.size&&com.azrael.galleryflow.OriginalPayloadVerifier.detectedMime(prefix.copyOf(used),bytes)?.startsWith("image/")==true){"Invalid retained Ugoira frame"}
        }
        authorized()
    }
    fun firstFrame():Bitmap=checkNotNull(current?.copy(Bitmap.Config.ARGB_8888,false))
    override fun draw(canvas:Canvas){
        current?.let{if(!it.isRecycled)canvas.drawBitmap(it,null,bounds,paint)}
        if(failed){val p=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.WHITE;textSize=max(12f,bounds.width()/22f);textAlign=Paint.Align.CENTER}
            canvas.drawText("Animation interrupted",bounds.exactCenterX(),bounds.exactCenterY(),p)}
    }
    override fun getIntrinsicWidth()=width
    override fun getIntrinsicHeight()=height
    override fun getOpacity()=PixelFormat.TRANSLUCENT
    override fun setAlpha(value:Int){paint.alpha=value;invalidateSelf()}
    override fun setColorFilter(value:ColorFilter?){paint.colorFilter=value;invalidateSelf()}
    override fun isRunning()=running
    override fun animationEnded()=false // Publisher animation is cyclic.
    override fun animationFailed()=failed
    override fun animationWaiting()=running&&loading&&pending==null
    override fun durationMillis()=frameEnds.last()
    override fun positionMillis():Long{
        val first=if(position==0)0L else frameEnds[position-1]
        return first+(frames[position].delay-(if(running)max(0L,target-SystemClock.uptimeMillis())else remaining))
            .coerceIn(0L,frames[position].delay)
    }
    override fun seekable()=true
    override fun replayAnimation(){seekAnimation(0L)}
    override fun seekAnimation(millis:Long){
        if(closed||failed)return
        val at=millis.coerceIn(0,durationMillis()-1)
        var low=0;var high=frameEnds.lastIndex
        while(low<high){val mid=(low+high) ushr 1;if(frameEnds[mid]<=at)low=mid+1 else high=mid}
        val selected=low;val until=frameEnds[selected]-at
        val request=++generation
        main.removeCallbacks(tick);pending?.recycle();pending=null;loading=true
        // Independent, verified original frames may be decoded directly at a
        // requested timestamp. The last displayed frame stays visible during
        // retrieval. Stale prefetch/seek callbacks cannot move the playhead.
        worker.execute{
            try{
                val frame=decode(selected)
                main.post{
                    if(closed||request!=generation){frame.recycle();return@post}
                    loading=false;current?.recycle();current=frame;position=selected
                    remaining=until;target=SystemClock.uptimeMillis()+remaining
                    invalidateSelf();arm()
                }
            }catch(_:Exception){main.post{if(request==generation&&!closed){loading=false;running=false;failed=true;invalidateSelf()}}}
            catch(_:OutOfMemoryError){main.post{if(request==generation&&!closed){loading=false;running=false;failed=true;invalidateSelf()}}}
        }
    }

    private fun arm(){
        if(!running||closed)return
        if(pending!=null){main.removeCallbacks(tick);main.postDelayed(tick,max(0L,target-SystemClock.uptimeMillis()))}
        else if(!loading)prefetch()
    }
    override fun start(){
        if(closed||running||failed)return
        running=true;target=SystemClock.uptimeMillis()+remaining;arm()
    }
    override fun stop(){if(!running)return;running=false;remaining=max(0L,target-SystemClock.uptimeMillis());main.removeCallbacks(tick)}
    private fun present(){
        if(closed||!running)return
        val frame=pending?:return
        pending=null;current?.recycle();current=frame;position=pendingIndex;invalidateSelf()
        remaining=frames[position].delay;target=SystemClock.uptimeMillis()+remaining;arm()
    }
    private fun prefetch(){
        if(closed||loading||pending!=null)return
        val next=(position+1)%frames.size;loading=true;val request=generation
        worker.execute{
            try{
                val frame=decode(next)
                main.post{
                    if(closed||request!=generation){frame.recycle();return@post}
                    loading=false;pending=frame;pendingIndex=next;arm()
                }
            }catch(_:Exception){main.post{if(request==generation&&!closed){loading=false;running=false;failed=true;invalidateSelf()}}}
            catch(_:OutOfMemoryError){main.post{if(request==generation&&!closed){loading=false;running=false;failed=true;invalidateSelf()}}}
        }
    }
    private fun release(){try{zip.close()}finally{try{pipe.close()}finally{try{innerLease.close()}finally{indexFile.delete()}}}}
    override fun close(){
        if(closed)return;closed=true;main.removeCallbacks(tick)
        if(!loading){val old=current;val queued=pending;current=null;pending=null;main.post{old?.recycle();queued?.recycle()};worker.shutdown();release()}
        else{
            main.post{running=false;current?.recycle();current=null;pending?.recycle();pending=null}
            worker.execute{release()};worker.shutdown()
        }
    }
}
