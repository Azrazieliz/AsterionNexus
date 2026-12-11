package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusNativeOutputGrantTest {
    private val source=NexusNativeOutputGrant.Identity("content://provider/document/1","provider","1")
    private val equivalent=NexusNativeOutputGrant.Identity("content://provider/tree/a/document/1","provider","1")
    private val other=NexusNativeOutputGrant.Identity("content://provider/document/2","provider","2")
    private val required=3
    @Test fun requiresBothReadAndWriteForReadback(){
        assertFalse(NexusNativeOutputGrant.admitted(1,required,other,listOf(source)))
        assertFalse(NexusNativeOutputGrant.admitted(2,required,other,listOf(source)))
        assertTrue(NexusNativeOutputGrant.admitted(3,required,other,listOf(source)))
    }
    @Test fun originalCannotBeExportDestinationEvenViaTreeAlias(){
        assertFalse(NexusNativeOutputGrant.admitted(3,required,source,listOf(source)))
        assertFalse(NexusNativeOutputGrant.admitted(3,required,equivalent,listOf(source)))
    }
    @Test fun unknownSameProviderAliasCannotAuthorizeOutput(){
        val unresolved=NexusNativeOutputGrant.Identity("content://provider/opaque/alias","provider",null)
        assertFalse(NexusNativeOutputGrant.admitted(3,required,other,listOf(unresolved)))
        assertFalse(NexusNativeOutputGrant.admitted(3,required,unresolved,listOf(source)))
        assertFalse(NexusNativeOutputGrant.admitted(3,required,
            NexusNativeOutputGrant.Identity("content://provider/document/","provider",""),emptyList()))
    }
    @Test fun documentIdsRemainProviderScoped(){
        val differentProvider=NexusNativeOutputGrant.Identity("content://other/document/1","other","1")
        assertTrue(NexusNativeOutputGrant.admitted(3,required,differentProvider,listOf(source)))
    }
    @org.junit.Test fun existingBytesAreNeverAnEmptyNativeExportDestination(){
        org.junit.Assert.assertTrue(NexusNativeOutputGrant.empty(-1))
        for(firstByte in 0..255)org.junit.Assert.assertFalse(NexusNativeOutputGrant.empty(firstByte))
    }

}
