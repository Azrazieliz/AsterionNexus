package com.asterion.nexus

import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorOperatorTest {
    private val p = NexusCorpusProtocol
    private val operator = NexusCreatorOperator
    private val id = "bbd37822-120f-4690-8d15-c4f71fc25fce"
    private val binding = p.digest("synthetic host")
    private val digest = p.digest("synthetic progress")
    private val revision = p.digest("synthetic enrollment")
    private val source = NexusCreatorOperator.Source(id,"E07",binding,digest,revision)

    @Test fun everyParentFieldBindsTheOnlyResumableLeaf() {
        val variants = listOf(source.copy(job = "2c28f10e-cfaf-447b-89b7-1c28816b96ff"), source.copy(profile = "E01"),
            source.copy(binding = revision),source.copy(digest = binding),source.copy(requestSha = digest))
        assertEquals(source.child,source.copy().child)
        assertEquals(4,java.util.UUID.fromString(source.child).version())
        assertNotEquals(id,source.child)
        assertTrue(variants.all { it.approval != source.approval && it.child != source.child })
        assertTrue(runCatching { source.copy(binding = "not-a-hash") }.isFailure)
        for (profile in listOf("E09","K01","K06","E1","E00","E10"))
            assertTrue(runCatching { source.copy(profile = profile) }.isFailure)
    }

    @Test fun ownedCreatorTopologyHasAllFiveTrainableObjectivesButNoEnrollmentOrEffect() {
        val proposal = operator.proposal(source)
        assertFalse(proposal.has("authority"))
        assertFalse(proposal.has("samples"))
        val arch = proposal.getJSONObject("architecture")
        val owner = arch.getJSONObject("source")
        assertTrue(p.same(owner.getJSONObject("traceSource"),source.identity()))
        assertEquals(source.approval,owner.getString("approvalBinding"))
        val graph = arch.getJSONObject("programs").getJSONObject(operator.TASK)
        // Independently compared to pinned Files portable.lower("creator")
        // with the owned_name lowering provenance removed from descriptors.
        assertEquals("5b28010670355eda5be86b9c3c059e2e14db1bfcac49e0b5d4b32dfa4625645f",p.digest(graph))
        val boundaries = arch.getJSONObject("boundaries").getJSONObject(operator.TASK)
        assertEquals(0,boundaries.getJSONArray("effects").length())
        val objective = proposal.getJSONObject("acquisition").getJSONArray("stages").getJSONObject(0)
        val rows = objective.getJSONArray("objectives")
        val expected = mapOf("logits" to "cross_entropy", "family" to "cross_entropy",
            "parameters" to "mse", "obligations" to "mse", "resource_prediction" to "mse")
        assertEquals(operator.TASK,objective.getString("entry"))
        assertEquals(expected.keys,boundaries.getJSONObject("outputs").keys().asSequence().toSet())
        assertEquals(expected,(0 until rows.length()).associate {
            val row = rows.getJSONObject(it)
            row.getString("output") to row.getString("kind")
        })
        val params = arch.getJSONObject("parameters")
        assertEquals(25,params.length())
        assertTrue(params.keys().asSequence().all { params.getJSONObject(it).get("trainable") == true })
    }

    @Test fun onlyLocalConstructionStudiesWithoutSealedTruthAreAdmissible() {
        val dir = Files.createTempDirectory("creator-operator-source").toFile().canonicalFile
        try {
            for (profile in listOf("E07","E09")) {
                val text = "{\"subject\":\"A sufficiently long synthetic sentence\"}"
                val author = NexusCreatorCurriculum(id,profile,binding,1)
                author.add(p.digest(text)) { n,emit -> NexusCreatorExamples.text(p.utf8(text),profile == "E09",n,emit) }
                val request = author.request()
                assertFalse(operator.eligible(request))
                val stored = NexusCreatorSpans(dir).stage(request) {}
                assertEquals(profile == "E07",operator.eligible(stored))
                if (profile == "E09") continue
                fun altered(block: (JSONObject) -> Unit) =
                    assertFalse(operator.eligible(p.copy(stored).also(block)))
                altered { it.getJSONObject("authority").put("sealedTruth",true) }
                altered { it.getJSONObject("authority").put("learningAllowed",false) }
                altered { it.getJSONObject("authority").put("partition","evaluation") }
                altered { it.getJSONObject("proposal").getJSONObject("architecture")
                    .getJSONObject("source").put("preparation","other") }
                altered { it.getJSONObject("proposal").getJSONObject("architecture")
                    .getJSONObject("programs").getJSONObject("writing.next-literal")
                    .getJSONArray("nodes").getJSONObject(0).put("op","unknown") }
            }
        } finally { dir.deleteRecursively() }
    }
}
