package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusRetainedGrantTest {
    private val tree=NexusRetainedRead.Tree("provider","root","tree-reference")
    private val child=NexusRetainedRead.Document("provider","root","actual-child","document-reference")
    @Test fun retainedTreeNeedsActualProviderConfirmationOfItsChild(){
        var checked=false
        assertTrue(NexusRetainedRead.admitted(false,false,listOf(tree),child){a,b->checked=true;a==tree&&b==child})
        assertTrue(checked)
        assertFalse(NexusRetainedRead.admitted(false,false,listOf(tree),child){_,_->false})
    }
    @Test fun unrelatedAuthoritiesAndTreeIdsNeverReachTheChildCheck(){
        for(document in listOf(child.copy(authority="other-provider"),child.copy(tree="other-root"),child.copy(tree=null))){
            var checked=false
            assertFalse(NexusRetainedRead.admitted(false,false,listOf(tree),document){_,_->checked=true;true})
            assertFalse(checked)
        }
    }
    @Test fun revokedPermissionAndUnavailableProviderCannotBeReused(){
        assertFalse(NexusRetainedRead.admitted(false,false,emptyList(),child){_,_->true})
        assertFalse(NexusRetainedRead.admitted(false,false,listOf(tree),child){_,_->throw java.io.IOException("Provider unavailable")})
    }
    @Test fun repairOnlyAcceptsExactReferenceOrPreviouslyRecordedTree(){
        assertTrue(NexusRetainedRead.repairMatches(child,"document-reference",null))
        assertTrue(NexusRetainedRead.repairMatches(child,"tree-reference",tree))
        assertFalse(NexusRetainedRead.repairMatches(child,"different-document",null))
        assertFalse(NexusRetainedRead.repairMatches(child,"other-tree",tree.copy(id="other-root")))
        assertFalse(NexusRetainedRead.repairMatches(child,"other-tree",tree.copy(authority="other-provider")))
        assertFalse(NexusRetainedRead.repairMatches(child.copy(tree=null),"tree-reference",tree))
    }
    @Test fun anExactRootOrOwnedDocumentDoesNotNeedASecondGrant(){
        assertTrue(NexusRetainedRead.admitted(false,false,listOf(tree),child.copy(id="root")){_,_->error("Root is exact")})
        assertTrue(NexusRetainedRead.admitted(true,false,emptyList(),child){_,_->error("Owned provider")})
        assertTrue(NexusRetainedRead.admitted(false,true,emptyList(),child){_,_->error("Exact retained document")})
    }
}
