package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/**
 * Retains the separately fitted native subject-localization specialist for
 * one exact accepted Artwork serving edition. This is optional candidate
 * guidance, not a Character assertion, authored scene layout, production
 * promotion or content decision. Native rechecks the current codec and
 * acquisition digests before making a prediction.
 */
internal object NexusArtworkSubjectLocalization {
    private val p=NexusCorpusProtocol
    const val POLICY="exact-original-query-localizer/1"
    private const val ARTIFACT="asterion.artwork-identity-localizer-acquisition/1"
    const val TRANSFER="asterion.artwork-identity-localizer-transfer/1"
    const val TRANSFER_POLICY="exact-original-held-identity-localizer/1"
    private const val RECEIPT="nexus.artwork-subject-localizer/1"
    private fun base(c:Context,pin:NexusPrivateReviewSource.Binding)=File(c.noBackupFilesDir.canonicalFile,
        "nexus-artwork-subject-localizer/"+pin.sha).also{
        require(pin.kind=="integrated"&&pin.profile in setOf("E01","E02")&&p.sha.matches(pin.sha)&&it.canonicalFile==it)
    }
    private fun file(c:Context,pin:NexusPrivateReviewSource.Binding,digest:String):AtomicFile{
        require(p.sha.matches(digest))
        return AtomicFile(File(base(c,pin),"$digest.signed"))
    }
    private fun head(c:Context,pin:NexusPrivateReviewSource.Binding,transfer:Boolean=false)=AtomicFile(File(base(c,pin),if(transfer)"transfer-current.signed" else "current.signed"))
    private fun producer(pin:NexusPrivateReviewSource.Binding)=JSONObject().put("profile",pin.profile).put("namespace",pin.namespace)
        .put("revision",pin.revision).put("sha256",pin.sha).put("bytes",pin.bytes)
    internal fun partitions(artifact:JSONObject):List<Set<String>>{
        val rows=artifact.getJSONArray("sourcePartitions")
        val transfer=artifact.getString("schema")==TRANSFER
        val roles=if(transfer)listOf("construction","construction","development","development","sealed","sealed")
            else listOf("construction","construction","development","sealed")
        require(rows.length()==roles.size)
        return (0 until rows.length()).map{i->
            val row=rows.getJSONObject(i);require(row.getString("partition")==roles[i])
            val originals=row.getJSONArray("originals")
            (0 until originals.length()).map{originals.getString(it).also{sha->require(p.sha.matches(sha))}}.toSet()
                .also{require(it.isNotEmpty()&&it.size==originals.length())}
        }
    }
    private fun eligible(artifact:JSONObject):Boolean{
        val transfer=artifact.getString("schema")==TRANSFER
        require(artifact.getString("schema") in setOf(ARTIFACT,TRANSFER)&&!artifact.getBoolean("claimsCanonicalTruth")&&!artifact.getBoolean("qualityAccepted")&&
            p.sha.matches(artifact.getString("codec"))&&p.sha.matches(artifact.getString("digest")))
        val report=artifact.getJSONObject("sealedReview")
        require(report.getString("schema")=="asterion.artwork-identity-localizer-sealed-review/1"&&!report.getBoolean("accepted")&&
            !report.getBoolean("claimsCanonicalTruth")&&!report.getBoolean("backgroundAccuracyEstablished")&&
            p.sha.matches(report.getString("headSha256"))&&p.sha.matches(report.getString("calibrationSha256")))
        val observed=report.getLong("reviewedSelectedCells");val correct=report.getLong("correctAssignments")
        val wrong=report.getLong("wrongIdentityAssignments");val unresolved=report.getLong("unresolvedSelectedCells")
        val other=report.getLong("reviewedOtherIdentityCells");val falseOther=report.getLong("falseOtherIdentityAssignments")
        require(listOf(observed,correct,wrong,unresolved,other,falseOther).all{it>=0}&&
            Math.addExact(Math.addExact(correct,wrong),unresolved)==observed&&falseOther<=other)
        if(transfer){
            fun identities(a:org.json.JSONArray)=(0 until a.length()).map(a::getString).toSet().also{require(it.size==a.length()&&it.none(String::isBlank))}
            val novel=identities(artifact.getJSONArray("sealedQueryIdentities"));val dev=identities(artifact.getJSONArray("developmentQueryIdentities"))
            require(novel.size>=2&&novel.size==artifact.getInt("queryCount")&&dev.size==novel.size&&novel.intersect(dev).isEmpty())
            val parts=artifact.getJSONArray("sourcePartitions");require(parts.length()==6)
            val all=mutableSetOf<String>()
            for(i in 0 until 6 step 2){
                val cohort=identities(parts.getJSONObject(i).getJSONArray("identities"))+identities(parts.getJSONObject(i+1).getJSONArray("identities"))
                require(cohort.intersect(all).isEmpty());all.addAll(cohort)
            }
            require(all==identities(artifact.getJSONArray("excludedIdentities"))&&
                novel.all{report.getJSONObject("identityCoverage").getJSONArray(it).getLong(1)>0})
        }
        // Positive independently measured evidence with no observed false
        // assignments enables a *tentative alternate*, never quality approval.
        return correct>0&&other>0&&wrong==0L&&falseOther==0L
    }
    /** Called only on the actual native fit/calibration/sealed artifact from
     * the retained accepted codec course. Independently recheck source
     * relationships before persisting the operator-authenticated receipt. */
    data class Wire(val artifact:JSONObject,val raw:String)
    @Synchronized fun retain(c:Context,pin:NexusPrivateReviewSource.Binding,actualNativeArtifact:String,s:CancellationSignal):String?{
        val artifact=JSONObject(actualNativeArtifact)
        if(!eligible(artifact))return null
        require(NexusIntegratedExecutables.acceptedCorpusHead(c,pin.profile)==pin)
        val split=partitions(artifact)
        val transfer=artifact.getString("schema")==TRANSFER
        val audit=if(transfer)NexusCorpusPartition.auditLocalizerTransfer(c,split,s) else NexusCorpusPartition.auditLocalizer(c,split,s)
        val digest=artifact.getString("digest")
        val body=JSONObject().put("schema",RECEIPT).put("producer",producer(pin)).put("artifactJson",actualNativeArtifact)
            .put("artifactSha256",p.digest(actualNativeArtifact)).put("partitionAudit",audit).put("tentativeGuidanceOnly",true)
            .put("productionQualityAccepted",false)
        s.throwIfCanceled()
        require(NexusIntegratedExecutables.acceptedCorpusHead(c,pin.profile)==pin)
        val dir=base(c,pin)
        require(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        val bytes=p.utf8(p.canonical(body)).size.toLong()
        if(NexusPhoneBudget.spendable(dir)<bytes*2L)throw NexusResidentBudget.MemoryPressure()
        val incumbent=selection(c,pin,transfer)
        if(incumbent!=null&&incumbent!=digest){
            // Compare only on the same exact independent sealed cohort:
            // do not promote a new head merely because it saw easier cases.
            val old=read(c,pin,incumbent).artifact.getJSONObject("sealedReview")
            val next=artifact.getJSONObject("sealedReview")
            if(p.canonical(old.getJSONArray("originals"))!=p.canonical(next.getJSONArray("originals"))||
                old.getLong("reviewedSelectedCells")!=next.getLong("reviewedSelectedCells")||
                old.getLong("reviewedOtherIdentityCells")!=next.getLong("reviewedOtherIdentityCells")||
                next.getLong("correctAssignments")<=old.getLong("correctAssignments"))return null
        }
        NexusPhoneReview.save(file(c,pin,digest),body)
        NexusPhoneReview.save(head(c,pin,transfer),JSONObject().put("schema",RECEIPT).put("producer",producer(pin)).put("digest",digest))
        return digest
    }
    fun selection(c:Context,pin:NexusPrivateReviewSource.Binding,transfer:Boolean=false):String?{
        if(pin.kind!="integrated"||pin.profile !in setOf("E01","E02"))return null
        val row=NexusPhoneReview.load(head(c,pin,transfer))?:return null
        require(row.getString("schema")==RECEIPT&&p.same(row.getJSONObject("producer"),producer(pin)))
        return row.getString("digest").also{read(c,pin,it)}
    }
    /** Prefer independently qualified closed guidance for covered IDs.
     * Whole-identity transfer is a separate certificate, never substitutes
     * an incomparable empirical result for the retained closed edition. */
    fun forCharacters(c:Context,pin:NexusPrivateReviewSource.Binding,ids:Set<String>):String?{
        if(ids.size<2)return null
        val closed=selection(c,pin)
        if(closed!=null){
            val q=read(c,pin,closed).artifact.getJSONArray("queries")
            val established=(0 until q.length()).map{q.getJSONObject(it).getString("identity")}.toSet()
            if(established.containsAll(ids))return closed
        }
        val open=selection(c,pin,true)?:return null
        val a=read(c,pin,open).artifact;val excluded=a.getJSONArray("excludedIdentities")
        return open.takeIf{a.getInt("queryCount")==ids.size&&(0 until excluded.length()).none{excluded.getString(it) in ids}}
    }
    fun read(c:Context,pin:NexusPrivateReviewSource.Binding,digest:String):Wire{
        val row=checkNotNull(NexusPhoneReview.load(file(c,pin,digest))){"The exact retained subject localization specialist is unavailable"}
        require(row.getString("schema")==RECEIPT&&p.same(row.getJSONObject("producer"),producer(pin))&&row.getBoolean("tentativeGuidanceOnly")&&
            !row.getBoolean("productionQualityAccepted"))
        val raw=row.getString("artifactJson")
        val artifact=JSONObject(raw)
        require(artifact.getString("digest")==digest&&p.digest(raw)==row.getString("artifactSha256")&&eligible(artifact))
        val audit=row.getJSONObject("partitionAudit")
        require(audit.getString("schema")=="nexus.artwork-localizer-source-partitions/1"&&audit.getBoolean("complete")&&!audit.getBoolean("labelsExposed")&&
            p.sha.matches(audit.getString("auditSha256")))
        val manifest=p.copy(audit).apply{remove("auditSha256");remove("complete");remove("labelsExposed")}
        require(p.digest(manifest)==audit.getString("auditSha256"))
        val groups=audit.getJSONArray("partitions")
        require(groups.length()==partitions(artifact).size&&partitions(artifact)==(0 until groups.length()).map{i->
            val a=groups.getJSONObject(i).getJSONArray("originals");(0 until a.length()).map{a.getString(it)}.toSet()
        })
        return Wire(artifact,raw)
    }
}
