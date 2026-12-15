package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Never estimate dimensions, the pivot, topology or skin weights from
 * the producer. The independent rig is opened only by the native reviewer. */
internal object NexusGeometryReview {
    const val MATERIAL_CHECK="compare-reopened-glb-material-views"
    const val TEXTURED="Geometry + material"
    const val OBSERVATION="textured-surface/1"
    const val guide="Family ⇥ original request ⇥ expected instruction ⇥ construction ⇥ reference joint name ⇥ produced joint name ⇥ axis X, Y or Z ⇥ turn in degrees ⇥ samples per longest side (e.g. 128 or 128 material) ⇥ reference GLB"
    const val directions="Choose an independent, self-contained GLB with one indexed triangular mesh and one bound skin. Use its model-space rest pose, not a screenshot. Match one moving joint by name to the expected output joint. The reviewer compares front and hidden surfaces from four directions at rest and after both opposed turns. Choose Geometry + material for every case to compare four unlit views of the embedded base-color texture on its actual UVs. Use a textured reference with visible color variation. This does not certify anatomy, identity, lighting or artistic quality."
    val axes=listOf("X","Y","Z")
    fun validate(reference:String,delivered:String,axis:String,degrees:Double,cells:Int){
        require(reference.isNotBlank()&&delivered.isNotBlank()&&axis in axes){"Name both joints and select a world axis."}
        require(degrees>0.0&&degrees<=90.0&&cells>=64){"Use a turn above zero and up to 90 degrees, and at least 64 samples per longest side."}
    }
    fun controls(fields:List<String>):JSONObject{
        val angle=fields[6].toDouble()
        val material=fields[7].endsWith(" material")
        val grid=fields[7].removeSuffix(" material").toInt()
        validate(fields[3],fields[4],fields[5],angle,grid)
        return JSONObject().put("referenceJoint",fields[3]).put("producedJoint",fields[4])
            .put("axis",fields[5]).put("degrees",angle).put("cells",grid)
            .also{if(material)it.put("materialViews",OBSERVATION)}
    }
    fun requiresMaterial(contract:JSONObject):Boolean{
        val checks=contract.optJSONObject("capabilities")?.optJSONObject("produce/geometry")?.optJSONArray("exactChecks")?:return false
        return (0 until checks.length()).any{checks.getString(it)==MATERIAL_CHECK}
    }
    data class Allowance(val bytes:Long,val work:Long)
    fun allowance(rows:JSONArray,memory:Long):Allowance{
        var bytes=0L
        var longest=0L
        var materialGrids=0L
        var textured=0
        for(i in 0 until rows.length()){
            val target=rows.getJSONObject(i).getJSONObject("target")
            val size=target.getLong("bytes")
            require(size in 1..memory/12){"The rig alone exceeds its observation workspace. Increase the memory allowance or choose a smaller independent rig."}
            bytes=Math.addExact(bytes,size)
            val cells=target.getLong("cells")
            val square=Math.multiplyExact(cells,cells)
            longest=maxOf(longest,square)
            if(target.has("materialViews")){
                require(target.getString("materialViews")==OBSERVATION)
                // Four saved RGBA views plus one live raster (RGBA, depth,
                // face id and opacity). The native reader separately meters
                // the decoded mesh, texture pyramid and fragment workload.
                require(cells>=64&&square<=0xffffffffL/4&&square<=(memory/3-size)/29L){
                    "The material views alone exceed the observation workspace. Choose a smaller grid or allow more memory."
                }
                textured++
                materialGrids=Math.addExact(materialGrids,square)
            }
        }
        require(textured==0||textured==rows.length()){
            "Choose Geometry + material for every case in this review, or Geometry alone for all of them."
        }
        val geometry=Math.addExact(Math.multiplyExact(bytes,512L),Math.multiplyExact(longest,65536L))
        // Admission measures every held rig. A later matched step measures
        // one held rig and one actual output at that same resolution.
        val material=if(textured==0)0L else Math.multiplyExact(Math.addExact(materialGrids,longest),4096L)
        return Allowance(bytes,Math.addExact(geometry,material))
    }
}
