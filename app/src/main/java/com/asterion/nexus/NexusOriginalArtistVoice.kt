package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** A private authored project voice is not an inferred human performer. Only
 * distinct, fully retained original speech productions from the same acquired
 * E06 route can supply its working K05. Neither generated audio nor this
 * explicitly local attribution represents owner preference or independent
 * recognition. The native envelope remains the only operative voice law. */
internal object NexusOriginalArtistVoice {
    private val p=NexusCorpusProtocol
    const val SCHEMA="nexus.authored-original-voice/1"
    const val SOURCE="nexus.authored-original-voice-observation/1"
    const val USE="nexus.authored-original-voice-use/1"

    fun identity(project:String,root:String,title:String):JSONObject{
        require(p.uuid.matches(project)&&p.uuid.matches(root)&&title.isNotBlank())
        val name="Original voice · "+title.trim().take(80)+" · "+project.take(8)
        return JSONObject().put("schema",SCHEMA).put("project",project).put("rootWork",root)
            .put("name",name).put("identity",p.digest("nexus.original-voice/$project/$root"))
            .put("externalPerformer",false).put("ownerAccepted",false).put("independentIdentityAccepted",false)
    }
    fun characterIdentity(project:String,source:JSONObject):JSONObject{
        NexusOriginalNarrativeSpeaker.validate(source);require(source.getString("project")==project)
        val observed=source.getJSONObject("character")
        val character=JSONObject().put("identityKey",observed.getString("identityKey")).put("namespace",observed.getString("namespace"))
            .put("name",observed.getString("speaker")).put("scope",observed.getString("scope")).put("parser",observed.getString("parser"))
        return JSONObject().put("schema",SCHEMA).put("project",project).put("character",character)
            .put("name","Original voice · "+character.getString("name")+" · "+project.take(8))
            .put("identity",p.digest("nexus.original-character-voice/$project/${character.getString("identityKey")}/${character.getString("namespace")}"))
            .put("externalPerformer",false).put("ownerAccepted",false).put("independentIdentityAccepted",false).also(::validateIdentity)
    }
    fun validateIdentity(value:JSONObject){
        val project=value.getString("project")
        require(value.getString("schema")==SCHEMA&&p.uuid.matches(project)&&value.getString("name").isNotBlank()&&
            value.get("externalPerformer")==false&&value.get("ownerAccepted")==false&&value.get("independentIdentityAccepted")==false)
        val character=value.optJSONObject("character")
        if(character==null){val root=value.getString("rootWork");require(p.uuid.matches(root)&&value.getString("identity")==p.digest("nexus.original-voice/$project/$root"))}
        else{
            val key=character.getString("identityKey");val namespace=character.getString("namespace")
            require(!value.has("rootWork")&&p.uuid.matches(namespace)&&p.sha.matches(character.getString("parser"))&&
                key==NexusOriginalNarrativeSpeaker.identity(project,character.getString("name"),character.getString("scope"))&&
                value.getString("identity")==p.digest("nexus.original-character-voice/$project/$key/$namespace")&&
                value.getString("name")=="Original voice · "+character.getString("name")+" · "+project.take(8))
        }
    }
    private fun saved(c:Context,row:JSONObject):NexusIntegratedResults.Saved{
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
            .appendPath("E06").appendPath(row.getString("id")).appendPath(row.getString("file")).build()
        val (saved,_)=NexusIntegratedResults.resolve(c,uri)
        require(saved.profile=="E06"&&saved.mime=="audio/wav"&&saved.sha==row.getString("sha")&&
            saved.bytes==row.getLong("bytes")&&saved.namespace==row.getString("namespace")&&
            saved.revision==row.getString("revision")&&saved.producer==row.getString("producer"))
        return saved
    }
    private fun route(record:JSONObject)=p.digest(JSONObject().put("executable",record.getString("executable"))
        .put("revision",record.getString("revision")).put("selection",record.optJSONObject("audioSpecialistSelection")?:JSONObject.NULL))
    /** Exact observed sample checks: not a selected prior Artist, no replay
     * of an existing score, no conditioned/self-reinforcing generated input. */
    internal fun admissible(record:JSONObject,work:String,scriptSha:String,outputSha:String):Boolean=
        record.optString("schema")=="nexus.vocal-phrases/1"&&record.optString("originalInitiative")==work&&
            NexusVoiceAutoJoins.sourceMatches(record,scriptSha)&&record.optString("waveSha256")==outputSha&&
            record.optJSONArray("knowledge")?.length()==0&&!record.has("ownedVocalArticulation")&&
            !record.has("originalSingingPlanDigest")&&!record.has("nativeRetakeSources")&&!record.has("listeningReference")&&
            !record.has("signedTask")&&!record.has("measuredProduction")

