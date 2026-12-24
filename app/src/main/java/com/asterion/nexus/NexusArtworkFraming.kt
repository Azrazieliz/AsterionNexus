package com.asterion.nexus

import org.json.JSONObject

/** Aspect-preserving crop of an actual acquired foundation raster. All
 * candidates are genuine decoded pixels. A portrait submission must not
 * stretch a square learned figure into an unnaturally elongated one. */
internal object NexusArtworkFraming {
    data class Crop(val x:Int,val y:Int,val width:Int,val height:Int) {
        fun wire()=JSONObject().put("x",x).put("y",y).put("width",width).put("height",height)
        fun bytes(source:ByteArray,w:Int,h:Int):ByteArray {
            require(source.size.toLong()==w.toLong()*h*4&&x>=0&&y>=0&&width>0&&height>0&&x+width<=w&&y+height<=h)
            val result=ByteArray(Math.multiplyExact(Math.multiplyExact(width,height),4))
            for(row in 0 until height)source.copyInto(result,row*width*4,((y+row)*w+x)*4,((y+row)*w+x+width)*4)
            return result
        }
    }
    fun candidates(w:Int,h:Int,targetW:Int,targetH:Int,aspect:Boolean):List<Crop>{
        require(w>0&&h>0&&targetW>0&&targetH>0)
        if(!aspect)return listOf(Crop(0,0,w,h))
        val width=if(w.toLong()*targetH>h.toLong()*targetW)(h.toLong()*targetW/targetH).coerceIn(1,w.toLong()).toInt() else w
        val height=if(w.toLong()*targetH<h.toLong()*targetW)(w.toLong()*targetH/targetW).coerceIn(1,h.toLong()).toInt() else h
        val dx=w-width;val dy=h-height
        // Centre first for an undirected composition. Alternative placements
        // are independently reviewed against the actual selected Knowledge.
        return listOf(Crop(dx/2,dy/2,width,height),Crop(0,0,width,height),Crop(dx,dy,width,height)).distinct()
    }
}
