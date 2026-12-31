package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.roundToInt

/** Exact retained Nexus editions and explicit existing audio originals.
 * This is sample custody and synchronization, not new audio generation. */
internal data class E04Sound(
    val profile:String,val result:String,val file:String,val sha:String,val bytes:Long,
    val namespace:String,val revision:String,val producer:String,
    val rate:Int,val channels:Int,val samples:Int,val label:String?=null
){
    init{
        val p=NexusCorpusProtocol
        require(profile in setOf("E05","E06",NexusAnimationOriginalAudio.PROFILE)&&p.uuid.matches(result)&&file.matches(Regex("output-[0-9]+\\.wav")))
        require(p.uuid.matches(namespace)&&listOf(sha,revision,producer).all{p.sha.matches(it)});if(profile==NexusAnimationOriginalAudio.PROFILE)require(namespace==result&&producer==NexusAnimationOriginalAudio.producer&&label!=null)
        require(rate in 8000..65535&&channels in 1..2&&samples>0&&
            (bytes==44+3L*channels*samples||
                bytes==44+3L*channels*samples+NexusSoundWaveContainer.pad(samples.toLong(),channels))){
            "Use a retained mono or stereo 24-bit audio track at 8–65 kHz"
        }
    }
    fun json()=JSONObject().put("profile",profile).put("result",result).put("file",file).put("sha256",sha)
        .put("bytes",bytes).put("namespace",namespace).put("revision",revision).put("producer",producer)
        .put("rate",rate).put("channels",channels).put("samples",samples).apply{label?.let{put("label",it)}}
    companion object{
        fun read(row:JSONObject)=E04Sound(row.getString("profile"),row.getString("result"),row.getString("file"),
            row.getString("sha256"),row.getLong("bytes"),row.getString("namespace"),row.getString("revision"),
            row.getString("producer"),row.getInt("rate"),row.getInt("channels"),row.getInt("samples"),row.optString("label").takeIf{row.has("label")})
        private fun resolve(c:Context,selection:NexusIntegratedResults.Saved,signal:CancellationSignal,project:String?=null,
                            approving:Boolean=false):Pair<E04Sound,File>{
            require(selection.mime=="audio/wav"&&selection.profile in setOf("E05","E06"))
            val files=NexusIntegratedResults
            val (saved,file)=files.resolve(c,files.uri(c,selection))
            if(approving)require(saved==selection){"That sound receipt changed. Refresh and choose it again."}
            require(saved.bytes==selection.bytes&&saved.sha==selection.sha&&saved.mime==selection.mime)
            if(project!=null)require(saved.project==project){"Use a cue from this project"}
            val receipt=File(file.parentFile,"receipt.json")
            require(receipt.isFile&&receipt.canonicalFile==receipt&&NexusJournalWire.admitLocal(receipt.length(),copies=12))
            val row=JSONObject(receipt.readText())
            val data=row.getJSONObject("nativeResult")
            require(row.getString("schema")=="nexus.generated-content/1"&&row.getString("id")==saved.id&&row.getString("profile")==saved.profile)
            val expected=if(saved.profile=="E05")setOf("nexus.sound-arrangement/3") else setOf("nexus.vocal-phrases/1",NexusVoiceDialoguePlan.POLICY)
            require(data.optString("schema") in expected){"Use Arrange a score or Render phrases first"}
            val sound=E04Sound(saved.profile,saved.id,saved.file,saved.sha,saved.bytes,row.getString("namespace"),
                row.getString("revision"),row.getString("executableSha256"),data.getInt("sampleRate"),
                data.getInt("channels"),data.getInt("frames"))
            require(data.getString("revision")==sound.revision&&data.getString("executable")==sound.producer)
            RandomAccessFile(file,"r").use{
                NexusSoundWaveContainer.verify(it,sound.samples.toLong(),sound.channels,data.opt("wavePadBytes"),
                    NexusArrangement.header(sound.samples,sound.rate,sound.channels))
            }
            files.verify(file,saved,signal)
            return sound to file
        }
        fun approve(c:Context,selection:NexusIntegratedResults.Saved,signal:CancellationSignal,project:String?=null)=
            resolve(c,selection,signal,project,approving=true).first
        /** Retained encoded artifacts can be used as audio without claiming
         * they have an Arrangement or phrase clock. Decode the actual exact
         * retained original using the same existing local media path. */
        fun forAssembly(c:Context,selection:NexusIntegratedResults.Saved,signal:CancellationSignal,project:String?=null):E04Sound{
            require(selection.profile in setOf("E05","E06")&&(project==null||selection.project==project))
            signal.throwIfCanceled()
            val artifact=try{NexusSoundLibrary.nativeArtifact(c,selection)}catch(e:android.os.OperationCanceledException){throw e}
                catch(_:Exception){false}
            if(!artifact)return approve(c,selection,signal,project)
            val (exact,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,selection))
            require(exact==selection);NexusIntegratedResults.verify(file,selection,signal)
            return NexusAnimationOriginalAudio.capture(c,NexusIntegratedResults.uri(c,selection),signal)
        }
    }
    fun source(c:Context,signal:CancellationSignal,project:String?=null):File{
        if(profile==NexusAnimationOriginalAudio.PROFILE)return NexusAnimationOriginalAudio.reopen(c,this,signal)
        val (pin,source)=resolve(c,NexusIntegratedResults.Saved(result,profile,"","audio/wav",file,bytes,sha,0L),signal,project)
        require(pin==this){"The approved sound edition changed"}
        return source
    }
}