    fun observation(c:Context,definition:JSONObject,work:String,scriptSha:String,source:JSONObject,signal:CancellationSignal,narrative:JSONObject?=null):JSONObject{
        validateIdentity(definition)
        require((definition.has("character"))==(narrative!=null))
        narrative?.let{require(p.same(characterIdentity(definition.getString("project"),it),definition)&&it.getString("literalSha256")==scriptSha)}
        require(p.uuid.matches(work)&&p.sha.matches(scriptSha)&&source.getString("profile")=="E06")
        val item=saved(c,source)
        require(item.project==definition.getString("project"))
        val take=NexusVoiceRetake.inspect(c,item,signal)
        val receiptBytes=checkNotNull(NexusIntegratedResults.observationReceipt(c,item.id))
        val receiptSha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(receiptBytes))
        val receipt=NexusIntegratedResults.evolutionReceipt(c,item.id,receiptSha,signal)
        require(p.same(receipt.getJSONObject("nativeResult"),take.data))
        require(admissible(take.data,work,scriptSha,item.sha)&&take.data.optString("productionProject")==item.project)
        val pcm=quality(take,signal)
        require(pcm.first>0&&pcm.second==0L){"Original voice reference has an unresolved silent/clipped phrase"}
        return JSONObject().put("schema",SOURCE).put("definition",definition).put("work",work)
            .put("literalSha256",scriptSha).put("route",route(take.data)).put("source",source)
            .put("receiptSha256",receiptSha).put("pcmChain",take.data.getString("chain")).put("phraseCount",take.phrases.size)
            .put("actualFrames",take.frames).put("independentIdentityAccepted",false).put("ownerAccepted",false).apply{narrative?.let{put("narrative",p.copy(it))}}
    }
    /** Each phrase must be nonempty and non-silent. Count actual clipping,
     * not a guessed score. Used both for source admission and comparisons. */
    private fun quality(take:NexusVoiceRetake.Take,signal:CancellationSignal):Pair<Long,Long>{
        var nonempty=0L;var clipped=0L
        for(phrase in take.phrases){
            signal.throwIfCanceled()
            val m=NexusOriginalVoiceCorrection.measure(take.wave,Math.addExact(phrase.offset,3L*take.channels*phrase.pause),
                phrase.frames.toLong(),take.channels,signal::throwIfCanceled)
            require(m.nonzero>0){"A native vocal phrase is silent"}
            nonempty=Math.addExact(nonempty,m.nonzero);clipped=Math.addExact(clipped,m.clipped)
        }
        require(nonempty>0)
        return nonempty to clipped
    }
    /** Source groups count exact independent authored works, distinct text,
     * distinct actual bytes and the same frozen E06 route. No external
     * recordings or feedback labels are admitted. */
    private fun ifCharacterObservation(definition:JSONObject,row:JSONObject):Boolean{
        if(!definition.has("character"))return !row.has("narrative")
        val source=row.optJSONObject("narrative")?:return false
        return runCatching{p.same(characterIdentity(definition.getString("project"),source),definition)&&
            source.getString("literalSha256")==row.getString("literalSha256")}.getOrDefault(false)
    }
    internal fun cohort(definition:JSONObject,observations:List<JSONObject>):List<JSONObject>{
        validateIdentity(definition)
        val rows=observations.filter{row->row.optString("schema")==SOURCE&&
            row.optJSONObject("definition")?.let{p.same(it,definition)}==true&&
            row.opt("ownerAccepted")==false&&row.opt("independentIdentityAccepted")==false&&
            p.uuid.matches(row.optString("work"))&&p.sha.matches(row.optString("literalSha256"))&&
            p.sha.matches(row.optString("route"))&&p.sha.matches(row.optString("receiptSha256"))&&
            p.sha.matches(row.optString("pcmChain"))&&row.optLong("actualFrames")>0&&row.optInt("phraseCount")>0&&
            ifCharacterObservation(definition,row)&&
            row.optJSONObject("source")?.optString("profile")=="E06"&&p.sha.matches(row.optJSONObject("source")?.optString("sha").orEmpty())}
        return rows.groupBy{it.getString("route")}.values.map{group->
            val works=hashSetOf<String>();val literals=hashSetOf<String>();val audio=hashSetOf<String>()
            group.filter{row->
                val work=row.getString("work");val literal=row.getString("literalSha256");val sha=row.getJSONObject("source").getString("sha")
                if(work in works||literal in literals||sha in audio)false else{works.add(work);literals.add(literal);audio.add(sha);true}
            }.take(3)
        }.firstOrNull{it.size==3}?:emptyList()
    }
    fun proof(definition:JSONObject,rows:List<JSONObject>,corrective:JSONObject?=null):JSONObject{
        require(rows.size==3&&cohort(definition,rows).size==3)
        return JSONObject().put("schema","nexus.authored-original-artist-reference/1").put("definition",definition)
            .put("sources",JSONArray(rows.map{p.copy(it)})).put("ownerAccepted",false)
            .put("independentIdentityAccepted",false).put("externalPerformer",false)
            .apply{corrective?.let{require(NexusOriginalVoiceRepairComparison.validLineage(it));put("correctiveLineage",it)}}
    }
    fun validateProof(value:JSONObject){
        require(value.getString("schema")=="nexus.authored-original-artist-reference/1"&&value.get("ownerAccepted")==false&&
            value.get("independentIdentityAccepted")==false&&value.get("externalPerformer")==false)
        val rows=value.getJSONArray("sources")
        require(rows.length()==3&&cohort(value.getJSONObject("definition"),(0 until rows.length()).map(rows::getJSONObject)).size==3)
        value.optJSONObject("correctiveLineage")?.let{lineage->
            require(NexusOriginalVoiceRepairComparison.validLineage(lineage)&&
                (0 until rows.length()).none{rows.getJSONObject(it).getString("literalSha256")==lineage.getString("triggerLiteral")})
        }
    }
    /** Reopen exact selected outputs before constructing and at every
     * materialization custody fence. The source callback binds to current
     * finished work, not arbitrary generated-content locators. */
    fun construct(c:Context,creator:NexusPrivateReviewSource.Binding,definition:JSONObject,rows:List<JSONObject>,signal:CancellationSignal,recheck:()->Unit,corrective:JSONObject?=null):JSONObject{
        val proof=proof(definition,rows,corrective);val project=definition.getString("project")
        fun current(){
            recheck();signal.throwIfCanceled()
            for(row in rows)saved(c,row.getJSONObject("source"))
        }
        current()
        for(row in rows)require(p.same(row,observation(c,definition,row.getString("work"),
            row.getString("literalSha256"),row.getJSONObject("source"),signal,row.optJSONObject("narrative"))))
        val selected=rows.map{row->saved(c,row.getJSONObject("source"))}
        val originals=selected.map{NexusIntegratedResults.uri(c,it)}
        val row=NexusDirectReferenceCreator.run(c,"K05",definition.getString("name"),
            "Build the private authored original project voice from these three exact independently produced original utterances. If their source is a fictional character, preserve its exact project-local authored identity separately from any independently verified vocal identity. No external artist, independently proven identity, recording reproduction or personal judgement is claimed. "+p.canonical(proof),
            null,definition.getString("identity"),originals,null,creator,project,signal,
            originals.zip(selected.map{it.sha}).toMap(),originalArtist=proof,recheck=::current)
        require(row.optString("profile")=="K05"&&row.optString("directReferenceIdentity")==definition.getString("identity")&&
            p.same(row.getJSONObject("originalArtistIdentity"),proof))
        return row
    }
    /** Only the original project may reuse the exact current selected K05.
     * Its actual native envelope must re-open from the same original roots. */
    fun selection(c:Context,definition:JSONObject,row:JSONObject,signal:CancellationSignal):JSONObject?{
        validateIdentity(definition)
        if(row.optString("profile")!="K05"||row.optString("project")!=definition.getString("project")||
            row.optString("directReferenceIdentity")!=definition.getString("identity")||!NexusArtistKnowledgeStatus.hasEnvelope(row))return null
        val proof=row.optJSONObject("originalArtistIdentity")?:return null
        validateProof(proof);require(p.same(proof.getJSONObject("definition"),definition))
        val current=checkNotNull(NexusKnowledgeFiles.current(c,row.getString("namespace")))
        require(NexusKnowledgeFiles.requireStudySelection(c,current)==NexusKnowledgeFiles.binding(row)&&
            current.getString("manifestChunk")==row.getString("manifestChunk")&&p.same(current.getJSONObject("originalArtistIdentity"),proof))
        val envelope=NexusVisualKnowledge.production(c,"E06",listOf(current),signal).getJSONObject(0)
        val evidence=envelope.getJSONObject("artistAcousticEvidence")
        val roots=proof.getJSONArray("sources").let{a->(0 until a.length()).map{a.getJSONObject(it).getJSONObject("source").getString("sha")}.toSet()}
        val observed=evidence.getJSONArray("observations").let{a->(0 until a.length()).map{a.getJSONObject(it).getString("originalSha256")}.toSet()}
        require(observed==roots&&evidence.getInt("distinctDecodedSources")==roots.size&&
            evidence.get("operativeVoiceIdentityClaimed")==false&&envelope.getString("attributedArtist")==definition.getString("name"))
        return current
    }
    /** A project singer pin has separate custody from instrumental Artist
     * laws. It never gives arbitrary external performers access to this voice. */
    const val SINGER="nexus.authored-original-project-singer/1"
    fun singer(c:Context,definition:JSONObject,row:JSONObject):JSONObject{
        validateIdentity(definition)
        val exact=NexusKnowledgeFiles.requireStudySelection(c,row)
        return JSONObject().put("schema",SINGER).put("definition",definition)
            .put("uri",NexusPrivateReviewSource.uri(c,exact).toString()).put("manifest",row.getString("manifestChunk"))
            .put("sha256",row.getString("sha256")).put("ownerAccepted",false).put("independentIdentityAccepted",false)
    }
    fun validateSinger(value:JSONObject){
        require(value.getString("schema")==SINGER&&p.sha.matches(value.getString("manifest"))&&p.sha.matches(value.getString("sha256"))&&
            value.getString("uri").isNotBlank()&&value.get("ownerAccepted")==false&&value.get("independentIdentityAccepted")==false)
        validateIdentity(value.getJSONObject("definition"))
    }
    fun reopenSinger(c:Context,project:String,pin:JSONObject,signal:CancellationSignal):JSONObject{
        validateSinger(pin);val definition=pin.getJSONObject("definition")
        require(definition.getString("project")==project)
        val binding=NexusPrivateReviewSource.parse(c,Uri.parse(pin.getString("uri")))
        require(binding.profile=="K05"&&binding.sha==pin.getString("sha256"))
        val row=NexusKnowledgeFiles.metadata(c,binding)
        require(row.getString("manifestChunk")==pin.getString("manifest"))
        return checkNotNull(selection(c,definition,row,signal))
    }
    fun projectSelection(c:Context,definition:JSONObject,signal:CancellationSignal):JSONObject?{
        validateIdentity(definition)
        try{NexusOriginalVoiceRepair.active(c,definition,signal)?.let{return it}}
        catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled()} // retain prior independent working voice
        val project=definition.getString("project");var cursor:NexusResultIndex.Cursor?=null
        var best:JSONObject?=null;var bestRank=Int.MIN_VALUE
        do{
            signal.throwIfCanceled()
            val page=NexusResultIndex.page(c,NexusResultIndex.Filter(project=project,profile="K05",knowledgeOnly=true),cursor,16)
            for(item in page.items){
                val row=NexusKnowledgeFiles.current(c,item.ref.id)?:continue
                if(row.optJSONObject("originalArtistIdentity")?.has("correctiveLineage")==true)continue
                val known=try{selection(c,definition,row,signal)}catch(e:android.os.OperationCanceledException){throw e}
                catch(_:Exception){signal.throwIfCanceled();null}
                if(known!=null){
                    val summary=try{NexusCreatorDownstreamFeedback.summary(c,NexusKnowledgeFiles.binding(known),pairedVoiceOnly=true)}
                        catch(e:android.os.OperationCanceledException){throw e}
                        catch(_:Exception){signal.throwIfCanceled();JSONObject()}
                    // An actually successful held-out pair outranks an
                    // untested alternative; a measured rejection alone does
                    // not permanently prohibit that voice on new material.
                    val rank=if(summary.optBoolean("verifiedPositiveUse"))NexusCreatorDownstreamFeedback.priority(summary)
                        else if(summary.optBoolean("diagnosticFailure"))-1 else 0
                    if(rank>bestRank){best=known;bestRank=rank}
                    if(rank==2)return best
                }
            }
            cursor=page.next
            if(cursor==null)require(!page.incomplete)
        }while(cursor!=null)
        return best
    }
    /** The held-out vocal text and its newly authored score are identical in
     * both performances. Comparison uses actual note observations; never
     * invent a pitch reading from a score or count unavailable evidence as
     * successful transfer. */
    internal fun noteNonRegression(baseline:List<JSONObject>,candidate:List<JSONObject>):JSONObject {
        require(baseline.size==candidate.size)
        var oldSupport=0L;var newSupport=0L;var regressed=0L;var oldTotal=0.0;var newTotal=0.0
        for(i in baseline.indices){
            val a=baseline[i];val b=candidate[i]
            val aa=a.getJSONArray("noteObservations");val bb=b.getJSONArray("noteObservations")
            require(aa.length()==bb.length()&&aa.length()>0&&p.same(a.getJSONObject("originalSingingPlan"),b.getJSONObject("originalSingingPlan")))
            for(j in 0 until aa.length()){
                val x=aa.getJSONObject(j);val y=bb.getJSONObject(j);val target=x.getDouble("targetHz")
                require(target.isFinite()&&target>0&&target==y.getDouble("targetHz"))
                fun cents(row:JSONObject):Double?{
                    if(row.optString("state")!="periodic"||row.isNull("observedHz"))return null
                    val hz=row.getDouble("observedHz");require(hz.isFinite()&&hz>0)
                    return kotlin.math.abs(1200.0*kotlin.math.log2(hz/target))
                }
                val old=cents(x);val new=cents(y)
                if(new!=null)newSupport++
                if(old!=null){
                    oldSupport++;oldTotal+=old
                    if(new==null||new>old+10.0)regressed++
                    if(new!=null)newTotal+=new
                }
            }
        }
        return JSONObject().put("baselineSupportedNotes",oldSupport).put("candidateSupportedNotes",newSupport)
            .put("regressedNotes",regressed).put("baselineSharedErrorCents",oldTotal)
            .put("candidateSharedErrorCents",newTotal).put("nonregressive",oldSupport>0&&newSupport>=oldSupport&&regressed==0L&&newTotal<=oldTotal+10.0*oldSupport)
    }
    fun compareSinging(c:Context,row:JSONObject,baseline:NexusIntegratedResults.Saved,candidate:NexusIntegratedResults.Saved,
                       lyricsSha:String,planSha:String,signal:CancellationSignal):JSONObject{
        val first=NexusVoiceRetake.inspect(c,baseline,signal);val next=NexusVoiceRetake.inspect(c,candidate,signal)
        require(first.data.getString("scriptDigest")==lyricsSha&&next.data.getString("scriptDigest")==lyricsSha&&
            first.data.getString("originalSingingPlanDigest")==planSha&&next.data.getString("originalSingingPlanDigest")==planSha&&
            first.data.getString("seed")==next.data.getString("seed")&&first.saved.project==next.saved.project&&
            first.saved.producer==next.saved.producer&&first.saved.revision==next.saved.revision&&
            first.rate==next.rate&&first.channels==next.channels&&first.frames==next.frames&&first.phrases.size==next.phrases.size&&
            first.data.getJSONArray("knowledge").length()==0)
        val proof=row.getJSONObject("originalArtistIdentity");validateProof(proof)
        val original=proof.getJSONArray("sources")
        require((0 until original.length()).none{original.getJSONObject(it).getString("literalSha256")==lyricsSha})
        val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,candidate.id));val digest=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
        val receipt=NexusIntegratedResults.evolutionReceipt(c,candidate.id,digest,signal)
        require(p.same(receipt.getJSONObject("nativeResult"),next.data))
        val measure=NexusCreatorArtistVoiceUseCore.measure(NexusKnowledgeFiles.binding(row),row.getString("manifestChunk"),receipt,digest)
        fun rows(take:NexusVoiceRetake.Take)=object:AbstractList<JSONObject>(){
            override val size:Int get()=take.phrases.size
            override fun get(index:Int):JSONObject{signal.throwIfCanceled();return take.phrases[index].row}
        }
        val notes=noteNonRegression(rows(first),rows(next))
        val old=runCatching{quality(first,signal)}.getOrNull();signal.throwIfCanceled()
        val new=runCatching{quality(next,signal)}.getOrNull();signal.throwIfCanceled()
        val supported=measure?.let{it.getLong("observedPhrases")==next.phrases.size.toLong()&&it.optBoolean("verifiedPositiveUse")&&!it.optBoolean("diagnosticFailure")}==true
        return JSONObject().put("schema","nexus.authored-original-singer-use/1").put("baseline",baseline.sha).put("candidate",candidate.sha)
            .put("knowledge",row.getString("sha256")).put("manifest",row.getString("manifestChunk")).put("lyrics",lyricsSha).put("authoredScore",planSha)
            .put("selected",supported&&new!=null&&new.second==0L&&notes.getBoolean("nonregressive"))
            .put("notes",notes).put("baselineClipped",old?.second?:JSONObject.NULL).put("candidateClipped",new?.second?:JSONObject.NULL)
            .put("measurement",measure?:JSONObject.NULL).put("identityEstablished",false).put("ownerAccepted",false).put("independentQualityAccepted",false)
    }
    /** Accept only an actually measured conditioned candidate. The same
     * literal ordinary baseline remains usable, and a failed envelope or
     * actual PCM regression can never supersede it. This is measured acoustic
     * use, not independent speaker similarity or artistic acceptance. */
    fun compare(c:Context,row:JSONObject,baseline:NexusIntegratedResults.Saved,candidate:NexusIntegratedResults.Saved,
                scriptSha:String,initiative:String,signal:CancellationSignal):JSONObject{
        val first=NexusVoiceRetake.inspect(c,baseline,signal);val next=NexusVoiceRetake.inspect(c,candidate,signal)
        require(NexusVoiceAutoJoins.sourceMatches(first.data,scriptSha)&&NexusVoiceAutoJoins.sourceMatches(next.data,scriptSha) &&
            first.data.getString("scriptDigest")==next.data.getString("scriptDigest")&&
            first.data.getString("originalInitiative")==initiative&&next.data.getString("originalInitiative")==initiative&&
            first.saved.project==next.saved.project&&first.saved.producer==next.saved.producer&&
            first.data.getString("seed")==next.data.getString("seed")&&first.data.getInt("pauseMs")==next.data.getInt("pauseMs")&&
            first.rate==next.rate&&first.channels==next.channels&&first.phrases.size==next.phrases.size)
        val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,candidate.id))
        val sha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
        val receipt=NexusIntegratedResults.evolutionReceipt(c,candidate.id,sha,signal)
        val measure=NexusCreatorArtistVoiceUseCore.measure(NexusKnowledgeFiles.binding(row),row.getString("manifestChunk"),receipt,sha)
        val old=runCatching{quality(first,signal)}.getOrNull()
        signal.throwIfCanceled()
        val new=runCatching{quality(next,signal)}.getOrNull()
        signal.throwIfCanceled()
        val supported=measure?.let{it.getLong("observedPhrases")==next.phrases.size.toLong()&&
            it.optBoolean("verifiedPositiveUse")&&!it.optBoolean("diagnosticFailure")}==true
        val accepted=supported&&new!=null&&new.second==0L
        return JSONObject().put("schema",USE).put("baseline",baseline.sha).put("candidate",candidate.sha)
            .put("knowledge",row.getString("sha256")).put("manifest",row.getString("manifestChunk"))
            .put("selected",accepted).put("baselineClipped",old?.second?:JSONObject.NULL)
            .put("candidateClipped",new?.second?:JSONObject.NULL).put("measurement",measure?:JSONObject.NULL)
            .put("identityEstablished",false).put("ownerAccepted",false).put("independentQualityAccepted",false)
    }
}
