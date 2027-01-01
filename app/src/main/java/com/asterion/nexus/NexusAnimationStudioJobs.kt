package com.asterion.nexus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.TimeUnit

/** An ordinary animation is a durable exact take and producer pin. Native
 * windows and final media recovery use the existing Director custody. */
internal object NexusAnimationStudioJobs {
    private val p=NexusCorpusProtocol
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-animation-studio-jobs").also{check(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
    private fun file(c:Context,id:String)=AtomicFile(File(root(c),"$id.json")).also{require(p.uuid.matches(id))}
    @Synchronized fun read(c:Context,id:String):JSONObject?{
        val f=file(c,id);if(!f.baseFile.exists()&&!File(f.baseFile.path+".bak").exists())return null
        val row=JSONObject(f.readFully().toString(Charsets.UTF_8));val q=row.getJSONObject("request")
        require(row.getString("schema")=="nexus.animation-studio-job/1"&&row.getString("id")==id&&q.getString("id")==id&&
            row.getString("requestDigest")==p.digest(q)&&row.getLong("generation")>0)
        return row
    }
    @Synchronized private fun write(c:Context,row:JSONObject){
        val f=file(c,row.getString("id"));val out=f.startWrite();try{out.write(p.utf8(row.toString()));f.finishWrite(out)}catch(e:Throwable){f.failWrite(out);throw e}
    }
    private fun name(id:String,generation:Long)="nexus-e04-studio-$id-$generation"
    private fun schedule(c:Context,row:JSONObject){
        val id=row.getString("id");val generation=row.getLong("generation")
        val request=OneTimeWorkRequestBuilder<NexusAnimationStudioWorker>().setInputData(workDataOf("id" to id,"generation" to generation))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork(name(id,generation),ExistingWorkPolicy.KEEP,request).result.get(30,TimeUnit.SECONDS)
    }
    internal fun finiteRigFrames(proof:JSONObject,seconds:Int,fps:Int):Int{
        require(proof.getString("schema")=="nexus.project-observed-finite-rig-motion/1"&&fps in 1..65535&&fps==proof.getInt("sourceFps"))
        val frames=proof.getInt("sourceFrames")
        require(frames>=2&&seconds==Math.toIntExact((frames.toLong()+fps-1)/fps))
        return frames
    }
    @Synchronized fun enqueue(c:Context,project:String?,mode:NexusAnimationStudioPlan.Mode,plan:String,knowledge:List<JSONObject>,references:List<E04Original>,seconds:Int,fps:Int,loop:Boolean,
                              format:NexusAnimationStudioPlan.Format,sounds:List<E04Sound>,signal:CancellationSignal,rigModel:NexusIntegratedResults.Saved?=null,steps:Int?=null,resolution:Pair<Int,Int>?=null,originalModel:E04OriginalModel?=null,motionSource:E04OriginalModel?=null,motionClip:Int?=null,originalInitiative:String?=null,originalProducer:NexusPrivateReviewSource.Binding?=null,authoredReferenceSource:String?=null,authoredRigSource:String?=null,authoredScreenSource:JSONObject?=null,authoredDialogueClock:JSONObject?=null,authoredRigDonor:JSONObject?=null,authoredFiniteRigMotion:JSONObject?=null,ordinaryFrames:Int?=null,themeSelections:Map<String,NexusArtworkPlan.ThemeSelection> = emptyMap()):String{
        require((originalInitiative==null)==(originalProducer==null))
        require(themeSelections.keys.all{key->knowledge.any{it.optString("profile")=="K03"&&it.getString("namespace")==key}})
        if(ordinaryFrames!=null){
            require(originalInitiative==null&&authoredDialogueClock==null&&authoredFiniteRigMotion==null)
            NexusSpatialOutput.checkedFrames(seconds,fps,ordinaryFrames)
        }
        authoredDialogueClock?.let{clock->
            NexusOriginalAnimationDialogue.validate(clock)
            require(originalInitiative!=null&&mode==NexusAnimationStudioPlan.Mode.PLANNED&&format==NexusAnimationStudioPlan.Format.VIDEO&&
                authoredRigSource==null&&authoredScreenSource==null&&!loop&&
                project==clock.getString("project")&&plan==NexusOriginalAnimationDialogue.direction(clock)&&
                seconds==NexusOriginalAnimationDialogue.seconds(clock,fps)&&sounds.count{it==E04Sound.read(clock.getJSONObject("sound"))}==1)
        }
        if(authoredReferenceSource!=null)require(p.sha.matches(authoredReferenceSource)&&originalInitiative!=null&&references.size==1)
        if(authoredRigSource!=null)require(p.sha.matches(authoredRigSource)&&originalInitiative!=null&&
            mode==NexusAnimationStudioPlan.Mode.RIG&&rigModel!=null&&originalModel==null&&(motionSource==null||authoredRigDonor!=null)&&references.isEmpty()&&authoredReferenceSource==null)
        authoredFiniteRigMotion?.let{proof->
            val frames=finiteRigFrames(proof,seconds,fps)
            require(authoredRigSource==proof.getString("targetRig")&&rigModel?.sha==proof.getString("targetModel")&&
                project==proof.getString("project")&&mode==NexusAnimationStudioPlan.Mode.RIG&&format==NexusAnimationStudioPlan.Format.VIDEO&&
                originalInitiative!=null&&originalModel==null&&motionSource==null&&motionClip==null&&
                authoredScreenSource==null&&authoredDialogueClock==null&&authoredRigDonor==null&&references.isEmpty()&&sounds.isEmpty()&&!loop&&
                frames>=2&&knowledge.size==1&&knowledge.single().optBoolean("observedFiniteRigMotion")&&
                p.same(NexusResponsiveMotion.pin(knowledge.single()),proof.getJSONObject("motion")))
        }
        authoredRigDonor?.let{proof->
            require(proof.getString("schema")==NexusProjectRigDonor.SCHEMA&&authoredRigSource==proof.getString("targetRig")&&
                rigModel?.sha==proof.getString("targetModel")&&motionSource?.sha==proof.getString("clipSha256")&&motionSource?.bytes==proof.getLong("clipBytes")&&
                motionClip==proof.getInt("ordinal")&&project==proof.getString("project")&&Math.multiplyExact(seconds,fps)==proof.getInt("frames")&&
                fps==proof.getInt("fps")&&!loop&&authoredScreenSource==null&&originalInitiative!=null)
        }
        authoredScreenSource?.let{proof->
            NexusProjectScreenMotion.validate(proof)
            require(originalInitiative!=null&&mode==NexusAnimationStudioPlan.Mode.REFERENCE&&authoredReferenceSource==proof.getString("authoredReferenceSource")&&
                project==proof.getString("project")&&references.size==1&&p.same(references.single().json(),proof.getJSONObject("original"))&&
                knowledge.size==1&&p.same(NexusResponsiveMotion.pin(knowledge.single()),proof.getJSONObject("motion"))&&
                Math.multiplyExact(seconds,fps)==proof.getInt("frames")&&fps==proof.getInt("fps")&&!loop&&authoredRigSource==null)
        }
        originalInitiative?.let{id->
            require(p.uuid.matches(id)&&(mode==NexusAnimationStudioPlan.Mode.PLANNED||authoredRigSource!=null||authoredScreenSource!=null)&&plan.isNotBlank())
            read(c,id)?.let{row->val q=row.getJSONObject("request")
                require(NexusSpatialThemeComposition.selections(q.optJSONObject("themeSelections"))==themeSelections)
                require(q.optString("originalInitiative")==id&&q.optString("originalBrief")==plan&&q.getString("project")==project.orEmpty()&&
                    q.optString("authoredReferenceSource")==authoredReferenceSource.orEmpty()&&q.optString("authoredRigSource")==authoredRigSource.orEmpty()&&q.getString("producer")==NexusPrivateReviewSource.uri(c,checkNotNull(originalProducer)).toString())
                require(q.optJSONObject("authoredScreenSource")?.let(p::digest)==authoredScreenSource?.let(p::digest)&&
                    q.optJSONObject("authoredDialogueClock")?.let(p::digest)==authoredDialogueClock?.let(p::digest))
                if(authoredDialogueClock!=null){
                    require((q.optJSONArray("dialogueReferences")?.let{p.canonical(it)}?: "[]") == p.canonical(JSONArray(references.map{it.json()})))
                    require((q.optJSONArray("dialogueSounds")?.let(p::canonical)?:p.canonical(JSONArray(listOf(NexusOriginalAnimationDialogue.cue(authoredDialogueClock).sound.json())))) == p.canonical(JSONArray(sounds.map{it.json()})))
                }
                require(q.optJSONObject("authoredRigDonor")?.let(p::digest)==authoredRigDonor?.let(p::digest))
                val previousFinite=q.optJSONObject("authoredFiniteRigMotion")
                if(authoredFiniteRigMotion!=null&&previousFinite==null){
                    // Already queued integral-clock actions predate the
                    // explicit finite request field. Preserve their exact job
                    // only when the original duration and signed pin agree.
                    val pending=q.getJSONObject("pendingRig");val refs=q.getJSONArray("knowledge")
                    require(!pending.has("exactFrames")&&pending.getInt("seconds")==seconds&&pending.getInt("fps")==fps&&!pending.getBoolean("loop")&&
                        seconds.toLong()*fps==finiteRigFrames(authoredFiniteRigMotion,seconds,fps).toLong()&&refs.length()==1&&
                        refs.getJSONObject(0).getString("uri")==authoredFiniteRigMotion.getString("uri")&&
                        refs.getJSONObject(0).getString("manifest")==authoredFiniteRigMotion.getJSONObject("motion").getString("manifestChunk"))
                }else require(previousFinite?.let(p::digest)==authoredFiniteRigMotion?.let(p::digest))
                if(authoredRigSource!=null){val pending=q.getJSONObject("pendingRig");require(pending.getString("modelSha256")==checkNotNull(rigModel).sha&&pending.getString("model")==NexusIntegratedResults.uri(c,rigModel).toString())}
                return id
            }
        }
        require(knowledge.all{NexusVisualKnowledge.accepts(it,"E04")&&it.optString("project").let{p->p.isBlank()||p==project.orEmpty()}})
        require(mode==NexusAnimationStudioPlan.Mode.RIG||knowledge.none(NexusSignedRigMotion::accepts)){"Choose a 3D model for signed local joint Motion."}
        val authoredMotion=NexusAnimationStudioPlan.directScreen(mode,if(authoredScreenSource!=null)"" else plan,knowledge,references,steps)
        require((motionSource==null)==(motionClip==null))
        if(motionSource!=null)require(mode==NexusAnimationStudioPlan.Mode.RIG&&motionClip!!>=0){"Choose an original model clip for a rig take."}
        val producer=NexusOrdinaryVisualEdition.open(c,"E04",signal)
        if(originalProducer!=null)require(originalProducer==producer){"The frozen original Animation edition changed before admission"}
        val layout=if(authoredMotion)JSONObject().put("width",references.single().width).put("height",references.single().height).put("contextCapacity",2) else NexusVisualKnowledge.read(c,producer,signal){native->
            val info=JSONObject(native.request(JSONObject().put("method","nativeAnimationSequence").put("mode","inspect").put("studioControls",true).put("expected",producer.revision).toString()))
            require(info.getString("revision")==producer.revision&&info.getString("namespace")==producer.namespace)
            info
        }
        if(steps!=null)require(steps in 1..layout.getInt("maximumFlowSteps")){"The selected learned edition supports up to "+layout.getInt("maximumFlowSteps")+" integration steps"}
        val detail=resolution?.takeUnless{it.first==layout.getInt("width")&&it.second==layout.getInt("height")}
        if(!authoredMotion)detail?.let{val expanded=NexusAnimationDetail.layout(layout,it.first,it.second);require(expanded.memory()<Runtime.getRuntime().maxMemory()/2){"The selected resolution exceeds available working memory"}}
        require(format!=NexusAnimationStudioPlan.Format.APNG||sounds.isEmpty()){"Choose video format to keep the selected synchronized sound"}
        val chosen=JSONArray(knowledge.map{row->val selected=NexusKnowledgeFiles.requireStudySelection(c,row)
            JSONObject().put("uri",NexusPrivateReviewSource.uri(c,selected).toString()).put("manifest",row.getString("manifestChunk"))})
        val id=originalInitiative?:UUID.randomUUID().toString();val q=JSONObject().put("id",id).put("producer",NexusPrivateReviewSource.uri(c,producer).toString())
            .put("project",project.orEmpty()).put("knowledge",chosen).put("format",format.name)
        if(themeSelections.isNotEmpty())q.put("themeSelections",NexusSpatialThemeComposition.selectionWire(themeSelections))
        originalInitiative?.let{q.put("originalInitiative",it).put("originalBrief",plan)}
        authoredReferenceSource?.let{q.put("authoredReferenceSource",it)}
        authoredRigSource?.let{q.put("authoredRigSource",it)}
        authoredScreenSource?.let{q.put("authoredScreenSource",it)}
        authoredDialogueClock?.let{q.put("authoredDialogueClock",it).put("dialogueReferences",JSONArray(references.map{ref->ref.json()})).put("dialogueSounds",JSONArray(sounds.map{sound->sound.json()}))}
        authoredRigDonor?.let{q.put("authoredRigDonor",it)}
        authoredFiniteRigMotion?.let{proof->
            require(chosen.length()==1&&chosen.getJSONObject(0).getString("uri")==proof.getString("uri")&&
                chosen.getJSONObject(0).getString("manifest")==proof.getJSONObject("motion").getString("manifestChunk"))
            q.put("authoredFiniteRigMotion",proof)
        }
        if(mode==NexusAnimationStudioPlan.Mode.RIG){
            // Do not generate any motion synchronously in Create. Bind the
            // exact selected rig and authored request before durable worker
            // admission. The worker can pause and resume the same guide.
            require((rigModel==null)!=(originalModel==null)){"Choose one actual rig source"}
            rigModel?.let{require(it.profile=="E03"&&it.project.orEmpty()==project.orEmpty())}
            val pending=JSONObject().put("authoredRigClock","e04.authored-rig-clock/1").put("directLearnedActionClock",NexusAnimationGeneralRig.ACTION_CLOCK).put("modelSha256",rigModel?.sha?:checkNotNull(originalModel).sha)
                .put("plan",if(authoredRigDonor!=null)"" else plan).put("references",JSONArray(references.map{it.json()})).put("seconds",seconds).put("fps",fps).put("loop",loop)
                .put("sounds",JSONArray(sounds.map{it.json()})).put("steps",steps).put("resolution",detail?.let{JSONArray(listOf(it.first,it.second))})
            if(originalModel!=null)pending.put("ownerOriginalModel",originalModel.json()) else pending.put("model",NexusIntegratedResults.uri(c,checkNotNull(rigModel)).toString())
            motionSource?.let{pending.put("motionSource",it.json()).put("motionClip",motionClip)}
            authoredFiniteRigMotion?.let{pending.put("exactFrames",finiteRigFrames(it,seconds,fps))}
            ordinaryFrames?.let{pending.put("ownerFrames",it)}
            q.put("pendingRig",pending)
        }else{
            val take=NexusAnimationStudioPlan.build(project,mode,if(authoredScreenSource!=null)"" else plan,knowledge,references,seconds,fps,loop,sounds,null,layout.getInt("contextCapacity"),steps,detail,
                automaticTransport=layout.optBoolean("automaticDrawingTransport"),authoredDialogueClock=authoredDialogueClock,ordinaryFrames=ordinaryFrames,themeSelections=themeSelections)
            q.put("take",NexusAnimationTakes.save(NexusAnimationTakes.base(c,producer),take))
        }
        val row=JSONObject().put("schema","nexus.animation-studio-job/1").put("id",id).put("request",q).put("requestDigest",p.digest(q))
            .put("generation",1L).put("state","queued").put("message","Animation queued").put("updated",System.currentTimeMillis())
        signal.throwIfCanceled();write(c,row);schedule(c,row);return id
    }
    /** A prepared rig take is an immutable derived result of the original
     * admitted request. Preparation does not mutate the signed job identity. */
    internal fun takeKey(row:JSONObject):String?{
        val q=row.getJSONObject("request");require(row.getString("requestDigest")==p.digest(q));val existing=q.optString("take").takeIf(p.sha::matches)
        if(existing!=null)return existing
        val prepared=row.optJSONObject("preparedTake")?:return null
        val key=prepared.getString("take");require(p.sha.matches(key)&&q.has("pendingRig")&&prepared.getString("requestDigest")==row.getString("requestDigest")&&
            prepared.getString("receipt")==p.digest(JSONObject(prepared.toString()).apply{remove("receipt")}))
        return key
    }
    @Synchronized fun retainPreparedTake(c:Context,id:String,generation:Long,key:String):Boolean{
        require(p.sha.matches(key));val row=current(c,id,generation)?:return false
        takeKey(row)?.let{return it==key}
        require(row.getJSONObject("request").has("pendingRig"))
        val prepared=JSONObject().put("take",key).put("requestDigest",row.getString("requestDigest"));prepared.put("receipt",p.digest(prepared))
        row.put("preparedTake",prepared).put("updated",System.currentTimeMillis());write(c,row);return true
    }
    fun latest(c:Context,project:String?)=root(c).listFiles().orEmpty().filter{it.name.endsWith(".json")}
        .mapNotNull{runCatching{read(c,it.name.removeSuffix(".json"))}.getOrNull()}
        .filter{it.getJSONObject("request").let{q->q.getString("project")==project.orEmpty()&&!q.has("originalInitiative")}}.maxByOrNull{it.getLong("updated")}
    @Synchronized fun current(c:Context,id:String,generation:Long)=read(c,id)?.takeIf{it.getLong("generation")==generation&&it.getString("state") in setOf("queued","running")}
    @Synchronized fun update(c:Context,id:String,generation:Long,state:String,message:String):Boolean{
        val row=current(c,id,generation)?:return false;row.put("state",state).put("message",message.take(500)).put("updated",System.currentTimeMillis());write(c,row);return true
    }
    @Synchronized fun pause(c:Context,id:String){val row=read(c,id)?:return;if(row.getString("state") !in setOf("queued","running"))return
        val g=row.getLong("generation");row.put("generation",Math.addExact(g,1L)).put("state","paused").put("message","Paused; completed rendering windows retained").put("updated",System.currentTimeMillis());write(c,row);WorkManager.getInstance(c).cancelUniqueWork(name(id,g))}
    @Synchronized fun resume(c:Context,id:String){val row=read(c,id)?:return;require(row.getString("state") in setOf("paused","blocked"));row.put("generation",Math.addExact(row.getLong("generation"),1L)).put("state","queued").put("message","Continuing the same animation").put("updated",System.currentTimeMillis());write(c,row);schedule(c,row)}
    fun recover(c:Context){for(f in root(c).listFiles().orEmpty().filter{it.name.endsWith(".json")})runCatching{val row=read(c,f.name.removeSuffix(".json"))?:return@runCatching;if(row.getString("state") in setOf("queued","running"))schedule(c,row)}}
    internal class Busy:java.io.IOException("Animation production is already active")
    internal fun <T> locked(c:Context,id:String,run:()->T):T{require(p.uuid.matches(id));return RandomAccessFile(File(root(c),"$id.lock"),"rw").use{handle->val lock=try{handle.channel.tryLock()}catch(_:java.nio.channels.OverlappingFileLockException){null};(lock?:throw Busy()).use{run()}}}
    fun result(c:Context,row:JSONObject,signal:CancellationSignal):NexusDirectorResultOpen.Target?{
        val q=row.getJSONObject("request");val pin=NexusPrivateReviewSource.parse(c,Uri.parse(q.getString("producer")));val key=takeKey(row)?:return null
        if(!NexusAnimationTakes.published(NexusAnimationTakes.base(c,pin),key))return null
        val exact=NexusIntegratedResults.sequence(c,pin,key);NexusIntegratedResults.verify(exact.file,exact.saved,signal)
        require(exact.take.project==q.getString("project"));return NexusDirectorResultOpen.capture(pin,key,exact)
    }
}
class NexusAnimationStudioWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    private fun foreground(id:String):ForegroundInfo{
        val c=applicationContext;val channel="nexus-animation-studio";c.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(channel,"Animation production",NotificationManager.IMPORTANCE_LOW))
        val notification=Notification.Builder(c,channel).setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("Asterion Animation").setContentText("Constructing the selected sequence").setOngoing(true).build()
        return ForegroundInfo(maxOf(1,id.replace("-","").take(7).toInt(16)),notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
    override fun doWork():Result{
        val c=applicationContext;val id=inputData.getString("id")?:return Result.failure();val generation=inputData.getLong("generation",-1)
        val admitted=NexusAnimationStudioJobs.current(c,id,generation)?:return Result.success()
        admitted.getJSONObject("request").optString("originalInitiative").takeIf{it.isNotBlank()}?.let{initiative->
            if(NexusOriginalInitiative.abandonedVisualJob(c,initiative)){
                NexusAnimationStudioJobs.update(c,id,generation,"paused","Original initiative no longer active; exact native request retained")
                return Result.success()
            }
        }
        val background=if(admitted.getJSONObject("request").has("originalInitiative"))NexusBackgroundLearningDemand.observe(c,signal)else null
        val power=if(background!=null)NexusOriginalInitiative.powerWatch(c,signal,admitted.getJSONObject("request").getString("originalInitiative"))else null
        return try{setForegroundAsync(foreground(id)).get();NexusAnimationStudioJobs.locked(c,id){
            val row=NexusAnimationStudioJobs.current(c,id,generation)?:return@locked Result.success();val q=row.getJSONObject("request")
            q.optString("originalInitiative").takeIf{it.isNotBlank()}?.let{NexusOriginalInitiative.checkVisualJob(c,it,id,q.getString("producer"),signal)}
            fun progress(message:String){signal.throwIfCanceled();if(!NexusAnimationStudioJobs.update(c,id,generation,"running",message))throw android.os.OperationCanceledException()}
            val pin=NexusPrivateReviewSource.parse(c,Uri.parse(q.getString("producer")));val base=NexusAnimationTakes.base(c,pin)
            fun exactKnowledge():List<JSONObject>{
                signal.throwIfCanceled();require(NexusAnimationStudioJobs.current(c,id,generation)!=null)
                require(NexusControlAssetWork.general(c,"E04")==pin){"The approved Animation edition changed; the original take has been preserved"}
                val sources=q.getJSONArray("knowledge");return (0 until sources.length()).map{i->
                    val entry=sources.getJSONObject(i);val source=NexusPrivateReviewSource.parse(c,Uri.parse(entry.getString("uri")))
                    val metadata=NexusKnowledgeFiles.metadata(c,source);require(metadata.getString("manifestChunk")==entry.getString("manifest"));NexusKnowledgeFiles.requireStudySelection(c,metadata)
                    if(source.profile=="K06"&&!NexusMotionAvailability.current(metadata)){
                        val observed=NexusMotionAvailability.inspect(c,metadata,signal)
                        NexusKnowledgeFiles.recordMotionInspection(c,source,metadata.getString("manifestChunk"),observed)
                    }else metadata
                }
            }
            val key=NexusAnimationStudioJobs.takeKey(row)?:run{
                val request=q.getJSONObject("pendingRig");progress("Opening the selected model and preparing its motion")
                val donor=request.optJSONObject("motionSource")?.let(E04OriginalModel::read)
                val original=request.optJSONObject("ownerOriginalModel")?.let(E04OriginalModel::read)
                require((original!=null)!=request.has("model"))
                val model=if(original!=null){
                    if(donor==null)NexusAnimationGeneralRig.inspectOriginal(c,pin,original,signal);E04ModelSource.Original(original)
                }else{
                    val retained=NexusGeneratedCloudResult.metadata(c,Uri.parse(request.getString("model")))
                    require(retained.profile=="E03");E04ModelSource.Retained(retained)
                }
                try{
                require(model.sha==request.getString("modelSha256"))
                val selected=exactKnowledge();val refs=request.getJSONArray("references").let{a->List(a.length()){E04Original.read(a.getJSONObject(it))}}
                val audio=request.getJSONArray("sounds").let{a->List(a.length()){E04Sound.read(a.getJSONObject(it))}}
                val seconds=request.getInt("seconds");val fps=request.getInt("fps");val loop=request.getBoolean("loop")
                val finite=q.optJSONObject("authoredFiniteRigMotion")
                val total=if(finite!=null){
                    val frames=NexusAnimationStudioJobs.finiteRigFrames(finite,seconds,fps)
                    val refs=q.getJSONArray("knowledge")
                    require(request.getInt("exactFrames")==frames&&!loop&&donor==null&&original==null&&model.sha==finite.getString("targetModel")&&
                        q.getString("authoredRigSource")==finite.getString("targetRig")&&q.getString("project")==finite.getString("project")&&
                        selected.size==1&&selected.single().optBoolean("observedFiniteRigMotion")&&NexusCorpusProtocol.same(NexusResponsiveMotion.pin(selected.single()),finite.getJSONObject("motion"))&&
                        refs.length()==1&&refs.getJSONObject(0).getString("uri")==finite.getString("uri")&&refs.getJSONObject(0).getString("manifest")==finite.getJSONObject("motion").getString("manifestChunk"))
                    frames
                }else{
                    require(!request.has("exactFrames")&&(!request.has("ownerFrames")||!q.has("originalInitiative")))
                    NexusSpatialOutput.checkedFrames(seconds,fps,request.optInt("ownerFrames").takeIf{request.has("ownerFrames")})
                }
                val plan=request.getString("plan");val project=q.getString("project");val steps=request.optInt("steps").takeIf{request.has("steps")}
                val detail=request.optJSONArray("resolution")?.let{it.getInt(0) to it.getInt(1)}
                val layout=NexusVisualKnowledge.read(c,pin,signal){native->JSONObject(native.request(JSONObject().put("method","nativeAnimationSequence")
                    .put("mode","inspect").put("studioControls",true).put("expected",pin.revision).toString())).also{require(it.getString("revision")==pin.revision&&it.getString("namespace")==pin.namespace)}}
                val retained=(model as? E04ModelSource.Retained)?.item
                val legacy=if(q.has("authoredRigSource"))false else retained?.let{item->
                    if(NexusGeneratedCloudResult.missingLocal(c,item)){
                        // Do not classify an absent measured rig as Studio
                        // merely because its local legacy opener cannot run.
                        // Continue only when the exact retained receipt
                        // positively declares the general-rig Studio route.
                        val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,item.id))
                        val native=JSONObject(raw.toString(Charsets.UTF_8)).getJSONObject("nativeResult")
                        require(native.has("geometryStudio")){"The legacy model requires its original local native source"}
                        false
                    }else{
                        val file=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,item)).second
                        runCatching{NexusCreativeRig.reopen(file,item)}.isSuccess
                    }
                }?:false;signal.throwIfCanceled()
                val exactClock=request.optString("authoredRigClock")=="e04.authored-rig-clock/1"
                fun recoverableDirect(e:Exception):Boolean{
                    signal.throwIfCanceled()
                    val message=generateSequence<Throwable>(e){it.cause}.mapNotNull{it.message}.joinToString(" | ")
                    return listOf("E_CAPABILITY:","E_EVIDENCE:","E_RESOURCE","E_BUDGET:","E_LIMIT:","E_CLOCK:").any(message::contains)
                }
                // Prefer native learned local 3D motion only on the exact
                // enrolled source-free rig route. Selected authored K06
                // and reference-image trajectories keep their full path.
                var guide:NexusAnimationRigGuide.Guide?=null
                val donorClip=request.optInt("motionClip",-1)
                val directSurface=if(donor!=null){
                    require(donorClip>=0)
                     progress(if(selected.any(NexusMotionPhaseCooperation::hasTrajectory))"Reconciling original clip and selected Motion on the actual receiver rig" else "Transferring the selected original motion across the actual skeletons")
                    NexusAnimationGeneralRig.prepare(c,pin,model,project,selected,null,total,fps,loop,signal,donor=donor,donorClip=donorClip).also{surface->
                        q.optJSONObject("authoredRigDonor")?.let{proof->
                            val clip=NexusAnimationGeneralRig.open(c,pin,checkNotNull(surface.generalRigClip),model.sha,signal,(model as? E04ModelSource.Original)?.item)
                            require(NexusProjectRigDonor.nativeAccepted(proof,clip.receipt)){
                                "Actual full cross-body native motion transfer did not preserve all original channels and exact clock"
                            }
                        }
                    }
                }else if(!legacy&&refs.isEmpty()&&selected.none{it.optString("profile")=="K06"}&&
                    steps==null&&selected.none{it.optString("profile")=="K03"}&&layout.optString("directSpatialMotion")=="actual-authored-local-quaternion-motion/2"){
                    try{
                        progress("Constructing direct learned local 3D motion")
                        val directions=if(request.optString("directLearnedActionClock")==NexusAnimationGeneralRig.ACTION_CLOCK)
                            NexusAnimationStudioPlan.rigDirections(plan,selected,refs,total,loop,layout.getInt("contextCapacity"),true) else null
                        val motion=NexusAnimationGeneralRig.directLearned(c,pin,model,project,plan,loop,signal,directions,total,fps)
                        motion?.let{NexusAnimationGeneralRig.prepare(c,pin,model,project,selected,null,total,fps,loop,signal,it)}
                    }catch(e:Exception){if(!recoverableDirect(e))throw e;null}
                }else null
                val surface=directSurface?:run{
                    val anchor=if(!legacy&&refs.isEmpty()&&selected.none(NexusMotionPhaseCooperation::hasTrajectory))NexusAnimationGeneralRig.opening(c,pin,model,project,layout.getInt("width"),layout.getInt("height"),signal)else null
                    guide=if(selected.none(NexusMotionPhaseCooperation::hasTrajectory))NexusAnimationRigGuide.create(c,pin,layout,model,project,plan,selected,refs,fps,loop,steps,total,signal,anchor,!legacy,exactClock,::progress,NexusSpatialThemeComposition.selections(q.optJSONObject("themeSelections")))else null
                    progress("Solving the actual model's rig over the selected duration")
                    if(legacy&&selected.none(NexusSignedRigMotion::accepts))NexusAnimationRigMotion.construct(c,checkNotNull(retained),project,selected,total,fps,loop,signal,guide?.law)
                    else NexusAnimationGeneralRig.prepare(c,pin,model,project,selected,guide?.law,total,fps,loop,signal)
                }
                val prepared=NexusAnimationStudioPlan.build(project,NexusAnimationStudioPlan.Mode.RIG,if(donor==null||plan.isNotBlank())plan else "Animate the selected original 3D motion clip.",selected,refs,seconds,fps,loop,audio,surface,layout.getInt("contextCapacity"),steps,detail,guide?.id,rigAuthoredClock=exactClock,exactFiniteRigFrames=if(finite!=null)total else null,ordinaryFrames=if(request.has("ownerFrames"))total else null,themeSelections=NexusSpatialThemeComposition.selections(q.optJSONObject("themeSelections")))
                progress("Binding source-declared mouth shapes to actual retained pronunciation")
                val articulated=NexusAnimationGeneralRig.articulate(c,pin,prepared,signal)
                val result=NexusAnimationTakes.save(base,articulated);signal.throwIfCanceled()
                require(NexusAnimationStudioJobs.retainPreparedTake(c,id,generation,result)){"The Animation job no longer owns this preparation"};result
                }finally{model.close()}
            }
            val take=NexusAnimationTakes.read(base,key);require(take.project==q.getString("project")&&take.studioBrief!=null)
            q.optJSONObject("authoredFiniteRigMotion")?.let{proof->
                val pending=q.getJSONObject("pendingRig")
                val frames=NexusAnimationStudioJobs.finiteRigFrames(proof,pending.getInt("seconds"),pending.getInt("fps"))
                require(take.check()==frames&&take.fps==proof.getInt("sourceFps")&&!take.studioLoop&&pending.getInt("exactFrames")==frames)
            }
            fun exact(){require(exactKnowledge().map{it.getString("sha256")}==take.knowledge&&take.themeSelections==NexusSpatialThemeComposition.selections(q.optJSONObject("themeSelections")))}
            progress("Opening exact Animation take and Knowledge")
            if(!NexusAnimationTakes.published(base,key)){
                exact();val completed=NexusAnimationSequence.run(c,pin,take,signal,consent=NexusDirectorReview.gate(pin,take),ordinaryCurrent=::exact,report=::progress)
                require(completed==key)
            }
            val result=NexusIntegratedResults.sequence(c,pin,key);require(result.take==take);NexusIntegratedResults.verify(result.file,result.saved,signal)
            q.optString("originalInitiative").takeIf{it.isNotBlank()}?.let{id->
                NexusOriginalInitiative.checkInitiative(c,id,signal)
                NexusAnimationStudioJobs.update(c,row.getString("id"),generation,"complete","Native original take retained for measured correction")
                return@locked Result.success()
            }
            progress("Saving the completed animation to Library")
            NexusAnimationLibrary.publish(c,pin,result,NexusAnimationStudioPlan.Format.valueOf(q.getString("format")),signal)
            val rigs=if(take.shots.any{it.surface?.skin!=null||it.surface?.generalRigClip!=null}){
                progress("Saving the reusable animated model to Library");NexusAnimationLibrary.publishRig(c,pin,result,signal,::progress)
            }else emptyList()
            val omitted=if(q.optJSONObject("pendingRig")?.has("motionSource")==true){
                val surface=checkNotNull(take.shots.first().surface)
                val clip=NexusAnimationGeneralRig.open(c,pin,checkNotNull(surface.generalRigClip),surface.sha,signal,if(surface.ownerOriginal)E04OriginalModel(surface.sha,surface.size)else null)
                clip.receipt.getJSONObject("witness").getJSONObject("motion").getJSONArray("unresolvedOriginalChannels").length()
            }else 0
            NexusAnimationStudioJobs.update(c,id,generation,"complete",(if(rigs.isEmpty())"Animation saved to Library" else "Video and animated model saved to Library")+
                if(omitted>0)" · $omitted original motion channels could not be transferred" else "");Result.success()
        }}catch(e:NexusAnimationStudioJobs.Busy){Result.retry()}catch(e:Exception){
            if(isStopped||NexusAnimationStudioJobs.current(c,id,generation)==null)Result.success()
            else if(signal.isCanceled||NexusResidentBudget.retryablePressure(e)){
                NexusAnimationStudioJobs.update(c,id,generation,"queued",(e.message?:"Temporary production interruption")+
                    " · Retrying the same retained request")
                Result.retry()
            }else{NexusAnimationStudioJobs.update(c,id,generation,"blocked",e.message?:"Animation production unavailable");Result.failure()}
        }catch(e:LinkageError){NexusAnimationStudioJobs.update(c,id,generation,"blocked","The matching Animation runtime is unavailable");Result.failure()}
        finally{power?.close();background?.close()}
    }
}
