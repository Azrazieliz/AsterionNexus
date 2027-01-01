package com.asterion.nexus

import org.json.JSONObject

/**
 * Count actual acquired values in a physically reopened signed closure.
 * Graph templates and static numbers are not learned-state evidence. A
 * tensor used by several heads is counted once for its model/owned name;
 * distinct logical slots can legitimately contain identical bytes.
 */
internal class NexusExecutableParameterInventory {
    private data class Tensor(val sha256:String,val bytes:Long)
    private val slots=linkedMapOf<Pair<String,String>,Tensor>()
    fun add(model:String,name:String,sha256:String,bytes:Long){
        require(NexusCorpusProtocol.sha.matches(model)&&NexusCorpusProtocol.sha.matches(sha256)&&
            name.isNotBlank()&&bytes>0L&&bytes%4L==0L)
        val tensor=Tensor(sha256,bytes)
        val previous=slots.putIfAbsent(model to name,tensor)
        require(previous==null||previous==tensor){"A signed learned tensor changed between operation heads"}
    }
    val logicalBytes get()=slots.values.fold(0L){total,t->Math.addExact(total,t.bytes)}
    val values get()=logicalBytes/4L
    val parameters get()=slots.size
}

internal object NexusExecutableArchitecture {
    data class Template(val valueSlots:Long,val trainableValueSlots:Long)
    /** Counts the actual supplied architecture's positions, not trained weights
     * or an arbitrary model-size objective. Kept separate on every read. */
    fun template(raw:JSONObject,profile:String):Template {
        val arch=raw.getJSONObject("architecture")
        require(arch.getString("profile")==profile)
        val parameters=arch.getJSONObject("parameters")
        var count=0L;var trainable=0L
        for(name in parameters.keys()){
            val row=parameters.getJSONObject(name); val dims=row.getJSONArray("shape")
            var n=1L
            for(i in 0 until dims.length()){
                val axis=dims.get(i);require(axis is Int||axis is Long)
                val size=dims.getLong(i);require(size>0L)
                n=Math.multiplyExact(n,size)
            }
            count=Math.addExact(count,n)
            if(row.getBoolean("trainable"))trainable=Math.addExact(trainable,n)
        }
        return Template(count,trainable)
    }

}
