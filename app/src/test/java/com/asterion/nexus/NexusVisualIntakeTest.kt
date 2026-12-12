package com.asterion.nexus

import com.asterion.nexus.NexusVisualIntake.Original
import com.asterion.nexus.NexusVisualIntake.Profile
import com.asterion.nexus.NexusVisualIntake.Provenance
import com.asterion.nexus.NexusVisualIntake.Selection
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt

/** Disposable command and calibrated emitting triangle only. The generated
 * key, original and chart are not a production owner, observation or permit. */
class NexusVisualIntakeTest {
    @get:Rule val folder = TemporaryFolder()
    private val p = NexusCorpusProtocol
    private val intake = NexusVisualIntake
    private val keys = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
    private val owner = keys.public.encoded
    private fun sign(scope: String) = Signature.getInstance("SHA256withECDSA").run {
        initSign(keys.private); update(p.utf8(scope)); sign()
    }
    private fun sha(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun resource(name: String) = listOf(File("src/test/resources"), File("app/src/test/resources"))
        .map { File(it, "asterion/$name.json") }.first { it.isFile }.readBytes()
    private fun asset(profile: Profile) = listOf(File("src/main/assets"), File("app/src/main/assets"))
        .map { File(it, profile.asset) }.first { it.isFile }.readBytes()

    private fun png(code: (Int, Int) -> IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        fun chunk(name: String, raw: ByteArray) {
            val tag = name.toByteArray()
            data.writeInt(raw.size); data.write(tag); data.write(raw)
            data.writeInt(CRC32().apply { update(tag); update(raw) }.value.toInt())
        }
        data.writeLong(0x89504e470d0a1a0aUL.toLong())
        chunk("IHDR", byteArrayOf(0,0,0,16,0,0,0,16,8,6,0,0,0))
        val encoded = ByteArrayOutputStream()
        DeflaterOutputStream(encoded).use { stream ->
            for (y in 0..15) {
                stream.write(0)
                for (x in 0..15) for (value in code(x,y)) stream.write(value)
            }
        }
        chunk("IDAT", encoded.toByteArray())
        chunk("IEND", byteArrayOf())
        return out.toByteArray()
    }

    private fun origin(sha: String, tag: String) = Provenance(sha, p.digest("source$tag"), p.digest("identity$tag"),
        p.digest("work$tag"), listOf(p.digest("lineage$tag")), p.digest("test-receipt$tag"))

    internal fun selection(profile: Profile): Selection {
        val chart = profile == Profile.RADIOMETRIC
        fun active(x: Int, y: Int) = 2 * abs((x + 0.5) / 8 - 1) <= (y + 0.5) / 8
        fun raster(original: Boolean, exposure: Double = 1.0) = png { x,y ->
            if (chart) {
                val bands = if (active(x,y)) listOf(if (original) 0.08 else 0.2, 0.3, 0.4) else listOf(0.02, 0.04, 0.06)
                (bands.map { (it * exposure * 255).roundToInt() } + 255).toIntArray()
            } else if (y == 8 && x in 4..(if (original) 12 else 13)) intArrayOf(255,160,63,255)
            else intArrayOf(32,32,32,255)
        }
        val before = raster(true)
        val after = raster(false)
        val extra = if (chart) raster(false,1.5) else null
        val answer = if (chart) resource("radiometric-construction-test")
            else """{"op":"line","point":[{"constant":13},{"constant":8}]}""".toByteArray()
        val inverse = if (chart) resource("radiometric-inverse-test") else null
        val teaching = JSONObject().put(profile.direct, sha(answer))
        if (inverse != null) teaching.put("radiometric-inverse", sha(inverse))
        val note = JSONObject().put("profile", profile.code).put("schema","asterion.initial-visual-supervision/1")
            .put("source",sha(before)).put("target",sha(after)).put("teaching", teaching)
            .put("fit", JSONArray(if (extra == null) emptyList() else listOf(sha(after),sha(extra))))
            .put("brief", if (chart) "Increase the red radiance." else "Extend the line.")
            .put("construction", if (chart) JSONObject("""{"id":"lamp","red":0.2,"source":"lamp","unit":"per-nm"}""")
                else JSONObject("""{"frame":"grid","id":"line","points":[13,8],"source":"line","delta":0.5,"visible":true,"unit":"px"}"""))
            .put("coverage", (0..255).map { if (if (chart) active(it % 16,it / 16) else it == 141) 'E' else 'P' }.joinToString(""))
        fun entry(role: String, raw: ByteArray) = Original(role,"local/test/$role",raw,origin(sha(raw),"construction"))
        val entries = listOfNotNull(entry("source",before),entry("target",after),
            entry("annotation",p.utf8(Json.parseToJsonElement(note.toString()).toString())),entry(profile.direct,answer),
            inverse?.let { entry("radiometric-inverse",it) },extra?.let { entry("fit-1",it) })
        return Selection(profile,entries,listOf(origin(p.digest("unseen-test"),"sealed")),"Generated test only.",100,200)
    }

    internal fun request(profile: Profile): JSONObject {
        val selected = selection(profile)
        val pin = intake.inspect(selected,owner)
        return intake.request(asset(profile),selected,owner,pin,sign(pin.scope),110) {}
    }
    private fun rejects(block: () -> Unit) {
        try { block(); fail("Expected refusal") } catch (_: IllegalArgumentException) { }
    }

    @Test fun projectedRowsContainNoAuthoredPixelFlowOrConstructionTensors() {
        for (profile in Profile.entries) {
            val draft = request(profile)
            val stages = draft.getJSONObject("proposal").getJSONObject("acquisition").getJSONArray("stages")
            val source = draft.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
            val assets = source.getJSONObject("ownedAssets")
            val rows = draft.getJSONArray("samples")
            assertEquals(if (profile == Profile.IMAGE) 5 else 6, rows.length())
            assertEquals(1, draft.getJSONObject("proposal").getJSONObject("acquisition").getInt("checkpoint_every"))
            assertEquals("asterion.initial-owned-codec-flow/1", source.getJSONObject("imageProfile").get("flowProjection"))
            assertFalse(draft.toString().contains("local/test/"))
            assertFalse(draft.toString().contains(p.digest("unseen-test")))
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val role = stages.getJSONObject(i).getString("corpus")
                assertTrue(row.getJSONArray("evidence").toString().contains(p.digest(assets.getString("initialImageSupervision"))))
                val fields = row.getJSONObject("fields")
                if (role == profile.direct || role == "radiometric-inverse") {
                    assertEquals(setOf("tokens","targets"), fields.keys().asSequence().toSet())
                    val t = fields.getJSONObject("tokens").getJSONArray("values")
                    val y = fields.getJSONObject("targets").getJSONArray("values")
                    assertEquals(1,t.getInt(0))
                    val end = (0 until y.length()).first { y.getInt(it)==2 }
                    for (j in 0 until end) assertEquals(y.getInt(j),t.getInt(j+1))
                    for (j in end+1 until y.length()) { assertEquals(0,t.getInt(j)); assertEquals(-100,y.getInt(j)) }
                } else assertEquals(0,fields.length())
            }
            val spans = NexusCreatorSpans(folder.newFolder(profile.code))
            val v2 = spans.stage(draft) {}
            spans.recheck(v2)
            assertEquals("asterion.initial-native-acquisition/2",v2.get("schema"))
            assertTrue(NexusSymbolicRequest.encode(v2).size < 1 shl 20)
        }
    }

