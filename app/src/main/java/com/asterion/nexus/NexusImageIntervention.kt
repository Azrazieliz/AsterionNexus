package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Full two-level factorial experiment on the progressive layout, using
 * separate development cases. Tensor handoffs live for one seed only.
 * Nothing from this path is an activatable edition or acceptance case. */
internal object NexusImageIntervention {
    private val p=NexusCorpusProtocol
    private fun pixels(hex:String,w:Int,h:Int):IntArray{
        require(w in 8..128&&h in 8..128&&hex.length==8*w*h)
        val data=IntArray(w*h){i->Integer.rotateRight(hex.substring(i*8,i*8+8).toLong(16).toInt(),8)}
        val bitmap=Bitmap.createBitmap(data,w,h,Bitmap.Config.ARGB_8888)
        return try{
            val small=Bitmap.createScaledBitmap(bitmap,32,32,true)
            try{IntArray(1024).also{small.getPixels(it,0,32,0,0,32,32)}}finally{if(small!==bitmap)small.recycle()}
        }finally{bitmap.recycle()}
    }

    private fun factorial(c:Context,pins:List<NexusPrivateReviewSource.Binding>,case:JSONObject,seed:String,
                          signal:CancellationSignal):List<JSONObject>{
        val contexts=mutableListOf<JSONObject>()
        val states=mutableListOf<JSONObject>()
        val errors=mutableListOf<JSONObject>()
        var grid:Pair<Int,Int>?=null
        for(stage in 0..2)for(pin in pins){
            signal.throwIfCanceled()
            NexusVisualKnowledge.read(c,pin,signal){native->
                for(i in 0 until (1 shl stage)){
                    signal.throwIfCanceled()
                    val q=JSONObject().put("method","nativeCanvas").put("expected",pin.revision)
                        .put("width",case.getInt("width")).put("height",case.getInt("height"))
                        .put("x",0).put("y",0).put("seed",seed).put("instruction",case.getString("brief"))
                        .put("knowledge",JSONArray())
                    when(stage){
                        0->q.put("mode","contextProbe")
                        1->q.put("mode","flowProbe").put("brief",contexts[i])
                        else->q.put("mode","decodeProbe").put("state",states[i])
                    }
                    val result=JSONObject(native.request(q.toString()))
                    require(result.getString("revision")==pin.revision)
                    when(stage){
                        0->contexts.add(result.getJSONObject("brief"))
                        1->states.add(result.getJSONObject("state"))
                        else->{
                            val size=result.getInt("width") to result.getInt("height")
                            require(grid==null||grid==size)
                            grid=size
                            val rgba=result.getString("rgba")
                            val values=pixels(rgba,size.first,size.second)
                            errors.add(NexusImageComparison.errors(values,case.getString("rgba")))
                        }
                    }
                }
            }
        }
        require(errors.size==8)
        return errors
    }

    fun diagnose(c:Context,previous:NexusPrivateReviewSource.Binding,trial:NexusPrivateReviewSource.Binding,
                 cases:List<JSONObject>,signal:CancellationSignal):JSONObject{
        require(cases.size in 2..6&&cases.all{it.getString("purpose")=="diagnostic"})
        val roles=listOf("native-conditioning",if(trial.profile=="E02")"realistic-image-flow" else "image-flow","codec")
        val results=JSONArray()
        val objectives=NexusImageComparison.dimensions
        val gains=Array(3){mutableMapOf<String,MutableSet<String>>()}
        val harms=Array(3){mutableMapOf<String,MutableSet<String>>()}
        val unsafe=BooleanArray(3)
        val collisions=IntArray(3)
        for(case in cases){
            val sha=case.getString("sha256")
            val streams=(0..1).map{stream->
                val seed=p.digest("nexus.layout-intervention/1/$sha/$stream")
                val rows=factorial(c,listOf(previous,trial),case,seed,signal)
                results.put(JSONObject().put("case",sha).put("seed",seed).put("arms",JSONArray(rows)))
                rows
            }
            for(i in roles.indices){
                val bit=1 shl i
                for(field in objectives){
                    // Contrast every matched pair, including the reverted
                    // head in the otherwise complete candidate. A sign
                    // reversal is an interaction, not an isolated cause.
                    val diffs=streams.flatMap{arms->
                        (0..7).filter{(it and bit)==0}.map{j->
                            arms[j or bit].getLong(field)-arms[j].getLong(field)
                        }
                    }
                    if(diffs.any{it>0}&&diffs.any{it<0})collisions[i]++
                    if(diffs.all{it<0})gains[i].getOrPut(field){mutableSetOf()}.add(sha)
                    if(diffs.all{it>0})harms[i].getOrPut(field){mutableSetOf()}.add(sha)
                    if(streams.any{it[bit].getLong(field)>it[0].getLong(field)})unsafe[i]=true
                }
            }
        }
        val effects=JSONArray()
        val candidates=mutableListOf<String>()
        for(i in roles.indices){
            val better=gains[i].filterValues{it.size>=2}.keys.toList()
            val worse=harms[i].filterValues{it.size>=2}.keys.toList()
            if(!unsafe[i]&&better.isNotEmpty()&&worse.isEmpty())candidates.add(roles[i])
            effects.put(JSONObject().put("component",roles[i]).put("improved",JSONArray(better))
                .put("worsened",JSONArray(worse)).put("signReversals",collisions[i]).put("isolatedRegression",unsafe[i]))
        }
        return JSONObject().put("schema","nexus.layout-intervention/1").put("rolesLowBitFirst",JSONArray(roles))
            .put("measurements",results).put("effects",effects).put("selectiveRetry",candidates.singleOrNull())
            .put("scope","Matched layout interventions on diagnostic works only. A selected component requires new approved learning and comparison.")
    }
}
