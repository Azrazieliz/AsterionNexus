package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import com.asterion.art.creation.DurableWorkspace
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Append-only owner mapping to a real Nexus workspace. A project ID or
 * signature alone cannot create a grant, select a producer, or run anything.
 * Only accept() and share() are invoked after a positive owner decision.
 */
internal object NexusControlAnimation {
    private val p=NexusCorpusProtocol
    private val store=NexusAnimationTakes
    private val contract=NexusControlCreativeBrief
    private val profiles=NexusIntegratedExecutables
    private fun root(c:Context)=store.directory(c.noBackupFilesDir.canonicalFile,"nexus-control-projects")
    fun at(c:Context,kind:String,digest:String):File{
        require(p.sha.matches(digest))
        return File(store.directory(root(c),kind),digest).also{require(it.canonicalFile==it)}
    }
    fun load(file:File):JSONObject{
        require(file.isFile&&file.canonicalFile==file&&file.length() in 1..minOf(8L shl 20,Runtime.getRuntime().maxMemory()/48))
        val raw=file.readText()
        return JSONObject(raw).also{require(p.canonical(it)==raw)}
    }
    fun write(file:File,row:JSONObject){
        val bytes=p.utf8(p.canonical(row))
        require(bytes.size.toLong()<=minOf(8L shl 20,Runtime.getRuntime().maxMemory()/48))
        store.write(file,bytes)
    }
    private fun exists(file:File)=file.exists().also{if(it)require(file.canonicalFile==file&&file.isFile)}
    /** Preserve the exact signature across an interrupted response. The
     * response index is separate and moves only after real exported bytes
     * pass readback. This private marker cannot convey a Control grant. */
    @Synchronized internal fun prepareDelivery(c:Context,kind:String,brief:String,domain:String,
                                               body:JSONObject,signal:CancellationSignal):JSONObject{
        val path=at(c,kind,brief)
        signal.throwIfCanceled()
        if(!exists(path)){
            val offer=JSONObject().put("body",body).put("publicKey",p.hex(NexusExecutableKeys.operator().encoded))
                .put("signature",p.hex(NexusExecutableKeys.sign(p.utf8(domain+p.canonical(body)))))
            write(path,offer)
        }
        val prepared=load(path)
        require(p.same(prepared.getJSONObject("body"),body)&&contract.verify(prepared,domain)==
            NexusAnimationSequence.sha(NexusExecutableKeys.operator().encoded)){"The exact prepared delivery changed"}
        signal.throwIfCanceled()
        return prepared
    }

    fun projects(c:Context)=DurableWorkspace(File(c.filesDir,"art-reconstruction-v1")).projects().map{it.id to it.name}
    private fun binding(c:Context,sha:String)=profiles.retainedBinding(c,"E04",sha)
    private fun scopeFile(c:Context,q:NexusControlCreativeBrief.Request)=at(c,"projects",q.projectKey)
    private fun claim(c:Context,q:NexusControlCreativeBrief.Request)=at(c,"claims",p.digest(q.projectKey+":"+q.request))
    private fun receipt(c:Context,q:NexusControlCreativeBrief.Request)=at(c,"briefs",q.digest)
    private fun first(c:Context,q:NexusControlCreativeBrief.Request)=at(c,"origins",p.digest(q.projectKey+":"+q.sequence))

    data class Proposal(val request:NexusControlCreativeBrief.Request,val edition:NexusPrivateReviewSource.Binding,
        val local:List<Pair<String,String>>,val prior:E04Take?,val accepted:Boolean,val result:NexusAnimationResult?,
        val inputs:Map<String,NexusControlStaging.Input>){
        fun take(project:String)=request.plan(project,prior,inputs)
        val output get()=result?.let{joined(it)}
        val selection=result?.let{NexusDirectorResultOpen.capture(edition,it.record.getString("plan"),it).selection}
    }

