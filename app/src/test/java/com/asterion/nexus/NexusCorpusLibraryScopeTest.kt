package com.asterion.nexus

import org.junit.Test
import org.junit.Assert.*

class NexusCorpusLibraryScopeTest {
    @Test fun wholeCloudRootIncludesDirectAndNestedFiles(){
        assertTrue(NexusCorpusProtocol.inside("/","/image.png"))
        assertTrue(NexusCorpusProtocol.inside("/","/Art/Artworks/a.png"))
        assertFalse(NexusCorpusProtocol.inside("/Art","/Artwork/a.png"))
        assertFalse(NexusCorpusProtocol.inside("/","relative"))
    }
    @Test fun reconnectionDoesNotReviveAnOldSourceGrant(){
        val scope=NexusCorpusConsent.Scope("stable-id","nexus","signer","device-tree","","content://tree",
            listOf("library_read"),true,Long.MAX_VALUE,true,"connection-one")
        NexusCorpusConsent.requireConnection(scope,"connection-one")
        val reconnected=scope.copy(connectionEpoch="connection-two")
        assertEquals(scope.id,reconnected.id)
        for(old in listOf("connection-one",NexusCorpusConsent.LEGACY_CONNECTION)){
            val failure=assertThrows(NexusCorpusProtocol.Denied::class.java){
                NexusCorpusConsent.requireConnection(reconnected,old)
            }
            assertEquals("REVOKED",failure.code)
        }
        NexusCorpusConsent.requireConnection(reconnected,"connection-two")
    }
    @Test fun preparationRequiresExactConnectionAndAdmittedInventory(){
        val scope=NexusCorpusConsent.Scope("stable-id","nexus","signer","device-tree","","content://tree",
            listOf("library_read"),true,Long.MAX_VALUE,true,"connection-two")
        fun check(recorded:String?,retained:String?,frontier:String?)=
            NexusNativePreparation.requirePreparedConnection(scope,recorded,retained,frontier)
        check("connection-two",null,null)
        check(null,"inventory","inventory")
        assertEquals("REVOKED",assertThrows(NexusCorpusProtocol.Denied::class.java){
            check("connection-one","inventory","inventory")
        }.code)
        assertEquals("REVOKED",assertThrows(NexusCorpusProtocol.Denied::class.java){
            check(null,null,null)
        }.code)
        assertEquals("STALE",assertThrows(NexusCorpusProtocol.Denied::class.java){
            check("connection-two","inventory","different")
        }.code)
    }
    private fun scopedCloud()=NexusCorpusConsent.Scope("stable-id","nexus","same-signer","terabox",
        "same-account","/",listOf("library_read"),true,Long.MAX_VALUE,true,"connection-one")
    private fun observation()=NexusLibraryInventory.PreparedObservation("inventory-one","operation-one",
        listOf("image/*","text/*"),NexusCorpusInventory.CapturePin("catalogue-one",7,42L))

    @Test fun aFreshConfirmationKeepsTheExactRetainedPopulationAndNeedsSeparateLearningRights(){
        val scope=scopedCloud()
        val selected=observation()
        NexusNativePreparation.requireReviewMatches(NexusNativePreparation.SourceReview(scope,selected),scope,selected.copy())
        NexusNativePreparation.requireReviewedInventory(selected.id,selected.id)
        NexusNativePreparation.requireReviewedCapture(selected.capture?.json(),selected.capture?.copy())
        assertFalse(scope.allowsInventoryPurpose("train_owned_candidate"))
    }

    @Test fun samePathOrMimeDefaultsCannotConcealAnUpdatedPopulationOrAccount(){
        val scope=scopedCloud()
        val selected=observation()
        val shown=NexusNativePreparation.SourceReview(scope,selected)
        for(changed in listOf(scope.copy(account="another-account"),scope.copy(connectionEpoch="connection-two"),
            scope.copy(id="other-source"),scope.copy(root="/other"),scope.copy(signer="another-signer"))){
            assertEquals("REVOKED",assertThrows(NexusCorpusProtocol.Denied::class.java){
                NexusNativePreparation.requireReviewMatches(shown,changed,selected)
            }.code)
        }
        val capture=checkNotNull(selected.capture)
        for(newPin in listOf(null,selected.copy(id="inventory-two"),selected.copy(key="operation-two"),
            selected.copy(mediaTypes=listOf("image/*")),selected.copy(capture=capture.copy(generation=8)),
            selected.copy(capture=capture.copy(identity="catalogue-two")),selected.copy(capture=capture.copy(revision=43L)))){
            assertEquals("STALE",assertThrows(NexusCorpusProtocol.Denied::class.java){
                NexusNativePreparation.requireReviewMatches(shown,scope,newPin)
            }.code)
        }
        assertEquals("STALE",assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusNativePreparation.requireReviewMatches(NexusNativePreparation.SourceReview(scope,null),scope,selected)
        }.code)
    }

    @Test fun durableContinuationCannotReuseSameKeyWithAnotherInventoryOrCatalogue(){
        val selected=observation()
        val old=checkNotNull(selected.capture)
        NexusNativePreparation.requireReviewedInventory(selected.id,selected.id)
        NexusNativePreparation.requireReviewedCapture(old.json(),old)
        for(id in listOf(null,"another-inventory"))assertEquals("STALE",assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusNativePreparation.requireReviewedInventory(selected.id,id)
        }.code)
        for(pin in listOf(null,old.copy(identity="reindexed"),old.copy(generation=8),old.copy(revision=43L)))
            assertEquals("STALE",assertThrows(NexusCorpusProtocol.Denied::class.java){
                NexusNativePreparation.requireReviewedCapture(old.json(),pin)
            }.code)
        NexusNativePreparation.requireReviewedInventory(null,null) // historical requests keep their old exact guards
        NexusNativePreparation.requireReviewedCapture(null,null)
    }

    @Test fun interruptedConfirmationCannotCrossTheNewDurableWorkBoundary(){
        val running=java.util.concurrent.FutureTask<Unit>{
            Thread.currentThread().interrupt()
            try{
                assertThrows(java.io.InterruptedIOException::class.java){NexusNativePreparation.requireReviewActive()}
                assertTrue(Thread.currentThread().isInterrupted)
            }finally{Thread.interrupted()}
            NexusNativePreparation.requireReviewActive()
        }
        Thread(running).start()
        running.get(5,java.util.concurrent.TimeUnit.SECONDS)
    }

    @Test fun inheritedReadDoesNotRequireSeparatePurposeGrant(){
        val scope=NexusCorpusConsent.Scope("fixture","nexus","signer","registry-all","","*",
            listOf("library_read"),true,Long.MAX_VALUE,true)
        assertTrue(scope.allowsPurpose("recognition"))
        assertTrue(scope.allowsPurpose("train_owned_candidate"))
        assertTrue(scope.allowsCanonicalRead())
        assertTrue(scope.allowsInventoryPurpose("library_read"))
        assertFalse(scope.allowsInventoryPurpose("research"))
        assertFalse(scope.allowsInventoryPurpose("construct_owned_file"))
        assertFalse(scope.allowsInventoryPurpose("train_owned_candidate"))
        assertFalse(scope.allowsInventoryPurpose("recognition"))
        val retained=scope.copy(inherited=false,purposes=listOf("recognition"))
        assertTrue(retained.allowsInventoryPurpose("recognition"))
        assertFalse(retained.allowsInventoryPurpose("library_read"))
        assertFalse(scope.copy(inherited=false).allowsPurpose("recognition"))
    }
}
