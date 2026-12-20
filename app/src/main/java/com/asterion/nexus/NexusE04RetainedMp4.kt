package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** An explicit compatible copy of an existing authorized silent take.
 * No AXMOV handoff, new native job, producer edit, or in-place replacement. */
internal object NexusE04RetainedMp4 {
    data class Staged(val file:File,val bytes:Long,val sha256:String)

    fun <T> export(c:Context,pin:NexusPrivateReviewSource.Binding,saved:NexusAnimationResult,
                   signal:CancellationSignal,release:(Staged)->T):T=NexusPhoneBudget.exclusive(c,signal){
        require(pin.profile=="E04"&&saved.saved.producer==pin.sha&&saved.saved.revision==pin.revision&&
            saved.saved.namespace==pin.namespace&&saved.saved.mime=="image/apng")
        require(saved.take.cues.isEmpty()&&!saved.record.has("movie")){
            "This take has sound. Export its verified timed MOV to keep the soundtrack."
        }
        val codec=saved.codec
        require(codec.count==saved.take.check()&&codec.fps==saved.take.fps&&
            saved.record.getInt("frames")==codec.count&&saved.record.getInt("fps")==codec.fps&&
            saved.record.get("exactTiming")==true)
        val admission=NexusIntegratedExecutables.retained(c,pin).admission
        val limit=minOf(NexusCreatorSpans.STORAGE_LIMIT,
            NexusNativeTaskOptions.positiveInteger(admission.resources,"output_bytes"))
        val reserve=NexusE04RetainedAvc.trailerReserve(codec.count.toLong())
        require(limit>reserve){"Not enough admitted output space for the compatible movie."}
        val work=NexusAnimationTakes.directory(NexusAnimationTakes.base(c,pin),"work")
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
        NexusPortableStage.open(work,signal::throwIfCanceled){room(reserve)}.use{lease->
            val target=File(lease.directory,"animation.mp4")
            codec.open(saved.file,saved.digest).use{reader->
                val pictures=NexusE04RetainedPictures(codec.w,codec.h,codec.count,codec.fps,{
                    check()
                    var png:ByteArray?=null
                    reader.next{png=it}
                    checkNotNull(png)
                },{
                    check()
                    reader.finish()
                },{
                    check()
                    NexusIntegratedResults.verify(saved.file,saved.saved,signal)
                })
                val bitRate=(codec.w.toLong()*codec.h*codec.fps*2L).coerceIn(250000,20000000).toInt()
                NexusE04RetainedAvc.encode(pictures,target,limit,bitRate,null,::room,::check)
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
