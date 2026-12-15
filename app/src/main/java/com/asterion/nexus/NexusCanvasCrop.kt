package com.asterion.nexus

import kotlin.math.ceil
import kotlin.math.floor

/** Pixel edges, in the original unrotated raster consumed by progressive
 * editing. Right and bottom are exclusive, including at the image edge. */
internal data class NexusCanvasCrop(val left:Int,val top:Int,val right:Int,val bottom:Int){
    val width get()=right-left
    val height get()=bottom-top
    val area get()=width.toLong()*height
    val coordinates get()="$left $top $right $bottom"

    companion object{
        fun parse(text:String,width:Int,height:Int):NexusCanvasCrop?{
            val fields=text.trim().split(Regex("\\s+"),limit=5)
            if(fields.size!=4)return null
            val (l,t,r,b)=fields.map{it.toIntOrNull()?:return null}
            return if(l>=0&&t>=0&&l<r&&t<b&&r<=width&&b<=height)
                NexusCanvasCrop(l,t,r,b) else null
        }
    }

    data class Window(val width:Int,val height:Int,val left:Double,val top:Double,val scale:Double){
        fun x(raw:Int)=left+raw*scale
        fun y(raw:Int)=top+raw*scale
        fun drag(x1:Double,y1:Double,x2:Double,y2:Double):NexusCanvasCrop?{
            if(width<=0||height<=0||scale<=0.0||
                !listOf(x1,x2,y1,y2,left,top,scale).all{it.isFinite()})return null
            fun horizontal(value:Double)=((value-left)/scale).coerceIn(0.0,width.toDouble())
            fun vertical(value:Double)=((value-top)/scale).coerceIn(0.0,height.toDouble())
            val a=horizontal(x1);val b=horizontal(x2)
            val c=vertical(y1);val d=vertical(y2)
            if(a==b||c==d)return null
            return NexusCanvasCrop(floor(minOf(a,b)).toInt(),floor(minOf(c,d)).toInt(),
                ceil(maxOf(a,b)).toInt(),ceil(maxOf(c,d)).toInt())
        }
        fun tile(screenWidth:Int,screenHeight:Int,available:Long):Sample?{
            if(available<4096L||screenWidth<=0||screenHeight<=0)return null
            val raw=drag(0.0,0.0,screenWidth.toDouble(),screenHeight.toDouble())?:return null
            var sample=1
            // Sample a viewport, not the entire original. Round outward so
            // panning up to a raster boundary cannot hide the last row.
            while(sample<(1 shl 29)){
                val w=(raw.width.toLong()+sample-1)/sample
                val h=(raw.height.toLong()+sample-1)/sample
                if(sample*scale>0.5&&w*h<=available)return Sample(raw,sample)
                sample*=2
            }
            return null
        }
    }
    data class Sample(val raw:NexusCanvasCrop,val step:Int)
}
