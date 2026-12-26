package com.asterion.nexus

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.CancellationSignal
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Optional prepared pixel bank. A single oriented sRGB original decode can
 * serve every native-space tile; independent direct-crop comparisons guard
 * that representation. No model coverage is reduced if memory, storage, or
 * decoder behavior is unsuitable. Every cached record verifies its digest. */
internal object NexusE08VisualTileCache {
    private const val RGB=3*64*64
    private const val RECORD=32+RGB
    private fun bank(file:File)=File(file.parentFile,file.name+".rgb-v1")
    private fun part(file:File)=File(file.parentFile,file.name+".rgb-v1.part")
    private fun unsuitable(file:File)=File(file.parentFile,file.name+".rgb-v1.unsuitable")
    private fun header(sha:String,width:Int,height:Int,count:Long)=
        "asterion.e08.oriented-srgb-native-tiles/1\n$sha\n$width\n$height\n$count\n".toByteArray(Charsets.UTF_8)
    private fun hash(prefix:ByteArray,index:Long,bytes:ByteArray)=MessageDigest.getInstance("SHA-256").apply{
        update(prefix);update(java.nio.ByteBuffer.allocate(8).putLong(index).array());update(bytes)
    }.digest()
    fun remove(file:File){bank(file).delete();part(file).delete();unsuitable(file).delete()}
    private fun checkedRecord(file:RandomAccessFile,prefix:ByteArray,index:Long):ByteArray {
        file.seek(Math.addExact(prefix.size.toLong(),Math.multiplyExact(index,RECORD.toLong())))
        val digest=ByteArray(32);val data=ByteArray(RGB)
        file.readFully(digest);file.readFully(data)
        require(MessageDigest.isEqual(digest,hash(prefix,index,data))){"Cached native visual tile changed"}
        return data
    }
    private fun validHeader(file:RandomAccessFile,expected:ByteArray):Boolean {
        if(file.length()<expected.size)return false
        file.seek(0)
        val actual=ByteArray(expected.size);file.readFully(actual)
        return actual.contentEquals(expected)
    }
    data class Source(val file:File,val first:Long,val count:Long,val header:ByteArray) {
        fun read(index:Long):ByteArray? {
            if(index<first||index-first>=count)return null
            return RandomAccessFile(file,"r").use{
                require(validHeader(it,header))
                checkedRecord(it,header,index-first)
            }
        }
    }
    fun prepare(context:Context,file:File,sha:String,width:Int,height:Int,coverage:NexusE08VisualApertures.Coverage,
                signal:CancellationSignal,current:()->Unit,verify:()->Boolean,reservedBytes:Long):Source? {
        val n=Math.multiplyExact((width.toLong()+63)/64,(height.toLong()+63)/64)
        val first=coverage.count-n
        // At most three comparisons before reuse: when there are no more
        // tiles than reference checks, the direct crop costs less.
        if(n<=3L)return null
        val prefix=header(sha,width,height,n)
        val wanted=Math.addExact(prefix.size.toLong(),Math.multiplyExact(n,RECORD.toLong()))
        val target=bank(file);val partial=part(file)
        val marker=unsuitable(file)
        val decoderPin="$sha:"+android.os.Build.FINGERPRINT
        if(runCatching{marker.readText()==decoderPin}.getOrDefault(false))return null
        if(target.isFile&&target.length()==wanted){
            val valid=runCatching{RandomAccessFile(target,"r").use{validHeader(it,prefix)}}.getOrDefault(false)
            if(valid)return Source(target,first,n,prefix)
            target.delete()
        }
        val heap=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
        val system=ActivityManager.MemoryInfo().also{context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(it)}
        val bitmapBytes=runCatching{Math.multiplyExact(Math.multiplyExact(width.toLong(),height.toLong()),4L)}.getOrNull()?:return null
        // Reserve headroom for decoder scratch and the running application.
        if(bitmapBytes>minOf(heap/2,system.availMem/4)||wanted-partial.length()>(NexusPhoneBudget.spendable(file.parentFile!!)-reservedBytes).coerceAtLeast(0L))return null
        current();signal.throwIfCanceled();require(verify())
        var full:Bitmap?=null
        try{
            full=ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)){decoder,info,_->
                if(info.isAnimated||info.size.width!=width||info.size.height!=height)throw NexusE08VisualSamples.Unsupported()
                decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.setTargetSize(width,height)
            }
            val image=requireNotNull(full)
            require(image.width==width&&image.height==height)
            fun pixels(index:Long):ByteArray {
                val r=coverage.at(first+index)
                val region=NexusE08VisualApertures.decode(width,height,r)
                require(region.width==width&&region.height==height)
                val tile=Bitmap.createBitmap(image,region.left,region.top,region.right-region.left,region.bottom-region.top)
                return try{NexusE08VisualSamples.sampleRgb(tile)}finally{if(tile!==image)tile.recycle()}
            }
            // Exact byte comparison of independently decoded first, middle
            // and edge apertures; fallback without using the cache if the
            // platform's crop/color scaling differs.
            for(i in listOf(0L,n/2,n-1).distinct()){
                signal.throwIfCanceled()
                if(!pixels(i).contentEquals(NexusE08VisualSamples.aperture(file,width,height,coverage.at(first+i)))){
                    partial.delete();runCatching{marker.writeText(decoderPin)};return null
                }
            }
            RandomAccessFile(partial,"rw").use{out->
                if(!validHeader(out,prefix)){out.setLength(0);out.write(prefix)}
                var done=((out.length()-prefix.size)/RECORD).coerceIn(0L,n)
                out.setLength(prefix.size+done*RECORD)
                // Never trust a partially written final record on resume.
                while(done>0){
                    if(runCatching{checkedRecord(out,prefix,done-1)}.isSuccess)break
                    done--;out.setLength(prefix.size+done*RECORD)
                }
                out.seek(prefix.size+done*RECORD)
                while(done<n){
                    if(done%16L==0L){current();signal.throwIfCanceled()}
                    val data=pixels(done);out.write(hash(prefix,done,data));out.write(data);done++
                    if(done%64L==0L)out.fd.sync()
                }
                out.fd.sync()
                require(out.length()==wanted)
            }
            current();require(verify())
            partial.setReadOnly()
            try{Files.move(partial.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)}
            catch(_:java.nio.file.AtomicMoveNotSupportedException){Files.move(partial.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING)}
            return Source(target,first,n,prefix)
        }catch(e:android.os.OperationCanceledException){throw e}
        catch(_:OutOfMemoryError){return null}
        catch(_:java.io.IOException){return null}
        finally{full?.recycle()}
    }
}
