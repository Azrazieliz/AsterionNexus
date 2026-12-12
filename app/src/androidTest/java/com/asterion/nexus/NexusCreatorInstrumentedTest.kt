package com.asterion.nexus

import android.app.Instrumentation
import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.abs

/** Opt-in isolated PhoneTest only: four neutral RGB marker observations,
 * no plan, parameters, signing keys, owner evidence or provider operations.
 * A private draft is not a signed K06, a D23 witness or a learning result. */
internal object NexusCreatorInstrumentedTest {
    private fun sha(bytes: ByteArray) = NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    // Explicit lossless RGB8 avoids platform encoders silently adding an
    // alpha channel or an indexed palette. No control values in the ZIP.
    private fun image(x: Int, y: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val out = DataOutputStream(output)
        fun chunk(name: String, data: ByteArray) {
            val type = name.toByteArray(Charsets.US_ASCII)
            out.writeInt(data.size)
            out.write(type)
            out.write(data)
            out.writeInt(CRC32().apply { update(type); update(data) }.value.toInt())
        }
        out.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
        chunk("IHDR", byteArrayOf(0, 0, 0, -64, 0, 0, 0, -64, 8, 2, 0, 0, 0))
        val buffer = ByteArrayOutputStream()
        DeflaterOutputStream(buffer).use { pixels ->
            for (v in 0 until 192) {
                pixels.write(0)
                for (u in 0 until 192) {
                    fun mark(a: Int, b: Int) = if ((u-a)*(u-a) + (v-b)*(v-b) <= 9) 255 else 0
                    pixels.write(mark(96, 96))
                    pixels.write(mark(136, 96))
                    pixels.write(mark(x, y))
                }
            }
        }
        chunk("IDAT", buffer.toByteArray())
        chunk("IEND", ByteArray(0))
        return output.toByteArray()
    }