    /** Do not create a request-selected directory, activate a candidate, or
     * implicitly use the newest development edition on behalf of Control. */
    fun inspect(c:Context,who:ControlPrincipal,wire:String,delivery:Boolean,signal:CancellationSignal):Proposal{
        val q=contract.parse(who,wire)
        val mapped=scopeFile(c,q).takeIf(::exists)?.let(::load)
        val local=if(mapped!=null){
            require(p.same(mapped.getJSONObject("scope"),q.scope())){"Control project identity or target changed"}
            projects(c).filter{it.first==mapped.getString("local")}.also{require(it.size==1)}
        }else projects(c)
        require(local.isNotEmpty()){"Create or restore a project in Astra first"}
        val saved=receipt(c,q).takeIf(::exists)?.let(::load)
        if(delivery)require(saved!=null){"This request hasn't been approved"}
        val claim=claim(c,q)
        val existing=if(exists(claim))load(claim)else null
        if(existing!=null)require(existing.getString("brief")==q.digest){"That request ID was already used with another brief"}
        if(saved!=null)require(existing!=null&&mapped!=null&&contract.parse(who,saved.getString("wire")).digest==q.digest)
        val original=first(c,q)
        val feedback=q.feedback
        val base=if(feedback!=null){
            require(mapped!=null&&exists(original))
            val parent=deliveryBody(c,feedback.getString("delivery"))
            val body=parent.getJSONObject("brief")
            require(parent.getString("projectKey")==q.projectKey&&parent.getString("issuer")==q.key&&
                body.getString("sequence")==q.sequence&&p.digest(body)==feedback.getString("parent")&&
                body.getInt("revision")==q.version-1&&parent.getString("sha256")==feedback.getString("asset")&&
                body.getString("usage")==q.body.getString("usage")&&body.get("schema")==q.body.get("schema")&&
                p.canonical(body.optJSONArray("assets"))==p.canonical(q.body.optJSONArray("assets"))&&
                p.canonical(body.getJSONArray("knowledge"))==p.canonical(q.body.getJSONArray("knowledge"))){
                "Feedback must identify the exact prior delivery and unchanged authorized dependencies"
            }
            val pin=binding(c,parent.getString("producerSha256"))
            val before=NexusIntegratedResults.sequence(c,pin,parent.getString("plan"))
            require(before.take.brief==feedback.getString("parent")&&joined(before).digest==feedback.getString("asset")&&
                before.take.project==local.single().first)
            feedback.optJSONObject("repair")?.let{request->
                val shot=before.take.shots.single{it.id==feedback.getString("shot")}
                E04Repair.read(request).check(shot.frames,before.codec.w,before.codec.h)
            }
            pin to before.take
        }else{
            if(exists(original))require(load(original).getString("brief")==q.digest){"Use a signed correction for this sequence"}
            val sha=existing?.getString("producer")?:profiles.editions(c,"E04").firstOrNull()?.sha
                ?:error("Acquire Animation on this phone first")
            binding(c,sha) to null
        }
        signal.throwIfCanceled()
        val producer=base.first
        if(existing!=null)require(existing.getString("producer")==producer.sha)
        val inputs=NexusControlAssets.bindAnimation(c,q,local.first().first,signal,delivery)
        val plan=q.plan(local.first().first,base.second,inputs)
        val key=p.digest(plan.json())
        if(saved!=null)require(saved.getString("plan")==key&&saved.getString("producer")==producer.sha)
        if(!delivery) {
            val available=NexusVisualKnowledge.list(c,"E04")
            q.verifyPins(q.sources.map{source->available.single{it.getString("sha256")==source.getString("sha256")}})
        }
        val result=if(delivery){
            val published=NexusIntegratedResults.sequence(c,producer,key)
            require(published.take==plan&&published.record.getString("brief")==q.digest)
            val actual=published.record.getJSONArray("knowledge")
            q.verifyPins(List(actual.length()){actual.getJSONObject(it)})
            NexusIntegratedResults.verify(published.file,published.saved,signal)
            published.codec.readback(published.file,published.digest){signal.throwIfCanceled()}
            if(q.timed)NexusAnimationMovie.verified(store.base(c,producer),published,signal)
            require(joined(published).length in 1..NexusControlSources.MAX_BYTES)
            published
        }else null
        return Proposal(q,producer,local,base.second,saved!=null,result,inputs)
    }

    @Synchronized fun accept(c:Context,review:Proposal,project:String):String{
        val q=review.request
        require(review.result==null&&review.local.any{it.first==project}&&projects(c).count{it.first==project}==1)
        val pin=review.edition
        require(binding(c,pin.sha)==pin)
        val plan=review.take(project)
        val key=p.digest(plan.json())
        write(scopeFile(c,q),JSONObject().put("scope",q.scope()).put("local",project))
        val owner=JSONObject().put("brief",q.digest).put("producer",pin.sha)
        write(claim(c,q),owner)
        if(q.feedback==null)write(first(c,q),owner)
        val record=receipt(c,q)
        if(!exists(record))write(record,JSONObject().put("wire",q.wire).put("producer",pin.sha).put("plan",key))
        val saved=load(record)
        require(saved.getString("plan")==key&&saved.getString("producer")==pin.sha)
        // A crash before this last step is resumable by the same signed brief.
        require(store.save(store.base(c,pin),plan)==key)
        return key
    }


