package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.CancellationSignal
import android.system.Os
import android.system.StructStat
import org.json.JSONObject
import java.io.IOException
import java.util.Random
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * One private original-based component and one signed optimizer chain per exact owner scope.
 * The application, not the Library content or its filename, authors the fixed graph.
 * Nothing here can publish, qualify, activate or replace a normal Executable.
 */
internal object NexusLibraryLearningExecution {
    private val approvals = NexusLibraryLearningApproval
    private val p = NexusCorpusProtocol
    private const val VERSION = "nexus-library-native-component/1"
    private const val SIDE = NexusVisualStill.LIBRARY_COMPONENT_SIDE
    private const val MAX_IMAGE_PIXELS = 128_000_000L

    private class ImageProblem(val explanation: String) : IllegalArgumentException(explanation)
    internal class UnreadableOriginal(val locationId:Long,message:String): IllegalStateException(message)

    private fun unsuitableImage(item: NexusRegistry.Item, position: Int, total: Int,
                                reason: String): UnreadableOriginal {
        val label = item.displayName.substringAfterLast('/').substringAfterLast('\\')
            .filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
            .trim().take(100).ifBlank { "unnamed picture" }
        return UnreadableOriginal(item.locationId,
            "Original $position of $total ($label) $reason. Review this approved group to leave it out. No new learning slice was saved."
        )
    }

    data class Checkpoint(val job: String, val requestSha256: String, val checkpointSha256: String,
                          val step: Int, val steps: Int) {
        val complete get() = step == steps
    }

    private data class Readback(val cursor:NexusCreatorTraining.LibraryCursor,val progress:Checkpoint?)

    fun supports(profile: String): Boolean = approvals.supports(profile) && try {
        NexusCreatorTraining.availableLibraryComponent()
    } catch (_: LinkageError) { false } catch (_: Exception) { false }

    internal fun identity(profile: String, approvalSha256: String): Pair<String, String> {
        require(approvals.supports(profile) && p.sha.matches(approvalSha256))
        val binding = p.digest(JSONObject().put("schema", VERSION)
            .put("approval", approvalSha256).put("profile", profile))
        // NamespaceId in Files refuses version-3 name UUIDs before
        // numerical acquisition. Keep the approved binding unchanged and
        // derive a stable RFC v4 identity in its own domain. Old v3 draft
        // directories are not adopted or deleted.
        val encoded = p.digest("nexus.library-private-component-job/1:" + binding)
        val raw = ByteArray(16) { i -> encoded.substring(i*2,i*2+2).toInt(16).toByte() }
        raw[6] = ((raw[6].toInt() and 15) or 64).toByte()
        raw[8] = ((raw[8].toInt() and 63) or 128).toByte()
        return java.nio.ByteBuffer.wrap(raw).run { UUID(long,long).toString() } to binding
    }

    private fun scope(c: Context, approvalSha256: String, signal: CancellationSignal):
        NexusLibraryLearningApproval.Approval {
        val active = approvals.requireActive(c, approvalSha256, signal)
        if (!supports(active.profile))
            throw NexusLibraryLearningApproval.Unavailable("This installation cannot verify stored Library learning.")
        require(active.recipeVersion == VERSION && active.batchCount == 1 &&
            active.sources.size in 1..NexusCreatorCurriculum.STEPS) {
            "Review one Library scope for one retained component."
        }
        return active
    }

    internal fun checkEnrollment(request:JSONObject,id:String,profile:String,binding:String,
                                 maximum:Long,expected:List<String>){
        val source=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        val rights=request.getJSONObject("authority")
        val roots=rights.getJSONArray("originals")
        require(request.getString("schema")==NexusCreatorSpans.SCHEMA&&request.getString("job")==id&&
            request.getString("profile")==profile&&source.getString("approvalBinding")==binding&&
            rights.get("learningAllowed")==true&&rights.get("sealedTruth")==false&&rights.getString("partition")=="construction"&&
            NexusCreatorSpans.maximum(request)==maximum&&roots.length()==expected.size&&
            expected.indices.all { roots.getString(it)==expected[it] }){"The retained Library enrollment changed its exact approval."}
    }

