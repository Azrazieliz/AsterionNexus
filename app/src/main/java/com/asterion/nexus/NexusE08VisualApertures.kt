package com.asterion.nexus

/** One global composition and three independently decoded original-space
 * apertures. The bounded tensor size is the model's receptive field, not the
 * size or resolution of the original. Coordinates are deterministic by digest. */
internal object NexusE08VisualApertures {
    data class Rect(val x:Int,val y:Int,val width:Int,val height:Int) {
        fun values()=listOf(x,y,width,height)
    }
    fun rectangles(w:Int,h:Int,sha:String):List<Rect>{
        require(w>0&&h>0&&sha.matches(Regex("[0-9a-f]{64}")))
        fun position(extent:Int,size:Int,at:Int):Int{
            val word=sha.substring(at,at+8).toLong(16)
            return (word*(extent-size).toLong()/0xffffffffL).toInt()
        }
        fun detail(dw:Int,dh:Int,at:Int)=Rect(position(w,dw,at),position(h,dh,at+8),dw,dh)
        return listOf(Rect(0,0,w,h),
            detail(maxOf(1,w/2),maxOf(1,h/2),0),
            detail(minOf(w,maxOf(64,w/8)),minOf(h,maxOf(64,h/8)),16),
            detail(minOf(w,64),minOf(h,64),32)).distinct()
    }
    /** The fixed 64-pixel model input is a receptive field, not a coverage
     * ceiling. Stream every native-resolution tile, including partial edges,
     * after the global/multiscale views. Never materialize the full roster. */
    class Coverage(val width:Int,val height:Int,sha:String){
        init{require(width>0&&height>0)}
        private val columns=(width.toLong()+63)/64
        private val rows=(height.toLong()+63)/64
        private val overview=rectangles(width,height,sha).filter{it.width>64||it.height>64}
        val count=Math.addExact(overview.size.toLong(),Math.multiplyExact(columns,rows))
        fun at(index:Long):Rect{
            require(index in 0 until count)
            if(index<overview.size)return overview[index.toInt()]
            val tile=index-overview.size
            val x=(tile%columns*64).toInt();val y=(tile/columns*64).toInt()
            return Rect(x,y,minOf(64,width-x),minOf(64,height-y))
        }
        fun batch(first:Long):List<Rect>{
            require(first in 0 until count)
            return (first until minOf(count,Math.addExact(first,4L))).map(::at)
        }
    }

    data class Crop(val width:Int,val height:Int,val left:Int,val top:Int,val right:Int,val bottom:Int)
    /** Decode at a scale where the selected aperture is at least 64 pixels
     * per available axis, then scale only the resulting local bitmap.
     * Full-resolution coordinates are retained even for large source images. */
    fun decode(w:Int,h:Int,r:Rect):Crop{
        require(w>0&&h>0&&r.x>=0&&r.y>=0&&r.width>0&&r.height>0&&
            r.x.toLong()+r.width<=w&&r.y.toLong()+r.height<=h)
        fun target(extent:Int,window:Int)=minOf(extent.toLong(),(extent.toLong()*64+window-1)/window).toInt()
        val tw=target(w,r.width);val th=target(h,r.height)
        fun low(v:Int,target:Int,extent:Int)=(v.toLong()*target/extent).toInt()
        fun high(v:Long,target:Int,extent:Int)=((v*target+extent-1)/extent).toInt()
        return Crop(tw,th,low(r.x,tw,w),low(r.y,th,h),high(r.x.toLong()+r.width,tw,w),high(r.y.toLong()+r.height,th,h))
    }
}
