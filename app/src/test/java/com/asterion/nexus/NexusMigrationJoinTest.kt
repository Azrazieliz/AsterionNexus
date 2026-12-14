package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NexusMigrationJoinTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun mergeAcrossLevelsPreservesOrderMultiplicityAndLiteralKeys() {
        val capture = folder.newFolder()
        val keys = (0..259).map { if (it == 0 || it == 259) "CH0001-2" else "CH${260-it}" } +
            listOf("CH0001", "ch0001", "\uE000", "\uD83C\uDF31", "A\u030A", "\u00C5")
        val found = linkedMapOf<String, List<Int>>()
        NexusMigrationJoin(capture, 8L * 1024 * 1024, {}, 480L).use { join ->
            keys.forEachIndexed { index, key ->
                join.append(key, NexusMigrationJoin.Source.FUSION, JSONObject().put("n", index))
            }
            val count = join.groups { key, group ->
                assertTrue(group.knowledge.isEmpty() && group.archive.isEmpty())
                assertNull(found.put(key, group.fusion.map { it.getInt("n") }))
            }
            assertEquals(keys.distinct().size.toLong(), count)
            assertEquals(keys.distinct().sorted(), found.keys.toList())
            assertEquals(listOf(0, 259), found["CH0001-2"])
        }
        assertTrue(capture.listFiles()!!.isEmpty())
    }

    @Test fun cancellationAndInsufficientScratchNeverEmitACompletedJoin() {
        for (cancel in listOf(true, false)) {
            val capture = folder.newFolder()
            var stop = false
            val attempt = runCatching {
                NexusMigrationJoin(capture, if (cancel) 1024L else 1L, { check(!stop) }, 480L).use { join ->
                    join.append("SE1", NexusMigrationJoin.Source.ARCHIVE, JSONObject().put("row", 1))
                    stop = cancel
                    join.groups { _, _ -> fail("Partial group escaped") }
                }
            }
            assertTrue(attempt.exceptionOrNull() is IllegalArgumentException || attempt.exceptionOrNull() is IllegalStateException)
            assertTrue(capture.listFiles()!!.isEmpty())
        }
    }

    @Test fun changingARecordInScratchInvalidatesTheEntireComparison() {
        val capture = folder.newFolder()
        NexusMigrationJoin(capture, 1024L * 1024, {}, 240L).use { join ->
            repeat(2) { join.append("SE$it", NexusMigrationJoin.Source.FUSION, JSONObject().put("row", it)) }
            val scratch = capture.listFiles()!!.single().listFiles()!!.single()
            scratch.appendBytes(byteArrayOf(0))
            assertTrue(runCatching { join.groups { _, _ -> } }.isFailure)
        }
        assertTrue(capture.listFiles()!!.isEmpty())
    }
}