    data class OrdinaryChoice(val approval:String,val plan:String,val name:String,val project:String,
                              val workspace:String,val shots:Int,val fps:Int,val timed:Boolean)
    data class OrdinaryPage(val rows:List<OrdinaryChoice>,val more:Boolean,val damaged:Boolean)

    /** Only the app-private acceptance ledger (not an intent, reference file,
     * recent activity, project title or delivery promise) may nominate work. */
    fun approvedTasks(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,
                      after:String?,check:()->Unit):OrdinaryPage{
        if(after!=null)require(p.sha.matches(after))
        val parent=File(c.noBackupFilesDir.canonicalFile,"nexus-control-projects/briefs")
        if(!parent.exists())return OrdinaryPage(emptyList(),false,false)
        require(parent.canonicalFile==parent&&parent.isDirectory)
        val workspaces=projects(c).toMap()
        val limit=12
        val rows=java.util.TreeMap<String,OrdinaryChoice>()
        var damaged=false
        java.nio.file.Files.newDirectoryStream(parent.toPath()).use{files->
            for(path in files){
                check()
                val approval=path.fileName.toString()
                if(!p.sha.matches(approval)||after!=null&&approval<=after)continue
                if(rows.size>limit&&approval>rows.lastKey())continue
                val choice=try{
                    val record=load(path.toFile())
                    if(record.getString("producer")!=pin.sha)continue
                    val plan=record.getString("plan")
                    require(p.sha.matches(plan))
                    val request=contract.parse(NexusControlGrants.OWNER,record.getString("wire"))
                    require(request.digest==approval)
                    val mapping=load(scopeFile(c,request))
                    require(p.same(mapping.getJSONObject("scope"),request.scope()))
                    val local=mapping.getString("local")
                    if(project.isNotBlank()&&local!=project)continue
                    val owner=load(claim(c,request))
                    require(owner.getString("brief")==approval&&owner.getString("producer")==pin.sha)
                    OrdinaryChoice(approval,plan,request.body.getString("name"),
                        local,workspaces.getValue(local),request.shots.size,request.body.getInt("fps"),request.timed)
                }catch(cancel:java.util.concurrent.CancellationException){throw cancel}
                catch(_:Exception){damaged=true;continue}
                rows[approval]=choice
                if(rows.size>limit+1)rows.pollLastEntry()
            }
        }
        check()
        return OrdinaryPage(rows.values.take(limit),rows.size>limit,damaged)
    }

    /** Existing approval retains its exact plan and producer. It cannot be
     * moved to a successor by sharing the same workspace or task title. */
    internal class OrdinaryRun internal constructor(private val receiver:NexusPrivateReviewSource.Binding,
                    val take:E04Take,private val opening:String){
        internal fun check(pin:NexusPrivateReviewSource.Binding,exact:E04Take,readOpening:()->String){
            require(pin==receiver&&take===exact){"This Control approval belongs to a different edition or plan."}
            if(readOpening()!=opening)throw NexusIntegratedExecutables.OrdinaryEditionChanged()
        }
        fun current(c:Context,pin:NexusPrivateReviewSource.Binding,exact:E04Take,signal:CancellationSignal){
            signal.throwIfCanceled()
            check(pin,exact){profiles.ordinaryOpening(c,pin,signal)}
            signal.throwIfCanceled()
        }
    }

    /** Re-resolve the exact signed brief and its original files from the
     * accepted ledger. No call here can create an approval or a grant. */
    fun openApprovedTask(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,
                         choice:OrdinaryChoice,signal:CancellationSignal):OrdinaryRun{
        require(pin.kind=="integrated"&&pin.profile=="E04"&&(project.isBlank()||project==choice.project))
        val opening=profiles.ordinaryOpening(c,pin,signal)
        val record=load(at(c,"briefs",choice.approval))
        val wire=record.getString("wire")
        val review=inspect(c,NexusControlGrants.OWNER,wire,false,signal)
        require(review.accepted&&review.edition==pin&&review.request.digest==choice.approval&&
            review.local.single().first==choice.project&&record.getString("plan")==choice.plan){
            "The exact approved Animation task changed."
        }
        val take=review.take(choice.project)
        require(p.digest(take.json())==choice.plan&&take.brief==choice.approval&&
            take.fps==choice.fps&&take.name==choice.name&&take.shots.size==choice.shots&&
            review.request.timed==choice.timed&&take.cues.isNotEmpty()==choice.timed){
            "The approved Animation plan, clock or soundtrack changed."
        }
        return OrdinaryRun(pin,take,opening).also{it.current(c,pin,take,signal)}
    }

