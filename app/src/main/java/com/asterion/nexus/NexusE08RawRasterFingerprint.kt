package com.asterion.nexus

/** Conservative visual near-original guard over the exact measured native
 * overview. This is intentionally a separate raw feature family from the
 * Gallery's decoder fingerprint: the same CHW bytes are used at acquisition
 * and inference, and the hash is never interpreted as an identity or tag.
 * Area averaging makes small recompressions/resizing less likely to become
 * new independent held votes. All 128 bits participate in custody. */
internal object NexusE08RawRasterFingerprint {
    private const val EDGE=64
    fun compute(rgb:ByteArray):String {
        require(rgb.size==3*EDGE*EDGE)
        fun luma(x:Int,y:Int):Int {
            val i=y*EDGE+x;val plane=EDGE*EDGE
            return 299*(rgb[i].toInt() and 255)+587*(rgb[plane+i].toInt() and 255)+114*(rgb[2*plane+i].toInt() and 255)
        }
        // Use exact rational source-cell overlap, not a platform-dependent
        // interpolation step. The 9×8 fingerprint lattice is only a
        // representation size, not a limit on eligible media dimensions.
        val samples=LongArray(72)
        for(y in 0 until 8)for(x in 0 until 9){
            val left=x*EDGE;val right=(x+1)*EDGE
            val top=y*EDGE;val bottom=(y+1)*EDGE
            var total=0L
            for(yy in top/8 until (bottom+7)/8){
                val dy=minOf(bottom,(yy+1)*8)-maxOf(top,yy*8)
                for(xx in left/9 until (right+8)/9){
                    val dx=minOf(right,(xx+1)*9)-maxOf(left,xx*9)
                    total+=luma(xx,yy).toLong()*dx*dy
                }
            }
            samples[y*9+x]=total
        }
        var difference=0L;var average=0L;var sum=0L
        for(y in 0 until 8)for(x in 0 until 8){
            val i=y*8+x;val value=samples[y*9+x]
            if(value>samples[y*9+x+1])difference=difference or (1L shl i)
            sum+=value
        }
        for(y in 0 until 8)for(x in 0 until 8){
            if(samples[y*9+x]*64>=sum)average=average or (1L shl (y*8+x))
        }
        return java.lang.Long.toUnsignedString(difference,16).padStart(16,'0')+java.lang.Long.toUnsignedString(average,16).padStart(16,'0')
    }
    fun fromHex(rgb:String):String {
        require(rgb.length==3*EDGE*EDGE*2&&rgb.all{it in '0'..'9'||it in 'a'..'f'})
        return compute(ByteArray(rgb.length/2){i->((rgb[i*2].digitToInt(16) shl 4) or rgb[i*2+1].digitToInt(16)).toByte()})
    }
}
