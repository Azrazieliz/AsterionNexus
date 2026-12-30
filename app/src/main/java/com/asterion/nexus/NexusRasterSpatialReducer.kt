package com.asterion.nexus

import java.nio.ByteBuffer
import java.security.MessageDigest

/** Complete integer-scale reduction of opaque sRGB rows. Retain O(oldWidth)
 * accumulators, not both decoded images. Every block's rounded full-area
 * value contributes to the same digest as the complete prior raster. */
internal object NexusRasterSpatialReducer {
    data class Proof(val digest:String,val detailBlocks:Long)
    fun scale(oldWidth:Int,oldHeight:Int,newWidth:Int,newHeight:Int):Int?{
        if(oldWidth<=0||oldHeight<=0||newWidth<=oldWidth||newHeight<=oldHeight||newWidth%oldWidth!=0||newHeight%oldHeight!=0)return null
        return (newWidth/oldWidth).takeIf{it>1&&it==newHeight/oldHeight}
    }
    fun hash(width:Int,height:Int,row:(Int,IntArray)->Unit,active:()->Unit):String?{
        require(width>0&&height>0)
        val digest=MessageDigest.getInstance("SHA-256");digest.update(ByteBuffer.allocate(8).putInt(width).putInt(height).array())
        val pixels=IntArray(width);val bytes=ByteArray(Math.multiplyExact(width,4))
        for(y in 0 until height){
            active();row(y,pixels)
            for(x in pixels.indices){val c=pixels[x];if(c ushr 24!=255)return null;val i=x*4
                bytes[i]=255.toByte();bytes[i+1]=(c ushr 16).toByte();bytes[i+2]=(c ushr 8).toByte();bytes[i+3]=c.toByte()}
            digest.update(bytes)
        }
        return hex(digest.digest())
    }
    fun reduce(oldWidth:Int,oldHeight:Int,newWidth:Int,newHeight:Int,row:(Int,IntArray)->Unit,active:()->Unit):Proof?{
        val scale=scale(oldWidth,oldHeight,newWidth,newHeight)?:return null
        val area=Math.multiplyExact(scale.toLong(),scale.toLong());if(area>Long.MAX_VALUE/256L)return null
        val digest=MessageDigest.getInstance("SHA-256");digest.update(ByteBuffer.allocate(8).putInt(oldWidth).putInt(oldHeight).array())
        val pixels=IntArray(newWidth);val bytes=ByteArray(Math.multiplyExact(oldWidth,4))
        val r=LongArray(oldWidth);val g=LongArray(oldWidth);val b=LongArray(oldWidth)
        val first=IntArray(oldWidth);val differs=BooleanArray(oldWidth)
        var detail=0L
        for(y in 0 until oldHeight){
            r.fill(0);g.fill(0);b.fill(0);differs.fill(false)
            for(dy in 0 until scale){
                active();row(y*scale+dy,pixels)
                for(x in pixels.indices){
                    if(x%16384==0)active()
                    val color=pixels[x];if(color ushr 24!=255)return null;val block=x/scale
                    if(dy==0&&x%scale==0)first[block]=color else if(first[block]!=color)differs[block]=true
                    r[block]+=(color ushr 16 and 255).toLong();g[block]+=(color ushr 8 and 255).toLong();b[block]+=(color and 255).toLong()
                }
            }
            for(x in 0 until oldWidth){val i=x*4
                bytes[i]=255.toByte();bytes[i+1]=((r[x]+area/2)/area).toByte();bytes[i+2]=((g[x]+area/2)/area).toByte();bytes[i+3]=((b[x]+area/2)/area).toByte()
                if(differs[x])detail++
            }
            digest.update(bytes)
        }
        // A replicated enlargement has no detail blocks. Requiring at
        // least two where the prior has two pixels excludes an isolated
        // altered pixel from being the entire justification for retirement.
        if(detail<minOf(2L,oldWidth.toLong()*oldHeight))return null
        return Proof(hex(digest.digest()),detail)
    }
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it)}
}
