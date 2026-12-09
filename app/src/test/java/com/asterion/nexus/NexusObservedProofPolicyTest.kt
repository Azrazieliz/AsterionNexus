package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusObservedProofPolicyTest{
    private val md5="a".repeat(32)
    private val action=NexusObservedProofPolicy
    @Test fun inheritedReadNeverRequiresHashing(){
        assertEquals(NexusObservedProofPolicy.Action.UNKNOWN,action.action(false,false,"terabox",100,1,md5))
        assertEquals(NexusObservedProofPolicy.Action.UNKNOWN,action.action(false,false,"device-tree",-1,-1,""))
    }
    @Test fun exactExistingDigestPrecedesExplicitRatingResolution(){
        assertEquals(NexusObservedProofPolicy.Action.REUSE,action.action(true,true,"terabox",100,1,md5))
        assertEquals(NexusObservedProofPolicy.Action.REUSE,action.action(true,true,"device-tree",100,1,""))
    }
    @Test fun onlyStableProviderIdentityCanEnterSharedProofAdmission(){
        assertEquals(NexusObservedProofPolicy.Action.VERIFY_STABLE,action.action(false,true,"terabox",100,1,md5))
        assertEquals(NexusObservedProofPolicy.Action.VERIFY_STABLE,action.action(false,true,"device-tree",100,1,""))
        assertEquals(NexusObservedProofPolicy.Action.RESOLVE_EPHEMERAL,action.action(false,true,"terabox",100,1,""))
        assertEquals(NexusObservedProofPolicy.Action.RESOLVE_EPHEMERAL,action.action(false,true,"device-tree",100,-1,""))
        assertFalse(action.stable("terabox",0,1,md5))
    }
}
