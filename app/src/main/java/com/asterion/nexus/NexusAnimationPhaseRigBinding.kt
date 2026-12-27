package com.asterion.nexus

import java.math.BigInteger
import org.json.JSONArray
import org.json.JSONObject

/** An exact authored event conveys *when*, never what a joint should do.
 * The owner explicitly associates an already authored pivot-angle key. */
internal data class E04PhaseEvent(
    val source:String,val revision:String,val manifest:String,val sourceRoot:String,val eventSha:String,
    val target:String,val event:String,val numerator:String,val denominator:String
){
    init{
        val p=NexusCorpusProtocol
        require(listOf(source,revision,manifest,sourceRoot,eventSha).all(p.sha::matches)&&target.isNotBlank()&&event.isNotBlank())
        val n=BigInteger(numerator);val d=BigInteger(denominator)
        require(n.signum()>=0&&d.signum()>0&&n<=d&&n.gcd(d)==BigInteger.ONE&&n.toString()==numerator&&d.toString()==denominator)
    }
    fun frame(frames:Int):Int{
        require(frames>0)
        val n=BigInteger(numerator)*BigInteger.valueOf(frames.toLong()-1);val d=BigInteger(denominator)
        // Exact nearest presentation sample (ties choose the later sample).
        return ((n*BigInteger.valueOf(2)+d)/(d*BigInteger.valueOf(2))).intValueExact()
    }
    fun json()=JSONObject().put("source",source).put("revision",revision).put("manifest",manifest).put("sourceRoot",sourceRoot)
        .put("eventSha256",eventSha).put("target",target).put("event",event).put("numerator",numerator).put("denominator",denominator)
    companion object{
        fun read(v:JSONObject)=E04PhaseEvent(v.getString("source"),v.getString("revision"),v.getString("manifest"),v.getString("sourceRoot"),
            v.getString("eventSha256"),v.getString("target"),v.getString("event"),v.getString("numerator"),v.getString("denominator"))
        fun fromSources(sources:List<JSONObject>):List<E04PhaseEvent>{
            val p=NexusCorpusProtocol
            val result=ArrayList<E04PhaseEvent>()
            for(source in sources){
                require(source.getString("profile")=="K06")
                val law=source.getJSONObject("phaseIntent");val root=law.getString("sourceRoot")
                require(NexusMotionPhaseCooperation.validated(law,root))
                val timelines=law.getJSONArray("timelines")
                for(i in 0 until timelines.length()){
                    val timeline=timelines.getJSONObject(i);val target=timeline.getString("target");val groups=timeline.getJSONArray("orderedPhaseEvents")
                    for(j in 0 until groups.length()){
                        val group=groups.getJSONObject(j);val fraction=group.getJSONArray("normalizedPhase");require(fraction.length()==2)
                        val events=group.getJSONArray("events")
                        for(k in 0 until events.length()){
                            val event=events.getJSONObject(k)
                            require(event.getString("target")==target&&event.getString("sourceRoot")==root)
                            result.add(E04PhaseEvent(source.getString("sha256"),source.getString("revision"),source.getString("manifestChunk"),root,
                                p.digest(event),target,event.getString("event"),fraction.get(0).toString(),fraction.get(1).toString()))
                        }
                    }
                }
            }
            return result.distinct()
        }
    }
}
internal data class E04PhaseRigBinding(val source:E04PhaseEvent,val palette:String,val joint:Int,val originalFrame:Int,val scheduledFrame:Int,val angles:List<Double>){
    init{require(NexusCorpusProtocol.sha.matches(palette)&&joint>=0&&originalFrame>=0&&scheduledFrame>=0&&angles.size==3&&angles.all{it.isFinite()})}
    fun matches(rig:E04Rig?,frames:Int)=rig!=null&&rig.palette==palette&&scheduledFrame==source.frame(frames)&&
        rig.keys.singleOrNull{it.joint==joint&&it.frame==scheduledFrame}?.angles==angles
    fun json()=JSONObject().put("schema","e04.explicit-phase-pivot-key/1").put("event",source.json())
        .put("paletteSha256",palette).put("joint",joint).put("originalFrame",originalFrame).put("scheduledFrame",scheduledFrame).put("angles",JSONArray(angles))
    companion object{
        fun read(v:JSONObject):E04PhaseRigBinding{
            require(v.getString("schema")=="e04.explicit-phase-pivot-key/1")
            val angles=v.getJSONArray("angles");require(angles.length()==3)
            return E04PhaseRigBinding(E04PhaseEvent.read(v.getJSONObject("event")),v.getString("paletteSha256"),
                v.getInt("joint"),v.getInt("originalFrame"),v.getInt("scheduledFrame"),List(3){angles.getDouble(it)})
        }
        fun bind(rig:E04Rig,key:E04PivotKey,event:E04PhaseEvent,frames:Int):Pair<E04Rig,E04PhaseRigBinding>{
            require(key in rig.keys&&key.frame<frames){"Choose an existing authored joint-angle key."}
            val frame=event.frame(frames)
            require(rig.keys.none{it.joint==key.joint&&it.frame==frame&&it!=key}){"That event frame already has another authored action for this pivot."}
            val shifted=rig.copy(keys=(rig.keys.filterNot{it==key}+key.copy(frame=frame)).sortedWith(compareBy({it.joint},{it.frame})))
            val binding=E04PhaseRigBinding(event,rig.palette,key.joint,key.frame,frame,key.angles)
            require(binding.matches(shifted,frames))
            return shifted to binding
        }
        fun verify(take:E04Take,sources:List<JSONObject>){
            val pins=take.shots.flatMap{it.surface?.phaseBindings.orEmpty()}
            if(pins.isEmpty())return
            require(take.brief==null&&take.signedTask==null){"These explicit pivot phase bindings belong to the private Director."}
            val events=E04PhaseEvent.fromSources(sources)
            require(pins.all{it.source in events&&it.source.source in take.knowledge}){"An exact selected Motion event changed or is unavailable."}
            for(shot in take.shots)shot.surface?.let{surface->
                require(surface.phaseBindings.all{it.matches(surface.skin,shot.frames)}){"A scheduled pivot action changed. Rebind the exact Motion event."}
            }
        }
    }
}
