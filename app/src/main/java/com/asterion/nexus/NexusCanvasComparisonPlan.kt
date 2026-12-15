package com.asterion.nexus

import org.json.JSONObject

/**
 * A per-case resource ceiling. Each arm is issued separately against the
 * actual signed grid, never preallocated for all cases or all editions.
 * Prices include a bounded PNG scratch, journal, scanline band and repair.
 */
internal object NexusCanvasComparisonPlan {
    const val KEY="canvasWorkload"
    private const val SCHEMA="nexus.canvas-workload/1"
    private val p=NexusCorpusProtocol
    data class Total(val cases:Int,val windows:Long,val peak:Long,val band:Long)

    fun price(source:String,grid:NexusCanvasCapacity.Grid,w:Int,h:Int):JSONObject{
        require(p.sha.matches(source))
        var peak=0L;var windows=0L;var band=0L
        NexusVisualGrid.developments(grid.w,grid.h){x,y->
            val item=NexusCanvasCapacity.Plan(grid.copy(w=x,h=y),w,h,false)
            windows=maxOf(windows,item.windows)
            peak=maxOf(peak,item.peakFor(true))
            band=maxOf(band,item.band)
        }
        return JSONObject().put("schema",SCHEMA).put("original",source).put("width",w).put("height",h)
            .put("firstGridWidth",grid.w).put("firstGridHeight",grid.h)
            .put("arms",4).put("maxWindows",windows).put("maxPeak",peak).put("maxBand",band)
            .put("maxPng",NexusCanvasCapacity.encoded(w,h))
    }

    fun total(spec:JSONObject):Total{
        var count=0;var windows=0L;var peak=0L;var band=0L
        val cases=spec.getJSONArray("cases")
        for(i in 0 until cases.length()){
            val row=cases.getJSONObject(i)
            val plan=row.optJSONObject(KEY)?:continue
            count++
            windows=Math.addExact(windows,Math.multiplyExact(4L,plan.getLong("maxWindows")))
            peak=maxOf(peak,plan.getLong("maxPeak"))
            band=maxOf(band,plan.getLong("maxBand"))
        }
        return Total(count,windows,peak,band)
    }

    fun bind(row:JSONObject,grid:NexusCanvasCapacity.Grid):NexusCanvasCapacity.Plan {
        val item=row.getJSONObject(KEY)
        val w=row.getInt("width");val h=row.getInt("height")
        val x=item.getInt("firstGridWidth");val y=item.getInt("firstGridHeight")
        require(item.getString("schema")==SCHEMA&&item.getString("original")==row.getString("sha256")&&
            item.getInt("width")==w&&item.getInt("height")==h&&item.getInt("arms")==4&&
            row.getString("purpose") in setOf("preserve","novel"))
        require(grid.w==x&&grid.h==y||
            NexusVisualGrid.accepts(x,y)&&NexusVisualGrid.accepts(grid.w,grid.h)&&grid.w>=x&&grid.h>=y){
            "This grid is outside the approved non-shrinking comparison."
        }
        val plan=NexusCanvasCapacity.Plan(grid,w,h,false)
        require(plan.windows<=item.getLong("maxWindows")&&plan.peakFor(true)<=item.getLong("maxPeak")&&
            plan.band<=item.getLong("maxBand")&&plan.output==item.getLong("maxPng")){
            "The changed grid needs a new resource approval."
        }
        return plan
    }

    fun checkArm(row:JSONObject,arm:JSONObject){
        if(!row.has(KEY))return // prior signed cases retain their exact checks
        val canvas=arm.getJSONObject("canvas")
        val grid=NexusCanvasCapacity.Grid(canvas.getString("revision"),arm.getInt("width"),arm.getInt("height"))
        require(grid.revision==arm.getString("revision"))
        val plan=bind(row,grid)
        require(canvas.getString("workload")==p.digest(row.getJSONObject(KEY))&&
            canvas.getInt("gridWidth")==grid.w&&canvas.getInt("gridHeight")==grid.h&&
            canvas.getLong("windowAllowance")==plan.windows&&
            canvas.getJSONObject("scene").getLong("windowsObserved") in (plan.windows-2L)..plan.windows)
        NexusCanvasPngProof.requireBound(canvas,plan.width,plan.height)
    }
}
