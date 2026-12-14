package com.asterion.videoflow

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Paths

class AppPrivateStorageAuditLabelsTest {
    @Test fun ownerNamesNeverBecomeStorageCategories(){
        assertEquals("other",AppPrivateStorageAudit.label("internal",Paths.get("private-owner-archive.mp4")))
        assertEquals("files",AppPrivateStorageAudit.label("internal",Paths.get("files/private-series/chapter.pdf")))
        assertEquals("files/videoflow",AppPrivateStorageAudit.label("internal",Paths.get("files/videoflow/private.mp4")))
        assertEquals("other",AppPrivateStorageAudit.label("external-files",Paths.get("registered-provider/owner.mp4")))
    }
}
