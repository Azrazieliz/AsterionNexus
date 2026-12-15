package com.asterion.nexus

import android.content.Context
import android.graphics.RectF
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Per-shot coordinates. One unit is half the backdrop height. +Y goes
 * down; camera looks toward +Z. Keys use exact local frame ordinals. */
internal data class E04Pose(
    val at:Int=0,val x:Double=0.0,val y:Double=0.0,val z:Double=0.0,
    val height:Double=1.0,val roll:Double=0.0,val opacity:Double=1.0
) {
    fun json()=JSONArray().put(at).put(x).put(y).put(z).put(height).put(roll).put(opacity)
    fun check(frames:Int,nearest:Double){
        require(at in 0 until frames&&listOf(x,y,z,height,roll,opacity).all{it.isFinite()}){"A stage key falls outside its shot"}
        require(z> -nearest&&z<=0&&height>0&&opacity in 0.0..1.0){"Place each layer between the closest camera and the background"}
    }
    companion object {
        fun read(row:JSONArray):E04Pose{
            require(row.length()==7)
            return E04Pose(row.getInt(0),row.getDouble(1),row.getDouble(2),row.getDouble(3),
                row.getDouble(4),row.getDouble(5),row.getDouble(6))
        }
    }
}

internal data class E04Point(val u:Double,val v:Double){
    init{require(u in 0.0..1.0&&v in 0.0..1.0)}
    fun json()=JSONArray().put(u).put(v)
}

/** Reusing a stable entity carries its appearance, separately from its
 * camera, placement, velocity, occlusion and owner-drawn local matte. */
internal data class E04Layer(
    val art:E04Artwork,val id:String=UUID.randomUUID().toString(),
    val role:String="subject",val origin:String="invented",val light:Boolean=false,
    val ease:Boolean=true,val path:List<E04Pose> = listOf(E04Pose()),val matte:List<E04Point> = emptyList(),
    val joint:E04Joint?=null,val pulse:E04Pulse?=null,val hold:E04Hold?=null
){
    fun check(frames:Int,nearest:Double){
        require(NexusCorpusProtocol.uuid.matches(id)&&role in roles&&origin in origins)
        require(path.isNotEmpty()&&path.first().at==0&&path.size<=frames&&path.zipWithNext().all{it.first.at<it.second.at})
        path.forEach{it.check(frames,if(joint==null)nearest else Double.POSITIVE_INFINITY)}
        if(joint?.swing!=null)require(joint.swing.mass!=joint.pivot){"Place the weight away from this part’s pivot"}
        if(hold!=null)require(role=="prop"&&joint==null&&hold.end<frames){
            "A two-point hold needs an unhinged prop and an interval inside the shot."
        }
        require(pulse?.channel!="shape"){"Shape response requires a direct rig"}
        require(pulse?.channel!="hinge"||joint!=null){"Attach the part to its parent before driving a hinge"}
        require(matte.isEmpty()||matte.distinct().size>=3){"Finish the outline with at least three points or clear it"}
    }
    fun json(publicView:Boolean=false)=JSONObject().put("id",id).put("role",role).put("origin",origin)
        .put("art",art.json().apply{if(publicView){remove("result");remove("file")}})
        .put("blend",if(light)"screen" else "over").put("ease",ease)
        .put("path",JSONArray(path.map{it.json()})).put("matte",JSONArray(matte.map{it.json()}))
        .put("joint",joint?.json()).put("pulse",pulse?.json()).put("hold",hold?.json())

    companion object {
        val roles=listOf("subject","prop","environment","effect")
        val origins=listOf("invented","inferred","observed")
        fun read(doc:JSONObject):E04Layer{
            val points=doc.getJSONArray("matte")
            val poses=doc.getJSONArray("path")
            val blend=doc.getString("blend")
            require(blend=="screen"||blend=="over")
            return E04Layer(E04Artwork.read(doc.getJSONObject("art")),doc.getString("id"),doc.getString("role"),
                doc.getString("origin"),blend=="screen",doc.getBoolean("ease"),
                List(poses.length()){E04Pose.read(poses.getJSONArray(it))},List(points.length()){
                    val pair=points.getJSONArray(it);require(pair.length()==2)
                    E04Point(pair.getDouble(0),pair.getDouble(1))
                },if(doc.has("joint"))E04Joint.read(doc.getJSONObject("joint"))else null,
                doc.optJSONObject("pulse")?.let{E04Pulse.read(it)},
                if(doc.has("hold"))E04Hold.read(doc.getJSONObject("hold"))else null)
        }
    }
}

/** Collect the observations from the actual E04 camera. A visible sample
 * is not an assertion that a particular character is recognizable. */
