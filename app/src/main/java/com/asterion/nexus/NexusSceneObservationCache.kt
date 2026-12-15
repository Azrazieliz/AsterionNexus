package com.asterion.nexus

import android.content.Context
import android.os.storage.StorageManager
import com.asterion.nexus.NexusSceneReview.Frame
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

/** Evictable partial-work recovery for a long scene scan. Only the tiny
 * observation grids enter the app's private cache, never sound, playable
 * video, decisions, inferred scene classes or export authority. */
internal object NexusSceneObservationCache {
    private const val RESERVE=256L*1024L*1024L // same reserve as NexusVideoInputs
    private const val WIDTH=NexusSceneReview.WIDTH
    private const val HEIGHT=NexusSceneReview.HEIGHT
    private const val STEP=NexusSceneReview.STEP
    private const val WINDOW=NexusSceneReview.WINDOW
    private const val PIXELS=WIDTH*HEIGHT
    private const val PER_SAMPLE=8+3*PIXELS
    private const val HEADER=66+8+4 // writeUTF of a hex SHA, duration, sample count
    private const val HASH=32
    private const val MAX_SAMPLES=(WINDOW+STEP-1)/STEP
    private const val MAX_BYTES=HEADER+2L*MAX_SAMPLES*PER_SAMPLE+HASH
    private val entry=Regex("[a-f0-9]{64}[.]edge")
    private val keyPattern=Regex("[a-f0-9]{64}")
    data class Edges(val early:List<Frame>,val late:List<Frame>)

    /** Limit this cache to one maximum supported season, a fraction of
     * available non-reserve space and its share of this app's free Android
     * cache quota. A missing quota is not an unlimited allowance. */
    fun allowance(free:Long,quota:Long?,appCache:Long?,ours:Long):Long {
        require(free>=0 && ours>=0)
        val physical=(free-RESERVE).coerceAtLeast(0L)/32
        val allocated=if(quota==null||appCache==null)physical/4
            else (quota.coerceAtLeast(0L)-(appCache.coerceAtLeast(0L)-ours).coerceAtLeast(0L))
                .coerceAtLeast(0L)/4
        return minOf(MAX_BYTES*100L,physical,allocated)
    }

    fun key(source:NexusVideoExport.Source):String {
        val item=source.item
        val fields=listOf("scene-edges/rgb-v1",android.os.Build.FINGERPRINT,
            android.media.MediaMetadataRetriever.OPTION_CLOSEST,WIDTH,HEIGHT,STEP,WINDOW,
            item.sha256,item.length,item.locationId,item.sourceKind,item.accountKey,item.mime,
            source.videoTrack,source.duration)
        return NexusOriginalStore.sourceKey(fields.joinToString(""){v->
            val text=v.toString();text.length.toString()+":"+text
        })
    }

    private fun samples(window:Long)=((window+STEP-1L)/STEP).toInt()
    private fun digest(bytes:ByteArray,size:Int)=MessageDigest.getInstance("SHA-256").run{
        update(bytes,0,size);digest()
    }

    /** Incomplete, missing or off-cadence decodes remain retryable. We never
     * synthesize a frame to fill an unavailable interval. */
    fun encode(key:String,duration:Long,edges:Edges):ByteArray? {
        require(keyPattern.matches(key) && duration>0)
        val window=minOf(WINDOW,duration/4L)
        val count=samples(window)
        if(count==0 || edges.early.size!=count || edges.late.size!=count)return null
        val data=ByteArrayOutputStream()
        DataOutputStream(data).use { output->
            output.writeUTF(key);output.writeLong(duration);output.writeInt(count)
            for((frames,start) in listOf(edges.early to 0L,edges.late to duration-window)){
                for((i,frame) in frames.withIndex()){
                    if(frame.time!=start+i*STEP || frame.rgb.size!=PIXELS)return null
                    output.writeLong(frame.time)
                    for(rgb in frame.rgb){
                        output.writeByte(rgb ushr 16);output.writeByte(rgb ushr 8);output.writeByte(rgb)
                    }
                }
            }
        }
        val body=data.toByteArray()
        return body+digest(body,body.size)
    }