    /** Reject a hidden extra parent even if it is valid for local projects. */
    fun validateClosure(c:Context,take:E04Take,pin:NexusPrivateReviewSource.Binding,closure:JSONArray,signal:CancellationSignal){
        val digest=take.brief?:return
        val accepted=load(at(c,"briefs",digest))
        val q=contract.parse(NexusControlGrants.OWNER,accepted.getString("wire"))
        require(q.digest==digest&&accepted.getString("plan")==p.digest(take.json())&&accepted.getString("producer")==pin.sha)
        val mapped=load(scopeFile(c,q))
        val owner=load(claim(c,q))
        require(NexusAnimationEntry.approved(digest,pin.sha,take.project,owner.getString("brief"),
            owner.getString("producer"),mapped.getString("local"),p.same(mapped.getJSONObject("scope"),q.scope()))){
            "The exact owner-approved Animation project is no longer available."
        }
        signal.throwIfCanceled()
        if(q.staging!=null){
            val inputs=NexusControlAssets.bindAnimation(c,q,take.project,signal,delivery=true)
            val prior=take.parent?.let{store.read(store.base(c,pin),it)}
            require(q.plan(take.project,prior,inputs)==take){"Control project dependencies changed"}
        }
        q.verifyPins(List(closure.length()){closure.getJSONObject(it)})
    }

    private fun deliveryBody(c:Context,sha:String):JSONObject{
        val signed=load(at(c,"deliveries",sha))
        require(p.digest(signed)==sha&&contract.verify(signed,contract.RETURN)==NexusAnimationSequence.sha(NexusExecutableKeys.operator().encoded))
        return signed.getJSONObject("body").also{require(it.getString("schema") in setOf(contract.RECEIPT,contract.STAGED_RECEIPT))}
    }

    private fun joined(result:NexusAnimationResult):Output{
        if(result.take.cues.isEmpty())return Output(result.saved.sha,result.saved.bytes,result.saved.mime,contract.MOVIE)
        val movie=result.record.getJSONObject("movie")
        return Output(movie.getString("sha256"),movie.getLong("bytes"),"video/quicktime",contract.TIMED)
    }
    data class Output(val digest:String,val length:Long,val mime:String,val type:String)

