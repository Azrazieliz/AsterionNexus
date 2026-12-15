package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusRounderWindowTest {
    @Test fun newestMiddleAndEarlierPagesUseStrictEdgesWithoutACombinedShelfLimit() {
        fun keys() = (26000 downTo 1).asSequence().map { it.toString().padStart(5, '0') }
        val first = NexusRounderMigration.keys(keys(), "", 32)
        val middle = NexusRounderMigration.keys(keys(), requireNotNull(first.next), 32)
        val returned = NexusRounderMigration.keys(keys(), requireNotNull(middle.previous), 32)
        assertEquals(first, returned)
        assertNull(first.previous)
        assertEquals("00032", first.rows.last())
        assertEquals("00033", middle.rows.first())
        val last = NexusRounderMigration.keys(keys(), "+25984", 32)
        assertNull(last.next)
        assertEquals(16, last.rows.size)
        assertEquals("26000", last.rows.last())
    }

    @Test fun aKeyContainingDelimiterTextIsNotReinterpretedAsACursor() {
        val keys = sequenceOf("z", "b", "-chapter", "+start", "a")
        val upper = NexusRounderMigration.keys(keys, "", 2)
        val lower = NexusRounderMigration.keys(keys, requireNotNull(upper.next), 2)
        assertEquals(listOf("+start", "-chapter"), upper.rows)
        assertEquals(listOf("a", "b"), lower.rows)
        assertEquals(upper, NexusRounderMigration.keys(keys, requireNotNull(lower.previous), 2))
    }

    @Test fun oneSelectedLocationPersistsAllApprovedIdentityFields() {
        val copy = NexusBookChoice(46, "f".repeat(64), "First edition.epub", "application/epub+zip",
            12345L, "downloader/books", "device", null)
        assertEquals(copy, NexusBookChoice.decode(NexusBookChoice.encode(copy)))
        assertNotEquals(copy.copy(location = 47), NexusBookChoice.decode(NexusBookChoice.encode(copy)))
    }
}
