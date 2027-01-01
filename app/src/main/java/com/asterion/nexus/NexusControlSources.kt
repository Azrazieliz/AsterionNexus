package com.asterion.nexus

import android.content.Context
import android.os.ParcelFileDescriptor
import com.openlocal.office.core.FgTeraboxClient
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest

/**
 * Nexus-local source resolution for the separate Control read grant. Neither a
 * Pin nor a registered location is a permission. The caller supplies the live
 * signer/grant check; no caller path, trust options or original URI is accepted.
 */
internal object NexusControlSources {
    private val P = NexusCorpusProtocol
    const val MAX_BYTES = Long.MAX_VALUE // extent is a signed positive Android file offset, not a content limit
    const val MAX_READ = 64 * 1024
    private val mimePattern = Regex("[A-Za-z0-9.+_-]+/[A-Za-z0-9.+_-]+")
    class Failure(val code: String) : IOException(code)

    private inline fun <T> source(action: () -> T): T = try {
        action()
    } catch (e: Failure) {
        throw e
    } catch (_: FileNotFoundException) {
        throw Failure("MISSING")
    } catch (_: Exception) {
        throw Failure("UNREADABLE")
    } catch (_: LinkageError) {
        throw Failure("UNREADABLE")
    }

    /** The public identifier never doubles as a file locator. A related
     * original carries its exact owner-selected Character, not an inferred link
     * to every equal-hash copy, collection sibling or identity match. */
    data class Pin(
        val revision: String, val type: String, val bytes: Long, val sha256: String, val mime: String,
        val label: String, internal val locator: String, internal val anchor: String, val parent: Pin? = null,
        internal val knowledge: NexusControlKnowledge.Origin? = null,
        internal val portable:NexusControlPortableRevision.Origin?=null
    ) {
        init {
            require(P.sha.matches(revision) && P.sha.matches(sha256) && P.sha.matches(anchor))
            require(bytes in 1..MAX_BYTES && mime.length <= 128 && mimePattern.matches(mime))
            require(label.length <= 96 && label.none { it.isISOControl() })
            require(knowledge == null || (type == "K01" && locator == knowledge.locator))
            require(portable==null||(knowledge==null&&parent==null&&type==NexusControlPortableRevision.TYPE_PREFIX+portable.source.profile&&locator==portable.locator&&revision==portable.source.revision&&bytes>=200&&mime==NexusAsterionPackage.MIME))
            when (type) {
                NexusControlAssets.MANIFEST -> require(parent == null && P.sha.matches(locator) &&
                    sha256 == anchor && mime == "application/json")
                NexusControlRigClip.TYPE -> require(parent == null && P.sha.matches(locator) &&
                    mime == NexusAnimationRigClip.MIME)
                "asset.E01", "asset.E02", "asset.E03", "asset.E04", "asset.E05", "asset.E06", "asset.E07" ->
                    require(parent == null && P.sha.matches(locator) &&
                        mime == NexusCreativeMedia.mime(type.removePrefix("asset.")))
                NexusControlCreativeBrief.EDIT -> require(parent == null && P.sha.matches(locator) &&
                    sha256 == anchor && mime == "application/json")
                NexusControlCreativeBrief.TIMED -> require(parent == null && P.sha.matches(locator) &&
                    mime == "video/quicktime")
                NexusControlCreativeBrief.MOVIE -> require(parent == null && P.sha.matches(locator) &&
                    mime == "image/apng")
                "K01" -> require(parent == null && P.sha.matches(locator) && bytes >= 200 &&
                    mime == NexusAsterionPackage.MIME)
                "library.original" -> {
                    val id=requireNotNull(locator.toLongOrNull())
                    require(parent==null&&knowledge==null&&id>0&&id.toString()==locator&&
                        NexusRegisteredSource.revision(id,sha256,bytes)==revision)
                }
                "original" -> {
                    val id = requireNotNull(locator.toLongOrNull())
                    require(parent?.type == "K01" && parent.knowledge == null && id > 0 && id.toString() == locator &&
                        NexusRegisteredSource.revision(id, sha256, bytes) == revision)
                }
                else -> if(portable==null||!type.startsWith(NexusControlPortableRevision.TYPE_PREFIX))throw Failure("OUT_OF_SCOPE")
            }
        }

        val itemId = P.digest("nexus.control.v1:$type:$locator")
        fun descriptor() = JSONObject().put("itemId", itemId).put("revision", revision).put("type", type)
            .put("bytes", bytes).put("sha256", sha256).put("mime", mime).apply {
                parent?.let { put("parentItemId", it.itemId).put("parentRevision", it.revision) }
            }

        /** Private Nexus grant store ONLY. Never return this to a consumer. */
        fun json(): JSONObject = descriptor().put("locator", locator).put("anchor", anchor)
            .put("label", label).apply {
                parent?.let { put("parent", it.json()) }
                knowledge?.let { put("knowledge", it.json()) }
                portable?.let{put("portable",it.json())}
            }
            .also { require(P.utf8(it.toString()).size <= 4096) }
    }

