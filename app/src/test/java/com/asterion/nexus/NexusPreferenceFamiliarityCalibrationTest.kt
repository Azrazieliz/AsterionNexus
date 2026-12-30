package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusPreferenceFamiliarityCalibrationTest {
    @Test fun unknownSubjectIsCalibratedInSeparateActualStratum(){
        assertEquals("familiar_subject IS NULL" to emptyList<String>(),NexusPreferencePredictionJournal.familiarityFilter(null))
        assertEquals("familiar_subject=?" to listOf("0"),NexusPreferencePredictionJournal.familiarityFilter(false))
        assertEquals("familiar_subject=?" to listOf("1"),NexusPreferencePredictionJournal.familiarityFilter(true))
    }
}
