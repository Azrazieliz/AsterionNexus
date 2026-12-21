package com.asterion.nexus

import org.json.JSONObject

/** Exact study-space geometry; the saved APNG is only a separate preview. */
internal object NexusMotionObservationGeometry {
    data class Extent(val width:Int,val height:Int,val originals:Boolean){
        fun origin(track:JSONObject):Pair<Float,Float>{
            val actual=track.optJSONArray("extent")
            if(originals||actual!=null){
                require(actual?.length()==2&&actual.getInt(0)==width&&actual.getInt(1)==height)
            }
            val pixels=track.getJSONArray("originPixels")
            require(pixels.length()==2)
            val x=pixels.getInt(0)
            val y=pixels.getInt(1)
            require(x in 0 until width&&y in 0 until height)
            return x.toFloat()/width to y.toFloat()/height
        }
    }

    fun extent(motion:JSONObject):Extent {
        val evidence=motion.optJSONObject("correspondence")?:return Extent(32,32,false)
        require(evidence.getString("schema")==NexusOriginalMotionRasters.TRANSPORT&&!evidence.getBoolean("previewUsedAsEvidence"))
        val source=evidence.getJSONArray("sourceExtent")
        require(source.length()==2)
        val width=source.getInt(0)
        val height=source.getInt(1)
        require(width in 12..1048576&&height in 12..1048576)
        return Extent(width,height,true)
    }
}
