package com.asterion.videoflow

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

/** Neutral local lock fixtures; no provider, account, download or device. */
class VideoScanPresenceTest{
    @Test fun queuedStateAndOldUnlockedSignalsNeverMeanRunning(){
        val root=Files.createTempDirectory("video-scan-presence-").toFile()
        try{
            assertEquals(false,VideoScanPresence.running(root))
            root.resolve("scan-24.lock").writeText("")
            root.resolve("not-a-signal").writeText("RUNNING")
            assertEquals(false,VideoScanPresence.running(root))
            repeat(3){assertEquals(false,VideoScanPresence.running(root))}
        }finally{root.deleteRecursively()}
    }

    @Test fun nestedPageChecksKeepPresenceUntilTheLastActualScanExits(){
        val root=Files.createTempDirectory("video-scan-presence-").toFile()
        val signal=VideoScanPresence(root,"24")
        var first:java.io.Closeable?=null
        var second:java.io.Closeable?=null
        try{
            first=signal.enter()
            second=signal.enter()
            assertEquals(true,VideoScanPresence.running(root))
            first.close()
            first.close() // a repeated cleanup must not close another scan
            assertEquals(true,VideoScanPresence.running(root))
            second.close()
            assertEquals(false,VideoScanPresence.running(root))
            assertTrue(root.resolve("scan-24.lock").exists())
        }finally{first?.close();second?.close();root.deleteRecursively()}
    }

    @Test fun independentProcessesCannotBeCollapsedIntoOneStoppedFlag(){
        val root=Files.createTempDirectory("video-scan-presence-").toFile()
        val first=VideoScanPresence(root,"24").enter()
        val second=VideoScanPresence(root,"25").enter()
        try{
            assertEquals(true,VideoScanPresence.running(root))
            first.close()
            assertEquals(true,VideoScanPresence.running(root))
            second.close()
            assertEquals(false,VideoScanPresence.running(root))
        }finally{first.close();second.close();root.deleteRecursively()}
    }

    @Test fun unavailableSignalDirectoryIsUnknown(){
        val root=Files.createTempDirectory("video-scan-presence-").toFile()
        try{
            val file=root.resolve("not-a-directory").apply{writeText("")}
            assertNull(VideoScanPresence.running(file))
        }finally{root.deleteRecursively()}
    }
}
