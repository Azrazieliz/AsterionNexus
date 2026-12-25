package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorSpace
import android.graphics.Rect
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID

/** An exact same-original, no-scale raster for native K06. Only one decode
 * tile is resident. The raw staging is app-private, disposable and never
 * part of the signed record; native checks its complete byte digest. */
internal class NexusOriginalMotionRasters private constructor(
    private val lease:NexusPortableStage.Lease,
    private val directory:File,private val ceiling:Long,private val signal:CancellationSignal
):Closeable{
    private var next=0
    private var total=0L
    private var extent:Pair<Int,Int>?=null
    override fun close(){lease.close()}
    fun witness():JSONObject=JSONObject().put("capsule",lease.directory.name).put("source",directory.name)

    @Suppress("DEPRECATION")
    fun append(original:File,sourceSha:String,preview:JSONObject):JSONObject{
        signal.throwIfCanceled()
        require(original.canonicalFile==original&&original.isFile&&NexusCorpusProtocol.sha.matches(sourceSha))
        require(preview.getString("sha256")==sourceSha)
        val frame=File(directory,"frame-$next.rgba")
        val decoder=checkNotNull(BitmapRegionDecoder.newInstance(original.path,false)){
            "This original does not support a full-resolution Motion read."
        }
        try{
            val w=decoder.width
            val h=decoder.height
            require(w==preview.getInt("width")&&h==preview.getInt("height")&&w>=12&&h>=12){
                "The full image must match the selected Motion frame."
            }
            val shape=w to h
            require(extent==null||extent==shape){"All frames must have the same original dimensions for this Motion study."}
            val bytes=Math.multiplyExact(Math.multiplyExact(w.toLong(),h.toLong()),4L)
            val limit=minOf(ceiling-total,NexusPhoneBudget.spendable(directory))
            require(bytes in 1..limit){"Not enough admitted storage or original reads for all Motion frames. No frames were skipped."}
            val heap=Runtime.getRuntime()
            val room=(heap.maxMemory()-(heap.totalMemory()-heap.freeMemory())).coerceAtLeast(0L)
            // Bound decoder/copy transit by current heap, not original
            // size. The tile is storage granularity, never a sampling grid.
            require(room>=128*1024){"Free memory to read the original Motion frame."}
            val tile=minOf(256,Math.sqrt((room/96L).toDouble()).toInt()).coerceAtLeast(16)
            val argb=IntArray(tile*tile)
            val raw=ByteArray(tile*4)
            val opts=BitmapFactory.Options().apply{
                inSampleSize=1;inScaled=false;inPremultiplied=false
                inPreferredConfig=Bitmap.Config.ARGB_8888
                inPreferredColorSpace=ColorSpace.get(ColorSpace.Named.SRGB)
            }
            require(frame.canonicalFile==frame&&frame.createNewFile())
            RandomAccessFile(frame,"rw").use{disk->
                var y=0
                while(y<h){
                    signal.throwIfCanceled()
                    var x=0
                    val bottom=minOf(y+tile,h)
                    while(x<w){
                        signal.throwIfCanceled()
                        val right=minOf(x+tile,w)
                        val tw=right-x
                        val th=bottom-y
                        val bitmap=checkNotNull(decoder.decodeRegion(Rect(x,y,right,bottom),opts)){"Couldn’t read this Motion frame."}
                        try{
                            require(bitmap.width==tw&&bitmap.height==th)
                            bitmap.getPixels(argb,0,tw,0,0,tw,th)
                            for(line in 0 until th){
                                signal.throwIfCanceled()
                                for(i in 0 until tw){
                                    val p=argb[line*tw+i]
                                    raw[4*i]=(p ushr 16).toByte();raw[4*i+1]=(p ushr 8).toByte()
                                    raw[4*i+2]=p.toByte();raw[4*i+3]=(p ushr 24).toByte()
                                }
                                disk.seek(4L*((y+line)*w.toLong()+x))
                                disk.write(raw,0,tw*4)
                            }
                        }finally{bitmap.recycle()}
                        x=right
                    }
                    y=bottom
                }
                require(disk.length()==bytes)
                signal.throwIfCanceled();disk.fd.sync()
            }
            val digest=MessageDigest.getInstance("SHA-256")
            frame.inputStream().use{input->
                var seen=0L
                val block=ByteArray(32768)
                while(true){
                    signal.throwIfCanceled()
                    val n=input.read(block)
                    if(n<0)break
                    seen+=n
                    require(seen<=bytes)
                    digest.update(block,0,n)
                }
                require(seen==bytes)
            }
            signal.throwIfCanceled()
            extent=shape
            total+=bytes
            return JSONObject().put("ordinal",next++).put("sha256",sourceSha)
                .put("rasterSha256",NexusCorpusProtocol.hex(digest.digest())).put("bytes",bytes)
                .put("width",w).put("height",h)
        }finally{decoder.recycle()}
    }

    companion object{
        const val TRANSPORT="asterion.motion-original-raster/2"
        fun open(c:Context,creator:NexusPrivateReviewSource.Binding,admission:NexusNativeTaskOptions.Admission,
                 signal:CancellationSignal):NexusOriginalMotionRasters{
            val ceiling=NexusNativeTaskOptions.positiveInteger(admission.resources,"read_bytes")
            val parent=checkNotNull((if(creator.kind=="knowledge"){
                require(creator.profile=="K06");NexusKnowledgeFiles.file(c,creator)
            }else NexusIntegratedExecutables.file(c,creator)).parentFile)
            val root=File(parent,"held-original-motion")
            require(root.canonicalFile==root&&(root.isDirectory||root.mkdir()||root.isDirectory))
            val lease=NexusPortableStage.open(root,signal::throwIfCanceled)
            try{
                val stage=File(lease.directory,"motion-source-"+UUID.randomUUID())
                require(stage.canonicalFile==stage&&stage.mkdir())
                return NexusOriginalMotionRasters(lease,stage,minOf(ceiling,admission.maximumScratchStorageBytes,admission.maximumScratchWriteBytes),signal)
            }catch(failure:Throwable){
                try{lease.close()}catch(cleanup:Throwable){failure.addSuppressed(cleanup)}
                throw failure
            }
        }
    }
}
