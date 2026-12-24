package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusLibraryPreparedTrainingTest{
    private val source=NexusCorpusConsent.Scope("12345678-4321-1234-5432-123456789012","fixture","a".repeat(64),
        "terabox","11111111-2222-3333-4444-555555555555","/",listOf("library_read"),true,Long.MAX_VALUE,true,"account-link-1")
    private val capture=NexusCorpusInventory.CapturePin("observed",7,11)
    private val catalogue=NexusLibraryInventory.PreparedObservation("inventory","key",listOf("image/*"),capture)
    private val binding=NexusLibraryPreparedTraining.capture(source,catalogue)
    private fun draft()=JSONObject().put("schema","nexus.library-prepared-native-training/1").put("kind","acquisition")
        .put("id","c".repeat(64)).put("family","d".repeat(64)).put("libraryBinding",binding.json())

    @Test fun eachImplementedExecutableCanMaterializeItsOwnOriginalTrainingCandidate(){
        for(profile in listOf("E01","E02","E03","E04","E05")){
            assertTrue(NexusLibraryPreparedTraining.supportsPrivateMaterialization(profile,"original"))
            assertFalse(NexusLibraryPreparedTraining.supportsPrivateMaterialization(profile,"other"))
        }
        // A later derivative must implement materialization before it can
        // claim this same capability. No unimplemented route inherits it.
        for(profile in listOf("E06","E07","E08","E09"))
            assertFalse(NexusLibraryPreparedTraining.supportsPrivateMaterialization(profile,"original"))
    }

    @Test fun linkedCloudAccountsUseTheSameOneClickImageStudio(){
        assertFalse(NexusExecutableTraining.useCloudIntake("E01","linked"))
        assertFalse(NexusExecutableTraining.useCloudIntake("E02","linked"))
        assertTrue(NexusExecutableTraining.useCloudIntake("E03","linked"))
        assertTrue(NexusExecutableTraining.useCloudIntake("E03",""))
        assertTrue(NexusExecutableTraining.useCloudIntake("E04",""))
        assertTrue(NexusExecutableTraining.useCloudIntake("E05",""))
    }

    @Test fun changingTheAccountConnectionOrObservedCatalogueCannotInheritPreparation(){
        assertTrue(NexusLibraryPreparedTraining.matches(draft(),binding,false))
        assertEquals(binding,NexusLibraryPreparedTraining.Binding.read(binding.json()))
        for(sourceChange in listOf(
            source.copy(account="aaaaaaaa-2222-3333-4444-555555555555"),source.copy(connectionEpoch="reconnect"),
            source.copy(signer="b".repeat(64)),source.copy(id="77777777-1111-2222-3333-aaaaaaaaaaaa")
        )){
            assertFalse(NexusLibraryPreparedTraining.matches(draft(),NexusLibraryPreparedTraining.capture(sourceChange,catalogue),false))
        }
        for(changed in listOf(catalogue.copy(id="another"),catalogue.copy(key="different"),
            catalogue.copy(capture=capture.copy(generation=8)),catalogue.copy(capture=capture.copy(revision=12)))){
            assertFalse(NexusLibraryPreparedTraining.matches(draft(),NexusLibraryPreparedTraining.capture(source,changed),false))
        }
        assertThrows(IllegalStateException::class.java){
            NexusLibraryPreparedTraining.capture(source,catalogue.copy(capture=null))
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusLibraryPreparedTraining.capture(source.copy(inherited=false),catalogue)
        }
    }

    @Test fun aWithdrawnPausedOrPreviouslyStartedJobCanNeverBeAPreparedDraft(){
        for(state in listOf("withdrawn","paused","queued","running","cancelled","complete")){
            assertFalse(NexusLibraryPreparedTraining.matches(draft().put("state",state),binding,false))
        }
        for(change in listOf(draft().put("mode","start"),draft().put("startAttempted",false),
            draft().put("receipt",JSONObject()),draft().put("kind","creator"),draft().put("id","invalid"))){
            assertFalse(NexusLibraryPreparedTraining.matches(change,binding,false))
        }
        assertFalse(NexusLibraryPreparedTraining.matches(draft(),binding,knownHistory=true))
        assertTrue(NexusLibraryPreparedTraining.matches(draft(),binding,knownHistory=false))
    }
}
