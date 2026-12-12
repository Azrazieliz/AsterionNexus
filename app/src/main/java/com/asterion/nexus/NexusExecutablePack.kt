package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.content.res.AssetManager
import android.net.Uri
import android.os.CancellationSignal
import android.system.Os
import android.system.OsConstants
import com.azrael.pixivdumpsync.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.OverlappingFileLockException

/** Receiver for an exact, offline cohort, never an installer of code, trust or
 * permissions. The archive is just framing around nine signed neutral files.
 * No acquisition, signing, benchmark or invocation occurs during this import. */
internal object NexusExecutablePack {
    private val p = NexusCorpusProtocol
    private val stream = NexusExecutableStream
    private val docs = NexusBaselineDocuments
    private val baseline = NexusInitialBaselines
    private const val CONTROL = 256 * 1024L
    data class Grant(val packSha256: String, val manifestSha256: String,
                     val opening: NexusNativeTaskOptions.Admission, val grantSha256: String,
                     internal val raw: String, internal val preCreator: JSONObject) {
        internal val ceiling get() = minOf(opening.maximumStoreBytes, opening.resources.getLong("read_bytes"))
    }
    data class Entry(val profile: String, val namespace: String, val revision: String, val sha256: String,
                     val bytes: Long, val operations: List<String>)
    data class Edition(val id: String, val manifestSha256: String, val files: List<Entry>)
    private data class Saved(val edition: Edition, val grant: Grant, val manifest: String)
    private fun names(row: JSONObject) = row.keys().asSequence().toSet()
    private fun reject(reason: String): Nothing = throw NexusExecutableStream.Rejected(reason)

    fun problem(cause: Throwable): String = when (cause) {
        is NexusExecutableStream.Rejected -> cause.explanation
        is OverlappingFileLockException -> "This pack is already being imported."
        is SecurityException -> "Access changed. Choose the exact authorized documents again."
        is LinkageError -> "This installation cannot open the native Asterion runtime."
        else -> "Could not verify the complete pack. Check the original, owner grant and available storage."
    }

    private fun root(c: Context) = File(c.noBackupFilesDir, "nexus-executables").absoluteFile.also {
        require(it.canonicalFile == it && (it.isDirectory || it.mkdirs() || it.isDirectory))
    }
    private fun directory(c: Context, id: String): File {
        require(p.sha.matches(id))
        return File(root(c), id).also { require(it.canonicalFile == it && it.isDirectory) }
    }
    private fun original(dir: File, profile: String): File {
        require(profile in stream.roles)
        return File(dir, "$profile.asterion").also { require(it.canonicalFile == it && it.isFile) }
    }
    private fun load(file: File, max: Long): String {
        require(file.isFile && file.canonicalFile == file)
        return file.inputStream().use { input ->
            val n = input.channel.size()
            require(n in 1..max)
            val raw = ByteArray(n.toInt())
            java.io.DataInputStream(input).readFully(raw)
            require(input.read() == -1)
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString()
        }
    }

    internal fun parseGrant(value: JSONObject, raw: String): Grant {
        require(names(value) == setOf("schema", "packSha256", "manifestSha256", "opening", "preCreator") &&
            value.get("schema") == "nexus.executable-pack-grant/1")
        val trust = value.getJSONObject("opening")
        p.keys(trust, setOf("trustedKeys", "revokedKeys", "minimumEpochs", "resources", "maximumStoreBytes"))
        require(trust.has("maximumStoreBytes") && trust.has("resources"))
        trust.optJSONObject("minimumEpochs")?.let { epochs ->
            for (name in names(epochs)) {
                val n = epochs.get(name)
                require((n is Int || n is Long) && epochs.getLong(name) >= 0)
            }
        }
        val pack = p.text(value, "packSha256")
        val manifest = p.text(value, "manifestSha256")
        require(p.sha.matches(pack) && p.sha.matches(manifest))
        val checker = value.getJSONObject("preCreator")
        require(names(checker) == setOf("signed", "signatureDerHex", "checkerSpkiHex", "frozen"))
        return Grant(pack, manifest, NexusNativeTaskOptions.parse(trust.toString()), p.digest(raw), raw, checker)
    }
    fun readGrant(c: Context, grant: Uri, signal: CancellationSignal): Grant {
        val raw = docs.read(c, grant, signal, CONTROL)
        return try { parseGrant(docs.parse(raw), raw) } catch (_: Exception) {
            reject("Select an independent receiver grant with both pins, public trust, limits and the Motion witness.")
        }
    }

