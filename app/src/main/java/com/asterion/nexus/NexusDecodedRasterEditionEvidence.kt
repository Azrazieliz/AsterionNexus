package com.asterion.nexus

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import java.io.DataInputStream
import java.io.File
import java.io.InterruptedIOException
import java.security.MessageDigest

/** Exact normalized opaque static raster equivalence across admitted
 * metadata-free containers. These are independently complete source bytes,
 * not similar-looking thumbnails, a filename, or a lossy perceptual hash.
 * Any authored EXIF/ICC/XMP, physical dimensions, comments, animation,
 * alpha/hidden samples or ambiguous color interpretation hold both files. */
internal object NexusDecodedRasterEditionEvidence {
    const val METHOD="decoded-raster-exact-opaque-srgb-smaller-storage/1"
    const val SPATIAL_METHOD="decoded-raster-exact-opaque-srgb-spatial-superset/1"
    data class SpatialProof(val raster:NexusPngEditionEvidence.Proof,val detailBlocks:Long)

    private const val JPEG="image/jpeg"
    private const val PNG="image/png"
    private const val WEBP="image/webp"
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Raster proof paused")}
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it)}
    fun supported(old:String,next:String)=
        old==JPEG&&next in setOf(JPEG,PNG,WEBP)||old==WEBP&&next in setOf(PNG,WEBP)

    /** Only conventional complete JFIF JPEG without authored metadata,
     * non-square pixels, density units, thumbnail or embedded components.
     * Parse across every scan including stuffed marker/restart bytes;
     * EOI must close the exact file, not just a plausible header. */
    private fun jpeg(file:File,stop:()->Boolean):Pair<Int,Int>?{
        DataInputStream(file.inputStream().buffered()).use{input->
            if(input.readUnsignedShort()!=0xffd8)return null
            var width=0;var height=0;var components=0;var jfif=false;var scans=0
            fun marker():Int{
                require(input.readUnsignedByte()==0xff)
                var n=input.readUnsignedByte()
                while(n==0xff)n=input.readUnsignedByte()
                require(n!=0)
                return n
            }
            fun scanEnd():Int{
                var count=0
                while(true){
                    if(count++%65536==0)active(stop)
                    if(input.readUnsignedByte()!=0xff)continue
                    var n=input.readUnsignedByte()
                    while(n==0xff)n=input.readUnsignedByte()
                    if(n!=0&&n !in 0xd0..0xd7)return n
                }
            }
            var m=marker()
            while(true){
                active(stop)
                if(m==0xd9){
                    return if(jfif&&width>0&&height>0&&scans>0&&input.read()==-1)width to height else null
                }
                if(m !in setOf(0xe0,0xc0,0xc1,0xc2,0xc4,0xdb,0xdd,0xda))return null
                val size=input.readUnsignedShort()-2
                require(size>=0)
                val data=ByteArray(size);input.readFully(data)
                when(m){
                    0xe0->{
                        if(jfif||scans>0||data.size!=14||!data.copyOfRange(0,5).contentEquals(byteArrayOf(74,70,73,70,0))||
                            data[5].toInt()!=1||(data[6].toInt() and 255)>2||data[7].toInt()!=0||
                            data[8].toInt()!=0||data[9].toInt()!=1||data[10].toInt()!=0||data[11].toInt()!=1||
                            data[12].toInt()!=0||data[13].toInt()!=0)return null
                        jfif=true
                    }
                    0xc0,0xc1,0xc2->{
                        if(width!=0||data.size<6||data[0].toInt()!=8)return null
                        fun u(i:Int)=data[i].toInt() and 255
                        height=u(1)*256+u(2);width=u(3)*256+u(4);components=u(5)
                        if(width<=0||height<=0||components !in setOf(1,3)||data.size!=6+3*components)return null
                    }
                    0xda->{
                        if(width<=0||data.isEmpty())return null
                        val n=data[0].toInt() and 255
                        if(n !in 1..components||data.size!=4+2*n)return null
                        scans++
                        m=scanEnd()
                        continue
                    }
                    0xdd->if(data.size!=2)return null
                }
                m=marker()
            }
        }
    }

    /** Single unadorned lossless opaque VP8L. An extended, animated or
     * metadata-bearing RIFF cannot masquerade as an interchangeable still. */
    private fun webp(file:File,stop:()->Boolean):Pair<Int,Int>?{
        fun DataInputStream.four():String=ByteArray(4).also{readFully(it)}.toString(Charsets.US_ASCII)
        fun DataInputStream.little():Long=Integer.toUnsignedLong(Integer.reverseBytes(readInt()))
        DataInputStream(file.inputStream().buffered()).use{input->
            active(stop)
            if(input.four()!="RIFF"||input.little()!=file.length()-8||input.four()!="WEBP"||input.four()!="VP8L")return null
            val size=input.little()
            if(size<5||20L+size+(size and 1L)!=file.length()||input.readUnsignedByte()!=0x2f)return null
            val flags=input.little()
            if(flags shr 28!=0L)return null // alpha hint and reserved version absent
            if(size and 1L!=0L)java.io.RandomAccessFile(file,"r").use{r->r.seek(file.length()-1);if(r.read()!=0)return null}
            return ((flags and 0x3fffL)+1).toInt() to ((flags shr 14 and 0x3fffL)+1).toInt()
        }
    }

    /** A single ordinary lossy VP8 image is allowed only as the earlier
     * reference. No extended RIFF, alpha channel, metadata, or new lossy
     * rendition can establish a strict spatial improvement. */
    private fun plainVp8Extent(file:File,stop:()->Boolean):Pair<Int,Int>?{
        fun DataInputStream.four():String=ByteArray(4).also{readFully(it)}.toString(Charsets.US_ASCII)
        fun DataInputStream.little():Long=Integer.toUnsignedLong(Integer.reverseBytes(readInt()))
        DataInputStream(file.inputStream().buffered()).use{input->
            active(stop)
            if(input.four()!="RIFF"||input.little()!=file.length()-8||input.four()!="WEBP"||input.four()!="VP8 ")return null
            val size=input.little();if(size<10||20L+size+(size and 1L)!=file.length())return null
            val tag=input.readUnsignedByte() or (input.readUnsignedByte() shl 8) or (input.readUnsignedByte() shl 16)
            if(tag and 1!=0||tag and 16==0||tag ushr 5>size-10)return null
            if(input.readUnsignedByte()!=0x9d||input.readUnsignedByte()!=1||input.readUnsignedByte()!=0x2a)return null
            val w=input.readUnsignedByte() or (input.readUnsignedByte() shl 8)
            val h=input.readUnsignedByte() or (input.readUnsignedByte() shl 8)
            if(w !in 1..16383||h !in 1..16383)return null
            if(size and 1L!=0L)java.io.RandomAccessFile(file,"r").use{r->r.seek(file.length()-1);if(r.read()!=0)return null}
            return w to h
        }
    }
    fun spatialSupported(old:String,next:String)=old in setOf(JPEG,PNG,WEBP)&&next in setOf(PNG,WEBP)
    /** Cheap admission rejects non-integral, replicated-resolution or
     * authored-metadata candidates. It is not proof; full decoding follows. */
    private fun spatialExtent(file:File,mime:String,prior:Boolean,stop:()->Boolean):Pair<Int,Int>?=
        if(prior&&mime==WEBP)runCatching{extent(file,mime,stop)}.getOrElse{if(it is InterruptedIOException)throw it else null}
            ?:plainVp8Extent(file,stop) else extent(file,mime,stop)
    fun spatialImprovement(prior:File,oldMime:String,next:File,nextMime:String,stop:()->Boolean):SpatialProof?{
        if(!spatialSupported(oldMime,nextMime))return null
        val a=spatialExtent(prior,oldMime,true,stop)?:return null
        val b=spatialExtent(next,nextMime,false,stop)?:return null
        if(NexusRasterSpatialReducer.scale(a.first,a.second,b.first,b.second)==null)return null
        val old=raster(prior,a,stop)?:return null // prior bitmap is recycled here
        val runtime=Runtime.getRuntime()
        val free=runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())-maxOf(16L shl 20,runtime.maxMemory()/8)
        val decoded=Math.multiplyExact(Math.multiplyExact(b.first.toLong(),b.second.toLong()),4L)
        val rows=Math.addExact(Math.multiplyExact(b.first.toLong(),4L),Math.multiplyExact(a.first.toLong(),40L))
        if(free<=0||Math.addExact(decoded,rows)>free/2)throw java.io.IOException("Spatial raster proof needs more current decode memory")
        active(stop)
        val image=ImageDecoder.decodeBitmap(ImageDecoder.createSource(next)){decoder,info,_->
            require(info.size.width==b.first&&info.size.height==b.second&&!info.isAnimated)
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            decoder.setUnpremultipliedRequired(true)
            decoder.setOnPartialImageListener{false}
        }
        try{
            if(image.width!=b.first||image.height!=b.second||image.config!=Bitmap.Config.ARGB_8888||image.colorSpace?.isSrgb!=true)return null
            val reduced=NexusRasterSpatialReducer.reduce(a.first,a.second,b.first,b.second,{y,pixels->
                image.getPixels(pixels,0,b.first,0,y,b.first,1)
            }){active(stop)}?:return null
            if(old!=reduced.digest)return null
            return SpatialProof(NexusPngEditionEvidence.Proof(SPATIAL_METHOD,a.first,a.second,b.first,b.second,old),reduced.detailBlocks)
        }finally{image.recycle()}
    }

    internal fun plainExtent(file:File,mime:String,stop:()->Boolean)=extent(file,mime,stop)

    private fun extent(file:File,mime:String,stop:()->Boolean):Pair<Int,Int>?=when(mime){
        JPEG->jpeg(file,stop)
        PNG->NexusPngEditionEvidence.plainOpaqueExtent(file,stop)
        WEBP->webp(file,stop)
        else->null
    }

    /** Decode the complete native image at original dimensions, refuse
     * partial decode callbacks, normalize its actual opaque sRGB samples
     * and digest every row in order. Only one decoded source resides at a
     * time; real heap admission (not a fixed content-size limit) governs
     * unusually large files. */
    private fun raster(file:File,extent:Pair<Int,Int>,stop:()->Boolean):String?{
        val (w,h)=extent
        val runtime=Runtime.getRuntime()
        val free=runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())-maxOf(16L shl 20,runtime.maxMemory()/8)
        val decoded=Math.multiplyExact(Math.multiplyExact(w.toLong(),h.toLong()),4L)
        val rows=Math.multiplyExact(w.toLong(),8L)
        if(free<=0||Math.addExact(decoded,rows)>free/2)throw java.io.IOException("Full static raster proof needs more current decode memory")
        active(stop)
        val image=ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)){decoder,info,_->
            require(info.size.width==w&&info.size.height==h&&!info.isAnimated)
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            decoder.setUnpremultipliedRequired(true)
            decoder.setOnPartialImageListener{false}
        }
        try{
            if(image.width!=w||image.height!=h||image.config!=Bitmap.Config.ARGB_8888||image.colorSpace?.isSrgb!=true)return null
            val pixels=IntArray(w)
            val bytes=ByteArray(Math.multiplyExact(w,4))
            val digest=MessageDigest.getInstance("SHA-256")
            digest.update(java.nio.ByteBuffer.allocate(8).putInt(w).putInt(h).array())
            for(y in 0 until h){
                active(stop);image.getPixels(pixels,0,w,0,y,w,1)
                for(x in pixels.indices){
                    val color=pixels[x];if(color ushr 24!=255)return null
                    val offset=x*4;bytes[offset]=(color ushr 24).toByte();bytes[offset+1]=(color ushr 16).toByte()
                    bytes[offset+2]=(color ushr 8).toByte();bytes[offset+3]=color.toByte()
                }
                digest.update(bytes)
            }
            return hex(digest.digest())
        }finally{image.recycle()}
    }

    fun improvement(prior:File,oldMime:String,next:File,nextMime:String,stop:()->Boolean):NexusPngEditionEvidence.Proof?{
        if(!supported(oldMime,nextMime)||next.length()>=prior.length())return null
        val a=extent(prior,oldMime,stop)?:return null
        val b=extent(next,nextMime,stop)?:return null
        if(a!=b)return null
        val old=raster(prior,a,stop)?:return null
        val newer=raster(next,b,stop)?:return null
        if(old!=newer)return null
        // Every normalized sample, presentation dimension and the strict
        // metadata admission above are reproducible from the two originals.
        return NexusPngEditionEvidence.Proof(METHOD,a.first,a.second,b.first,b.second,old)
    }
}
