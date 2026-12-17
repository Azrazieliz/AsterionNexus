package com.asterion.nexus

import kotlin.math.sqrt

/** Bounded display of the verified output. Dimensions never come from the
 * square scoring sample and are never enlarged beyond actual output pixels. */
internal data class NexusArtPreviewExtent(val width:Int,val height:Int){
    companion object{
        const val MAX_EDGE=768

        fun fit(width:Int,height:Int,pixelBudget:Long):NexusArtPreviewExtent?{
            if(width<=0||height<=0||pixelBudget<=0)return null
            val scale=minOf(1.0,MAX_EDGE.toDouble()/maxOf(width,height),
                sqrt(pixelBudget.toDouble()/(width.toDouble()*height)))
            var w=(width*scale).toInt().coerceIn(1,width)
            var h=(height*scale).toInt().coerceIn(1,height)
            // Keeping one row/column for very thin originals can round
            // the estimate up. Recheck the exact display cost.
            if(w.toLong()*h>pixelBudget){
                if(w>=h)w=(pixelBudget/h).coerceIn(1L,w.toLong()).toInt()
                else h=(pixelBudget/w).coerceIn(1L,h.toLong()).toInt()
            }
            return NexusArtPreviewExtent(w,h)
        }
    }
}
