package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorSpace
import android.graphics.Rect
import android.net.Uri
import android.os.CancellationSignal
import android.system.Os
import android.system.OsConstants
import com.asterion.nexus.NexusCreatorLessonSet.Problem
import com.asterion.nexus.NexusCreatorPersonalLesson.Point
import com.asterion.nexus.NexusCreatorPersonalLesson.Recipe
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Owner-chosen, local, seekable originals only. Do not use preview pixels
 * for teaching, load an entire movie/song or keep an excluded source URI. */
internal object NexusCreatorPersonalSource {
    private val p=NexusCorpusProtocol
    private val lesson=NexusCreatorPersonalLesson
    class Frame(val width:Int,val height:Int,val preview:Bitmap)
    data class SoundGuide(val positions:Int,val suggestedMs:Long?)
    data class Recording(val rate:Int,val frames:Long,val offset:Long,val guide:SoundGuide?=null) {
        val lastMs get() = frames*1000/rate-32
    }
    class Overview(val documents:List<Uri>,val roots:List<String>,val held:String,val frames:List<Frame>,
                   val recording:Recording)
    class Details(val frames:List<IntArray>,val samples:ByteArray) {
        fun matches(other:Details)=frames.size==other.frames.size &&
            frames.indices.all { frames[it].contentEquals(other.frames[it]) } && samples.contentEquals(other.samples)
    }

    private inline fun <T> read(c:Context, uri:Uri, signal:CancellationSignal, retained:Boolean,
                                use:(FileDescriptor,Long)->T):T {
        requireLocal(c,uri,retained)
        signal.throwIfCanceled()
        val file=c.contentResolver.openFileDescriptor(uri,"r",signal)
            ?:throw Problem("This original cannot be opened. Select it in local device storage.")
        return file.use {
            val fd=it.fileDescriptor
            val size=Os.fstat(fd)
            if(!OsConstants.S_ISREG(size.st_mode) || size.st_size<=0)
                throw Problem("Use non-empty local originals, not a stream or online location.")
            val value=use(fd,size.st_size)
            signal.throwIfCanceled()
            val after=Os.fstat(fd)
            if(size.st_size!=after.st_size || size.st_mtime!=after.st_mtime || size.st_ctime!=after.st_ctime)
                throw Problem("An original changed during review. Choose it again.")
            requireLocal(c,uri,retained)
            value
        }
    }
    private fun requireLocal(c:Context,uri:Uri,retained:Boolean) {
        if(!NexusCreatorWriting.local(c,uri) || retained && !NexusRetainedRead.has(c,uri))
            throw Problem("Choose readable originals in local phone storage. Restore the original file permission to resume.")
    }

    private fun part(fd:FileDescriptor,at:Long,size:Int):ByteArray {
        require(at>=0 && size in 1..32768)
        val bytes=ByteArray(size)
        var done=0
        while(done<size) {
            val n=Os.pread(fd,bytes,done,size-done,at+done)
            require(n>0)
            done+=n
        }
        return bytes
    }

    private fun digest(fd:FileDescriptor,extent:Long,signal:CancellationSignal):String {
        val sha=MessageDigest.getInstance("SHA-256")
        val b=ByteArray(128*1024)
        var start=0L
        while(start<extent) {
            signal.throwIfCanceled()
            val n=Os.pread(fd,b,0,minOf(extent-start,b.size.toLong()).toInt(),start)
            require(n>0)
            sha.update(b,0,n)
            start+=n
        }
        require(Os.pread(fd,b,0,1,extent)==0)
        return p.hex(sha.digest())
    }

    private fun check(c:Context,uri:Uri,expected:String,signal:CancellationSignal,retained:Boolean) {
        val actual=read(c,uri,signal,retained){fd,size->digest(fd,size,signal)}
        if(expected!=actual)throw Problem("This is no longer the approved original. Choose the exact file again.")
    }

    /** Only the hash of an independently reserved original crosses this
     * boundary. No decoder, retained read or filename is involved. */
    fun reserve(c:Context,uri:Uri,signal:CancellationSignal):String =
        read(c,uri,signal,false){fd,size->digest(fd,size,signal)}

    private fun options()=BitmapFactory.Options().apply {
        inScaled=false
        inSampleSize=1
        inPreferredConfig=Bitmap.Config.ARGB_8888
        inPreferredColorSpace=ColorSpace.get(ColorSpace.Named.SRGB)
    }

