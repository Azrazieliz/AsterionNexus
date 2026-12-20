package com.asterion.nexus

import java.io.RandomAccessFile
import kotlin.math.min
import kotlin.math.roundToInt

/** Preserve the established pixel-centre bilinear/half-up rule, but read
 * only the parent scanline columns that can affect this native window. */
internal object NexusCanvasProjection{
    fun project(data:RandomAccessFile,w:Int,h:Int,x:Int,y:Int,tw:Int,th:Int,cw:Int,ch:Int,
                cancel:()->Unit={}):ByteArray{
        require(w>0&&h>0&&cw>0&&ch>0&&tw>0&&th>0&&x>=0&&y>=0)
        val out=ByteArray(Math.multiplyExact(Math.multiplyExact(tw,th),4))
        fun column(i:Int)=(((x+i+0.5)*w/cw)-0.5).coerceIn(0.0,w-1.0)
        val start=column(0).toInt()
        val columns=min(w,column(tw-1).toInt()+2)-start
        val a=ByteArray(columns*4);val z=ByteArray(columns*4)
        fun read(row:Int,target:ByteArray){
            data.seek((row.toLong()*w+start)*4L)
            data.readFully(target)
        }
        for(j in 0 until th){
            cancel()
            val v=(((y+j+0.5)*h/ch)-0.5).coerceIn(0.0,h-1.0)
            val top=v.toInt();val fy=v-top
            read(top,a)
            if(top+1<h)read(top+1,z) else a.copyInto(z)
            for(i in 0 until tw){
                val u=column(i);val l=u.toInt();val r=min(w-1,l+1);val fx=u-l
                for(k in 0..3){
                    val f=(a[4*(l-start)+k].toInt() and 255)*(1-fx)+(a[4*(r-start)+k].toInt() and 255)*fx
                    val g=(z[4*(l-start)+k].toInt() and 255)*(1-fx)+(z[4*(r-start)+k].toInt() and 255)*fx
                    out[(j*tw+i)*4+k]=(f*(1-fy)+g*fy).roundToInt().toByte()
                }
            }
        }
        return out
    }
}