    /** Do not use the advisory native result: verify exact signed, committed lineage. */
    private fun readback(c: Context, approval: NexusLibraryLearningApproval.Approval,
                         id: String, binding: String, signal: CancellationSignal): Readback? {
        val expected = approval.sources.map { it.sha256 }
        val stored = NexusCreatorTraining.committedLibraryComponent(c, id, signal) { request->
            checkEnrollment(request,id,approval.profile,binding,approval.batchStorageBytes(0),expected)
        } ?: return null
        val cursor=stored.cursor
        val row=stored.progress ?: return Readback(cursor,null).also {
            check(cursor.job==id && cursor.step==0 && cursor.checkpoint==null)
        }
        val roots = row.getJSONArray("originalDigests")
        val steps = row.getInt("steps")
        val step = row.getInt("step")
        val request = row.getString("requestSha256")
        val digest = row.getString("digest")
        require(cursor.job==id && cursor.step==step && cursor.request==request && cursor.checkpoint==digest &&
            row.getString("profile") == approval.profile && row.getString("approvalBinding") == binding &&
            row.getLong("maximumStorageBytes") == approval.batchStorageBytes(0) &&
            roots.length() == expected.size && expected.indices.all { roots.getString(it) == expected[it] } &&
            !row.getBoolean("historical") && p.sha.matches(request) && p.sha.matches(digest) &&
            steps == NexusCreatorCurriculum.STEPS && step in 1..steps &&
            step % NexusCreatorCurriculum.CHECKPOINT == 0 && row.getBoolean("complete") == (step == steps))
        signal.throwIfCanceled()
        return Readback(cursor,Checkpoint(id,request,digest,step,steps))
    }

    /** Shows last witnessed progress only. No original read or native optimizer dispatch. */
    fun status(c: Context, approvalSha256: String, signal: CancellationSignal): Checkpoint? {
        val active = scope(c, approvalSha256, signal)
        val (id, binding) = identity(active.profile, approvalSha256)
        return NexusIntegratedExecutables.learningLease(c, active.profile) {
            if (!NexusCreatorTraining.libraryComponentPresent(c,id,signal)) {
                scope(c, approvalSha256, signal)
                return@learningLease null
            }
            NexusCreatorDrafts(c, id).exclusive {
                val result = readback(c,active,id,binding,signal)?.progress
                scope(c, approvalSha256, signal)
                result
            }
        }
    }

    private data class Stat(val device: Long, val inode: Long, val bytes: Long, val mode: Int,
                            val modified: Long, val changed: Long, val modifiedNs: Long, val changedNs: Long) {
        companion object {
            fun capture(s: StructStat) = Stat(s.st_dev, s.st_ino, s.st_size, s.st_mode, s.st_mtime, s.st_ctime,
                s.st_mtim.tv_nsec, s.st_ctim.tv_nsec)
        }
    }

    private fun sourceStamps(c: Context, items: List<NexusRegistry.Item>, signal: CancellationSignal): List<Stat> {
        val registry = NexusRegistry(c)
        return items.map { item ->
            signal.throwIfCanceled()
            Stat.capture(Os.lstat(registry.original(item).path))
        }
    }

