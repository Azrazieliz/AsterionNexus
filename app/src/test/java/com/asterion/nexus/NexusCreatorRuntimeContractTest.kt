package com.asterion.nexus

import java.io.File
import java.lang.reflect.Modifier
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Same test for both pinned source classpaths and admitted AAR classpaths.
 * No class initialization, JNI call, signing, input selection or training.
 * Library export inspection remains mandatory at AAR admission.
 */
class NexusCreatorRuntimeContractTest {
    @Test fun exactPinControlsWhatTheActualHostOffers() {
        val spec = listOf(File(".."), File(".")).map { File(it, "spec/nexus-corpus-contract.v1.json") }
            .first { it.isFile }
        val consumer = JSONObject(spec.readText()).getJSONObject("reviewedConsumer")
        val enabled = when (consumer.getString("nexusPinnedRuntime")) {
            "1b1bc80aaef70f090361bf777487633ce5cd329c" -> false
            "5d55f9d6ea209f86c79f02e1fb850a63b0b9e57f" -> true
            else -> error("Review the standalone bridge on this exact Files successor.")
        }
        val runtime = try {
            Class.forName("org.asterion.runtime.InitialAcquisition", false, javaClass.classLoader)
        } catch (_: ClassNotFoundException) { null }
        assertEquals(enabled, runtime != null)
        assertEquals(enabled, NexusCreatorJobs.acquisitionAvailable())
        assertEquals(enabled, NexusCreatorCore.initialAcquisitionAvailable())
        assertEquals(enabled, NexusCreatorCore.continuationAvailable())
        if (!enabled) return
        val bytes = ByteArray::class.java
        val declarations = mapOf(
            "advance0" to arrayOf(bytes, bytes, bytes),
            "stored0" to arrayOf(bytes, bytes, bytes, bytes, java.lang.Long.TYPE, java.lang.Boolean.TYPE),
            "sequence0" to arrayOf(bytes, bytes, bytes, bytes, java.lang.Long.TYPE, bytes)
        )
        for ((name, args) in declarations) {
            val method = checkNotNull(runtime).getDeclaredMethod(name, *args)
            assertEquals(Modifier.PRIVATE or Modifier.STATIC or Modifier.NATIVE, method.modifiers)
            assertEquals(bytes, method.returnType)
        }
    }
}
