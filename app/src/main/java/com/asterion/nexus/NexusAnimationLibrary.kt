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
                require(it.length==bytes&&it.sha256==sha&&it.mime==mime&&registry.retainedOutput(it))
            }
        }
        val opaque=if(format==NexusAnimationStudioPlan.Format.VIDEO&&result.take.cues.isEmpty()){
            if(result.record.has("opaque"))result.record.getBoolean("opaque")else NexusAnimationSilentMovie.opaque(result,signal)
        }else false
        val mime=if(format==NexusAnimationStudioPlan.Format.APNG)"image/apng" else if(result.take.cues.isEmpty()&&opaque)"video/mp4" else "video/quicktime"
        val item=existing?.also{require(it.mime==mime&&registry.retainedOutput(it))}?:when(format){
            NexusAnimationStudioPlan.Format.APNG->{require(result.take.cues.isEmpty());ingest(result.file,saved.bytes,saved.sha,mime,"apng")}
            NexusAnimationStudioPlan.Format.VIDEO->if(result.take.cues.isEmpty()){
                if(opaque)NexusE04RetainedMp4.export(c,pin,result,signal){stage->ingest(stage.file,stage.bytes,stage.sha256,mime,"mp4")}
                else NexusAnimationSilentMovie.export(c,pin,result,signal){file,bytes,sha->ingest(file,bytes,sha,mime,"mov")}
            }else{val movie=NexusAnimationMovie.verified(NexusAnimationTakes.base(c,pin),result,signal);val proof=result.record.getJSONObject("movie");ingest(movie,proof.getLong("bytes"),proof.getString("sha256"),mime,"mov")}
        }
        signal.throwIfCanceled();NexusCloudPublication.enqueueIfConnected(c,item);return item
    }
    /** Export the exact skinned model and evaluated local joint clock of each
     * finished 3D shot, not a reconstruction from the rendered video. */
    @Synchronized fun publishRig(c:Context,pin:NexusPrivateReviewSource.Binding,result:NexusAnimationResult,signal:CancellationSignal,report:(String)->Unit={}):List<NexusRegistry.Item>{
        val saved=result.saved;require(saved.profile=="E04"&&saved.producer==pin.sha)
        val registry=NexusRegistry(c);val plan=result.record.getString("plan")
        val publishedClips=HashSet<String>()
        val shotStarts=HashMap<String,Int>();var at=0;for(shot in result.take.shots){shotStarts[shot.id]=at;at=Math.addExact(at,shot.frames)}
        return result.take.shots.filter{it.surface?.generalRigClip!=null||it.surface?.skin!=null&&it.surface.motionMap==null}.mapNotNull{shot->
            signal.throwIfCanceled()
            // The ordinary Create workflow has not visited the manual
            // Director export UI. Prepare the real signed local rig clip
            // here (resuming its durable cursor if interrupted) before
            // opening/publishing it to the Library.
            val surface=checkNotNull(shot.surface)
            val general=surface.generalRigClip?.let{NexusAnimationGeneralRig.open(c,pin,it,surface.sha,signal,if(surface.ownerOriginal)E04OriginalModel(surface.sha,surface.size) else null)}
            if(general!=null){
                val evidence=result.record.getJSONArray("shotEvidence")
                val proof=(0 until evidence.length()).map(evidence::getJSONObject).single{it.getString("id")==shot.id}.getJSONObject("generalRig")
                require(proof.getString("clip")==general.key&&proof.getString("sha256")==general.sha&&NexusCorpusProtocol.digest(proof.getJSONObject("native"))==NexusCorpusProtocol.digest(general.receipt))
                if(result.take.studioRigTimeline){
                    val first=checkNotNull(shotStarts[shot.id]);val range=proof.getJSONArray("clipRange")
                    require(range.length()==2&&range.getInt(0)==first&&range.getInt(1)==Math.addExact(first,shot.frames))
                    if(!publishedClips.add(general.key))return@mapNotNull null
                }
            }
            val clip=if(general==null)NexusAnimationRigClip.prepare(c,pin,plan,shot.id,signal,report)else NexusAnimationRigClip.Artifact(general.file,general.sha,general.bytes,general.receipt)
            val key="animation-rig/1/"+saved.locator+"/"+(if(result.take.studioRigTimeline&&general!=null)general.key else shot.id)+"/"+clip.sha
            val item=registry.findSourceIdentity("nexus-animation","device",key)?.also{
                require(it.mime==NexusAnimationRigClip.MIME&&it.sha256==clip.sha&&registry.retainedOutput(it))
            }?:clip.file.inputStream().use{registry.ingest(it,"Animation-"+clip.sha.take(12)+".glb",NexusAnimationRigClip.MIME,
                "nexus-animation","device",key,clip.bytes,clip.sha)}
            require(item.length==clip.bytes&&item.sha256==clip.sha&&registry.retainedOutput(item))
            NexusCloudPublication.enqueueIfConnected(c,item);item
        }
    }

}
