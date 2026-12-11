package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCollectionEditTest {
    private val epoch="a".repeat(32)
    @Test fun ownCountedDeletionsRetainTheSameView(){
        assertTrue(NexusCollectionEdit.canRebase("$epoch:10","$epoch:10","$epoch:12",2))
        assertTrue(NexusCollectionEdit.canRebase("$epoch:10","$epoch:10","$epoch:10",0))
    }
    @Test fun aConcurrentEditPreventsReusingTheOldPagination(){
        assertFalse(NexusCollectionEdit.canRebase("$epoch:10","$epoch:11","$epoch:12",1))
        assertFalse(NexusCollectionEdit.canRebase("$epoch:10","$epoch:10","$epoch:12",1))
    }
    @Test fun recreatedOrUnavailableSourcesCannotLookLikeTheOldRevision(){
        assertFalse(NexusCollectionEdit.canRebase("$epoch:10","$epoch:10","${"b".repeat(32)}:11",1))
        assertFalse(NexusCollectionEdit.canRebase("none","none","none",0))
    }
    @Test fun revisionOverflowOrRegressionDoesNotAuthorizeARebase(){
        assertFalse(NexusCollectionEdit.canRebase("$epoch:${Long.MAX_VALUE}","$epoch:${Long.MAX_VALUE}","$epoch:0",1))
        assertFalse(NexusCollectionEdit.canRebase("$epoch:10","$epoch:10","$epoch:9",-1))
    }
}