    /** Explicit foreground continuation. Cancellation can stop at an exact signed boundary;
     * if the process is killed, do not advance until the same scope reopens that boundary. */
    fun advance(c: Context, approvalSha256: String, signal: CancellationSignal,
                progress: (String) -> Unit): Checkpoint {
        val approved = scope(c, approvalSha256, signal)
        val (id, binding) = identity(approved.profile, approvalSha256)
        val maximum = approved.batchStorageBytes(0)
        val roots = approved.sources.map { it.sha256 }.toSet()
        fun current(): List<NexusRegistry.Item> {
            signal.throwIfCanceled()
            val active = scope(c, approvalSha256, signal)
            require(active.profile == approved.profile && active.sources == approved.sources &&
                active.recipeVersion == approved.recipeVersion && active.batchStorageBytes(0) == maximum)
            return approvals.requireBatchSources(c, approvalSha256, 0, signal)
        }
        fun excludeComparison() {
            NexusVisualLessonVault.enforceBoundaries(c, roots, emptySet(), signal)
            NexusCreatorPersonalVault.enforceBoundaries(c, roots, emptySet(), signal)
        }
        return NexusIntegratedExecutables.learningLease(c, approved.profile) {
            NexusPhoneBudget.exclusive(c, signal) {
                NexusCreatorDrafts(c, id).exclusive draft@{
                    val stored=readback(c,approved,id,binding,signal)
                    val previous=stored?.progress
                    if (previous?.complete == true) {
                        scope(c, approvalSha256, signal)
                        return@draft previous
                    }
                    val items = NexusLessonCustody.enroll(c, signal) {
                        excludeComparison()
                        current()
                    }
                    val stamps = sourceStamps(c, items, signal)
                    val course=if(stored==null)NexusCreatorCurriculum(id,approved.profile,binding,items.size) else null
                    fun <T> readOriginal(i:Int, original:NexusRegistry.Item,use:(java.io.FileDescriptor)->T):T {
                        // A different screen can withdraw the scope while we’re checking.
                        scope(c,approvalSha256,signal)
                        progress("Checking original ${i + 1} of ${items.size}")
                        val pin=approved.sources[i]
                        val uri=NexusLibraryProvider.uriForLocalReceipt(c,original)
                        val result=try {
                            NexusVisualLessonLibrary.read(c,uri,signal,NexusVisualStill.Purpose.LIBRARY_COMPONENT){fd,receipt->
                                require(receipt.location==pin.locationId && receipt.sha==pin.sha256 &&
                                    receipt.length==pin.length && receipt.mime==pin.mime &&
                                    receipt.source==original.sourceKind && receipt.account==original.accountKey)
                                use(fd)
                            }
                        } catch (problem:ImageProblem) {
                            signal.throwIfCanceled()
                            throw unsuitableImage(original,i+1,items.size,problem.explanation)
                        } catch (problem:NexusVisualLesson.Problem) {
                            signal.throwIfCanceled()
                            // Report allowlisted reasons only, never raw provider or decoder details.
                            val reason=when(problem.message){
                                NexusVisualStill.pngExtentMessage(SIDE)->"has dimensions outside the supported PNG range"
                                "Choose a still picture, not an animation."->"is animated, not a still image"
                                else->"couldn’t be read as an unchanged supported still PNG or JPEG"
                            }
                            throw unsuitableImage(original,i+1,items.size,reason)
                        }
                        scope(c,approvalSha256,signal)
                        return result
                    }
                    for ((i,original) in items.withIndex()) {
                        if(approved.profile=="E06"){
                            scope(c,approvalSha256,signal)
                            progress("Checking audio original ${i+1} of ${items.size}")
                            try{
                                if(course==null)NexusVoiceAcousticInput.verify(c,original,signal)
                                else course.add(approved.sources[i].sha256){count,emit->
                                    NexusVoiceAcousticInput.capture(c,original,course,count,signal,emit)
                                }
                            }catch(e:android.os.OperationCanceledException){throw e}
                            catch(e:Exception){signal.throwIfCanceled();throw UnreadableOriginal(original.locationId,
                                "Audio original ${i+1} could not be verified and decoded: ${e.message?:"unsupported recording"}. The exact prior checkpoint was kept.")}
                            scope(c,approvalSha256,signal)
                        }else if(course==null) {
                            // Even when reusing the signed numerical inputs,
                            // read the whole exact original under the same row
                            // and inode checks. Do not depend on today’s decoder
                            // to regenerate yesterday’s already enrolled samples.
                            readOriginal(i,original){Unit}
                        } else {
                            val pin=approved.sources[i]
                            course.add(pin.sha256){count,emit->
                                val samples=readOriginal(i,original){fd->pixels(fd,count,signal)}
                                samples.forEachIndexed{at,art->
                                    signal.throwIfCanceled()
                                    flow(art,approved.profile,seed(pin.sha256,at),(at+.5)/count,emit)
                                }
                            }
                        }
                    }
                    val request=course?.request()?.also{it.getJSONObject("authority").put("maximumStorageBytes",maximum)}
                    // The standard custody lease covers authorization, native compute and witnessed commit.
                    // Another comparison cannot reserve one of these sources midway through that slice.
                    NexusLessonCustody.enroll(c, signal) {
                        fun stillApproved() {
                            require(sourceStamps(c, current(), signal) == stamps) {
                                "An approved original changed during this learning slice. No file was substituted."
                            }
                            excludeComparison()
                            signal.throwIfCanceled()
                        }
                        stillApproved()
                        NexusNativeHost.initialize(c)
                        fun reserveSlice()=NexusPhoneBudget.beforeSlice(c,signal,id,maximum)
                        if(stored==null)NexusCreatorTraining.advanceLibraryComponent(c,checkNotNull(request),signal,
                            ::stillApproved,::reserveSlice,progress)
                        else NexusCreatorTraining.continueLibraryComponent(c,stored.cursor,signal,::stillApproved,::reserveSlice,
                            {enrolled->checkEnrollment(enrolled,id,approved.profile,binding,maximum,approved.sources.map{it.sha256})},progress)
                        val result=checkNotNull(readback(c,approved,id,binding,signal)?.progress)
                        require(result.step==(stored?.cursor?.step ?: 0)+NexusCreatorCurriculum.CHECKPOINT &&
                            (stored==null || result.requestSha256==stored.cursor.request))
                        result
                    }
                }
            }
        }
    }