internal data class E04Cue(
    val sound:E04Sound,val frame:Int,val start:Int=0,val end:Int=sound.samples,val gain:Double=0.5,
    val role:String=when(sound.profile){"E06"->"dialogue";NexusAnimationOriginalAudio.PROFILE->"effect";else->"score"},
    val id:String=UUID.randomUUID().toString(),val fadeIn:Int=0,val fadeOut:Int=0
){
    /** Invert the same ceiling clock as place(), including the phase of
     * the cue start. No trimming or duration adjustment is implicit. */
    fun neededFrames(fps:Int,rate:Int):Long{
        require(frame>=0&&start>=0&&end>start&&end<=sound.samples&&fps in 1..65535&&rate in sound.rate..65535)
        val stop=tick(frame,fps,rate)+tick(end-start,sound.rate,rate)
        return Math.multiplyExact(stop-1L,fps.toLong())/rate+1L
    }
    fun fittingEnd(frames:Int,fps:Int,rate:Int):Int{
        require(frame in 0 until frames&&start in 0 until sound.samples&&fps in 1..65535&&rate in sound.rate..65535)
        val room=tick(frames,fps,rate)-tick(frame,fps,rate)
        return minOf(sound.samples.toLong(),start+Math.multiplyExact(room,sound.rate.toLong())/rate).toInt()
    }
    fun json()=JSONObject().put("id",id).put("sound",sound.json()).put("role",role)
        .put("frame",frame).put("start",start).put("end",end).put("gain",gain)
        .apply{
            if(fadeIn!=0)put("fadeInSamples",fadeIn)
            if(fadeOut!=0)put("fadeOutSamples",fadeOut)
        }
    fun place(frames:Int,fps:Int,rate:Int):Placement{
        require(NexusCorpusProtocol.uuid.matches(id)&&frame in 0 until frames)
        require(role in (if(sound.profile=="E06")setOf("dialogue","singing") else setOf("score","effect","ambience")))
        require(start>=0&&end>start&&end<=sound.samples&&gain>0&&gain<=1)
        require(fadeIn>=0&&fadeOut>=0&&fadeIn!=1&&fadeOut!=1&&fadeIn.toLong()+fadeOut<=end.toLong()-start){
            "Each nonzero fade needs at least two source samples; the fades must fit inside the cue."
        }
        require(rate in sound.rate..65535&&fps in 1..65535)
        val begin=tick(frame,fps,rate)
        val stop=begin+tick(end-start,sound.rate,rate)
        require(stop<=tick(frames,fps,rate)){"The $role runs past the final picture. Trim it or extend the sequence."}
        // Convert both fades against the exact cue origin. The trailing
        // boundary must not be obtained by rounding twice at a different phase.
        val fadeInEnd=begin+tick(fadeIn,sound.rate,rate)
        val fadeOutStart=begin+tick(end-start-fadeOut,sound.rate,rate)
        require(fadeInEnd<=fadeOutStart)
        return Placement(this,begin,stop,fadeInEnd,fadeOutStart)
    }
    data class Placement(val cue:E04Cue,val first:Long,val until:Long,
                         val fadeInEnd:Long=first,val fadeOutStart:Long=until){
        fun json()=cue.json().put("firstMixSample",first).put("endMixSample",until)
            .apply{
                if(fadeInEnd!=first)put("fadeInEndMixSample",fadeInEnd)
                if(fadeOutStart!=until)put("fadeOutStartMixSample",fadeOutStart)
            }
        fun envelope(sample:Long):Double{
            require(sample>=first&&sample<until)
            return when{
                sample<fadeInEnd->(sample-first).toDouble()/(fadeInEnd-first-1L).coerceAtLeast(1L)
                sample>=fadeOutStart->(until-1L-sample).toDouble()/(until-fadeOutStart-1L).coerceAtLeast(1L)
                else->1.0
            }
        }
    }
    companion object{
        fun tick(n:Int,fps:Int,rate:Int):Long{
            require(n>=0&&fps>0&&rate>0)
            return (n.toLong()*rate+fps-1L)/fps
        }
        fun read(row:JSONObject)=E04Cue(E04Sound.read(row.getJSONObject("sound")),row.getInt("frame"),
            row.getInt("start"),row.getInt("end"),row.getDouble("gain"),row.getString("role"),row.getString("id"),
            optionalExact(row,"fadeInSamples"),optionalExact(row,"fadeOutSamples"))
        private fun optionalExact(row:JSONObject,field:String):Int=when(val v=row.opt(field)){
            null->0
            is Int->v
            is Long->Math.toIntExact(v)
            else->error("Expected whole source samples for $field")
        }
    }
}

