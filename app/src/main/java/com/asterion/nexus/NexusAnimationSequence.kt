package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Only E04 creates or projects frames. Nexus owns shot selection, exact
 * source pins, window durability, byte-stream encoding and readback. */
internal object NexusAnimationSequence {
    private val p=NexusCorpusProtocol
    private val store=NexusAnimationTakes
    private val digits="0123456789abcdef"
    internal fun hex(data:ByteArray)=buildString(Math.multiplyExact(data.size,2)){
        for(b in data){append(digits[(b.toInt() ushr 4) and 15]);append(digits[b.toInt() and 15])}
    }
    internal fun unpack(data:String,size:Int):ByteArray {
        require(data.length==Math.multiplyExact(size,2))
        return ByteArray(size){i->((data[i*2].digitToInt(16) shl 4) or data[i*2+1].digitToInt(16)).toByte()}
    }
    internal fun sha(bytes:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private data class Window(val bytes:ByteArray,val frames:Int,val id:String)

    /** Address the unframed plate by only its content inputs. Changing a
     * lens or a different shot never invalidates it. A changed identity
     * reference DOES invalidate every shot that actually consumes it. */
    private fun plate(base:File,request:JSONObject,stride:Int,maximum:Int,
                      continued:Boolean,writing:NexusAnimationWriting.Evidence?,invoke:(JSONObject)->JSONObject):Window{
        val key=p.digest(request)
        val index=File(store.directory(base,"index"),key)
        val blobs=store.directory(base,"plates")
        fun checked(data:ByteArray,id:String):Window {
            require(sha(data)==id&&data.size%stride==0){"A saved Animation window changed"}
            val n=data.size/stride
            require(if(continued)n in (maximum-maximum/2)..(maximum-2) else n==maximum)
            return Window(data,n,id)
        }
        if(index.exists()){
            require(index.isFile&&index.canonicalFile==index)
            val id=if(writing==null){
                require(index.length()==64L)
                index.readText()
            }else{
                require(index.length() in 1..4096L)
                val row=JSONObject(index.readText())
                require(row.get("scope")==key)
                val evidence=row.getJSONObject("writing")
                val blob=row.getString("blob")
                require(row.getString("receipt")==p.digest(key+blob+p.canonical(evidence)))
                writing.observe(evidence)
                blob
            }
            require(p.sha.matches(id))
            val source=File(blobs,id)
            require(source.isFile&&source.canonicalFile==source&&source.length() in 1..Math.multiplyExact(stride,maximum).toLong())
            return checked(source.readBytes(),id)
        }
        val out=invoke(request)
        require(out.getInt("frames")==maximum&&out.getBoolean("sourceConditioned")==(request.has("anchor")||request.has("keys")))
        if(request.has("keys"))require(out.optString("keyframeSpace")=="unprojected-scene-plate/1"){
            "This Animation runtime does not support authored keyframes"
        }
        val n=maximum-out.getInt("splice")
        require(n in 1..maximum)
        val result=checked(unpack(out.getString("orderedRgba"),Math.multiplyExact(n,stride)),out.getString("sha256"))
        store.write(File(blobs,result.id),result.bytes)
        if(writing==null)store.write(index,p.utf8(result.id)) else{
            val evidence=out.getJSONObject("writing")
            writing.observe(evidence)
            val row=JSONObject().put("scope",key).put("blob",result.id).put("writing",evidence)
                .put("receipt",p.digest(key+result.id+p.canonical(evidence)))
            store.write(index,p.utf8(p.canonical(row)))
        }
        return result
    }

    fun run(c:Context,pin:NexusPrivateReviewSource.Binding,take:E04Take,signal:CancellationSignal,
            consent:String?=null,permit:String?=null,report:(String)->Unit):String=NexusPhoneBudget.exclusive(c,signal){
        val total=take.check()
        require(consent==NexusDirectorReview.gate(pin,take)){"Confirm this edition and the exact unqualified draft before production"}
        val route=NexusMeasuredProduction.current(c,pin,permit)
        if(route!=null)require(consent==null&&take.seed=="0"&&take.shots.all{it.from!=it.to&&'/' !in it.instruction}){
            "Use a moving camera for each shot. For keys, audio, stages, custom inputs or protected revisions use the general Director."
        }
        val base=store.base(c,pin)
        val key=store.save(base,take)
        val available=NexusVisualKnowledge.list(c,"E04")
        val selected=take.knowledge.map{sha->available.singleOrNull{it.getString("sha256")==sha}
            ?:error("A selected Knowledge revision is no longer available")}
        val knowledge=route?.operators(c,signal)?:NexusVisualKnowledge.production(c,"E04",selected,signal)
        val closure=JSONArray()
        for(i in 0 until knowledge.length()){
            val entry=knowledge.getJSONObject(i)
            closure.put(JSONObject().apply{
                for(k in listOf("profile","namespace","revision","sha256","manifestChunk"))put(k,entry.getString(k))
            })
        }
        NexusControlAnimation.validateClosure(c,take,pin,closure,signal)
        NexusVisualKnowledge.read(c,pin,signal){native->
            fun invoke(q:JSONObject):JSONObject {
                NexusPhoneBudget.ready(c,signal)
                val response=JSONObject(native.request(q.put("method","nativeAnimationSequence")
                    .put("expected",pin.revision).toString()))
                require(response.getString("revision")==pin.revision&&response.getString("namespace")==pin.namespace&&
                    response.getString("schema")=="asterion.e04-window/1"&&!response.getBoolean("qualityAccepted"))
                return response
            }
            val layout=invoke(JSONObject().put("mode","inspect"))
            val width=layout.getInt("width");val height=layout.getInt("height")
            val window=layout.getInt("frames");require(window>=4)
            if(route!=null)require(take.shots.all{it.frames>window}){"Each reviewed camera shot must exceed $window frames."}
            val codec=NexusAnimationFrames(width,height,total,take.fps)
            val stride=codec.stride
            val windowBytes=Math.multiplyExact(stride,window)
            require(windowBytes.toLong()*40<Runtime.getRuntime().maxMemory()){"Animation window exceeds managed memory allowance"}
            val grant=NexusNativeTaskOptions.positiveInteger(NexusIntegratedExecutables.retained(c,pin).admission.resources,"output_bytes")
            val maximum=minOf(grant,codec.limit,NexusCreatorSpans.STORAGE_LIMIT)
            val record=JSONObject().put("schema",store.SCHEMA).put("revision",pin.revision).put("executable",pin.sha)
                .put("project",take.project).put("sequence",take.sequence).put("plan",key).put("previous",take.parent)
                .put("layout",layout).put("frames",total).put("fps",take.fps).put("maximumApngBytes",maximum)
                .put("knowledge",closure).put("scope","learned-scene-plates").put("qualityAccepted",false)
            route?.mark(record)
            val work=store.directory(base,"work")
            val animation=File(work,"$key.apng")
            require(animation.canonicalFile==animation)
            val worstCase=Math.multiplyExact(maximum,2L)
            require(NexusPhoneBudget.spendable(work)+animation.length()>=worstCase){"Not enough room for both APNG copies and the storage reserve"}
            record.put("appearanceSource",take.reference?.json())
            val parent=take.reviseOnly?.let{
                val saved=NexusIntegratedResults.sequence(c,pin,checkNotNull(take.parent))
                take.checkTarget(saved.take)
                take.repair?.check(take.shots.single{it.id==take.reviseOnly}.frames,width,height)
                require(saved.codec.w==width&&saved.codec.h==height&&p.same(saved.record.getJSONObject("layout"),layout))
                require(p.canonical(saved.record.getJSONArray("knowledge"))==p.canonical(closure)){"The original Knowledge closure changed"}
                NexusIntegratedResults.verify(saved.file,saved.saved,signal)
                record.put("protectedSource",saved.saved.sha).put("revisedShot",it)
                saved
            }
            record.put("brief",take.brief)
            val identities=store.directory(base,"anchors")
            var identity:ByteArray?=parent?.let{
                val digest=it.record.getString("identityReference")
                require(p.sha.matches(digest))
                val original=File(identities,digest)
                require(original.canonicalFile==original&&original.isFile&&original.length()==stride.toLong()){
                    "The opening identity is unavailable. Reopen or regenerate the parent before targeting a cut."
                }
                original.readBytes().also{data->require(sha(data)==digest)}
            }?:take.reference?.sample(c,width,height,signal)
            val scripts=NexusAnimationWriting.Selection(c,take.project,signal)
            val shotEvidence=JSONArray()
            var unseen=0L
            val proof=parent?.let{it.codec.open(it.file,it.digest)}.use{prior->
                codec.write(animation){sink->
                var done=0
                for((i,shot) in take.shots.withIndex()){
                    val before=parent?.record?.getJSONArray("shotEvidence")?.getJSONObject(i)
                    if(before!=null)require(before.getString("id")==shot.id&&before.getInt("frames")==shot.frames)
                    val content=MessageDigest.getInstance("SHA-256")
                    val plates=MessageDigest.getInstance("SHA-256")
                    var gaps=0L
                    fun emit(bytes:ByteArray){
                        signal.throwIfCanceled()
                        require(NexusPhoneBudget.spendable(work)>stride+maximum){"Storage reserve reached. The completed Animation windows are safe."}
                        content.update(bytes)
                        sink.frame(bytes)
                        require(animation.length()<=maximum){"The animation exceeds this edition's output allowance"}
                    }
                    if(prior!=null&&shot.id!=take.reviseOnly){
                        report("Preserving shot ${i+1} of ${take.shots.size}")
                        repeat(shot.frames){j->
                            if(j%window==0)NexusPhoneBudget.ready(c,signal)
                            emit(prior.next())
                        }
                        val old=checkNotNull(before)
                        require(p.hex(content.digest())==old.getString("rgbaSha256")){"An unchanged shot differs from the original"}
                        shotEvidence.put(old)
                        unseen=Math.addExact(unseen,old.getLong("coverageGaps"))
                        done+=shot.frames
                        continue
                    }
                    val guard=take.repair?.let{NexusAnimationRepair(it,shot.frames)}
                    val writing=shot.writing?.let{NexusAnimationWriting.Evidence(it)}
                    val script=shot.writing?.let{scripts.resolve(it).put("duration",shot.frames)}
                    val stage=E04Stage.prepare(c,shot,take.project,width,height,windowBytes,signal)
                    val mesh=NexusAnimationSurface.prepare(c,shot.surface,take.project,width,height,windowBytes,pin,signal)
                    val opening=shot.keyIn?.sample(c,width,height,signal)
                    val closing=shot.keyOut?.sample(c,width,height,signal)
                    val keys=opening?.let{first->JSONObject().put("from",hex(first)).put("to",closing?.let(::hex))
                        .put("duration",shot.frames)}
                    var previous:ByteArray?=null
                    var offset=0
                    while(offset<shot.frames){
                        NexusPhoneBudget.ready(c,signal)
                        report("Shot ${i+1} of ${take.shots.size}  ·  $done of $total frames")
                        val shotAddress=if(route==null)shot.id else NexusAnimationReview.identifier(i)
                        val seed=p.digest("${take.seed}/$shotAddress/$offset")
                        val source=JSONObject().put("schema","nexus.e04-plate/1").put("producer",pin.sha)
                            .put("layout",layout).put("mode","generate").put("instruction",shot.instruction)
                            .put("seed",seed).put("knowledge",knowledge)
                        identity?.let{source.put("anchor",hex(it))}
                        keys?.let{source.put("keys",it.put("offset",offset))}
                        previous?.let{source.put("previous",hex(it)).put("recall",take.recall)}
                        script?.let{source.put("writing",it.put("offset",offset))}
                        val clip=plate(base,source,stride,window,previous!=null,writing,::invoke)
                        if(identity==null)identity=clip.bytes.copyOfRange(0,stride)
                        previous=clip.bytes.copyOfRange(clip.bytes.size-2*stride,clip.bytes.size)
                        val count=minOf(shot.frames-offset,clip.frames)
                        val used=clip.bytes.copyOf(count*stride)
                        if(offset==0&&opening!=null)require(used.copyOfRange(0,stride).contentEquals(opening))
                        if(offset+count==shot.frames&&closing!=null)require(used.copyOfRange(used.size-stride,used.size).contentEquals(closing))
                        plates.update(used)
                        val camera=JSONObject().put("mode","project").put("count",count)
                            .put("duration",shot.frames).put("offset",offset)
                            .put("from",JSONArray(shot.from)).put("to",JSONArray(shot.to))
                            .put("interpolation",if(shot.ease)"ease" else "linear")
                        val surface=mesh?.project(base,camera,signal,::invoke,report)
                        val projection=invoke(camera.put("plates",hex(used)).put("layers",stage?.input)
                            .put("surface",surface))
                        val pixels=unpack(projection.getString("orderedRgba"),used.size)
                        require(sha(pixels)==projection.getString("sha256"))
                        if(mesh==null){
                            require(!projection.has("surfaceEvidence")&&projection.getString("projection")==
                                if(stage==null)"perspective-z0-plane/1" else E04Stage.SCHEMA)
                        }else mesh.observe(projection,checkNotNull(surface),count)
                        if(stage==null)require(!projection.has("stageEvidence"))else stage.observe(projection,offset,count)
                        val missing=projection.getJSONArray("unobservedPixels");require(missing.length()==count)
                        repeat(count){j->
                            val missingPixels=missing.getLong(j)
                            require(missingPixels in 0 until stride.toLong()/4)
                            gaps=Math.addExact(gaps,missingPixels)
                            val parentFrame=prior?.next()
                            val frame=pixels.copyOfRange(stride*j,stride*(j+1))
                            if(guard!=null){
                                val original=checkNotNull(parentFrame)
                                val mask=if(guard.scope.needsMask(offset+j)){
                                    NexusPhoneBudget.ready(c,signal)
                                    NexusAnimationRepair.localize(base,shot,offset+j,original,script,::invoke)
                                }else null
                                guard.enforce(offset+j,original,frame,mask){signal.throwIfCanceled()}
                            }
                            emit(frame)
                        }
                        done+=count;offset+=count
                    }
                    unseen=Math.addExact(unseen,gaps)
                    shotEvidence.put(JSONObject().put("id",shot.id).put("frames",shot.frames)
                        .put("repair",guard?.evidence(checkNotNull(parent).saved.sha))
                        .put("writing",writing?.result())
                        .put("stage",stage?.evidence(shot.frames)).put("surface",mesh?.evidence(shot.frames,signal))
                        .put("coverageGaps",gaps).put("rgbaSha256",p.hex(content.digest()))
                        .put("plateSha256",p.hex(plates.digest())).put("keyIn",shot.keyIn?.json()).put("keyOut",shot.keyOut?.json())
                        .put("keyInPlate",opening?.let(::sha)).put("keyOutPlate",closing?.let(::sha)))
                }
                prior?.finish()
                }
            }
            report("Checking the published clock and every frame")
            require(animation.length()<=maximum)
            codec.readback(animation,proof){signal.throwIfCanceled()}
            if(take.cues.isNotEmpty()){
                val remaining=minOf(grant,NexusCreatorSpans.STORAGE_LIMIT)-animation.length()
                record.put("movie",NexusAnimationMovie.render(c,base,take,animation,codec,proof,
                    remaining,signal,::invoke,report))
            }
            store.write(File(identities,sha(checkNotNull(identity))),checkNotNull(identity))
            record.put("orderedRgbaSha256",p.hex(proof)).put("shotEvidence",shotEvidence)
                .put("coverageGaps",unseen).put("exactTiming",true)
                .put("projection",when{
                    take.shots.any{it.surface!=null}->NexusAnimationSurface.SCHEMA
                    take.shots.any{it.layers.isNotEmpty()}->E04Stage.SCHEMA
                    else->"perspective-z0-plane/1"
                })
                .put("identityReference",sha(checkNotNull(identity)))
            signal.throwIfCanceled()
            route?.check(c)
            val id=NexusIntegratedResults.retainSequence(c,pin,animation,take.name,record,signal)
            store.write(File(store.directory(base,"published"),key),p.utf8(id))
            animation.delete()
            if(unseen>0)report("$unseen projected samples fell outside the scene before any protected pixels were restored.")
        }
        key
    }
}
