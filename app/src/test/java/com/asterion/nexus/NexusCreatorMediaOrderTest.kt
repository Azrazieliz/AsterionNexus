package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCreatorMediaOrderTest {
    private val source = NexusCreatorIntake.media.indices.map { index ->
        NexusCreatorIntake.Source("original-$index", ByteArray(NexusCreatorIntake.bytes(index)) { index.toByte() })
    }
    private val approved = NexusCreatorIntake.media.mapIndexed { i, role ->
        role to NexusCreatorIntake.hash(source[i].raw)
    }.toMap()

    @Test fun shuffledMediaRestoresExactlyTheManualSelection() {
        for (i in source.indices) for (j in source.indices) if (i != j) {
            val shuffled = listOf(source[i],source[j],source[3-i-j])
            val order = NexusCreatorIntake.mediaOrder(shuffled,approved)
            assertEquals(source,order.map { shuffled[it] })
        }
    }

    @Test fun digestExtentAndIdentityMustAllMatch() {
        fun rejected(files: List<NexusCreatorIntake.Source>, roots: Map<String,String> = approved) {
            try {
                NexusCreatorIntake.mediaOrder(files,roots)
                fail("Expected the media selection to be rejected")
            } catch (_: IllegalArgumentException) { }
        }
        val changed = source[0].copy(raw=source[0].raw.clone().apply { this[0]=1 })
        rejected(listOf(changed,source[1],source[2]))
        rejected(listOf(source[0],source[0].copy(reference="copy"),source[2]))
        rejected(listOf(source[0],source[1].copy(reference=source[0].reference),source[2]))
        rejected(source,approved + ("audio" to approved.getValue("image")))
        val short = source[2].copy(raw=source[2].raw.copyOf(48))
        rejected(listOf(source[0],source[1],short),approved + ("video" to NexusCreatorIntake.hash(short.raw)))
    }
}
