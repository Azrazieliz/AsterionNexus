package com.asterion.nexus

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorSpace
import android.graphics.Rect
import android.os.Build
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** Exact, intentionally conservative PNG equivalence. No perceptual hash,
 * thumbnail, title or larger dimensions establish interchangeability.
 * Restrict to complete static, opaque RGB8 originals, preserve every
 * non-raster chunk byte-for-byte, and reconstruct every earlier pixel. */
internal object NexusPngEditionEvidence{
    private val signature=byteArrayOf(-119,80,78,71,13,10,26,10)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("PNG proof paused")}
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it)}
    private data class Header(val width:Int,val height:Int,val metadata:String,val metadataFree:Boolean)
    data class Proof(val kind:String,val priorWidth:Int,val priorHeight:Int,val nextWidth:Int,val nextHeight:Int,val metadata:String)
    private fun inspect(file:File,stop:()->Boolean):Header {
        val hash=MessageDigest.getInstance("SHA-256")
        var width=0;var height=0;var sawData=false;var dataEnded=false;var metadataFree=true
        DataInputStream(file.inputStream().buffered()).use{input->
            val magic=ByteArray(8);input.readFully(magic);require(magic.contentEquals(signature))
            val block=ByteArray(64*1024)
            while(true){
                active(stop)
                val length=input.readInt();require(length>=0)
                val type=ByteArray(4);input.readFully(type)
                val name=String(type,Charsets.US_ASCII)
                require(name.matches(Regex("[A-Za-z]{4}"))&&name[2].isUpperCase())
                val crc=CRC32();crc.update(type)
                if(width==0)require(name=="IHDR")
                if(name=="IHDR"){
                    require(width==0&&length==13)
                    val header=ByteArray(13);input.readFully(header);crc.update(header)
                    val fields=java.nio.ByteBuffer.wrap(header)
                    width=fields.int;height=fields.int
                    require(width>0&&height>0&&header.copyOfRange(8,13).contentEquals(byteArrayOf(8,2,0,0,0)))
                    // RGB8, deflate, standard filters, not interlaced.
                    hash.update(header,8,5)
                }else if(name=="IEND"){
                    require(length==0&&sawData)
                }else{
                    require(name !in setOf("acTL","fcTL","fdAT","tRNS"))
                    require(name=="IDAT"||name=="PLTE"||name[0].isLowerCase())
                    if(name=="IDAT"){require(!dataEnded);sawData=true}
                    else{
                        metadataFree=false
                        if(sawData)dataEnded=true
                        hash.update(if(sawData)1.toByte() else 0.toByte());hash.update(type);hash.update(java.nio.ByteBuffer.allocate(4).putInt(length).array())
                    }
                    var remaining=length
                    while(remaining>0){
                        active(stop)
                        val n=minOf(block.size,remaining);input.readFully(block,0,n)
                        crc.update(block,0,n);if(name!="IDAT")hash.update(block,0,n)
                        remaining-=n
                    }
                }
                require((input.readInt().toLong() and 0xffffffffL)==crc.value)
                if(name=="IEND"){require(input.read()==-1);break}
            }
        }
        return Header(width,height,hex(hash.digest()),metadataFree)
    }
    /** Concatenate the contiguous IDAT payload without copying it to disk or memory. */
    private class Idat(file:File):InputStream(){
        private val input=DataInputStream(file.inputStream().buffered())
        private var remaining=0
        private var started=false
        private var finished=false
        init{input.skipExactly(8)}
        private fun DataInputStream.skipExactly(n:Int){
            var left=n
            while(left>0){val advanced=skipBytes(left);if(advanced==0){if(read()<0)throw EOFException();left--}else left-=advanced}
        }
        private fun next():Boolean{
            if(finished)return false
            if(started)input.skipExactly(4)
            while(true){
                val n=input.readInt();val type=ByteArray(4);input.readFully(type)
                require(n>=0)
                if(String(type,Charsets.US_ASCII)=="IDAT"){started=true;remaining=n;if(n>0)return true;input.skipExactly(4)}
                else if(started){finished=true;return false}
                else{input.skipExactly(n);input.skipExactly(4)}
            }
        }
        override fun read():Int{val one=ByteArray(1);return if(read(one,0,1)<0)-1 else one[0].toInt() and 255}
        override fun read(b:ByteArray,off:Int,len:Int):Int{
            if(len==0)return 0
            while(remaining==0){if(!next())return -1}
            val n=input.read(b,off,minOf(len,remaining));if(n<=0)throw EOFException()
            remaining-=n;return n
        }
        override fun close(){input.close()}
    }
    private class Raster(file:File,private val header:Header,private val stop:()->Boolean):AutoCloseable{
        private val extent=Math.multiplyExact(header.width,3)
        private val inflater=Inflater()
        private val compressed=Idat(file)
        private val raw=DataInputStream(InflaterInputStream(compressed,inflater,64*1024))
        private var previous=ByteArray(extent)
        private var current=ByteArray(extent)
        private var y=0
        private fun paeth(a:Int,b:Int,c:Int):Int{
            val p=a+b-c;val da=kotlin.math.abs(p-a);val db=kotlin.math.abs(p-b);val dc=kotlin.math.abs(p-c)
            return if(da<=db&&da<=dc)a else if(db<=dc)b else c
        }
        fun row():ByteArray{
            active(stop);require(y<header.height);val filter=raw.readUnsignedByte();require(filter in 0..4)
            raw.readFully(current)
            for(i in current.indices){
                val a=if(i>=3)current[i-3].toInt() and 255 else 0
                val b=previous[i].toInt() and 255
                val c=if(i>=3)previous[i-3].toInt() and 255 else 0
                val prediction=when(filter){0->0;1->a;2->b;3->(a+b)/2;else->paeth(a,b,c)}
                current[i]=((current[i].toInt() and 255)+prediction).toByte()
            }
            val result=current;current=previous;previous=result;y++
            return result
        }
        fun finish(){
            require(y==header.height&&raw.read()==-1&&inflater.finished()&&inflater.remaining==0&&compressed.read()==-1)
        }
        override fun close(){try{raw.close()}finally{inflater.end()}}
    }
    /** A metadata-free opaque RGB PNG and a single metadata-free VP8L
     * WebP can represent exactly the same samples. No ICC/EXIF/XMP,
     * animation, alpha, palette, timing or ancillary metadata is dropped.
     * Verify actual full native decoder pixels against the original PNG's
     * complete unfiltered row stream; only a smaller retained original is
     * an improvement. Never infer losslessness from filename or MIME. */
    fun webpImprovement(prior:File,next:File,stop:()->Boolean):Proof?{
        val a=inspect(prior,stop)
        if(!a.metadataFree||next.length()>=prior.length())return null
        fun DataInputStream.four():String{val b=ByteArray(4);readFully(b);return String(b,Charsets.US_ASCII)}
        fun DataInputStream.little():Long=Integer.toUnsignedLong(Integer.reverseBytes(readInt()))
        DataInputStream(next.inputStream().buffered()).use{input->
            active(stop)
            if(input.four()!="RIFF"||input.little()!=next.length()-8||input.four()!="WEBP"||input.four()!="VP8L")return null
            val size=input.little()
            if(size<5||20L+size+(size and 1L)!=next.length()||input.readUnsignedByte()!=0x2f)return null
            val flags=input.little()
            if(((flags and 0x3fffL)+1)!=a.width.toLong()||((flags shr 14 and 0x3fffL)+1)!=a.height.toLong()||flags shr 28!=0L)return null
            // Validate full container extent and the required zero pad. The
            // native lossless decoder below must independently decode every
            // sample; no extra RIFF chunks or trailing metadata are accepted.
            if(size and 1L!=0L){
                java.io.RandomAccessFile(next,"r").use{r->r.seek(next.length()-1);if(r.read()!=0)return null}
            }
        }
        val runtime=Runtime.getRuntime()
        val room=(runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())-maxOf(16L shl 20,runtime.maxMemory()/8)).coerceAtLeast(0L)
        val rowBytes=Math.multiplyExact(a.width.toLong(),16)
        // WebP platform decoders may internally retain a decoded backing
        // image even when requests are tiled. Reserve for that real extent
        // as well as comparison rows; on pressure preserve both originals.
        val backing=Math.multiplyExact(Math.multiplyExact(a.width.toLong(),a.height.toLong()),4L)
        if(room/3<rowBytes||backing>room/2)throw java.io.IOException("Lossless WebP comparison needs more current decode memory")
        val tileHeight=minOf(a.height.toLong(),maxOf(1L,(room/8)/rowBytes),Int.MAX_VALUE.toLong()/maxOf(1,a.width)).toInt()
        require(tileHeight>0)
        val options=BitmapFactory.Options().apply{
            inSampleSize=1;inScaled=false;inPreferredConfig=Bitmap.Config.ARGB_8888;inPremultiplied=false
            if(Build.VERSION.SDK_INT>=26)inPreferredColorSpace=ColorSpace.get(ColorSpace.Named.SRGB)
        }
        val decoder=BitmapRegionDecoder.newInstance(next.path,false)?:return null
        try{
            if(decoder.width!=a.width||decoder.height!=a.height)return null
            val pixels=IntArray(a.width)
            Raster(prior,a,stop).use{old->
                var y=0
                while(y<a.height){
                    active(stop)
                    val end=minOf(a.height.toLong(),y.toLong()+tileHeight).toInt()
                    val bitmap=decoder.decodeRegion(Rect(0,y,a.width,end),options)?:return null
                    try{
                        if(bitmap.width!=a.width||bitmap.height!=end-y||bitmap.config!=Bitmap.Config.ARGB_8888)return null
                        for(local in 0 until bitmap.height){
                            active(stop);bitmap.getPixels(pixels,0,a.width,0,local,a.width,1);val before=old.row()
                            for(x in pixels.indices){
                                val value=pixels[x];val from=x*3
                                if(value ushr 24!=255||(value ushr 16 and 255)!=(before[from].toInt() and 255)||
                                    (value ushr 8 and 255)!=(before[from+1].toInt() and 255)||(value and 255)!=(before[from+2].toInt() and 255))return null
                            }
                        }
                    }finally{bitmap.recycle()}
                    y=end
                }
                old.finish()
            }
        }finally{decoder.recycle()}
        return Proof("png-webp-exact-opaque-lossless-smaller-storage/1",a.width,a.height,a.width,a.height,a.metadata)
    }
    fun improvement(prior:File,next:File,stop:()->Boolean):Proof?{
        val a=inspect(prior,stop);val b=inspect(next,stop)
        if(a.metadata!=b.metadata||b.width%a.width!=0||b.height%a.height!=0)return null
        val scale=b.width/a.width
        if(scale!=b.height/a.height||scale<1)return null
        if(scale==1&&next.length()>=prior.length())return null
        // Working set depends on row widths, not image height. Refuse actual
        // resource pressure rather than silently downsample an original.
        val memory=Math.addExact(Math.multiplyExact(b.width.toLong(),6),Math.multiplyExact(a.width.toLong(),48))
        val runtime=Runtime.getRuntime()
        if(memory>(runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory()))/2)throw java.io.IOException("PNG proof needs more available row memory")
        val area=Math.multiplyExact(scale.toLong(),scale.toLong())
        require(area<=Long.MAX_VALUE/256)
        var addedDetail=false
        Raster(prior,a,stop).use{old->Raster(next,b,stop).use{new->
            val sums=LongArray(Math.multiplyExact(a.width,3))
            val first=IntArray(sums.size)
            repeat(a.height){
                active(stop);val before=old.row();sums.fill(0)
                repeat(scale){dy->
                    val row=new.row()
                    for(x in 0 until b.width)for(channel in 0..2){
                        val index=(x/scale)*3+channel
                        val value=row[x*3+channel].toInt() and 255
                        if(dy==0&&x%scale==0)first[index]=value
                        else if(value!=first[index])addedDetail=true
                        sums[index]+=value.toLong()
                    }
                }
                for(i in sums.indices)if((sums[i]+area/2)/area!=(before[i].toInt() and 255).toLong())return null
            }
            old.finish();new.finish()
        }}
        if(scale>1&&!addedDetail)return null
        return Proof(if(scale>1)"png-exact-averaged-detail" else "png-identical-pixels-smaller-storage",a.width,a.height,b.width,b.height,a.metadata)
    }
}
