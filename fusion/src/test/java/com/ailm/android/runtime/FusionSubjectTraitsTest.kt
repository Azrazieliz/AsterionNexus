package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class FusionSubjectTraitsTest {
    @Test fun equivalentLabelsFoldBeforeGroupingAndDelimiterValidation() {
        val filter=checkNotNull(FusionSubjectTraits.filter(LibraryQueryOptions(
            tags=listOf("Ｅ́ＴÉ","Été"), anyTags=listOf("花","ＡＵＴＯＭＮＥ"),
            excludedTags=listOf("ＨＩＶＥＲ"),sameSubject=true),"fresh"))
        assertEquals(listOf("été","été","été","花","automne","hiver"),filter.args)
        assertEquals(filter.sql.count { it=='?' },filter.args.size)
        assertTrue(filter.sql.contains("live.canonical_name"))
        assertTrue(runCatching { FusionSubjectTraits.filter(
            LibraryQueryOptions(tags=listOf("Blue｜White")),"fresh") }.isFailure)
    }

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

    @Test fun legacyShadowBindsTheRetainedSpellingOnlyInArtworkScope() {
        val image=checkNotNull(FusionSubjectTraits.filter(LibraryQueryOptions(tags=listOf("water"),
            taxonomyFilters=mapOf("AA" to "water")),"fresh"))
        assertEquals(image.sql.count{it=='?'},image.args.size)
        assertEquals(listOf("water","water","water","|water|","water","water","water","water"),image.args.take(8))
        assertEquals(listOf("aa","water","water","water","|aa=water|","aa","water","water","water","water"),image.args.takeLast(10))
        val subject=checkNotNull(FusionSubjectTraits.filter(LibraryQueryOptions(tags=listOf("water"),sameSubject=true),"fresh"))
        assertEquals(listOf("water","water","water"),subject.args)
        assertFalse(subject.sql.contains("tags_text"))
    }

    @Test fun alternativesAndExclusionsStayInsideTheSameObservedSubject() {
        val filter=checkNotNull(FusionSubjectTraits.filter(LibraryQueryOptions(
            tags=listOf("Blue"), anyTags=listOf("Alice","BOB"," alice "),
            excludedTags=listOf("Brown","Wren’s badge"),sameSubject=true), "fresh"))
        assertEquals(1, Regex("FROM fusion_image_subjects s").findAll(filter.sql).count())
        assertEquals(3, Regex("x.subject_id=s.subject_id").findAll(filter.sql).count())
        assertEquals(3, Regex("tag_scope='character_observed'").findAll(filter.sql).count())
        assertTrue(filter.sql.contains("NOT EXISTS(WITH wanted"))
        assertFalse(filter.sql.contains("tags_text"))
        assertFalse(filter.sql.contains("Wren",ignoreCase=true))
        assertEquals(filter.sql.count{it=='?'},filter.args.size)
        assertEquals(listOf("alice","bob","brown","wren’s badge"),filter.args.takeLast(4))
    }

    @Test fun excludeOnlySearchRequiresArtworkScope() {
        val options=LibraryQueryOptions(excludedTags=listOf("portrait"))
        val filter=checkNotNull(FusionSubjectTraits.filter(options,"fresh"))
        assertTrue(filter.sql.contains("tag_scope!='character_reference'"))
        assertTrue(filter.sql.contains("tags_text"))
        assertEquals(listOf("portrait"),filter.args)
        assertTrue(runCatching{FusionSubjectTraits.filter(options.copy(sameSubject=true),"fresh")}
            .exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun longRequiredGroupsBindEachLiteralOnceAndRejectMissingMembers() {
        val labels=(1..120).map{"AB$it"}
        val filter=checkNotNull(FusionSubjectTraits.filter(LibraryQueryOptions(tags=labels),"fresh"))
        assertEquals(labels.map{it.lowercase()},filter.args)
        assertEquals(filter.args.size,filter.sql.count{it=='?'})
        assertTrue(filter.sql.contains("NOT EXISTS(WITH wanted"))
        assertTrue(filter.sql.contains("FROM wanted WHERE NOT"))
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