    /** The local shot evidence can contain source locators and sealed source
     * digests. Neither the full row nor an exclusion list is an export format. */
    internal fun publicEvidence(record:JSONObject,take:E04Take):JSONArray{
        val source=record.getJSONArray("shotEvidence")
        require(source.length()==take.shots.size)
        fun digest(row:JSONObject,key:String)=row.getString(key).also{require(p.sha.matches(it))}
        fun count(row:JSONObject,key:String)=row.getLong(key).also{require(it>=0)}
        fun visible(row:JSONObject,id:String):JSONObject{
            require(row.get("id")==id)
            val sampled=count(row,"sampled");val clear=count(row,"unblocked")
            require(clear<=sampled)
            return JSONObject().put("id",id).put("sampled",sampled).put("unblocked",clear)
        }
        return JSONArray().apply{
            for((i,shot) in take.shots.withIndex()){
                val row=source.getJSONObject(i)
                require(row.get("id")==shot.id&&row.getInt("frames")==shot.frames)
                val facts=JSONObject().put("id",shot.id).put("frames",shot.frames)
                    .put("coverageGaps",count(row,"coverageGaps")).put("rgbaSha256",digest(row,"rgbaSha256"))
                    .put("plateSha256",digest(row,"plateSha256"))
                row.optJSONObject("repair")?.let{repair->
                    facts.put("repair",NexusAnimationRepair.summary(repair,shot.frames))
                        .put("visibilityScope","candidate-before-protection")
                }
                shot.writing?.let{beat->
                    facts.put("writing",NexusAnimationWriting.publish(beat,row.getJSONObject("writing")))
                }
                if(shot.keyIn!=null)facts.put("keyInPlate",digest(row,"keyInPlate"))
                if(shot.keyOut!=null)facts.put("keyOutPlate",digest(row,"keyOutPlate"))
                require(row.has("transport")== (shot.transport!=null))
                shot.transport?.let{facts.put("transport",it.verified(row,shot.frames))}
                if(shot.drawings.isNotEmpty())facts.put("drawings",NexusAnimationKeys.verified(shot,row))
                if(shot.layers.isNotEmpty()){
                    val samples=row.getJSONArray("stage")
                    require(samples.length()==shot.layers.size)
                    facts.put("stage",JSONArray().apply{
                        for((j,layer) in shot.layers.withIndex()){
                            val sample=samples.getJSONObject(j)
                            val stat=visible(sample,layer.id).put("plate",digest(sample,"plate"))
                            layer.joint?.let{link->
                                stat.put("joint",E04JointWitness.verified(sample.getJSONObject("joint"),link.parent,shot.frames))
                            }
                            require(sample.has("swing")== (layer.joint?.swing!=null))
                            require(sample.has("hold")== (layer.hold!=null))
                            layer.hold?.let{stat.put("hold",it.verified(sample.getJSONObject("hold"),shot.frames))}
                            layer.joint?.swing?.let{stat.put("swing",it.verified(sample,take.fps,shot.frames))}
                            layer.pulse?.let{stat.put("pulse",it.verified(sample,shot.frames,take.cues))}
                            if(stat.getLong("unblocked")>0){
                                val first=sample.getInt("first");val last=sample.getInt("last")
                                require(first in 0 until shot.frames&&last in first until shot.frames)
                                stat.put("first",first).put("last",last)
                            }
                            put(stat)
                        }
                    })
                }
                shot.surface?.let{mesh->
                    val sample=row.getJSONObject("surface")
                    require(sample.getString("sha256")==mesh.sha)
                    val stat=visible(sample,mesh.id)
                    for(field in listOf("texturePlate","depthWindowsDigest"))
                        stat.put(field,digest(sample,field))
                    if(mesh.skin==null){
                        for(field in listOf("vertexSha256","indexSha256","pngSha256"))
                            stat.put(field,digest(sample.getJSONObject("geometry"),field))
                    }else stat.put("skinEvidence",mesh.skin.publication(sample,mesh.followVertex,shot.frames)).put("sha256",mesh.sha)
                    facts.put("surface",stat)
                }
                put(facts)
            }
        }
    }
    private fun audio(result:NexusAnimationResult):JSONObject{
        val movie=result.record.getJSONObject("movie")
        val rate=result.take.mixRate
        val rows=JSONArray()
        for(cue in result.take.cues){
            val item=cue.place(result.codec.count,result.codec.fps,rate)
            rows.put(JSONObject().put("id",cue.id).put("firstMixSample",item.first).put("endMixSample",item.until))
        }
        val facts=JSONObject().put("rate",rate).put("channels",2).put("audioFrames",movie.getLong("audioFrames"))
            .put("cueSamples",rows)
        for(k in listOf("pcmSha256","pictureSamplesSha256","indexSha256")){
            val hash=movie.getString(k);require(p.sha.matches(hash));facts.put(k,hash)
        }
        return facts
    }

