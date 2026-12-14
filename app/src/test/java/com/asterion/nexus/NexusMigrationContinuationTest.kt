package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusMigrationContinuationTest{
    private val source=JSONObject().put("entryCount",8).put("contract","asterion.fusion-legacy-json/1")
    private fun stage(phase:String,verified:Long,revision:String,projected:Long=8,raw:Long=13,consumed:Long=13,activated:Boolean=false)=
        JSONObject().put("namespace","owner:k07").put("revision",revision.repeat(64))
            .put("nativeMigration",if(activated)JSONObject() else JSONObject.NULL)
            .put("pending",JSONObject().put("source",source).put("phase",phase).put("verified",verified)
                .put("nextOrdinal",projected).put("legacySourceCount",2).put("legacyRawRowCount",raw).put("legacyConsumedRowCount",consumed))
    @Test fun workingBaselineRequiresIndependentAuthorityAndExactReadOnlyHead(){
        val revision="a".repeat(64)
        val capability=JSONObject().put("profile","K07").put("namespace","owner:k07")
            .put("revision",revision).put("authority","Authorized").put("edit",false)
        NexusNativeMigration.requireBaseline(capability,"K07","owner:k07",revision)
        for((field,value) in listOf("profile" to "E09","namespace" to "other",
            "revision" to "b".repeat(64),"authority" to "Untrusted","edit" to true)){
            val wrong=JSONObject(capability.toString()).put(field,value)
            assertTrue(runCatching{NexusNativeMigration.requireBaseline(wrong,"K07","owner:k07",revision)}.isFailure)
        }
    }
    @Test fun indexScratchRespectsBothOwnerAndLiveHeapRoom(){
        val mib=1024L*1024L
        assertEquals(2*mib,NexusNativeMigration.archiveIndexBytes(8*mib,128*mib))
        assertEquals(3*mib,NexusNativeMigration.archiveIndexBytes(128*mib,12*mib))
        assertTrue(runCatching{NexusNativeMigration.archiveIndexBytes(128*mib,4096)}.isFailure)
    }
    @Test fun noVerificationBeforeCompleteExactPopulation(){
        assertFalse(NexusMigrationFrontier.canVerify(stage("receiving",0,"a",projected=7),source,2))
        assertFalse(NexusMigrationFrontier.canVerify(stage("receiving",0,"a",consumed=12),source,2))
        assertFalse(NexusMigrationFrontier.canVerify(stage("receiving",0,"a",activated=true),source,2))
        assertTrue(NexusMigrationFrontier.canVerify(stage("receiving",0,"a"),source,2))
        assertFalse(NexusMigrationFrontier.canVerify(stage("ready",8,"a"),source,2))
    }
    @Test fun signedProgressAndTerminalBoundary(){
        val prior=stage("verifying",4,"a")
        NexusMigrationFrontier.verificationStep(prior,stage("verifying",6,"b"),source,2,"b".repeat(64))
        NexusMigrationFrontier.verificationStep(prior,stage("ready",4,"c"),source,2,"c".repeat(64))
        for(bad in listOf(stage("verifying",4,"b"),stage("verifying",3,"b"),stage("ready",8,"b",activated=true),
            stage("ready",8,"a"),stage("ready",8,"b",raw=14,consumed=14))){
            assertTrue(runCatching{NexusMigrationFrontier.verificationStep(prior,bad,source,2,bad.getString("revision"))}.isFailure)
        }
    }
}
