package com.asterion.nexus

/** Checked disk-backed frame addressing. No maximum whole-canvas pixel count
 * is imposed; actual scanline allocations and storage are admitted separately. */
internal object NexusFrameExtent {
    fun scanlineBytes(width:Int):Int {
        require(width>0&&width.toLong()*4+1<=Int.MAX_VALUE){"The native scanline extent must be representable"}
        return Math.addExact(Math.multiplyExact(width,4),1)
    }
    fun pixels(width:Int,height:Int):Long {
        require(height>0)
        scanlineBytes(width)
        val area=Math.multiplyExact(width.toLong(),height.toLong())
        Math.multiplyExact(area,4L)
        return area
    }
    fun encoded(width:Int,height:Int):Long {
        val raw=Math.addExact(Math.multiplyExact(pixels(width,height),4L),height.toLong())
        return Math.addExact(Math.addExact(raw,raw/32),65536L)
    }
    fun intervals(extent:Int,tile:Int):Int {
        require(extent>0&&tile>=2)
        val stride=tile.toLong()*3/4
        return if(extent<=tile)0 else Math.toIntExact((extent.toLong()-tile+stride-1)/stride)
    }
}