    fun parse(json: JSONObject): Pin = try {
        fun decode(j: JSONObject, characterOnly: Boolean): Pin {
            require(!characterOnly || (j.get("type") == "K01" && !j.has("parent")))
            val bytes = j.get("bytes")
            require(bytes is Int || bytes is Long)
            val parent = if (j.has("parent")) decode(j.getJSONObject("parent"), true) else null
            val pin = Pin(j.get("revision") as String, j.get("type") as String, j.getLong("bytes"),
                j.get("sha256") as String, j.get("mime") as String, j.get("label") as String,
                j.get("locator") as String, j.get("anchor") as String, parent,
                j.optJSONObject("knowledge")?.let { NexusControlKnowledge.Origin.read(it) },
                j.optJSONObject("portable")?.let{NexusControlPortableRevision.Origin.read(it)})
            require(P.same(j, pin.json()))
            return pin
        }
        decode(json, false)
    } catch (_: Exception) { throw Failure("OUT_OF_SCOPE") }

    /** These local receipt rows are owner picker hints only. Verify each
     * selected pin before saving a grant and again on every consumer open. */
    fun choices(c: Context): List<Pin> = source {
        NexusFirstFiles.entries(c).mapNotNull { row ->
            if (row.optString("profile") != "K01") null
            else try { candidate(row) } catch (_: Exception) { null }
        }
    }

    internal fun candidate(row: JSONObject): Pin {
        val namespace = row.getString("namespace")
        val key = row.getString("key")
        val bytes = row.get("bytes")
        require((bytes is Long || bytes is Int) && row.get("schema") == "nexus.first-file-receipt/1" && row.get("profile") == "K01" &&
            !row.has("incomplete") && row.get("published") == false && row.get("qualityAccepted") == false &&
            P.uuid.matches(namespace) && key == P.digest(namespace))
        val trust = row.getJSONObject("trust")
        val keys = trust.getJSONObject("trustedKeys")
        val binding = row.getJSONObject("binding")
        require(keys.length() == 1 && keys.getJSONArray(namespace).length() == 1 &&
            binding.get("publicTrustSha256") == P.digest(trust) && binding.get("previous") == JSONObject.NULL &&
            P.sha.matches(row.getString("manifestChunk")) && P.sha.matches(row.getString("closureDigest")))
        return Pin(row.getString("revision"), "K01", row.getLong("bytes"), row.getString("sha256"),
            NexusAsterionPackage.MIME, "Character · First edition " + namespace.take(8), key, P.digest(row))
    }

    private fun first(c: Context, pin: Pin): Pair<File, JSONObject> = source {
        val receipt = NexusFirstFiles.receipt(c, pin.locator)
        if (candidate(receipt) != pin) throw Failure("STALE")
        val file = NexusFirstFiles.baseline(c, "K01", receipt.getString("namespace"),
            pin.revision, pin.sha256, pin.bytes) ?: throw Failure("MISSING")
        file to receipt
    }

