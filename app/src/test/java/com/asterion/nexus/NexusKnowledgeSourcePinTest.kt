package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class NexusKnowledgeSourcePinTest{
    @Test fun mutableProviderPathCannotReplaceSelectedEvidence(){
        val dir=Files.createTempDirectory("knowledge-source-pin").toFile().canonicalFile
        try{
            val provider=File(dir,"provider.txt").apply{writeText("A")}
            val retained=File(dir,"selected.source");provider.copyTo(retained)
            val sha=NexusKnowledgeSourcePin.sha256(retained)
            provider.writeText("B")
            assertEquals("A",NexusKnowledgeSourcePin.verify(retained,sha,1).readText())
            assertThrows(IllegalArgumentException::class.java){NexusKnowledgeSourcePin.verify(provider,sha,1)}
            retained.writeText("B")
            assertThrows(IllegalArgumentException::class.java){NexusKnowledgeSourcePin.verify(retained,sha,1)}
        }finally{dir.deleteRecursively()}
    }
}
