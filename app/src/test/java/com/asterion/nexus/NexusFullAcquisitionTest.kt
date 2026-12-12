package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NexusFullAcquisitionTest {
    @get:Rule val folder = TemporaryFolder()
    private val host = NexusFullAcquisition
    private fun refuses(block: () -> Unit) {
        try { block(); fail("Expected refusal") } catch (_: IllegalArgumentException) { }
        catch (_: NexusCorpusProtocol.Denied) { }
    }

    @Test fun exactSymbolicManifestSurvivesFreshStagingAndNoRepairOnReplay() {
        val visual = NexusVisualIntakeTest()
        for (reviewed in listOf(visual.request(NexusVisualIntake.Profile.IMAGE),
                visual.request(NexusVisualIntake.Profile.RADIOMETRIC), NexusSoundIntakeTest().request())) {
            val route = checkNotNull(host.route(reviewed.getString("profile")))
            val job = reviewed.getString("job")
            host.admit(reviewed,route,job,false)
            val expected = host.manifest(reviewed)
            val spans = NexusCreatorSpans(folder.newFolder(route.profile))
            val staged = spans.stage(reviewed) {}
            spans.recheck(staged)
            host.admit(staged,route,job,true)
            assertArrayEquals(expected,NexusSymbolicRequest.encode(staged))
            host.admit(JSONObject(expected.toString(Charsets.UTF_8)),route,job,true)
            refuses { host.admit(staged,route,job,true,"1".repeat(64)) }
            staged.getJSONArray("samples").getJSONObject(0).put("stage","stage-1")
            refuses { host.admit(staged,route,job,true) }
            val row = reviewed.getJSONArray("samples").getJSONObject(0)
            row.put("change",true)
            assertFalse(expected.contentEquals(host.manifest(reviewed)))
        }
    }

    @Test fun voiceProjectionIsRestrictedToExactDigestBoundObservations() {
        val route = checkNotNull(host.route("E06"))
        assertEquals(listOf("speech-transcription","acoustic-alignment","waveform-codec"), listOf(4,5,7).map { route.roles[it] })
        for (i in listOf(4,5,7)) {
            val codec = i == 7
            val voice = JSONObject().put("waveHex","57415645")
            val pins = mutableListOf(NexusCorpusProtocol.digest("WAVE"))
            if (!codec) {
                voice.put("annotationUtf8","{}")
                pins.add(NexusCorpusProtocol.digest("{}"))
            }
            val row = JSONObject().put("stage","stage-$i").put("voice",voice).put("evidence",JSONArray(pins))
            host.voiceObservation(row,pins,codec)
            refuses { host.voiceObservation(row,pins,!codec) }
            row.put("fields",JSONObject())
            refuses { host.voiceObservation(row,pins,codec) }
            row.remove("fields")
            voice.put("waveHex","57415646")
            refuses { host.voiceObservation(row,pins,codec) }
            voice.put("waveHex","57415645").put("annotationUtf8","[]")
            refuses { host.voiceObservation(row,pins,codec) }
        }
    }

    @Test fun cursorChecksCoverEveryApprovedSliceAndRejectGlobalIndicesOrBrokenPrior() {
        for (profile in listOf("E01","E02","E03","E04","E05","E06","E08","E09")) {
            val route = checkNotNull(host.route(profile))
            val roots = route.roles.indices.map { NexusCorpusProtocol.digest("original-$it") }
            val selection = JSONObject().put("job","synthetic")
                .put("samples",JSONArray(route.roles.indices.map { JSONObject().put("stage","stage-$it")
                    .put("evidence",JSONArray(listOf(roots[it]))) }))
                .put("proposal",JSONObject().put("architecture",JSONObject().put("parameters",JSONObject().put("a",1))))
            for (step in route.slice..route.steps step route.slice) {
                val index = (step - 1) % route.roles.size
                val cursors = JSONObject()
                repeat(step) { i ->
                    val stage = "stage-" + i % route.roles.size
                    cursors.put(stage,cursors.optInt(stage,0)+1)
                }
                for (i in route.roles.indices) if (!cursors.has("stage-$i")) cursors.put("stage-$i",0)
                val prior = if (step == route.slice) null else "prior"
                val last = JSONObject().put("stage","stage-$index").put("step",step).put("sample",0)
                    .put("loss",0.125).put("gradientNorm",0.25).put("evidence",JSONArray(listOf(roots[index])))
                val record = JSONObject().put("job","synthetic").put("profile",profile).put("complete",step==route.steps)
                    .put("schema","asterion.initial-native-progress/2").put("storage","native-spans")
                    .put("maximumStorageBytes",NexusCreatorSpans.MAX_BYTES).put("phase","private-component-acquisition")
                    .put("acquisitionPerformed",true).put("requestSha256","request").put("sourceRevision","request")
                    .put("signerSha256","key").put("previousSha256",prior ?: JSONObject.NULL)
                    .put("checkpoint",JSONObject().put("step",step).put("sourceRevision","request")
                        .put("cursors",cursors).put("parameters",JSONObject().put("a",1)))
                    .put("last",last).put("gradientMovement",true).put("changedParameters",JSONArray(listOf("a")))
                    .put("movedParameters",JSONArray(listOf("a"))).put("tensorSha256",JSONObject().put("a","9".repeat(64)))
                for (flag in listOf("qualityVerified","packageCreated","accepted","canonicalWrite","sealedTruthConsumed"))
                    record.put(flag,false)
                fun verify() = host.checkpoint(route,selection,record,step,"request","key",prior)
                verify()
                last.put("sample",step)
                refuses { verify() }
                last.put("sample",0)
                record.put("previousSha256","changed")
                refuses { verify() }
                record.put("previousSha256",prior ?: JSONObject.NULL)
                cursors.put("stage-0",0)
                refuses { verify() }
            }
        }
        assertNull(host.route("E07"))
        assertEquals(NexusCreatorIntake.roles, checkNotNull(host.route("E09")).roles)
    }
}
