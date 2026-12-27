package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.system.Os
import android.util.AtomicFile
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
            movie.getLong("bytes")==path.length()&&path.isFile)
        val placements=JSONArray(take.cues.map{it.place(saved.codec.count,saved.codec.fps,rate).json()})
        require(take.cues.isNotEmpty()&&p.canonical(placements)==p.canonical(movie.getJSONArray("placements")))
        require(NexusAnimationMovieTracks.verify(path,movie,saved.record.getString("encodedApngSha256"),
            saved.record.getString("orderedRgbaSha256"),signal::throwIfCanceled)){
            "The saved movie, its source pictures, or one of its tracks changed."
        }
        return path
    }

    /** A filled movie and its source APNG already occupy this volume.
     * Compare only newly written extents to the remaining physical reserve. */
    internal fun nextWriteBytes(payload:Long,stillToMix:Long,index:Long=0L):Long{
        require(payload>=0&&stillToMix>=0&&index>=0)
        return Math.addExact(Math.addExact(payload,stillToMix),index)
    }

    private fun receipt(base:File,key:String):AtomicFile {
        require(p.sha.matches(key))
        val dir=store.directory(base,"movie-receipts")
        return AtomicFile(File(dir,key+".signed").also{require(it.canonicalFile==it)})
    }

    /** The caller authenticates the recovery record before passing its body.
     * Exact already-mixed tracks are a finished output, not permission to
     * regenerate them without their original cues. */
    internal fun reopenCompleted(signed:JSONObject,basis:String,rate:Int,frames:Long,placements:JSONArray,
                                 allowance:Long,picture:String,rgba:String,locate:(String)->File,check:()->Unit):JSONObject?{
        check()
        if(signed.optString("schema")!="nexus.timed-movie-recovery/1"||signed.optString("basis")!=basis)return null
        val saved=signed.optJSONObject("movie")?:return null
        if(saved.optString("format")!="quicktime-png-sowt/1"||saved.optInt("rate")!=rate||
            saved.optLong("audioFrames")!=frames||p.canonical(saved.getJSONArray("placements"))!=p.canonical(placements))return null
        val digest=saved.optString("sha256")
        if(!p.sha.matches(digest))return null
        val length=saved.getLong("bytes")
        if(length !in 1L..allowance)return null
        val location=locate(digest)
        if(location.canonicalFile!=location||!location.isFile||location.length()!=length)return null
        return saved.takeIf{NexusAnimationMovieTracks.verify(location,it,picture,rgba,check)}
    }

    /** Caller holds the phone reservation. Both outputs count toward one
     * allowance. Image and audio extents come from observed media, not names. */
    fun render(c:Context,base:File,take:E04Take,apng:File,codec:NexusAnimationFrames,proof:ByteArray,
               expectedApng:String,allowance:Long,signal:CancellationSignal,
               invoke:(JSONObject)->JSONObject,report:(String)->Unit):JSONObject{
        val rate=take.mixRate
        val placements=take.cues.map{it.place(codec.count,take.fps,rate)}
        val samples=E04Cue.tick(codec.count,take.fps,rate)
        val pcmBytes=Math.multiplyExact(4L,samples)
        require(samples in 1..0xffff_ffffL&&allowance>pcmBytes){"This timed movie exceeds the output allowance"}
        fun check(){NexusPhoneBudget.ready(c,signal)}
        report("Checking the exact picture and any already-finished soundtrack")
        var nextCheck=0L
        fun scan(){
            signal.throwIfCanceled()
            val now=android.os.SystemClock.elapsedRealtime()
            if(now>=nextCheck){check();nextCheck=now+750L}
        }
        val exactPicture=RandomAccessFile(apng,"r").use{hash(it,0,it.length(),::scan)}
        require(exactPicture==expectedApng){"The exact finished picture has changed."}
        val orderedRgba=p.hex(proof)
        val placementsWire=JSONArray(placements.map{it.json()})
        val basis=p.digest(JSONObject().put("schema","nexus.timed-movie-basis/1").put("take",take.json())
            .put("pictureSha256",exactPicture).put("orderedRgbaSha256",orderedRgba)
            .put("frames",codec.count).put("fps",take.fps).put("rate",rate).put("placements",placementsWire))
        val journal=receipt(base,basis)
        val prior=try{
            NexusPhoneReview.load(journal)?.let{signed->
                reopenCompleted(signed,basis,rate,samples,placementsWire,allowance,exactPicture,orderedRgba,
                    {file(base,it)},::scan)
            }
        }catch(e:android.os.OperationCanceledException){throw e}
            catch(e:NexusPhoneBudget.NotReady){throw e}
            catch(_:Exception){null}
        val scratch=store.directory(base,"work").canonicalFile
        if(prior!=null){
            NexusPortableStage.sweep(scratch.toPath(),signal::throwIfCanceled)
            report("Recovered the verified timed movie");return prior
        }
        // Only a new mix may need these resources. A previously verified,
        // attributable movie remains its own output after cue originals
        // were removed or after a restart on a lower-memory phone.
        require(codec.count.toLong()*384<Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}/3){
            "The sample index needs more memory. Shorten this cut or free memory."
        }
        report("Checking the exact approved sound sources for the new mix")
        val sources=take.cues.map{it.sound}.distinct().associateWith{it.source(c,signal)}
        val stage=NexusPortableStage.open(scratch,signal::throwIfCanceled){
            require(NexusPhoneBudget.spendable(scratch)>nextWriteBytes(36L,pcmBytes)){
                "Not enough private storage above the reserve for the picture and sound tracks"
            }
        }
        val staging=File(stage.directory,"timed.mov")
        require(staging.canonicalFile==staging)
        try{
            // Never truncate a name that can already be linked to a
            // published movie after process death. Only fresh stages write.
            require(staging.createNewFile())
            RandomAccessFile(staging,"rw").use{target->
                require(target.length()==0L&&Os.fstat(target.fd).st_nlink.toLong()==1L)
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
                            val needed=nextWriteBytes(bytes.size.toLong(),pcmBytes)
                            require(Math.addExact(target.filePointer,needed)<=allowance)
                            require(NexusPhoneBudget.spendable(stage.directory)>needed){
                                "Keep the completed animation windows and free space for the sound mix"
                            }
                            target.write(bytes);sizes.put(bytes.size);png.update(bytes)
                        }
                    }
                    reader.finish()
                }
                val start=target.filePointer
                val layout=invoke(JSONObject().put("mode","movie").put("rate",rate).put("fps",take.fps).put("pngBytes",sizes).apply{if(take.studioResolution!=null)put("outputWidth",codec.w).put("outputHeight",codec.h);if(take.studioAuthoredMotion)put("authoredScreenMotion",true)} )
                require(layout.getString("format")=="quicktime-png-sowt/1"&&layout.getLong("audioOffset")==start&&
                    layout.getInt("fps")==take.fps&&layout.getInt("rate")==rate&&layout.getLong("audioFrames")==samples)
                val head=sequence.unpack(layout.getString("header"),36)
                val tailHex=layout.getString("trailer")
                val tail=sequence.unpack(tailHex,tailHex.length/2)
                val rest=nextWriteBytes(0L,pcmBytes,tail.size.toLong())
                val total=Math.addExact(start,rest)
                require(layout.getLong("bytes")==total&&total<=allowance)
                require(NexusPhoneBudget.spendable(stage.directory)>rest)
                report("Mixing ${placements.size} cues against the Animation frame clock")
                val pcm=NexusAnimationSound.render(placements,sources,rate,samples,::check){bytes,n->target.write(bytes,0,n)}
                require(target.filePointer==Math.addExact(start,pcmBytes))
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
                require(hash(target,36,start-36,::scan)==pictureHash&&hash(target,start,pcmBytes,::scan)==pcm)
                val digest=hash(target,0,total,::scan)
                val output=file(base,digest)
                val movie=JSONObject().put("format","quicktime-png-sowt/1").put("sha256",digest).put("bytes",total)
                    .put("audioOffset",start).put("audioFrames",samples).put("rate",rate).put("channels",2)
                    .put("pcmSha256",pcm).put("pictureSamplesSha256",pictureHash).put("indexSha256",sequence.sha(tail))
                    .put("placements",placementsWire).put("externalPlaybackVerified",false)
                NexusAnimationMovieTracks.bind(movie,exactPicture,orderedRgba,tail.size.toLong())
                signal.throwIfCanceled()
                // The signed intent only becomes recoverable when its
                // exact file exists and rehashes. A lost reply after the
                // adoption need not mix or encode the tracks again.
                NexusPhoneReview.save(journal,JSONObject().put("schema","nexus.timed-movie-recovery/1")
                    .put("basis",basis).put("movie",movie))
                signal.throwIfCanceled()
                store.publishStage(staging,output){
                    require(output.isFile&&output.length()==total)
                    require(NexusAnimationMovieTracks.verify(output,movie,exactPicture,orderedRgba,::scan))
                }
                return movie
            }
        }finally{stage.close()}
    }
}