    private fun roster(raw: String, owner: Grant): List<JSONObject> {
        require(p.equalSecret(p.digest(raw), owner.manifestSha256))
        val source = docs.parse(raw)
        require(baseline.canonical(source) == raw)
        val rows = baseline.rows(source)
        val keys = owner.opening.trust.getJSONObject("trustedKeys")
        for (row in rows.drop(7)) {
            if (!keys.has(row.getString("namespace"))) reject("The receiver grant is missing an Executable owner.")
        }
        return rows
    }

    internal fun checkBinding(role: String, binding: JSONObject, rows: List<JSONObject>, checker: JSONObject) {
        val index = stream.roles.indexOf(role)
        require(index >= 0 && p.same(binding.getJSONObject("previous"), rows[6 + index]))
        require(p.sha.matches(p.text(binding, "operatorSpkiPin")) && p.sha.matches(p.text(binding, "planSha256")))
        if (role == "E09") {
            require(p.digest(checker) == binding.get("checkerPin"))
            val proof = NexusFirstOrder.proof(checker, binding.getString("operatorSpkiPin"),
                rows.last().getString("namespace"), binding.getString("seedObservationSha256"))
            require(p.same(proof.getJSONObject("seed"), rows[5]))
        } else require(binding.get("checkerPin") == JSONObject.NULL && binding.get("seedObservationSha256") == JSONObject.NULL)
    }

    private fun inspect(c: Context, dir: File, raw: String, owner: Grant, signal: CancellationSignal,
                        progress: (String) -> Unit): Edition {
        val rows = roster(raw, owner)
        val plan = NexusInitialBaselines.Plan(raw, owner.manifestSha256, owner.opening, emptyList(), false)
        NexusNativeHost.initialize(c)
        var left = plan.ceiling
        val entries = rows.drop(7).mapIndexed { index, row ->
            signal.throwIfCanceled()
            val role = stream.roles[index]
            progress("$role · Verifying signed contents ${index + 1} of 9")
            val file = original(dir, role)
            val size = file.length()
            require(size in 200L..left)
            left -= size
            val namespace = row.getString("namespace")
            val revision = row.getString("revision")
            val sha = row.getString("candidateSha256")
            try {
                baseline.opening(c, plan, file, row, false, signal) { runtime ->
                    val checked = NexusFirstRevision.verify(file, runtime, role, namespace, revision, sha, plan.ceiling)
                    require(p.same(row, checked))
                    val signed = JSONObject(runtime.request("{\"method\":\"inspect\"}"))
                    require(signed.get("revision") == revision && signed.get("namespace") == namespace)
                    checkBinding(role, signed.getJSONObject("discovery").getJSONObject("nexusFirstFile"), rows, owner.preCreator)
                    require(JSONObject(runtime.request("{\"method\":\"derivativeValidate\"}")).get("state") == "structurally-admissible")
                    val routes = NexusInitialRoutes.read(checked) { request ->
                        signal.throwIfCanceled()
                        runtime.request(request)
                    }
                    require(routes.isNotEmpty() && file.length() == size)
                    Entry(role, namespace, revision, sha, size, routes.keys.sorted())
                }
            } catch (_: Exception) {
                signal.throwIfCanceled()
                reject("$role failed native signature, lineage, parameter or resource verification.")
            }
        }
        return Edition(owner.packSha256, owner.manifestSha256, entries)
    }

    private fun receipt(edition: Edition, owner: Grant): String {
        val routes = JSONObject()
        for (entry in edition.files) routes.put(entry.profile, JSONArray(entry.operations))
        return JSONObject().put("grantSha256", owner.grantSha256).put("operations", routes).toString()
    }

