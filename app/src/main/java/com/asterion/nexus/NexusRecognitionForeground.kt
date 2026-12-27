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
    override fun continuation()=NexusRetainedTrainingIntake.locator(this,review.documents,review.limits).also{
        if(review.pin.capacityTier!="historic")it.put("recognitionCapacityTier",review.pin.capacityTier)
    }

    class Review internal constructor(
        val documents:List<Uri>,val limits:String,val pin:NexusRecognitionIntake.Pin
    ) {
        val image get()=documents[0]
        val observations get()=documents[1]
        internal fun references()=documents.map(Uri::toString)
    }

    companion object {
        private fun read(c:Context,documents:List<Uri>,signal:CancellationSignal):List<ByteArray>{
            require(documents.size in 2..8&&documents.size%2==0&&documents.distinct().size==documents.size)
            return documents.mapIndexed{i,uri->
                signal.throwIfCanceled()
                if(i%2==1&&NexusPrivateRecognitionObservations.owns(c,uri))return@mapIndexed NexusPrivateRecognitionObservations.read(c,uri,signal)
                if(i%2==0&&NexusE08SemanticBootstrap.ownsOriginal(c,uri))return@mapIndexed NexusE08SemanticBootstrap.readOriginal(c,uri,signal)
                require(NexusCreatorWriting.local(c,uri))
                val limit=if(i%2==0)NexusRecognitionIntake.IMAGE_LIMIT else NexusRecognitionIntake.LABEL_LIMIT
                val source=NexusCreatorEvidence.read(c,uri,signal,motion=false,remaining=limit.toLong(),acquire=true)
                checkNotNull(source.sample).also{require(it.size.toLong()==source.evidence.getLong("length")&&NexusRetainedRead.has(c,uri))}
            }
        }
        fun inspect(c:Context,image:Uri,observations:Uri,limits:String,signal:CancellationSignal,
                    maximumStorageBytes:Long=NexusCreatorSpans.LEGACY_BYTES):Review=
            inspectBatch(c,listOf(image,observations),limits,signal,maximumStorageBytes)
        fun inspectBatch(c:Context,documents:List<Uri>,limits:String,signal:CancellationSignal,maximumStorageBytes:Long):Review{
            require(documents.size in 2..8&&documents.size%2==0&&documents.distinct().size==documents.size&&documents.withIndex().all{(i,uri)->NexusCreatorWriting.local(c,uri)||i%2==1&&NexusPrivateRecognitionObservations.owns(c,uri)||i%2==0&&NexusE08SemanticBootstrap.ownsOriginal(c,uri)})
            documents.forEach{uri->signal.throwIfCanceled();if(!NexusPrivateRecognitionObservations.owns(c,uri)&&!NexusE08SemanticBootstrap.ownsOriginal(c,uri))NexusRetainedRead.retain(c,uri)}
            val raw=read(c,documents,signal)
            val existing=NexusIntegratedExecutables.acquisition(c,"E08")
            val tier=if(existing!=null)NexusCreatorTraining.architectureSource(c,"E08").getJSONObject("proposal").getJSONObject("architecture")
                .getJSONObject("source").optString("recognitionCapacityTier","historic")
            else NexusE08VisualTraining.enrolledTier(c)?:NexusE08CapacityTiers.select(NexusResidentBudget.unclaimed(c),maximumStorageBytes,NexusE08CapacityTiers.workCeiling(maximumStorageBytes)).id
            val pin=NexusRecognitionIntake.inspect(documents.map(Uri::toString),raw,limits,maximumStorageBytes,tier)
            NexusCreatorSpans.review(c,"E08",pin.job,maximumStorageBytes,signal)
            signal.throwIfCanceled();return Review(documents.toList(),limits,pin)
        }
        internal fun restore(c:Context,refs:List<Uri>,limits:String,maximum:Long,signal:CancellationSignal,capacityTier:String="historic"):NexusRecognitionForeground{
            val raw=read(c,refs,signal)
            val pin=NexusRecognitionIntake.inspect(refs.map(Uri::toString),raw,limits,NexusCreatorSpans.range(maximum),capacityTier)
            return approve(Review(refs.toList(),limits,pin),signal)
        }

        fun approve(review: Review, signal: CancellationSignal) = NexusRecognitionForeground(review, signal)
    }

    private fun reopen(c: Context, signal: CancellationSignal): List<ByteArray> {
        require(signal === active)
        signal.throwIfCanceled()
        return read(c,review.documents,signal)
    }

    override fun recheck(c: Context, signal: CancellationSignal) {
        val raw = reopen(c, signal)
        require(review.pin == NexusRecognitionIntake.inspect(review.references(), raw, review.limits,maximumStorageBytes,review.pin.capacityTier)) {
            "The original image or its observation sheet changed. Review both again."
        }
        val roots=review.pin.sources.map{it.original}.toSet()
        NexusVisualLessonVault.enforceBoundaries(c,roots,emptySet(),signal)
        NexusCreatorPersonalVault.enforceBoundaries(c,roots,emptySet(),signal)
        // Explicitly approved semantic study may consume a previous local
        // evaluation reservation; it can no longer be cited as untouched.
        NexusE08SemanticBootstrap.invalidateReservationForStudy(c,roots)
        signal.throwIfCanceled()
    }

    override fun prepare(c: Context, signal: CancellationSignal): JSONObject {
        val raw = reopen(c, signal)
        val tier=NexusE08CapacityTiers.get(review.pin.capacityTier)
        val graph = ByteArray(if(review.pin.wide)tier.fullBytes else NexusRecognitionIntake.TEMPLATE_SIZE)
        DataInputStream(c.assets.open(if(review.pin.wide)"asterion/"+tier.full else NexusRecognitionIntake.ASSET)).use {
            it.readFully(graph)
            require(it.read() == -1)
        }
        return NexusRecognitionIntake.request(graph, review.references(), raw, review.limits, review.pin)
            .also { signal.throwIfCanceled() }
    }
}
