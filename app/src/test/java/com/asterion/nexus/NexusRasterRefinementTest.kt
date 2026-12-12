package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature

/** Neutral wire-routing fixtures. These are not measurements, production
 * keys, an authorized review or evidence of any image-generation quality. */
class NexusRasterRefinementTest {
    private val p = NexusCorpusProtocol
    private val revision = p.digest("test revision")

    private fun pin(id: String) = JSONObject().put("namespace", "fixture").put("revision", revision).put("object", id)
    private fun output(id: String) = pin(id).put("resource", "$id.png").put("construction", "$id-construction")
        .put("sha256", p.digest("fixture $id"))
    private fun raw() = output("raw").put("replacement", "not-authorized")
    private fun inspection(profile: String) = pin("root").put("profile", profile)
    private fun snapshot(ids: List<String>) = JSONObject().put("rawBaseline", raw())
        .put("candidates", JSONArray(ids.map(::pin)))
    private fun visible(profile: String, vararg ids: String) =
        NexusRasterRefinement.visible(inspection(profile), snapshot(ids.toList()).toString())

    private fun pair(profile: String, id: String, enlarged: Boolean = false): JSONObject {
        val extent = JSONArray(if (enlarged) listOf(128, 48) else listOf(64, 24))
        return JSONObject().put("schema", "asterion.retained-raster-refinement-comparison/1")
            .put("profile", profile).put("extent", extent).put("rawBaseline", raw()).put("candidate", output(id))
            .put("selected", JSONObject().put("object", "raw").put("sha256", p.digest("fixture raw")))
            .put("requiredEvidence", JSONObject().put("actualDecodedSamples", true)
                .put("independentlyFrozenEditableRegion", true).put("exactProtectedAlphaAndColorPreservation", true)
                .put("strictReferenceImprovement", true))
            .put("comparisonState", "requires-independent-measurement")
            .put("candidatePromoted", false).put("canonicalPublication", false).also {
                if (enlarged) it.put("comparisonGrid", JSONObject()
                    .put("schema", "asterion.retained-raster-evaluation-grid/1")
                    .put("rawProjection", "source-centre-nearest").put("candidateProjection", "identity-oriented-rgba16")
                    .put("sourceExtent", JSONArray(listOf(64, 24))).put("targetExtent", extent))
            }
    }
    private fun rejects(block: () -> Unit) = assertTrue(runCatching { block() }.isFailure)

    @Test fun reopensEveryVisibleObjectByReadOnlyNativeAlias() {
        for (profile in listOf("E01", "E02")) {
            val cohort = visible(profile, "left", "right")
            val opened = arrayListOf<String>()
            val comparison = cohort.inspect({}) { text ->
                val request = JSONObject(text)
                assertEquals("nativeRefinementComparison", request.get("method"))
                assertEquals("prepareIndependentComparison", request.get("operation"))
                assertEquals("fixture", request.get("namespace"))
                assertEquals("raw", request.get("object"))
                assertEquals(revision, request.get("expected"))
                assertEquals(revision, request.get("revision"))
                val id = request.getString("candidateObject")
                opened += id
                pair(profile, id, true).toString()
            }
            assertEquals(listOf("left", "right"), opened)
            assertEquals(listOf(128L, 48L), comparison.canvas)
            val read = JSONObject(comparison.document)
            assertEquals(false, read.get("canonicalPublication"))
            assertEquals(false, read.get("measurementIncluded"))
            assertEquals(2, read.getJSONArray("pairs").length())
            for ((i, id) in opened.withIndex()) assertTrue(p.same(pair(profile, id, true),
                read.getJSONArray("pairs").getJSONObject(i)))
        }
    }

    @Test fun staleForeignDuplicateOrIncompleteViewsNeverEnterReview() {
        for (ids in listOf(emptyList(), listOf("raw"), listOf("a", "a"), List(7) { it.toString() }))
            rejects { visible("E01", *ids.toTypedArray()) }
        rejects { visible("E04", "a") }
        val snap = snapshot(listOf("a"))
        val row = snap.getJSONArray("candidates").getJSONObject(0)
        row.put("hostView", true)
        rejects { NexusRasterRefinement.visible(inspection("E01"), snap.toString()) }
        row.remove("hostView")
        row.put("revision", p.digest("another revision"))
        rejects { NexusRasterRefinement.visible(inspection("E01"), snap.toString()) }
        assertNotEquals(visible("E01", "one"), visible("E01", "two"))
    }

    @Test fun admissionRejectsSubstitutionsCanonicalWritesOrEarlyPromotion() {
        val cohort = visible("E02", "one")
        val modifications: List<(JSONObject) -> Unit> = listOf(
            { it.put("metadata", "not a pair") },
            { it.getJSONObject("requiredEvidence").put("actualDecodedSamples", false) },
            { it.getJSONObject("rawBaseline").put("extra", "unrelated") },
            { it.getJSONObject("rawBaseline").put("replacement", "authorized") },
            { it.getJSONObject("rawBaseline").put("sha256", p.digest("other")) },
            { it.getJSONObject("rawBaseline").put("construction", "unrelated") },
            { it.getJSONObject("candidate").put("resource", "raw.png") },
            { it.getJSONObject("candidate").put("object", "other") },
            { it.getJSONObject("candidate").put("namespace", "elsewhere") },
            { it.getJSONObject("selected").put("object", "one") },
            { it.put("candidatePromoted", true) },
            { it.put("canonicalPublication", true) },
            { it.put("profile", "E01") },
            { it.put("extent", JSONArray(listOf(-1, 0))) }
        )
        for (change in modifications) rejects {
            cohort.inspect({}) { pair("E02", "one").also(change).toString() }
        }
    }

