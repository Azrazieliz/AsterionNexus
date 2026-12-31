package com.asterion.nexus

import android.graphics.*
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.compose.ui.unit.IntSize
import java.io.*
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import java.util.zip.CRC32
import kotlin.math.*

/** Ordinary animated PNG playback, including partial frames, SOURCE/OVER,
 * BACKGROUND/PREVIOUS disposal, excluded default poster and finite loops.
 * The selected descriptor stays owned for the viewing session; one frame
 * is rewrapped and decoded at a time, never an animation-sized raster list. */
internal class NexusApngDrawable private constructor(
    private val source:ParcelFileDescriptor.AutoCloseInputStream,
    private val cache:File,private val model:Model,viewport:IntSize,
    private val authorized:()->Unit
):Drawable(),Animatable,Closeable,NexusTimedAnimation{
    private data class Chunk(val type:String,val length:Int,val data:Long,val crc:Long)
    private data class Frame(val w:Int,val h:Int,val x:Int,val y:Int,val numerator:Int,val denominator:Int,
                             val dispose:Int,val blend:Int,val data:MutableList<Chunk> = ArrayList())
    private data class Model(val width:Int,val height:Int,val ihdr:ByteArray,val shared:List<Chunk>,val frames:List<Frame>,val plays:Long)
    companion object{
        private val signature=byteArrayOf(-119,80,78,71,13,10,26,10)
        private val sharedTypes=setOf("PLTE","tRNS","gAMA","cHRM","sRGB","iCCP","sBIT","pHYs","bKGD")
        private val end="IEND".toByteArray(Charsets.US_ASCII)
        private fun bytes(file:FileChannel,at:Long,n:Int):ByteArray{
            require(at>=0&&n>=0);val data=ByteArray(n);val buffer=ByteBuffer.wrap(data)
            var cursor=at
            while(buffer.hasRemaining()){
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Animation open interrupted")
                val read=file.read(buffer,cursor);if(read<=0)throw EOFException("Incomplete PNG chunk")
                cursor+=read
            }
            return data
        }
        private fun unsigned(bytes:ByteArray)=ByteBuffer.wrap(bytes).int.toLong() and 0xffffffffL
        private fun crc(file:FileChannel,chunk:Chunk):ByteArray{
            val data=bytes(file,chunk.data,chunk.length)
            val check=CRC32();check.update(chunk.type.toByteArray(Charsets.US_ASCII));check.update(data)
            require(check.value==chunk.crc){"PNG control checksum differs"}
            return data
        }
        private fun parse(file:FileChannel):Model?{
            val size=file.size()
            if(size<8||!bytes(file,0,8).contentEquals(signature))return null
            var at=8L;var header:ByteArray?=null;var width=0;var height=0
            var total=0L;var plays=0L;var sequence=0L;var seenIdat=false;var ended=false
            val shared=ArrayList<Chunk>();val frames=ArrayList<Frame>()
            while(at+12<=size){
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Animation open interrupted")
                val raw=bytes(file,at,8);val length=unsigned(raw.copyOfRange(0,4))
                val type=raw.copyOfRange(4,8).toString(Charsets.US_ASCII)
                require(length<=Int.MAX_VALUE&&length<=size-at-12){"Invalid PNG chunk extent"}
                val data=at+8;val chunk=Chunk(type,length.toInt(),data,unsigned(bytes(file,data+length,4)))
                at=data+length+4
                when(type){
                    "IHDR"->{require(header==null&&length==13L);header=crc(file,chunk);val b=ByteBuffer.wrap(header)
                        width=b.int;height=b.int;require(width>0&&height>0)}
                    "acTL"->{require(header!=null&&total==0L&&!seenIdat&&length==8L);val b=ByteBuffer.wrap(crc(file,chunk))
                        total=b.int.toLong() and 0xffffffffL;plays=b.int.toLong() and 0xffffffffL
                        require(total in 1..Int.MAX_VALUE.toLong()){"Animation frame address space differs"}}
                    "fcTL"->{require(total>0&&length==26L&&frames.size.toLong()<total)
                        require(frames.lastOrNull()?.data?.isNotEmpty()!=false)
                        val b=ByteBuffer.wrap(crc(file,chunk));require((b.int.toLong() and 0xffffffffL)==sequence++)
                        val w=b.int;val h=b.int;val x=b.int;val y=b.int
                        val num=b.short.toInt() and 0xffff;val den=(b.short.toInt() and 0xffff).let{if(it==0)100 else it}
                        val dispose=b.get().toInt() and 255;val blend=b.get().toInt() and 255
                        require(w>0&&h>0&&x>=0&&y>=0&&x.toLong()+w<=width&&y.toLong()+h<=height&&dispose in 0..2&&blend in 0..1)
                        if(frames.isEmpty()&&!seenIdat)require(w==width&&h==height&&x==0&&y==0)
                        frames.add(Frame(w,h,x,y,num,den,if(frames.isEmpty()&&dispose==2)1 else dispose,blend))}
                    "IDAT"->{if(total==0L)return null;seenIdat=true
                        if(frames.isNotEmpty()){
                            require(frames.size==1&&frames[0].data.all{it.type=="IDAT"})
                            frames[0].data.add(chunk)
                        }}
                    "fdAT"->{require(total>0&&seenIdat&&frames.isNotEmpty()&&length>=4)
                        require(unsigned(bytes(file,data,4))==sequence++)
                        require(frames.last().data.all{it.type=="fdAT"})
                        frames.last().data.add(chunk)}
                    "IEND"->{if(total==0L)return null;require(length==0L);crc(file,chunk)
                        require(at==size&&frames.size.toLong()==total&&frames.all{it.data.isNotEmpty()}){"Incomplete APNG frame roster"};ended=true;break}
                    else->{if(!seenIdat&&type in sharedTypes)shared.add(chunk)
                        else if(type.firstOrNull()?.isUpperCase()==true&&type!="PLTE")throw IOException("Unsupported critical PNG chunk")}
                }
            }
            if(total==0L)return null
            require(ended&&header!=null){"Incomplete APNG source"}
            return Model(width,height,checkNotNull(header),shared,frames,plays)
        }
        /** Returns null only for an ordinary static/non-PNG source; once
         * acTL is present, an incomplete animation is an error, not a poster. */
        fun open(descriptor:ParcelFileDescriptor,cache:File,viewport:IntSize,authorized:()->Unit):NexusApngDrawable?{
            val reader=ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            try{
                authorized()
                val model=parse(reader.channel)?:run{reader.close();return null}
                return NexusApngDrawable(reader,cache,model,viewport,authorized)
            }catch(t:Throwable){reader.close();throw t}
        }
    }
    private val file=source.channel
    private val main=Handler(Looper.getMainLooper())
    private val work=Executors.newSingleThreadExecutor()
    private val drawPaint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val compositePaint=Paint(Paint.FILTER_BITMAP_FLAG)
    private val clear=Paint().apply{xfermode=PorterDuffXfermode(PorterDuff.Mode.CLEAR)}
    private val sample:Int
    private val canvasBitmap:Bitmap
    private val canvas:Canvas
    private var previous:Bitmap?=null
    private var current:Bitmap?=null
    private var index=0;private var completed=0L
    @Volatile private var closed=false
    private var running=false;private var loading=false
    private var nextAt=0L;private var waiting=0L
    private var pending:Bitmap?=null
    private var pendingIndex=0
    private var pendingFinish=false
    private var failure=false
    private val tick=Runnable{present()}
    init{
        val area=NexusDecodeBudget.pixels(true,false)
        val factor=maxOf(1.0,model.width.toDouble()/max(1,viewport.width),
            model.height.toDouble()/max(1,viewport.height),sqrt(model.width.toDouble()*model.height/max(1.0,area)))
        var scale=1
        while(scale<factor&&scale<=Int.MAX_VALUE/2)scale*=2
        sample=scale
        canvasBitmap=Bitmap.createBitmap(max(1,ceil(model.width.toDouble()/sample).toInt()),
            max(1,ceil(model.height.toDouble()/sample).toInt()),Bitmap.Config.ARGB_8888)
        canvas=Canvas(canvasBitmap)
        current=compose(0,true)
        waiting=delay(model.frames[0])
    }
    private fun delay(frame:Frame)=max(1L,(frame.numerator.toDouble()*1000.0/frame.denominator).roundToLong())
    private fun rect(frame:Frame)=RectF(frame.x.toFloat()/sample,frame.y.toFloat()/sample,
        (frame.x+frame.w).toFloat()/sample,(frame.y+frame.h).toFloat()/sample)
    private fun writeChunk(out:DataOutputStream,type:String,data:ByteArray){
        val tag=type.toByteArray(Charsets.US_ASCII);val crc=CRC32();crc.update(tag);crc.update(data)
        out.writeInt(data.size);out.write(tag);out.write(data);out.writeInt(crc.value.toInt())
    }
    private fun copyChunk(out:DataOutputStream,chunk:Chunk,asIdat:Boolean=false){
        val tag=chunk.type.toByteArray(Charsets.US_ASCII);val original=CRC32();original.update(tag)
        val newTag=if(asIdat)"IDAT".toByteArray(Charsets.US_ASCII) else tag
        val target=CRC32();target.update(newTag)
        val skip=if(asIdat&&chunk.type=="fdAT")4 else 0
        out.writeInt(chunk.length-skip);out.write(newTag)
        var at=chunk.data;var remaining=chunk.length
        if(skip>0){val seq=bytes(file,at,skip);original.update(seq);at+=skip;remaining-=skip}
        while(remaining>0){
            if(closed||Thread.currentThread().isInterrupted)throw InterruptedIOException("Animation closed")
            val n=min(128*1024,remaining);val section=bytes(file,at,n)
            original.update(section);target.update(section);out.write(section);remaining-=n;at+=n
        }
        require(original.value==chunk.crc){"APNG frame checksum differs"}
        out.writeInt(target.value.toInt())
    }
    private fun decode(frame:Frame):Bitmap{
        val tmp=File.createTempFile("apng-frame-",".png",cache)
        try{
            DataOutputStream(BufferedOutputStream(FileOutputStream(tmp))).use{out->
                out.write(signature);val head=model.ihdr.copyOf();ByteBuffer.wrap(head).putInt(frame.w).putInt(frame.h)
                writeChunk(out,"IHDR",head);model.shared.forEach{copyChunk(out,it)}
                frame.data.forEach{copyChunk(out,it,true)};writeChunk(out,"IEND",byteArrayOf())
            }
            return checkNotNull(BitmapFactory.decodeFile(tmp.path,BitmapFactory.Options().apply{
                inSampleSize=sample;inScaled=false;inPreferredConfig=Bitmap.Config.ARGB_8888
            })){"APNG frame decoder unavailable"}
        }finally{tmp.delete()}
    }
    private fun compose(next:Int,reset:Boolean):Bitmap{
        authorized()
        if(reset){canvasBitmap.eraseColor(Color.TRANSPARENT);previous?.recycle();previous=null}
        else {
            val old=model.frames[index]
            when(old.dispose){
                1->canvas.drawRect(rect(old),clear)
                2->{val saved=checkNotNull(previous);canvasBitmap.eraseColor(Color.TRANSPARENT);canvas.drawBitmap(saved,0f,0f,null)}
            }
            previous?.recycle();previous=null
        }
        val frame=model.frames[next]
        if(frame.dispose==2)previous=canvasBitmap.copy(Bitmap.Config.ARGB_8888,false)
        if(frame.blend==0)canvas.drawRect(rect(frame),clear)
        val picture=decode(frame)
        try{canvas.drawBitmap(picture,null,rect(frame),compositePaint)}finally{picture.recycle()}
        authorized()
        return checkNotNull(canvasBitmap.copy(Bitmap.Config.ARGB_8888,false))
    }
    /** Dedicated, unopened-to-user instance; exercise the complete ordinary
     * compositor once, including frame disposal and blend. No frame list. */
    internal fun verifyCompleteEdition(expectedFrames:Long,expectedPlays:Long,stop:()->Boolean){
        require(!closed&&!running&&!loading&&index==0&&model.frames.size.toLong()==expectedFrames&&model.plays==expectedPlays)
        for(i in 1 until model.frames.size){
            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("APNG verification paused")
            compose(i,false).recycle()
            index=i
        }
    }
    override fun draw(c:Canvas){
        current?.let{if(!it.isRecycled)c.drawBitmap(it,null,bounds,drawPaint)}
        if(failure){
            val p=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.WHITE;textSize=max(12f,bounds.width()/22f);textAlign=Paint.Align.CENTER}
            c.drawText("Animation interrupted",bounds.exactCenterX(),bounds.exactCenterY(),p)
        }
    }
    override fun getIntrinsicWidth()=model.width
    override fun getIntrinsicHeight()=model.height
    override fun getOpacity()=PixelFormat.TRANSLUCENT
    override fun setAlpha(value:Int){drawPaint.alpha=value;invalidateSelf()}
    override fun setColorFilter(value:ColorFilter?){drawPaint.colorFilter=value;invalidateSelf()}
    override fun isRunning()=running
    override fun animationEnded()=model.plays>0&&completed>=model.plays
    override fun animationFailed()=failure
    override fun animationWaiting()=running&&loading&&pending==null
    private val frameEnds by lazy{LongArray(model.frames.size).also{ends->
        var total=0L;model.frames.forEachIndexed{i,frame->total=Math.addExact(total,delay(frame));ends[i]=total}
    }}
    override fun durationMillis()=if(model.plays>0&&frameEnds.last()<=Long.MAX_VALUE/model.plays)frameEnds.last()*model.plays else frameEnds.last()
    override fun positionMillis():Long{
        val first=if(index==0)0L else frameEnds[index-1]
        if(animationEnded())return durationMillis()
        val prior=if(model.plays>0&&durationMillis()!=frameEnds.last())completed*frameEnds.last() else 0L
        return prior+first+(delay(model.frames[index])-(if(running)max(0L,nextAt-SystemClock.uptimeMillis())else waiting))
            .coerceIn(0L,delay(model.frames[index]))
    }
    override fun replayAnimation(){
        if(closed||!animationEnded()||loading||running||failure)return
        completed=0;pendingFinish=false;loading=true
        running=true
        work.execute{
            try{
                val frame=compose(0,true)
                main.post{
                    loading=false
                    if(closed){frame.recycle();return@post}
                    current?.recycle();current=frame;index=0
                    waiting=delay(model.frames[0]);nextAt=SystemClock.uptimeMillis()+waiting
                    invalidateSelf();arm()
                }
            }catch(_:Exception){main.post{loading=false;running=false;failure=true;invalidateSelf()}}
            catch(_:OutOfMemoryError){main.post{loading=false;running=false;failure=true;invalidateSelf()}}
        }
    }
    /** Decode ahead while the displayed frame's publisher delay elapses.
     * Slow devices may present a late frame, but do not add every decode
     * duration to a normally sustainable frame clock or skip an original. */
    private fun arm(){
        if(!running||closed)return
        if(pending!=null||pendingFinish){
            main.removeCallbacks(tick)
            main.postDelayed(tick,max(0L,nextAt-SystemClock.uptimeMillis()))
        }else if(!loading)prefetch()
    }
    override fun start(){
        if(closed||running||failure||(model.plays>0&&completed>=model.plays))return
        running=true;nextAt=SystemClock.uptimeMillis()+waiting;arm()
    }
    override fun stop(){
        if(!running)return
        running=false;waiting=max(0L,nextAt-SystemClock.uptimeMillis());main.removeCallbacks(tick)
    }
    private fun present(){
        if(closed||!running)return
        if(pendingFinish){pendingFinish=false;completed++;running=false;return}
        val frame=pending?:return
        val selected=pendingIndex
        pending=null
        current?.recycle();current=frame;index=selected;if(selected==0)completed++
        invalidateSelf()
        waiting=delay(model.frames[selected]);nextAt=SystemClock.uptimeMillis()+waiting
        arm()
    }
    private fun prefetch(){
        if(closed||loading||pending!=null||pendingFinish)return
        var next=index+1
        val reset=next>=model.frames.size
        if(reset){
            if(model.plays>0&&completed+1>=model.plays){pendingFinish=true;arm();return}
            next=0
        }
        val selected=next;loading=true
        work.execute{
            try{
                val frame=compose(selected,reset)
                main.post{
                    loading=false
                    if(closed){frame.recycle();return@post}
                    pending=frame;pendingIndex=selected;arm()
                }
            }catch(_:Exception){main.post{loading=false;running=false;failure=true;invalidateSelf()}}
            catch(_:OutOfMemoryError){main.post{loading=false;running=false;failure=true;invalidateSelf()}}
        }
    }
    override fun close(){
        if(closed)return;closed=true;main.removeCallbacks(tick)
        main.post{running=false;current?.recycle();current=null;pending?.recycle();pending=null}
        work.execute{try{previous?.recycle();canvasBitmap.recycle()}finally{source.close()}}
        work.shutdown()
    }
}
