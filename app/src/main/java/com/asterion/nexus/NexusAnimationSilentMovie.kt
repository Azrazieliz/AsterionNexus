package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Lossless timed video for transparent Animation. AVC cannot preserve
 * alpha; using the acquired native PNG movie index avoids an arbitrary matte
 * or a silent failure of ordinary Create → Video → Library. No audio added. */
internal object NexusAnimationSilentMovie {
    private val p=NexusCorpusProtocol
    fun opaque(saved:NexusAnimationResult,signal:CancellationSignal):Boolean{
        var opaque=true;saved.codec.open(saved.file,saved.digest).use{reader->repeat(saved.codec.count){signal.throwIfCanceled();val rgba=reader.next();if(opaque)for(i in 3 until rgba.size step 4){if((i and 0xffff)==3)signal.throwIfCanceled();if(rgba[i].toInt()!=-1){opaque=false;break}}};reader.finish()};return opaque
    }
    fun <T> export(c:Context,pin:NexusPrivateReviewSource.Binding,saved:NexusAnimationResult,signal:CancellationSignal,release:(File,Long,String)->T):T=NexusPhoneBudget.exclusive(c,signal){
        require(pin.profile=="E04"&&saved.saved.producer==pin.sha&&saved.take.cues.isEmpty());NexusIntegratedResults.verify(saved.file,saved.saved,signal)
        val codec=saved.codec;val allowance=NexusIntegratedResults.animationGrant(c,pin,saved.take);val work=NexusAnimationTakes.directory(NexusAnimationTakes.base(c,pin),"work")
        fun check(){NexusPhoneBudget.ready(c,signal)}
        NexusPortableStage.open(work,signal::throwIfCanceled).use{stage->
            val file=File(stage.directory,"transparent.mov");require(file.createNewFile());val sizes=JSONArray();val samples=MessageDigest.getInstance("SHA-256")
            val hash=RandomAccessFile(file,"rw").use{out->
                out.seek(36)
                codec.open(saved.file,saved.digest).use{reader->repeat(codec.count){i->if(i%16==0)check();reader.next{png->
                    signal.throwIfCanceled();require(out.filePointer+png.size<=allowance&&NexusPhoneBudget.spendable(work)>png.size);out.write(png);sizes.put(png.size);samples.update(png)
                }};reader.finish()}
                val end=out.filePointer
                val reply=NexusVisualKnowledge.read(c,pin,signal){native->
                    val q=JSONObject().put("method","nativeAnimationSequence").put("mode","movie-silent").put("expected",pin.revision).put("fps",codec.fps).put("pngBytes",sizes)
                    if(saved.take.studioResolution!=null)q.put("outputWidth",codec.w).put("outputHeight",codec.h)
                    if(saved.take.studioAuthoredMotion)q.put("authoredScreenMotion",true)
                    JSONObject(native.request(q.toString()))
                }
                require(reply.getString("revision")==pin.revision&&reply.getString("format")=="quicktime-png/1"&&reply.getInt("fps")==codec.fps&&reply.getLong("audioOffset")==end&&reply.getLong("audioFrames")==0L)
                val header=NexusAnimationSequence.unpack(reply.getString("header"),36);val wire=reply.getString("trailer");val index=NexusAnimationSequence.unpack(wire,wire.length/2)
                val extent=Math.addExact(end,index.size.toLong());require(extent==reply.getLong("bytes")&&extent<=allowance&&NexusPhoneBudget.spendable(work)>index.size)
                out.write(index);out.seek(0);out.write(header);out.fd.sync();require(out.length()==extent)
                out.seek(0);require(ByteArray(header.size).also(out::readFully).contentEquals(header));out.seek(end);require(ByteArray(index.size).also(out::readFully).contentEquals(index))
                val expected=p.hex(samples.digest());val actual=MessageDigest.getInstance("SHA-256");val complete=MessageDigest.getInstance("SHA-256");val buf=ByteArray(131072)
                out.seek(0);var at=0L;while(at<extent){signal.throwIfCanceled();val boundary=if(at<36)36L else if(at<end)end else extent;val n=minOf(buf.size.toLong(),boundary-at).toInt();out.readFully(buf,0,n);complete.update(buf,0,n);if(at>=36&&at<end)actual.update(buf,0,n);at+=n}
                require(p.hex(actual.digest())==expected);p.hex(complete.digest())
            }
            release(file,file.length(),hash)
        }
    }
}
