package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusK07ReviewTest {
    private val p=NexusCorpusProtocol
    private val sha="a".repeat(64)
    private fun grant()=JSONObject().put("namespace","owner").put("baseline",sha)
        .put("trust",JSONObject().put("trustedKeys",JSONObject().put("owner",JSONArray().put(sha))
            .put("reviewer",JSONArray().put("b".repeat(64)))))
        .put("source",JSONObject().put("archiveSha256",sha).put("headerDigest",sha).put("projectionChain",sha)
            .put("entryCount",4).put("completeEnumeration",true).put("contract","asterion.fusion-legacy-json/1"))
        .put("header",JSONObject().put("legacyMembers",JSONObject().put("one",JSONObject()).put("two",JSONObject())))
        .put("maximumArchiveBytes",1000)
    @Test fun onlyEnrolledNonPublisherReviewerMayBeSelected(){
        assertNull(NexusNativeMigration.parse(grant().toString()).reviewAuthority)
        for(bad in listOf("owner","unknown",JSONObject.NULL))assertTrue(runCatching{
            NexusNativeMigration.parse(grant().put("reviewAuthority",bad).toString())
        }.isFailure)
        assertEquals("reviewer",NexusNativeMigration.parse(grant().put("reviewAuthority","reviewer").toString()).reviewAuthority)
        assertTrue(runCatching{NexusNativeMigration.parse(grant().put("activationGrant",true).toString())}.isFailure)
    }
    @Test fun bothLineagesAndTheFullSignedPopulationAreNecessary(){
        val g=NexusNativeMigration.parse(grant().toString())
        val request=p.digest(JSONObject().put("namespace",g.namespace).put("baseline",sha).put("source",g.source).put("header",g.header))
        fun capture(schema:String)=JSONObject().put("schema",schema).put("requestDigest",request)
            .put("namespace",g.namespace).put("baseline",sha).put("authorityTransferred",false)
            .put("captureId","11111111-2222-3333-4444-555555555555")
        val archive=capture("nexus-independent-migration-evidence/2").put("source",g.source)
            .put("archive",JSONObject().put("archiveSha256",sha).put("populationRows",5).put("retainedMembers",1))
            .put("corrections",JSONObject().put("members",JSONArray().put(JSONObject())).put("missing",JSONArray())
                .put("complete",true).put("populationRows",2))
            .put("archivePopulationRows",5).put("correctionPopulationRows",2)
            .put("identityComparison",JSONObject().put("file",JSONObject().put("sha256",sha)))
            .put("declaredCanonicalSourceCaptureComplete",true)
        val owners=listOf("Fusion","ImportedKnowledge","NexusRegistry","NexusSourceEvidence")
        val installed=capture("nexus-installed-evidence-capture/1")
            .put("evidence",JSONObject().put("rows",190).put("sha256",sha)
                .put("missingSourceOrRequiredTableCount",0).put("declaredInstalledScopeCaptured",true)
                .put("sources",JSONArray(owners.map{JSONObject().put("source",it)})))
            .put("fieldComparison",JSONObject().put("schema","nexus-installed-field-comparison/1")
                .put("sourceSha256",sha).put("sha256",sha).put("discrepancies",6))
        val bound=NexusK07Review.binding(g,archive,installed)
        assertEquals(6L,bound.getLong("discrepancies"))
        val stage=JSONObject().put("namespace",g.namespace).put("revision",sha)
            .put("pending",JSONObject().put("source",g.source).put("phase","ready").put("verified",1)
                .put("nextOrdinal",4).put("legacySourceCount",2).put("legacyRawRowCount",7).put("legacyConsumedRowCount",7))
        NexusK07Review.ready(g,stage,sha,bound)
        stage.getJSONObject("pending").put("legacyConsumedRowCount",6)
        assertTrue(runCatching{NexusK07Review.ready(g,stage,sha,bound)}.isFailure)
        installed.getJSONObject("fieldComparison").put("sourceSha256","f".repeat(64))
        assertTrue(runCatching{NexusK07Review.binding(g,archive,installed)}.isFailure)
        installed.getJSONObject("fieldComparison").put("sourceSha256",sha)
        archive.getJSONObject("corrections").getJSONArray("missing").put("original")
        assertTrue(runCatching{NexusK07Review.binding(g,archive,installed)}.isFailure)
    }
    @Test fun exactWriterProtectionCoversAllCanonicalMutationsButNotRatings(){
        for((source,tables) in NexusLegacyKnowledgeSource.canonicalWriters){
            val sql=NexusK07WriterBoundary.definitions(source,sha)
            assertEquals(tables.size*3,sql.size)
            for(table in tables)for(verb in listOf("UPDATE","INSERT","DELETE")){
                assertTrue(sql.values.single{it.contains("AFTER $verb ON \"$table\"")}.contains(sha))
            }
            assertFalse(tables.any{it=="file_ratings"||it=="images"||it=="fusion_review_decisions"})
        }
        assertTrue(runCatching{NexusK07WriterBoundary.definitions("Fusion","unbound")}.isFailure)
    }
    @Test fun anInterruptedFreezeNeverReopensAnActivatedOrChangedStage(){
        val g=NexusNativeMigration.parse(grant().put("reviewAuthority","reviewer").toString())
        val saved=JSONObject().put("phase","preparing").put("ready",sha).put("freeze","f".repeat(64)).put("review",sha)
        val ready=JSONObject().put("revision",sha).put("pending",JSONObject().put("phase","ready").put("source",g.source))
        assertTrue(NexusK07Transfer.canRelease(saved,ready,g.source))
        assertFalse(NexusK07Transfer.canRelease(saved,p.copy(ready).put("nativeMigration",JSONObject()),g.source))
        assertFalse(NexusK07Transfer.canRelease(saved,p.copy(ready).put("revision","c".repeat(64)),g.source))
        assertFalse(NexusK07Transfer.canRelease(p.copy(saved).put("phase","local-k07"),ready,g.source))
        val active=JSONObject().put("mode","local-k07").put("legacyWritesEnabled",false).put("source",g.source)
            .put("preMigrationRevision",sha).put("activationParent",sha).put("freezeReceipt","f".repeat(64))
            .put("installedReview",JSONObject().put("schema","asterion.k07-verified-transfer/1")
                .put("issuer","reviewer").put("reviewDigest",sha).put("readyRevision",sha).put("freezeReceipt","f".repeat(64)))
        val status=JSONObject().put("revision","d".repeat(64)).put("namespace",g.namespace).put("nativeMigration",active)
        assertEquals("local-k07",NexusK07Transfer.matched(saved,status,g))
        assertTrue(runCatching{NexusK07Transfer.matched(p.copy(saved).put("review","c".repeat(64)),status,g)}.isFailure)
        val rollback=JSONObject().put("mode","rollback-read-only").put("activation",active).put("legacyWritesEnabled",false)
            .put("localWritesEnabled",false).put("activatedRevision","d".repeat(64)).put("restoredFromRevision",sha)
        saved.put("activatedRevision","d".repeat(64))
        status.put("nativeMigration",rollback).put("revision","e".repeat(64))
        assertEquals("rollback-read-only",NexusK07Transfer.matched(saved,status,g))
        val proof=NexusK07Recovery.binding(status)
            .put("schema","asterion.k07-recovery-preflight/1").put("reconciliationReceipt","1".repeat(64))
            .put("authorityTransferred",false).put("recoveryAuthorized",false)
        assertEquals("reactivate",proof.getString("operation"))
        NexusK07Recovery.verifyProof(g,status,proof)
        for(field in listOf("issuer","revision","retainedRevision","recoveryReceipt","freezeReceipt","operation"))
            assertTrue(runCatching{NexusK07Recovery.verifyProof(g,status,p.copy(proof).put(field,"0".repeat(64)))}.isFailure)
        assertTrue(runCatching{NexusK07Recovery.verifyProof(g,status,p.copy(proof).put("authorityTransferred",true))}.isFailure)
        val pause=p.copy(active).put("mode","recovery-read-only").put("recovery",JSONObject()
            .put("receipt","6".repeat(64)).put("frozenFromRevision","7".repeat(64)))
        val stopped=p.copy(status).put("nativeMigration",pause)
        assertEquals("recovery-read-only",NexusK07Transfer.matched(saved,stopped,g))
        assertEquals("resume-native",NexusK07Recovery.binding(stopped).getString("operation"))
        assertTrue(runCatching{NexusK07Recovery.verifyProof(g,stopped,proof)}.isFailure)
        assertTrue(runCatching{NexusK07Transfer.matched(saved,p.copy(stopped).put("nativeMigration",p.copy(pause).put("recovery",JSONObject())),g)}.isFailure)
        rollback.put("localWritesEnabled",true)
        assertTrue(runCatching{NexusK07Transfer.matched(saved,status,g)}.isFailure)
    }
}
