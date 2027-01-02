package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Ordinary E03's complete self-contained GLB is not the historical measured
 * strip. Preserve its exact source bytes and full authored rig/material
 * catalog while E04 derives actual portable local joint animation. */
internal object NexusAnimationGeneralRig {
    private val p=NexusCorpusProtocol
    private val store=NexusAnimationTakes
    internal const val SCHEMA="asterion.e04-general-rig-clip/1"
    internal const val ACTION_CLOCK="asterion.e04-direct-learned-action-clock/1"
    data class Clip(val key:String,val file:File,val sha:String,val bytes:Long,val receipt:JSONObject)
    data class Opening(val rgba:ByteArray,val registration:JSONObject)
    private fun folder(c:Context,pin:NexusPrivateReviewSource.Binding):File{
        val base=if(pin.profile=="E03"){
            require(pin.kind=="integrated"&&p.sha.matches(pin.sha))
            store.directory(store.directory(c.noBackupFilesDir.canonicalFile,"nexus-geometry-motion"),pin.sha)
        }else store.base(c,pin)
        return store.directory(base,"general-rig-clips")
    }
    private fun verifyBytes(file:File,size:Long,sha:String,signal:CancellationSignal){
        require(file.isFile&&file.canonicalFile==file&&file.length()==size&&p.sha.matches(sha))
        val md=MessageDigest.getInstance("SHA-256");file.inputStream().use{source->val block=ByteArray(65536);while(true){signal.throwIfCanceled();val n=source.read(block);if(n<0)break;if(n>0)md.update(block,0,n)}}
        require(p.hex(md.digest())==sha);NexusGeometryRetained.checkGlb(file,size,signal::throwIfCanceled)
    }
    /** The native general-rig receiver consumes a read-only exact descriptor,
     * not the editable E03 native-state sidecar. Its ordinary complete GLB
     * may survive as a separately certified cloud result. A legacy measured
     * rig or missing native editable state is not replaced by this route. */
    private fun <T> withOwner(c:Context,source:E04ModelSource,project:String,signal:CancellationSignal,
                              block:(File,()->Unit)->T):T{
        if(source is E04ModelSource.Original){
            val file=source.item.open(c,signal)
            return block(file,signal::throwIfCanceled)
        }
        source as E04ModelSource.Retained
        val saved=source.item
        require(saved.profile=="E03"&&saved.mime==NexusGeometryRetained.MIME&&saved.file==NexusGeometryRetained.FILE&&saved.project.orEmpty()==project)
        return source.inspect(c,signal){file,current->
            val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,saved.id))
            val receipt=JSONObject(raw.toString(Charsets.UTF_8))
            require(receipt.getString("id")==saved.id&&receipt.getString("profile")=="E03"&&
                receipt.getString("project")==project&&receipt.getString("namespace")==saved.namespace&&
                receipt.getString("revision")==saved.revision&&receipt.getString("executableSha256")==saved.producer)
            require(receipt.getJSONObject("nativeResult").has("geometryStudio")){"Choose a complete native E03 Studio model"}
            current()
            block(file,current)
        }
    }
    private fun invoke(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,source:File,sha:String,size:Long,q:JSONObject,destination:File?=null,visibility:File?=null,responsive:File?=null,motionSource:File?=null):JSONObject{
        return NexusVisualKnowledge.read(c,pin,signal){native->
            ParcelFileDescriptor.open(source,ParcelFileDescriptor.MODE_READ_ONLY).use{input->
                fun request():JSONObject=JSONObject(native.request(q.put("method","nativeAnimationSequence").put("expected",pin.revision)
                    .put("sourceFd",input.fd).put("sourceSha256",sha).put("sourceBytes",size).toString())).also{
                    require(it.getString("revision")==pin.revision&&it.getString("namespace")==pin.namespace&&it.getString("sourceSha256")==sha)}
                fun destinationRequest():JSONObject=if(destination==null)request() else ParcelFileDescriptor.open(destination,ParcelFileDescriptor.MODE_READ_WRITE).use{out->q.put("destinationFd",out.fd);request()}
                fun withVisibility():JSONObject=if(visibility==null)destinationRequest() else ParcelFileDescriptor.open(visibility,ParcelFileDescriptor.MODE_READ_ONLY).use{mask->
                    q.put("visibilityFd",mask.fd);destinationRequest()
                }
                fun withResponse():JSONObject=if(responsive==null)withVisibility() else ParcelFileDescriptor.open(responsive,ParcelFileDescriptor.MODE_READ_ONLY).use{bank->q.put("responsiveFd",bank.fd);withVisibility()}
                if(motionSource==null)withResponse() else ParcelFileDescriptor.open(motionSource,ParcelFileDescriptor.MODE_READ_ONLY).use{donor->q.put("motionSourceFd",donor.fd);withResponse()}
            }
        }
    }
    fun inspectOriginal(c:Context,pin:NexusPrivateReviewSource.Binding,source:E04OriginalModel,signal:CancellationSignal):JSONObject{
        val file=source.open(c,signal)
        return invoke(c,pin,signal,file,source.sha,source.bytes,JSONObject().put("mode","general-rig-inspect")).also{
            require(it.getString("schema")=="asterion.e04-general-rig/1"&&it.getString("sourceSha256")==source.sha)
        }
    }
    /** Exact native rig eligibility, not a filename/triangle-count guess. */
    fun inspectRetained(c:Context,pin:NexusPrivateReviewSource.Binding,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):JSONObject{
        return E04ModelSource.Retained(saved).use{source->
            withOwner(c,source,saved.project.orEmpty(),signal){file,_->
                invoke(c,pin,signal,file,source.sha,source.bytes,JSONObject().put("mode","general-rig-inspect"))
            }
        }
    }
    fun inspectRetainedClip(c:Context,pin:NexusPrivateReviewSource.Binding,clip:Clip,signal:CancellationSignal):JSONObject{
        verifyBytes(clip.file,clip.bytes,clip.sha,signal)
        return invoke(c,pin,signal,clip.file,clip.sha,clip.bytes,JSONObject().put("mode","general-rig-inspect"))
    }
    /** Reopen the exact completed derivative and assess its newly produced
     * GLB's actual local key curves, without fitting or changing the receiver. */
    fun observeRetainedCycle(c:Context,pin:NexusPrivateReviewSource.Binding,clip:Clip,base:JSONObject,signal:CancellationSignal):JSONObject{
        verifyBytes(clip.file,clip.bytes,clip.sha,signal)
        val before=base.getJSONArray("authoredClips")
        val prior=(0 until before.length()).map(before::getJSONObject).associateBy{it.getInt("ordinal")}
        require(prior.size==before.length()&&base.getString("sourceSha256")==clip.receipt.getString("sourceSha256"))
        val frames=clip.receipt.getInt("frames");val fps=clip.receipt.getInt("fps")
        val actual=invoke(c,pin,signal,clip.file,clip.sha,clip.bytes,JSONObject().put("mode","general-rig-inspect")
            .put("observedPeriodicCurve",JSONObject().put("previousOrdinals",JSONArray(prior.keys.sorted())).put("frames",frames).put("fps",fps).put("allowFinite",true)))
        val after=actual.getJSONArray("authoredClips")
        val retained=(0 until after.length()).map(after::getJSONObject).associateBy{it.getInt("ordinal")}
        require(retained.size==after.length()&&prior.all{(ordinal,row)->p.same(row,retained.getValue(ordinal))})
        val added=(retained.keys-prior.keys).single()
        val report=actual.getJSONObject("observedPeriodicCurve")
        require(report.getString("schema")=="asterion.e04-observed-rig-cycle/1"&&report.getInt("clip")==added&&
            report.getInt("frames")==frames&&report.getInt("fps")==fps&&report.getString("directRigDigest")==actual.getString("directRigDigest")&&
            report.get("knowledgeIssued")==false&&report.get("independentlyAccepted")==false&&report.get("declaredLoopUsed")==false&&
            report.get("contactEstablished")==false&&report.get("skinDeformationClosureEstablished")==false&&
            report.get("scaleMotionEstablished")==false&&report.get("crossBodyApplicabilityEstablished")==false)
        if(report.getString("state")=="observed-repeated-local-phase"){
            val phase=report.getJSONObject("phaseEvidence");val period=phase.getInt("periodFrames")
            require(period>=2&&phase.getInt("observedCompleteCycles")>=2&&
                Math.multiplyExact(period,phase.getInt("observedCompleteCycles"))==frames-1&&
                phase.getJSONArray("channels").length()>0&&phase.get("disjointSourcePhaseComparison")==true&&phase.get("independentCapture")==false)
        }else if(report.getString("state")=="observed-finite-local-motion"){
            val evidence=report.getJSONObject("finiteEvidence")
            require(evidence.getInt("sourceFrames")==frames&&evidence.getInt("sourceFps")==fps&&evidence.getBoolean("completeFiniteInterval")&&
                evidence.getBoolean("nonstationary")&&evidence.get("wrap")==false&&evidence.get("independentCapture")==false&&evidence.getJSONArray("channels").length()>0)
        }else require(report.getString("state") in setOf("unsupported-source-curve","no-measured-full-repeated-nonstationary-cycle"))
        return report
    }
    fun opening(c:Context,pin:NexusPrivateReviewSource.Binding,source:E04ModelSource,project:String,w:Int,h:Int,signal:CancellationSignal):Opening{
        return withOwner(c,source,project,signal){file,_->
        val rendered=invoke(c,pin,signal,file,source.sha,source.bytes,JSONObject().put("mode","general-rig-render").put("rest",true).put("registerOpening",true)
            .put("width",w).put("height",h).put("fps",24).put("offset",0).put("count",1)
            .put("stageCamera",E04Shot(frames=1).camera(0,1)).put("stagePlacements",JSONArray().put(JSONArray(E04Surface.neutral))))
        val rgba=NexusAnimationSequence.unpack(rendered.getString("orderedRgba"),Math.multiplyExact(Math.multiplyExact(w,h),4));require(NexusAnimationSequence.sha(rgba)==rendered.getString("sha256"))
        val registration=rendered.getJSONObject("openingRegistration");val canvas=registration.getJSONArray("canvas")
        require(registration.getString("schema")=="e04.actual-model-opening-camera/1"&&registration.getString("originalSha256")==source.sha&&
            registration.getString("rasterSha256")==rendered.getString("sha256")&&canvas.length()==2&&canvas.getInt(0)==w&&canvas.getInt(1)==h)
        Opening(rgba,registration)
        }
    }
    fun directLearned(c:Context,pin:NexusPrivateReviewSource.Binding,source:E04ModelSource,project:String,instruction:String,
                      loop:Boolean,signal:CancellationSignal,directions:List<NexusAnimationStudioPlan.Direction>?=null,
                      frames:Int=0,fps:Int=0):JSONObject?{
        return withOwner(c,source,project,signal){file,_->
        val request=JSONObject().put("mode","general-rig-learned-motion").put("instruction",instruction).put("loop",loop)
        if(directions!=null){
            require(frames>0&&fps>0&&directions.first().first==0&&directions.last().end==frames&&directions.zipWithNext().all{it.first.end==it.second.first})
            request.put("actionClock",JSONObject().put("schema",ACTION_CLOCK).put("frames",frames).put("fps",fps)
                .put("directions",JSONArray(directions.map{JSONObject().put("first",it.first).put("end",it.end).put("text",it.text)})))
        }
        invoke(c,pin,signal,file,source.sha,source.bytes,request).also{answer->
            require(answer.getString("sourceSha256")==source.sha&&!answer.getBoolean("rasterIkUsed"))
            if(directions==null)require(answer.getString("schema")=="actual-authored-local-quaternion-motion/2"&&answer.getJSONArray("tracks").length()>0)
            else{
                require(answer.getString("schema")==ACTION_CLOCK&&answer.getInt("frames")==frames&&answer.getInt("fps")==fps)
                val actions=answer.getJSONArray("actions");var cursor=0
                // Native subdivision may fit an actual joint-specific
                // context but may never drop an authored glyph or clock span.
                for(direction in directions){
                    val text=StringBuilder();var start=direction.first
                    while(start<direction.end){
                        require(cursor<actions.length());val action=actions.getJSONObject(cursor++)
                        require(action.getInt("first")==start&&action.getInt("end") in start+1..direction.end&&action.getJSONArray("tracks").length()>0)
                        text.append(action.getString("instruction"));start=action.getInt("end")
                    }
                    require(text.toString()==direction.text)
                }
                require(cursor==actions.length())
            }
        }
        }
    }
    fun prepare(c:Context,pin:NexusPrivateReviewSource.Binding,source:E04ModelSource,project:String,knowledge:List<JSONObject>,
                generated:JSONObject?,frames:Int,fps:Int,loop:Boolean,signal:CancellationSignal,direct:JSONObject?=null,donor:E04OriginalModel?=null,donorClip:Int?=null,
                authored:JSONObject?=null):E04Surface{
        return withOwner(c,source,project,signal){file,current->
        val selected=knowledge.filter(NexusMotionPhaseCooperation::hasTrajectory)
        if(authored!=null)require(pin.profile=="E03"&&knowledge.isEmpty()&&generated==null&&direct==null&&donor==null&&donorClip==null&&
            authored.getString("schema")=="asterion.e03-authored-editable-keys/1"&&authored.getString("sourceSha256")==source.sha&&
            authored.getInt("frames")==frames&&authored.getInt("fps")==fps&&p.sha.matches(authored.getString("rigDigest"))){"Choose an exact authored keyframe source"}
        val signed=selected.filter(NexusSignedRigMotion::accepts)
        val responsive=selected.filter{NexusResponsiveMotion.accepts(it)&&!NexusSignedRigMotion.accepts(it)};val visual=selected.filterNot{NexusResponsiveMotion.accepts(it)||NexusSignedRigMotion.accepts(it)}
        val signedPlan=if(signed.isNotEmpty()){
            require(generated==null&&direct==null){"Use independently admitted selected Motion rather than an unrelated generated guide."}
            val rig=invoke(c,pin,signal,file,source.sha,source.bytes,JSONObject().put("mode","general-rig-inspect"))
            NexusSignedRigMotion.prepare(c,signed,rig,source.sha,frames,fps,loop,signal)
        }else null
        val donorFile=donor?.open(c,signal)
        require(donor!=null||donorClip==null)
        val rules=if(authored!=null)JSONArray() else if(donor!=null){require(donorClip!=null&&donorClip>=0&&generated==null&&direct==null);if(visual.isNotEmpty())NexusVisualKnowledge.resolve(c,visual,signal,motionStack=true)else JSONArray()}else if(direct!=null){require(selected.isEmpty()&&generated==null&&direct.getString("sourceSha256")==source.sha);JSONArray()}else if(visual.isNotEmpty())NexusVisualKnowledge.resolve(c,visual,signal,motionStack=true)else if(responsive.isNotEmpty()||signedPlan!=null)JSONArray()else{
            val guide=checkNotNull(generated);require(guide.getString("schema")=="asterion.e04-generated-motion-guide/1"&&!guide.getBoolean("independentMotionCapture"))
            JSONArray().put(JSONObject().put("strength",1.0).put("model",guide.getJSONObject("law")))
        }
        val visibility=if(selected.isEmpty())generated?.getJSONObject("law")?.optJSONObject("visibilityBank")?.let{NexusAnimationVisibilityBank.resolve(c,pin,it,signal)}else null
        val request=JSONObject().put("schema","nexus.e04-general-rig-request/1").put("producer",pin.sha).put("revision",pin.revision)
            .put("source",source.sha).put("sourceId",source.id).put("project",project).put("frames",frames).put("fps",fps).put("loop",loop)
            .put("rules",p.digest(p.canonical(rules))).put("knowledge",JSONArray(knowledge.map{it.getString("sha256")})).put("generated",generated!=null)
        if(source is E04ModelSource.Original)request.put("ownerOriginalModel",source.item.json())
        if(responsive.isNotEmpty())request.put("responsive",JSONArray(responsive.map(NexusResponsiveMotion::pin)))
        direct?.let{request.put("directMotionDigest",p.digest(it))}
        authored?.let{request.put("authoredGeometryMotionDigest",p.digest(it)).put("authoredRigDigest",it.getString("rigDigest"))}
        signedPlan?.let{request.put("signedK06MotionDigest",p.digest(it)).put("signedK06Pins",it.getJSONArray("pins"))
            if(responsive.isNotEmpty()||visual.isNotEmpty())request.put("knowledgeComposition","asterion.e04-k06-receiver-composition/1")}
        donor?.let{request.put("motionSource",it.json()).put("motionClip",donorClip)
            if(selected.isNotEmpty())request.put("motionComposition","asterion.e04-original-k06-composition/1")}
        val key=p.digest(request);val dir=store.directory(folder(c,pin),key);val record=File(dir,"receipt.json");val clip=File(dir,"animated.glb")
        if(record.exists())open(c,pin,key,source.sha,signal,(source as? E04ModelSource.Original)?.item)else{
            val stage=File(dir,"temporary.glb");require(stage.canonicalFile==stage);if(stage.exists())require(stage.delete());require(stage.createNewFile())
            val responseBank=File(dir,"responsive.tmp");require(responseBank.canonicalFile==responseBank)
            try{
                val q=JSONObject().put("mode","general-rig-build").put("motionRules",rules)
                    .put("frames",frames).put("fps",fps).put("loop",loop).put("generatedReflectedCycle",generated!=null&&loop&&!generated.getJSONObject("law").optBoolean("cycle"))
                direct?.let{q.put("directLearnedMotion",it)}
                authored?.let{q.put("authoredGeometryMotion",it)}
                signedPlan?.let{q.put("signedK06Motion",it)}
                donor?.let{q.put("motionSource",JSONObject().put("sha256",it.sha).put("bytes",it.bytes).put("clip",donorClip))}
                if(responsive.isNotEmpty()){
                    val rig=invoke(c,pin,signal,file,source.sha,source.bytes,JSONObject().put("mode","general-rig-inspect"))
                    val joints=rig.getJSONArray("joints")
                    val parents=List(joints.length()){i->val joint=joints.getJSONObject(i);if(joint.isNull("parentJoint"))-1 else joint.getInt("parentJoint")}
                    val positions=List(joints.length()){i->val pos=joints.getJSONObject(i).getJSONArray("restWorld");List(3){pos.getDouble(it)}}
                    val expectedBankBytes=Math.multiplyExact(Math.multiplyExact(frames.toLong(),responsive.size.toLong()),16L*17L)
                    require(expectedBankBytes<=NexusPhoneBudget.spendable(dir)){"Not enough actual temporary storage for the responsive motion clock"}
                    val fields=responsive.map{law->NexusResponsiveMotion.open(c,law,parents,positions,frames,fps,loop,signal)}
                    if(responseBank.exists())require(responseBank.delete());require(responseBank.createNewFile())
                    val digest=MessageDigest.getInstance("SHA-256")
                    responseBank.outputStream().use{output->
                        val writer=java.security.DigestOutputStream(output,digest);val row=java.nio.ByteBuffer.allocate(17).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        for(frame in 0 until frames){signal.throwIfCanceled();for(field in fields)for(point in field.positions[frame]){
                            row.clear();row.put(if(point==null)0.toByte() else 1.toByte());row.putDouble(point?.get(0)?:0.0);row.putDouble(point?.get(1)?:0.0);writer.write(row.array())
                        }};writer.flush();output.fd.sync()
                    }
                    require(responseBank.length()==expectedBankBytes)
                    q.put("responsiveBank",JSONObject().put("schema","e04.actual-k06-responsive-bank/1").put("source",source.sha).put("frames",frames).put("fps",fps)
                        .put("loop",loop).put("laws",JSONArray(responsive.map(NexusResponsiveMotion::pin))).put("bytes",responseBank.length()).put("sha256",p.hex(digest.digest())))
                }
                val body=invoke(c,pin,signal,file,source.sha,source.bytes,q,stage,visibility,responseBank.takeIf{responsive.isNotEmpty()},donorFile)
                if(donor!=null)verifyMotion(body,donor,checkNotNull(donorClip),source.sha,request.optString("motionComposition"))
                val knowledgeMotion=motionKnowledgeWitness(body,request)
                verifyKnowledgeComposition(knowledgeMotion,request)
                authored?.let{plan->
                    val witness=body.getJSONObject("witness").getJSONObject("motion")
                    require(witness.getString("schema")=="asterion.e03-authored-editable-keys/1"&&
                        witness.getString("sourceSha256")==source.sha&&witness.getString("rigDigest")==plan.getString("rigDigest")&&
                        witness.getBoolean("explicitKeyframes")&&witness.getInt("actualCheckedSkinSamples")==frames&&
                        witness.getInt("authoredTrackCount")==plan.getJSONArray("tracks").length())
                }
                signedPlan?.let{val witness=knowledgeMotion;require(witness.getString("schema")==NexusSignedRigMotion.SCHEMA&&p.canonical(witness.getJSONArray("sourcePins"))==p.canonical(it.getJSONArray("pins"))&&witness.getBoolean("actualReceiverBindingVerified"))}
                if(direct!=null){val motion=body.getJSONObject("witness").getJSONObject("motion");require(motion.optBoolean("sourceBoundDirectLearnedLocalRotations")||motion.optBoolean("sourceBoundDirectLearnedLocalTranslations"))
                    if(direct.optString("schema")==ACTION_CLOCK){
                        val clock=motion.getJSONObject("authoredActionClock")
                        require(clock.getString("schema")==ACTION_CLOCK&&clock.getInt("frames")==frames&&clock.getInt("fps")==fps)
                        val actual=clock.getJSONArray("actions");val learned=direct.getJSONArray("actions");require(actual.length()==learned.length())
                        repeat(actual.length()){i->val a=actual.getJSONObject(i);val z=learned.getJSONObject(i)
                            require(a.getInt("first")==z.getInt("first")&&a.getInt("end")==z.getInt("end")&&a.getInt("acquiredChannels")==z.getJSONArray("tracks").length())}
                    }}
                if(responsive.isNotEmpty())require(knowledgeMotion.getJSONObject("responsiveK06").getString("bankSha256")==q.getJSONObject("responsiveBank").getString("sha256"))
                require(body.getString("schema")==SCHEMA&&body.getBoolean("sourceUnchanged")&&!body.getBoolean("qualityAccepted")&&body.getInt("frames")==frames&&body.getInt("fps")==fps)
                if(visibility!=null){
                    val expected=checkNotNull(generated).getJSONObject("law").getJSONObject("visibilityBank")
                    val proof=body.getJSONObject("witness").getJSONObject("motion").getJSONObject("sourceVisibility");val bank=proof.getJSONObject("bank")
                    require(proof.getBoolean("exactConsumedBankVerified")&&bank.getString("bankSha256")==expected.getString("sha256")&&bank.getLong("bytes")==expected.getLong("bytes")&&bank.getInt("frames")==expected.getInt("frames"))
                }
                verifyBytes(stage,body.getLong("bytes"),body.getString("sha256"),signal)
                if(pin.profile=="E03"){
                    // Read the original and the newly serialized GLB through
                    // the native importer. Keep every authored clip and add
                    // exactly one editable new clip, not just a framed file.
                    val before=invoke(c,pin,signal,file,source.sha,source.bytes,JSONObject().put("mode","general-rig-inspect"))
                    val after=invoke(c,pin,signal,stage,body.getString("sha256"),body.getLong("bytes"),JSONObject().put("mode","general-rig-inspect"))
                    fun clips(row:JSONObject):Map<Int,JSONObject>{
                        // Exact original scene playback may contain only
                        // appearance or unskinned object tracks, so verify
                        // its complete raw roster rather than rig-only clips.
                        val list=row.getJSONArray(if(donor?.sha==source.sha)"originalSceneClips" else "authoredClips")
                        return (0 until list.length()).map(list::getJSONObject).associateBy{it.getInt("ordinal")}.also{require(it.size==list.length())}
                    }
                    val prior=clips(before);val next=clips(after)
                    require(prior.all{(ordinal,clip)->next[ordinal]?.let{p.same(clip,it)}==true}&&(next.keys-prior.keys).size==1){
                        "The reopened model changed a prior editable animation clip."
                    }
                    require(p.canonical(before.getJSONArray("joints"))==p.canonical(after.getJSONArray("joints"))){"The output changed the original joint binding."}
                    val editable=NexusGeometryRetained.observeEditable(stage,body.getLong("bytes"),body.getString("sha256"),signal::throwIfCanceled)
                    body.put("e03EditableReadback",editable.put("previousClips",prior.size).put("newClipOrdinal",(next.keys-prior.keys).single()))
                }
                when(source){is E04ModelSource.Retained->NexusIntegratedResults.verify(file,source.item,signal);is E04ModelSource.Original->verifyBytes(file,source.bytes,source.sha,signal)}
                donor?.let{verifyBytes(checkNotNull(donorFile),it.bytes,it.sha,signal)}
                current()
                if(clip.exists())verifyBytes(clip,body.getLong("bytes"),body.getString("sha256"),signal)
                else require(stage.renameTo(clip))
                val row=JSONObject().put("request",request).put("native",body)
                current()
                row.put("receipt",p.digest(row));store.write(record,p.utf8(p.canonical(row)))
            }finally{if(stage.exists())stage.delete();if(responseBank.exists())responseBank.delete()}
        }
        when(source){
            is E04ModelSource.Retained->E04Surface.select(source.item,E04Shot.neutral[2]).copy(generalRigClip=key,generalRigStage=true)
            is E04ModelSource.Original->E04Surface.selectOriginal(source.item,E04Shot.neutral[2],key)
        }
        }
    }
    /** Add actual source-declared avatar articulation to the retained body
     * derivative, without re-running or overwriting its motion. A missing
     * expression declaration remains explicit and the body clip stays usable. */
    fun articulate(c:Context,pin:NexusPrivateReviewSource.Binding,take:E04Take,signal:CancellationSignal):E04Take{
        if(take.studioLoop||take.shots.any{it.surface?.generalRigClip==null})return take
        val source=checkNotNull(take.shots.first().surface)
        val parent=checkNotNull(source.generalRigClip)
        if(take.shots.any{it.surface?.generalRigClip!=parent||it.surface?.sha!=source.sha})return take
        val original=if(source.ownerOriginal)E04OriginalModel(source.sha,source.size)else null
        val clock=try{NexusAvatarSpeechClock.prepare(c,take,signal)}catch(e:android.os.OperationCanceledException){throw e}
        catch(_:Exception){signal.throwIfCanceled();null}?:return take
        val prior=open(c,pin,parent,source.sha,signal,original)
        require(!prior.receipt.has("avatarSpeech"))
        val parentRow=JSONObject(File(prior.file.parentFile,"receipt.json").readText())
        val request=p.copy(parentRow.getJSONObject("request")).put("parentBodyClip",parent)
            .put("speechClockDigest",p.digest(clock)).put("speechArticulationPolicy","declared-avatar-and-independent-facial-step/2")
        val priorPolicyKey=p.digest(request)
        // Keep already published STEP derivatives exact, but do not let an
        // earlier unsupported continuous face prevent new qualification.
        if(!File(File(folder(c,pin),priorPolicyKey),"receipt.json").isFile)
            request.put("speechArticulationPolicy","declared-avatar-and-independent-facial-continuous/3")
        val key=p.digest(request);val dir=store.directory(folder(c,pin),key)
        val record=File(dir,"receipt.json");val clip=File(dir,"animated.glb");val unresolved=File(dir,"unresolved.json")
        if(unresolved.isFile){
            val row=JSONObject(unresolved.readText());require(row.getString("requestDigest")==key&&row.getString("bodySha256")==prior.sha)
            return take
        }
        if(!record.exists()){
            val stage=File(dir,"temporary.glb");require(stage.canonicalFile==stage)
            if(stage.exists())require(stage.delete());require(stage.createNewFile())
            try{
                val body=invoke(c,pin,signal,prior.file,prior.sha,prior.bytes,JSONObject().put("mode","general-rig-speech")
                    .put("frames",take.check()).put("fps",take.fps).put("loop",false).put("speechClock",clock),stage)
                require(body.getString("schema")==NexusAvatarSpeechClock.SCHEMA)
                if(body.getString("state")=="source-mouth-unresolved"){
                    require(stage.length()==0L);store.write(unresolved,p.utf8(p.canonical(JSONObject()
                        .put("requestDigest",key).put("bodySha256",prior.sha))))
                    return take
                }
                require(body.getString("state")=="articulated")
                val proof=body.getJSONObject("proof")
                require(proof.getBoolean("serializedWeightReadback")&&proof.getInt("actualMorphTracks")>0&&
                    proof.getInt("frames")==take.check()&&proof.getInt("fps")==take.fps&&proof.getString("speaker")==clock.getString("speaker"))
                verifyBytes(stage,body.getLong("bytes"),body.getString("sha256"),signal)
                verifyBytes(prior.file,prior.bytes,prior.sha,signal)
                if(clip.exists())verifyBytes(clip,body.getLong("bytes"),body.getString("sha256"),signal)else require(stage.renameTo(clip))
                val result=p.copy(prior.receipt).put("bytes",body.getLong("bytes")).put("sha256",body.getString("sha256"))
                    .put("avatarSpeech",proof.put("bodySha256",prior.sha).put("hostSpeechClockDigest",p.digest(clock)))
                val row=JSONObject().put("request",request).put("native",result)
                row.put("receipt",p.digest(row));store.write(record,p.utf8(p.canonical(row)))
            }finally{if(stage.exists())stage.delete()}
        }
        open(c,pin,key,source.sha,signal,original)
        return take.copy(shots=take.shots.map{shot->shot.copy(surface=checkNotNull(shot.surface).copy(generalRigClip=key))})
    }
    private fun verifyMotion(body:JSONObject,donor:E04OriginalModel,ordinal:Int,targetSha:String,composition:String=""){
        val motion=body.getJSONObject("witness").getJSONObject("motion")
        require(motion.getString("schema")=="asterion.e04-authored-structural-retarget/1"&&motion.getString("donorSha256")==donor.sha&&
            motion.getString("targetSha256")==targetSha&&motion.getInt("originalClipOrdinal")==ordinal&&motion.getBoolean("sourceAuthoredMotion")&&
            motion.getBoolean("originalGeometryMaterialAndBindPreserved")&&motion.getJSONArray("transferredChannels").length()>0)
        if(composition.isNotEmpty()){
            val proof=motion.getJSONObject("composition")
            require(composition=="asterion.e04-original-k06-composition/1"&&proof.getString("schema")==composition&&
                proof.getBoolean("actualKnowledgeContribution")&&proof.getBoolean("serializedComposedTrackReadback")&&
                proof.getInt("frames")==body.getInt("frames")&&proof.getInt("fps")==body.getInt("fps")&&
                proof.getInt("originalTrackCount")>0&&proof.getInt("knowledgeTrackCount")>0&&
                proof.getInt("finalTracks")==proof.getInt("originalTrackCount")+proof.getInt("knowledgeTrackCount")-proof.getInt("overlappingTracks")&&
                p.sha.matches(proof.getString("donorDerivativeSha256"))&&p.sha.matches(proof.getString("knowledgeDerivativeSha256"))&&
                proof.getJSONObject("knowledgeMotion").length()>0)
        }else require(!motion.has("composition"))
    }
    private fun verifyKnowledgeComposition(motion:JSONObject,request:JSONObject){
        if(!request.has("knowledgeComposition")){require(!motion.has("knowledgeComposition"));return}
        val proof=motion.getJSONObject("knowledgeComposition")
        require(proof.getString("schema")==request.getString("knowledgeComposition")&&proof.getString("schema")=="asterion.e04-k06-receiver-composition/1"&&
            proof.getBoolean("actualKnowledgeContribution")&&proof.getBoolean("serializedComposedTrackReadback")&&
            proof.getInt("frames")==request.getInt("frames")&&proof.getInt("fps")==request.getInt("fps")&&proof.getBoolean("loop")==request.getBoolean("loop")&&
            proof.getInt("originalTrackCount")>0&&proof.getInt("knowledgeTrackCount")>0&&
            p.sha.matches(proof.getString("signedDerivativeSha256"))&&p.sha.matches(proof.getString("rasterDerivativeSha256"))&&
            proof.getJSONObject("signedMotion").getString("schema")==NexusSignedRigMotion.SCHEMA&&proof.getJSONObject("rasterMotion").length()>0)
    }
    private fun motionKnowledgeWitness(native:JSONObject,request:JSONObject):JSONObject{
        val motion=native.getJSONObject("witness").getJSONObject("motion")
        return if(request.has("motionComposition"))motion.getJSONObject("composition").getJSONObject("knowledgeMotion") else motion
    }
    fun open(c:Context,pin:NexusPrivateReviewSource.Binding,key:String,sourceSha:String,signal:CancellationSignal,original:E04OriginalModel?=null):Clip{
        require(p.sha.matches(key));val dir=store.directory(folder(c,pin),key);val row=JSONObject(File(dir,"receipt.json").readText());val request=row.getJSONObject("request");val native=row.getJSONObject("native")
        require(row.getString("receipt")==p.digest(JSONObject(row.toString()).apply{remove("receipt")})&&p.digest(request)==key&&
            request.getString("producer")==pin.sha&&request.getString("revision")==pin.revision&&request.getString("source")==sourceSha&&native.getString("sourceSha256")==sourceSha&&native.getString("schema")==SCHEMA)
        val exact=request.optJSONObject("ownerOriginalModel")?.let(E04OriginalModel::read)
        require(exact==original&& (exact==null||request.getString("sourceId")==exact.id&&exact.sha==sourceSha))
        request.optJSONObject("motionSource")?.let{raw->val donor=E04OriginalModel.read(raw);donor.open(c,signal);verifyMotion(native,donor,request.getInt("motionClip"),sourceSha,request.optString("motionComposition"))}
        request.optJSONArray("signedK06Pins")?.let{sources->
            val motion=motionKnowledgeWitness(native,request)
            verifyKnowledgeComposition(motion,request)
            require(p.sha.matches(request.getString("signedK06MotionDigest"))&&motion.getString("schema")==NexusSignedRigMotion.SCHEMA&&
                motion.getBoolean("actualReceiverBindingVerified")&&p.canonical(motion.getJSONArray("sourcePins"))==p.canonical(sources)&&
                motion.getInt("exactDeliveredFrames")==request.getInt("frames")&&motion.getInt("fps")==request.getInt("fps"))
        }
        if(request.has("authoredGeometryMotionDigest")){
            val motion=native.getJSONObject("witness").getJSONObject("motion")
            require(pin.profile=="E03"&&p.sha.matches(request.getString("authoredGeometryMotionDigest"))&&
                motion.getString("schema")=="asterion.e03-authored-editable-keys/1"&&motion.getBoolean("explicitKeyframes")&&
                motion.getString("sourceSha256")==sourceSha&&motion.getString("rigDigest")==request.getString("authoredRigDigest")&&
                motion.getInt("actualCheckedSkinSamples")==request.getInt("frames"))
        }
        request.optString("parentBodyClip").takeIf{it.isNotBlank()}?.let{parent->
            require(parent!=key&&p.sha.matches(parent))
            val parentRecord=JSONObject(File(store.directory(folder(c,pin),parent),"receipt.json").readText())
            require(!parentRecord.getJSONObject("request").has("parentBodyClip"))
            val retained=open(c,pin,parent,sourceSha,signal,original)
            val articulation=native.getJSONObject("avatarSpeech")
            require(articulation.getString("bodySha256")==retained.sha&&
                articulation.getString("hostSpeechClockDigest")==request.getString("speechClockDigest")&&
                p.sha.matches(request.getString("speechClockDigest"))&&articulation.getBoolean("serializedWeightReadback")&&
                articulation.getInt("actualMorphTracks")>0)
        }
        val file=File(dir,"animated.glb");val bytes=native.getLong("bytes");val sha=native.getString("sha256");verifyBytes(file,bytes,sha,signal)
        if(pin.profile=="E03"){
            val readback=native.getJSONObject("e03EditableReadback")
            require(readback.getString("artifactSha256")==sha&&readback.getLong("artifactBytes")==bytes)
            NexusGeometryRetained.checkEditableObservation(readback.getJSONObject("observation"))
        }
        return Clip(key,file,sha,bytes,native)
    }
    class Reader(private val clip:Clip,private val signal:CancellationSignal,private val shot:E04Shot,private val clipStart:Int=0,private val sharedTimeline:Boolean=false){
        private val clock=MessageDigest.getInstance("SHA-256")
        private var position=0
        private var preparedWindows=0
        private var reusedWindows=0
        private var camera:String?=null
        private val cameraClock=MessageDigest.getInstance("SHA-256")
        private var planeFront=0L
        private var planeBeyond=0L
        private val staged=checkNotNull(shot.surface).generalRigStage
        /** Native full-material projection of the actual animated GLB. The
         * general subject is an alpha layer over the learned plate, not a
         * fabricated shared metric depth map. */
        fun composite(offset:Int,count:Int,w:Int,h:Int,fps:Int,background:ByteArray,invoke:(JSONObject)->JSONObject):ByteArray{
            val clipOffset=Math.addExact(clipStart,offset)
            require(position==offset&&clip.receipt.getInt("fps")==fps&&count>0&&Math.addExact(clipOffset,count)<=clip.receipt.getInt("frames"))
            val q=JSONObject().put("mode","general-rig-render").put("sourceBytes",clip.bytes).put("sourceSha256",clip.sha)
                .put("width",w).put("height",h).put("offset",offset).put("count",count).put("fps",fps)
            if(sharedTimeline)q.put("clipOffset",clipOffset)
            if(staged){q.put("stageCamera",shot.camera(offset,count)).put("stagePlacements",JSONArray((offset until offset+count).map{JSONArray(checkNotNull(shot.surface).poseAt(it,shot.frames))}))}
            val rendered=ParcelFileDescriptor.open(clip.file,ParcelFileDescriptor.MODE_READ_ONLY).use{fd->invoke(q.put("sourceFd",fd.fd))}
            require(rendered.getBoolean("actualNativeMaterialAndSkinRenderer")&&rendered.getString("sourceSha256")==clip.sha&&rendered.getInt("offset")==offset&&rendered.getInt("count")==count)
            if(sharedTimeline)require(rendered.getInt("clipOffset")==clipOffset)
            val subject=NexusAnimationSequence.unpack(rendered.getString("orderedRgba"),background.size);require(NexusAnimationSequence.sha(subject)==rendered.getString("sha256"))
            val fixedCamera=rendered.getString("cameraSha256");require(p.sha.matches(fixedCamera)&&rendered.getBoolean("stageProjection")==staged)
            if(staged){val cameras=rendered.getJSONArray("cameraFrames");require(cameras.length()==count)
                val window=MessageDigest.getInstance("SHA-256");repeat(count){i->val sample=NexusAnimationSequence.unpack(cameras.getString(i),32);window.update(sample);cameraClock.update(sample)}
                require(p.hex(window.digest())==fixedCamera);planeFront=Math.addExact(planeFront,rendered.getLong("actualFrontDepthBeforeDeclaredPlane"));planeBeyond=Math.addExact(planeBeyond,rendered.getLong("actualFrontDepthBeyondDeclaredPlane"))}
            else{require(camera==null||camera==fixedCamera);camera=fixedCamera}
            if(rendered.getBoolean("nativePreparationReused"))reusedWindows++ else preparedWindows++
            clock.update(p.utf8(rendered.getString("sha256")));position+=count
            val out=background.clone()
            for(i in subject.indices step 4){if(i%16384==0)signal.throwIfCanceled();val a=(subject[i+3].toInt() and 255)/255.0;val z=(background[i+3].toInt() and 255)/255.0;val mass=a+z*(1-a)
                for(k in 0..2)out[i+k]=if(mass==0.0)0 else kotlin.math.round(((subject[i+k].toInt() and 255)*a+(background[i+k].toInt() and 255)*z*(1-a))/mass).toInt().coerceIn(0,255).toByte()
                out[i+3]=kotlin.math.round(mass*255).toInt().coerceIn(0,255).toByte()
            };return out
        }
        fun evidence(total:Int):JSONObject{require(position==total);verifyBytes(clip.file,clip.bytes,clip.sha,signal);return JSONObject().put("schema","nexus.e04-general-rig-layer/1")
            .put("clip",clip.key).put("sha256",clip.sha).put("renderDigest",p.hex(clock.digest())).put("cameraSha256",if(staged)p.hex(cameraClock.digest())else checkNotNull(camera)).apply{if(staged)put("stageProjection",JSONObject().put("nativeModelFrontDepthBeforeDeclaredPlane",planeFront).put("nativeModelFrontDepthBeyondDeclaredPlane",planeBeyond).put("learnedPlateMetricDepthKnown",false))}.apply{if(sharedTimeline)put("clipRange",JSONArray(listOf(clipStart,Math.addExact(clipStart,total))))}.put("native",clip.receipt).put("preparedWindows",preparedWindows).put("reusedPreparationWindows",reusedWindows)}
    }
}