    @Test fun exactByteTieStillDefaultsToOriginalAndCannotInventAWinner() {
        val report = visible("E01", "a").inspect({}) {
            val result = pair("E01", "a")
            result.getJSONObject("candidate").put("sha256", p.digest("fixture raw"))
            result.put("comparisonState", "exact-encoded-tie").toString()
        }
        assertEquals(report.view.raw.sha, report.members.single().sha)
        assertEquals(24_576L, report.maximumBytes)
    }

    @Test fun gridMixAndCancellationNeverReturnAPartialCohort() {
        val cohort = visible("E01", "one", "two")
        rejects { cohort.inspect({}) { text ->
            val id = JSONObject(text).getString("candidateObject")
            pair("E01", id, id == "two").toString()
        } }
        rejects { cohort.inspect({}) {
            val p = pair("E01", "one", true)
            p.getJSONObject("comparisonGrid").put("sourceExtent", JSONArray(listOf(64, 21)))
            p.toString()
        } }
        var called = 0
        rejects { cohort.inspect({ check(called == 0) }) { called++; pair("E01", "one").toString() } }
        assertEquals(1, called)
    }

    // Exercise structural routing using ephemeral test signatures over
    // deliberately non-runtime messages. Only Files can authenticate a proof.
    private fun testKey() = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private fun pub(key: KeyPair) = p.hex(key.public.encoded.takeLast(32).toByteArray())
    private fun envelope(body: JSONObject, key: KeyPair): JSONObject {
        val sig = Signature.getInstance("Ed25519")
        sig.initSign(key.private)
        sig.update(p.utf8("routing-only-test:" + p.canonical(body)))
        return JSONObject().put("body", body).put("proof",
            JSONObject().put("publicKey", pub(key)).put("signature", p.hex(sig.sign())))
    }
    private fun selection(ids: List<String>): JSONObject {
        val reviewer = testKey()
        val policy = JSONObject().put("schema", "asterion.retained-raster-refinement-policy/1")
            .put("profile", "E01").put("reviewerKey", pub(reviewer)).put("reviewerNamespace", "independent")
            .put("extent", JSONArray(listOf(64, 24))).put("rawBaseline", raw())
        val wire = pin("raw").put("method", "nativeResultCorrection").put("refinementPolicy", envelope(policy, testKey()))
        val rows = ids.map { id ->
            val review = JSONObject().put("schema", "asterion.retained-raster-refinement-review/1")
            JSONObject().put("candidateObject", id).put("refinementReview", envelope(review, reviewer))
        }
        return if (ids.size == 1) wire.put("operation", "selectIndependentRefinement")
            .put("candidateObject", ids.single()).put("refinementReview", rows.single().get("refinementReview"))
        else wire.put("operation", "selectIndependentRefinementSet").put("refinementCandidates", JSONArray(rows))
    }

    @Test fun hostOnlyRoutesExactProofSetsAndNeverAnInstructionOrSubset() {
        val report = visible("E01", "a", "b").inspect({}) {
            pair("E01", JSONObject(it).getString("candidateObject")).toString()
        }
        assertEquals(98_304L, report.maximumBytes)
        val complete = selection(listOf("b", "a"))
        assertTrue(p.same(complete, JSONObject(report.delivery(complete))))
        rejects { report.delivery(selection(listOf("a"))) }
        rejects { report.delivery(selection(listOf("b", "b"))) }
        rejects { report.delivery(selection(listOf("b", "other"))) }
        rejects { report.delivery(p.copy(complete).put("operation", "invoke")) }
        rejects { report.delivery(p.copy(complete).put("updateViewSelection", true)) }
        rejects { report.delivery(p.copy(complete).put("object", "switched")) }
        val changed = p.copy(complete)
        changed.getJSONObject("refinementPolicy").getJSONObject("body").put("profile", "E02")
        rejects { report.delivery(changed) }
    }

    @Test fun singleDeliveryRequiresIndependentSignerAndExactCanvas() {
        val report = visible("E01", "a").inspect({}) { pair("E01", "a").toString() }
        val single = selection(listOf("a"))
        assertTrue(p.same(single, JSONObject(report.delivery(single))))
        rejects { report.delivery(p.copy(single).put("candidateObject", "b")) }
        val changed = p.copy(single)
        changed.getJSONObject("refinementPolicy").getJSONObject("body").put("extent", JSONArray(listOf(65, 24)))
        rejects { report.delivery(changed) }
        val invalid = p.copy(single)
        invalid.getJSONObject("refinementReview").getJSONObject("proof").put("signature", "missing")
        rejects { report.delivery(invalid) }
        single.getJSONObject("refinementReview").put("proof", single.getJSONObject("refinementPolicy").get("proof"))
        rejects { report.delivery(single) }
    }
}
