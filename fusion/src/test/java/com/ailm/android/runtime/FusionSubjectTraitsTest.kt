package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class FusionSubjectTraitsTest {
    @Test fun oneOuterSubjectBindsEveryLabelAndPickerCode() {
        val filter = checkNotNull(FusionSubjectTraits.filter(LibraryQueryOptions(
            tags=listOf("Blue eyes", " Blue Eyes ","Long hair"),
            taxonomyFilters=mapOf("AB" to "AB04"), sameSubject=true), "currentEvidence"))
        assertEquals(1, Regex("FROM fusion_image_subjects s").findAll(filter.sql).count())
        assertEquals(3, Regex("x.subject_id=s.subject_id").findAll(filter.sql).count())
        assertEquals(3, Regex("tag_scope='character_observed'").findAll(filter.sql).count())
        assertFalse(filter.sql.contains("tags_text"))
        assertFalse(filter.sql.contains("taxonomy_text"))
        assertEquals(filter.sql.count { it=='?' },filter.args.size)
        assertEquals(listOf("ab","ab04","ab04","ab04"),filter.args.takeLast(4))
    }

    @Test fun imageScopeSeparatesLegacyLabelsFromCanonicalReferences() {
        val filter=checkNotNull(FusionSubjectTraits.filter(
            LibraryQueryOptions(tags=listOf("cat"),taxonomyFilters=mapOf("AB" to "AB04")), "fresh"))
        assertTrue(filter.sql.contains("tag_scope!='character_reference'"))
        assertTrue(filter.args.contains("|cat|"))
        assertTrue(filter.args.contains("|ab=ab04|"))
        assertEquals(filter.sql.count { it=='?' },filter.args.size)
        assertFalse(filter.sql.contains("fusion_image_subjects"))
    }

    @Test fun rejectUnseenRejectedOrMalformedObservations() {
        assertFalse(FusionSubjectTraits.admitted(1.0,false))
        assertFalse(FusionSubjectTraits.admitted(null,true))
        assertFalse(FusionSubjectTraits.admitted(Double.NaN,null))
        assertFalse(FusionSubjectTraits.admitted(0.64,null))
        assertTrue(FusionSubjectTraits.admitted(0.65,null))
        assertTrue(FusionSubjectTraits.admitted(1,true))
    }
}
