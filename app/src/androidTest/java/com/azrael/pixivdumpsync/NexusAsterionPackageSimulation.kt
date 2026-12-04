package com.azrael.pixivdumpsync

import android.app.Instrumentation
import android.os.ParcelFileDescriptor
import com.asterion.nexus.NexusAsterionPackage
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusRegistry
import java.io.ByteArrayInputStream

/** Official v0.1 examples from Azrazieliz/.asterion at ecdc58b. */
internal object NexusAsterionPackageSimulation {
    fun run(instrumentation: Instrumentation, status: (String) -> Unit) {
        val context = instrumentation.targetContext
        val registry = NexusRegistry(context)
        val directory = instrumentation.context.assets
        val expected = mapOf(
            "Aperture.asterion" to "c1cf50ea024a82229af8bfe7fe0ee71d5fc010439759aea72fe1c5767d8d8b46",
            "Mechanism.astk" to "f5f3f5544068ac6319b1710e3f27d8d767220de50cbf670af3458496874606a5",
            "Palette.asta" to "00894dc8475cebd535b47af43fc85433cd729ac11aca9b40d8885dd271e18838",
        )
        for ((name, hash) in expected) {
            val bytes = directory.open("asterion-format/$name").use { it.readBytes() }
            val index = bytes.inputStream().buffered().use { input ->
                check(NexusAsterionPackage.hasMagic(input))
                NexusAsterionPackage.readForImport(input, bytes.size.toLong()).also {
                    val imported = registry.ingest(input, name, NexusAsterionPackage.MIME, "asterion-package",
                        "device", "fixture:$name", it.byteLength, hash)
                    check(imported.sha256 == hash && registry.verifyOriginal(imported))
                }
            }
            check(index.id == name.substringBefore('.') && index.objects.isNotEmpty())
            if (index.id == "Aperture") {
                check(index.profile == "intelligence" && index.entrypoints == setOf("frame"))
                check(index.dependencies.single { it.id == "Palette" }.hash == expected.getValue("Palette.asta"))
            }
            val uri = NexusLibraryProvider.uriFor(context, hash)
            for (entry in index.objects) {
                val block = index.blocks.getValue(entry.hash)
                val fd = checkNotNull(context.contentResolver.openFileDescriptor(uri, "r"))
                ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
                    input.channel.position(block.offset)
                    check(NexusAsterionPackage.inspectBlock(input, block, entry, true).contains(entry.id))
                }
                val corrupted = bytes.copyOfRange(block.offset.toInt(), (block.offset + block.length).toInt())
                corrupted[0] = (corrupted[0].toInt() xor 1).toByte()
                val failure = runCatching {
                    NexusAsterionPackage.inspectBlock(ByteArrayInputStream(corrupted), block, entry, true)
                }.exceptionOrNull()
                check(failure?.message == "Asterion block checksum differs")
            }
            check(runCatching { NexusAsterionPackage.read(bytes.inputStream(), bytes.size + 1L) }.isFailure)
        }
        status("ASTERION_WIRE_IMPORT_AND_LAZY_HASH_OK")
    }
}
