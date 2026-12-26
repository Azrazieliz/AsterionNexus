package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class CoreE08SourceGroupsTest {
    @Test fun exactByteLinksJoinAllRetainedRevisionsAcrossLocationsWithoutClaimingOtherWorks(){
        val a="1".repeat(64);val b="4".repeat(64);val c="8".repeat(64);val d="9".repeat(64)
        val rows=listOf(b to "provider-a",c to "provider-b",a to "provider-a",b to "provider-b",d to "provider-c")
        val expected=mapOf(a to a,b to a,c to a,d to d)
        assertEquals(expected,CoreE08SourceGroups.group(rows.asSequence()))
        assertEquals(expected,CoreE08SourceGroups.group(rows.reversed().asSequence()))
    }
}
