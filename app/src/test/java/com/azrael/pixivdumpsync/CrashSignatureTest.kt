package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class CrashSignatureTest {
    @Test fun retainsActionableFramesWithoutPrivateExceptionMessages() {
        val signature = CrashSignature.parse("""
            java.lang.IllegalStateException: token=private https://private.example/file.jpg
                at com.ailm.android.runtime.StandaloneRuntime.initialize(StandaloneRuntime.kt:242)
            Caused by: android.database.sqlite.SQLiteException: owner-folder-name
                at androidx.work.Worker.run(Worker.java:123)
        """.trimIndent())
        assertEquals(2, signature.getValue("exception_classes").size)
        assertEquals(2, signature.getValue("code_frames").size)
        assertFalse(signature.toString().contains("private"))
        assertFalse(signature.toString().contains("owner-folder"))
    }

    @Test fun excludesPathsAndFreeTextDisguisedAsStackFrames() {
        val signature = CrashSignature.parse("at com.asterion.foo.run(/storage/emulated/0/private.java:1)\npassword=secret")
        assertTrue(signature.values.all { it.isEmpty() })
    }
}