    /** Bounded native-resolution windows distributed in original coordinates.
     * Each window is direct observed detail, not a crop chosen for the user or a dense full-image model. */
    internal fun tiles(width: Int, height: Int, count: Int): List<List<Int>> {
        require(width >= SIDE && height >= SIDE && width.toLong() * height <= MAX_IMAGE_PIXELS &&
            count in 1..NexusCreatorCurriculum.STEPS)
        val columns = ceil(sqrt(count.toDouble() * width / height)).toInt().coerceIn(1, count)
        val rows = (count + columns - 1) / columns
        return List(count) { i ->
            val y = i / columns
            val lower = minOf(columns, count - y * columns)
            val x = i % columns
            val left = ((2L * x + 1) * width / (2 * lower) - SIDE / 2).toInt().coerceIn(0, width - SIDE)
            val top = ((2L * y + 1) * height / (2 * rows) - SIDE / 2).toInt().coerceIn(0, height - SIDE)
            listOf(left, top, left + SIDE, top + SIDE)
        }
    }

    private inline fun <T : Any> decode(action: () -> T?): T = try {
        action() ?: throw ImageProblem("couldn’t be decoded")
    } catch (problem: ImageProblem) {
        throw problem
    } catch (_: IOException) {
        throw ImageProblem("couldn’t be decoded")
    } catch (_: IllegalArgumentException) {
        throw ImageProblem("couldn’t be decoded")
    }

    @Suppress("DEPRECATION")
    private fun pixels(fd: java.io.FileDescriptor, count: Int, signal: CancellationSignal): List<IntArray> {
        val decoder = decode { BitmapRegionDecoder.newInstance(fd, false) }
        return try {
            if (decoder.width < SIDE || decoder.height < SIDE)
                throw ImageProblem("is smaller than the ${SIDE}×${SIDE} original-pixel window")
            if (decoder.width.toLong() * decoder.height > MAX_IMAGE_PIXELS)
                throw ImageProblem("exceeds the supported image dimensions")
            tiles(decoder.width, decoder.height, count).map { (left, top, right, bottom) ->
                signal.throwIfCanceled()
                val bitmap = decode {
                    decoder.decodeRegion(Rect(left, top, right, bottom), BitmapFactory.Options().apply {
                        inScaled = false
                        inSampleSize = 1
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                        inPremultiplied = false
                    })
                }
                try {
                    if (bitmap.width != SIDE || bitmap.height != SIDE)
                        throw ImageProblem("couldn’t be decoded at its original resolution")
                    IntArray(SIDE * SIDE).also { pixels ->
                        bitmap.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE)
                        if (pixels.any { it ushr 24 != 255 })
                            throw ImageProblem("has transparency in a sampled region, which this lesson doesn’t support")
                    }
                } finally { bitmap.recycle() }
            }
        } finally { decoder.recycle() }
    }

    private fun seed(sha: String, at: Int) = sha.take(15).toLong(16) xor (65537L * at)

    /** Same observed RGB channels and component codec as CreatorCurriculum:
     * regress noise-to-pixel flow and reconstruct the native pixel patch. */
    private fun flow(art: IntArray, profile: String, seed: Long, time: Double,
                     emit: (List<Number>, List<Number>) -> Unit) {
        val random = Random(seed)
        val size = SIDE * SIDE
        val linear = profile == "E02"
        fun value(pixel: Int, ch: Int): Double {
            val v = ((pixel shr (16 - 8 * ch)) and 255) / 255.0
            return 2 * (if (!linear) v else if (v <= .04045) v / 12.92 else
                StrictMath.pow((v + .055) / 1.055, 2.4)) - 1
        }
        val input = ArrayList<Number>(8 * size)
        val target = ArrayList<Number>(3 * size)
        for (pixel in art) {
            for (ch in 0..2) {
                val clean = value(pixel, ch)
                val noise = random.nextGaussian()
                input.add(((1 - time) * noise + time * clean).toFloat())
                target.add((clean - noise).toFloat())
            }
            input.add(time.toFloat())
        }
        for (ch in 0..2) for (pixel in art) input.add(value(pixel, ch).toFloat())
        repeat(size) { input.add(1f) }
        emit(input, target)
    }
}
