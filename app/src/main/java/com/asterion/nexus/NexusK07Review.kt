package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Receipt hashes alone are not equality or semantic reconciliation. The
 * independently enrolled reviewer signs both captures, the exact native
 * stage and resolution ledger. Both source streams must still agree with
 * these actual retained bytes at the instant of native publication. */
internal object NexusK07Review {
    private val p=NexusCorpusProtocol
    private val owners=listOf("Fusion","ImportedKnowledge","NexusRegistry","NexusSourceEvidence")
    internal class Inputs(val binding:JSONObject,val statement:JSONObject,val installed:JSONObject,val legacy:JSONObject)
    internal class Approval(val ready:String,val statement:JSONObject,val proof:JSONObject)
    private fun hash(value:JSONObject,key:String="sha256")=value.getString(key).also{require(p.sha.matches(it))}
    private fun count(value:JSONObject,key:String):Long{
        val n=value.get(key)
        require(n is Long||n is Int)
        return (n as Number).toLong().also{require(it>=0)}
    }
    internal fun binding(g:NexusNativeMigration.Grant,archive:JSONObject,installed:JSONObject):JSONObject{
        val request=p.digest(JSONObject().put("namespace",g.namespace).put("baseline",g.baseline)
            .put("source",g.source).put("header",g.header))
        require(archive.getString("schema")=="nexus-independent-migration-evidence/2"&&
            installed.getString("schema")=="nexus-installed-evidence-capture/1")
        for(receipt in listOf(archive,installed)){
            require(receipt.getString("requestDigest")==request&&receipt.getString("namespace")==g.namespace&&
                receipt.getString("baseline")==g.baseline&&p.uuid.matches(receipt.getString("captureId"))&&
                receipt.get("authorityTransferred")==false)
        }
        val original=archive.getJSONObject("archive")
        val corrections=archive.getJSONObject("corrections")
        val members=g.header.getJSONObject("legacyMembers").length()
        require(p.same(archive.getJSONObject("source"),g.source)&&
            hash(original,"archiveSha256")==g.source.getString("archiveSha256")&&
            archive.get("declaredCanonicalSourceCaptureComplete")==true&&corrections.get("complete")==true&&
            corrections.getJSONArray("missing").length()==0&&
            count(original,"retainedMembers")==members.toLong()-corrections.getJSONArray("members").length()){
            "Review requires every original and separately pinned correction"
        }
        val raw=count(original,"populationRows")
        val additions=count(corrections,"populationRows")
        require(raw==count(archive,"archivePopulationRows")&&additions==count(archive,"correctionPopulationRows"))
        val population=Math.addExact(raw,additions)
        val evidence=installed.getJSONObject("evidence")
        val sources=evidence.getJSONArray("sources")
        val comparison=installed.getJSONObject("fieldComparison")
        val rows=count(evidence,"rows")
        require(rows>0&&population>0&&evidence.get("declaredInstalledScopeCaptured")==true&&
            count(evidence,"missingSourceOrRequiredTableCount")==0L&&
            (0 until sources.length()).map{sources.getJSONObject(it).getString("source")}==owners&&
            comparison.getString("schema")=="nexus-installed-field-comparison/1"&&
            hash(comparison,"sourceSha256")==hash(evidence)){"Capture and verify all four installed sources first"}
        return JSONObject().put("schema","nexus-k07-source-binding/1")
            .put("archiveReceiptSha256",p.digest(archive)).put("installedReceiptSha256",p.digest(installed))
            .put("identityComparisonSha256",hash(archive.getJSONObject("identityComparison").getJSONObject("file")))
            .put("installedContentSha256",hash(evidence)).put("installedComparisonSha256",hash(comparison))
            .put("writerScopeSha256",p.digest(NexusK07WriterBoundary.scope()))
            .put("archiveMemberCount",members).put("rawPopulation",population).put("installedRowCount",rows)
            .put("completeArchiveScope",true).put("completeInstalledScope",true)
            .put("installedSources",JSONArray(owners)).put("discrepancies",count(comparison,"discrepancies"))
    }
    internal fun ready(g:NexusNativeMigration.Grant,status:JSONObject,head:String,binding:JSONObject){
        val pending=status.getJSONObject("pending")
        require(p.sha.matches(head)&&status.getString("revision")==head&&status.getString("namespace")==g.namespace&&
            status.isNull("nativeMigration")&&NexusMigrationFrontier.sourceMatches(status,g.source)&&
            pending.getString("phase")=="ready"&&count(pending,"verified")>0&&
            count(pending,"nextOrdinal")==count(g.source,"entryCount")&&
            count(pending,"legacySourceCount")==count(binding,"archiveMemberCount")&&
            count(pending,"legacyRawRowCount")==count(binding,"rawPopulation")&&
            count(pending,"legacyConsumedRowCount")==count(binding,"rawPopulation")){
            "The reviewed source, native revision or complete population no longer matches"
        }
    }
    internal fun inputs(c:Context,g:NexusNativeMigration.Grant,signal:CancellationSignal,statement:JSONObject):Inputs{
        NexusPhoneBudget.ready(c,signal)
        val archive=requireNotNull(NexusMigrationSourceAudit.latest(c,g,signal)){"Capture exact original evidence first"}
        val installed=requireNotNull(NexusInstalledEvidenceAudit.latest(c,g,signal)){"Capture the installed evidence first"}
        return Inputs(binding(g,archive,installed),statement,installed.getJSONObject("evidence"),
            archive.getJSONObject("installed").getJSONObject("file"))
    }
    fun inspect(c:Context,f:File,g:NexusNativeMigration.Grant,key:Uri,signal:CancellationSignal,
                ready:String,uri:Uri):Approval{
        requireNotNull(NexusNativeWorkingSource.pin(c,f,g.namespace,g.baseline)){"Select the original-bound private K07"}
        val statement=JSONObject(NexusNativeMigration.readText(c,uri,signal))
        val inputs=inputs(c,g,signal,statement)
        val proof=NexusNativeMigration.checkReview(c,f,g,key,signal,ready,inputs)
        return Approval(ready,statement,proof)
    }

    /** Recreate both streams on the same locked handles. No second database
     * connection, no TOCTOU gap between comparison and signed publication. */
    internal fun whileExact(c:Context,freeze:String,signal:CancellationSignal,inputs:Inputs,publish:()->Unit){
        val ledger=NexusInstalledEvidenceAudit.Ledger()
        val md=MessageDigest.getInstance("SHA-256")
        var rows=0L;var bytes=0L;var nextCheck=0L
        NexusLegacyKnowledgeSource.whileWritersFrozen(c,freeze,{
            signal.throwIfCanceled()
            val now=android.os.SystemClock.elapsedRealtime()
            if(now>=nextCheck){NexusPhoneBudget.ready(c,signal);nextCheck=now+2000}
        },ledger::accept,{record->
            val raw=p.utf8(p.canonical(record)+"\n")
            rows=Math.addExact(rows,1L);bytes=Math.addExact(bytes,raw.size.toLong());md.update(raw)
        }){
            val canonical=JSONObject().put("rows",rows).put("bytes",bytes).put("sha256",p.hex(md.digest()))
            require(p.same(inputs.legacy,canonical)&&p.same(inputs.installed,ledger.finish())){
                "The installed evidence changed. Keep K07 unactivated, release the unfinished freeze and repeat the review."
            }
            NexusPhoneBudget.ready(c,signal)
            publish()
        }
    }
}