    /** Read this installation's index only. It never substitutes for the native
     * recheck, and no display string in the index becomes an invocation. */
    private fun saved(dir: File): Saved {
        require(dir.canonicalFile == dir && dir.isDirectory && p.sha.matches(dir.name))
        val control = load(File(dir, "grant.json"), CONTROL)
        val owner = parseGrant(docs.parse(control), control)
        val summary = docs.parse(load(File(dir, "receipt.json"), CONTROL))
        require(dir.name == owner.packSha256 && summary.get("grantSha256") == owner.grantSha256)
        val operations = summary.getJSONObject("operations")
        require(names(operations) == stream.roles.toSet())
        val raw = load(File(dir, "manifest.json"), stream.MAX_MANIFEST.toLong())
        val rows = roster(raw, owner)
        var left = owner.opening.maximumStoreBytes
        val entries = rows.drop(7).map { row ->
            val role = row.getString("profile")
            val size = original(dir, role).length()
            require(size in 200L..left)
            left -= size
            val names = operations.getJSONArray(role)
            val routes = (0 until names.length()).map { names.get(it) as String }
            require(routes.isNotEmpty() && routes == routes.distinct().sorted())
            Entry(role, row.getString("namespace"), row.getString("revision"),
                row.getString("candidateSha256"), size, routes)
        }
        return Saved(Edition(dir.name, owner.manifestSha256, entries), owner, raw)
    }

    fun installed(c: Context, damaged: (String) -> Unit = {}): List<Edition> =
        requireNotNull(root(c).listFiles()).filter { p.sha.matches(it.name) }.sortedByDescending { it.lastModified() }
            .mapNotNull { dir ->
                try { saved(dir).edition } catch (_: Exception) { damaged(dir.name); null }
            }

    fun verify(c: Context, id: String, signal: CancellationSignal, progress: (String) -> Unit): Edition {
        val dir = directory(c, id)
        val retained = saved(dir)
        return inspect(c, dir, retained.manifest, retained.grant, signal, progress).also {
            require(it == retained.edition)
        }
    }

    private fun sync(dir: File) {
        val fd = Os.open(dir.absolutePath, OsConstants.O_RDONLY, 0)
        try {
            check(OsConstants.S_ISDIR(Os.fstat(fd).st_mode))
            Os.fsync(fd)
        } finally { Os.close(fd) }
    }

    /** The release may carry two separately approved originals. Neither the
     * asset list nor a manifest inside the pack can nominate its own trust. */
    internal class AssetPins(private val pack: String, private val grant: String) {
        val available = p.sha.matches(pack) && p.sha.matches(grant) && pack != grant

