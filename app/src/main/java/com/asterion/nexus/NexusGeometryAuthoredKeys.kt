package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Explicit owner-authored local keyframes. This is editable pose data,
 * never an inferred action or a learned E04 motion law. */
internal object NexusGeometryAuthoredKeys {
    const val SCHEMA="asterion.e03-authored-editable-keys/1"
    fun rotation(x:Double,y:Double,z:Double):List<Double>{
        require(listOf(x,y,z).all{it.isFinite()}){"Use finite rotation angles"}
        fun half(degrees:Double)=Math.toRadians(Math.IEEEremainder(degrees,360.0))/2
        val a=half(x);val b=half(y);val c=half(z)
        val sx=sin(a);val cx=cos(a);val sy=sin(b);val cy=cos(b);val sz=sin(c);val cz=cos(c)
        // Intrinsic local XYZ: qz * qy * qx.
        val q=listOf(sx*cy*cz-cx*sy*sz,cx*sy*cz+sx*cy*sz,cx*cy*sz-sx*sy*cz,cx*cy*cz+sx*sy*sz)
        val n=sqrt(q.sumOf{it*it})
        return q.map{it/n}
    }
    fun plan(source:String,rig:String,frames:Int,fps:Int,keys:Map<Pair<Int,Int>,List<Double>>):JSONObject{
        require(NexusCorpusProtocol.sha.matches(source)&&NexusCorpusProtocol.sha.matches(rig)&&frames>0&&fps>0&&keys.isNotEmpty())
        val grouped=keys.entries.groupBy{it.key.first}.toSortedMap()
        val tracks=JSONArray()
        for((node,rows) in grouped){
            require(node>=0)
            val actual=JSONArray()
            for((index,rotation) in rows.sortedBy{it.key.second}){
                require(index.second in 0 until frames){"A selected keyframe is outside the chosen duration"}
                require(rotation.size==4&&rotation.all{it.isFinite()}&&kotlin.math.abs(rotation.sumOf{it*it}-1.0)<=1e-5)
                actual.put(JSONObject().put("frame",index.second).put("rotation",JSONArray(rotation)))
            }
            tracks.put(JSONObject().put("node",node).put("keys",actual))
        }
        return JSONObject().put("schema",SCHEMA).put("sourceSha256",source).put("rigDigest",rig)
            .put("frames",frames).put("fps",fps).put("tracks",tracks)
    }
}
