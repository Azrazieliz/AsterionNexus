package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.DataInputStream

/** No enrollment from a document, component receipt, or picker callback.
 * A fresh foreground confirmation applies to one reviewed pair and signal. */
internal class NexusRecognitionForeground private constructor(
    private val review: Review, private val active: CancellationSignal
) : NexusForegroundIntake {
    override val profile = "E08"
    override val job = review.pin.job
    override val binding = review.pin.binding
    override val maximumStorageBytes = review.pin.maximumStorageBytes
    override fun continuation()=NexusRetainedTrainingIntake.locator(this,listOf(review.image,review.observations),review.limits)

    class Review internal constructor(
        val image: Uri, val observations: Uri, val limits: String, val pin: NexusRecognitionIntake.Pin
    ) {
        internal fun references() = listOf(image.toString(), observations.toString())
    }

    companion object {
        private fun read(c: Context, image: Uri, observations: Uri, signal: CancellationSignal): List<ByteArray> {
            require(image != observations)
            return listOf(image, observations).mapIndexed { i, uri ->
                signal.throwIfCanceled()
                require(NexusCreatorWriting.local(c, uri))
                val limit = if (i == 0) NexusRecognitionIntake.IMAGE_LIMIT else NexusRecognitionIntake.LABEL_LIMIT
                val source = NexusCreatorEvidence.read(c, uri, signal, motion = false, remaining = limit.toLong(), acquire = true)
                checkNotNull(source.sample).also {
                    require(it.size.toLong() == source.evidence.getLong("length") && NexusRetainedRead.has(c, uri))
                }
            }
        }

        fun inspect(c: Context, image: Uri, observations: Uri, limits: String, signal: CancellationSignal,
                    maximumStorageBytes:Long=NexusCreatorSpans.LEGACY_BYTES): Review {
            val files = listOf(image, observations)
            require(image != observations && files.all { NexusCreatorWriting.local(c, it) })
            files.forEach { signal.throwIfCanceled(); NexusRetainedRead.retain(c, it) }
            val raw = read(c, image, observations, signal)
            val pin = NexusRecognitionIntake.inspect(files.map { it.toString() }, raw, limits,maximumStorageBytes)
            NexusCreatorSpans.review(c,"E08",pin.job,maximumStorageBytes,signal)
            signal.throwIfCanceled()
            return Review(image, observations, limits, pin)
        }

        internal fun restore(c:Context,refs:List<Uri>,limits:String,maximum:Long,signal:CancellationSignal):NexusRecognitionForeground{
            require(refs.size==2)
            val (image,observations)=refs
            val raw=read(c,image,observations,signal)
            val pin=NexusRecognitionIntake.inspect(refs.map(Uri::toString),raw,limits,NexusCreatorSpans.range(maximum))
            return approve(Review(image,observations,limits,pin),signal)
        }

        fun approve(review: Review, signal: CancellationSignal) = NexusRecognitionForeground(review, signal)
    }

    private fun reopen(c: Context, signal: CancellationSignal): List<ByteArray> {
        require(signal === active)
        signal.throwIfCanceled()
        return read(c, review.image, review.observations, signal)
    }

    override fun recheck(c: Context, signal: CancellationSignal) {
        val raw = reopen(c, signal)
        require(review.pin == NexusRecognitionIntake.inspect(review.references(), raw, review.limits,maximumStorageBytes)) {
            "The original image or its observation sheet changed. Review both again."
        }
        signal.throwIfCanceled()
    }

    override fun prepare(c: Context, signal: CancellationSignal): JSONObject {
        val raw = reopen(c, signal)
        val graph = ByteArray(if(review.pin.wide)NexusRecognitionIntake.WIDE_SIZE else NexusRecognitionIntake.TEMPLATE_SIZE)
        DataInputStream(c.assets.open(if(review.pin.wide)NexusRecognitionIntake.WIDE_ASSET else NexusRecognitionIntake.ASSET)).use {
            it.readFully(graph)
            require(it.read() == -1)
        }
        return NexusRecognitionIntake.request(graph, review.references(), raw, review.limits, review.pin)
            .also { signal.throwIfCanceled() }
    }
}