    /** Only for an already hash-bound, local signed-file candidate. Closure
     * verification meters hashing, parsing and signature work separately from
     * the input extent. The default 100M work can fail below the 32 MiB UI cap.
     * Keep defaults for small inputs. Scale only work and repeat reads, under
     * the exact verified byte extent; memory is HALF the native
     * default. The runtime still admits the session against its process ledger.
     * This is not a request option or a grant for another file or operation. */
    internal fun inspectionBudget(bytes: Long, ceiling: Long): JSONObject? {
        require(ceiling in 200..MAX_BYTES && bytes in 200..ceiling)
        val work = if(bytes>Long.MAX_VALUE/8)Long.MAX_VALUE else bytes*8
        if (work <= 100_000_000L) return null
        return JSONObject().put("work", work)
            .put("read_bytes", (if(bytes>Long.MAX_VALUE/2)Long.MAX_VALUE else bytes*2).coerceAtLeast(64L shl 20))
            .put("memory_bytes", 128L shl 20).put("output_bytes", 16L shl 20)
            .put("depth", 128).put("branches", 100_000L)
    }

    /** Standalone read-only native inspection: no embedded corpus client, task
     * runtime, inference, editing or trust supplied by the recipient. */
    private fun signed(c: Context, pin: Pin, file: File, row: JSONObject) = source {
        val namespace = row.getString("namespace")
        val options = NexusNativeDocumentSession.validatedTrust(row.getJSONObject("trust").toString())
            .put("revision", pin.revision).put("preservedBaselineSha256", pin.sha256)
            .put("compute", false).put("edit", false)
        inspectionBudget(pin.bytes, MAX_BYTES)?.let { options.put("budget", it) }
        NexusNativeHost.initialize(c)
        NativePackage(file, options.toString()).use { runtime ->
            val observed = NexusFirstRevision.verify(file, runtime, "K01", namespace, pin.revision, pin.sha256, pin.bytes)
            require(observed.get("manifestChunk") == row.get("manifestChunk") &&
                observed.get("closureDigest") == row.get("closureDigest"))
            val inspection = JSONObject(runtime.request("{\"method\":\"inspect\"}"))
            val discovery = inspection.getJSONObject("discovery")
            require(inspection.get("revision") == pin.revision && !discovery.has("privateClinicalDraft") &&
                P.same(discovery.getJSONObject("nexusFirstFile"), row.getJSONObject("binding")))
            require(JSONObject(runtime.request("{\"method\":\"derivativeValidate\"}")).get("state") ==
                "structurally-admissible")
            require("character.correspondence" in NexusInitialRoutes.read(observed, runtime::request))
        }
    }

    private data class Location(val item: NexusRegistry.Item, val anchor: String)

    /** No database creation, hash-only lookup, fallback provider, evicted
     * substitute or publication staging row. Both local and cloud sources are
     * bound to the exact registered origin and account, which stay private. */
    private fun location(c: Context, id: Long): Location = source {
        val registry = NexusRegistry(c)
        registry.corpusReadDatabase().use { db ->
            db.rawQuery(
                "SELECT l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length," +
                    "l.origin_key,l.created_at,EXISTS(SELECT 1 FROM publication_staging p WHERE p.sha256=l.sha256) " +
                    "FROM locations l JOIN originals o ON o.sha256=l.sha256 WHERE l.id=?", arrayOf(id.toString())
            ).use { rows ->
                if (!rows.moveToFirst()) throw Failure("MISSING")
                if (rows.getInt(8) != 0) throw Failure("OUT_OF_SCOPE")
                val item = NexusRegistry.Item(id, rows.getString(0), rows.getString(1), rows.getString(2),
                    rows.getString(3), rows.getString(4), rows.getLong(5))
                if (NexusAsterionPackage.supports(item.displayName, item.mime)) throw Failure("OUT_OF_SCOPE")
                val identity = JSONObject().put("source", item.sourceKind).put("account", item.accountKey)
                    .put("origin", rows.getString(6)).put("created", rows.getLong(7))
                if (item.sourceKind == "cloud-verified") {
                    val remote = registry.exactVerifiedCloudLocation(item) ?: throw Failure("STALE")
                    try { FgTeraboxClient.forScope(c, remote.account).requireScope(remote.account) }
                    catch (_: IOException) { throw Failure("REVOKED") }
                    identity.put("fsId", remote.fsId).put("path", remote.path).put("md5", remote.md5)
                }
                Location(item, P.digest(identity))
            }
        }
    }

    private fun original(parent: Pin?, location: Location): Pin {
        val item = location.item
        return Pin(NexusRegisteredSource.revision(item.locationId, item.sha256, item.length), if(parent==null)"library.original" else "original",
            item.length, item.sha256, item.mime, item.displayName.filterNot { it.isISOControl() }.take(96),
            item.locationId.toString(), location.anchor, parent)
    }