    internal fun observation(): ByteArray {
        val files = linkedMapOf<String, ByteArray>()
        files["rig_rest.json"] = """
            {"units":"m","duration_s":1,"frame_count":4,"fps":4,"link_lengths_m":[0.04,0.03],
             "landmark_materials_srgb":{"root":"#FF0000","elbow":"#00FF00","tip":"#0000FF"},
             "joints":[
              {"name":"Root","parent":null,"fixed":true,"rest_rotation_xyzw":[0,0,0,1],"rest_translation_m":[0,0,0]},
              {"name":"Shoulder","parent":"Root","type":"revolute","axis_local":[0,0,1],"rest_rotation_xyzw":[0,0,0,1],"rest_translation_m":[0,0,0]},
              {"name":"Elbow","parent":"Shoulder","type":"revolute","axis_local":[0,0,1],"rest_rotation_xyzw":[0,0,0,1],"rest_translation_m":[0.04,0,0]},
              {"name":"Tip","parent":"Elbow","rest_rotation_xyzw":[0,0,0,1],"rest_translation_m":[0.03,0,0]}]}
        """.trimIndent().toByteArray()
        files["camera.json"] = """
            {"model":"orthographic","lens_distortion":"none","rolling_shutter":false,"width_px":192,"height_px":192,
             "projection_world_to_image":[[1000,0,0,96.5],[0,-1000,0,96.5]]}
        """.trimIndent().toByteArray()
        val clock = StringBuilder("frame_index,file,time_numerator,time_denominator,time_s,png_sha256\n")
        listOf(166 to 96, 136 to 66, 106 to 96, 136 to 126).forEachIndexed { index, (x, y) ->
            val file = "frames/frame_000$index.png"
            val png = image(x, y)
            files[file] = png
            clock.append(listOf(index, file, index, 4, index * .25, sha(png)).joinToString(",")).append('\n')
        }
        files["frame_times.csv"] = clock.toString().toByteArray()
        files["MANIFEST.sha256"] = files.map { (name, data) -> sha(data) + "  " + name }.joinToString("\n").toByteArray()
        return ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                for ((name, data) in files) {
                    zip.putNextEntry(ZipEntry(name).apply { time = 0 })
                    zip.write(data)
                    zip.closeEntry()
                }
            }
        }.toByteArray()
    }

    fun verify(instrumentation: Instrumentation, status: (String) -> Unit) {
        val app = instrumentation.targetContext.applicationContext
        check(app.packageName == "com.asterion.nexus.testphone1111")
        val activityClass = NexusCreatorActivity::class.java
        check(!app.packageManager.getActivityInfo(ComponentName(app, activityClass), 0).exported)
        val reference = NexusCreatorActivity.forType(app, "K07")
        check(reference.component == ComponentName(app, NexusNativeReferenceActivity::class.java))
        check(reference.extras == null && reference.data == null && reference.clipData == null && reference.flags == 0)
        check(!app.packageManager.getActivityInfo(checkNotNull(reference.component), 0).exported)
        for (code in (1..6).map { "K0$it" } + NexusExecutableStream.roles) {
            val selection = NexusCreatorActivity.forType(app, code)
            check(selection.component == ComponentName(app, activityClass) &&
                selection.getStringExtra("nexus.creator.initial-type") == code && selection.extras?.size() == 1)
        }
        for (role in NexusExecutableStream.roles) {
            val edition = NexusFirstFilesActivity.forExecutable(app, role)
            check(edition.component == ComponentName(app, NexusFirstFilesActivity::class.java))
            check(!app.packageManager.getActivityInfo(checkNotNull(edition.component), 0).exported)
            check(edition.getStringExtra("nexus.first-edition.role") == role && edition.extras?.size() == 1 &&
                edition.data == null && edition.clipData == null && edition.flags == 0)
        }
        check(runCatching { NexusFirstFilesActivity.forExecutable(app, "K07") }.isFailure)
        val local = NexusGenesisDocument().createIntent(app, arrayOf("text/*", "application/octet-stream"))
        check(local.action == Intent.ACTION_OPEN_DOCUMENT && local.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
        check(local.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION == 0 &&
            !local.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false) && local.data == null && local.clipData == null)
        val registry = NexusRegistry(app)
        val bytes = observation()
        val item = registry.ingest(bytes.inputStream(), "Neutral rig.zip", "application/zip", "fixture", "isolated",
            "creator-neutral:" + sha(bytes), bytes.size.toLong(), sha(bytes))
        val uri = NexusLibraryProvider.uriForItem(app, item)
        fun jobs() = NexusCreatorJobs.history(app).tasks
        val before = jobs().map { it.id }.toSet()
        val screen = instrumentation.startActivitySync(Intent(app, activityClass)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).setData(uri)
            .putExtra("acquire", true).putExtra("profile", "E04"))
        try {
            instrumentation.waitForIdleSync()
            check(screen is NexusCreatorActivity && !screen.isFinishing)
            check(jobs().map { it.id }.toSet() == before) { "A launch must never start acquisition or authoring" }
            status("CREATOR_ENTRY_OK private Android activity; intent has no execution authority")
        } finally { instrumentation.runOnMainSync { screen.finish() } }

        val id = NexusCreatorJobs.submit(app, "K06", "Neutral motion instrumentation",
            listOf(NexusCreatorTask.Original(uri.toString(), item.displayName)), null)
        val deadline = SystemClock.elapsedRealtime() + 60_000
        var task = jobs().single { it.id == id }
        while (task.inFlight && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(150)
            task = jobs().single { it.id == id }
        }
        check(!task.acquire && task.stage == NexusCreatorTask.Stage.PREPARED && task.revision == null) {
            "Expected private K06 draft only; stage=" + task.stage
        }
        val curve = checkNotNull(NexusCreatorCore.motion(app, id))
        check(curve.getString("sourceSha256") == sha(bytes))
        val sample = NexusCreatorMotion.evaluate(curve, .25)
        check(abs(sample[0]) < 1e-6 && abs(sample[1] - PI / 2) < 1e-6)
        val first = curve.getString("draftDigest")
        val edit = NexusCreatorCore.editMotion(app, id, first, 1, .2, .5)
        check(edit.getString("parentDraftDigest") == first && edit.getString("draftDigest") != first)
        check(runCatching { NexusCreatorCore.editMotion(app, id, first, 1, .2, .9) }.isFailure)
        check(NexusCreatorMotion.evaluate(checkNotNull(NexusCreatorCore.motion(app, id, first)), .25).contentEquals(sample))
        check(NexusCreatorMotion.evaluate(checkNotNull(NexusCreatorCore.motion(app, id)), .25).contentEquals(doubleArrayOf(.2, .5)))
        check(registry.verifyOriginal(item))
        status("CREATOR_NEUTRAL_DRAFT_OK exact Registry input, WorkManager, motion solve, edit and immutable parent; not a signed file")
    }
}
