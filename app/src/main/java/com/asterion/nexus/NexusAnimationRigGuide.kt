package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Generate a real short motion plate with the acquired E04, then measure its
 * regional trajectories for the rig. The law is generated guidance, NOT an
 * independent K06 capture, and the spatial solve remains constrained by the
 * actual model rest tree. No manual motion JSON or anatomy is required. */
internal object NexusAnimationRigGuide {
    private val p=NexusCorpusProtocol
    private val store=NexusAnimationTakes
    data class Guide(val id:String,val law:JSONObject)
    fun create(c:Context,pin:NexusPrivateReviewSource.Binding,layout:JSONObject,item:NexusIntegratedResults.Saved,project:String,plan:String,
               selected:List<JSONObject>,refs:List<E04Original>,fps:Int,loop:Boolean,steps:Int?,signal:CancellationSignal):Guide=NexusPhoneBudget.exclusive(c,signal){
        val cap=layout.getInt("contextCapacity");val w=layout.getInt("width");val h=layout.getInt("height");val frames=layout.getInt("frames")
        val exact=selected.map{it.getString("sha256")};val text=plan.trim().ifBlank{"Animate the selected 3D model using the selected references and Knowledge."}
        val sections=NexusAnimationStudioPlan.sections(text,cap-2);require(sections.isNotEmpty())
        // A rig action may comprise several authored clauses. Produce each
        // actual temporal guide and concatenate only measured future motion.
        val identity=JSONObject().put("schema","nexus.e04-rig-guidance/1").put("producer",pin.sha).put("revision",pin.revision).put("model",item.sha)
            .put("project",project).put("plan",text).put("knowledge",JSONArray(exact)).put("references",JSONArray(refs.map{it.json()})).put("fps",fps).put("loop",loop).put("steps",steps)
        val id=p.digest(identity);val folder=store.directory(store.base(c,pin),"rig-guidance");val file=File(folder,id)
        if(file.isFile){val row=JSONObject(file.readText());require(row.getString("identity")==id&&p.digest(row.getJSONObject("request"))==id&&row.getString("receipt")==p.digest(JSONObject(row.toString()).apply{remove("receipt")}));return@exclusive Guide(id,row.getJSONObject("guide"))}
        val stride=Math.multiplyExact(Math.multiplyExact(w,h),4);var anchor=refs.firstOrNull()?.sample(c,w,h,signal)
        if(anchor==null)selected.singleOrNull{it.optString("profile")=="K01"}?.let{character->val original=NexusVisualKnowledge.animationAnchor(c,character,w,h,signal);anchor=NexusAnimationSequence.unpack(original.getString("rgba"),stride)}
        val knowledge=NexusVisualKnowledge.production(c,"E04",selected,signal);val actualFps=fps.coerceAtMost(240);val tracks=JSONArray();val source=JSONArray();val phase=JSONArray();phase.put(0.0)
        var total=0.0;var prior:ByteArray?=null
        NexusVisualKnowledge.read(c,pin,signal){native->
            fun invoke(q:JSONObject)=JSONObject(native.request(q.put("method","nativeAnimationSequence").put("expected",pin.revision).toString())).also{
                require(it.getString("revision")==pin.revision&&it.getString("namespace")==pin.namespace&&!it.getBoolean("qualityAccepted"))}
            for((i,part) in sections.withIndex()){
                signal.throwIfCanceled();val seed=p.digest(id+"/$i")
                val scene=if(selected.isEmpty())null else NexusArtworkKnowledge.prepare(c,selected,seed,NexusArtworkPlan(),signal,"E04").construction
                val q=JSONObject().put("mode","generate").put("instruction",part).put("seed",seed).put("knowledge",knowledge)
                steps?.let{q.put("steps",it)};scene?.let{q.put("animationConstruction",it)}
                val chosenReference=if(refs.size>1&&sections.size>1)refs[i*(refs.size-1)/(sections.size-1)].sample(c,w,h,signal)else anchor
                chosenReference?.let{q.put("anchor",NexusAnimationSequence.hex(it))};prior?.let{q.put("previous",NexusAnimationSequence.hex(it)).put("recall",0.25)}
                val result=invoke(q);val n=frames-result.getInt("splice");require(n>0)
                val actual=NexusAnimationSequence.unpack(result.getString("orderedRgba"),Math.multiplyExact(n,stride));require(NexusAnimationSequence.sha(actual)==result.getString("sha256"))
                if(anchor==null)anchor=actual.copyOfRange(0,stride)
                // On continuations the overlap is already trimmed by the
                // native scene field. Reinsert only the exact prior sample
                // for measuring the joining interval, never generate it anew.
                val previous=prior;val raw=if(previous==null)actual else previous.copyOfRange(stride,2*stride)+actual
                val count=raw.size/stride;require(count>=4)
                val measured=invoke(JSONObject().put("mode","motion-observe").put("count",count).put("fps",actualFps).put("rgba",NexusAnimationSequence.hex(raw)).put("sha256",NexusAnimationSequence.sha(raw)).put("loop",false)).getJSONObject("motionGuide")
                require(!measured.getBoolean("independentMotionCapture")&&measured.getString("sourceSha256")==NexusAnimationSequence.sha(raw))
                val law=measured.getJSONObject("law");val rows=law.getJSONArray("tracks")
                for(t in 0 until rows.length()){val vector=rows.getJSONArray(t);tracks.put(vector);var sum=0.0;var support=0
                    for(k in 0 until vector.length()){if(vector.isNull(k))continue;val v=vector.getJSONArray(k);sum+=v.getDouble(0)*v.getDouble(0)+v.getDouble(1)*v.getDouble(1);support++}
                    total+=kotlin.math.sqrt(sum/support.coerceAtLeast(1));phase.put(total)}
                source.put(JSONObject().put("sourceSha256",measured.getString("sourceSha256")).put("frames",count).put("evidenceDigest",p.digest(measured.getJSONObject("evidence"))))
                prior=actual.copyOfRange(actual.size-2*stride,actual.size)
            }
        }
        require(total>0&&tracks.length()>=3)
        // A cycle will be constructed from exact solved rig poses, not by
        // claiming regional optical vectors are their own inverse fields.
        val normalized=JSONArray((0 until phase.length()).map{i->phase.getDouble(i)/total})
        val guide=JSONObject().put("schema","asterion.e04-generated-motion-guide/1").put("law",JSONObject().put("kind","Motion").put("fps",actualFps).put("tracks",tracks).put("phase",normalized).put("cycle",false)).put("plates",source)
            .put("independentMotionCapture",false).put("cycleConstruction",if(loop)"forward-and-reverse-created-motion"else "finite-created-motion")
        val row=JSONObject().put("identity",id).put("request",identity).put("guide",guide);row.put("receipt",p.digest(row));store.write(file,p.utf8(row.toString()));Guide(id,guide)
    }
    fun verify(c:Context,pin:NexusPrivateReviewSource.Binding,take:E04Take):JSONObject?{
        val id=take.studioRigGuidance?:return null;require(p.sha.matches(id))
        val path=File(store.directory(store.base(c,pin),"rig-guidance"),id);require(path.canonicalFile==path&&path.isFile)
        val row=JSONObject(path.readText());val request=row.getJSONObject("request");val receipt=row.remove("receipt")
        require(row.getString("identity")==id&&p.digest(request)==id&&receipt==p.digest(row)&&request.getString("producer")==pin.sha&&request.getString("revision")==pin.revision&&
            request.getString("project")==take.project&&request.getString("plan")==take.studioBrief&&p.canonical(request.getJSONArray("knowledge"))==p.canonical(JSONArray(take.knowledge))&&request.getInt("fps")==take.fps&&request.getBoolean("loop")==take.studioLoop&&
            take.shots.all{it.surface?.sha==request.getString("model")}&&p.canonical(request.getJSONArray("references"))==p.canonical(JSONArray(take.shots.flatMap{it.originalKeys}.map{it.original}.distinctBy{it.sha}.map{it.json()})))
        return JSONObject().put("identity",id).put("receipt",receipt).put("independentMotionCapture",false).put("cycleConstruction",row.getJSONObject("guide").getString("cycleConstruction"))
    }
}
