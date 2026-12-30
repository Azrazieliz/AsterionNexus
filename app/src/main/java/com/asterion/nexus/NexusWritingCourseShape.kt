package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Acquisition positions have no learned position table: the teaching graph
 * builds its position grid from an actual token axis. Expand those axes only,
 * not width, vocabulary, parameter shapes or the serving graph. A full longer
 * field remains one genuine observed semantic example. */
internal object NexusWritingCourseShape {
    private const val BASE=256
    private val roles=NexusTextSpecialistSchedule.writingRoles
    fun adapt(architecture:JSONObject,extent:Int){
        require(extent>=BASE&&extent%128==0)
        if(extent==BASE)return
        val programs=architecture.getJSONObject("programs")
        fun scaled(value:Int):Int{
            require(value in listOf(BASE,2*BASE,3*BASE))
            return Math.multiplyExact(value/BASE,extent)
        }
        for(role in roles){
            val graph=programs.getJSONObject(role)
            val inputs=graph.getJSONObject("inputs")
            for(key in inputs.keys()){
                val shape=inputs.getJSONObject(key).getJSONArray("shape")
                require(shape.length()==2&&shape.getInt(0)==1&&shape.getInt(1)==BASE)
                shape.put(1,extent)
            }
            val nodes=graph.getJSONArray("nodes")
            for(i in 0 until nodes.length()){
                val node=nodes.getJSONObject(i);val shape=node.getJSONArray("shape")
                val op=node.getString("op")
                val axis=when(shape.length()){
                    4->3 // exact 1x1x1xT attention padding
                    3->if(shape.getInt(1) in listOf(BASE,2*BASE,3*BASE))1 else
                        if(role=="semantic-entailment"&&op=="reshape"&&shape.getInt(1)==1&&shape.getInt(2)==BASE)2 else -1
                    2->if(op=="not_equal"||op=="concat")1 else -1 // do not resize pooled hidden width or label count
                    else->-1
                }
                if(axis>=0){
                    val next=scaled(shape.getInt(axis));shape.put(axis,next)
                    node.optJSONObject("attrs")?.optJSONArray("shape")?.let{attrs->
                        require(attrs.length()==shape.length());attrs.put(axis,next)
                    }
                    if(op=="position_grid")node.getJSONObject("attrs").getJSONArray("spatial").put(0,next)
                }
            }
        }
        val limits=architecture.getJSONObject("limits")
        fun elements(shape:JSONArray)= (0 until shape.length()).fold(1L){a,i->Math.multiplyExact(a,shape.getLong(i).also{require(it>0)})}
        var largest=limits.getLong("maximum_tensor_elements")
        var complete=limits.getLong("maximum_total_elements")
        for(name in programs.keys()){
            val graph=programs.getJSONObject(name);var total=0L
            fun add(row:JSONObject){val n=elements(row.getJSONArray("shape"));largest=maxOf(largest,n);total=Math.addExact(total,n)}
            for(kind in listOf("inputs","parameters")){val rows=graph.getJSONObject(kind);for(key in rows.keys())add(rows.getJSONObject(key))}
            val rows=graph.getJSONArray("nodes");for(i in 0 until rows.length())add(rows.getJSONObject(i))
            complete=maxOf(complete,total)
        }
        limits.put("maximum_tensor_elements",largest).put("maximum_total_elements",complete)
    }
}
