package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Never estimate dimensions, the pivot, topology or skin weights from
 * the producer. The independent rig is opened only by the native reviewer. */
internal object NexusGeometryReview {
    const val guide="Family ⇥ original request ⇥ expected instruction ⇥ construction ⇥ reference joint name ⇥ produced joint name ⇥ axis X, Y or Z ⇥ turn in degrees ⇥ samples per longest side ⇥ reference GLB"
    const val directions="Choose an independent, self-contained GLB with one indexed triangular mesh and one bound skin. Use its model-space rest pose, not a screenshot. Match one moving joint by name to the expected output joint. The reviewer compares front and hidden surfaces from four directions at rest and after both opposed turns. This does not certify anatomy, identity, clothing or material quality."
    val axes=listOf("X","Y","Z")
    fun validate(reference:String,delivered:String,axis:String,degrees:Double,cells:Int){
        require(reference.isNotBlank()&&delivered.isNotBlank()&&axis in axes){"Name both joints and select a world axis."}
        require(degrees>0.0&&degrees<=90.0&&cells>=64){"Use a turn above zero and up to 90 degrees, and at least 64 samples per longest side."}
    }
    fun controls(fields:List<String>):JSONObject{
        val angle=fields[6].toDouble()
        val grid=fields[7].toInt()
        validate(fields[3],fields[4],fields[5],angle,grid)
        return JSONObject().put("referenceJoint",fields[3]).put("producedJoint",fields[4])
            .put("axis",fields[5]).put("degrees",angle).put("cells",grid)
    }
    data class Allowance(val bytes:Long,val work:Long)
    fun allowance(rows:JSONArray,memory:Long):Allowance{
        var bytes=0L
        var longest=0L
        for(i in 0 until rows.length()){
            val target=rows.getJSONObject(i).getJSONObject("target")
            val size=target.getLong("bytes")
            require(size in 1..memory/12){"The rig alone exceeds its observation workspace. Increase the memory allowance or choose a smaller independent rig."}
            bytes=Math.addExact(bytes,size)
            val cells=target.getLong("cells")
            longest=maxOf(longest,Math.multiplyExact(cells,cells))
        }
        return Allowance(bytes,Math.addExact(Math.multiplyExact(bytes,512L),Math.multiplyExact(longest,65536L)))
    }
}