    fun decode(key:String,duration:Long,bytes:ByteArray):Edges {
        require(keyPattern.matches(key) && duration>0)
        val window=minOf(WINDOW,duration/4L)
        val count=samples(window)
        require(count>0 && bytes.size==HEADER+2*count*PER_SAMPLE+HASH)
        val length=bytes.size-HASH
        require(MessageDigest.isEqual(digest(bytes,length),bytes.copyOfRange(length,bytes.size)))
        return DataInputStream(ByteArrayInputStream(bytes,0,length)).use { input->
            require(input.readUTF()==key && input.readLong()==duration && input.readInt()==count)
            fun read(start:Long)=List(count){i->
                val time=input.readLong()
                require(time==start+i*STEP)
                Frame(time,IntArray(PIXELS){
                    (0xff shl 24) or (input.readUnsignedByte() shl 16) or
                        (input.readUnsignedByte() shl 8) or input.readUnsignedByte()
                })
            }
            val edges=Edges(read(0L),read(duration-window))
            check(input.read()==-1)
            edges
        }
    }

    private fun directory(context:Context):File {
        val dir=File(context.cacheDir.canonicalFile,"nexus-scene-edges-v1")
        check(dir.canonicalFile==dir && (dir.isDirectory || dir.mkdirs() || dir.isDirectory))
        return dir
    }

    /** No operation here grants read access to an original. Callers check its
     * selected location and full SHA separately, outside any cache fallback. */
    @Synchronized fun read(context:Context,key:String,duration:Long):Edges? {
        require(keyPattern.matches(key))
        try{
            val file=File(directory(context),"$key.edge")
            if(!Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS))return null
            val length=file.length()
            if(length !in 1L..MAX_BYTES)return null
            val bytes=ByteArray(length.toInt())
            DataInputStream(file.inputStream()).use { input->input.readFully(bytes);require(input.read()==-1) }
            val edges=decode(key,duration,bytes)
            file.setLastModified(System.currentTimeMillis())
            return edges
        }catch(_:IOException){return null}
        catch(_:RuntimeException){return null}
    }

    @Synchronized fun save(context:Context,key:String,duration:Long,edges:Edges){
        val bytes=encode(key,duration,edges)?:return
        try{
            val dir=directory(context)
            val target=File(dir,"$key.edge")
            val files=dir.listFiles()?.filter{
                (entry.matches(it.name)||it.name.endsWith(".pending")) &&
                    Files.isRegularFile(it.toPath(),LinkOption.NOFOLLOW_LINKS)
            }?.sortedBy{it.lastModified()}?:return
            var used=files.sumOf{it.length()}
            val stats=try{
                val storage=checkNotNull(context.getSystemService(StorageManager::class.java))
                val volume=storage.getUuidForPath(dir)
                storage.getCacheQuotaBytes(volume) to storage.getCacheSizeBytes(volume)
            }catch(_:IOException){null}catch(_:RuntimeException){null}
            val budget=allowance(dir.usableSpace,stats?.first,stats?.second,used)
            for(file in files){
                if(used+bytes.size<=budget)break
                val size=file.length()
                if(file.delete())used-=size
            }
            if(used+bytes.size>budget || dir.usableSpace<RESERVE+bytes.size || Thread.currentThread().isInterrupted)return
            val scratch=File.createTempFile("edge-", ".pending",dir)
            try{
                scratch.outputStream().use{it.write(bytes);it.fd.sync()}
                if(!Thread.currentThread().isInterrupted)scratch.renameTo(target)
            }finally{scratch.delete()}
        }catch(_:IOException){/* Cache loss must not discard the current scan. */}
        catch(_:RuntimeException){/* No storage/quota access: keep the in-memory result only. */}
    }
}
