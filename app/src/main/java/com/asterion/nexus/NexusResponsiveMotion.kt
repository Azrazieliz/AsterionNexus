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
        !row.optBoolean("visual")&&!row.optBoolean("incomplete")&&
        (row.optBoolean("responsiveMotion")||row.optBoolean("temporalMotion"))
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
    /** Authored harmonic/periodic and finite laws already own their exact
     * displacement in the same screen frame as responsive fields. They are
     * not optical flow: sample absolute state on the actual E04 clock. */
    private fun temporalChannels(drivers:JSONObject):Map<String,Int>{
        val result=linkedMapOf<String,Int>()
        for(id in drivers.keys().asSequence().sorted()){
            val d=drivers.getJSONObject(id)
            if(d.optString("basis") !in setOf("harmonic","periodic-cubic","finite-linear","finite-hermite")||
                d.optString("effect")!="displacement"||d.optString("frame")!="normalised-screen-xy-down"||d.optString("units")!="frame-fraction")continue
            val target=region.matchEntire(d.optString("target"))?:continue
            result[id]=target.groupValues[1].toInt()*4+target.groupValues[2].toInt()
        }
        return result
    }
    fun hasTemporal(drivers:JSONObject)=temporalChannels(drivers).isNotEmpty()
    internal fun hasResponsive(drivers:JSONObject)=drivers.keys().asSequence().any{id->
        val d=drivers.getJSONObject(id);d.optString("basis")=="responsive-state"&&d.optString("effect")=="displacement"&&
            d.optString("frame")=="normalised-screen-xy-down"&&d.optString("units")=="frame-fraction"&&region.matches(d.optString("target"))
    }
    internal fun sampleTemporal(drivers:JSONObject,frames:Int,fps:Int,loop:Boolean,check:()->Unit={},sink:MutableList<Array<DoubleArray?>>?=null,invoke:(JSONObject)->JSONObject):Field{
        require(frames>=2&&fps>0)
        val paths=temporalChannels(drivers);require(paths.isNotEmpty()){"No authored temporal screen-displacement channel"}
        val positions=sink?:ArrayList<Array<DoubleArray?>>(frames)
        val roster=drivers.keys().asSequence().toSet()
        val opening=hashMapOf<String,DoubleArray>();val closing=hashMapOf<String,DoubleArray>()
        // Batch the real native output; all frames are evaluated, including
        // finite intervals outside support. The tile is not a duration cap.
        var tile=(512L*1024/(roster.size.toLong()*384+128)).coerceAtLeast(1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        var offset=0
        while(offset<frames){
            check();val n=minOf(tile,frames-offset);val times=List(n){j->(offset+j).toDouble()/fps}
            val out=try{invoke(JSONObject().put("times",JSONArray(times)))}catch(e:Exception){
                check();if(n>1&&listOf("E_RESOURCE","E_LIMIT","E_BUDGET").any{e.message.orEmpty().contains(it)}){tile=maxOf(1,n/2);continue};throw e
            }
            require(out.getString("scope")=="task-state"&&!out.getBoolean("receiverModified"))
            val rows=out.getJSONArray("drivers");require(rows.length()==roster.size)
            val samples=Array(n){arrayOfNulls<DoubleArray>(16)};val seen=hashSetOf<String>()
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val id=row.getString("id")
                require(id in roster&&seen.add(id)){"Native temporal Motion changed the signed driver roster"}
                val source=drivers.getJSONObject(id)
                require(row.optString("target")==source.optString("target")&&row.optString("frame")==source.optString("frame")&&row.optString("units")==source.optString("units"))
                val region=paths[id]?:continue
                val values=row.getJSONArray("samples");require(values.length()==n)
                for(j in 0 until n){
                    check();val sample=values.getJSONObject(j)
                    require(abs(sample.getDouble("time")-times[j])<=1e-8*max(1.0,abs(times[j])))
                    val state=sample.getString("state")
                    if(state=="out-of-observation-support"){require(sample.isNull("value"));continue}
                    require(state in setOf("cyclic-motion","supported-finite-motion")){"Native temporal Motion returned no actual authored displacement"}
                    val value=sample.getJSONArray("value");require(value.length()==2)
                    val x=value.getDouble(0);val y=value.getDouble(1);require(x.isFinite()&&y.isFinite())
                    if(offset+j==0)opening[id]=doubleArrayOf(x,y)
                    if(offset+j==frames-1)closing[id]=doubleArrayOf(x,y)
                    val prior=samples[j][region];samples[j][region]=doubleArrayOf(x+(prior?.get(0)?:0.0),y+(prior?.get(1)?:0.0))
                }
            }
            require(seen==roster)
            positions.addAll(samples);offset+=n
        }
        require(positions.size==frames)
        if(loop)for(id in paths.keys){
            val a=opening[id];val z=closing[id]
            require(a!=null&&z!=null&&(0..1).all{i->abs(a[i]-z[i])<=1e-8*max(1.0,max(abs(a[i]),abs(z[i])))}){
                "The authored Motion does not establish a closed cycle at this duration"
            }
        }
        return Field(positions,paths)
    }
    private fun combine(a:Field?,z:Field?):Field{
        if(a==null)return checkNotNull(z)
        if(z==null)return a
        require(a.positions.size==z.positions.size)
        return Field(object:AbstractList<Array<DoubleArray?>>(){
            override val size:Int get()=a.positions.size
            private var last=-1;private var cached:Array<DoubleArray?>?=null
            override fun get(index:Int):Array<DoubleArray?>{
                if(last==index)return checkNotNull(cached)
                val left=a.positions[index];val right=z.positions[index]
                return Array(16){k->val x=left[k];val y=right[k]
                    if(x==null)y else if(y==null)x else DoubleArray(2){j->x[j]+y[j]}}.also{last=index;cached=it}
            }
        },a.paths+z.paths)
    }
    /** The signed law sees actual geometry and timing, plus any explicitly
     * authored context. Never guess wind, contact, force or hidden depth. */
    fun context(tree:E04PivotTree,frames:Int,fps:Int,source:JSONObject):JSONObject{
        return context(tree.parents.toList(),List(tree.count){i->List(3){tree.point(i,it)}},frames,fps,source)
    }
    fun context(parents:List<Int>,positions:List<List<Double>>,frames:Int,fps:Int,source:JSONObject):JSONObject{
        require(parents.size==positions.size&&parents.isNotEmpty()&&parents.indices.all{i->parents[i] in -1 until i&&positions[i].size==3&&positions[i].all(Double::isFinite)})
        val value=source.optJSONObject("context")?.let(p::copy)?:JSONObject()
        require(!value.has("rig")&&!value.has("shot")&&!value.has("screen")){"Authored Motion context collides with actual receiver context"}
        value.put("rig",JSONObject().put("frame","receiver-bind-space")
            .put("parents",JSONArray(parents))
            .put("positions",JSONArray(positions.map{JSONArray(it)})))
        value.put("shot",JSONObject().put("fps",fps).put("frames",frames)
            .put("duration",(frames-1).toDouble()/fps))
        return value
    }
    private data class ContextEvent(val time:Double,val context:JSONObject)
    /** The source owns piecewise-constant environmental inputs, not the
     * actual receiver geometry/clock. Changes are applied at exact physical
     * event times; a source event between video frames is not rounded. */
    private fun contextEvents(timeline:JSONObject?):List<ContextEvent>{
        if(timeline==null)return emptyList()
        require(timeline.getString("schema")=="asterion.motion-context-timeline/1")
        val rows=timeline.getJSONArray("events");var prior= -1.0
        return List(rows.length()){i->
            val row=rows.getJSONObject(i);require(row.get("time") is Number);val time=row.getDouble("time")
            require(time.isFinite()&&time>=0.0&&time>prior){"Motion context events need an exact strictly increasing source clock"}
            val context=row.getJSONObject("context")
            require(!context.has("rig")&&!context.has("shot")&&!context.has("screen")){"Authored context cannot overwrite actual receiver geometry or clock"}
            prior=time;ContextEvent(time,context)
        }
    }
    /** Each native block carries the exact preceding complete coupled state.
     * A block is an output-size tile, not a duration cap. The integrator's
     * time/state never resets at a tile boundary. */
    internal fun sample(drivers:JSONObject,context:JSONObject,frames:Int,fps:Int,loop:Boolean,
                        check:()->Unit={},timeline:JSONObject?=null,sink:MutableList<Array<DoubleArray?>>?=null,invoke:(JSONObject)->JSONObject):Field{
        require(frames>=2&&fps>0)
        val paths=channels(drivers)
        val dimensions=drivers.keys().asSequence().filter{drivers.getJSONObject(it).optString("basis")=="responsive-state"}
            .associateWith{drivers.getJSONObject(it).getJSONObject("response").getJSONArray("initial").length()}
        require(dimensions.isNotEmpty()&&dimensions.values.all{it>0})
        val positions=sink?:ArrayList<Array<DoubleArray?>>(frames)
        var state:JSONObject?=null
        var nextFrame=1
        var currentTime=0.0
        val events=contextEvents(timeline);var nextEvent=0
        val active=p.copy(context)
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
        while(nextFrame<frames){
            check()
            while(nextEvent<events.size&&events[nextEvent].time<=currentTime){
                val patch=events[nextEvent++].context
                for(key in patch.keys())active.put(key,patch.get(key))
            }
            val event=events.getOrNull(nextEvent)?.time?:Double.POSITIVE_INFINITY
            // A native segment can have multiple equally spaced video
            // samples only if it starts on the E04 clock. Otherwise finish
            // the split interval exactly, preserving the intermediate state.
            val onFrame=currentTime==(nextFrame-1).toDouble()/fps
            var lastFrame=if(onFrame)nextFrame+minOf(tile,frames-nextFrame)-1 else nextFrame
            if(lastFrame.toDouble()/fps>event){
                var a=nextFrame-1;var z=lastFrame
                while(a<z){val mid=a+(z-a+1)/2;if(mid.toDouble()/fps<=event)a=mid else z=mid-1}
                lastFrame=a
            }
            val emit=lastFrame>=nextFrame
            val n=if(emit)lastFrame-nextFrame+1 else 1
            val end=if(emit)lastFrame.toDouble()/fps else event
            require(end.isFinite()&&end>currentTime)
            val q=JSONObject().put("start",currentTime).put("initialState",state?:JSONObject.NULL)
                .put("segments",JSONArray().put(JSONObject().put("duration",end-currentTime).put("steps",n).put("context",active)))
            val out=try{invoke(q)}catch(e:Exception){
                check()
                val reason=e.message.orEmpty()
                if(n>1&&(reason.contains("E_RESOURCE")||reason.contains("E_LIMIT")||reason.contains("E_BUDGET"))){
                    // No intermediate state has been accepted on refusal.
                    tile=maxOf(1,n/2);continue
                }
                throw e
            }
            require(out.getString("scope")=="task-state"&&out.getBoolean("receiverModified")==false)
            val samples=out.getJSONArray("frames");require(samples.length()==n+1)
            for(i in 0..n){
                check();val frame=samples.getJSONObject(i)
                val expected=if(i==0)currentTime else if(emit)(nextFrame+i-1).toDouble()/fps else end
                require(abs(frame.getDouble("time")-expected)<=1e-8*max(1.0,abs(expected))){"Native Motion clock differs from the E04 frame/event clock"}
                val actual=frame.getJSONObject("state")
                val projected=verify(actual)
                if(i==0){
                    if(state!=null)require(p.same(state!!,actual)){"Native Motion changed the previous state"}
                    else{initial=p.copy(actual);positions.add(projected)}
                }else if(emit)positions.add(projected)
            }
            state=out.getJSONObject("final")
            require(p.same(state!!,samples.getJSONObject(n).getJSONObject("state")))
            currentTime=end
            if(emit)nextFrame=lastFrame+1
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
        return openWithContext(c,row,frames,fps,loop,signal){motion->context(parents,positions,frames,fps,motion)}
    }
    fun openScreen(c:Context,row:JSONObject,width:Int,height:Int,frames:Int,fps:Int,loop:Boolean,signal:CancellationSignal,paging:java.io.File?=null):Field{
        require(width>0&&height>0)
        return openWithContext(c,row,frames,fps,loop,signal,paging){motion->
            val value=motion.optJSONObject("context")?.let(p::copy)?:JSONObject()
            require(!value.has("rig")&&!value.has("shot")&&!value.has("screen"))
            value.put("screen",JSONObject().put("frame","normalised-screen-xy-down").put("width",width).put("height",height))
                .put("shot",JSONObject().put("fps",fps).put("frames",frames).put("duration",(frames-1).toDouble()/fps))
        }
    }
    private fun openWithContext(c:Context,row:JSONObject,frames:Int,fps:Int,loop:Boolean,signal:CancellationSignal,paging:java.io.File?=null,receiver:(JSONObject)->JSONObject):Field{
        require(accepts(row));val exact=NexusKnowledgeFiles.requireStudySelection(c,row)
        return NexusVisualKnowledge.read(c,exact,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",exact.namespace).put("revision",exact.revision)
            val metadata=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(metadata.getBoolean("complete")&&metadata.getString("profile")=="K06"&&
                metadata.getString("namespace")==exact.namespace&&metadata.getString("revision")==exact.revision&&
                metadata.getString("manifestChunk")==row.getString("manifestChunk"))
            val exports=metadata.getJSONObject("exports");require(exports.has("motion.respond")||exports.has("motion.sample-timeline")||exports.has("motion.sample-authored-timeline"))
            val id=exports.getJSONObject("asterion.profile").getString("object")
            val result=JSONObject(native.request(query("get").put("kind","objects").put("id",id)
                .put("pointer","/payload/data/motion").put("limit",1).toString()))
            val records=result.getJSONArray("records");require(result.getBoolean("complete")&&records.length()==1&&
                records.getJSONObject(0).getString("id")==id&&records.getJSONObject(0).getBoolean("present"))
            val motion=records.getJSONObject(0).getJSONObject("value")
            val drivers=motion.getJSONObject("drivers")
            fun invoke(operation:String,inputs:JSONObject)=JSONObject(native.request(JSONObject().put("method","nativeInvoke").put("operation",operation)
                .put("inputs",inputs).toString())).getJSONObject("result")

            val receiverContext=if(exports.has("motion.respond")&&hasResponsive(drivers))receiver(motion)else JSONObject()
            fun capture(branch:String,produce:(MutableList<Array<DoubleArray?>>?)->Field):Field{
                if(paging==null)return produce(null)
                val binding=p.digest(JSONObject().put("schema","e04.paged-native-motion/1").put("source",pin(row))
                    .put("branch",branch).put("context",receiverContext).put("frames",frames).put("fps",fps).put("loop",loop))
                return NexusResponsiveMotionPaging.capture(paging,binding,frames,signal){produce(it)}
            }
            val responsive=if(exports.has("motion.respond")&&hasResponsive(drivers)){
                capture("responsive"){sink->sample(drivers,receiverContext,frames,fps,loop,signal::throwIfCanceled,motion.optJSONObject("contextTimeline"),sink){inputs->invoke("motion.respond",inputs)}}
            }else null
            val temporal=if(exports.has("motion.sample-timeline")&&hasTemporal(drivers)){
                capture("temporal"){sink->sampleTemporal(drivers,frames,fps,loop,signal::throwIfCanceled,sink){inputs->invoke("motion.sample-timeline",inputs)}}
            }else null
            // Separate exact source-owned driver roster: never change the
            // existing responsive integrator, its state dimensions, or the
            // existing temporal export's signed driver roster.
            val composed=if(exports.has("motion.sample-authored-timeline")){
                val law=motion.getJSONObject("authoredFiniteConstruction")
                require(law.getBoolean("coexistsWithIndependentDriverRoster"))
                val extension=law.getJSONObject("drivers")
                val existingTargets=drivers.keys().asSequence().map{drivers.getJSONObject(it).getString("target")}.toSet()
                require(extension.keys().asSequence().all{id->
                    val d=extension.getJSONObject(id)
                    !drivers.has(id)&&d.getString("target") !in existingTargets
                }){"The source Motion extension overlaps the current independently authored driver roster"}
                if(hasTemporal(extension))capture("composed"){sink->sampleTemporal(extension,frames,fps,loop,signal::throwIfCanceled,sink){inputs->invoke("motion.sample-authored-timeline",inputs)}}
                else null
            }else null
            require(responsive!=null||temporal!=null||composed!=null){"The selected Motion has no authored displacement in this rig's screen coordinate system"}
            val prior=if(responsive!=null||temporal!=null)combine(responsive,temporal) else null
            combine(prior,composed)
        }
    }
}
