package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.system.Os
import android.system.OsConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Streaming companion to the immutable APNG, owned by that same E04
 * publication. Never relabel a silent picture file as a talking sequence. */
internal object NexusAnimationMovie{
    private val p=NexusCorpusProtocol
    private val store=NexusAnimationTakes
    private val sequence=NexusAnimationSequence
    private fun file(base:File,sha:String):File{
        require(p.sha.matches(sha))
        return File(store.directory(base,"movies"),sha).also{require(it.canonicalFile==it)}
    }
    private fun hash(input:RandomAccessFile,start:Long,size:Long,check:()->Unit):String{
        require(start>=0&&size>0&&start<=input.length()-size)
        val digest=MessageDigest.getInstance("SHA-256")
        input.seek(start)
        var left=size
        val bytes=ByteArray(65536)
        while(left>0){
            check()
            val n=minOf(bytes.size.toLong(),left).toInt()
            input.readFully(bytes,0,n);digest.update(bytes,0,n);left-=n
        }
        return p.hex(digest.digest())
    }
    fun verified(base:File,saved:NexusAnimationResult,signal:CancellationSignal):File{
        val movie=saved.record.getJSONObject("movie")
        val key=movie.getString("sha256")
        val path=file(base,key)
        val take=saved.take;val rate=take.mixRate
        require(movie.getString("format")=="quicktime-png-sowt/1"&&movie.getInt("rate")==rate&&
            movie.getLong("audioFrames")==E04Cue.tick(take.check(),take.fps,rate)&&
            movie.getLong("bytes")==path.length()&&path.isFile&&movie.getLong("audioOffset")>=36)
        val placements=JSONArray(take.cues.map{it.place(saved.codec.count,saved.codec.fps,rate).json()})
        require(take.cues.isNotEmpty()&&p.canonical(placements)==p.canonical(movie.getJSONArray("placements")))
        RandomAccessFile(path,"r").use{input->
            require(hash(input,0,path.length()){signal.throwIfCanceled()}==key){"The timed movie has changed"}
            require(hash(input,movie.getLong("audioOffset"),4L*movie.getLong("audioFrames")){signal.throwIfCanceled()}==
                movie.getString("pcmSha256"))
        }
        return path
    }

    /** Caller holds the phone reservation. Both outputs count toward one
     * allowance. Image and audio extents come from observed media, not names. */
    fun render(c:Context,base:File,take:E04Take,apng:File,codec:NexusAnimationFrames,proof:ByteArray,
               allowance:Long,signal:CancellationSignal,invoke:(JSONObject)->JSONObject,report:(String)->Unit):JSONObject{
        val rate=take.mixRate
        val placements=take.cues.map{it.place(codec.count,take.fps,rate)}
        val samples=E04Cue.tick(codec.count,take.fps,rate)
        require(samples in 1..0xffff_ffffL&&allowance>4L*samples){"This timed movie exceeds the output allowance"}
        require(codec.count.toLong()*384<Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}/3){
            "The sample index needs more memory. Shorten this cut or free memory."
        }
        val sources=take.cues.map{it.sound}.distinct().associateWith{it.source(c,signal)}
        fun check(){NexusPhoneBudget.ready(c,signal)}
        val staging=File(store.directory(base,"work"),p.digest(take.json())+".mov")
        require(staging.canonicalFile==staging)
        try{
            RandomAccessFile(staging,"rw").use{target->
                target.setLength(0)
                val png=MessageDigest.getInstance("SHA-256")
                val sizes=JSONArray()
                // qt ftyp (20 bytes), then extended mdat (16). Require
                // the shared codec to report these exact extents below.
                target.seek(36)
                report("Indexing actual picture samples")
                codec.open(apng,proof).use{reader->
                    repeat(codec.count){i->
                        signal.throwIfCanceled()
                        if(i%16==0)check()
                        reader.next{bytes->
                            require(target.filePointer+bytes.size+4L*samples<=allowance)
                            require(NexusPhoneBudget.spendable(staging.parentFile!!)>bytes.size+4L*samples+apng.length()){
                                "Keep the completed animation windows and free space for the sound mix"
                            }
                            target.write(bytes);sizes.put(bytes.size);png.update(bytes)
                        }
                    }
                    reader.finish()
                }
                val start=target.filePointer
                val layout=invoke(JSONObject().put("mode","movie").put("rate",rate).put("fps",take.fps).put("pngBytes",sizes))
                require(layout.getString("format")=="quicktime-png-sowt/1"&&layout.getLong("audioOffset")==start&&
                    layout.getInt("fps")==take.fps&&layout.getInt("rate")==rate&&layout.getLong("audioFrames")==samples)
                val head=sequence.unpack(layout.getString("header"),36)
                val tailHex=layout.getString("trailer")
                val tail=sequence.unpack(tailHex,tailHex.length/2)
                val total=start+4L*samples+tail.size
                require(layout.getLong("bytes")==total&&total<=allowance)
                require(NexusPhoneBudget.spendable(staging.parentFile!!)>total-start+apng.length())
                report("Mixing ${placements.size} cues against the Animation frame clock")
                val pcm=NexusAnimationSound.render(placements,sources,rate,samples,::check){bytes,n->target.write(bytes,0,n)}
                require(target.filePointer==start+4L*samples)
                target.write(tail);target.seek(0);target.write(head)
                target.fd.sync()
                require(target.length()==total)
                fun exact(offset:Long,expected:ByteArray){
                    target.seek(offset)
                    require(ByteArray(expected.size).also{target.readFully(it)}.contentEquals(expected))
                }
                report("Reading back the picture and sound tracks")
                exact(0,head);exact(total-tail.size,tail)
                val pictureHash=p.hex(png.digest())
                require(hash(target,36,start-36,::check)==pictureHash&&hash(target,start,4L*samples,::check)==pcm)
                val digest=hash(target,0,total,::check)
                val output=file(base,digest)
                if(output.exists()){
                    require(output.isFile&&output.length()==total)
                    RandomAccessFile(output,"r").use{require(hash(it,0,total,::check)==digest)}
                }else Os.link(staging.path,output.path)
                val fd=Os.open(checkNotNull(output.parent),OsConstants.O_RDONLY,0)
                try{Os.fsync(fd)}finally{Os.close(fd)}
                return JSONObject().put("format","quicktime-png-sowt/1").put("sha256",digest).put("bytes",total)
                    .put("audioOffset",start).put("audioFrames",samples).put("rate",rate).put("channels",2)
                    .put("pcmSha256",pcm).put("pictureSamplesSha256",pictureHash).put("indexSha256",sequence.sha(tail))
                    .put("placements",JSONArray(placements.map{it.json()})).put("externalPlaybackVerified",false)
            }
        }finally{staging.delete()}
    }
}
