package com.asterion.nexus

/** Same-count global alignment of a learned spatial packing lattice. A
 * terminal window may overhang the original by a few pixels; the existing
 * projector clamps only beyond the visible raster and blending discards
 * that padding. Neither resize nor fabricated pixels teach the model. */
internal object NexusArtworkPackedGrid {
    private fun gcd(a:Int,b:Int):Int{var x=a;var y=b;while(y!=0){val z=x%y;x=y;y=z};return x}
    fun phase(factors:List<Int>,window:Int):Int{
        require(window>=2&&factors.all{it>=2})
        var phase=1
        for(factor in factors){
            val next=phase.toLong()/gcd(phase,factor)*factor
            // No common lattice fits one learned tile. Retain the original
            // exact coverage rather than enlarging or skipping windows.
            if(next>window)return 1
            phase=next.toInt()
        }
        return phase
    }
    class Axis(val starts:List<Int>,val aligned:Boolean)
    fun origins(extent:Int,tile:Int,phase:Int):Axis{
        require(extent>0&&tile>=2&&phase in 1..tile)
        if(extent<=tile)return Axis(listOf(0),phase>1)
        val intervals=NexusFrameExtent.intervals(extent,tile)
        fun original()=Axis(object:AbstractList<Int>(){
            override val size=intervals+1
            override fun get(index:Int):Int{require(index in 0..intervals);return (index.toLong()*(extent-tile)/intervals).toInt()}
        },false)
        if(phase==1)return original()
        val end=(extent.toLong()-tile+phase-1)/phase
        // The aligned end covers the final visible pixel; all intermediate
        // starts are distinct, and the worst spacing remains inside a tile.
        if(end<intervals||end*phase>=extent||((end+intervals-1)/intervals)*phase>tile)return original()
        return Axis(object:AbstractList<Int>(){
            override val size=intervals+1
            override fun get(index:Int):Int{require(index in 0..intervals);return (index.toLong()*end/intervals*phase).toInt()}
        },true)
    }
}
