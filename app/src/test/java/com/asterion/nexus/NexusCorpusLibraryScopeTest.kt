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
