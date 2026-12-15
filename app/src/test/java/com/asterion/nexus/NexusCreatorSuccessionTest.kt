package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorSuccessionTest {
    private val policy = NexusCreatorSuccession
    private val p = NexusCorpusProtocol
    private fun h(label: String) = p.digest(label)
    private fun grant() = JSONObject().put("profile","E09").put("follow",true).put("maximumTrials",3)
        .put("round",1).put("id","campaign").put(policy.FIELD,policy.POLICY)

    @Test fun anEarlierFollowUpOrAnotherProfileCannotAcquireSuccessionAuthority() {
        val old = grant().apply { remove(policy.FIELD) }
        assertFalse(policy.enabled(old))
        assertTrue(policy.enabled(grant()))
        assertFalse(policy.enabled(grant().put("round",3)))
        for (row in listOf(grant().put("round",4), grant().put("profile","E07"),
            grant().put("follow",false), grant().put(policy.FIELD,"unknown"))) {
            assertTrue(runCatching { policy.enabled(row) }.isFailure)
        }
    }

    @Test fun onlyACompleteMatchedMonitorCanEnableFurtherLearning() {
        fun observation() = JSONObject().put("revision","r").put("regressions",JSONArray())
            .put(NexusProductionHistory.FIELD, JSONObject().put("candidateSha256",h("trial"))
                .put("certificate",h("cert")).put("allocation",h("allocation")).put("historical",true)
                .put("published",false).put("status","unchanged").put("arms",4).put("arm",3)
                .put("index",0).put("receipt",h("receipt")))
        fun good(row: JSONObject) = policy.preserved(row,h("trial"),"r",h("cert"),h("allocation"),4)
        assertTrue(good(observation()))
        assertFalse(good(observation().put("restored",h("old"))))
        assertFalse(good(observation().put("regressions",JSONArray().put("loss"))))
        assertFalse(good(observation().apply { remove(NexusProductionHistory.FIELD) }))
        for ((key, value) in listOf("arm" to 1, "arms" to 2, "exhausted" to true, "published" to true,
                "status" to "control-drift", "status" to "interrupted", "status" to "regression",
                "status" to "incomplete", "certificate" to h("other"), "allocation" to h("other"))) {
            val changed = observation()
            changed.getJSONObject(NexusProductionHistory.FIELD).put(key,value)
            assertFalse(good(changed))
        }
    }

    private fun origin(i: Int) = JSONObject().put("baseline",h("candidate$i")).put("parent",h("checkpoint$i"))
        .put("request",h("request$i")).put("revision",h("revision$i")).put("identity","identity")
        .put("trust",h("trust")).put("namespace","namespace").put("interpreter",h("writing"))
        .put("focus","").put("expansion","").put("intervention","")

    private fun round(state: JSONObject, i: Int, change: (JSONObject,JSONObject) -> Unit = { _,_ -> }): JSONObject {
        val child = origin(i)
        val parent = origin(i-1)
        val trial = h("candidate$i")
        val cert = h("cert$i")
        val job = p.copy(state).put("phase","monitoring").put("trial",trial).put("certificate",cert)
            .put("checkpoint",h("checkpoint$i")).put("request",h("request$i")).put("comparison",h("suite$i"))
            .put("settings",JSONObject().put("oneUse",true)).put("storage",1234).put("approval",h("approval$i"))
            .put("job","job$i").put("originals",JSONArray().put(h("original$i"))).put("lastSlice",JSONObject())
            .put("visualLocator",h("opening$i"))
        val proof = JSONObject().put("activation","whole_revision").put("candidateSha256",trial)
            .put("baselineSha256",parent.getString("baseline")).put("candidate",child.getString("revision"))
            .put("baseline",parent.getString("revision")).put("namespace","namespace").put("certificateDigest",cert)
            .put("scope",JSONArray().put(NexusCreatorReview.ROLE)).put("reviewDigest",h("review$i"))
            .put("contractDigest",h("contract$i")).put("dependenciesBefore",JSONObject().put("E07",h("writing")))
            .put("dependenciesAfter",JSONObject().put("E07",h("writing")))
            .put("productionMatrix",JSONObject().put("allocation",h("allocation$i")))
        val report = JSONObject().put("state","beneficial").put("profile","E09").put("candidate",trial)
            .put("afterRevision",child.getString("revision")).put("specification",h("suite$i"))
            .put("baseline",parent.getString("baseline")).put("parentCheckpoint",parent.getString("parent"))
            .put("checkpoint",child.getString("parent")).put("qualification",JSONObject().put("verification",proof))
        val receipt = JSONObject().put("schema","nexus.campaign-replay/1").put("profile","E09")
            .put("candidate",trial).put("token",h("campaign/$trial/$cert")).put("report",NexusComparisonRecord.digest(report))
            .put("observation",h("observation$i")).put(policy.FIELD,JSONObject().put("schema",policy.POLICY)
                .put("campaign","campaign").put("round",i).put("request",h("request$i"))
                .put("checkpoint",child.getString("parent")).put("certificate",cert))
        change(child,receipt)
        return policy.next(job,child,report,receipt)
    }

    @Test fun tornHandoffIsDeterministicAndAThirdTrialStartsOnTheSecondAcceptedChild() {
        val state = grant().put("origin",origin(0))
        val second = round(state,1)
        assertTrue(p.same(second,round(state,1)))
        assertEquals(1,state.getInt("round"))
        val third = round(second,2)
        assertEquals(3,third.getInt("round"))
        assertTrue(p.same(origin(2),third.getJSONObject("origin")))
        assertEquals(2,third.getJSONArray("previousTrials").length())
        assertEquals(h("candidate2"),third.getJSONObject("monitoredParent").getString("trial"))
        assertEquals(2,third.getJSONArray("used").length())
        assertEquals(0,third.getJSONObject("settings").length())
        for (key in listOf("job","certificate","comparison","lastSlice","visualLocator","originals","storage"))
            assertFalse(third.has(key))
        assertTrue(runCatching { round(third,3) }.isFailure)
        for (key in listOf("interpreter","namespace","trust","request","parent","baseline"))
            assertTrue(runCatching { round(state,1) { child,_ -> child.put(key,h("unexpected")) } }.isFailure)
        for (key in listOf("candidate","report","token"))
            assertTrue(runCatching { round(state,1) { _,receipt -> receipt.put(key,h("unexpected")) } }.isFailure)
    }
}
