package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** Private corrective voice choice; never replace or edit the prior signed
 * K05. Activation is an exact project voice pointer backed by the actual
 * common held-out comparison, not a second canonical identity. */
internal object NexusOriginalVoiceRepair {
    private val p=NexusCorpusProtocol
    private fun pointer(c:Context,definition:JSONObject):AtomicFile{
        NexusOriginalArtistVoice.validateIdentity(definition)
        val root=File(c.noBackupFilesDir.canonicalFile,"nexus-original-voice-qualification")
        require(root.canonicalFile==root&&(root.isDirectory||root.mkdirs()||root.isDirectory))
        val file=File(root,definition.getString("identity")+".signed")
        require(file.canonicalFile==file);return AtomicFile(file)
    }
    private fun exact(row:JSONObject)=JSONObject().put("namespace",row.getString("namespace")).put("revision",row.getString("revision"))
        .put("sha256",row.getString("sha256")).put("manifest",row.getString("manifestChunk"))
    private fun resolve(c:Context,pin:JSONObject):JSONObject{
        val row=NexusKnowledgeFiles.resolve(c,pin.getString("namespace"),pin.getString("sha256"))
        require(p.same(exact(row),pin));return row
    }
    fun active(c:Context,definition:JSONObject,signal:CancellationSignal):JSONObject?{
        val value=NexusPhoneReview.load(pointer(c,definition))?:return null
        require(value.getString("schema")=="nexus.original-voice-qualified-repair/1"&&
            p.same(value.getJSONObject("definition"),definition)&&value.getJSONObject("comparison").getBoolean("selected")&&
            !value.getBoolean("independentIdentityAccepted"))
        val prior=resolve(c,value.getJSONObject("incumbent"))
        val selected=try{
            val row=resolve(c,value.getJSONObject("candidate"))
            val proof=row.getJSONObject("originalArtistIdentity");val lineage=proof.getJSONObject("correctiveLineage")
            require(NexusOriginalVoiceRepairComparison.validLineage(lineage)&&lineage.getString("sha256")==prior.getString("sha256")&&
                value.getString("proofDigest")==p.digest(proof))
            NexusOriginalArtistVoice.selection(c,definition,row,signal)
        }catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled();null}
        return selected?:NexusOriginalArtistVoice.selection(c,definition,prior,signal)
    }
    /** Exact already activated native downstream improvement for scene retry.
     * An independently unavailable prior/candidate remains unproven. */
    fun qualifiedTransition(c:Context,old:JSONObject,next:JSONObject,signal:CancellationSignal):String?{
        val definition=old.getJSONObject("definition")
        require(p.same(definition,next.getJSONObject("definition")))
        val value=NexusPhoneReview.load(pointer(c,definition))?:return null
        val before=value.getJSONObject("incumbent");val after=value.getJSONObject("candidate")
        if(before.getString("sha256")!=old.getString("sha256")||before.getString("manifest")!=old.getString("manifest")||
            after.getString("sha256")!=next.getString("sha256")||after.getString("manifest")!=next.getString("manifest"))return null
        val selected=active(c,definition,signal)?:return null
        if(!p.same(exact(selected),after))return null
        // The global project choice is checked again after the exact native
        // reopen so concurrent change cannot qualify stale provenance.
        if(NexusPhoneReview.load(pointer(c,definition))?.let{p.same(it,value)}!=true)return null
        return p.digest(value.getJSONObject("comparison"))
    }
    fun compare(c:Context,prior:NexusIntegratedResults.Saved,next:NexusIntegratedResults.Saved,
                priorRow:JSONObject,nextRow:JSONObject,literal:String,initiative:String,
                candidateDecision:JSONObject,signal:CancellationSignal):JSONObject{
        val a=NexusVoiceRetake.inspect(c,prior,signal);val b=NexusVoiceRetake.inspect(c,next,signal)
        require(a.saved.project==b.saved.project&&a.saved.producer==b.saved.producer&&a.saved.revision==b.saved.revision&&a.rate==b.rate&&a.channels==b.channels)
        require(listOf(a,b).all{NexusVoiceAutoJoins.sourceMatches(it.data,literal)&&it.data.getString("originalInitiative")==initiative})
        require(a.data.getString("scriptDigest")==b.data.getString("scriptDigest"))
        require(a.data.getString("seed")==b.data.getString("seed")&&a.data.getInt("pauseMs")==b.data.getInt("pauseMs"))
        fun uses(t:NexusVoiceRetake.Take,row:JSONObject):Boolean{
            val k=t.data.getJSONArray("knowledge")
            return k.length()==1&&listOf("namespace","revision","sha256","manifestChunk").all{k.getJSONObject(0).opt(it)==row.opt(it)}
        }
        require(uses(a,priorRow)&&uses(b,nextRow))
        for(row in listOf(priorRow,nextRow)){
            val sources=row.getJSONObject("originalArtistIdentity").getJSONArray("sources")
            require((0 until sources.length()).none{sources.getJSONObject(it).getString("literalSha256")==literal})
        }
        fun phrases(t:NexusVoiceRetake.Take)=t.phrases.map{phrase->
            val actual=NexusOriginalVoiceCorrection.measure(t.wave,Math.addExact(phrase.offset,3L*t.channels*phrase.pause),
                phrase.frames.toLong(),t.channels,signal::throwIfCanceled)
            val articulation=phrase.row.optJSONObject("articulationFit")
            if(articulation!=null)require(articulation.getString("wavSha256")==phrase.row.getString("wavSha256"))
            NexusOriginalVoiceRepairComparison.Phrase(phrase.pause,phrase.frames,actual.nonzero,actual.clipped,articulation)
        }
        fun receipt(saved:NexusIntegratedResults.Saved):String{
            val bytes=checkNotNull(NexusIntegratedResults.observationReceipt(c,saved.id))
            return p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
        }
        return NexusOriginalVoiceRepairComparison.compare(phrases(a),phrases(b),
            candidateDecision.optBoolean("selected")&&candidateDecision.optString("candidate")==next.sha)
            .put("literal",literal).put("initiative",initiative).put("incumbentOutput",prior.sha).put("candidateOutput",next.sha)
            .put("incumbentReceipt",receipt(prior)).put("candidateReceipt",receipt(next))
            .put("incumbent",exact(priorRow)).put("candidate",exact(nextRow))
    }
    @Synchronized fun select(c:Context,definition:JSONObject,incumbent:JSONObject,candidate:JSONObject,comparison:JSONObject,signal:CancellationSignal):Boolean{
        if(!comparison.optBoolean("selected"))return false
        val proof=candidate.getJSONObject("originalArtistIdentity");val lineage=proof.getJSONObject("correctiveLineage")
        require(NexusOriginalVoiceRepairComparison.validLineage(lineage)&&lineage.getString("sha256")==incumbent.getString("sha256")&&
            p.same(comparison.getJSONObject("incumbent"),exact(incumbent))&&p.same(comparison.getJSONObject("candidate"),exact(candidate)))
        require(NexusOriginalArtistVoice.selection(c,definition,incumbent,signal)!=null&&NexusOriginalArtistVoice.selection(c,definition,candidate,signal)!=null&&
            NexusCreatorDownstreamFeedback.exactVoiceRepairTrigger(c,NexusKnowledgeFiles.binding(incumbent),lineage))
        val file=pointer(c,definition);val previous=NexusPhoneReview.load(file)
        if(previous!=null){
            require(p.same(previous.getJSONObject("definition"),definition))
            if(p.same(previous.getJSONObject("candidate"),exact(candidate)))return p.same(previous.getJSONObject("comparison"),comparison)
            if(!p.same(previous.getJSONObject("candidate"),exact(incumbent)))return false
        }
        signal.throwIfCanceled()
        val chosen=JSONObject().put("schema","nexus.original-voice-qualified-repair/1").put("definition",definition)
            .put("incumbent",exact(incumbent)).put("candidate",exact(candidate)).put("proofDigest",p.digest(proof))
            .put("comparison",comparison).put("independentIdentityAccepted",false)
        NexusPhoneReview.save(file,chosen)
        return true
    }
}
