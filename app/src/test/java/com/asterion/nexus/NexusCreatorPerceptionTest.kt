package com.asterion.nexus

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorPerceptionTest {
    private val job = "bbd37822-120f-4690-8d15-c4f71fc25fce"
    private val p = NexusCorpusProtocol
    private val fixture = NexusCreatorCoreTest()
    private fun sha(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    internal fun archive(fault: String = ""): ByteArray {
        val n = 32
        val image = fixture.fixturePng(IntArray(n*n) {
            val x = it % n; val y = it / n
            if (x in 8..23 && y in 4..27) 0xf6a24e + x else 0x233d68 + y
        },n,n)
        val width = if (fault == "extent") n/2 else n
        val pixels = IntArray(width*n) {
            val x = it % width; val y = it / width
            val inside = x in 8..23 && y in 4..27
            if (inside != (fault == "alternate") || fault == "full") 0xffffff else 0
        }
        if (fault == "grey") pixels[127] = 0x888888
        val mask = if (fault == "self") image else fixture.fixturePng(pixels,width,n)
        val partition = if (fault == "review") "evaluation" else "construction"
        val binding = "nexus.subject-mask/1\n$partition;learningAllowed=true;sealedTruth=false\n" +
            sha(image) + "  image.png\n" + sha(mask) + "  subject-mask.png\n"
        val raw = ByteArrayOutputStream()
        ZipOutputStream(raw).use { zip ->
            fun add(key: String, data: ByteArray) {
                zip.putNextEntry(ZipEntry(key).apply { time = 1700000000000L })
                zip.write(data)
                zip.closeEntry()
            }
            add("construction.txt",binding.toByteArray())
            add("subject-mask.png",if (fault == "stale") mask + 0.toByte() else mask)
            add("image.png",image)
            if (fault == "extra") add("review.json","{}".toByteArray())
        }
        return raw.toByteArray()
    }

    internal fun request(bytes: ByteArray, id: String = job, pin: String = sha(bytes), check: () -> Unit = {}): JSONObject {
        val author = NexusCreatorCurriculum(id,"E08",p.digest("neutral subject study"),1)
        author.add(pin) { count,emit ->
            author.perception(pin,bytes,count,{ error("No fallback") },fixture::decodeFixturePng,check,emit)
        }
        return author.request()
    }

    @Test fun changingOnlySubjectSupportCannotChangeImageInputsOrConditioning() {
        val bytes = archive()
        val a = request(bytes)
        val b = request(archive("alternate"))
        val arch = a.getJSONObject("proposal").getJSONObject("architecture")
        val src = arch.getJSONObject("source")
        assertEquals("image",src.getString("imageScope"))
        assertEquals("subject",src.getString("maskScope"))
        assertEquals("construction",src.getString("partition"))
        val windows = src.getJSONArray("subjectWindows")
        assertEquals(16,windows.length())
        for (i in 0 until 16) {
            val window = windows.getJSONObject(i)
            val sample = a.getJSONArray("samples").getJSONObject(i)
            val x = sample.getJSONObject("fields")
            val y = b.getJSONArray("samples").getJSONObject(i).getJSONObject("fields")
            assertEquals(sha(bytes),window.getString("sourceSha256"))
            assertEquals(sha(bytes),sample.getJSONArray("evidence").getString(0))
            assertTrue(p.same(x.getJSONObject("input"),y.getJSONObject("input")))
            assertTrue(p.same(x.getJSONObject("native"),y.getJSONObject("native")))
            val mask = x.getJSONObject("target").getJSONArray("values")
            val alternate = y.getJSONObject("target").getJSONArray("values")
            assertEquals(64,mask.length())
            for (j in 0 until 64) {
                assertEquals(if (j%8 in 2..5 && j/8 in 1..6) 1 else 0,mask.getInt(j))
                assertEquals(1-mask.getInt(j),alternate.getInt(j))
            }
        }
        val graph = arch.getJSONObject("programs").getJSONObject(src.getString("task"))
        assertEquals("perception",graph.getString("entry"))
        // All 50 reachable nodes and 43 slots checked against Files' portable perception lowering.
        assertEquals("a97f70711f7340ade4b7d50501ad83c6873b72b612b8bdccf481dbb4f0070cbc",p.digest(graph))
        assertEquals(setOf("image","native"),graph.getJSONObject("inputs").keys().asSequence().toSet())
        assertEquals(setOf("mask_logits"),graph.getJSONObject("outputs").keys().asSequence().toSet())
        val stage = a.getJSONObject("proposal").getJSONObject("acquisition").getJSONArray("stages").getJSONObject(0)
        val objective = stage.getJSONArray("objectives").getJSONObject(0)
        assertEquals("mask_logits",objective.getString("output"))
        assertEquals("binary_cross_entropy",objective.getString("kind"))
        assertEquals("target",objective.getString("target"))
    }

    @Test fun downstreamStudyChecksTheExactMaskPathAndItsScope() {
        val dir = java.nio.file.Files.createTempDirectory("creator-operator-mask").toFile().canonicalFile
        try {
            val retained = NexusCreatorSpans(dir).stage(request(archive())) {}
            assertTrue(NexusCreatorOperator.eligible(retained))
            val reopened = JSONObject(p.canonical(retained))
            assertTrue(NexusCreatorOperator.eligible(reopened))
            val architecture = reopened.getJSONObject("proposal").getJSONObject("architecture")
            val source = architecture.getJSONObject("source")
            source.put("maskScope","image")
            assertFalse(NexusCreatorOperator.eligible(reopened))
            source.put("maskScope","subject")
            val graph = architecture.getJSONObject("programs").getJSONObject(source.getString("task"))
            val norm = graph.getJSONArray("nodes").getJSONObject(1).getJSONObject("attrs")
            norm.put("epsilon",1.01e-5)
            assertFalse(NexusCreatorOperator.eligible(reopened))
            norm.put("epsilon",1e-5)
            assertTrue(NexusCreatorOperator.eligible(reopened))
            graph.getJSONArray("nodes").getJSONObject(0).put("op","expand")
            assertFalse(NexusCreatorOperator.eligible(reopened))
        } finally { dir.deleteRecursively() }
    }

    @Test fun rejectUnboundReviewsMissingSupportAndWrongRegistration() {
        for (fault in listOf("review","extent","grey","self","full","extra","stale"))
            assertTrue(fault,runCatching { request(archive(fault)) }.isFailure)
        assertTrue(runCatching { request(archive(),pin = p.digest("different")) }.isFailure)
        assertTrue(runCatching { request(archive(),check = { throw InterruptedException() }) }
            .exceptionOrNull() is InterruptedException)
    }

    @Test fun plainImageAndSubjectStudiesCannotBorrowEachOthersInputs() {
        val pair = archive()
        val sheet = fixture.fixturePng(IntArray(64) { it * 0x020304 },8,8)
        for (order in listOf(listOf(pair,sheet),listOf(sheet,pair),listOf(pair,archive("alternate")))) {
            val author = NexusCreatorCurriculum(job,"E08",p.digest("mixed"),2)
            for ((i,bytes) in order.withIndex()) {
                val pin = sha(bytes)
                val attempt = runCatching {
                    author.add(pin) { count,emit ->
                        author.perception(pin,bytes,count,{ img ->
                            NexusCreatorExamples.Pixels(8,8,fixture.decodeFixturePng(img,8,8))
                        },fixture::decodeFixturePng,{},emit)
                    }
                }
                if (i == 0) attempt.getOrThrow() else assertTrue(attempt.isFailure)
            }
        }
    }
}
