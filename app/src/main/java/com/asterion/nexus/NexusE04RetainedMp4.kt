package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Explicit AVC transport copies of existing authorized takes. Silent
 * copies are MP4; exact native PCM uses a separate honest QuickTime export.
 * No AXMOV handoff, new native job, producer edit, or in-place replacement. */
internal object NexusE04RetainedMp4 {
    data class Staged(val file:File,val bytes:Long,val sha256:String)

    fun <T> export(c:Context,pin:NexusPrivateReviewSource.Binding,saved:NexusAnimationResult,
                   signal:CancellationSignal,release:(Staged)->T):T=exportSelected(c,pin,saved,false,signal,release)

    fun <T> exportWithSound(c:Context,pin:NexusPrivateReviewSource.Binding,saved:NexusAnimationResult,
                            signal:CancellationSignal,release:(Staged)->T):T=exportSelected(c,pin,saved,true,signal,release)

    private fun <T> exportSelected(c:Context,pin:NexusPrivateReviewSource.Binding,saved:NexusAnimationResult,
                                    sound:Boolean,signal:CancellationSignal,release:(Staged)->T):T=NexusPhoneBudget.exclusive(c,signal){
        require(pin.profile=="E04"&&saved.saved.producer==pin.sha&&saved.saved.revision==pin.revision&&
            saved.saved.namespace==pin.namespace&&saved.saved.mime=="image/apng")
        require(if(sound)saved.take.cues.isNotEmpty()&&saved.record.has("movie")
            else saved.take.cues.isEmpty()&&!saved.record.has("movie")){
            "Choose the export matching this exact take's recorded soundtrack."
        }
        val codec=saved.codec
        require(codec.count==saved.take.check()&&codec.fps==saved.take.fps&&
            saved.record.getInt("frames")==codec.count&&saved.record.getInt("fps")==codec.fps&&
            saved.record.get("exactTiming")==true)
        val admission=NexusIntegratedExecutables.retained(c,pin).admission
        val limit=minOf(NexusCreatorSpans.STORAGE_LIMIT,
            NexusNativeTaskOptions.positiveInteger(admission.resources,"output_bytes"))
        val trailer=NexusE04RetainedAvc.trailerReserve(codec.count.toLong())
        val base=NexusAnimationTakes.base(c,pin)
        val work=NexusAnimationTakes.directory(base,"work")
        fun room(bytes:Long) {
            signal.throwIfCanceled()
            if(NexusPhoneBudget.spendable(work)<bytes)throw IOException("Not enough private space above the phone reserve for the next export write.")
        }
        var nextCheck=0L
        fun check(){
            signal.throwIfCanceled()
            val now=SystemClock.elapsedRealtime()
            if(now>=nextCheck){NexusPhoneBudget.ready(c,signal);nextCheck=now+750L}
        }
        NexusIntegratedResults.verify(saved.file,saved.saved,signal)
        val native=if(sound)NexusAnimationMovie.verified(base,saved,signal)else null
        val track=if(sound)saved.record.getJSONObject("movie")else null
        // Preserve the old AVC payload and tables in place. Reserve the
        // exact PCM and space to append a second index before encoding.
        val extra=if(track==null)0L else Math.addExact(Math.multiplyExact(4L,track.getLong("audioFrames")),
            Math.addExact(trailer,65536L))
        val reserve=Math.addExact(trailer,extra)
        require(limit>reserve){"Not enough admitted output space for this AVC copy and its exact soundtrack."}
        NexusPortableStage.open(work,signal::throwIfCanceled){room(reserve)}.use{lease->
            val target=File(lease.directory,if(sound)"animation-avc.mov" else "animation.mp4")
            codec.open(saved.file,saved.digest).use{reader->
                val pictures=NexusE04RetainedPictures(codec.w,codec.h,codec.count,codec.fps,{
                    check()
                    var png:ByteArray?=null
                    val rgba=reader.next{png=it}
                    if(sound)for(alpha in 3 until rgba.size step 4){
                        if((alpha and 0xffff)==3)check()
                        require(rgba[alpha].toInt()==-1){"This picture has transparency. Export the original timed MOV to preserve it."}
                    }
                    checkNotNull(png)
                },{
                    check()
                    reader.finish()
                },{
                    check()
                    NexusIntegratedResults.verify(saved.file,saved.saved,signal)
                })
                val bitRate=(codec.w.toLong()*codec.h*codec.fps*2L).coerceIn(250000,20000000).toInt()
                // No matte: the existing encoder refuses any nonopaque original.
                NexusE04RetainedAvc.encode(pictures,target,limit-extra,bitRate,null,
                    {bytes->room(Math.addExact(bytes,extra))},::check)
                if(sound){
                    check()
                    val pcmTrack=checkNotNull(track)
                    NexusE04RetainedPcm(checkNotNull(native),pcmTrack.getLong("bytes"),pcmTrack.getLong("audioOffset"),
                        pcmTrack.getLong("audioFrames"),pcmTrack.getInt("rate"),pcmTrack.getString("pcmSha256"),pictures).use{pcm->
                        // The OS must reopen both the real AVC frame inventory
                        // and the exact native PCM bytes before release is allowed.
                        try{
                            NexusE04AvcPcmMovie.append(target,pcm,limit,1 shl 18,::room,::check)
                        }catch(e:IOException){
                            throw IOException("The AVC copy did not pass readback. The original timed MOV is unchanged. "+e.message,e)
                        }
                    }
                }
            }
            val extent=target.length()
            require(target.canonicalFile==target&&extent in 1..limit)
            val digest=MessageDigest.getInstance("SHA-256")
            target.inputStream().use{input->
                val buffer=ByteArray(65536)
                var left=extent
                while(left>0L){
                    check()
                    val count=input.read(buffer,0,minOf(left,buffer.size.toLong()).toInt())
                    require(count>0){"The verified movie changed before copying."}
                    digest.update(buffer,0,count)
                    left-=count
                }
                require(input.read()==-1&&target.length()==extent)
            }
            check()
            release(Staged(target,extent,NexusCorpusProtocol.hex(digest.digest())))
        }
    }
}
