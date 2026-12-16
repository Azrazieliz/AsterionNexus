package com.ailm.android.runtime

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArtworkAnalysisStageTest {
    @get:Rule val temp = TemporaryFolder()
    private val available = 4L * 1024 * 1024 * 1024
    private val content = ByteArray(180_000) { (it % 239).toByte() }

    @Test fun oneVerifiedCopyAndNoFilenameBasedCleanup() {
        val dir = temp.newFolder("remote_ai")
        val userFile = File(dir, "image_45_0.jpg").apply { writeBytes(content) }
        var reads = 0
        val staged = ArtworkAnalysisStage.copy(temp.root, userFile.name, content.size.toLong(), { true }, { available }) {
            reads++
            userFile.inputStream()
        }
        assertEquals(1, reads)
        assertEquals(content.size.toLong(), staged.bytes)
        assertArrayEquals(content, staged.file.readBytes())
        assertEquals(MessageDigest.getInstance("SHA-256").digest(content).joinToString("") {
            "%02x".format(it.toInt() and 255)
        }, staged.sha256)
        staged.close()
        staged.close()
        assertFalse(staged.file.exists())
        assertArrayEquals(content, userFile.readBytes())
        assertEquals(listOf(userFile), dir.listFiles()!!.toList())
    }

    @Test fun reserveBeforeOpeningAndDuringTransfer() {
        var opened = false
        val noSpace = assertThrows(ArtworkAnalysisStage.Refused::class.java) {
            ArtworkAnalysisStage.copy(temp.root, "x.png", Long.MAX_VALUE, { true }, { available }) {
                opened = true; content.inputStream()
            }
        }
        assertEquals("source_needs_free_space", noSpace.code)
        assertFalse(opened)
        var checks = 0
        val pressure = assertThrows(ArtworkAnalysisStage.Refused::class.java) {
            ArtworkAnalysisStage.copy(temp.root, "x.png", content.size.toLong(), { true },
                { if (++checks <= 2) available else 0L }) { content.inputStream() }
        }
        assertEquals("storage_pressure", pressure.code)
        assertTrue(File(temp.root, "remote_ai").listFiles()!!.isEmpty())
        // Exercise admission over 256 MiB without allocating that amount.
        val short = assertThrows(ArtworkAnalysisStage.Refused::class.java) {
            ArtworkAnalysisStage.copy(temp.root, "x.png", 300L * 1024 * 1024, { true }, { available }) {
                opened = true; content.inputStream()
            }
        }
        assertTrue(opened)
        assertEquals("source_size_mismatch", short.code)
        assertTrue(File(temp.root, "remote_ai").listFiles()!!.isEmpty())
    }

    @Test fun revokedOnEofOrFailedCloseNeverHandsOffAPartialLease() {
        var current = true
        assertThrows(InterruptedIOException::class.java) {
            ArtworkAnalysisStage.copy(temp.root, "x.jpg", 0L, { current }, { available }) {
                object : ByteArrayInputStream(content) {
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                        super.read(buffer, offset, length).also { if (it < 0) current = false }
                }
            }
        }
        assertThrows(IOException::class.java) {
            ArtworkAnalysisStage.copy(temp.root, "x.jpg", 0L, { true }, { available }) {
                object : ByteArrayInputStream(content) {
                    override fun close() { throw IOException("Provider close failed") }
                }
            }
        }
        assertTrue(File(temp.root, "remote_ai").listFiles()!!.isEmpty())
    }

    @Test fun recoverOnlyOwnedInactiveInputs() {
        val dir = temp.newFolder("remote_ai").canonicalFile
        fun pair(): Pair<File, File> {
            val file = File(dir, "art-" + UUID.randomUUID() + ".png").apply { writeBytes(content) }
            return file to File(dir, file.name + ".hold").apply { createNewFile() }
        }
        val (orphan, inactive) = pair()
        val (active, marker) = pair()
        val other = File(dir, "keep.hold").apply { writeText("not an owned marker") }
        FileChannel.open(marker.toPath(), StandardOpenOption.WRITE).use { channel ->
            val lock = channel.lock()
            try {
                ArtworkAnalysisStage.recover(dir)
                assertTrue(active.isFile && marker.isFile && other.isFile)
                assertFalse(orphan.exists() || inactive.exists())
            } finally { lock.release() }
        }
    }
}
