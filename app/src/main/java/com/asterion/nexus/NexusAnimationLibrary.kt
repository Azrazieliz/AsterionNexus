package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import java.io.File

/** Publish the exact completed take, not a second render. Retained APNG and
 * native soundtrack remain independently openable for Director edits. */
internal object NexusAnimationLibrary {
    @Synchronized fun publish(c:Context,pin:NexusPrivateReviewSource.Binding,result:NexusAnimationResult,format:NexusAnimationStudioPlan.Format,signal:CancellationSignal):NexusRegistry.Item{
        val saved=result.saved;require(saved.profile=="E04"&&saved.mime=="image/apng"&&saved.producer==pin.sha)
        NexusIntegratedResults.verify(result.file,saved,signal)
        val registry=NexusRegistry(c);val key="animation/1/"+saved.locator+"/"+saved.sha+"/"+format.name
        val existing=registry.findSourceIdentity("nexus-animation","device",key)
        fun ingest(file:File,bytes:Long,sha:String,mime:String,ext:String):NexusRegistry.Item{
            signal.throwIfCanceled();require(file.length()==bytes&&NexusCorpusProtocol.sha.matches(sha))
            return file.inputStream().use{registry.ingest(it,"Animation-"+saved.sha.take(12)+".$ext",mime,"nexus-animation","device",key,bytes,sha)}.also{
                require(it.length==bytes&&it.sha256==sha&&it.mime==mime&&registry.verifyOriginal(it))
            }
        }
        val mime=if(format==NexusAnimationStudioPlan.Format.APNG)"image/apng" else if(result.take.cues.isEmpty())"video/mp4" else "video/quicktime"
        val item=existing?.also{require(it.mime==mime&&registry.verifyOriginal(it))}?:when(format){
            NexusAnimationStudioPlan.Format.APNG->{require(result.take.cues.isEmpty());ingest(result.file,saved.bytes,saved.sha,mime,"apng")}
            NexusAnimationStudioPlan.Format.VIDEO->if(result.take.cues.isEmpty())NexusE04RetainedMp4.export(c,pin,result,signal){stage->ingest(stage.file,stage.bytes,stage.sha256,mime,"mp4")}
            else{val movie=NexusAnimationMovie.verified(NexusAnimationTakes.base(c,pin),result,signal);val proof=result.record.getJSONObject("movie");ingest(movie,proof.getLong("bytes"),proof.getString("sha256"),mime,"mov")}
        }
        signal.throwIfCanceled();NexusCloudPublication.enqueueIfConnected(c,item);return item
    }
}
