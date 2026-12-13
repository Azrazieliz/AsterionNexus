package com.asterion.nexus

import android.content.Context
import org.json.JSONObject

/** Recreate serving extents from the pinned asset on every opening. Only
 * token axes change. Acquisition examples and parameter shapes stay fixed. */
internal object NexusWritingWindows {
    val choices=listOf(2944 to 256,4096 to 512,6144 to 1024,8192 to 2048)
    fun dimensions(request:JSONObject):Pair<Int,Int>{
        val programs=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("programs")
        fun n(key:String)=programs.getJSONObject(key).getJSONObject("inputs").getJSONObject("tokens")
            .getJSONArray("shape").getInt(1)
        return n("request-encoder") to n("request-decoder")
    }
    fun adapt(c:Context,request:JSONObject,signed:JSONObject?,previous:JSONObject?){
        val next=if(signed!=null)dimensions(signed) else {
            val prior=previous?.let{choices.indexOf(dimensions(it))}?:0
            require(prior>=0){"The acquired Writing topology differs from this curriculum"}
            choices[maxOf(prior,NexusIntegratedExecutables.writingExtent(c))]
        }
        require(next in choices&&dimensions(request)==choices.first())
        val focus=if(signed!=null)signed.getJSONObject("authority").optString("refinementFocus").takeIf{it.isNotBlank()}
            else NexusIntegratedExecutables.focus(c,"E07")
        if(focus!=null){
            require(focus in NexusGenesisWriting.focuses&&(previous!=null||signed!=null))
            request.getJSONObject("authority").put("refinementFocus",focus)
        }
        if(next==choices.first())return
        val programs=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("programs")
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
    }
}