    @Test fun exactChartOrderFitExposuresAndByteBpeArePreserved() {
        val draft = request(Profile.RADIOMETRIC)
        val source = draft.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        val assets = source.getJSONObject("ownedAssets")
        val note = JSONObject(assets.getString("initialImageSupervision"))
        val inverse = draft.getJSONArray("samples").getJSONObject(4).getJSONArray("fitOriginals")
        for (i in 0..1) assertEquals(note.getJSONArray("fit").get(i),inverse.getJSONObject(i).get("sha256"))
        assertTrue(inverse.isNull(2))
        val merges = assets.getJSONObject("tokenizer").getJSONArray("merges")
        assertEquals(393,merges.length())
        val pieces = (0..255).map { byteArrayOf(it.toByte()) }.toMutableList()
        for (i in 0 until merges.length()) {
            val pair = merges.getJSONArray(i)
            pieces.add(pieces[pair.getInt(0)-8]+pieces[pair.getInt(1)-8])
        }
        for ((i,role) in listOf("radiometric-construction","radiometric-inverse").withIndex()) {
            val ids = draft.getJSONArray("samples").getJSONObject(3+i).getJSONObject("fields")
                .getJSONObject("targets").getJSONArray("values")
            val raw = ByteArrayOutputStream()
            for (at in 0 until ids.length()) { val id = ids.getInt(at); if(id==2) break; raw.write(pieces[id-8]) }
            assertArrayEquals(resource("$role-test"),raw.toByteArray())
        }
    }

