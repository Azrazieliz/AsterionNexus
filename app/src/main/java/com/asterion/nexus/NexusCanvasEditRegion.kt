package com.asterion.nexus

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

/** Both gating and independent native readback consume the same pixel
 * selector. Binary masks can have disconnected islands, holes or single
 * pixels and need not fit memory. Never threshold or stretch a signed mask. */
internal sealed class NexusCanvasEditRegion(val width:Int,val height:Int,val editablePixels:Long){
    abstract fun span(y:Int,x:Int,count:Int,out:ByteArray,offset:Int)
    abstract fun describe(review:JSONObject)

    fun window(x:Int,y:Int,w:Int,h:Int,check:()->Unit):ByteArray{
        require(w in 1..width&&h in 1..height&&x in 0..width-w&&y in 0..height-h)
        val out=ByteArray(Math.multiplyExact(w,h))
        for(j in 0 until h){check();span(y+j,x,w,out,j*w)}
        return out
    }

    open fun intersects(x:Int,y:Int,w:Int,h:Int,check:()->Unit):Boolean{
        val line=ByteArray(w)
        for(j in 0 until h){
            check();span(y+j,x,w,line,0)
            if(line.any{it!=0.toByte()})return true
        }
        return false
    }

    /** Preview-only projection: mark if any bilinear contributor is editable.
     * Exact full-resolution input, output and mask are checked separately. */
    fun projected(w:Int,h:Int,check:()->Unit):ByteArray{
        require(w in 1..width&&h in 1..height)
        if(w==width&&h==height)return window(0,0,w,h,check)
        val out=ByteArray(Math.multiplyExact(w,h))
        val left=IntArray(w);val right=IntArray(w)
        for(i in 0 until w){
            val x=(((i+0.5)*width/w)-0.5).coerceIn(0.0,width-1.0)
            val a=x.toInt()
            left[i]=a;right[i]=if(x>a)min(a+1,width-1)else a
        }
        val above=ByteArray(width);val below=ByteArray(width)
        for(j in 0 until h){
            check()
            val y=(((j+0.5)*height/h)-0.5).coerceIn(0.0,height-1.0)
            val a=y.toInt();val b=if(y>a)min(a+1,height-1)else a
            span(a,0,width,above,0)
            if(b!=a)span(b,0,width,below,0)
            val bottom=if(b==a)above else below
            for(i in 0 until w){
                out[j*w+i]=if(above[left[i]]==0.toByte()&&above[right[i]]==0.toByte()&&
                    bottom[left[i]]==0.toByte()&&bottom[right[i]]==0.toByte())0 else (-1).toByte()
            }
        }
        return out
    }

    internal class Rectangle(width:Int,height:Int,val crop:NexusCanvasCrop):
        NexusCanvasEditRegion(width,height,crop.area){
        init{require(crop.left in 0 until crop.right&&crop.top in 0 until crop.bottom&&crop.right<=width&&crop.bottom<=height)}
        override fun span(y:Int,x:Int,count:Int,out:ByteArray,offset:Int){
            require(y in 0 until height&&x in 0..width-count)
            java.util.Arrays.fill(out,offset,offset+count,0.toByte())
            if(y in crop.top until crop.bottom){
                val l=maxOf(x,crop.left);val r=minOf(x+count,crop.right)
                if(l<r)java.util.Arrays.fill(out,offset+l-x,offset+r-x,(-1).toByte())
            }
        }
        override fun intersects(x:Int,y:Int,w:Int,h:Int,check:()->Unit)=
            x<crop.right&&x+w>crop.left&&y<crop.bottom&&y+h>crop.top
        override fun describe(review:JSONObject){
            review.put("editableRectangle",JSONArray(listOf(crop.left,crop.top,crop.right,crop.bottom)))
        }
    }

    internal class Mask private constructor(width:Int,height:Int,val sha:String,editable:Long,
                private val raw:RandomAccessFile):NexusCanvasEditRegion(width,height,editable),Closeable{
        override fun span(y:Int,x:Int,count:Int,out:ByteArray,offset:Int){
            require(y in 0 until height&&count in 0..width&&x in 0..width-count)
            raw.seek(y.toLong()*width+x)
            raw.readFully(out,offset,count)
        }
        fun witness()=JSONObject().put("schema","nexus.canvas-edit-mask/1").put("encoding",ENCODING)
            .put("sha256",sha).put("width",width).put("height",height).put("editablePixels",editablePixels)
        override fun describe(review:JSONObject){review.put("editableMask",witness())}
        fun recheck(check:()->Unit){
            require(scan(raw,width,height,sha,check)==editablePixels){"The signed mask changed during the edit."}
        }
        override fun close(){raw.close()}

        companion object{
            const val POLICY="replace-mask-keep-outside-rgba/1"
            const val ENCODING="gray8-binary-rows/1"

            private fun scan(raw:RandomAccessFile,w:Int,h:Int,sha:String,check:()->Unit):Long{
                val bytes=w.toLong()*h
                require(w>0&&h>0&&bytes<=Int.MAX_VALUE/4&&raw.length()==bytes)
                var left=bytes;var editable=0L
                val block=ByteArray(65536)
                val hash=MessageDigest.getInstance("SHA-256")
                raw.seek(0)
                while(left>0){
                    check()
                    val n=minOf(block.size.toLong(),left).toInt()
                    raw.readFully(block,0,n)
                    for(i in 0 until n)when(block[i]){
                        0.toByte()->Unit
                        (-1).toByte()->editable++
                        else->error("A signed binary mask must contain only 0 (protected) or 255 (editable).")
                    }
                    hash.update(block,0,n);left-=n
                }
                check()
                require(raw.read()==-1&&raw.length()==bytes&&NexusCorpusProtocol.hex(hash.digest())==sha){
                    "Signed raster mask bytes differ."
                }
                require(editable in 1 until bytes){"The signed mask must include editable and protected pixels."}
                return editable
            }

            fun open(file:File,w:Int,h:Int,sha:String,check:()->Unit):Mask{
                require(file.isFile&&file.canonicalFile==file&&NexusCorpusProtocol.sha.matches(sha))
                val raw=RandomAccessFile(file,"r")
                try{return Mask(w,h,sha,scan(raw,w,h,sha,check),raw)}
                catch(error:Throwable){raw.close();throw error}
            }
        }
    }
}
