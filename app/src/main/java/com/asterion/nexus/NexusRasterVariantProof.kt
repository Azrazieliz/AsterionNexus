package com.asterion.nexus

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import java.io.File
import java.io.InterruptedIOException
import java.security.MessageDigest

/** Full normalized opaque original-pixel comparison. A perceptual hash only
 * discovers a candidate. Every admitted crop/rotation/resample is proved
 * against the actual complete pixel array; ordinary similar or recolored
 * illustrations cannot pass. Metadata-bearing and animated files are not
 * interchangeable stills and retain their independent representations. */
internal object NexusRasterVariantProof {
    private data class Pixels(val width:Int,val height:Int,val rgba:IntArray){
        fun at(x:Int,y:Int)=rgba[y*width+x]
        fun varied():Boolean{
            val first=rgba[0];var x=false;var y=false
            for(r in 0 until height){for(c in 1 until width)if(at(c,r)!=at(c-1,r)){x=true;break};if(x)break}
            for(r in 1 until height){for(c in 0 until width)if(at(c,r)!=at(c,r-1)){y=true;break};if(y)break}
            return x&&y&&rgba.any{it!=first}
        }
    }
    data class Proof(val donorFirst:Boolean,val method:String,val donorWidth:Int,val donorHeight:Int,val survivorWidth:Int,
                     val survivorHeight:Int,val transform:Int,val x:Int,val y:Int,val witness:String)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Visual duplicate proof paused")}
    private fun decode(file:File,size:Pair<Int,Int>,stop:()->Boolean):Pixels?{
        active(stop)
        val (w,h)=size
        val b=ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)){decoder,info,_->
            require(info.size.width==w&&info.size.height==h&&!info.isAnimated)
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            decoder.setUnpremultipliedRequired(true);decoder.setOnPartialImageListener{false}
        }
        try{
            if(b.width!=w||b.height!=h||b.config!=Bitmap.Config.ARGB_8888||b.colorSpace?.isSrgb!=true)return null
            val pixels=IntArray(Math.multiplyExact(w,h))
            for(y in 0 until h){active(stop);b.getPixels(pixels,y*w,w,0,y,w,1)}
            if(pixels.any{it ushr 24!=255})return null
            return Pixels(w,h,pixels)
        }finally{b.recycle()}
    }
    private data class View(val p:Pixels,val transform:Int){
        val width=if(transform and 4==0)p.width else p.height
        val height=if(transform and 4==0)p.height else p.width
        fun at(x:Int,y:Int):Int{
            val nx=if(transform and 1==0)x else width-1-x
            val ny=if(transform and 2==0)y else height-1-y
            return if(transform and 4==0)p.at(nx,ny)else p.at(ny,nx)
        }
    }
    /** Locate an exact distinctive row using a linear-time string search,
     * then verify every actual source pixel of each possible alignment.
     * No fixed number of candidate locations or resolution is imposed. */
    private fun contains(large:View,small:Pixels,stop:()->Boolean):Pair<Int,Int>?{
        if(small.width>large.width||small.height>large.height)return null
        var row=0;var best=-1
        for(y in 0 until small.height){active(stop);var score=0
            for(x in 1 until small.width)if(small.at(x,y)!=small.at(x-1,y))score++
            if(score>best){best=score;row=y}}
        if(best<=0)return null
        val pattern=IntArray(small.width){small.at(it,row)}
        val failure=IntArray(pattern.size);var j=0
        for(i in 1 until pattern.size){while(j>0&&pattern[i]!=pattern[j])j=failure[j-1];if(pattern[i]==pattern[j])j++;failure[i]=j}
        for(y in row..large.height-small.height+row){
            active(stop);j=0
            for(x in 0 until large.width){
                val p=large.at(x,y)
                while(j>0&&p!=pattern[j])j=failure[j-1]
                if(p==pattern[j])j++
                if(j==pattern.size){
                    val left=x-pattern.size+1;val top=y-row
                    var exact=true
                    loop@for(sy in 0 until small.height){active(stop);for(sx in 0 until small.width)
                        if(small.at(sx,sy)!=large.at(left+sx,top+sy)){exact=false;break@loop}}
                    if(exact)return left to top
                    j=failure[j-1]
                }
            }
        }
        return null
    }
    /** Independently reproduce a complete ordinary scale transform. Exact
     * equality is required, not a threshold that can hide small drawn edits. */
    private fun resize(large:View,small:Pixels,stop:()->Boolean):String?{
        if(small.width>large.width||small.height>large.height||small.width==large.width&&small.height==large.height)return null
        // Explicit square-pixel aspect tolerance for integer output rounding.
        if(kotlin.math.abs(large.width.toLong()*small.height-large.height.toLong()*small.width)>maxOf(large.width,large.height).toLong())return null
        for(method in listOf("nearest-centered","nearest-origin","bilinear-centered","bilinear-aligned")){
            var exact=true
            loop@for(y in 0 until small.height){
                active(stop)
                for(x in 0 until small.width){
                    val xx=when(method){"nearest-origin"->x.toDouble()*large.width/small.width
                        "bilinear-aligned"->if(small.width==1)0.0 else x.toDouble()*(large.width-1)/(small.width-1)
                        else->(x+0.5)*large.width/small.width-0.5}
                    val yy=when(method){"nearest-origin"->y.toDouble()*large.height/small.height
                        "bilinear-aligned"->if(small.height==1)0.0 else y.toDouble()*(large.height-1)/(small.height-1)
                        else->(y+0.5)*large.height/small.height-0.5}
                    val value=if(method.startsWith("nearest")){
                        val ix=(if(method=="nearest-origin")kotlin.math.floor(xx)else kotlin.math.floor(xx+0.5)).toInt().coerceIn(0,large.width-1)
                        val iy=(if(method=="nearest-origin")kotlin.math.floor(yy)else kotlin.math.floor(yy+0.5)).toInt().coerceIn(0,large.height-1)
                        large.at(ix,iy)
                    }else{
                        val cx=xx.coerceIn(0.0,(large.width-1).toDouble());val cy=yy.coerceIn(0.0,(large.height-1).toDouble())
                        val x0=kotlin.math.floor(cx).toInt();val y0=kotlin.math.floor(cy).toInt()
                        val x1=minOf(x0+1,large.width-1);val y1=minOf(y0+1,large.height-1)
                        val dx=cx-x0;val dy=cy-y0
                        var rgb=0xff000000.toInt()
                        for(shift in listOf(16,8,0)){
                            fun v(i:Int,j:Int)=(large.at(i,j) ushr shift and 255).toDouble()
                            val n=kotlin.math.round(v(x0,y0)*(1-dx)*(1-dy)+v(x1,y0)*dx*(1-dy)+v(x0,y1)*(1-dx)*dy+v(x1,y1)*dx*dy).toInt()
                            rgb=rgb or (n shl shift)
                        }
                        rgb
                    }
                    if(value!=small.at(x,y)){exact=false;break@loop}
                }
            }
            if(exact)return method
        }
        return null
    }
    private fun digest(p:Pixels,stop:()->Boolean):String{
        val d=MessageDigest.getInstance("SHA-256");val row=java.nio.ByteBuffer.allocate(Math.multiplyExact(p.width,4))
        d.update(java.nio.ByteBuffer.allocate(8).putInt(p.width).putInt(p.height).array())
        for(y in 0 until p.height){active(stop);row.clear();for(x in 0 until p.width)row.putInt(p.at(x,y));d.update(row.array())}
        return d.digest().joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    /** Match actual JPEG quantization tables to the device encoder, then
     * regenerate the complete candidate. The decoded donor must equal
     * every regenerated RGB sample; an approximate perceptual error bound
     * is insufficient because it can conceal small authored variations. */
    private data class Quantization(val digest:String,val total:Long)
    private fun quantization(input:java.io.InputStream):Quantization?=runCatching{
        java.io.DataInputStream(input.buffered()).use{r->
            require(r.readUnsignedShort()==0xffd8)
            val tables=sortedMapOf<Int,ByteArray>()
            while(true){
                require(r.readUnsignedByte()==0xff);var marker=r.readUnsignedByte()
                while(marker==0xff)marker=r.readUnsignedByte()
                if(marker==0xda||marker==0xd9)break
                val size=r.readUnsignedShort()-2;require(size>=0)
                val data=ByteArray(size);r.readFully(data)
                if(marker==0xdb){
                    var i=0
                    while(i<data.size){
                        val header=data[i++].toInt()and 255;val precision=header ushr 4
                        require(precision==0||precision==1)
                        val length=64*(precision+1);require(i+length<=data.size)
                        require(tables.put(header,data.copyOfRange(i,i+length))==null)
                        i+=length
                    }
                }
            }
            require(tables.isNotEmpty())
            val digest=MessageDigest.getInstance("SHA-256");var total=0L
            for((header,data)in tables){
                digest.update(header.toByte());digest.update(data)
                if(header ushr 4==0)for(v in data)total+=v.toInt()and 255
                else for(i in data.indices step 2)total+=(data[i].toInt()and 255)*256+(data[i+1].toInt()and 255)
            }
            Quantization(digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)},total)
        }
    }.getOrNull()
    private val encoderQuality:Map<String,List<Int>> by lazy{
        val probe=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888)
        try{
            (0..100).mapNotNull{q->
                val output=java.io.ByteArrayOutputStream()
                if(!probe.compress(Bitmap.CompressFormat.JPEG,q,output))null
                else quantization(output.toByteArray().inputStream())?.let{it.digest to q}
            }.groupBy({it.first},{it.second})
        }finally{probe.recycle()}
    }
    private fun jpegReproduction(donor:File,small:Pixels,large:Pixels,sourceMime:String,sourceFile:File,stop:()->Boolean):Int?{
        if(small.width!=large.width||small.height!=large.height)return null
        val quant=quantization(donor.inputStream())?:return null
        if(sourceMime=="image/jpeg"){
            val original=quantization(sourceFile.inputStream())?:return null
            // Retain the demonstrably finer quantization, not simply the
            // more bytes or newer name. Ambiguous quality is not a warrant.
            if(original.total>=quant.total)return null
        }
        val choices=encoderQuality[quant.digest].orEmpty()
        if(choices.isEmpty())return null
        val bitmap=Bitmap.createBitmap(large.rgba,large.width,large.height,Bitmap.Config.ARGB_8888)
        try{
            for(quality in choices){
                active(stop)
                val trial=File.createTempFile("verified-jpeg-",".part",donor.parentFile)
                try{
                    val written=trial.outputStream().use{bitmap.compress(Bitmap.CompressFormat.JPEG,quality,it)}
                    if(!written||quantization(trial.inputStream())?.digest!=quant.digest)continue
                    val decoded=decode(trial,small.width to small.height,stop)?:continue
                    if(decoded.rgba.contentEquals(small.rgba))return quality
                }finally{trial.delete()}
            }
        }finally{bitmap.recycle()}
        return null
    }
    fun compare(first:File,mimeA:String,second:File,mimeB:String,stop:()->Boolean):Proof?{
        val extentA=NexusDecodedRasterEditionEvidence.plainExtent(first,mimeA,stop)?:return null
        val extentB=NexusDecodedRasterEditionEvidence.plainExtent(second,mimeB,stop)?:return null
        val areaA=Math.multiplyExact(extentA.first.toLong(),extentA.second.toLong())
        val areaB=Math.multiplyExact(extentB.first.toLong(),extentB.second.toLong())
        val runtime=Runtime.getRuntime();val free=runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())-maxOf(16L shl 20,runtime.maxMemory()/8)
        if(free<=0||Math.multiplyExact(Math.addExact(areaA,areaB),8L)>free/2)
            throw java.io.IOException("Source comparison needs available decode memory")
        val a=decode(first,extentA,stop)?:return null;val b=decode(second,extentB,stop)?:return null
        if(!a.varied()||!b.varied())return null
        // The larger complete raster survives. For equal area, exact opaque
        // pixels have equal fidelity; prefer lossless container if otherwise
        // equivalent, then economical storage, then stable first survivor.
        val donorFirst=if(areaA!=areaB)areaA<areaB else if((mimeA=="image/jpeg")!=(mimeB=="image/jpeg"))mimeA=="image/jpeg"
            else first.length()>second.length()
        val small=if(donorFirst)a else b;val large=if(donorFirst)b else a
        for(transform in 0..7){
            active(stop);val view=View(large,transform)
            if(small.width>view.width||small.height>view.height)continue
            val placement=contains(view,small,stop)
            if(placement!=null){
                val method=if(small.width==view.width&&small.height==view.height)"exact-raster-transform"else "exact-contained-crop"
                return Proof(donorFirst,method,small.width,small.height,large.width,large.height,transform,placement.first,placement.second,digest(small,stop)+":"+digest(large,stop))
            }
            val scale=resize(view,small,stop)
            if(scale!=null)return Proof(donorFirst,scale,small.width,small.height,large.width,large.height,transform,0,0,digest(small,stop)+":"+digest(large,stop))
        }
        // Whole-image standard codec reproduction can prove a lossy copy
        // without allowing a tolerance that would discard a re-colored or
        // corrected distinct work. Try the actual fidelity direction(s).
        if(a.width==b.width&&a.height==b.height){
            if(mimeA=="image/jpeg"){
                val q=jpegReproduction(first,a,b,mimeB,second,stop)
                if(q!=null)return Proof(true,"exact-jpeg-reproduction-$q",a.width,a.height,b.width,b.height,0,0,0,digest(a,stop)+":"+digest(b,stop))
            }
            if(mimeB=="image/jpeg"){
                val q=jpegReproduction(second,b,a,mimeA,first,stop)
                if(q!=null)return Proof(false,"exact-jpeg-reproduction-$q",b.width,b.height,a.width,a.height,0,0,0,digest(b,stop)+":"+digest(a,stop))
            }
        }
        return null
    }
}
