package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.imageio.ImageIO

/** Disposable source fixtures only. No asset, key, checkpoint or permit is installed. */
class NexusVisualLessonTest {
    private val p = NexusCorpusProtocol
    private val mode = NexusVisualIntake.Profile.IMAGE
    private val keys = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }
    private val owner = keys.public.encoded
    private val crop = NexusVisualLesson.Crop(6, 12, 24, 16)
    private val pixels = IntArray(24 * 16) { 0xff000000.toInt() or (it * 513) }
    private val trace = NexusVisualLesson.Line(23, 24 * 15, 0xffffcc00.toInt())
    private val recipe = NexusVisualLesson.Recipe("local/fixture", p.digest("my original"), crop, trace,
        listOf(p.digest("different original")), 1000, NexusCreatorSpans.LEGACY_BYTES)
    private fun reject(action: () -> Unit) {
        try { action(); fail("expected rejection") } catch (_: IllegalArgumentException) { }
    }

    @Test fun exactStrokeAndUnmodifiedOutsideBecomeRealTeachingDocuments() {
        val edited = NexusVisualLesson.draw(crop, pixels, trace)
        val scope = recipe.inspect(pixels, owner)
        assertEquals(NexusVisualRights.roles(mode), scope.selection.originals.map { it.role })
        for ((i, expected) in listOf(pixels, edited.after).withIndex()) {
            val raster = ImageIO.read(ByteArrayInputStream(scope.selection.originals[i].data))
            assertEquals(24, raster.width); assertEquals(16, raster.height)
            assertArrayEquals(expected, raster.getRGB(0, 0, 24, 16, null, 0, 24))
        }
        val supervision = NexusVisualIntake.document(scope.selection.originals[2].data)
        assertEquals(edited.coverage, supervision.getString("coverage"))
        assertEquals(24, edited.coverage.count { it == 'E' })
        for (i in pixels.indices) assertEquals(edited.before[i] != edited.after[i], edited.coverage[i] == 'E')
        val command = NexusVisualIntake.document(scope.selection.originals.last().data)
        assertEquals("line", command.getString("op"))
        assertEquals(0, command.getJSONArray("point").getJSONObject(0).getInt("constant"))
        assertEquals(15, command.getJSONArray("point").getJSONObject(1).getInt("constant"))
        assertTrue(scope.selection.originals.all { recipe.original in it.provenance.lineage })
        assertTrue(scope.selection.originals.map { it.provenance.identity }.distinct().size == 1)
        assertFalse(scope.pin.scope.contains(recipe.reference))
        assertEquals(scope.pin, NexusVisualLesson.Recipe.read(recipe.wire()).inspect(pixels, owner).pin)
    }

    @Test fun phoneApprovalIsForOneExactLessonAndCannotEnterNativeSamples() {
        val opened = recipe.inspect(pixels, owner)
        val proof = Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private); update(p.utf8(opened.pin.scope)); sign()
        }
        fun check(lesson: NexusVisualLesson.Recipe, at: Long = 1100L) {
            NexusVisualIntake.requireCurrent(lesson.inspect(pixels, owner).selection, owner, opened.pin, proof, at)
        }
        check(recipe)
        reject { check(recipe, recipe.expires) }
        reject { check(recipe.copy(line = trace.copy(to = trace.to + 1))) }
        reject { check(recipe.copy(original = p.digest("replacement"))) }
        reject { check(recipe.copy(reference = "other/file")) }
        reject { check(recipe.copy(crop = crop.copy(y = 3))) }
        reject { check(recipe.copy(reserved = listOf(p.digest("another reserve")))) }
        reject { check(recipe.copy(maximum = recipe.maximum * 2)) }
        val assets = listOf(File("src/main/assets"), File("app/src/main/assets"))
            .map { File(it, mode.asset) }.first { it.isFile }.readBytes()
        val request = NexusVisualIntake.request(assets, opened.selection, owner, opened.pin, proof, 1100) {}
        assertEquals(5, request.getJSONArray("samples").length())
        val wire = request.toString()
        assertFalse(wire.contains(recipe.reference))
        assertFalse(wire.contains(recipe.reserved.single()))
        assertFalse(wire.contains(p.hex(owner)))
        assertFalse(wire.contains(p.hex(proof)))
    }

    @Test fun rejectUnseenOverlapEmptyEditsAndTamperedResume() {
        reject { recipe.copy(reserved = listOf(recipe.original)) }
        reject { recipe.copy(reserved = emptyList()) }
        reject { recipe.copy(reserved = recipe.reserved + recipe.reserved) }
        val source = recipe.inspect(pixels, owner).selection.originals.first().provenance.sha256
        reject { recipe.copy(reserved = listOf(source)).inspect(pixels, owner) }
        reject { recipe.inspect(IntArray(pixels.size) { trace.color }, owner) }
        reject { recipe.copy(line = trace.copy(to = pixels.size)).inspect(pixels, owner) }
        reject { NexusVisualLesson.Recipe.read(recipe.wire().put("role", "evaluator")) }
        reject { NexusVisualLesson.Recipe.read(JSONObject(recipe.wire().toString()).put("profile", "E02")) }
    }
}
