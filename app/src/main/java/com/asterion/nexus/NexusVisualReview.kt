package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** The requested frame and the BEFORE edit controls are public. No dimensions,
 * labels or model options are inferred by consulting the AFTER raster. */
internal object NexusVisualReview {
    const val EMISSION="lossless-rgba-png/1"
    const val CHECK="reopen-progressive-rgba-png"
    const val create="progressive-creation"
    const val edit="protected-edit"
    const val guide="Family ⇥ request ⇥ expected instruction ⇥ width height ⇥ AFTER filename. For edits, insert BEFORE filename ⇥ region name ⇥ left top right bottom before AFTER. Use original pixels; right and bottom are exclusive."
    val conditions=setOf(create,edit)
    private fun numbers(text:String,n:Int):List<Int> = text.trim().split(Regex("\\s+")).map(String::toInt).also{
        require(it.size==n){guide}
    }
    fun controls(fields:List<String>):JSONObject {
        require(fields.size==4||fields.size==7){guide}
        val (w,h)=numbers(fields[2],2)
        require(NexusCanvasCapacity.pixels(w,h)>=1048576L){"Complete review needs a frame of at least one megapixel"}
        require(fields[1].lineSequence().none{it.trimStart().startsWith('@')}){"Use a plain instruction without scene markup"}
        val plan=JSONObject().put("width",w).put("height",h)
        if(fields.size==7){
            val rectangle=numbers(fields[5],4)
            val (l,t,r,b)=rectangle
            require(l in 0 until r&&r<=w&&t in 0 until b&&b<=h&&rectangle!=listOf(0,0,w,h)){
                "Choose a partial rectangle entirely inside the original"
            }
            require(fields[4].isNotBlank()){guide}
            plan.put("region",fields[4]).put("rect",JSONArray(rectangle))
        }
        return plan
    }
    fun condition(plan:JSONObject):String=if(plan.has("rect"))edit else create

    fun check(plan:JSONObject,grid:NexusCanvasCapacity.Grid):NexusCanvasCapacity.Plan{
        val width=plan.getInt("width");val height=plan.getInt("height")
        require(grid.w>=16&&grid.h>=16){"The signed PNG operation needs 16 samples per axis for regional observations"}
        require(width>grid.w*2&&height>grid.h*2){"Use frames larger than two signed windows in each direction"}
        val rect=plan.optJSONArray("rect")
        if(rect!=null){
            // Both the old and new acquired grids must contain an interior
            // editable sample and a protected sample after centre projection.
            fun coverage(tile:Int,extent:Int,first:Int,last:Int)=(0 until tile).count{i->
                ((2L*i+1)*extent/(2L*tile)).toInt() in first until last
            }
            val inside=coverage(grid.w,width,rect.getInt(0),rect.getInt(2))*coverage(grid.h,height,rect.getInt(1),rect.getInt(3))
            require(inside in 1 until grid.w*grid.h){"The selected region must leave editable and protected samples on both signed grids"}
        }
        return NexusCanvasCapacity.Plan(grid,width,height,rect!=null)
    }
    data class Allowance(val passes:Long,val reads:Long)
    fun allowance(c:Context,base:NexusPrivateReviewSource.Binding,pin:NexusPrivateReviewSource.Binding,
                  rows:JSONArray,signal:CancellationSignal,memory:Long):Allowance{
        val grids=listOf(base,pin).map{NexusCanvasCapacity.inspect(c,it,signal)}
        var units=1L;var total=0L;var largest=0L;var reopen=0L
        val emission=rows.getJSONObject(0).has("canvasEmission")
        for(i in 0 until rows.length()){
            signal.throwIfCanceled()
            val row=rows.getJSONObject(i)
            val spec=row.getJSONObject("canvas")
            require(row.has("canvasEmission")==emission&&(!emission||row.getString("canvasEmission")==EMISSION)){
                "All cases must use the same output check."
            }
            for(grid in grids){
                val plan=check(spec,grid)
                require(maxOf(plan.band,grid.w.toLong()*grid.h*1024)+(1L shl 20)<memory/5){
                    "Increase the review memory for the learned grid and overlapping scanline band"
                }
                units=maxOf(units,Math.addExact(plan.windows,4L))
                largest=maxOf(largest,plan.area)
            }
            val bytes=NexusCanvasCapacity.pixels(spec.getInt("width"),spec.getInt("height"))*4
            total=Math.addExact(total,if(spec.has("rect"))bytes*2 else bytes)
            if(emission){
                require((4L shl 20)<memory/5){"More free review memory is needed to reopen the final PNG."}
                val png=NexusCanvasCapacity.encoded(spec.getInt("width"),spec.getInt("height"))
                reopen=maxOf(reopen,Math.addExact(bytes,png))
            }
        }
        // Freeze verifies the originals; each arm reopens its pair, reads
        // both sides of each bilinear sample and observes every output row.
        return Allowance(units,Math.addExact(reopen,Math.addExact(total,Math.multiplyExact(128L,largest))))
    }
    fun scratch(rows:JSONArray):Long{
        var required=0L
        for(i in 0 until rows.length()){
            val frame=rows.getJSONObject(i).optJSONObject("canvas")?:continue
            val w=frame.getInt("width");val h=frame.getInt("height")
            val raster=4L*NexusCanvasCapacity.pixels(w,h)
            // Native reuses the idle refinement file, not a third copy.
            val spare=if(rows.getJSONObject(i).has("canvasEmission"))NexusCanvasCapacity.encoded(w,h) else raster
            required=maxOf(required,Math.addExact(raster,maxOf(raster,spare)))
        }
        return required
    }
}
