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
                check(NexusAsterionPackage.wire(input) == NexusAsterionPackage.Wire.LEGACY)
                NexusAsterionPackage.read(input, bytes.size.toLong())
            }
            val imported = bytes.inputStream().use { input ->
                registry.ingest(input, name, NexusAsterionPackage.MIME, "asterion-package",
                    "device", "fixture:$name", index.byteLength, hash)
            }
            check(imported.sha256 == hash && registry.verifyOriginal(imported))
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
        // Header classification is deliberately distinct from acceptance.
        // A neutral header without a complete signed commit must be rejected.
        val header=ByteArray(32).apply{
            "ASTERION".toByteArray(Charsets.US_ASCII).copyInto(this)
            this[8]=1;this[16]=32
        }
        check(NexusAsterionPackage.wire(header.inputStream().buffered())==NexusAsterionPackage.Wire.NEUTRAL)
        check(NexusAsterionPackage.wire(header.copyOf(12).inputStream().buffered())==null)
        val incomplete=java.io.File(context.cacheDir,"neutral-incomplete-"+java.util.UUID.randomUUID()+".asterion")
        try{
            incomplete.writeBytes(header)
            check(runCatching{NexusAsterionPackage.validateImport(incomplete)}.isFailure)
        }finally{incomplete.delete()}
        status("ASTERION_WIRE_IMPORT_AND_LAZY_HASH_OK")

        val indexedBytes = directory.open("asterion-format/Cells.asterion").use { it.readBytes() }
        val badContainer = indexedBytes.copyOf().apply { this[68] = 0 }
        check(runCatching {
            registry.ingest(badContainer.inputStream(), "Rejected fixture.asterion", NexusAsterionPackage.MIME,
                "asterion-package", "device", "fixture:invalid-application", badContainer.size.toLong(), null)
        }.exceptionOrNull()?.message == "Invalid Asterion package header")
        check(registry.search("Rejected fixture.asterion", 5).isEmpty())
        val indexed = indexedBytes.inputStream().buffered().use { source ->
            check(NexusAsterionPackage.wire(source) == NexusAsterionPackage.Wire.INDEXED)
            registry.ingest(source, "Cells.asterion", NexusAsterionPackage.MIME, "asterion-package",
                "device", "fixture:Cells", indexedBytes.size.toLong(), "83aea5f8485cef74f880d665fdd1f040ac769dd95e619c16bd08d22a35d726e4")
        }
        check(registry.verifyOriginal(indexed))
        val indexedUri = NexusLibraryProvider.uriFor(context, indexed.sha256)
        org.asterion.runtime.DocumentPackage.open(context, indexedUri).use { selected ->
            val runtime = selected.runtime()
            val inspect = org.json.JSONObject(runtime.request("{\"method\":\"inspect\"}"))
            check(inspect.getJSONObject("manifest").getString("id") == "Cells")
            val info = org.json.JSONObject(runtime.request("{\"method\":\"capabilities\"}"))
            check(!info.getJSONObject("grants").getBoolean("compute.wasm"))
            val state = org.json.JSONArray(List(32) { if (it == 0) 1 else 0 })
            val request = org.json.JSONObject().put("method", "run").put("entry", "Cells/step")
                .put("inputs", org.json.JSONObject().put("state", state).put("tick", 0))
            val result = org.json.JSONObject(runtime.request(request.toString())).getJSONArray("result")
            check(result.length() == 32 && (0 until 32).all { index ->
                result.getInt(index) == if (index == 1 || index == 31) 1 else 0
            })
        }
        status("ASTERION_INDEXED_PACKAGE_NATIVE_EXECUTION_OK")
    }
}