    private fun still(fd:FileDescriptor,size:Long,signal:CancellationSignal):Frame {
        val bounds=options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFileDescriptor(fd,null,bounds)
        val w=bounds.outWidth
        val h=bounds.outHeight
        if(bounds.outMimeType !in setOf("image/png","image/jpeg") || w<8 || h<8 ||
            w.toLong()*h>Int.MAX_VALUE/4L) throw Problem("Choose separate PNG or JPEG frame images at least 8 × 8 pixels.")
        if(bounds.outMimeType=="image/png"){
            var at=8L
            while(true){
                signal.throwIfCanceled()
                require(at<=size-12)
                val header=ByteBuffer.wrap(part(fd,at,8))
                val length=header.int
                require(length>=0 && length<=size-at-12)
                when(header.int) {
                    0x6163544c -> throw Problem("Choose individual still frames, not an animated PNG.")
                    0x49444154 -> break
                }
                at+=12L+length
            }
        }
        val config=options().apply { while(maxOf(w,h)/inSampleSize>640)inSampleSize*=2 }
        Os.lseek(fd,0L,OsConstants.SEEK_SET)
        val preview=BitmapFactory.decodeFileDescriptor(fd,null,config) ?:throw Problem("This frame could not be opened.")
        require(preview.width in 1..768 && preview.height in 1..768)
        return Frame(w,h,preview)
    }

    /** Validate the entire RIFF layout, including optional metadata chunks.
     * There must be one uncompressed stereo data section and one clock. */
    private fun wave(fd:FileDescriptor,extent:Long,signal:CancellationSignal):Recording {
        fun bad():Nothing=throw Problem("Choose a stereo 16-bit PCM WAV with at least 32 ms of audio.")
        if(extent !in 44L..0x100000007L)bad()
        val riff=ByteBuffer.wrap(part(fd,0,12)).order(ByteOrder.LITTLE_ENDIAN)
        if(riff.int!=0x46464952 || (riff.int.toLong() and 0xffffffffL)+8L!=extent || riff.int!=0x45564157)bad()
        var at=12L
        var rate=0
        var recording:Recording?=null
        while(at<extent) {
            signal.throwIfCanceled()
            if(extent-at<8)bad()
            val header=ByteBuffer.wrap(part(fd,at,8)).order(ByteOrder.LITTLE_ENDIAN)
            val id=header.int
            val n=header.int.toLong() and 0xffffffffL
            at+=8
            if(n>extent-at)bad()
            when(id) {
                0x20746d66 -> {
                    if(rate!=0 || n !in setOf(16L,18L))bad()
                    val fmt=ByteBuffer.wrap(part(fd,at,n.toInt())).order(ByteOrder.LITTLE_ENDIAN)
                    if(fmt.short.toInt()!=1 || fmt.short.toInt()!=2)bad()
                    rate=fmt.int
                    if(rate !in 8000..192000 || fmt.int!=rate*4 || fmt.short.toInt()!=4 ||
                        fmt.short.toInt()!=16 || n==18L && fmt.short.toInt()!=0)bad()
                }
                0x61746164 -> {
                    if(recording!=null || rate==0 || n%4!=0L)bad()
                    recording=Recording(rate,n/4,at)
                }
            }
            at+=n+n%2
        }
        if(at!=extent)bad()
        return recording?.takeIf { it.lastMs>=0 } ?:bad()
    }

    /** Integrate actual stereo sample intervals on the exact 8 kHz study
     * clock. At 8 kHz this is a bit-exact PCM16 projection. At other rates
     * each output owns exactly its 125 µs bin, including the two fractional
     * edges. Do not extend, repeat, normalize or synthesize any recording. */
    internal fun projectPcm(pcm:ByteArray,rate:Int,startPhase:Int):ByteArray {
        require(rate in 8000..192000 && startPhase in 0..7999)
        val required=(startPhase+256*rate+7999)/8000
        require(pcm.size==required*4)
        val input=ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        val out=ByteBuffer.allocate(2*256*4).order(ByteOrder.LITTLE_ENDIAN)
        for(channel in 0..1)for(index in 0 until 256) {
            var at=startPhase+index*rate
            val until=at+rate
            var total=0L
            while(at<until) {
                val frame=at/8000
                val end=minOf(until,(frame+1)*8000)
                total+=input.getShort(4*frame+channel*2).toLong()*(end-at)
                at=end
            }
            out.putFloat((total/(32768.0*rate)).toFloat())
        }
        return out.array()
    }

    private fun excerpt(fd:FileDescriptor,wave:Recording,startMs:Long):ByteArray {
        require(startMs in 0..wave.lastMs)
        val clock=startMs*wave.rate*8L
        val first=clock/8000
        val phase=(clock%8000).toInt()
        val count=(phase+256*wave.rate+7999)/8000
        require(first+count<=wave.frames)
        return projectPcm(part(fd,wave.offset+first*4,count*4),wave.rate,phase)
    }

