package com.asterion.nexus

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.UTFDataFormatException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.SignatureException
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Consent for bounded component learning on the phone, not training, evaluation
 * or an issuer. Partner/library_read grants never reach this entry point.
 * Review uses the existing registry proof frontier, not a second media catalogue.
 */
internal object NexusLibraryLearningApproval {
    private const val ALIAS = "nexus.owner.library-component-learning.v1"
    private const val SCHEMA = "nexus.owner-library-component-learning/1"
    private const val LEDGER = "owned-library-component-learning-v1.sqlite"
    const val RECIPE_VERSION = "nexus-library-native-component/1"
    private val RECIPE = Regex("nexus-library-native-component/[1-9][0-9]{0,8}")
    private const val MAX_WIRE_BYTES = 48_000
    private const val REVIEW_WINDOW = 10L * 60 * 1000
    private const val APPROVAL_WINDOW = 30L * 24 * 60 * 60 * 1000
    const val MAX_ORIGINALS = 16
    const val BATCH_SIZE = MAX_ORIGINALS
    private const val HISTORICAL_BATCH_SIZE = 4
    private const val HISTORICAL_MAX_ORIGINALS = 64
    private const val REVIEW_PAGE_SIZE = 128
    private val HEX = Regex("[0-9a-f]{64}")
    private val STAMP = Regex("[0-9a-f]{32}:[0-9]{1,19}")
    private fun pin(s: String) = s.also { require(HEX.matches(it) && it.any { digit -> digit != '0' }) }
    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(java.util.Locale.ROOT,it.toInt() and 255) }

    open class Unavailable(message: String) : IllegalStateException(message)

    class CatalogueChanged:Unavailable("Library changed during review. Start again from the newest originals.")

    enum class Profile(val code: String, val label: String, val objective: String, val format: String,
                       val mime: Set<String>, val maximumSourceBytes: Long, val minimumSourceBytes: Long = 1L) {
        DRAWING("E01", "Drawing", "learn from small original-pixel regions", "PNG or JPEG",
            setOf("image/png", "image/jpeg"), 32L shl 20),
        SCENE("E02", "Realistic images", "learn from small original-pixel regions", "PNG or JPEG",
            setOf("image/png", "image/jpeg"), 32L shl 20),
        VOICE("E06", "Vocal acoustics", "learn acoustic continuation and waveform reconstruction from real recordings", "WAV, FLAC, MP3, AAC, Ogg or other supported audio",
            setOf("audio/wav","audio/x-wav","audio/flac","audio/x-flac","audio/mpeg","audio/mp4","audio/aac","audio/ogg","audio/opus","application/ogg","application/x-flac"), 0xffff_ffffL+8L),
        WRITING("E07", "Writing", "learn what text follows nearby text", "UTF-8 plain text",
            setOf("text/plain"), 1L shl 20, 32L);

        companion object {
            fun parse(code: String): Profile = entries.firstOrNull { it.code == code }
                ?: throw Unavailable("This tool doesn’t have a Library learning path.")
        }
    }

    /** E07 uses an independent text-custody scheme. Until its held-out
     * passage commitments are enforced at both boundaries, it must not enter
     * this new route just because a plain-text component exists. */
    fun supports(profile: String): Boolean = profile in setOf(Profile.DRAWING.code,Profile.SCENE.code,Profile.VOICE.code)

    /** Registered location and immutable content, not a URI grant or a provider id. */
    data class Pin(val locationId: Long, val sha256: String, val length: Long, val mime: String,
                   val registeredSelectionKey: String) {
        init {
            require(locationId > 0 && length > 0 && mime.length in 1..64 && mime.all { it in '!'..'~' })
            pin(sha256)
            val prefix = "registered:2:$locationId:"
            require(registeredSelectionKey.startsWith(prefix) && HEX.matches(registeredSelectionKey.removePrefix(prefix)))
        }
        companion object {
            fun capture(item: NexusRegistry.Item): Pin = Pin(item.locationId, item.sha256, item.length,
                item.mime, item.registeredSelectionKey())
        }
    }

    data class Preview(val pin: Pin, val displayName: String)

    class Review internal constructor(
        val profile: Profile,
        val nameContains: String,
        val maximumOriginals: Int,
        val approvedStorageBytes: Long,
        val registryRevision: String,
        val capturedAtUtcMs: Long,
        entries: List<Preview>,
        /** The review does not promise a complete census beyond its bounded selection. */
        val selectionLimited: Boolean,
        observedEntries: List<Preview> = entries,
        internal val beforeLocationId:Long? = null,
        internal val previousApproval:String? = null,
        internal val unavailableOriginals:Int = 0
    ) {
        val entries = java.util.Collections.unmodifiableList(entries.toList())
        internal val observedEntries = java.util.Collections.unmodifiableList(observedEntries.toList())
        val totalSourceBytes get() = entries.sumOf { it.pin.length }
        val count get() = entries.size
        internal val nextBeforeLocationId get()=if(selectionLimited)observedEntries.last().pin.locationId else null
        internal fun nextOlderPage():NexusLibraryReviewCursor?=nextBeforeLocationId?.let{before->
            NexusLibraryReviewCursor(profile.code,nameContains,maximumOriginals,approvedStorageBytes,registryRevision,before)
        }

        init {
            require(maximumOriginals in 1..MAX_ORIGINALS && this.observedEntries.size in 1..maximumOriginals)
            require(beforeLocationId==null || beforeLocationId>this.observedEntries.first().pin.locationId)
            require(this.observedEntries.zipWithNext().all { (left, right) -> left.pin.locationId > right.pin.locationId })
            require(this.observedEntries.distinctBy { it.pin.sha256 }.size == this.observedEntries.size)
            if(previousApproval==null)require(unavailableOriginals==0)
            else {
                pin(previousApproval)
                require(!selectionLimited && beforeLocationId==null && unavailableOriginals>=0 &&
                    unavailableOriginals==maximumOriginals-this.observedEntries.size)
            }
            val chosen = this.entries.map { it.pin.locationId }.toSet()
            require(this.entries.isNotEmpty() &&
                this.observedEntries.filter { it.pin.locationId in chosen } == this.entries)
            NexusCreatorSpans.range(approvedStorageBytes)
        }

        /** Accept only an explicit nonempty subset of the rows already shown.
         * Do not consult a new catalogue, refill a removed row or accept caller
         * supplied order. Unchecked originals get no teaching commitment. */
        fun withSelected(selectedLocationIds: Set<Long>): Review {
            val selected = selectedLocationIds.toSet()
            require(selected.isNotEmpty()) { "Keep at least one original in this study." }
            val retained = entries.filter { it.pin.locationId in selected }
            require(retained.size == selected.size) { "A selected original was not in this reviewed group." }
            return Review(profile, nameContains, maximumOriginals, approvedStorageBytes, registryRevision,
                capturedAtUtcMs,retained,selectionLimited,observedEntries,beforeLocationId,previousApproval,unavailableOriginals)
        }
    }

    /** Canonical signed scope. No raw bytes, file paths, names or arbitrary caller text.
     * Each recorded location, digest, representation, order, bound and expiry is exact. */
    internal class Manifest(
        val id: String,
        val profile: Profile,
        val registryRevision: String,
        val filterSha256: String,
        val ownerSha256: String,
        val approvedStorageBytes: Long,
        val approvedAtUtcMs: Long,
        val expiresAtUtcMs: Long,
        entries: List<Pin>,
        val recipeVersion: String = RECIPE_VERSION,
        val batchSize: Int = BATCH_SIZE
    ) {
        val sources: List<Pin> = java.util.Collections.unmodifiableList(entries.toList())
        init {
            require(UUID.fromString(id).toString() == id && STAMP.matches(registryRevision) && RECIPE.matches(recipeVersion))
            pin(filterSha256); pin(ownerSha256)
            NexusCreatorSpans.range(approvedStorageBytes)
            require(approvedAtUtcMs > 0 && Math.addExact(approvedAtUtcMs, APPROVAL_WINDOW) == expiresAtUtcMs)
            val maximum = when (batchSize) {
                BATCH_SIZE -> MAX_ORIGINALS
                HISTORICAL_BATCH_SIZE -> HISTORICAL_MAX_ORIGINALS
                else -> throw IllegalArgumentException("Invalid signed Library group size")
            }
            require(sources.size in 1..maximum && sources.distinctBy { it.sha256 }.size == sources.size)
            require(approvedStorageBytes >= NexusCreatorSpans.MIN_BYTES * ((sources.size + batchSize - 1) / batchSize))
            require(sources.zipWithNext().all { (left, right) -> left.locationId > right.locationId })
            require(sources.all { it.mime in profile.mime && it.length in profile.minimumSourceBytes..profile.maximumSourceBytes })
        }

        fun current(now: Long) = now in approvedAtUtcMs until expiresAtUtcMs

        fun wire(): ByteArray {
            val sink = ByteArrayOutputStream()
            DataOutputStream(sink).use { out ->
                out.writeUTF(SCHEMA)
                out.writeUTF(id)
                out.writeUTF(profile.code)
                out.writeUTF(recipeVersion)
                out.writeUTF(registryRevision)
                out.writeUTF(filterSha256)
                out.writeUTF(ownerSha256)
                out.writeLong(approvedStorageBytes)
                out.writeLong(approvedAtUtcMs)
                out.writeLong(expiresAtUtcMs)
                out.writeInt(batchSize)
                out.writeInt(sources.size)
                for (p in sources) {
                    out.writeLong(p.locationId)
                    out.writeUTF(p.sha256)
                    out.writeLong(p.length)
                    out.writeUTF(p.mime)
                    out.writeUTF(p.registeredSelectionKey)
                }
            }
            return sink.toByteArray().also { require(it.size <= MAX_WIRE_BYTES) }
        }

        fun verify(owner: PublicKey, proof: ByteArray): Boolean =
            sha(owner.encoded) == ownerSha256 && proof.size in 8..128 &&
                Signature.getInstance("SHA256withECDSA").run {
                    initVerify(owner); update(wire()); verify(proof)
                }

        companion object {
            fun read(bytes: ByteArray): Manifest {
                require(bytes.size in 1..MAX_WIRE_BYTES)
                return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                    require(input.readUTF() == SCHEMA)
                    val id = input.readUTF()
                    val profile = Profile.parse(input.readUTF())
                    val recipe = input.readUTF()
                    val stamp = input.readUTF()
                    val filter = input.readUTF()
                    val owner = input.readUTF()
                    val maximum = input.readLong()
                    val start = input.readLong()
                    val expires = input.readLong()
                    val groupSize = input.readInt()
                    val count = input.readInt()
                    require(count in 1..HISTORICAL_MAX_ORIGINALS)
                    val sources = List(count) {
                        Pin(input.readLong(), input.readUTF(), input.readLong(), input.readUTF(), input.readUTF())
                    }
                    val result = Manifest(id, profile, stamp, filter, owner, maximum, start, expires, sources, recipe, groupSize)
                    require(input.read() == -1 && bytes.contentEquals(result.wire()))
                    result
                }
            }
        }
    }

    class Approval private constructor(private val signed: Manifest, val approvalSha256: String) {
        val profile get() = signed.profile.code
        val recipeVersion get() = signed.recipeVersion
        val approvedStorageBytes get() = signed.approvedStorageBytes
        val approvedAtUtcMs get() = signed.approvedAtUtcMs
        val expiresAtUtcMs get() = signed.expiresAtUtcMs
        val sources get() = signed.sources
        val batchSize get() = signed.batchSize
        val batchCount get() = (sources.size + batchSize - 1) / batchSize
        fun batchStorageBytes(index: Int): Long {
            require(index in 0 until batchCount)
            return approvedStorageBytes / batchCount + if (index.toLong() < approvedStorageBytes % batchCount) 1L else 0L
        }
        fun batch(index: Int): List<Pin> {
            require(index in 0 until batchCount)
            val first = index * batchSize
            return sources.subList(first, minOf(first + batchSize, sources.size))
        }

        companion object {
            internal fun authenticated(signed: Manifest, address: String, owner: PublicKey,
                                       proof: ByteArray, now: Long): Approval {
                require(sha(signed.wire()) == address && signed.verify(owner, proof)) { "The phone approval changed." }
                if (!supports(signed.profile.code))
                    throw Unavailable("This tool’s independent review material is not yet isolated from Library learning.")
                if (signed.recipeVersion != RECIPE_VERSION || signed.batchSize != BATCH_SIZE)
                    throw Unavailable("This Library approval uses a different training group. Review the scope again.")
                if (!signed.current(now)) throw Unavailable("This Library approval has expired. Review the scope again.")
                return Approval(signed, address)
            }
        }
    }

    private fun canonicalFilter(name: String): String = name.trim().also {
        require(it.length <= 160 && it.none { ch -> ch.isISOControl() })
    }

    private const val LOCAL_ONLY = """l.source_kind<>'cloud-verified' AND l.source_kind NOT LIKE 'nexus-%'
       AND NOT EXISTS (SELECT 1 FROM publication_staging s WHERE s.sha256=o.sha256)
       AND NOT EXISTS (SELECT 1 FROM local_evictions e WHERE e.sha256=o.sha256)
       AND NOT EXISTS (SELECT 1 FROM content_relations r WHERE r.output_sha=o.sha256)"""

    private fun item(row: android.database.Cursor) = NexusRegistry.Item(row.getLong(0), row.getString(1),
        row.getString(2), row.getString(3), row.getString(4), row.getString(5), row.getLong(6))

    internal data class ReviewSelection<T>(val originals:List<T>,val selectionLimited:Boolean)

    /** Scan metadata in exact descending location pages. Duplicates and
     * unavailable originals cannot spend the selected-original budget. Stop
     * only at the end of the coherent catalogue or one additional genuinely
     * eligible original; the signed native lesson size is unchanged. */
    internal fun <T> selectReviewOriginals(maximum:Int,check:()->Unit,sameRevision:()->Unit,
        readPage:(Long?,Int)->List<T>,location:(T)->Long,hash:(T)->String,beforeLocationId:Long?=null,
        locallyPresent:(T)->Boolean):ReviewSelection<T>{
        require(maximum in 1..MAX_ORIGINALS && (beforeLocationId==null || beforeLocationId>0L))
        val chosen=ArrayList<T>(maximum)
        val selectedHashes=HashSet<String>(maximum)
        var before:Long?=beforeLocationId
        while(true){
            check();sameRevision()
            val rows=readPage(before,REVIEW_PAGE_SIZE)
            require(rows.size<=REVIEW_PAGE_SIZE)
            sameRevision()
            for(row in rows){
                check()
                val id=location(row)
                require(id>0&&(before?.let{id<it}?:true)){"Library review cursor didn’t advance."}
                before=id
                val digest=hash(row)
                if(digest in selectedHashes||!locallyPresent(row))continue
                if(chosen.size==maximum){check();sameRevision();return ReviewSelection(chosen,true)}
                selectedHashes.add(digest)
                chosen.add(row)
            }
            if(rows.size<REVIEW_PAGE_SIZE){check();sameRevision();return ReviewSelection(chosen,false)}
        }
    }

    internal fun requireReviewFrontier(expected:String,actual:String) {
        if(expected!=actual)throw CatalogueChanged()
    }

    /** Preview does not take a permission, read teaching payloads, refresh an
     * account or resolve a mutable filename to an arbitrary cloud equivalent. */
    fun review(c: Context, profile: String, nameContains: String, maxOriginals: Int,
               approvedStorageBytes: Long, signal: CancellationSignal): Review =
        reviewPage(c,profile,nameContains,maxOriginals,approvedStorageBytes,signal,null,null)

    /** Another group is a new review, not continuation of an approval.
     * Browse the same catalogue frontier with a strict older location bound. */
    fun older(c:Context,previous:Review,signal:CancellationSignal):Review =
        older(c,previous.nextOlderPage() ?: throw Unavailable("No older eligible originals in this review."),signal)

    internal fun older(c:Context,cursor:NexusLibraryReviewCursor,signal:CancellationSignal):Review =
        reviewPage(c,cursor.profile,cursor.filter,cursor.maximumOriginals,
            cursor.storageBytes,signal,cursor.beforeLocationId,cursor.registryRevision)

    private fun reviewPage(c:Context,profile:String,nameContains:String,maxOriginals:Int,
                           approvedStorageBytes:Long,signal:CancellationSignal,beforeLocationId:Long?,
                           expectedRevision:String?):Review {
        require((beforeLocationId==null)==(expectedRevision==null))
        require(maxOriginals in 1..MAX_ORIGINALS)
        NexusCreatorSpans.range(approvedStorageBytes)
        val mode = Profile.parse(profile)
        if (!supports(profile)) throw Unavailable("Library learning for this tool is not available yet.")
        val filter = canonicalFilter(nameContains)
        val registry = NexusRegistry(c.applicationContext)
        signal.throwIfCanceled()
        registry.corpusReadDatabase().use { db ->
            val start = NexusCorpusProofRevision.stamp(db)
            if(expectedRevision!=null)requireReviewFrontier(expectedRevision,start)
            if (start == NexusCorpusProofRevision.EMPTY)
                throw Unavailable("No local originals are saved in Library yet.")
            if (!STAMP.matches(start))
                throw Unavailable("Open Library once to finish updating the local catalogue.")
            val formatArgs = mode.mime.sorted()
            val binds = formatArgs.joinToString(",") { "?" }
            fun checkRevision()=requireReviewFrontier(start,NexusCorpusProofRevision.stamp(db))
            fun page(before:Long?,limit:Int):List<NexusRegistry.Item>{
                val prior=if(before==null)"" else "AND l.id<CAST(? AS INTEGER)"
                val sql="""
                    SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length
                    FROM locations l JOIN originals o ON o.sha256=l.sha256
                    WHERE o.mime IN ($binds) AND o.byte_length BETWEEN CAST(? AS INTEGER) AND CAST(? AS INTEGER)
                      AND instr(l.display_name,?)>0 AND $LOCAL_ONLY $prior
                      AND NOT EXISTS (
                          SELECT 1 FROM locations newer WHERE newer.sha256=l.sha256 AND newer.id>l.id
                            AND newer.source_kind<>'cloud-verified' AND newer.source_kind NOT LIKE 'nexus-%'
                            AND instr(newer.display_name,?)>0)
                    ORDER BY l.id DESC LIMIT ?
                """.trimIndent()
                val args=(formatArgs+listOf(mode.minimumSourceBytes.toString(),mode.maximumSourceBytes.toString(),filter)+
                    listOfNotNull(before?.toString())+listOf(filter,limit.toString())).toTypedArray()
                return db.rawQuery(sql,args,signal).use{rows->buildList{
                    while(rows.moveToNext()){
                        signal.throwIfCanceled()
                        add(item(rows))
                    }
                }}
            }
            // The local byte store and exclusions are keyed by digest. Keep
            // the same newest eligible catalogue location for that digest
            // across all pages; an older alias cannot reappear in the next group.
            val candidates=selectReviewOriginals(maxOriginals,signal::throwIfCanceled,::checkRevision,::page,
                {it.locationId},{it.sha256},beforeLocationId){
                // No content opened during review. Approval/execution still
                // reopen and verify the exact selected extent and digest.
                try {registry.original(it);true} catch(_:IOException){false}
            }
            val chosen=candidates.originals.map{Preview(Pin.capture(it),it.displayName)}
            if (chosen.isEmpty())
                throw Unavailable("No eligible local ${mode.format} originals match this Library selection.")
            signal.throwIfCanceled()
            return Review(mode, filter, maxOriginals, approvedStorageBytes, start, System.currentTimeMillis(),
                chosen,candidates.selectionLimited,beforeLocationId=beforeLocationId)
        }
    }

    /** Re-open only the currently signed group. It supplies pins for
     * a new foreground review, not continuing authority or replacement files. */
    fun reviewApproved(c:Context,address:String,signal:CancellationSignal):Review {
        val active=requireActive(c,address,signal)
        val registry=NexusRegistry(c.applicationContext)
        return registry.corpusReadDatabase().use { db->
            val start=NexusCorpusProofRevision.stamp(db)
            if(!STAMP.matches(start))throw Unavailable("Open Library once to finish updating the local catalogue.")
            val found=exactRows(db,active.sources,signal)
            val chosen=reviewableApproved(active.sources,signal::throwIfCanceled){ pinned->
                try { exactOriginal(registry,pinned,found[pinned.locationId]).let{Preview(pinned,it.displayName)} }
                catch(_:Unavailable){null}
            }
            requireReviewFrontier(start,NexusCorpusProofRevision.stamp(db))
            requireActive(c,address,signal)
            if(chosen.isEmpty())throw Unavailable("None of this group’s exact originals are available on this phone. No replacements were selected.")
            Review(Profile.parse(active.profile),"",active.sources.size,active.approvedStorageBytes,start,
                System.currentTimeMillis(),chosen,false,previousApproval=address,
                unavailableOriginals=active.sources.size-chosen.size)
        }
    }

    internal fun reviewableApproved(pins:List<Pin>,check:()->Unit,
                                     resolve:(Pin)->Preview?):List<Preview> = pins.mapNotNull { pinned->
        check()
        resolve(pinned)?.also {
            require(it.pin==pinned){"A reviewed original cannot be substituted."}
        }
    }.also { check() }

    /** Reopening the exact saved group refreshes the unsigned review, not
     * the saved approval. Keep a checkmark only for the same displayed pin
     * and name. A newly readable or changed row needs another explicit check. */
    internal fun refreshedGroupExclusions(previous:Review,refreshed:Review,excluded:Set<Long>):Set<Long> {
        require(previous.previousApproval!=null && previous.previousApproval==refreshed.previousApproval &&
            previous.profile==refreshed.profile && previous.maximumOriginals==refreshed.maximumOriginals &&
            previous.approvedStorageBytes==refreshed.approvedStorageBytes)
        val retained=previous.entries.filterNot{it.pin.locationId in excluded}.toSet()
        return refreshed.entries.asSequence().filterNot{it in retained}.map{it.pin.locationId}.toSet()
    }

    private fun exactRows(db:SQLiteDatabase, selected:List<Pin>,signal:CancellationSignal):Map<Long,NexusRegistry.Item> {
        require(selected.size in 1..MAX_ORIGINALS && selected.map { it.locationId }.distinct().size == selected.size)
        signal.throwIfCanceled()
        val locations=selected.joinToString(","){"?"}
        val args=selected.map{it.locationId.toString()}.toTypedArray()
        return db.rawQuery("""
                SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length
                FROM locations l JOIN originals o ON o.sha256=l.sha256
                WHERE l.id IN ($locations) AND $LOCAL_ONLY
        """.trimIndent(),args,signal).use { rows->
            buildMap {
                while(rows.moveToNext()){
                    signal.throwIfCanceled()
                    val current=item(rows)
                    put(current.locationId,current)
                }
            }
        }
    }

    private fun exactOriginal(registry:NexusRegistry,pin:Pin,item:NexusRegistry.Item?):NexusRegistry.Item {
        val current=item ?: throw Unavailable("An approved original is no longer saved locally. Nothing was substituted.")
        if(Pin.capture(current)!=pin)throw Unavailable("An approved Library original changed. Nothing was substituted.")
        try { registry.original(current) }
        catch(_:IOException){throw Unavailable("An approved original is no longer saved locally. Nothing was substituted.")}
        return current
    }

    /** Exact conjunction reapplied at the execution and approval boundaries.
     * Newly eligible rows cannot replace one of the checked locations. */
    private fun exact(c:Context,selected:List<Pin>,signal:CancellationSignal):List<NexusRegistry.Item> {
        val registry=NexusRegistry(c.applicationContext)
        val found=registry.corpusReadDatabase().use{exactRows(it,selected,signal)}
        return selected.map { pinned->
            signal.throwIfCanceled()
            exactOriginal(registry,pinned,found[pinned.locationId])
        }
    }

    internal fun verifyCheckedReview(review:Review,exact:(List<Pin>)->List<Preview>) {
        // Unchecked rows are not authority for this lesson. Recheck all
        // checked locations and their displayed names, never the excluded ones.
        if(exact(review.entries.map{it.pin})!=review.entries)
            throw Unavailable("A checked Library original changed. Review it again before approving.")
    }

    internal fun requireFreshReview(review:Review,now:Long) {
        if (now - review.capturedAtUtcMs !in 0..REVIEW_WINDOW)
            throw Unavailable("This review is out of date. Refresh the Library selection.")
    }

    private fun recheck(c: Context, selected: Review, signal: CancellationSignal) {
        requireFreshReview(selected,System.currentTimeMillis())
        require(supports(selected.profile.code) && selected.entries.size in 1..selected.maximumOriginals &&
            selected.entries.all { it.pin.mime in selected.profile.mime &&
                it.pin.length in selected.profile.minimumSourceBytes..selected.profile.maximumSourceBytes &&
                it.displayName.contains(selected.nameContains) })
        selected.previousApproval?.let { address->
            val previous=requireActive(c,address,signal)
            require(previous.profile==selected.profile.code && previous.approvedStorageBytes==selected.approvedStorageBytes &&
                previous.sources.size==selected.maximumOriginals &&
                previous.sources.filter{source->selected.observedEntries.any{it.pin==source}}==
                    selected.observedEntries.map{it.pin}){"The saved exact group changed. Reopen its review."}
        }
        verifyCheckedReview(selected){ pins->exact(c,pins,signal).map{Preview(Pin.capture(it),it.displayName)} }
    }

    /** Resolves only the approved ordinal; validate the descriptor and full
     * digest in the caller, which must keep checking consent at native commits. */
    fun requireBatchSources(c: Context, approvalSha256: String, index: Int,
                            signal: CancellationSignal): List<NexusRegistry.Item> {
        val scope = requireActive(c, approvalSha256, signal)
        val sources = exact(c, scope.batch(index), signal)
        requireActive(c, approvalSha256, signal)
        return sources
    }

    private fun keystore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized private fun ownerKey(enroll: Boolean): PublicKey {
        if (enroll && !keystore().containsAlias(ALIAS)) {
            val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0,
                    KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(spec)
                generateKeyPair()
            }
        }
        return keystore().getCertificate(ALIAS)?.publicKey
            ?: throw Unavailable("This phone’s original Library approval key is unavailable.")
    }

    private class Confirmation(val manifest: Manifest, val owner: PublicKey, val signer: Signature)

    private suspend fun confirm(host: Activity, checked: Confirmation, signal: CancellationSignal): ByteArray {
        val auth = CancellationSignal()
        try {
            return suspendCancellableCoroutine { result ->
                result.invokeOnCancellation { auth.cancel() }
                signal.setOnCancelListener { auth.cancel() }
                signal.throwIfCanceled()
                val manifest = checked.manifest
                val prompt = BiometricPrompt.Builder(host)
                    .setTitle("Approve Library learning on this phone")
                    .setSubtitle("${manifest.sources.size} originals · ${manifest.profile.label}")
                    .setDescription("Confirm you may use these originals. Private component learning only. No uploading or automatic activation.")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .setConfirmationRequired(true).build()
                prompt.authenticate(BiometricPrompt.CryptoObject(checked.signer), auth, host.mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            if (result.isActive) result.resumeWithException(
                                Unavailable("Phone approval didn’t finish. No learning was started."))
                        }
                        override fun onAuthenticationSucceeded(response: BiometricPrompt.AuthenticationResult) {
                            if (!result.isActive) return
                            try {
                                signal.throwIfCanceled()
                                require(manifest.current(System.currentTimeMillis()))
                                val signer = checkNotNull(response.cryptoObject?.signature)
                                require(signer === checked.signer)
                                signer.update(manifest.wire())
                                val proof = signer.sign()
                                signal.throwIfCanceled()
                                result.resume(proof)
                            } catch (failure: Exception) {
                                if (result.isActive) result.resumeWithException(failure)
                            }
                        }
                    })
            }
        } finally {
            signal.setOnCancelListener(null)
            auth.cancel()
        }
    }

    /** Invoke only from the foreground confirmation control for the reviewed scope.
     * Creating the consent receipt deliberately does not start/restart a worker. */
    suspend fun approve(host: Activity, proposed: Review, signal: CancellationSignal,
                        beforePrompt: () -> Unit): Approval {
        val app = host.applicationContext
        // Review owns immutable copies of the displayed and authorized subset.
        val review = proposed
        val checked = withContext(Dispatchers.IO) {
            recheck(app, review, signal)
            if (app.getSystemService(KeyguardManager::class.java)?.isDeviceSecure != true)
                throw Unavailable("Set up a phone screen lock to approve Library learning.")
            if (!NexusCreatorTraining.availableLibraryComponent())
                throw Unavailable("Private component learning is unavailable on this installation.")
            val key = ownerKey(true)
            val now = System.currentTimeMillis()
            val scope = Manifest(UUID.randomUUID().toString(), review.profile, review.registryRevision,
                sha(review.nameContains.toByteArray(Charsets.UTF_8)), sha(key.encoded), review.approvedStorageBytes,
                now, Math.addExact(now, APPROVAL_WINDOW), review.entries.map { it.pin })
            val signer = Signature.getInstance("SHA256withECDSA").apply {
                initSign(keystore().getKey(ALIAS, null) as PrivateKey)
            }
            Confirmation(scope, key, signer)
        }
        signal.throwIfCanceled()
        beforePrompt()
        val proof = withContext(Dispatchers.Main.immediate) { confirm(host, checked, signal) }
        return withContext(Dispatchers.IO) {
            recheck(app, review, signal)
            val signed = checked.manifest
            val address = sha(signed.wire())
            val approval = Approval.authenticated(signed, address, checked.owner, proof, System.currentTimeMillis())
            val teaching = signed.sources.map { it.sha256 }.toSet()
            NexusLessonCustody.enroll(app, signal) {
                val key = ownerKey(false)
                require(key.encoded.contentEquals(checked.owner.encoded))
                NexusVisualLessonVault.enforceBoundaries(app, teaching, emptySet(), signal)
                NexusCreatorPersonalVault.enforceBoundaries(app, teaching, emptySet(), signal)
                // No provider opens while holding custody. Repeat the exact local
                // revision check so the signed roster is not installed from stale metadata.
                recheck(app, review, signal)
                if (!signed.current(System.currentTimeMillis()))
                    throw Unavailable("This Library review expired before the approval was saved.")
                persist(app, address, signed, proof, signal)
            }
            approval
        }
    }

    private fun ledger(c: Context, write: Boolean): SQLiteDatabase? {
        val path = File(c.noBackupFilesDir.canonicalFile, LEDGER)
        require(path.canonicalFile == path &&
            (!path.exists() || Files.isRegularFile(path.toPath(), LinkOption.NOFOLLOW_LINKS)))
        if (!write && !path.exists()) return null
        val mode = if (write) SQLiteDatabase.CREATE_IF_NECESSARY else SQLiteDatabase.OPEN_READONLY
        val db = SQLiteDatabase.openDatabase(path.path, null, mode or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
        try {
            if (write) {
                db.setForeignKeyConstraintsEnabled(true)
                db.beginTransaction()
                try {
                    if (db.version == 0) {
                        db.execSQL("""CREATE TABLE scopes (
                            address TEXT PRIMARY KEY NOT NULL CHECK(length(address)=64),
                            profile TEXT NOT NULL, recipe TEXT NOT NULL,
                            opened INTEGER NOT NULL, expires INTEGER NOT NULL CHECK(expires>opened),
                            withdrawn INTEGER NOT NULL DEFAULT 0 CHECK(withdrawn IN (0,1)),
                            scope BLOB NOT NULL CHECK(length(scope) BETWEEN 1 AND $MAX_WIRE_BYTES),
                            owner_proof BLOB NOT NULL CHECK(length(owner_proof) BETWEEN 8 AND 128),
                            local_proof BLOB NOT NULL CHECK(length(local_proof) BETWEEN 8 AND 128))""")
                        db.execSQL("CREATE INDEX scopes_current ON scopes(profile,recipe,withdrawn,opened DESC,address DESC)")
                        // The reverse direction is efficient without dropping
                        // old, expired or withdrawn exposure evidence.
                        db.execSQL("""CREATE TABLE teaching (
                            sha TEXT NOT NULL CHECK(length(sha)=64),
                            address TEXT NOT NULL REFERENCES scopes(address) ON DELETE RESTRICT,
                            PRIMARY KEY(sha,address)) WITHOUT ROWID""")
                        db.version = 1
                    }
                    check(db.version == 1) { "Unsupported Library learning receipt storage." }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            }
            // An interrupted first-time initialization may leave an empty
            // SQLite file. It cannot grant consent or be mistaken for a row.
            if (!write && db.version == 0) {
                db.close()
                return null
            }
            check(db.version == 1) { "Unsupported Library learning receipt storage." }
            return db
        } catch (failure: Throwable) {
            db.close()
            throw failure
        }
    }

    private fun localEnvelope(raw: ByteArray, proof: ByteArray): ByteArray =
        "nexus.library-consent-ledger/1\n".toByteArray(Charsets.UTF_8) + raw + proof

    private class Saved(val manifest: Manifest, val ownerProof: ByteArray, val withdrawn: Boolean)

    private fun read(row: android.database.Cursor, address: String,
                     operator:PublicKey=NexusExecutableKeys.retainedOperator()): Saved {
        pin(address)
        val raw = row.getBlob(0)
        val ownerProof = row.getBlob(1)
        val localProof = row.getBlob(2)
        require(sha(raw) == address && ownerProof.size in 8..128 && localProof.size in 8..128)
        val manifest = Manifest.read(raw)
        require(row.getString(3) == manifest.profile.code && row.getString(4) == manifest.recipeVersion &&
            row.getLong(5) == manifest.approvedAtUtcMs && row.getLong(6) == manifest.expiresAtUtcMs)
        require(Signature.getInstance("SHA256withECDSA").run {
            initVerify(operator); update(localEnvelope(raw, ownerProof)); verify(localProof)
        }) { "Saved Library learning receipt authentication changed." }
        return Saved(manifest, ownerProof, row.getInt(7) != 0)
    }

    private const val COLUMNS = "s.scope,s.owner_proof,s.local_proof,s.profile,s.recipe,s.opened,s.expires,s.withdrawn"

    private fun find(db: SQLiteDatabase, address: String, signal: CancellationSignal): Saved {
        pin(address)
        return db.rawQuery("SELECT $COLUMNS FROM scopes s WHERE s.address=?", arrayOf(address), signal).use { row ->
            if (!row.moveToFirst()) throw Unavailable("This Library approval is not saved on the phone.")
            read(row, address)
        }
    }

    private fun persist(c: Context, address: String, signed: Manifest, proof: ByteArray, signal: CancellationSignal) {
        val raw = signed.wire()
        if (NexusPhoneBudget.spendable(c.noBackupFilesDir) < 3L * raw.size + 16_384L)
            throw Unavailable("Not enough private storage to save this Library approval.")
        signal.throwIfCanceled()
        val localProof = NexusExecutableKeys.sign(localEnvelope(raw, proof))
        checkNotNull(ledger(c, write = true)).use { db ->
            db.beginTransaction()
            try {
                db.insertOrThrow("scopes",null,ContentValues().apply {
                    put("address",address)
                    put("profile",signed.profile.code)
                    put("recipe",signed.recipeVersion)
                    put("opened",signed.approvedAtUtcMs)
                    put("expires",signed.expiresAtUtcMs)
                    put("scope",raw)
                    put("owner_proof",proof)
                    put("local_proof",localProof)
                })
                for (p in signed.sources) {
                    signal.throwIfCanceled()
                    db.insertOrThrow("teaching",null,ContentValues().apply {
                        put("sha",p.sha256);put("address",address)
                    })
                }
                val reopened = find(db,address,signal)
                require(!reopened.withdrawn && reopened.manifest.wire().contentEquals(raw) &&
                    reopened.ownerProof.contentEquals(proof))
                signal.throwIfCanceled()
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    fun requireActive(c: Context, approvalSha256: String, signal: CancellationSignal = CancellationSignal()): Approval {
        signal.throwIfCanceled()
        val db = ledger(c, write = false)
            ?: throw Unavailable("This Library approval is not saved on the phone.")
        db.use {
            val row = find(it,approvalSha256,signal)
            if (row.withdrawn) throw Unavailable("Library learning permission was withdrawn.")
            val value = Approval.authenticated(row.manifest, approvalSha256, ownerKey(false), row.ownerProof,
                System.currentTimeMillis())
            // The caller must repeat this check at its application-owned
            // boundaries around a non-interruptible native slice.
            val intact = it.rawQuery("SELECT 1 FROM scopes WHERE address=? AND withdrawn=0",
                arrayOf(approvalSha256),signal).use { current -> current.moveToFirst() }
            if (!intact) throw Unavailable("Library learning permission was withdrawn.")
            signal.throwIfCanceled()
            return value
        }
    }

    data class SavedChoices(val verified:List<Approval>,val unverified:Int){
        // A missing previous choice must never silently become another
        // approved group. The UI can offer the verified groups separately.
        fun keepSelection(current:String?):String?=current?:verified.firstOrNull()?.approvalSha256
    }

    /** These failures identify this individual record, not another slot
     * or the availability of the vault. Key loading and SQLite reads
     * outside a specific record still fail closed for the whole chooser. */
    internal fun <T> chooserRecord(unverified:()->Unit,read:()->T):T?=try{read()}
    catch(e:Exception){
        if(e !is IllegalArgumentException&&e !is EOFException&&e !is UTFDataFormatException&&
            e !is SignatureException&&e !is Unavailable)throw e
        unverified()
        null
    }

    /** Saved scopes only. This confers no source rights and does not start work. */
    fun active(c: Context, profile: String, signal: CancellationSignal): SavedChoices {
        val mode = Profile.parse(profile)
        val now = System.currentTimeMillis()
        val db = ledger(c, write = false) ?: return SavedChoices(emptyList(),0)
        return db.use {
            db.rawQuery("SELECT $COLUMNS,s.address FROM scopes s " +
                "WHERE profile=? AND recipe=? AND withdrawn=0 AND opened<=CAST(? AS INTEGER) AND expires>CAST(? AS INTEGER)" +
                " ORDER BY opened DESC,address DESC", arrayOf(mode.code, RECIPE_VERSION, now.toString(), now.toString()), signal)
                .use { rows ->
                    var rejected=0
                    val unverified:()->Unit={rejected++}
                    var operator:PublicKey?=null
                    var owner:PublicKey?=null
                    val verified=buildList {
                        while (rows.moveToNext()) {
                            signal.throwIfCanceled()
                            val address = rows.getString(8)
                            val retainedOperator=operator?:NexusExecutableKeys.retainedOperator().also{operator=it}
                            val saved=chooserRecord(unverified){read(rows,address,retainedOperator)}?:continue
                            // Keep historical records available to custody, not
                            // the current one-optimizer execution adapter.
                            if(saved.manifest.batchSize!=BATCH_SIZE)continue
                            val retainedOwner=owner?:ownerKey(false).also{owner=it}
                            chooserRecord(unverified){
                                require(!saved.withdrawn&&saved.manifest.profile==mode)
                                Approval.authenticated(saved.manifest,address,retainedOwner,saved.ownerProof,now)
                            }?.let{add(it)}
                        }
                    }
                    signal.throwIfCanceled()
                    SavedChoices(verified,rejected)
                }
        }
    }

    /** Call under the shared lesson-custody lease for any new held-out enrollment.
     * Even revoked/expired consent retains its negative evidence. This does not
     * guarantee a manuscript and an excerpt are unrelated or qualify a result. */
    fun containsTeachingSha(c: Context, sha256: String,
                            signal: CancellationSignal = CancellationSignal()): Boolean =
        containsAnyTeachingSha(c, setOf(sha256), signal)

    fun containsAnyTeachingSha(c: Context, hashes: Set<String>, signal: CancellationSignal): Boolean {
        if (hashes.isEmpty()) return false
        val db = ledger(c, write = false) ?: return false
        return db.use {
            hashes.chunked(128).any { slice ->
                signal.throwIfCanceled()
                slice.forEach { pin(it) }
                val binds = slice.joinToString(",") { "?" }
                it.rawQuery("SELECT $COLUMNS,s.address,t.sha FROM teaching t JOIN scopes s ON s.address=t.address " +
                    "WHERE t.sha IN ($binds) LIMIT 1",slice.toTypedArray(),signal).use { row ->
                    if (!row.moveToFirst()) false else {
                        val saved = read(row,row.getString(8))
                        require(saved.manifest.sources.any { p -> p.sha256 == row.getString(9) })
                        true
                    }
                }
            }
        }
    }

    /** Local denial is permanent for this exact receipt. It cannot authorize
     * another scope, erase exclusion evidence or reinstate a withdrawn job. */
    fun revoke(c: Context, approvalSha256: String, signal: CancellationSignal) =
        NexusLessonCustody.enroll(c, signal) {
            val db = ledger(c, write = true) ?: throw Unavailable("This Library approval is not saved on the phone.")
            db.use {
                db.beginTransaction()
                try {
                    val current = find(db,approvalSha256,signal)
                    if (!current.withdrawn) {
                        signal.throwIfCanceled()
                        check(db.update("scopes",ContentValues().apply { put("withdrawn",1) },
                            "address=? AND withdrawn=0",arrayOf(approvalSha256)) == 1)
                    }
                    check(find(db,approvalSha256,signal).withdrawn)
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            }
        }
}