/** All positions derive directly from integer sample or frame clocks, not
 * accumulated milliseconds. The highest input rate is preserved; lower
 * rates are interpolated. No automatic trimming, downmix or limiter. */
internal object NexusAnimationSound{
    private fun sample(bytes:ByteArray,offset:Int)=((bytes[offset].toInt() and 255) or
        ((bytes[offset+1].toInt() and 255) shl 8) or (bytes[offset+2].toInt() shl 16))/8388608.0
    fun render(placements:List<E04Cue.Placement>,files:Map<E04Sound,File>,rate:Int,samples:Long,
               check:()->Unit,sink:(ByteArray,Int)->Unit):String{
        return range(placements,files,rate,0L,samples,check,sink)
    }
    internal fun range(placements:List<E04Cue.Placement>,files:Map<E04Sound,File>,rate:Int,first:Long,samples:Long,
                       check:()->Unit,sink:(ByteArray,Int)->Unit):String=
        rangeDepth(placements,files,rate,first,samples,16,check,sink)
    /** Standalone Sound mixes retain 24-bit precision; E04's existing
     * movie mix and signed energy observations continue using exact PCM16. */
    internal fun render24(placements:List<E04Cue.Placement>,files:Map<E04Sound,File>,rate:Int,samples:Long,
                          check:()->Unit,sink:(ByteArray,Int)->Unit):String=
        render24(placements,files,rate,samples,check,false,sink)
    internal fun render24(placements:List<E04Cue.Placement>,files:Map<E04Sound,File>,rate:Int,samples:Long,
                          check:()->Unit,voiceBalance:Boolean,sink:(ByteArray,Int)->Unit):String=
        rangeDepth(placements,files,rate,0L,samples,24,check,sink,voiceBalance)
    internal fun render24(placements:List<E04Cue.Placement>,files:Map<E04Sound,File>,rate:Int,samples:Long,
                          check:()->Unit,voiceBalance:Boolean,spectralBalance:Boolean,sink:(ByteArray,Int)->Unit):String=
        rangeDepth(placements,files,rate,0L,samples,24,check,sink,voiceBalance,spectralBalance)
    /** Actual post-balance stereo peak, observed before quantization.
     * Reuse the identical mixer and exact resampling clock for the master.
     * No full-length temporary sample buffer is needed. */
    internal fun peak24(placements:List<E04Cue.Placement>,files:Map<E04Sound,File>,rate:Int,samples:Long,
                        check:()->Unit,voiceBalance:Boolean,spectralBalance:Boolean):Double{
        val survey=NexusSoundMasterGain.Survey()
        rangeDepth(placements,files,rate,0L,samples,24,check,{_,_->},voiceBalance,spectralBalance,survey=survey)
        return survey.peak
    }
    internal fun renderMaster24(placements:List<E04Cue.Placement>,files:Map<E04Sound,File>,rate:Int,samples:Long,
                               check:()->Unit,voiceBalance:Boolean,spectralBalance:Boolean,gain:Double,
                               sink:(ByteArray,Int)->Unit):String=
        rangeDepth(placements,files,rate,0L,samples,24,check,sink,voiceBalance,spectralBalance,masterGain=gain)
    private fun rangeDepth(placements:List<E04Cue.Placement>,files:Map<E04Sound,File>,rate:Int,first:Long,samples:Long,
                           bits:Int,check:()->Unit,sink:(ByteArray,Int)->Unit,voiceBalance:Boolean=false,spectralBalance:Boolean=false,
                           masterGain:Double=1.0,survey:NexusSoundMasterGain.Survey?=null):String{
        require(first>=0&&first<samples&&samples in 1..0xffff_ffffL&&rate in 8000..65535&&placements.isNotEmpty())
        require((bits==16||bits==24)&&(!spectralBalance||voiceBalance&&bits==24))
        require(masterGain.isFinite()&&masterGain>0.0&&masterGain<=1.0&&(bits==24||masterGain==1.0&&survey==null))
        val hash=MessageDigest.getInstance("SHA-256")
        val block=4096
        val pcm=ByteBuffer.allocate(block*2*(bits/8)).order(ByteOrder.LITTLE_ENDIAN)
        val mixed=DoubleArray(block*2)
        val vocal=if(voiceBalance)DoubleArray(block*2)else null
        val follower=if(voiceBalance&&!spectralBalance)NexusVoiceBalance(rate)else null
        val spectral=if(spectralBalance)NexusVoiceSpectralSpace(rate)else null
        val raw=ByteArray((block+2)*6)
        var at=first
        while(at<samples){
            check()
            val n=minOf(block.toLong(),samples-at).toInt()
            mixed.fill(0.0);vocal?.fill(0.0)
            for(item in placements){
                val from=maxOf(item.first,at);val stop=minOf(item.until,at+n)
                if(from>=stop)continue
                check()
                val cue=item.cue;val sound=cue.sound
                val stride=sound.channels*3
                val anchor=(from-item.first)*sound.rate/rate
                val last=minOf((stop-1-item.first)*sound.rate/rate+1,(cue.end-cue.start-1).toLong())
                require(anchor in 0..last&&sound.rate<=rate)
                val count=(last-anchor+1).toInt()
                val source=files.getValue(sound)
                RandomAccessFile(source,"r").use{reader->
                    require(reader.length()==sound.bytes)
                    reader.seek(44L+(cue.start+anchor)*stride)
                    reader.readFully(raw,0,count*stride)
                }
                for(index in from until stop){
                    val tick=(index-item.first)*sound.rate
                    val base=(tick/rate-anchor).toInt()
                    require(base in 0 until count)
                    val residual=(tick%rate).toDouble()/rate
                    val gain=cue.gain*item.envelope(index)
                    val destination=if(vocal!=null&&sound.profile=="E06")vocal else mixed
                    repeat(2){channel->
                        val lane=minOf(channel,sound.channels-1)*3
                        val left=sample(raw,base*stride+lane)
                        val right=sample(raw,minOf(base+1,count-1)*stride+lane)
                        destination[(index-at).toInt()*2+channel]+=(left+(right-left)*residual)*gain
                    }
                }
            }
            if(vocal!=null&&follower!=null)repeat(n){i->
                val gain=follower.accompaniment(vocal[i*2],vocal[i*2+1])
                mixed[i*2]=mixed[i*2]*gain+vocal[i*2]
                mixed[i*2+1]=mixed[i*2+1]*gain+vocal[i*2+1]
            }
            if(vocal!=null&&spectral!=null)repeat(n){i->
                spectral.mix(mixed[i*2],mixed[i*2+1],vocal[i*2],vocal[i*2+1])
                mixed[i*2]=spectral.left;mixed[i*2+1]=spectral.right
            }
            if(survey!=null){
                repeat(n*2){survey.sample(mixed[it])}
                at+=n;continue
            }
            pcm.clear()
            repeat(n*2){index->
                val level=if(masterGain==1.0)mixed[index]else mixed[index]*masterGain
                require(level in -1.0..1.0){"The mix clips at sample ${at+index/2}. Lower the gain of overlapping cues."}
                if(bits==16)pcm.putShort((level*32768).roundToInt().coerceIn(-32768,32767).toShort())
                else{
                    val v=(level*8388608).roundToInt().coerceIn(-8388608,8388607)
                    pcm.put(v.toByte());pcm.put((v shr 8).toByte());pcm.put((v shr 16).toByte())
                }
            }
            hash.update(pcm.array(),0,pcm.position())
            sink(pcm.array(),pcm.position())
            at+=n
        }
        return NexusCorpusProtocol.hex(hash.digest())
    }
}
