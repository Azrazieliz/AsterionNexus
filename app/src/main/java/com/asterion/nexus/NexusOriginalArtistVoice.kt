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
    fun validateIdentity(value:JSONObject){
        val project=value.getString("project");val root=value.getString("rootWork")
        require(value.getString("schema")==SCHEMA&&p.uuid.matches(project)&&p.uuid.matches(root)&&
            value.getString("identity")==p.digest("nexus.original-voice/$project/$root")&&
            value.getString("name").isNotBlank()&&value.get("externalPerformer")==false&&
            value.get("ownerAccepted")==false&&value.get("independentIdentityAccepted")==false)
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
            record.optString("scriptDigest")==scriptSha&&record.optString("waveSha256")==outputSha&&
            record.optJSONArray("knowledge")?.length()==0&&!record.has("ownedVocalArticulation")&&
            !record.has("originalSingingPlanDigest")&&!record.has("nativeRetakeSources")&&!record.has("listeningReference")&&
            !record.has("signedTask")&&!record.has("measuredProduction")

    fun observation(c:Context,definition:JSONObject,work:String,scriptSha:String,source:JSONObject,signal:CancellationSignal):JSONObject{
        validateIdentity(definition)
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
            .put("actualFrames",take.frames).put("independentIdentityAccepted",false).put("ownerAccepted",false)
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
    internal fun cohort(definition:JSONObject,observations:List<JSONObject>):List<JSONObject>{
        validateIdentity(definition)
        val rows=observations.filter{row->row.optString("schema")==SOURCE&&
            row.optJSONObject("definition")?.let{p.same(it,definition)}==true&&
            row.opt("ownerAccepted")==false&&row.opt("independentIdentityAccepted")==false&&
            p.uuid.matches(row.optString("work"))&&p.sha.matches(row.optString("literalSha256"))&&
            p.sha.matches(row.optString("route"))&&p.sha.matches(row.optString("receiptSha256"))&&
            p.sha.matches(row.optString("pcmChain"))&&row.optLong("actualFrames")>0&&row.optInt("phraseCount")>0&&
            row.optJSONObject("source")?.optString("profile")=="E06"&&p.sha.matches(row.optJSONObject("source")?.optString("sha").orEmpty())}
        return rows.groupBy{it.getString("route")}.values.map{group->
            val works=hashSetOf<String>();val literals=hashSetOf<String>();val audio=hashSetOf<String>()
            group.filter{row->
                val work=row.getString("work");val literal=row.getString("literalSha256");val sha=row.getJSONObject("source").getString("sha")
                if(work in works||literal in literals||sha in audio)false else{works.add(work);literals.add(literal);audio.add(sha);true}
            }.take(3)
        }.firstOrNull{it.size==3}?:emptyList()
    }
    fun proof(definition:JSONObject,rows:List<JSONObject>):JSONObject{
        require(rows.size==3&&cohort(definition,rows).size==3)
        return JSONObject().put("schema","nexus.authored-original-artist-reference/1").put("definition",definition)
            .put("sources",JSONArray(rows.map{p.copy(it)})).put("ownerAccepted",false)
            .put("independentIdentityAccepted",false).put("externalPerformer",false)
    }
    fun validateProof(value:JSONObject){
        require(value.getString("schema")=="nexus.authored-original-artist-reference/1"&&value.get("ownerAccepted")==false&&
            value.get("independentIdentityAccepted")==false&&value.get("externalPerformer")==false)
        val rows=value.getJSONArray("sources")
        require(rows.length()==3&&cohort(value.getJSONObject("definition"),(0 until rows.length()).map(rows::getJSONObject)).size==3)
    }
    /** Reopen exact selected outputs before constructing and at every
     * materialization custody fence. The source callback binds to current
     * finished work, not arbitrary generated-content locators. */
    fun construct(c:Context,creator:NexusPrivateReviewSource.Binding,definition:JSONObject,rows:List<JSONObject>,signal:CancellationSignal,recheck:()->Unit):JSONObject{
        val proof=proof(definition,rows);val project=definition.getString("project")
        fun current(){
            recheck();signal.throwIfCanceled()
            for(row in rows)saved(c,row.getJSONObject("source"))
        }
        current()
        for(row in rows)require(p.same(row,observation(c,definition,row.getString("work"),
            row.getString("literalSha256"),row.getJSONObject("source"),signal)))
        val selected=rows.map{row->saved(c,row.getJSONObject("source"))}
        val originals=selected.map{NexusIntegratedResults.uri(c,it)}
        val row=NexusDirectReferenceCreator.run(c,"K05",definition.getString("name"),
            "Build the private authored original project voice from these three exact independently produced original monologues. No external artist, independently proven identity, recording reproduction or personal judgement is claimed. "+p.canonical(proof),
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
    /** Accept only an actually measured conditioned candidate. The same
     * literal ordinary baseline remains usable, and a failed envelope or
     * actual PCM regression can never supersede it. This is measured acoustic
     * use, not independent speaker similarity or artistic acceptance. */
    fun compare(c:Context,row:JSONObject,baseline:NexusIntegratedResults.Saved,candidate:NexusIntegratedResults.Saved,
                scriptSha:String,initiative:String,signal:CancellationSignal):JSONObject{
        val first=NexusVoiceRetake.inspect(c,baseline,signal);val next=NexusVoiceRetake.inspect(c,candidate,signal)
        require(first.data.getString("scriptDigest")==scriptSha&&next.data.getString("scriptDigest")==scriptSha&&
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
