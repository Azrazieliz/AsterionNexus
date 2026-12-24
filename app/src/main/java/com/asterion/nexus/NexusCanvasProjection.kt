package com.asterion.nexus

import org.json.JSONObject
import java.io.RandomAccessFile
import kotlin.math.min
import kotlin.math.roundToInt

/** Read just the parent scanline columns affecting the native window.
 * Keep historical and full-resolution sampling bit-for-bit reproducible. */
internal object NexusCanvasProjection{
    const val FIELD="parentProjection"
    const val COVERAGE="nexus.canvas-coverage-projection/1"

    /** New ordinary results use coverage at resampled boundaries. A sealed
     * historical PNG can only be rebuilt with its own former projection;
     * independent measured work keeps its existing renderer contract. */
    fun coverage(ordinary:Boolean,retained:JSONObject?):Boolean{
        if(retained==null)return ordinary
        if(!retained.has(FIELD))return false
        require(ordinary&&retained.get(FIELD)==COVERAGE){"The saved canvas projection is unavailable."}
        return true
    }

    private fun mix(a:Double,b:Double,z:Double,q:Double,fx:Double,fy:Double):Double=
        (a*(1-fx)+b*fx)*(1-fy)+(z*(1-fx)+q*fx)*fy

    private fun code(bytes:ByteArray,at:Int)=bytes[at].toInt() and 255

    fun project(data:RandomAccessFile,w:Int,h:Int,x:Int,y:Int,tw:Int,th:Int,cw:Int,ch:Int,
                coverage:Boolean=false,cancel:()->Unit={}):ByteArray{
        require(w>0&&h>0&&cw>0&&ch>0&&tw>0&&th>0&&x>=0&&y>=0)
        return mapped(data,w,h,tw,th,coverage,cancel,
            {i->(((x+i+0.5)*w/cw)-0.5).coerceIn(0.0,w-1.0)},
            {j->(((y+j+0.5)*h/ch)-0.5).coerceIn(0.0,h-1.0)})
    }

    /** Observe a larger field of view in the same actual parent raster.
     * This is the global composition context, sampled at the declared
     * lower-resolution native transport grid, not a second invented image. */
    fun projectRegion(data:RandomAccessFile,w:Int,h:Int,left:Double,top:Double,spanW:Double,spanH:Double,
                      tw:Int,th:Int,cw:Int,ch:Int,coverage:Boolean=false,cancel:()->Unit={}):ByteArray{
        require(w>0&&h>0&&cw>0&&ch>0&&tw>0&&th>0&&left>=0&&top>=0&&spanW>0&&spanH>0&&
            left+spanW<=cw+1e-8&&top+spanH<=ch+1e-8)
        return mapped(data,w,h,tw,th,coverage,cancel,
            {i->(((left+(i+0.5)*spanW/tw)*w/cw)-0.5).coerceIn(0.0,w-1.0)},
            {j->(((top+(j+0.5)*spanH/th)*h/ch)-0.5).coerceIn(0.0,h-1.0)})
    }

    private fun mapped(data:RandomAccessFile,w:Int,h:Int,tw:Int,th:Int,coverage:Boolean,cancel:()->Unit,
                       column:(Int)->Double,row:(Int)->Double):ByteArray{
        val out=ByteArray(Math.multiplyExact(Math.multiplyExact(tw,th),4))
        val start=column(0).toInt()
        val columns=min(w,column(tw-1).toInt()+2)-start
        val a=ByteArray(columns*4);val z=ByteArray(columns*4)
        fun read(row:Int,target:ByteArray){
            data.seek((row.toLong()*w+start)*4L)
            data.readFully(target)
        }
        for(j in 0 until th){
            cancel()
            val v=row(j)
            val top=v.toInt();val fy=v-top
            read(top,a)
            if(top+1<h)read(top+1,z) else a.copyInto(z)
            for(i in 0 until tw){
                val u=column(i);val l=u.toInt();val r=min(w-1,l+1);val fx=u-l
                val left=4*(l-start);val right=4*(r-start);val dst=(j*tw+i)*4
                if(coverage&&(fx!=0.0||fy!=0.0)){
                    val ap=code(a,left+3);val ar=code(a,right+3);val zp=code(z,left+3);val zr=code(z,right+3)
                    val visible=mix(ap.toDouble(),ar.toDouble(),zp.toDouble(),zr.toDouble(),fx,fy)
                    if(visible>0.0&&(ap!=ar||ap!=zp||ap!=zr)){
                        out[dst+3]=visible.roundToInt().toByte()
                        for(k in 0..2){
                            // Associate RGB with actual coverage before
                            // interpolation, then return straight RGBA.
                            // Hidden source colors never reach visible texels.
                            val value=mix((code(a,left+k)*ap).toDouble(),(code(a,right+k)*ar).toDouble(),
                                (code(z,left+k)*zp).toDouble(),(code(z,right+k)*zr).toDouble(),fx,fy)/visible
                            out[dst+k]=value.roundToInt().coerceIn(0,255).toByte()
                        }
                        continue
                    }
                }
                // Opaque/equal-coverage and original-pixel reads reuse
                // the old order of arithmetic, including hidden bytes.
                for(k in 0..3)out[dst+k]=mix(code(a,left+k).toDouble(),code(a,right+k).toDouble(),
                    code(z,left+k).toDouble(),code(z,right+k).toDouble(),fx,fy).roundToInt().toByte()
            }
        }
        return out
    }
}