    /** A bounded seek guide, not a transcription or an assertion about
     * unsampled sound. Use the actual 8 kHz study projection, including the
     * final complete interval. Retain no audio here. Observation and signing
     * independently reopen the selected interval against the full hash. */
    internal fun guide(lastMs:Long,excerpt:(Long)->ByteArray):SoundGuide {
        require(lastMs in 0..134217727L)
        val positions=minOf(128L,1L+(lastMs+31L)/32L).toInt()
        var best=0.0
        var suggested:Long?=null
        for(i in 0 until positions){
            val at=if(positions==1)0L else lastMs*i/(positions-1)
            val sample=excerpt(at)
            require(sample.size==NexusCreatorIntake.bytes(1))
            val values=ByteBuffer.wrap(sample).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            var energy=0.0
            while(values.hasRemaining()){
                val value=values.get().toDouble()
                require(value in -1.0..1.0)
                energy+=value*value
            }
            if(energy>best){ best=energy;suggested=at }
        }
        return SoundGuide(positions,suggested)
    }

    fun preview(c:Context,documents:List<Uri>,held:String,signal:CancellationSignal):Overview {
        require(documents.size==lesson.COUNT && documents.distinct()==documents && p.sha.matches(held))
        val hashes=documents.map { uri -> read(c,uri,signal,false){fd,size->digest(fd,size,signal)} }
        if(held in hashes || hashes.distinct()!=hashes)
            throw Problem("Choose four different frames, a recording and a separate reserve. Copies cannot replace them.")
        NexusVisualLessonVault.enforceBoundaries(c,hashes.toSet(),setOf(held),signal)
        NexusCreatorPersonalVault.enforceBoundaries(c,hashes.toSet(),setOf(held),signal)
        val frames=documents.take(4).mapIndexed { i,uri ->
            val frame=read(c,uri,signal,false){fd,size->still(fd,size,signal)}
            check(c,uri,hashes[i],signal,false)
            frame
        }
        if(frames.any { it.width!=frames.first().width || it.height!=frames.first().height })
            throw Problem("Choose four consecutive frames at the same dimensions.")
        val audio=read(c,documents.last(),signal,false){fd,size->
            val recording=wave(fd,size,signal)
            val suggestion=guide(recording.lastMs){at->
                signal.throwIfCanceled()
                excerpt(fd,recording,at)
            }
            if(recording.lastMs==0L && suggestion.suggestedMs==null)
                throw Problem("The only complete sound interval is silent. Choose another recording.")
            recording.copy(guide=suggestion)
        }
        check(c,documents.last(),hashes.last(),signal,false)
        return Overview(documents.toList(),hashes,held,frames,audio)
    }

    @Suppress("DEPRECATION")
    private fun crop(fd:FileDescriptor,r:Recipe,point:Point):IntArray {
        val reader=checkNotNull(BitmapRegionDecoder.newInstance(fd,false))
        return try {
            require(reader.width==r.width && reader.height==r.height)
            val x=(point.x-4).coerceIn(0,r.width-8)
            val y=(point.y-4).coerceIn(0,r.height-8)
            val image=checkNotNull(reader.decodeRegion(Rect(x,y,x+8,y+8),options().apply { inPremultiplied=false }))
            try {
                require(image.width==8 && image.height==8)
                IntArray(64).also { pixels ->
                    image.getPixels(pixels,0,8,0,0,8,8)
                    if(pixels.any { it ushr 24 !=255 })throw Problem("Mark an opaque area in each frame.")
                }
            } finally { image.recycle() }
        } finally { reader.recycle() }
    }

    fun observe(c:Context,documents:List<Uri>,r:Recipe,retained:Boolean,signal:CancellationSignal):Details {
        require(documents.size==lesson.COUNT && documents.map { p.digest(it.toString()) }==r.addresses)
        val frames=documents.take(4).mapIndexed { i,uri ->
            read(c,uri,signal,retained){fd,size->
                if(digest(fd,size,signal)!=r.roots[i])throw Problem("A selected frame has changed.")
                crop(fd,r,r.points[i])
            }
        }
        val samples=read(c,documents.last(),signal,retained){fd,size->
            if(digest(fd,size,signal)!=r.roots.last())throw Problem("The recording has changed.")
            val wave=wave(fd,size,signal)
            require(wave.rate==r.rate)
            excerpt(fd,wave,r.audioMs)
        }
        if(samples.all { it==0.toByte() })throw Problem("That sound interval is silent. Choose another point in the recording.")
        signal.throwIfCanceled()
        return Details(frames,samples)
    }
}
