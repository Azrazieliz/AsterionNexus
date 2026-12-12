package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorInductionTest {
    private val task = NexusCreatorTask("ccd67940-2199-4bf8-9d26-afedb74222f0", "E08", "Source study",
        listOf(NexusCreatorTask.Original("content://device/one", "Original")), null,
        1700000000000L, stage = NexusCreatorTask.Stage.PREPARED, acquire = true)
    private fun summary(t: NexusCreatorTask) = JSONObject()
        .put("profile", t.profile).put("approvalBinding", NexusCreatorFit.binding(t))
        .put("originalCount", 1).put("originalDigests", JSONArray(listOf("a".repeat(64))))
        .put("step", 16).put("steps", 16).put("parameterCount", 1024L).put("loss", 0.3)
        .put("complete", true).put("objective", "test").put("digest", "c".repeat(64))
        .put("requestSha256", "d".repeat(64)).put("inductionSupported", true).put("historical", false).put("staged", false)
    private val fit = NexusCreatorFit.read(task, summary(task))
    private val parent = checkNotNull(NexusCreatorInduction.source(task, fit))
    private fun receipt() = JSONObject().put("job", parent.child).put("profile", "E09")
        .put("component", NexusCreatorOperator.COMPONENT).put("approvalBinding",parent.approval)
        .put("parentJob", task.id).put("parentProfile", task.profile).put("parentDigest", fit.digest)
        .put("parentApprovalBinding", fit.approvalBinding).put("originalDigests", JSONArray(listOf(fit.digest)))
        .put("step", 16).put("steps", 16).put("parameterCount", 101L).put("loss", 0.8)
        .put("complete", true).put("digest", "e".repeat(64)).put("requestSha256", "f".repeat(64))
        .put("historical", false).put("staged", false)

    @Test fun noRecursiveOrIncompleteOrHistoricalOrRetargetedSource() {
        for (profile in NexusExecutableStream.roles) {
            val t = task.copy(profile = profile)
            assertEquals(profile != "E09",
                NexusCreatorInduction.source(t,NexusCreatorFit.read(t,summary(t))) != null)
        }
        assertNotEquals(parent.child, task.id)
        assertFalse(NexusCreatorInduction.candidate(task.copy(acquire = false)))
        assertNull(NexusCreatorInduction.source(task.copy(stage = NexusCreatorTask.Stage.CANCELLED),fit))
        assertNull(NexusCreatorInduction.source(task.copy(objective = "Other study"),fit))
        assertNull(NexusCreatorInduction.source(task,fit.copy(complete = false, step = 12)))
        assertNull(NexusCreatorInduction.source(task,fit.copy(historical = true)))
        assertNull(NexusCreatorInduction.source(task,fit.copy(staged = true)))
        for (key in listOf("requestSha256","historical","staged","inductionSupported")) {
            val partial = NexusCreatorFit.read(task, summary(task).apply { remove(key) })
            assertNull(NexusCreatorInduction.source(task, partial))
        }
    }

    @Test fun linkedChildCannotComeFromADifferentParentOrStandaloneCreatorStudy() {
        assertEquals(parent.child, NexusCreatorInduction.read(parent,receipt()).job)
        for (key in listOf("job","profile","component","approvalBinding","parentJob","parentProfile","parentDigest",
            "parentApprovalBinding","requestSha256","originalDigests","step","complete","parameterCount","staged","historical")) {
            assertTrue(key,runCatching { NexusCreatorInduction.read(parent,receipt().put(key,"other")) }.isFailure)
        }
        val sibling = NexusCreatorInduction.source(task, fit.copy(digest = "8".repeat(64)))!!
        assertNotEquals(sibling.child, parent.child)
        assertTrue(runCatching { NexusCreatorInduction.read(sibling, receipt()) }.isFailure)
    }

    @Test fun onlyUnfinishedNonhistoricalChildCanBeResumed() {
        assertFalse(NexusCreatorInduction.read(parent, receipt()).resumable)
        assertTrue(NexusCreatorInduction.read(parent, receipt().put("staged",true)).resumable)
        val pending = receipt().put("step",8).put("complete",false)
        assertTrue(NexusCreatorInduction.read(parent, pending).resumable)
        assertFalse(NexusCreatorInduction.read(parent, pending.put("historical",true)).resumable)
        assertFalse(NexusCreatorInduction.read(parent, pending.put("staged",true)).resumable)
        assertTrue(runCatching { NexusCreatorInduction.read(parent, receipt().put("step",12)) }.isFailure)
    }
}
