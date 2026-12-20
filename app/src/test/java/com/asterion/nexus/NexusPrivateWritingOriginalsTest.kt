package com.asterion.nexus

import com.asterion.nexus.NexusFirstWriting.Role
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InterruptedIOException
import java.nio.file.Files

class NexusPrivateWritingOriginalsTest {
    @get:Rule val folder = TemporaryFolder()
    private val store = NexusPrivateWritingOriginals

    private fun pins() = Role.entries.map { role ->
        NexusPrivateWritingOriginals.Pin(role, NexusCorpusProtocol.digest("fixture for " + role.name))
    }

    private fun original(root: File, pin: NexusPrivateWritingOriginals.Pin) =
        File(root, "E07/${pin.name}/${pin.sha}.txt")

    @Test fun savedSelectionKeepsExactOrderedRolesAndContainsNoTextOrAuthority() {
        val pins = pins()
        val pointer = store.encode(pins)
        assertEquals(pins, store.decode(pointer))
        val json = JSONObject(String(pointer, Charsets.UTF_8))
        assertEquals(setOf("schema", "originals"), json.keys().asSequence().toSet())
        for (i in pins.indices)
            assertEquals(setOf("role", "sha256"), json.getJSONArray("originals").getJSONObject(i).keys().asSequence().toSet())
        assertFalse(String(pointer, Charsets.UTF_8).contains("fixture for"))
    }

    @Test fun swappedRolesDuplicateHashesAndInventedFieldsCannotReopen() {
        fun pointer() = JSONObject(String(store.encode(pins()), Charsets.UTF_8))
        val swapped = pointer()
        swapped.getJSONArray("originals").getJSONObject(0).put("role", "narrative")
        val duplicate = pointer()
        duplicate.getJSONArray("originals").getJSONObject(1).put("sha256", pins().first().sha)
        val invented = pointer().put("approval", true)
        for (row in listOf(swapped, duplicate, invented)) {
            assertThrows(IllegalArgumentException::class.java) { store.decode(NexusCorpusProtocol.utf8(row.toString())) }
        }
    }

    @Test fun reopenVerifiesTheFourExactRetainedFilesAndRejectsSameLengthReplacement() {
        val root = folder.newFolder("originals")
        val pins = store.decode(store.encode(pins()))
        for (pin in pins) {
            val item = original(root, pin)
            assertTrue(checkNotNull(item.parentFile).mkdirs())
            val bytes = NexusCorpusProtocol.utf8("fixture for " + pin.role.name)
            item.writeBytes(bytes)
            assertArrayEquals(bytes, store.verify(root, pin) {})
        }
        val pin = pins[1]
        val item = original(root, pin)
        item.writeBytes(item.readBytes().also { it[0] = 'x'.code.toByte() })
        assertThrows(IllegalArgumentException::class.java) { store.verify(root, pin) {} }
    }

    @Test fun aliasAndCancellationDoNotReturnAnOriginal() {
        val root = folder.newFolder("originals")
        val pin = pins().first()
        val item = original(root, pin)
        assertTrue(checkNotNull(item.parentFile).mkdirs())
        val external = folder.newFile("outside").apply { writeText("fixture for " + pin.role.name) }
        Files.createSymbolicLink(item.toPath(), external.toPath())
        assertThrows(IllegalArgumentException::class.java) { store.verify(root, pin) {} }
        assertTrue(item.delete())
        item.writeBytes(external.readBytes())
        var checks = 0
        assertThrows(InterruptedIOException::class.java) {
            store.verify(root, pin) { if (++checks == 2) throw InterruptedIOException("stopped") }
        }
    }
}
