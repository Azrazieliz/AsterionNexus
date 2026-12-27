package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Enact the exact file-owned coupled state law on the actual E04 clock.
 * A screen-displacement law is a field relative to the rest screen: it is
 * not the successive optical flow of an observed source. Unmapped internal
 * state participates in the signed equations, but is never invented as a
 * joint or interpreted as a world-space force. */
internal object NexusResponsiveMotion {
    private val p=NexusCorpusProtocol
    private val region=Regex("screen/([0-3])/([0-3])")
    fun accepts(row:JSONObject)=row.optString("profile")=="K06"&&
        !row.optBoolean("visual")&&row.optBoolean("responsiveMotion")&&!row.optBoolean("incomplete")
    fun pin(row:JSONObject)=JSONObject().apply{
        for(k in listOf("profile","namespace","revision","sha256","manifestChunk"))put(k,row.getString(k))
    }
    data class Field(val positions:List<Array<DoubleArray?>>,val paths:Map<String,Int>){
        fun at(frame:Int,x:Double,y:Double):DoubleArray?{
            if(x !in 0.0..1.0||y !in 0.0..1.0)return null
            val row=positions[frame]
            val u=(x*4-0.5).coerceIn(0.0,3.0);val v=(y*4-0.5).coerceIn(0.0,3.0)
            val ix=floor(u).toInt();val iy=floor(v).toInt()
            var a=0.0;var b=0.0;var mass=0.0
            for(dy in 0..1)for(dx in 0..1){
                val weight=(if(dx==0)1-(u-ix)else u-ix)*(if(dy==0)1-(v-iy)else v-iy)
                val point=row[(iy+dy).coerceAtMost(3)*4+(ix+dx).coerceAtMost(3)]?:continue
                a+=weight*point[0];b+=weight*point[1];mass+=weight
            }
            return if(mass>0.0)doubleArrayOf(a/mass,b/mass)else null
        }
    }
    private fun channels(drivers:JSONObject):Map<String,Int>{
        val result=linkedMapOf<String,Int>()
        val used=hashSetOf<Int>()
        for(id in drivers.keys().asSequence().sorted()){
            val d=drivers.getJSONObject(id)
            if(d.optString("basis")!="responsive-state"||d.optString("effect")!="displacement"||
                d.optString("frame")!="normalised-screen-xy-down"||d.optString("units")!="frame-fraction")continue
            val target=region.matchEntire(d.optString("target"))?:continue
            val initial=d.getJSONObject("response").getJSONArray("initial")
            require(initial.length()==2){"A screen displacement field needs two native channels"}
            val index=target.groupValues[1].toInt()*4+target.groupValues[2].toInt()
            require(used.add(index)){"The selected Motion has overlapping output channels for one screen region"}
            result[id]=index
        }
        require(result.isNotEmpty()){"This Motion has no authored responsive displacement in the selected rig's screen coordinate system"}
        return result
    }
    /** The signed law sees actual geometry and timing, plus any explicitly
     * authored context. Never guess wind, contact, force or hidden depth. */
    fun context(tree:E04PivotTree,frames:Int,fps:Int,source:JSONObject):JSONObject{
        return context(tree.parents.toList(),List(tree.count){i->List(3){tree.point(i,it)}},frames,fps,source)
    }
    fun context(parents:List<Int>,positions:List<List<Double>>,frames:Int,fps:Int,source:JSONObject):JSONObject{
        require(parents.size==positions.size&&parents.isNotEmpty()&&parents.indices.all{i->parents[i] in -1 until i&&positions[i].size==3&&positions[i].all(Double::isFinite)})
        val value=source.optJSONObject("context")?.let(p::copy)?:JSONObject()
        require(!value.has("rig")&&!value.has("shot")){"Authored Motion context collides with actual receiver context"}
        value.put("rig",JSONObject().put("frame","receiver-bind-space")
            .put("parents",JSONArray(parents))
            .put("positions",JSONArray(positions.map{JSONArray(it)})))
        value.put("shot",JSONObject().put("fps",fps).put("frames",frames)
            .put("duration",(frames-1).toDouble()/fps))
        return value
    }
    /** Each native block carries the exact preceding complete coupled state.
     * A block is an output-size tile, not a duration cap. The integrator's
     * time/state never resets at a tile boundary. */
    internal fun sample(drivers:JSONObject,context:JSONObject,frames:Int,fps:Int,loop:Boolean,
                        check:()->Unit={},invoke:(JSONObject)->JSONObject):Field{
        require(frames>=2&&fps>0)
        val paths=channels(drivers)
        val dimensions=drivers.keys().asSequence().filter{drivers.getJSONObject(it).optString("basis")=="responsive-state"}
            .associateWith{drivers.getJSONObject(it).getJSONObject("response").getJSONArray("initial").length()}
        require(dimensions.isNotEmpty()&&dimensions.values.all{it>0})
        val positions=ArrayList<Array<DoubleArray?>>(frames)
        var state:JSONObject?=null
        var offset=0
        fun verify(state:JSONObject):Array<DoubleArray?>{
            require(state.keys().asSequence().toSet()==dimensions.keys){"Native Motion changed the coupled state roster"}
            val output=arrayOfNulls<DoubleArray>(16)
            for((id,count) in dimensions){
                val v=state.getJSONArray(id);require(v.length()==count)
                val values=DoubleArray(count){v.getDouble(it).also{n->require(n.isFinite())}}
                paths[id]?.let{output[it]=values}
            }
            return output
        }
        var initial:JSONObject?=null
        // Size the result tile from the actual coupled channel count. Small
        // states use larger blocks; all requested frames are solved.
        val rowBytes=p.utf8(context.toString()).size.toLong()+dimensions.entries.sumOf{(id,n)->id.length.toLong()*4+n.toLong()*32+32}
        var tile=(512L*1024/rowBytes.coerceAtLeast(1)).coerceAtLeast(1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        while(offset<frames-1){
            check();val n=minOf(tile,frames-1-offset)
            val q=JSONObject().put("start",offset.toDouble()/fps).put("initialState",state?:JSONObject.NULL)
                .put("segments",JSONArray().put(JSONObject().put("duration",n.toDouble()/fps).put("steps",n).put("context",context)))
            val out=try{invoke(q)}catch(e:Exception){
                check()
                val reason=e.message.orEmpty()
                if(n>1&&(reason.contains("E_RESOURCE")||reason.contains("E_LIMIT")||reason.contains("E_BUDGET"))){
                    // Shrink only an attempted read/evaluation block. No
                    // state/frame was accepted, and no source was changed.
                    tile=maxOf(1,n/2);continue
                }
                throw e
            }
            require(out.getString("scope")=="task-state"&&out.getBoolean("receiverModified")==false)
            val samples=out.getJSONArray("frames");require(samples.length()==n+1)
            for(i in 0..n){
                check();val frame=samples.getJSONObject(i);val expected=(offset+i).toDouble()/fps
                require(abs(frame.getDouble("time")-expected)<=1e-8*max(1.0,abs(expected))){"Native Motion clock differs from the E04 frame clock"}
                val actual=frame.getJSONObject("state")
                val projected=verify(actual)
                if(i==0){
                    if(state!=null)require(p.same(state!!,actual)){"Native Motion changed the previous state"}
                    else initial=p.copy(actual)
                }
                if(offset==0||i>0)positions.add(projected)
            }
            state=out.getJSONObject("final")
            require(p.same(state!!,samples.getJSONObject(n).getJSONObject("state")))
            offset+=n
        }
        require(positions.size==frames)
        if(loop){
            val a=checkNotNull(initial);val z=checkNotNull(state)
            require(dimensions.all{(id,n)->(0 until n).all{i->
                val x=a.getJSONArray(id).getDouble(i);val y=z.getJSONArray(id).getDouble(i)
                abs(x-y)<=1e-8*max(1.0,max(abs(x),abs(y)))
            }}){"The selected responsive Motion does not return to its initial coupled state at this duration"}
        }
        return Field(positions,paths)
    }
    fun open(c:Context,row:JSONObject,tree:E04PivotTree,frames:Int,fps:Int,loop:Boolean,signal:CancellationSignal):Field{
        return open(c,row,tree.parents.toList(),List(tree.count){i->List(3){tree.point(i,it)}},frames,fps,loop,signal)
    }
    fun open(c:Context,row:JSONObject,parents:List<Int>,positions:List<List<Double>>,frames:Int,fps:Int,loop:Boolean,signal:CancellationSignal):Field{
        require(accepts(row));val exact=NexusKnowledgeFiles.requireStudySelection(c,row)
        return NexusVisualKnowledge.read(c,exact,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",exact.namespace).put("revision",exact.revision)
            val metadata=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(metadata.getBoolean("complete")&&metadata.getString("profile")=="K06"&&
                metadata.getString("namespace")==exact.namespace&&metadata.getString("revision")==exact.revision&&
                metadata.getString("manifestChunk")==row.getString("manifestChunk"))
            val exports=metadata.getJSONObject("exports");require(exports.has("motion.respond"))
            val id=exports.getJSONObject("asterion.profile").getString("object")
            val result=JSONObject(native.request(query("get").put("kind","objects").put("id",id)
                .put("pointer","/payload/data/motion").put("limit",1).toString()))
            val records=result.getJSONArray("records");require(result.getBoolean("complete")&&records.length()==1&&
                records.getJSONObject(0).getString("id")==id&&records.getJSONObject(0).getBoolean("present"))
            val motion=records.getJSONObject(0).getJSONObject("value")
            sample(motion.getJSONObject("drivers"),context(parents,positions,frames,fps,motion),frames,fps,loop,signal::throwIfCanceled){inputs->
                JSONObject(native.request(JSONObject().put("method","nativeInvoke").put("operation","motion.respond")
                    .put("inputs",inputs).toString())).getJSONObject("result")
            }
        }
    }
}
