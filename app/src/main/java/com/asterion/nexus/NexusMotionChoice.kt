package com.asterion.nexus

import org.json.JSONObject

/** Compact selector facts only. The native consumer reopens the actual
 * signed observations and verifies all shared tracks before any transfer. */
internal data class E04MotionChoice(val hz:Int,val frames:Int,val periodic:Boolean?,val grid:Int?){
    private val known get()=hz in 1..240&&frames>=4&&periodic!=null
    fun label():String{
        if(!known)return "Timing not indexed · checked when opening the study"
        val duration=if(periodic==true)"loop · ${frames-1} intervals" else "finite"
        val area=when(grid){
            null->"region unknown"
            65535->"full field"
            else->(0..3).joinToString(" / "){row->
                (0..3).joinToString(""){col->if(grid and (1 shl (row*4+col))!=0)"■" else "·"}
            }
        }
        return "$hz fps · $frames observed frames · $duration · $area"
    }
    companion object{
        fun read(row:JSONObject):E04MotionChoice{
            val motion=row.optJSONObject("comparison")?.optJSONObject("motion")
            return E04MotionChoice(row.optInt("clockHz").takeIf{it>0}?:motion?.optInt("clockHz")?:0,
                row.optInt("motionFrames").takeIf{it>0}?:motion?.optJSONArray("phase")?.length()?:0,
                row.opt("motionCycle") as? Boolean?:motion?.optJSONObject("cycle")?.opt("allDriversPeriodic") as? Boolean,
                (row.optInt("motionRegions").takeIf{it>0}?:motion?.optInt("regionMask"))?.takeIf{it in 1..65535})
        }
        fun advice(rows:List<JSONObject>):String{
            if(rows.distinctBy{it.getString("namespace")}.size!=rows.size)
                return "Choose only one revision of each Motion study."
            val choices=rows.map{read(it)}
            if(choices.any{!it.known||it.grid==null})return "Some studies lack timing or region details. The signed movement still needs to agree."
            if(choices.distinctBy{Triple(it.hz,it.frames,it.periodic)}.size>1)
                return "These clocks differ. Match observed frame count, rate and loop policy, or choose a single study."
            var overlap=0;var used=0
            for(item in choices){
                val mask=checkNotNull(item.grid)
                overlap=overlap or (mask and used);used=used or mask
            }
            return if(overlap==0)"Separate regions · the shared clock is required. The actual tracks will be checked."
                else "Shared regions: "+(0..15).filter{overlap and (1 shl it)!=0}
                    .joinToString{(it/4+1).toString()+":"+(it%4+1)}+" (row:column). Measured movement must match."
        }
    }
}
