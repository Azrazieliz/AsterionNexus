package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCoreIdentificationTaskTest {
    private val source="a".repeat(64)
    private val taskSha="b".repeat(64)
    private val task=NexusSignedIdentification.Task(
        NexusPrivateReviewSource.Binding("knowledge",taskSha,"12345678-9abc-4def-8123-456789abcdef","K01",
            "c".repeat(64),taskSha,256),"Describe the observed visible regions.",123L,source
    )
    private fun select(vararg tasks:NexusSignedIdentification.Task,unavailable:Int=0)=
        NexusSignedIdentification.exactTask(NexusSignedIdentification.Options(tasks.toList(),unavailable),source,123L)
    @Test fun onlyUniqueIndependentExactTaskSuppliesTheInstruction(){
        assertEquals(task,select(task))
        assertEquals(task,select(task,task.copy(sha="d".repeat(64))))
        assertNull(select(task.copy(size=124)))
        assertNull(select())
        assertNull(select(task,task.copy(brief="Different signed instruction.")))
        assertNull(select(task,unavailable=1))
    }
}