    fun related(c: Context, character: Pin, item: NexusRegistry.Item, check: () -> Unit): Pin {
        check()
        if (character.type != "K01" || character.knowledge != null || item.locationId <= 0) throw Failure("OUT_OF_SCOPE")
        val observed = location(c, item.locationId)
        val current = observed.item
        if (current.sha256 != item.sha256 || current.accountKey != item.accountKey ||
            current.sourceKind != item.sourceKind || current.length != item.length ||
            current.mime != item.mime || current.displayName != item.displayName) throw Failure("STALE")
        val pin = source { original(character, observed) }
        verify(c, pin, check)
        return pin
    }

    fun independent(c:Context,item:NexusRegistry.Item,check:()->Unit):Pin{
        check();val observed=location(c,item.locationId);val current=observed.item
        if(current.sha256!=item.sha256||current.accountKey!=item.accountKey||current.sourceKind!=item.sourceKind||
            current.length!=item.length||current.mime!=item.mime||current.displayName!=item.displayName)throw Failure("STALE")
        val pin=source{original(null,observed)};verify(c,pin,check);return pin
    }

    private fun exact(c: Context, pin: Pin): NexusRegistry.Item = source {
        val current = location(c, pin.locator.toLong())
        if (original(pin.parent, current) != pin) throw Failure("STALE")
        current.item
    }

    fun verify(c: Context, pin: Pin, check: () -> Unit) = open(c, pin, check).use { }

    fun open(c: Context, pin: Pin, check: () -> Unit): Session {
        check()
        if(pin.portable!=null)return source{NexusControlPortableRevision.open(c,pin,check)}
        if (pin.knowledge != null) return source { NexusControlKnowledge.open(c, pin, check) }
        if (pin.type.startsWith("asset.")) return source { NexusControlAssets.open(c, pin, check) }
        if (pin.type == NexusControlCreativeBrief.EDIT || pin.type == NexusControlCreativeBrief.MOVIE ||
            pin.type == NexusControlCreativeBrief.TIMED)
            return source { NexusControlAnimation.open(c, pin, check) }
        val parent = pin.parent
        if (parent == null && pin.type!="library.original") {
            val (file, receipt) = first(c, pin)
            check()
            return Session.openCharacter(source { file.inputStream() }, pin, check,hashStorage(c), { first(c, pin) }) {
                signed(c, pin, file, receipt)
            }
        }
        parent?.let{verify(c,it,check)}
        val item = exact(c, pin)
        check()
        val stream = source {
            if (item.sourceKind == "cloud-verified") {
                val fd = NexusCloudRetention.openExactRemote(c, item)
                try { ParcelFileDescriptor.AutoCloseInputStream(fd) }
                catch (e: Throwable) { fd.close(); throw e }
            } else NexusRegistry(c).original(item).inputStream()
        }
        return Session.open(stream, pin, check,hashStorage(c)) { parent?.let{first(c,it)}; exact(c, pin) }
    }

    internal fun hashStorage(c:Context)=File(c.cacheDir.canonicalFile,"control-block-verification")