internal class E04Stage private constructor(val input:JSONArray,private val area:Long,private val focus:String?,
                                           private val pulse:E04PulseSession?,private val swings:Map<Int,E04SwingWindow>){
    var target=if(pulse==null&&swings.isEmpty())E04Joint.target(focus,input)else null
        private set
    fun prepareWindow(offset:Int,count:Int){
        if(pulse==null&&swings.isEmpty())return
        pulse?.attach(input,offset,count)
        for((index,model) in swings)model.attach(input.getJSONObject(index),offset)
        target=E04Joint.target(focus,input)
    }
    private val n=input.length()
    private val sampled=LongArray(n)
    private val unblocked=LongArray(n)
    private val first=IntArray(n){-1}
    private val last=IntArray(n){-1}
    private val joints=Array(n){i->input.getJSONObject(i).optJSONObject("joint")?.let{E04JointWitness(it.getString("parent"))}}
    private val holds=Array(n){i->input.getJSONObject(i).optJSONObject("hold")?.let{E04HoldWitness(E04Hold.read(it))}}
    private var untilFrame=0

    fun observe(projection:JSONObject,start:Int,count:Int){
        require(start==untilFrame&&count>0&&projection.getString("projection") in setOf(SCHEMA,NexusAnimationSurface.SCHEMA,E04Rig.PROJECTION))
        val observations=projection.getJSONArray("stageEvidence");require(observations.length()==n)
        untilFrame=Math.addExact(start,count)
        for(i in 0 until n){
            val row=observations.getJSONObject(i)
            val layer=input.getJSONObject(i)
            for(k in listOf("id","sha256"))require(row.getString(k)==layer.getString(k))
            if(pulse==null)require(!row.has("pulse"))else pulse.observe(row,i,start,count)
            val swing=swings[i]
            if(swing==null)require(!row.has("swing"))else swing.observe(row.getJSONObject("swing"),count)
            val joint=joints[i]
            if(joint==null)require(!row.has("joint"))else joint.observe(row.getJSONObject("joint"),count)
            val hold=holds[i]
            if(hold==null)require(!row.has("hold"))else hold.observe(row.getJSONObject("hold"),start,count)
            val hit=row.getLong("sampled");val clear=row.getLong("unblocked")
            require(hit in 0..Math.multiplyExact(area,count.toLong())&&clear in 0..hit)
            sampled[i]=Math.addExact(sampled[i],hit);unblocked[i]=Math.addExact(unblocked[i],clear)
            if(clear==0L){
                require(row.get("first")==JSONObject.NULL&&row.get("last")==JSONObject.NULL)
            }else{
                val a=row.getInt("first");val z=row.getInt("last")
                require(a in start until untilFrame&&z in a until untilFrame)
                if(first[i]<0)first[i]=a
                last[i]=z
            }
        }
    }
    fun evidence(frames:Int):JSONArray{
        require(untilFrame==frames)
        return JSONArray().apply{
            for(i in 0 until n){
                val layer=input.getJSONObject(i)
                put(JSONObject().put("id",layer.getString("id")).put("plate",layer.getString("sha256"))
                    .put("joint",joints[i]?.finish(frames)).put("pulse",pulse?.evidence(i,frames))
                    .put("swing",swings[i]?.finish(frames))
                    .put("hold",holds[i]?.finish(frames))
                    .put("sampled",sampled[i]).put("unblocked",unblocked[i])
                    .put("first",first[i].takeIf{it>=0}).put("last",last[i].takeIf{it>=0}))
            }
        }
    }
    companion object {
        const val SCHEMA="perspective-staged-planes/1"
        fun prepare(c:Context,shot:E04Shot,project:String,w:Int,h:Int,windowBytes:Int,signal:CancellationSignal,
                    fps:Int,pulse:E04PulseSession?=null):E04Stage?{
            require((pulse!=null)==shot.layers.any{it.pulse!=null})
            if(shot.layers.isEmpty())return null
            val items=JSONArray()
            val bounds=HashMap<String,RectF>()
            val area=w.toLong()*h
            val free=Runtime.getRuntime().let{it.maxMemory()-(it.totalMemory()-it.freeMemory())}
            val footprint=Math.multiplyExact(96L*area,shot.layers.size.toLong())
            require(Math.addExact(footprint,windowBytes*20L)<free/2){"Not enough free memory for this shot’s staged plates"}
            for(layer in shot.layers){
                NexusPhoneBudget.ready(c,signal)
                val rgba=layer.art.sample(c,w,h,signal,layer.matte,project.takeIf{it.isNotBlank()}){bounds[layer.id]=it}
                require((3 until rgba.size step 4).any{rgba[it].toInt()!=0}){"A selected layer has no covered pixels at the Animation grid"}
                items.put(JSONObject().put("id",layer.id).put("blend",if(layer.light)"screen" else "over")
                    .put("path",JSONArray(layer.path.map{it.json()})).put("ease",layer.ease)
                    .put("rgba",NexusAnimationSequence.hex(rgba)).put("sha256",NexusAnimationSequence.sha(rgba)))
            }
            // Art is fit without stretching. Rebase original anchors onto
            // this edition's exact fitted grid, not a preview aspect ratio.
            fun fitted(id:String,point:E04Point):E04Point{
                val rect=bounds.getValue(id)
                val x=rect.left.toDouble()+rect.width()*point.u
                val y=rect.top.toDouble()+rect.height()*point.v
                return E04Point((x/w).coerceIn(0.0,1.0),(y/h).coerceIn(0.0,1.0))
            }
            val swings=mutableMapOf<Int,E04SwingWindow>()
            val p=NexusCorpusProtocol
            for((i,layer) in shot.layers.withIndex())layer.hold?.let{hold->
                items.getJSONObject(i).put("hold",hold.fitted(layer.id,::fitted).json())
            }
            for((i,layer) in shot.layers.withIndex())layer.joint?.let{link->
                val applied=link.copy(socket=fitted(link.parent,link.socket),pivot=fitted(layer.id,link.pivot),
                    swing=link.swing?.let{it.copy(mass=fitted(layer.id,it.mass))})
                val row=items.getJSONObject(i)
                row.put("joint",applied.json())
                link.swing?.let{settings->
                    require(applied.swing?.mass!=applied.pivot){"Separate the weight and pivot on this fitted artwork"}
                    val seed=JSONObject().put("schema",E04Swing.SCHEMA).put("shot",shot.id).put("fps",fps)
                        .put("plate",row.getString("sha256")).put("fitted",applied.json())
                        .put("layer",layer.json(publicView=true)).put("width",w).put("height",h)
                    swings[i]=E04SwingWindow(settings,fps,p.digest(seed))
                }
            }
            return E04Stage(items,area,shot.focus,pulse,swings)
        }
    }
}