    @Test fun signedScopeRejectsRedirectionExpiryWithdrawalAndGraphSubstitution() {
        val selected = selection(Profile.IMAGE)
        val pin = intake.inspect(selected,owner)
        val proof = sign(pin.scope)
        intake.requireCurrent(selected,owner,pin,proof,100)
        rejects { intake.requireCurrent(selected,owner,pin,proof,99) }
        rejects { intake.requireCurrent(selected,owner,pin,proof,200) }
        rejects { intake.requireCurrent(selected,owner,pin,sign(pin.scope+"!"),110) }
        rejects { intake.requireCurrent(selected.copy(boundaries="Wider"),owner,pin,proof,110) }
        rejects { intake.request(asset(Profile.RADIOMETRIC),selected,owner,pin,proof,110) {} }
        rejects { intake.request(asset(Profile.IMAGE).also { it[1]=0 },selected,owner,pin,proof,110) {} }
        val replace = selected.originals.map { it.copy(reference=it.reference+"x") }
        rejects { intake.requireCurrent(selected.copy(originals=replace),owner,pin,proof,110) }
        selected.originals[0].data[0] = 0
        rejects { intake.requireCurrent(selected,owner,pin,proof,110) }
    }

    @Test fun neverInspectHeldOutBytesOrCrossDigestSourceIdentityWorkAndLineage() {
        val selected = selection(Profile.IMAGE)
        val used = selected.originals.first().provenance
        val separate = selected.heldOut.single()
        for (collision in listOf(separate.copy(sha256=used.sha256),separate.copy(source=used.source),
            separate.copy(identity=used.identity),separate.copy(work=used.work),separate.copy(lineage=used.lineage),
            separate.copy(lineage=listOf(used.sha256)),separate.copy(sha256=used.lineage.single()))) {
            rejects { intake.inspect(selected.copy(heldOut=listOf(collision)),owner) }
        }
        rejects { intake.inspect(selected.copy(heldOut=emptyList()),owner) }
        rejects { intake.inspect(selected.copy(originals=selected.originals.reversed()),owner) }
    }

    @Test fun changedAnnotationOrMalformedOriginalCannotRebindEvenAfterRehash() {
        val selected = selection(Profile.RADIOMETRIC)
        fun bad(role:String, alter:(ByteArray)->ByteArray) {
            val inputs = selected.originals.map {
                if (it.role != role) it else {
                    val raw = alter(it.data.clone())
                    it.copy(data=raw,provenance=it.provenance.copy(sha256=sha(raw)))
                }
            }
            rejects { intake.inspect(selected.copy(originals=inputs),owner) }
        }
        bad("target") { it.also { data -> data[data.lastIndex-3]=0 } }
        bad("annotation") { text -> String(text).replace("E","?").toByteArray() }
        bad("annotation") { text ->
            val raw = JSONObject(String(text))
            val ids = raw.getJSONArray("fit")
            val swap = JSONArray(listOf(ids.get(1),ids.get(0)))
            p.utf8(Json.parseToJsonElement(raw.put("fit",swap).toString()).toString())
        }
        bad("radiometric-inverse") { String(it).replace("1.5","2.5").toByteArray() }
        bad("radiometric-construction") { String(it).replace("0.2","0.1").toByteArray() }
    }

    @Test fun tokenOverflowAndCancellationDoNotProduceATruncatedTeachingPage() {
        val lexer = NexusVisualTokenizer.acquire(listOf(ByteArray(160) { it.toByte() }),264) {}
        rejects { lexer.teach(JSONObject(),0,160) }
        var checks = 0
        rejects { NexusVisualTokenizer.acquire(listOf("abababababa".toByteArray()),768) { require(++checks < 2) } }
        assertEquals(2,checks)
    }
}
