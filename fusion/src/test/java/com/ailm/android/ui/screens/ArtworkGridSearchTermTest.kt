package com.ailm.android.ui.screens

import org.junit.Assert.*
import org.junit.Test

class ArtworkGridSearchTermTest {
    @Test fun bareNumbersStayInFilenameAndTagLookup() {
        for(value in listOf("932","2026","0005","2147483648","９３２","2026.png","#932.png")){
            assertEquals("query" to value,artworkGridSearchTerm(" $value "))
        }
    }

    @Test fun onlyAnExplicitNumberUsesTheImageIdField() {
        assertEquals("image_id" to 932,artworkGridSearchTerm(" #932 "))
        assertEquals("image_id" to 5,artworkGridSearchTerm("#0005"))
        assertEquals("image_id" to -1,artworkGridSearchTerm("#2147483648"))
        assertEquals("image_id" to -1,artworkGridSearchTerm("#0"))
        assertEquals("query" to "#",artworkGridSearchTerm("#"))
        assertEquals("query" to "",artworkGridSearchTerm(" "))
    }
}
