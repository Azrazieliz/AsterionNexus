package com.asterion.nexus

import kotlin.math.ceil
import kotlin.math.floor

/** Inverse of the fitted page transform. Fractions refer to the full page,
 * not the sampled bitmap or the screen. Outward rounding happens only at
 * the original member's pixel grid, including at the far right/bottom. */
internal data class NexusPageWindow private constructor(
    val left:Double,val top:Double,val right:Double,val bottom:Double,
    val drawWidth:Double,val drawHeight:Double,val overviewWidth:Int,val overviewHeight:Int
){
    data class Region(val left:Int,val top:Int,val right:Int,val bottom:Int,val sample:Int)
    val horizontal get()=drawHeight/overviewHeight>drawWidth/overviewWidth
    val overviewCross get()=if(horizontal)overviewHeight else overviewWidth

    fun region(width:Int,height:Int,budget:Long):Region?{
        if(width<=0||height<=0||budget<=0)return null
        val x=floor(left*width).toInt().coerceIn(0,width)
        val y=floor(top*height).toInt().coerceIn(0,height)
        val endX=ceil(right*width).toInt().coerceIn(0,width)
        val endY=ceil(bottom*height).toInt().coerceIn(0,height)
        if(endX<=x||endY<=y)return null
        var scale=1
        while(scale<128&&width/(scale*2)>=drawWidth&&height/(scale*2)>=drawHeight)scale*=2
        while(scale<=128){
            // Compare densities over the same original, not the crop's
            // width against a whole-page overview. Never down-grade an axis.
            val fullW=(width.toLong()+scale-1)/scale
            val fullH=(height.toLong()+scale-1)/scale
            if(fullW<overviewWidth||fullH<overviewHeight||
                (fullW==overviewWidth.toLong()&&fullH==overviewHeight.toLong()))return null
            val w=(endX.toLong()-x+scale-1)/scale
            val h=(endY.toLong()-y+scale-1)/scale
            if(w<=4096&&h<=4096&&w*h<=budget)return Region(x,y,endX,endY,scale)
            scale*=2
        }
        return null
    }

    companion object{
        fun visible(left:Float,top:Float,drawWidth:Float,drawHeight:Float,
                    width:Int,height:Int,overviewWidth:Int,overviewHeight:Int):NexusPageWindow?{
            if(width<=0||height<=0||overviewWidth<=0||overviewHeight<=0||
                !left.isFinite()||!top.isFinite()||!drawWidth.isFinite()||!drawHeight.isFinite()||
                drawWidth<=0f||drawHeight<=0f||(drawWidth<=overviewWidth&&drawHeight<=overviewHeight))return null
            val w=drawWidth.toDouble()
            val h=drawHeight.toDouble()
            val x=(-left/w).coerceIn(0.0,1.0)
            val y=(-top/h).coerceIn(0.0,1.0)
            val endX=((width.toDouble()-left)/w).coerceIn(0.0,1.0)
            val endY=((height.toDouble()-top)/h).coerceIn(0.0,1.0)
            if(x>=endX||y>=endY)return null
            return NexusPageWindow(x,y,endX,endY,w,h,overviewWidth,overviewHeight)
        }
    }
}
