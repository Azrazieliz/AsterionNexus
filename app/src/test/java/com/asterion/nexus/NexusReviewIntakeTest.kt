package com.asterion.nexus

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NexusReviewIntakeTest {
    @Test fun admissionScalesWithActualTextFieldsAndMatchedArms(){
        val mib=1048576L
        val sheet=NexusReviewIntake
        assertTrue(sheet.window(96*mib)>sheet.window(48*mib))
        assertTrue(sheet.window(96*mib)>mib)
        assertEquals(64L*mib,sheet.window(Long.MAX_VALUE).toLong())
        sheet.check(2*mib,30,6,64*mib)
        assertTrue(runCatching{sheet.check(2*mib,30,6,32*mib)}.isFailure)
        assertTrue(runCatching{sheet.check(2*mib,mib,6,64*mib)}.isFailure)
        val four="a\nb\nc\nd"
        sheet.admit(four,memory=mib,arms=2)
        assertTrue(runCatching{sheet.admit(four,memory=mib,arms=4)}.isFailure)
        assertEquals(32*mib,NexusReviewEnvelope.window(512*mib,1024*mib).toLong())
    }

    @Test fun replacementCharactersCannotAliasMalformedLabels(){
        val text="a\u0000☂\tπ\t\uD83C\uDF04"
        assertEquals(text.toByteArray(Charsets.UTF_8).size.toLong(),NexusReviewIntake.bytes(text))
        for(value in listOf("\uD801","\uD801X","A\uDC02"))
            assertTrue(runCatching{NexusReviewIntake.bytes(value)}.isFailure)
    }

    @Test fun previewDoesNotCountDuplicateFamiliesOrPrintText()= runBlocking{
        val review=NexusReviewIntake
        assertNull(review.coverage(emptySequence(),"E01",false))
        val message=checkNotNull(review.coverage(sequenceOf("a  b\tsecret","A B\tknown","c\tdetail"),"E01",false))
        assertTrue(message.contains("independent-family: 2"))
        assertFalse(message.contains("secret"))
        val partial=checkNotNull(review.coverage(sequenceOf("one\task\tbrief\tfield\timage"),"E02",true))
        assertTrue(partial.startsWith("Missing "))
    }
}
