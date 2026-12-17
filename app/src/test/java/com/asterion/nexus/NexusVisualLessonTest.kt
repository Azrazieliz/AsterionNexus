package com.asterion.nexus

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.zip.InflaterInputStream
import java.util.zip.CRC32
import kotlin.math.roundToInt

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

    @Test fun wholePicturesUseTheRealGridContractWithoutNewCropOrImplicitUpscaling() {
        val frame = NexusVisualFrame(128, 64)
        val grid = frame.grid()
        assertEquals(NexusVisualLesson.Crop(0, 0, 128, 64), grid)
        val source = IntArray(128 * 64) { it * 65537 }
        assertArrayEquals(source, frame.project(grid, {}) { x, y, w, h, out ->
            assertEquals(listOf(0, 0, 128, 64), listOf(x, y, w, h))
            source.copyInto(out)
        })
        val wide = NexusVisualFrame(3840, 2160)
        val next = wide.grid(32, 32)
        assertTrue(next.width > 32 && next.height > 32 && next.width * next.height <= 8192)
        assertEquals(NexusVisualLesson.Crop(0, 0, 32, 32), wide.grid(32, 32, fixed = true))
        reject { frame.grid(64, 80) }
        reject { frame.check(grid.copy(x = 1)) }
        reject { NexusVisualFrame(16, 16).check(grid) }
        reject { NexusVisualFrame(Int.MAX_VALUE, Int.MAX_VALUE) }
        val odd = NexusVisualFrame(219, 205)
        val start = odd.grid()
        var area = start
        while (area.x + area.width < odd.width || area.y + area.height < odd.height) {
            val moved = odd.move(area, 1, 1)
            assertTrue(moved != area && moved.x <= area.x + area.width && moved.y <= area.y + area.height)
            area = moved
        }
        assertEquals(odd.width, area.x + area.width)
        assertEquals(odd.height, area.y + area.height)
        assertEquals(area, odd.move(area, 1, 1))
    }

    @Test fun streamingReductionCoversBothSeamsAndEveryEdgeWithoutUsingTransparentRgb() {
        val frame = NexusVisualFrame(2051, 259)
        val grid = frame.grid()
        val seen = BooleanArray(frame.width * frame.height)
        val ink = 0xff335577.toInt()
        var reads = 0
        val reduced = frame.project(grid, {}) { x, y, w, h, out ->
            assertTrue(out.size <= 512 * 1024)
            reads++
            for (row in 0 until h) for (column in 0 until w) {
                val at = (row + y) * frame.width + column + x
                assertFalse(seen[at])
                seen[at] = true
                out[row * w + column] = ink
            }
        }
        assertTrue(reads > 1 && seen.all { it })
        assertTrue(reduced.all { it == ink })
        val alpha = NexusVisualFrame(32, 16).project(NexusVisualLesson.Crop(0, 0, 16, 16), {}) { _, _, _, _, out ->
            for (i in out.indices) out[i] = if (i % 2 == 0) 0x00ffffff else ink
        }
        assertTrue(alpha.all { it == 0x80335577.toInt() })
        var blocks = 0
        reject {
            frame.project(grid, { require(blocks == 0) }) { _, _, _, _, _ -> blocks++ }
        }
        assertEquals(1, blocks)
    }

    @Test fun wholePicturePermissionCannotBeSubstitutedForLegacyDetailOrAnotherFrame() {
        val local = recipe.copy(crop = crop.copy(x = 0, y = 0))
        assertFalse(local.wire().has("frame"))
        assertEquals(local, NexusVisualLesson.Recipe.read(local.wire()))
        val whole = local.copy(frame = NexusVisualFrame(48, 32))
        assertEquals(whole, NexusVisualLesson.Recipe.read(whole.wire()))
        val opened = whole.inspect(pixels, owner)
        assertNotEquals(local.inspect(pixels, owner).pin, opened.pin)
        val proof = Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private); update(p.utf8(opened.pin.scope)); sign()
        }
        for (replacement in listOf(local, whole.copy(frame = NexusVisualFrame(49, 32)))) reject {
            NexusVisualIntake.requireCurrent(replacement.inspect(pixels, owner).selection, owner, opened.pin, proof, 1100)
        }
        reject { recipe.copy(frame = NexusVisualFrame(48, 32)) }
        reject {
            val row = whole.wire()
            row.getJSONObject("frame").put("schema", "different")
            NexusVisualLesson.Recipe.read(row)
        }
    }

    @Test fun entireApprovedGridReachesTheFiveStageRequest() {
        val frame = NexusVisualFrame(2048, 1024)
        val grid = frame.grid()
        val lesson = recipe.copy(crop = grid, frame = frame, line = trace.copy(from = 0, to = grid.width * grid.height - 1))
        val data = frame.project(grid, {}) { x, y, w, h, out ->
            for (i in 0 until w * h) out[i] = 0xff000000.toInt() or ((x + i % w) shl 8) or ((y + i / w) and 255)
        }
        val opened = lesson.inspect(data, owner)
        val proof = Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private); update(p.utf8(opened.pin.scope)); sign()
        }
        val assets = listOf(File("src/main/assets"), File("app/src/main/assets"))
            .map { File(it, mode.asset) }.first { it.isFile }.readBytes()
        val request = NexusVisualIntake.request(assets, opened.selection, owner, opened.pin, proof, 1100) {}
        val source = request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        assertEquals("[64,128]", source.getJSONObject("imageProfile").getJSONArray("extent").toString())
        val record = JSONObject(source.getJSONObject("ownedAssets").getString("initialImageSupervision"))
        assertEquals(8192, record.getString("coverage").length)
        assertEquals(NexusVisualRights.hash(NexusVisualLesson.png(grid, data)), record.getString("source"))
        assertEquals(5, request.getJSONArray("samples").length())
    }

    private fun readPixels(bytes: ByteArray): IntArray {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        assertEquals(0x89504e470d0a1a0aUL.toLong(), input.readLong())
        assertEquals(13, input.readInt()); assertEquals(0x49484452, input.readInt())
        assertEquals(crop.width, input.readInt()); assertEquals(crop.height, input.readInt())
        assertEquals(0x08060000, input.readInt()); assertEquals(0, input.readUnsignedByte())
        input.readInt()
        val length = input.readInt()
        assertEquals(0x49444154, input.readInt())
        val payload = ByteArray(length).also { input.readFully(it) }
        val scanlines = DataInputStream(InflaterInputStream(ByteArrayInputStream(payload)))
        val result = IntArray(crop.width * crop.height) { i ->
            if (i % crop.width == 0) assertEquals(0, scanlines.readUnsignedByte())
            Integer.rotateRight(scanlines.readInt(), 8)
        }
        assertEquals(-1, scanlines.read())
        return result
    }

    @Test fun exactStrokeAndUnmodifiedOutsideBecomeRealTeachingDocuments() {
        assertFalse(trace.wire().has("guide"))
        assertEquals("""{"op":"line","point":[{"constant":0},{"constant":15}]}""",
            p.canonical(recipe.teaching(pixels).direct))
        val edited = NexusVisualLesson.draw(crop, pixels, trace)
        val scope = recipe.inspect(pixels, owner)
        assertEquals(NexusVisualRights.roles(mode), scope.selection.originals.map { it.role })
        for ((i, expected) in listOf(pixels, edited.after).withIndex()) {
            assertArrayEquals(expected, readPixels(scope.selection.originals[i].data))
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

    @Test fun ownerChosenBendIsTheSameInThePixelsLabelsAndReopenedAuthorization() {
        val curved = recipe.copy(line = trace.copy(guide = 0))
        assertEquals(curved, NexusVisualLesson.Recipe.read(curved.wire()))
        val teaching = curved.teaching(pixels)
        val shape = teaching.pair
        // B(1/2) = (start + 6 * guide + end) / 8 = (2.875, 1.875).
        for (i in listOf(trace.from, trace.to, 2 * crop.width + 3)) {
            assertEquals(trace.color, shape.after[i])
            assertEquals('E', shape.coverage[i])
        }
        assertEquals('P', shape.coverage[0]) // The displayed guide itself is not ink.
        assertFalse(recipe.teaching(pixels).pair.after.contentEquals(shape.after))
        val output = curved.inspect(pixels, owner)
        assertNotEquals(recipe.inspect(pixels, owner).pin, output.pin)
        val command = NexusVisualIntake.document(output.selection.originals.last().data)
        assertEquals("cubic", command.getString("op"))
        for (key in listOf("control1", "control2")) for (axis in 0..1)
            assertEquals(0, command.getJSONArray(key).getJSONObject(axis).getInt("constant"))
        assertEquals(15, command.getJSONArray("point").getJSONObject(1).getInt("constant"))
        assertEquals(trace.color and 0xffffff, teaching.construction.getInt("rgb24"))
        assertArrayEquals(shape.after, readPixels(output.selection.originals[1].data))
        assertEquals(shape.coverage, NexusVisualIntake.document(output.selection.originals[2].data).getString("coverage"))
        reject { recipe.copy(line = trace.copy(guide = trace.to)).inspect(pixels, owner) }
        reject { recipe.copy(line = trace.copy(guide = pixels.size)).inspect(pixels, owner) }
    }

    @Test fun aStaleReviewCannotAskForAnApprovalOrExtendItsWindow() {
        val copy = NexusVisualLesson.Recipe.read(recipe.wire())
        reject { copy.requireReview(recipe.start - 1) }
        copy.requireReview(recipe.start)
        copy.requireReview(recipe.expires - 1)
        reject { copy.requireReview(recipe.expires) }
        assertEquals(recipe.expires, copy.expires)
    }

    @Test fun cancellationOnReturnFromACommittedSaveRetainsOnlyTheReviewedPointer() = runBlocking {
        val draft = NexusPersonalVisualDraft().apply { lesson = recipe; page = VisualLessonStep.REVIEW }
        // This is a UI state fixture, not a proof accepted by the vault.
        val pointer = NexusVisualLessonPermit.Approved(recipe.copy(), "job", "binding", "owner", "roster", "proof")
        var launched = false
        lateinit var screen: kotlinx.coroutines.Job
        screen = launch(start = CoroutineStart.LAZY) {
            draft.record(recipe, pointer) { screen.cancel() }
            launched = true
        }
        screen.start()
        screen.join()
        assertTrue(screen.isCancelled)
        assertFalse(launched)
        assertFalse(draft.recording)
        assertSame(pointer, draft.saved)
        assertEquals(VisualLessonStep.REVIEW, draft.page)
        draft.clear()
        draft.lesson = recipe
        draft.page = VisualLessonStep.REVIEW
        try {
            draft.record(recipe, pointer) { throw java.io.IOException() }
            fail("a failed write must not become resumable")
        } catch (_: java.io.IOException) { }
        assertNull(draft.saved)
        assertFalse(draft.recording)
    }

    @Test fun resumeOnlyRedirectsAnExactRecordedResultAndRestorationDropsTheOldPreview() {
        val pointer = NexusVisualLessonPermit.Approved(recipe, "job", "binding", "owner", "roster", "proof")
        val row = JSONObject().put("profile", "E01").put("job", "job").put("approvalBinding", "binding")
            .put("complete", true)
        assertTrue(NexusVisualLessonVault.recorded(pointer, row))
        for (field in listOf("job", "approvalBinding", "profile", "complete"))
            assertFalse(NexusVisualLessonVault.recorded(pointer, JSONObject(row.toString()).put(field, "different")))
        assertFalse(NexusVisualLessonVault.recorded(pointer, row.put("complete", false)))
        assertFalse(NexusVisualLessonVault.recorded(pointer, null))
        val draft = NexusPersonalVisualDraft().apply {
            lesson = recipe
            saved = pointer
            this.pixels = intArrayOf(1)
            page = VisualLessonStep.REVIEW
        }
        draft.restoreAccess(pointer)
        assertSame(pointer, draft.repair)
        assertNull(draft.saved)
        assertNull(draft.pixels)
        assertNull(draft.lesson)
        assertEquals(VisualLessonStep.PICK, draft.page)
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

    @Test fun signedFamilyPinsCanExcludeButOnlyExplicitHeldBytesCanSupplyAReference() {
        val inspected = recipe.inspect(pixels, owner)
        val family = p.digest("ancestor of reserved original")
        val held = inspected.selection.heldOut.single().copy(lineage = listOf(family))
        val next = inspected.selection.copy(heldOut = listOf(held))
        val pin = NexusVisualIntake.inspect(next, owner)
        val protection = NexusLessonCustody.Imported.visual("E01", pin.binding, pin.scope)
        assertTrue(protection.study.contains(recipe.original))
        assertTrue(protection.study.containsAll(next.originals.map { it.provenance.sha256 }))
        assertTrue(protection.reserved.containsAll(listOf(family, held.sha256, held.source, held.identity, held.work)))
        assertEquals(setOf(held.sha256), protection.directReferences)
        assertFalse(protection.study.contains(held.receipt))
        assertTrue(protection.current(recipe.start))
        assertFalse(protection.current(recipe.expires))
        reject { NexusLessonCustody.Imported.visual("E02", pin.binding, pin.scope) }
        reject { NexusLessonCustody.Imported.visual("E01", inspected.pin.binding, pin.scope) }
        val tampered = JSONObject(pin.scope)
        tampered.getJSONArray("heldOut").getJSONObject(0).put("work", recipe.original)
        val raw = p.canonical(tampered)
        reject { NexusLessonCustody.Imported.visual("E01", p.digest(raw), raw) }
    }

    @Test fun onlyAnUnusedProspectiveSameProfileCaseMayBeEnrolledAsNewReserve() {
        val sha = recipe.reserved.single()
        val suite = JSONObject().put("automatic", true)
            .put("cases", JSONArray().put(JSONObject().put("sha256", sha).put("purpose", "novel")))
        val held = setOf(sha)
        val original = setOf(recipe.original)
        fun check(study: Set<String> = original, reserve: Set<String> = held, same: Boolean = true) =
            NexusVisualLessonVault.comparison(suite, study, reserve, same)
        check()
        reject { check(study = held) }
        reject { check(reserve = emptySet()) }
        reject { check(same = false) }
        suite.put("protectedCases", 1)
        reject { check() }
        suite.put("protectedCases", 0).put("used", JSONArray().put(sha))
        reject { check() }
        suite.put("automatic", false)
        reject { check(study = held, reserve = emptySet()) }
        check(reserve = emptySet())
    }

    @Test fun pausedLessonsWithTheSameTimestampHaveDistinctStablePositions() {
        val a = NexusVisualLessonVault.Cursor(10, "aaa")
        val b = NexusVisualLessonVault.Cursor(10, "bbb")
        val c = NexusVisualLessonVault.Cursor(11, "aaa")
        assertTrue(a < b && b < c && c > a)
        assertEquals(0, a.copy().compareTo(a))
    }

    @Test fun previouslyMeasuredReferencesAreNotNewOrTransferableToAnotherComparison() {
        val held = List(4) { p.digest("reference-" + it) }
        val cases = JSONArray(held.mapIndexed { i, sha ->
            JSONObject().put("sha256", sha).put("purpose", if (i < 2) "preserve" else "novel")
                .put("brief", "Reserved instruction " + i)
        })
        val spec = JSONObject().put("schema", "nexus.image-comparison/1").put("automatic", true)
            .put("baseline", p.digest("baseline")).put("protectedCases", 2)
            .put("used", JSONArray(held.take(2))).put("cases", cases)
        val pin = checkNotNull(NexusVisualLesson.Frozen.capture(spec, held.toSet()))
        assertEquals(held.take(2).sorted(), pin.previous)
        val study = setOf(recipe.original)
        fun admit(same: Boolean = true, selected: List<String> = held, origin: Set<String> = study) =
            NexusVisualLessonVault.comparison(spec, origin, selected.toSet(), same, pin)
        admit()
        reject { admit(same = false) }
        reject { admit(selected = held.drop(1)) }
        reject { admit(origin = setOf(held[1])) }
        reject { NexusVisualLessonVault.comparison(spec, study, held.toSet(), true) }
        val bound = recipe.copy(reserved = held.sorted(), frozen = pin)
        assertEquals(bound, NexusVisualLesson.Recipe.read(bound.wire()))
        assertTrue(bound.declaration.contains("never as fresh evidence"))
        assertFalse(bound.wire().toString().contains("Reserved instruction"))
        assertNotEquals(bound.inspect(pixels, owner).pin, bound.copy(frozen = null).inspect(pixels, owner).pin)
        cases.getJSONObject(0).put("brief", "Another observation")
        reject { admit() }
        cases.getJSONObject(0).put("purpose", "novel")
        reject { NexusVisualLesson.Frozen.capture(spec, held.toSet()) }
        spec.put("automatic", false)
        reject { admit() }
    }

    @Test fun preciseNonTouchSelectionNeverWrapsRowsOrDropsCorners() {
        assertEquals(23, crop.move(23, 1, 0))
        assertEquals(24, crop.move(24, -1, 0))
        assertEquals(0, crop.move(24, -1, -1))
        assertEquals(pixels.lastIndex, crop.move(0, crop.width, crop.height))
        assertEquals(24 * 13 + 7, crop.move(24 * 12 + 6, 1, 1))
        reject { crop.move(pixels.size, 0, -1) }
    }

    @Test fun staticReserveReadsThroughEofAndCannotHideTrailingOrAnimatedData() {
        val png = NexusVisualLesson.png(crop, pixels)
        fun reserve(data: ByteArray, declared: Long = data.size.toLong()): String =
            NexusVisualStill.fingerprint(declared, NexusVisualStill.Purpose.RESERVE, {}) { at, out, start, limit ->
                val offset = at.toInt()
                val count = minOf(data.size - offset, 3, limit)
                if (count > 0) data.copyInto(out, start, offset, offset + count)
                count
            }
        assertEquals(NexusVisualRights.hash(png), reserve(png))
        reject { reserve(png.copyOf(png.size - 1)) }
        reject { reserve(png + byteArrayOf(1, 2, 3)) }
        reject { reserve(png + byteArrayOf(1), png.size.toLong()) }
        reject { reserve(png, png.size + 1L) }
        reject { reserve(png.copyOf().also { it[56] = (it[56].toInt() xor 1).toByte() }) }
        val payload = ByteBuffer.allocate(12).putInt(0x6163544c).putInt(2).putInt(0).array()
        val animation = ByteBuffer.allocate(20).putInt(8).put(payload)
            .putInt(CRC32().also { it.update(payload) }.value.toInt()).array()
        // An animation chunk even after IDAT cannot be hidden by a valid prefix.
        reject { reserve(png.copyOfRange(0, png.size - 12) + animation + png.copyOfRange(png.size - 12, png.size)) }
    }

    @Test fun digitalPanelCoordinatesAndPhotometryMatchTheActualSixRoleRequest() {
        for (bright in listOf(true, false)) {
            val light = NexusVisualLight(0, 20, 24 * 5 + 1, 24 * 9 + 17, bright)
            val selected = recipe.copy(line = null, light = light)
            assertEquals(selected, NexusVisualLesson.Recipe.read(selected.wire()))
            val opened = selected.inspect(pixels, owner)
            assertEquals(NexusVisualIntake.Profile.RADIOMETRIC, selected.profile)
            assertTrue(opened.selection.boundaries.contains("Synthetic"))
            val sources = opened.selection.originals.associateBy { it.role }
            assertEquals(NexusVisualRights.roles(selected.profile), sources.keys.toList())
            val forward = NexusVisualIntake.document(sources.getValue("radiometric-construction").data)
            val inverse = NexusVisualIntake.document(sources.getValue("radiometric-inverse").data)
            val scene = forward.getJSONObject("scene")
            val native = inverse.getJSONObject("native")
            assertTrue(p.same(scene, native.getJSONObject("scene")))
            val box = scene.getJSONArray("triangles").getJSONObject(0).getJSONArray("vertices")
            val camera = forward.getJSONObject("camera")
            val focus = camera.getDouble("focalLength")
            val dx = camera.getDouble("sensorWidth") / focus / crop.width
            val dy = camera.getDouble("sensorHeight") / focus / crop.height
            assertEquals(1.0, crop.width / 2 + box.getJSONArray(0).getDouble(0) / dx, 0.0)
            assertEquals(10.0, crop.height / 2 - box.getJSONArray(0).getDouble(1) / dy, 0.0)
            assertEquals(18.0, crop.width / 2 + box.getJSONArray(2).getDouble(0) / dx, 0.0)
            assertEquals(5.0, crop.height / 2 - box.getJSONArray(2).getDouble(1) / dy, 0.0)
            val base = readPixels(sources.getValue("source").data)
            val target = readPixels(sources.getValue("target").data)
            val bracket = readPixels(sources.getValue("fit-1").data)
            val parameter = inverse.getJSONArray("parameters").getJSONObject(0)
            val output = scene.getJSONArray("materials").getJSONObject(0).getJSONArray("emissionRadiance")
            val values = parameter.getJSONArray("targets")
            for (band in 0..2) {
                val value = values.getJSONObject(band).getDouble("scale") * parameter.getDouble("value")
                assertEquals(value, output.getDouble(band), 0.0)
                val shift = 16 - 8 * band
                assertEquals((value * 255).roundToInt(), target[light.first] ushr shift and 255)
                assertEquals((value * 255 / 2).roundToInt(), bracket[light.first] ushr shift and 255)
            }
            assertEquals(17 * 5, base.indices.count { base[it] != target[it] })
            assertEquals(base[0], target[0]); assertNotEquals(bracket[0], target[0])
            val proof = Signature.getInstance("SHA256withECDSA").run {
                initSign(keys.private); update(p.utf8(opened.pin.scope)); sign()
            }
            val assets = listOf(File("src/main/assets"), File("app/src/main/assets"))
                .map { File(it, selected.profile.asset) }.first { it.isFile }.readBytes()
            val request = NexusVisualIntake.request(assets, opened.selection, owner, opened.pin, proof, 1100) {}
            val samples = request.getJSONArray("samples")
            assertEquals(6, samples.length())
            val views = samples.getJSONObject(4).getJSONArray("fitOriginals")
            assertEquals(sources.getValue("target").provenance.sha256, views.getJSONObject(0).getString("sha256"))
            assertEquals(sources.getValue("fit-1").provenance.sha256, views.getJSONObject(1).getString("sha256"))
            assertTrue(views.isNull(2))
            assertFalse(request.toString().contains(recipe.reserved.single()))
            reject { recipe.copy(light = light) }
            reject { selected.copy(light = light.copy(lamp = light.ambient)).inspect(pixels, owner) }
            reject { selected.copy(light = light.copy(first = 0, last = pixels.lastIndex)).inspect(pixels, owner) }
            reject { selected.copy(light = light.copy(last = pixels.size)).inspect(pixels, owner) }
        }
    }
}
