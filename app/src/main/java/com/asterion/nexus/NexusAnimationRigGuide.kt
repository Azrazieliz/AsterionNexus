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
    internal fun guideClock(targetFrames:Int,fps:Int,loop:Boolean,fullAuthoredLoop:Boolean=false):Pair<Int,Int>{
        require(targetFrames>=2&&fps>0)
        val actualFps=fps.coerceAtMost(240);val forward=if(loop&&!fullAuthoredLoop)targetFrames/2+targetFrames%2 else targetFrames
        return actualFps to maxOf(2,Math.toIntExact((forward.toLong()*actualFps+fps-1)/fps))
    }
    fun create(c:Context,pin:NexusPrivateReviewSource.Binding,layout:JSONObject,item:E04ModelSource,project:String,plan:String,
               selected:List<JSONObject>,refs:List<E04Original>,fps:Int,loop:Boolean,steps:Int?,targetFrames:Int,signal:CancellationSignal,
               modelAnchor:NexusAnimationGeneralRig.Opening?=null,visibilityGuidance:Boolean=false,authoredClock:Boolean=false,report:(String)->Unit={},themeSelections:Map<String,NexusArtworkPlan.ThemeSelection> = emptyMap()):Guide=NexusPhoneBudget.exclusive(c,signal){
        val cap=layout.getInt("contextCapacity");val w=layout.getInt("width");val h=layout.getInt("height");val frames=layout.getInt("frames")
        val stride=Math.multiplyExact(Math.multiplyExact(w,h),4)
        val characterAnchors=NexusAnimationSequence.characterAnchorRoster(c,selected,w,h,stride,layout,signal,true)
        val exact=selected.map{it.getString("sha256")};val text=plan.trim().ifBlank{"Animate the selected 3D model using the selected references and Knowledge."}
        require(targetFrames>=2&&fps>0)
        // The native observer supports up to 240 presentation samples/s.
        // Use the actual forward span for a reflected cycle and preserve
        // duration when sampling at a lower rate than the final rig render.
        val(actualFps,guideFrames)=guideClock(targetFrames,fps,loop,authoredClock)
        val targetDirections=if(authoredClock)NexusAnimationStudioPlan.rigDirections(text,selected,refs,targetFrames,loop,cap,visibilityGuidance)else null
        val directions=targetDirections?.let{NexusAnimationStudioPlan.sampledDirections(it,targetFrames,guideFrames)}?:NexusAnimationStudioPlan.timedDirections(text,cap-2,guideFrames)
        val phaseSources=selected.filter(NexusMotionPhaseCooperation::accepts).map{NexusMotionPhaseCooperation.source(c,it,signal)}
        fun clockWire(directions:List<NexusAnimationStudioPlan.Direction>)=JSONArray(directions.map{JSONObject().put("text",it.text).put("first",it.first).put("end",it.end)})
        val identity=JSONObject().put("schema",if(authoredClock)"nexus.e04-rig-guidance/11" else if(visibilityGuidance)"nexus.e04-rig-guidance/10" else "nexus.e04-rig-guidance/9").put("producer",pin.sha).put("revision",pin.revision).put("model",item.sha)
            .put("project",project).put("plan",text).put("knowledge",JSONArray(exact)).put("references",JSONArray(refs.map{it.json()})).put("fps",fps).put("loop",loop).put("steps",steps)
            .put("targetFrames",targetFrames).put("guideFrames",guideFrames).put("guideFps",actualFps)
            .apply{modelAnchor?.let{put("actualModelAnchorSha256",NexusAnimationSequence.sha(it.rgba));put("actualModelOpeningRegistration",p.digest(it.registration))}}
        if(themeSelections.isNotEmpty())identity.put("themeSelections",NexusSpatialThemeComposition.selectionWire(themeSelections))
        if(authoredClock)identity.put("targetDirectionClock",clockWire(checkNotNull(targetDirections))).put("sampledDirectionClock",clockWire(directions))
            .put("contextCapacity",cap).put("fullAuthoredLoop",loop).put("visibilityGuidance",visibilityGuidance)
        if(phaseSources.isNotEmpty())identity.put("phaseSourceContext",p.digest(p.canonical(NexusMotionPhaseCooperation.context(phaseSources))))
        if(characterAnchors.length()>0)identity.put("characterAppearanceSources",JSONArray((0 until characterAnchors.length()).map{JSONObject(characterAnchors.getJSONObject(it).toString()).apply{remove("rgba")}}))
        val id=p.digest(identity);val folder=store.directory(store.base(c,pin),"rig-guidance");val file=File(folder,id);require(file.canonicalFile==file)
        if(file.isFile){val row=JSONObject(file.readText());require(row.getString("identity")==id&&p.digest(row.getJSONObject("request"))==id&&row.getString("receipt")==p.digest(JSONObject(row.toString()).apply{remove("receipt")}));
            val law=row.getJSONObject("guide").getJSONObject("law");if(refs.isEmpty()&&modelAnchor!=null){val registration=law.getJSONObject("registeredOpening");require(registration.getString("guideOpeningSha256")==NexusAnimationSequence.sha(modelAnchor.rgba)&&
                p.same(JSONObject(registration.toString()).apply{remove("guideOpeningSha256")},modelAnchor.registration))}
            if(visibilityGuidance)NexusAnimationVisibilityBank.resolve(c,pin,law.getJSONObject("visibilityBank"),signal)
            return@exclusive Guide(id,row.getJSONObject("guide"))}
        val windows=store.directory(folder,id+"-windows");var anchor=refs.firstOrNull()?.sample(c,w,h,signal)?:modelAnchor?.rgba?.also{require(it.size==stride)}
        val opening=if(refs.isEmpty())modelAnchor else null
        var firstGuideDigest:String?=null
        if(anchor==null)selected.singleOrNull{it.optString("profile")=="K01"}?.let{character->val original=NexusVisualKnowledge.animationAnchor(c,character,w,h,signal);anchor=NexusAnimationSequence.unpack(original.getString("rgba"),stride)}
        val knowledge=NexusVisualKnowledge.production(c,"E04",selected,signal);val tracks=JSONArray();val source=JSONArray();val observedAnchors=JSONArray();val phase=JSONArray();phase.put(0.0)
        val scene=if(selected.isEmpty())null else NexusArtworkKnowledge.prepare(c,selected,p.digest(id+"/scene-construction"),NexusArtworkPlan(themeSelections=themeSelections),signal,"E04").construction
        if(phaseSources.isNotEmpty())checkNotNull(scene).put("authoredMotionPhaseIntent",NexusMotionPhaseCooperation.context(phaseSources))
        var total=0.0;var supported=false;var prior:ByteArray?=null;var offset=0
        val visibility=if(visibilityGuidance)NexusAnimationVisibilityBank.Writer(folder,id,w,h,guideFrames,signal)else null
        try{
        NexusVisualKnowledge.read(c,pin,signal){native->
            fun invoke(q:JSONObject)=JSONObject(native.request(q.put("method","nativeAnimationSequence").put("expected",pin.revision).toString())).also{
                require(it.getString("revision")==pin.revision&&it.getString("namespace")==pin.namespace&&!it.getBoolean("qualityAccepted"))}
            if(authoredClock&&loop&&anchor==null){
                // Establish one actual learned opening, then use that exact
                // sample at BOTH endpoints of the full authored cycle.
                // This is a private retained source, not a user asset.
                val retained=File(windows,"loop-opening");require(retained.canonicalFile==retained)
                if(retained.isFile){
                    val row=JSONObject(retained.readText());require(row.getString("scope")==id&&row.getString("receipt")==p.digest(JSONObject(row.toString()).apply{remove("receipt")}))
                    anchor=NexusAnimationSequence.unpack(row.getString("rgba"),stride).also{require(NexusAnimationSequence.sha(it)==row.getString("sha256"))}
                }else{
                    val q=JSONObject().put("mode","generate").put("instruction",directions.first().text)
                        .put("seed",p.digest(id+"/loop-opening")).put("knowledge",knowledge)
                    steps?.let{q.put("steps",it)};scene?.let{q.put("animationConstruction",it)}
                    if(characterAnchors.length()>0)q.put("characterAnchors",characterAnchors)
                    val result=invoke(q);val n=frames-result.getInt("splice")
                    val actual=NexusAnimationSequence.unpack(result.getString("orderedRgba"),Math.multiplyExact(n,stride))
                    require(NexusAnimationSequence.sha(actual)==result.getString("sha256"))
                    val first=actual.copyOfRange(0,stride);anchor=first
                    val row=JSONObject().put("scope",id).put("rgba",NexusAnimationSequence.hex(first)).put("sha256",NexusAnimationSequence.sha(first))
                    row.put("receipt",p.digest(row));store.write(retained,p.utf8(row.toString()))
                }
            }
            for((i,direction) in directions.withIndex()){
                while(offset<direction.end){
                    signal.throwIfCanceled();NexusPhoneBudget.ready(c,signal);report("Constructing rig motion · $offset of $guideFrames guide frames")
                    val seed=p.digest(id+"/$offset");val previous=prior
                    val checkpoint=File(windows,p.digest(JSONObject().put("id",id).put("offset",offset).put("dir",i).put("previous",previous?.let(NexusAnimationSequence::sha))))
                    require(checkpoint.canonicalFile==checkpoint)
                    val visibilityChunk=File(windows,checkpoint.name+"-visibility");require(visibilityChunk.canonicalFile==visibilityChunk)
                    val row=if(checkpoint.isFile){JSONObject(checkpoint.readText()).also{saved->
                        require(saved.getString("scope")==checkpoint.name&&saved.getString("receipt")==p.digest(JSONObject(saved.toString()).apply{remove("receipt")}))
                        if(characterAnchors.length()>0)NexusAnimationSequence.verifyCharacterAnchorReceipt(characterAnchors,saved.getJSONArray("characterMemoryPages"))}}
                    else{
                        val q=JSONObject().put("mode","generate").put("instruction",direction.text).put("seed",seed).put("knowledge",knowledge)
                        steps?.let{q.put("steps",it)};scene?.let{q.put("animationConstruction",it)}
                        if(characterAnchors.length()>0)q.put("characterAnchors",characterAnchors)
                        val chosenReference=if(refs.size>1)refs[(offset.toLong()*(refs.size-1)/(guideFrames-1)).toInt()].sample(c,w,h,signal)else anchor
                        chosenReference?.let{q.put("anchor",NexusAnimationSequence.hex(it))};previous?.let{q.put("previous",NexusAnimationSequence.hex(it)).put("recall",0.25)}
                        // For actual E03 source registration, establish the
                        // exact rendered pose as a real native opening key;
                        // source conditioning alone does not ensure the
                        // decoder's first generated frame equals it.
                        if(authoredClock&&loop){
                            val exact=NexusAnimationSequence.hex(checkNotNull(anchor))
                            q.put("keys",JSONObject().put("from",exact).put("to",exact).put("duration",guideFrames).put("offset",offset))
                                .put("registeredDrawingResidual",JSONObject().put("schema",E04Take.KEY_CONTINUITY).put("consumedDirectionFrames",direction.end-offset))
                        }else if(offset==0&&opening!=null)q.put("keys",JSONObject().put("from",NexusAnimationSequence.hex(opening.rgba))
                            .put("duration",minOf(frames,direction.end)).put("offset",0))
                        val result=invoke(q);if(characterAnchors.length()>0)NexusAnimationSequence.verifyCharacterAnchorReceipt(characterAnchors,result.getJSONObject("appearanceMemoryReceipt").getJSONArray("pages"))
                        val n=frames-result.getInt("splice");require(n>0)
                        val actual=NexusAnimationSequence.unpack(result.getString("orderedRgba"),Math.multiplyExact(n,stride));require(NexusAnimationSequence.sha(actual)==result.getString("sha256"))
                        val used=minOf(n,direction.end-offset);require(used>0)
                        // Only actual consumed samples enter the observer:
                        // a discarded decoder tail cannot change the
                        // contextual alternative-motion specialist's choice.
                        val usedBytes=actual.copyOf(used*stride)
                        val raw=if(previous==null)usedBytes else previous+usedBytes
                        val count=raw.size/stride;require(count in 2..frames)
                        val observed=invoke(JSONObject().put("mode","motion-observe").put("count",count).put("fps",actualFps).put("rgba",NexusAnimationSequence.hex(raw)).put("sha256",NexusAnimationSequence.sha(raw)).put("loop",false)
                            .put("instruction",direction.text).apply{scene?.let{put("animationConstruction",it)}}).getJSONObject("motionGuide")
                        require(!observed.getBoolean("independentMotionCapture")&&observed.getString("sourceSha256")==NexusAnimationSequence.sha(raw))
                        val all=observed.getJSONObject("law").getJSONArray("tracks");require(all.length()==count-1)
                        // One transition between the two known predecessor
                        // samples was already covered. Keep only the actual
                        // new transitions, and never an unused decoder tail.
                        val skip=if(previous==null)0 else 1;val countUsed=if(previous==null)used-1 else used
                        val retained=JSONArray((skip until skip+countUsed).map{all.getJSONArray(it)})
                        val evidence=observed.getJSONObject("evidence");val canvas=evidence.getJSONArray("measuredCanvas")
                        require(canvas.length()==2&&canvas.getInt(0)==w&&canvas.getInt(1)==h)
                        val intervals=evidence.getJSONArray("intervals");require(intervals.length()==count-1)
                        val evidenceDigest=p.digest(evidence);val pixelsDigest=observed.getString("sourceSha256")
                        val retainedAnchors=JSONArray((skip until skip+countUsed).map{at->val row=intervals.getJSONObject(at)
                            JSONObject().put("sourceAnchorPixels",row.getJSONArray("sourceAnchorPixels")).put("reciprocalMargins",row.getJSONArray("reciprocalMargins"))
                                .put("windowSourceSha256",pixelsDigest).put("windowEvidenceDigest",evidenceDigest).put("windowInterval",at).put("windowFrames",count)
                        })
                        val history=if(used>=2)usedBytes.copyOfRange(usedBytes.size-2*stride,usedBytes.size)
                            else checkNotNull(previous).copyOfRange(stride,2*stride)+usedBytes
                        val saved=JSONObject().put("scope",checkpoint.name).put("offset",offset).put("used",used).put("tracks",retained)
                        if(visibility!=null){
                            val mask=NexusAnimationVisibilityBank.pack(usedBytes,w,h,used)
                            store.write(visibilityChunk,mask)
                            saved.put("visibilitySha256",NexusAnimationSequence.sha(mask)).put("visibilityBytes",mask.size)
                        }
                        saved
                            .put("anchors",retainedAnchors).put("prior",NexusAnimationSequence.hex(history)).put("priorSha256",NexusAnimationSequence.sha(history))
                            .put("source",JSONObject().put("sourceSha256",observed.getString("sourceSha256")).put("observedFrames",count).put("usedFrames",used)
                                .put("evidenceDigest",evidenceDigest))
                        if(offset==0)saved.put("first",NexusAnimationSequence.hex(usedBytes.copyOfRange(0,stride)))
                        if(characterAnchors.length()>0)saved.put("characterMemoryPages",result.getJSONObject("appearanceMemoryReceipt").getJSONArray("pages"))
                        saved.put("receipt",p.digest(saved));store.write(checkpoint,p.utf8(saved.toString()));saved
                    }
                    val used=row.getInt("used");require(row.getInt("offset")==offset&&used in 1..minOf(frames,direction.end-offset))
                    if(visibility!=null){
                        val maskBytes=Math.multiplyExact(NexusAnimationVisibilityBank.stride(w,h),used)
                        require(row.getInt("visibilityBytes")==maskBytes&&visibilityChunk.isFile&&visibilityChunk.length()==maskBytes.toLong())
                        val mask=visibilityChunk.readBytes();require(mask.size==maskBytes&&NexusAnimationSequence.sha(mask)==row.getString("visibilitySha256"))
                        visibility.append(mask,used)
                    }
                    val next=NexusAnimationSequence.unpack(row.getString("prior"),2*stride);require(NexusAnimationSequence.sha(next)==row.getString("priorSha256"))
                    if(offset==0){
                        val first=NexusAnimationSequence.unpack(row.getString("first"),stride);firstGuideDigest=NexusAnimationSequence.sha(first)
                        if(opening!=null)require(first.contentEquals(opening.rgba)){"Actual rig guide missed its registered E03 opening"}
                        if(anchor==null)anchor=first
                    }
                    val rows=row.getJSONArray("tracks");val anchors=row.getJSONArray("anchors");val observedSource=row.getJSONObject("source")
                    require(rows.length()==used-(if(previous==null)1 else 0)&&anchors.length()==rows.length())
                    for(t in 0 until rows.length()){val vector=rows.getJSONArray(t);val measured=anchors.getJSONObject(t)
                        require(measured.getString("windowSourceSha256")==observedSource.getString("sourceSha256")&&measured.getString("windowEvidenceDigest")==observedSource.getString("evidenceDigest")&&
                            measured.getInt("windowInterval")==t+(if(previous==null)0 else 1)&&measured.getInt("windowFrames")==observedSource.getInt("observedFrames"))
                        tracks.put(vector);observedAnchors.put(measured);var sum=0.0;var support=0
                        for(k in 0 until vector.length()){if(vector.isNull(k))continue;val v=vector.getJSONArray(k);sum+=v.getDouble(0)*v.getDouble(0)+v.getDouble(1)*v.getDouble(1);support++}
                        if(support>0)supported=true;total+=kotlin.math.sqrt(sum/support.coerceAtLeast(1));phase.put(total)}
                    source.put(row.getJSONObject("source"));prior=next;offset+=used
                }
            }
        }
        require(offset==guideFrames&&tracks.length()==guideFrames-1&&observedAnchors.length()==tracks.length()&&supported){"No usable motion observation in the generated guide"}
        val closed=authoredClock&&loop
        if(closed){val last=checkNotNull(prior).copyOfRange(stride,2*stride);require(firstGuideDigest==NexusAnimationSequence.sha(last)&&last.contentEquals(checkNotNull(anchor))){"The full authored guide did not recover its exact opening pose"}}
        val normalized=JSONArray((0 until phase.length()).map{i->if(total>0)phase.getDouble(i)/total else i.toDouble()/(phase.length()-1)})
        val guide=JSONObject().put("schema","asterion.e04-generated-motion-guide/1").put("law",JSONObject().put("kind","Motion").put("fps",actualFps).put("tracks",tracks).put("phase",normalized).put("cycle",closed).put("observedRasterAnchors",JSONObject().put("schema","e04.actual-reciprocal-anchors/1").put("canvas",JSONArray(listOf(w,h))).put("intervals",observedAnchors).put("independentMotionCapture",false))).put("plates",source)
            .put("independentMotionCapture",false).put("cycleConstruction",if(closed)"full-authored-closed-motion"else if(loop)"forward-and-reverse-created-motion"else "finite-created-motion")
            .put("requestedFrames",targetFrames).put("observedGuideFrames",guideFrames)
        if(closed)guide.put("exactOpeningClosingSha256",checkNotNull(firstGuideDigest))
        if(opening!=null){val first=checkNotNull(firstGuideDigest);require(first==opening.registration.getString("rasterSha256"))
            guide.getJSONObject("law").put("registeredOpening",JSONObject(opening.registration.toString()).put("guideOpeningSha256",first))}
        visibility?.let{guide.getJSONObject("law").put("visibilityBank",it.seal())}
        val row=JSONObject().put("identity",id).put("request",identity).put("guide",guide);row.put("receipt",p.digest(row));store.write(file,p.utf8(row.toString()))
        // The sealed complete visibility bank is now independently
        // reopened and its receipt durable. Remove only redundant private
        // mask chunks; immutable motion/evidence checkpoints stay intact.
        if(visibility!=null){windows.listFiles()?.filter{it.name.matches(Regex("[0-9a-f]{64}-visibility"))&&it.canonicalFile==it&&it.isFile}?.forEach{it.delete()}}
        Guide(id,guide)
        }finally{visibility?.close()}
    }
    fun verify(c:Context,pin:NexusPrivateReviewSource.Binding,take:E04Take):JSONObject?{
        val id=take.studioRigGuidance?:return null;require(p.sha.matches(id))
        val path=File(store.directory(store.base(c,pin),"rig-guidance"),id);require(path.canonicalFile==path&&path.isFile)
        val row=JSONObject(path.readText());val request=row.getJSONObject("request");val receipt=row.remove("receipt")
        require(row.getString("identity")==id&&p.digest(request)==id&&receipt==p.digest(row)&&request.getString("producer")==pin.sha&&request.getString("revision")==pin.revision&&
            request.getString("project")==take.project&&request.getString("plan")==take.studioBrief&&p.canonical(request.getJSONArray("knowledge"))==p.canonical(JSONArray(take.knowledge))&&request.getInt("fps")==take.fps&&request.getBoolean("loop")==take.studioLoop&&
            (!request.has("targetFrames")||request.getInt("targetFrames")==take.shots.sumOf{it.frames})&&
            take.shots.all{it.surface?.sha==request.getString("model")}&&p.canonical(request.getJSONArray("references"))==p.canonical(JSONArray(take.shots.flatMap{it.originalKeys}.map{it.original}.distinctBy{it.sha}.map{it.json()})))
        if(request.getString("schema")=="nexus.e04-rig-guidance/11"){
            val capacity=request.getInt("contextCapacity");val target=take.shots.sumOf{it.frames};var start=0
            val dirs=ArrayList<NexusAnimationStudioPlan.Direction>()
            for(shot in take.shots){for(d in NexusAnimationStudioPlan.timedDirections(shot.instruction,capacity-2,shot.frames)){
                dirs.add(NexusAnimationStudioPlan.Direction(d.text,Math.addExact(start,d.first),Math.addExact(start,d.end)))
            };start=Math.addExact(start,shot.frames)}
            fun wire(d:List<NexusAnimationStudioPlan.Direction>)=JSONArray(d.map{JSONObject().put("text",it.text).put("first",it.first).put("end",it.end)})
            require(p.canonical(wire(dirs))==p.canonical(request.getJSONArray("targetDirectionClock"))&&
                p.canonical(wire(NexusAnimationStudioPlan.sampledDirections(dirs,target,request.getInt("guideFrames"))))==p.canonical(request.getJSONArray("sampledDirectionClock")))
            val guide=row.getJSONObject("guide");require(guide.getJSONObject("law").getBoolean("cycle")==take.studioLoop)
            if(take.studioLoop)require(p.sha.matches(guide.getString("exactOpeningClosingSha256"))&&guide.getString("cycleConstruction")=="full-authored-closed-motion")
        }
        row.getJSONObject("guide").getJSONObject("law").optJSONObject("visibilityBank")?.let{bank->
            require(bank.getString("guide")==id&&bank.getInt("frames")==request.getInt("guideFrames")&&request.getString("schema") in setOf("nexus.e04-rig-guidance/10","nexus.e04-rig-guidance/11"))
        }
        row.getJSONObject("guide").getJSONObject("law").optJSONObject("registeredOpening")?.let{registration->
            require(registration.getString("originalSha256")==request.getString("model")&&registration.getString("rasterSha256")==request.getString("actualModelAnchorSha256")&&
                registration.getString("guideOpeningSha256")==registration.getString("rasterSha256")&&
                p.digest(JSONObject(registration.toString()).apply{remove("guideOpeningSha256")})==request.getString("actualModelOpeningRegistration"))
        }
        return JSONObject().put("identity",id).put("receipt",receipt).put("independentMotionCapture",false).put("cycleConstruction",row.getJSONObject("guide").getString("cycleConstruction")).apply{
            row.getJSONObject("guide").getJSONObject("law").optJSONObject("visibilityBank")?.let{put("visibilityBankSha256",it.getString("sha256"))}
        }
    }
}
