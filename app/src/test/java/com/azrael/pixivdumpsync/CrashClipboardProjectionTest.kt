package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class CrashClipboardProjectionTest {
    @Test fun privateProviderMessagesPathsAndMultilineHeadersAreNotExportable(){
        val raw="""
            java.lang.IllegalStateException: owner book title
                at com.asterion.nexus.Engine.step(Engine.kt:42)
            Authorization: Bearer anotherPrivateValue
            Http header: cookie="data not delimited by whitespace"
            Local path /storage/emulated/0/book.pdf
        """.trimIndent()
        val safe=CrashDiagnostics.safeStack(raw)
        assertTrue(safe.contains("IllegalStateException"))
        assertTrue(safe.contains("com.asterion.nexus.Engine.step(Engine.kt:42)"))
        assertFalse(safe.contains("book"))
        assertFalse(safe.contains("cookie"))
        assertFalse(safe.contains("anotherPrivateValue"))
    }
}
