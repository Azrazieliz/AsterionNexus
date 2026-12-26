package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Exact alpha support of the consumed native guidance, not a learned
 * segmentation or a visibility estimate of a hidden skeletal joint.
 * The file has one packed bit per actual source pixel; only two masks
 * need be resident in the native temporal solver. */
internal object NexusAnimationVisibilityBank {
    private val p=NexusCorpusProtocol
    const val SCHEMA="e04.actual-source-visibility/1"
    fun stride(w:Int,h:Int)=NexusAnimationVisibilityBits.stride(w,h)
    fun pack(rgba:ByteArray,w:Int,h:Int,frames:Int)=NexusAnimationVisibilityBits.pack(rgba,w,h,frames)
    fun header(w:Int,h:Int,frames:Int)=NexusAnimationVisibilityBits.header(w,h,frames)
    fun bytes(w:Int,h:Int,frames:Int)=NexusAnimationVisibilityBits.bytes(w,h,frames)
    fun verify(file:File,expectedBytes:Long,sha:String,signal:CancellationSignal){
        require(file.isFile&&file.canonicalFile==file&&file.length()==expectedBytes&&p.sha.matches(sha))
        val md=MessageDigest.getInstance("SHA-256");file.inputStream().use{input->val block=ByteArray(65536)
            while(true){signal.throwIfCanceled();val n=input.read(block);if(n<0)break;if(n>0)md.update(block,0,n)}}
        require(p.hex(md.digest())==sha)
    }
    private fun destination(folder:File,id:String):File{require(p.sha.matches(id));return File(folder,id+"-visibility.bin").also{require(it.canonicalFile==it)}}
    fun resolve(c:Context,pin:NexusPrivateReviewSource.Binding,row:JSONObject,signal:CancellationSignal):File{
        require(row.getString("schema")==SCHEMA&&row.getInt("alphaThreshold")==128)
        val folder=NexusAnimationTakes.directory(NexusAnimationTakes.base(c,pin),"rig-guidance")
        val file=destination(folder,row.getString("guide"));val expected=bytes(row.getInt("width"),row.getInt("height"),row.getInt("frames"))
        signal.throwIfCanceled();require(row.getLong("bytes")==expected&&file.isFile&&file.length()==expected&&p.sha.matches(row.getString("sha256")));return file
    }
    class Writer(private val folder:File,private val id:String,private val w:Int,private val h:Int,private val frames:Int,
                 private val signal:CancellationSignal):AutoCloseable {
        private val stage=File.createTempFile("visibility-",".part",folder).canonicalFile
        private val output=FileOutputStream(stage)
        private val digest=MessageDigest.getInstance("SHA-256")
        private var position=0;private var closed=false
        private fun write(bytes:ByteArray){output.write(bytes);digest.update(bytes)}
        init{write(header(w,h,frames))}
        fun append(chunk:ByteArray,count:Int){
            signal.throwIfCanceled();require(count>0&&count<=frames-position&&chunk.size==Math.multiplyExact(stride(w,h),count))
            require(NexusPhoneBudget.spendable(folder)>=chunk.size){"Private storage reserve reached during actual motion visibility acquisition"}
            write(chunk);position+=count
        }
        fun seal():JSONObject{
            require(position==frames&&!closed);signal.throwIfCanceled();output.fd.sync();output.close();closed=true
            val size=bytes(w,h,frames);val sha=p.hex(digest.digest());require(stage.length()==size)
            val target=destination(folder,id)
            var verified=false
            NexusAnimationTakes.publishStage(stage,target){verify(target,size,sha,signal);verified=true}
            if(!verified)verify(target,size,sha,signal)
            return JSONObject().put("schema",SCHEMA).put("guide",id).put("width",w).put("height",h).put("frames",frames)
                .put("alphaThreshold",128).put("bytes",size).put("sha256",sha)
        }
        override fun close(){if(!closed){output.close();closed=true};if(stage.exists())stage.delete()}
    }
}