    /** Do not transfer a descriptor to a peer: it could outlive revocation.
     * Each returned range is verified against the full-file admission pass on
     * this same descriptor. Per-block hashes detect in-place changes even if
     * length, pathname, mtime and provider metadata have not changed. */
    class Session private constructor(
        private val stream: FileInputStream, private val pin: Pin, private val hashes: NexusControlBlockIndex,
        private val check: () -> Unit, private val current: () -> Unit,
        private val surface: NexusCreativeSurface.Projection?
    ) : ControlRangeReader {
        @Volatile private var closed = false
        override fun close() {
            closed = true
            try{stream.close()}finally{hashes.close()}
        }

        private fun live() {
            check()
            if (closed) throw Failure("REVOKED")
            if (Thread.currentThread().isInterrupted) throw Failure("UNREADABLE")
        }

        private fun block(index: Long, buffer: ByteArray): Int = source {
            val start = index * MAX_READ
            val length = minOf(MAX_READ.toLong(), pin.bytes - start).toInt()
            stream.channel.position(start)
            var copied = 0
            while (copied < length) {
                val n = stream.read(buffer, copied, length - copied)
                if (n <= 0) throw Failure("STALE")
                copied += n
            }
            surface?.project(start, buffer, copied)
            length
        }

        private fun extent() = source {
            if (stream.channel.size() != pin.bytes) throw Failure("STALE")
        }

        private fun seal() {
            live()
            extent()
            current();live()
            if(hashes.ready)return // expected block hashes are bound to an earlier complete verified SHA of this exact pin
            val digest = MessageDigest.getInstance("SHA-256")
            val blockHash = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(MAX_READ)
            for (index in 0L until hashes.blocks) {
                if (index % 16L == 0L) live()
                val n = block(index, buffer)
                digest.update(buffer, 0, n)
                blockHash.update(buffer, 0, n)
                hashes.append(index,blockHash.digest())
            }
            if (P.hex(digest.digest()) != pin.sha256) throw Failure("STALE")
            extent()
            current()
            live()
            hashes.commit(::live)
            live()
        }

        @Synchronized override fun read(offset: Long, count: Int): ByteArray {
            try {
                live()
                if (count !in 1..MAX_READ || offset < 0 || offset > pin.bytes - count) throw Failure("OUT_OF_SCOPE")
                current()
                extent()
                val result = ByteArray(count)
                val buffer = ByteArray(MAX_READ)
                val hash = MessageDigest.getInstance("SHA-256")
                val expected=ByteArray(32)
                var copied = 0
                while (copied < count) {
                    live()
                    val at = offset + copied
                    val index = at / MAX_READ
                    val within = (at % MAX_READ).toInt()
                    val n = block(index, buffer)
                    hash.update(buffer, 0, n)
                    hashes.get(index,expected)
                    if (!MessageDigest.isEqual(hash.digest(), expected)) throw Failure("STALE")
                    val take = minOf(n - within, count - copied)
                    buffer.copyInto(result, copied, within, within + take)
                    copied += take
                }
                extent()
                current()
                live()
                return result
            } catch (e: Throwable) {
                runCatching { close() }
                throw e
            }
        }

        companion object {
            /** Seal the exact source before making a size-based observation
             * allowance. No read can escape a failed or revoked inspection. */
            internal fun openCharacter(stream: FileInputStream, pin: Pin, check: () -> Unit,
                                       current: () -> Unit, inspect: () -> Unit): Session = openCharacter(stream,pin,check,null,current,inspect)
            internal fun openCharacter(stream: FileInputStream, pin: Pin, check: () -> Unit,
                                       storage:File?,current: () -> Unit, inspect: () -> Unit): Session {
                val session = open(stream, pin, check,storage,current)
                try {
                    if (pin.type != "K01") throw Failure("OUT_OF_SCOPE")
                    inspect()
                    current()
                    session.live()
                    return session
                } catch (e: Throwable) {
                    runCatching { session.close() }
                    throw e
                }
            }

            internal fun open(stream: FileInputStream, pin: Pin, check: () -> Unit, current: () -> Unit): Session =
                open(stream,pin,check,null,current)
            internal fun open(stream:FileInputStream,pin:Pin,check:()->Unit,storage:File?,current:()->Unit):Session =
                sealAsset(stream,pin,check,null,storage=storage,current=current)

            internal fun sealAsset(stream: FileInputStream, pin: Pin, check: () -> Unit,
                                projection: NexusCreativeSurface.Projection?, rig: NexusCreativeRig? = null,
                                storage:File?=null,current: () -> Unit): Session {
                try {
                    // Stereo always needs JSON replacement. Only an exact,
                    // separately attested direct rig admits unchanged bytes.
                    if (rig != null) {
                        if (pin.type != "asset.E03" || projection != null || rig.sha != pin.sha256 ||
                            rig.bytes != pin.bytes) throw Failure("OUT_OF_SCOPE")
                    } else if ((projection != null) != (pin.type == "asset.E03")) throw Failure("OUT_OF_SCOPE")
                    check();val hashes=NexusControlBlockIndex.open(storage,pin.bytes,P.digest(pin.json()),pin.sha256,check)
                    val session=Session(stream,pin,hashes,check,current,projection)
                    try{return session.also{it.seal()}}catch(e:Throwable){session.close();throw e}
                } catch (e: Throwable) {
                    runCatching { stream.close() }
                    throw e
                }
            }
        }
    }
}
