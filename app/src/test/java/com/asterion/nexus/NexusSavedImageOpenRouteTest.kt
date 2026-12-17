package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSavedImageOpenRouteTest {
    @Test fun signedRetainedEditionRemainsAnOpenActionDuringUnrelatedLearning() {
        val saved=NexusFirstUse.State(edition=false,trial=false,learning="learned",checkpoint=true,needsWriting=true)
        assertEquals(NexusFirstUse.ImageAction.WRITING,NexusFirstUse.imageAction(saved,true,false))
        assertEquals(NexusFirstUse.ImageAction.CREATE,NexusFirstUse.imageAction(saved,true,true))
        val exactVerifiedEdition=Any()
        assertSame(exactVerifiedEdition,NexusFirstUse.openImage(NexusFirstUse.ImageOpen.SAVED_EDITION,
            reopenSaved={exactVerifiedEdition},reconcile={error("The pending lesson is blocked by heat")}))
    }

    @Test fun explicitSavedEditionCannotSilentlyPrepareWorkAfterFailedReadback() {
        assertNull(NexusFirstUse.openImage<String?>(NexusFirstUse.ImageOpen.SAVED_EDITION,
            reopenSaved={null},reconcile={error("Saved edition checks may not restart learning")}))
        assertEquals("verified normal preparation",NexusFirstUse.openImage(NexusFirstUse.ImageOpen.PREPARE_LESSON,
            reopenSaved={error("Explicit preparation goes through ordinary reconciliation")},
            reconcile={"verified normal preparation"}))
    }
}
