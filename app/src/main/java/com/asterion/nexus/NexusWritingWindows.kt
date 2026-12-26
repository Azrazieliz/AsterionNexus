package com.asterion.nexus

import android.content.Context
import org.json.JSONObject

/** Recreate serving extents from the pinned asset on every opening. Only
 * token axes change. Acquisition examples and parameter shapes stay fixed. */
internal object NexusWritingWindows {
    val choices=listOf(2944 to 256,4096 to 512,6144 to 1024,8192 to 2048)
    /** The historical options are defaults, not a context ceiling. Actual
     * dimensions are admitted by the native architecture and device grants. */
    fun valid(pair:Pair<Int,Int>)=pair.first>=2944&&pair.second>=256&&pair.first%128==0&&pair.second%128==0
    fun dimensions(request:JSONObject):Pair<Int,Int>{
        val programs=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("programs")
        fun n(key:String)=programs.getJSONObject(key).getJSONObject("inputs").getJSONObject("tokens")
            .getJSONArray("shape").getInt(1)
        return n("request-encoder") to n("request-decoder")
    }
    fun adapt(c:Context,request:JSONObject,signed:JSONObject?,previous:JSONObject?){
        val next=if(signed!=null)dimensions(signed) else {
            val prior=previous?.let(::dimensions)?:choices.first()
            require(valid(prior)){"The acquired Writing topology differs from this curriculum"}
            val desired=NexusIntegratedExecutables.writingWindow(c)
            maxOf(prior.first,desired.first) to maxOf(prior.second,desired.second)
        }
        val focus=if(signed!=null)signed.getJSONObject("authority").optString("refinementFocus").takeIf{it.isNotBlank()}
            else NexusIntegratedExecutables.focus(c,"E07")
        if(focus!=null){
            require(focus in NexusGenesisWriting.focuses&&(previous!=null||signed!=null))
            request.getJSONObject("authority").put("refinementFocus",focus)
        }
        remap(request,next)
    }
    internal fun remap(request:JSONObject,next:Pair<Int,Int>){
        require(valid(next)&&dimensions(request)==choices.first())
        if(next==choices.first())return
        val architecture=request.getJSONObject("proposal").getJSONObject("architecture")
        val programs=architecture.getJSONObject("programs")
        for(key in listOf("request-encoder","request-decoder")){
            val encoder=key=="request-encoder"
            val graph=programs.getJSONObject(key)
            val inputs=graph.getJSONObject("inputs")
            inputs.getJSONObject("tokens").getJSONArray("shape").put(1,if(encoder)next.first else next.second)
            if(!encoder){
                inputs.getJSONObject("native").getJSONArray("shape").put(1,next.first)
                inputs.getJSONObject("native_mask").getJSONArray("shape").put(3,next.first)
            }
            val nodes=graph.getJSONArray("nodes")
            for(i in 0 until nodes.length()){
                val row=nodes.getJSONObject(i)
                val context=encoder||row.getJSONArray("inputs").optString(0)=="native"
                val shape=row.getJSONArray("shape")
                val axis=if(shape.length()==4)3 else 1
                require(shape.getInt(axis)==if(context)2944 else 256)
                val length=if(context)next.first else next.second
                shape.put(axis,length)
                val attrs=row.optJSONObject("attrs")
                attrs?.optJSONArray("shape")?.put(axis,length)
                if(row.getString("op")=="position_grid")checkNotNull(attrs).getJSONArray("spatial").put(0,length)
            }
        }
        if(next !in choices){
            // Exact declared activation bounds for the remapped topology.
            // These declarations are not memory reservations; native admit
            // independently checks the current authorized hardware/store.
            val limits=architecture.getJSONObject("limits")
            fun elements(shape:org.json.JSONArray):Long=(0 until shape.length()).fold(1L){n,i->Math.multiplyExact(n,shape.getLong(i).also{require(it>0)})}
            var largest=limits.getLong("maximum_tensor_elements")
            var complete=limits.getLong("maximum_total_elements")
            for(name in programs.keys()){
                val graph=programs.getJSONObject(name);var total=0L
                fun add(row:JSONObject){val n=elements(row.getJSONArray("shape"));largest=maxOf(largest,n);total=Math.addExact(total,n)}
                for(kind in listOf("inputs","parameters")){
                    val rows=graph.getJSONObject(kind)
                    for(key in rows.keys())add(rows.getJSONObject(key))
                }
                val rows=graph.getJSONArray("nodes")
                for(i in 0 until rows.length())add(rows.getJSONObject(i))
                complete=maxOf(complete,total)
            }
            limits.put("maximum_tensor_elements",largest).put("maximum_total_elements",complete)
        }

    }
}