        fun verifiedText(input: InputStream, cancel: () -> Unit): String {
            require(available)
            val out = ByteArrayOutputStream()
            val actual = docs.copy(input, out, CONTROL, cancel).first
            if (!p.equalSecret(actual, grant)) reject("The bundled receiver grant differs from the approved release.")
            return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray())).toString()
        }

        fun admit(owner: Grant): Grant {
            if (!available || !p.equalSecret(owner.grantSha256, grant) || !p.equalSecret(owner.packSha256, pack))
                reject("The bundled receiver grant does not match the approved Executables.")
            return owner
        }
    }

    private val bundled = AssetPins(BuildConfig.NEXUS_EXECUTABLE_PACK_SHA256, BuildConfig.NEXUS_EXECUTABLE_GRANT_SHA256)
    fun hasBundle() = bundled.available

    private fun <T> asset(c: Context, path: String, signal: CancellationSignal, read: (InputStream) -> T): T {
        if (!hasBundle()) reject("This release has no approved Executable pack.")
        signal.throwIfCanceled()
        return c.assets.open(path, AssetManager.ACCESS_STREAMING).use { input ->
            // Asset reads are local and synchronous. Check between bounded
            // reads; do not close a native AssetInputStream from a second thread.
            signal.throwIfCanceled()
            read(input).also { signal.throwIfCanceled() }
        }
    }

    fun readBundledGrant(c: Context, signal: CancellationSignal): Grant {
        val raw = asset(c, "nexus-executables/receiver-grant.json", signal) {
            bundled.verifiedText(it, signal::throwIfCanceled)
        }
        return bundled.admit(parseGrant(docs.parse(raw), raw))
    }

    fun installBundled(c: Context, reviewed: Grant, signal: CancellationSignal,
                       progress: (String) -> Unit): Edition {
        val owner = readBundledGrant(c, signal)
        return activate(c, owner, reviewed, signal, progress) { read ->
            asset(c, "nexus-executables/first-edition.nexexec", signal, read)
        }
    }

    fun install(c: Context, pack: Uri, grant: Uri, reviewed: Grant, signal: CancellationSignal,
                progress: (String) -> Unit): Edition {
        if (NexusNativeOutputGrant.overlaps(NexusNativeOutputGrant.identity(c, pack),
                NexusNativeOutputGrant.identity(c, grant))) reject("Select the pack and a separate independent owner grant.")
        val owner = readGrant(c, grant, signal)
        return activate(c, owner, reviewed, signal, progress) { read -> docs.reading(c, pack, signal, read) }
    }

    /** APK and owner-picked SAF bytes have exactly one admission path. */
    private fun activate(c: Context, owner: Grant, reviewed: Grant, signal: CancellationSignal,
                         progress: (String) -> Unit, source: ((InputStream) -> String) -> String): Edition {
        if (!p.equalSecret(owner.grantSha256, reviewed.grantSha256)) reject("Owner grant changed. Review it again.")
        return stream.publish(root(c), owner.packSha256, ::sync, signal::throwIfCanceled, { dir ->
            if (saved(dir).grant.grantSha256 != owner.grantSha256)
                reject("This pack already exists under a different grant. No files were replaced.")
            progress("Checking the selected pack against the retained edition")
            val selected = source { input ->
                docs.copy(input, null, owner.ceiling, signal::throwIfCanceled).first
            }
            if (!p.equalSecret(selected, owner.packSha256)) reject("The selected pack differs from the retained edition.")
            verify(c, owner.packSha256, signal, progress)
        }) { dir ->
            val raw = source { input ->
                stream.receive(input, dir, owner.ceiling, owner.packSha256, owner.manifestSha256, { manifest ->
                    roster(manifest, owner).drop(7).map { it.getString("candidateSha256") }
                }, signal::throwIfCanceled, progress)
            }
            val edition = inspect(c, dir, raw, owner, signal, progress)
            var remaining = owner.opening.maximumStoreBytes - edition.files.sumOf { it.bytes }
            for ((name, value) in listOf("grant.json" to owner.raw, "manifest.json" to raw,
                "receipt.json" to receipt(edition, owner))) {
                val data = p.utf8(value)
                if (data.size > CONTROL || data.size > remaining) reject("The private storage grant cannot retain this receipt.")
                remaining -= data.size
                stream.save(File(dir, name)) { it.write(data) }
            }
            edition
        }
    }

    private fun binding(edition: Edition, entry: Entry) = NexusPrivateReviewSource.Binding(
        "pack", edition.id, entry.namespace, entry.profile, entry.revision, entry.sha256, entry.bytes)

    fun opening(c: Context, id: String, profile: String): Intent {
        val retained = saved(directory(c, id))
        val entry = retained.edition.files.single { it.profile == profile }
        return NexusPrivateReviewSource.intent(c, binding(retained.edition, entry), retained.grant.opening.trust)
    }

    private fun retained(dir: File, pin: NexusPrivateReviewSource.Binding): Saved {
        val result = saved(dir)
        val edition = result.edition
        require(binding(edition, edition.files.single { it.profile == pin.profile }) == pin)
        return result
    }

    /** Preserved openings hash the complete file under the native read/work
     * meter. Reuse the exact inspection ceilings rather than a 64 MiB default;
     * this must never authorize computation, mutation or a task journal. */
    fun inspectionBudget(c: Context, pin: NexusPrivateReviewSource.Binding, trust: JSONObject): JSONObject {
        val opening = retained(directory(c, pin.key), pin).grant.opening
        require(p.same(opening.trust, trust))
        return NexusNativeTaskOptions.sessionBudget(opening)
    }

    fun file(c: Context, pin: NexusPrivateReviewSource.Binding): File {
        val dir = directory(c, pin.key)
        retained(dir, pin)
        return original(dir, pin.profile)
    }

    /** Use only the independently selected sixteen-member baseline manifest.
     * The caller still reopens under its separate trust, budget and exact pins. */
    fun baseline(c: Context, manifestSha256: String, row: JSONObject): File? {
        val role = row.getString("profile")
        if (role !in stream.roles) return null
        val edition = installed(c).singleOrNull { it.manifestSha256 == manifestSha256 } ?: return null
        val entry = edition.files.single { it.profile == role }
        require(entry.sha256 == row.getString("candidateSha256") && entry.revision == row.getString("revision") &&
            entry.namespace == row.getString("namespace"))
        return original(directory(c, edition.id), role)
    }
}
