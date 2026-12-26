package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ln
import kotlin.math.sqrt

/** Independently measure phase-insensitive spectral magnitude, RMS and local
 * articulation using only the actual selected mono PCM interval. The fixed
 * Q20 basis is read from the exact authored graph, not predicted or learned
 * from the sample. No phone, speaker identity or pronunciation is inferred. */
internal class NexusVoiceSpectralObservation(template:JSONObject){
    private data class Band(val window:Int,val hop:Int,val count:Int,val basis:DoubleArray,val targets:JSONObject)
    private data class Envelope(val source:String,val kind:String,val target:String,val bins:Int)
    private val bands=ArrayList<Band>()
    private val envelopes=ArrayList<Envelope>()
    init{
        val graph=template.getJSONObject("architecture").getJSONObject("programs").getJSONObject("voice.waveform-continuation")
        val nodes=graph.getJSONArray("nodes")
        val projection=template.getJSONArray("projection")
        for(i in 0 until projection.length()){
            val row=projection.getJSONObject(i)
            val kind=row.getString("kind")
            if(kind=="quadrature"){
                val w=row.getInt("window");val hop=row.getInt("hop");val k=row.getInt("bands")
                val node=(0 until nodes.length()).map(nodes::getJSONObject).single{it.getString("id")==row.getString("basis")}
                val shape=node.getJSONArray("shape");val values=node.getJSONObject("attrs").getJSONArray("values")
                require(node.getString("op")=="constant"&&shape.length()==3&&shape.getInt(0)==2*k&&shape.getInt(1)==1&&shape.getInt(2)==w)
                require(w>1&&hop>0&&k>0&&values.length()==2*k*w)
                val basis=DoubleArray(values.length()){i->
                    values.getLong(i).also{v->require(v in -(1L shl 20)..(1L shl 20))}/(1L shl 20).toDouble()
                }
                bands.add(Band(w,hop,k,basis,row.getJSONObject("targets")))
            }else{
                require(kind in setOf("energy","articulation")&&row.getString("source") in setOf("prefix","future"))
                envelopes.add(Envelope(row.getString("source"),kind,row.getString("target"),row.getInt("bins")))
            }
        }
        check(bands.isNotEmpty()&&envelopes.isNotEmpty())
    }
    private fun magnitude(power:Double):Double=ln(1.0+32.0*sqrt(power+1e-8))
    private fun tensor(shape:List<Int>,values:DoubleArray)=JSONObject().put("shape",JSONArray(shape)).put("dtype","f32le")
        .put("values",JSONArray(values.toList()))
    private fun spectrum(data:FloatArray,b:Band):JSONObject{
        val frames=(data.size-b.window)/b.hop+1
        require(frames>0)
        val out=DoubleArray(b.count*frames)
        for(k in 0 until b.count)for(frame in 0 until frames){
            val start=frame*b.hop;var a=0.0;var z=0.0
            for(i in 0 until b.window){
                val x=data[start+i].toDouble()
                a+=x*b.basis[k*b.window+i]
                z+=x*b.basis[(k+b.count)*b.window+i]
            }
            out[k*frames+frame]=magnitude(a*a+z*z)
        }
        return tensor(listOf(1,b.count,frames),out)
    }
    private fun envelope(data:FloatArray,e:Envelope):JSONObject{
        val samples=if(e.kind=="articulation")FloatArray(data.size-1){data[it+1]-data[it]}else data
        val out=DoubleArray(e.bins)
        for(i in out.indices){
            val a=i*samples.size/e.bins;val z=((i+1)*samples.size+e.bins-1)/e.bins
            require(z>a&&z<=samples.size)
            var power=0.0
            for(j in a until z){val x=samples[j].toDouble();power+=x*x}
            out[i]=magnitude(power/(z-a))
        }
        return tensor(listOf(1,e.bins,1),out)
    }
    fun bind(fields:JSONObject,prefix:FloatArray,future:FloatArray){
        require(prefix.isNotEmpty()&&prefix.size==future.size&&prefix.all{it.isFinite()&&it in -1f..1f}&&future.all{it.isFinite()&&it in -1f..1f})
        for(b in bands){
            fields.put(b.targets.getString("prefix"),spectrum(prefix,b))
            fields.put(b.targets.getString("future"),spectrum(future,b))
        }
        for(e in envelopes)fields.put(e.target,envelope(if(e.source=="prefix")prefix else future,e))
    }
}