    private fun body(review:Proposal):JSONObject{
        val q=review.request
        val output=checkNotNull(review.result)
        val pin=review.edition
        val record=output.record
        if(output.take.shotMotion)require(record.get("motionClock")==E04Take.MOTION_CLOCK)
        if(output.take.studioMotionTimeline)require(record.get("studioMotionTimeline")==E04Take.FILM_MOTION_CLOCK)
        val asset=joined(output)
        val schema=if(q.staging==null)contract.RECEIPT else contract.STAGED_RECEIPT
        return JSONObject().put("schema",schema).put("projectKey",q.projectKey).put("issuer",q.key)
            .put("brief",q.body).put("plan",p.digest(output.take.json())).put("parentPlan",output.take.parent)
            .put("producer","E04").put("producerSha256",pin.sha).put("producerNamespace",pin.namespace)
            .put("producerRevision",pin.revision).put("knowledge",record.getJSONArray("knowledge"))
            .put("sha256",asset.digest).put("bytes",asset.length).put("mime",asset.mime)
            .put("width",output.codec.w).put("height",output.codec.h).put("frames",output.codec.count).put("fps",output.codec.fps)
            .put("rgbaSha256",record.getString("orderedRgbaSha256")).put("shotEvidence",publicEvidence(record,output.take))
            .put("coverageGaps",record.getLong("coverageGaps")).put("identityReference",record.getString("identityReference"))
            .put("decode",if(q.timed)"QuickTime · full PNG at 1/fps, interleaved stereo PCM16LE; see audio.cueSamples"
                else "one full RGBA8 SOURCE picture per frame; no disposal; 1/fps; play once; no sound")
            .put("limitation",if(q.staging==null)"Learned scene plates on a single depth plane. Review continuity, coverage and performance in engine."
                else "Learned scene plates with only the stated assets. No full-body, dialogue alignment, closed-surface, engine or performance guarantee.")
            .apply{
                if(q.timed)put("audio",audio(output))
                q.staging?.let{require(it.projection==record.getString("projection"));put("projection",it.projection)}
            }
            .put("qualityAccepted",false).put("engineValidated",false).put("trainingAuthorized",false)
    }

    @Synchronized fun share(c:Context,review:Proposal,signal:CancellationSignal):List<ControlItem>{
        val output=checkNotNull(review.result)
        val q=review.request
        // Track claims are included in the existing signed delivery. Verify
        // those exact ranges before signing, not just the container's SHA.
        if(q.timed)NexusAnimationMovie.verified(store.base(c,review.edition),output,signal)
        val response=body(review)
        val index=at(c,"responses",q.digest)
        val key=if(exists(index))load(index).getString("delivery") else{
            val signed=prepareDelivery(c,"prepared-animation-deliveries",q.digest,contract.RETURN,response,signal)
            val sha=p.digest(signed)
            write(at(c,"deliveries",sha),signed)
            sha
        }
        require(p.same(deliveryBody(c,key),response))
        val pins=pins(c,response,key,output)
        val checked=pins.map{pin->
            NexusControlSources.verify(c,pin){signal.throwIfCanceled()}
            ControlItem(pin.itemId,pin.revision,pin.sha256,pin.bytes,pin.type,pin.json().toString())
        }
        signal.throwIfCanceled()
        write(index,JSONObject().put("delivery",key))
        return checked
    }

    private fun pins(c:Context,body:JSONObject,key:String,result:NexusAnimationResult):List<NexusControlSources.Pin>{
        val brief=body.getJSONObject("brief")
        val tag=brief.getString("project")
        val slot=p.digest(body.getString("projectKey")+":"+brief.getString("sequence"))
        val plan=body.getString("plan")
        val receipt=at(c,"deliveries",key)
        val media=joined(result)
        require(media.digest==body.get("sha256")&&media.length==body.getLong("bytes")&&media.mime==body.get("mime"))
        return listOf(
            NexusControlSources.Pin(plan,contract.EDIT,receipt.length(),key,"application/json","$tag · editable timeline",slot,key),
            NexusControlSources.Pin(plan,media.type,media.length,media.digest,media.mime,"$tag · animation",slot,key))
    }

    fun open(c:Context,pin:NexusControlSources.Pin,check:()->Unit):NexusControlSources.Session{
        check()
        val key=pin.anchor
        val signed=at(c,"deliveries",key)
        val response=deliveryBody(c,key)
        val edition=binding(c,response.getString("producerSha256"))
        val result=NexusIntegratedResults.sequence(c,edition,response.getString("plan"))
        require(p.digest(response.getJSONObject("brief"))==result.take.brief&&pin in pins(c,response,key,result))
        val source=when(pin.type){
            contract.EDIT->signed
            contract.TIMED->File(store.directory(store.base(c,edition),"movies"),pin.sha256)
            contract.MOVIE->result.file
            else->error("Not an Animation delivery")
        }
        require(source.isFile&&source.canonicalFile==source&&source.length()==pin.bytes)
        val seal=signed.length()
        check()
        return NexusControlSources.Session.open(source.inputStream(),pin,check,NexusControlSources.hashStorage(c)){
            require(source.isFile&&source.canonicalFile==source&&source.length()==pin.bytes)
            require(signed.isFile&&signed.length()==seal&&signed.canonicalFile==signed&&result.file.isFile&&
                result.file.canonicalFile==result.file&&result.file.length()==result.saved.bytes)
        }
    }
}
