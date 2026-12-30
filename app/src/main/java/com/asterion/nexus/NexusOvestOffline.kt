package com.asterion.nexus

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import android.util.AtomicFile
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStreamWriter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Arrays
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Standalone offline OVEST speech source. This does not use a microphone,
 * network recognizer, owner preferences or E08: only authenticated selected
 * original-main audio, its observed presentation clock and the pinned
 * local multilingual ASR model. Generated dialogue is never an ownership
 * or personal-rating observation.
 */
internal object NexusOvestOffline {
    const val MODEL_ID = "whisper-small-int8/36050c46d777d46dc4b5f43f6d90574fc38f8732"
    const val NO_AUDIO_ID = "ovest/no-audio-track-verified/1"
    private const val ASSETS = "ovest-models/whisper-small-int8"
    private const val RATE = 16000
    private const val WINDOW = 480000
    private val artifacts = linkedMapOf(
        "encoder.onnx" to (92326160L to "a43a83f3c5361cd591cfa7c36f14b43cf7cb22f47a415cc14a8d557be800fa92"),
        "decoder.onnx" to (156750845L to "ec07c3cbb64172c39791e26ee870a65ac22b458c36722bfe2776b3dbf741e0c9"),
        "config.json" to (2227L to "457854d452f17661e197d74aee12b8e74fb75ba30ebfaa7426d0d61ea1e08a18"),
        "generation_config.json" to (3893L to "f538b28220c6a6d6f1af1458d4141cacb4ef4963df3de98a19490440c412ddf0"),
        "preprocessor_config.json" to (339L to "a6a76d28c93edb273669eb9e0b0636a2bddbb1272c3261e47b7ca6dfdbac1b8d"),
        "tokenizer.json" to (2480466L to "27fc476bfe7f17299480be2273fc0608e4d5a99aba2ab5dec5374b4482d1a566")
    )
    data class Result(val modelIdentity:String,val sourceSha:String,val trackIndex:Int,val durationUs:Long,
                      val cueCount:Int,val sha256:String,val bytes:Long,val modelWindows:Int=0)
    private fun active(stop:()->Boolean) {
        if (stop() || Thread.currentThread().isInterrupted) throw InterruptedIOException("Offline subtitle generation paused")
    }
    private fun digest(file:File,stop:()->Boolean):String {
        val md=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val block=ByteArray(131072)
            while(true){active(stop);val n=input.read(block);if(n<0)break;require(n>0);md.update(block,0,n)}
        }
        return md.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    private fun exact(file:File,bytes:Long,sha:String,stop:()->Boolean)=
        file.isFile&&file.length()==bytes&&digest(file,stop)==sha

    @Synchronized private fun modelDirectory(c:Context,stop:()->Boolean):File {
        val dir=File(c.noBackupFilesDir,"ovest-models/36050c46d777d46dc4b5f43f6d90574fc38f8732").canonicalFile
        check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        for((name,pin) in artifacts){
            active(stop)
            val (length,sha)=pin
            val target=File(dir,name)
            if(exact(target,length,sha,stop))continue
            val temporary=File.createTempFile("verified-",null,dir)
            try{
                val source=try{c.assets.open("$ASSETS/$name")}catch(e:IOException){
                    throw IOException("Required local OVEST model is not packaged: $name",e)
                }
                source.use{input->temporary.outputStream().use{output->
                    val block=ByteArray(131072);var copied=0L
                    while(true){
                        active(stop);val n=input.read(block);if(n<0)break
                        require(n>0&&copied+n<=length){"OVEST artifact extent differs"}
                        if(NexusPhoneBudget.spendable(dir)<n)throw IOException("Waiting for private OVEST model storage")
                        output.write(block,0,n);copied+=n
                    }
                    require(copied==length);output.fd.sync()
                }}
                check(exact(temporary,length,sha,stop)){"OVEST artifact digest differs: $name"}
                active(stop)
                check(temporary.renameTo(target)){"Cannot retain verified OVEST model"}
            }finally{temporary.delete()}
        }
        return dir
    }

    /** Source time is established by the actual episode packet/clock witness. */
    private fun samplesFor(durationUs:Long):Long{
        require(durationUs>0)
        return Math.addExact(Math.multiplyExact(durationUs/1_000_000L,RATE.toLong()),
            ((durationUs%1_000_000L)*RATE+999_999L)/1_000_000L)
    }
    private fun millis(sample:Long):Long{
        require(sample>=0)
        return Math.addExact(Math.multiplyExact(sample/RATE,1000L),(sample%RATE)*1000L/RATE)
    }
    private fun srtTime(ms:Long):String=String.format(Locale.ROOT,"%02d:%02d:%02d,%03d",
        ms/3_600_000L,(ms/60_000L)%60,(ms/1000L)%60,ms%1000L)

    /** At most one model aperture; unconsumed tail retained, never silently skipped. */
    private class Transcript(private val engine:NexusWhisperOfflineEngine,private val writer:BufferedWriter,
                             private val stop:()->Boolean){
        private val buffer=FloatArray(WINDOW)
        private var size=0
        private var base=0L
        private var lastEnd=0L
        var cueCount=0;private set
        var windows=0;private set
        fun sample(value:Float){
            require(value.isFinite())
            buffer[size++]=value.coerceIn(-1f,1f)
            if(size==WINDOW)advance()
        }
        fun silence(count:Long){
            var remaining=count
            require(remaining>=0)
            while(remaining>0){
                active(stop)
                val n=min(remaining,(WINDOW-size).toLong()).toInt()
                Arrays.fill(buffer,size,size+n,0f)
                size+=n;remaining-=n
                if(size==WINDOW)advance()
            }
        }
        private fun advance(){
            active(stop);check(size>0)
            if((0 until size).all{buffer[it]==0f}){
                base=Math.addExact(base,size.toLong());size=0;return // independently observed exact silent samples
            }
            val decoded=engine.recognize(buffer.copyOf(size),stop)
            windows=Math.addExact(windows,1)
            val consumed=decoded.consumedSamples
            require(consumed in 1..size&&decoded.confidence.isFinite()){"Incomplete OVEST source clock"}
            require(decoded.cues.isNotEmpty()||decoded.noSpeech){"No supported speech/no-speech result"}
            var previous=0
            for(cue in decoded.cues){
                active(stop)
                require(cue.fromSample>=previous&&cue.untilSample>cue.fromSample&&cue.untilSample<=consumed&&cue.confidence.isFinite())
                val from=millis(Math.addExact(base,cue.fromSample.toLong()))
                val end=millis(Math.addExact(base,cue.untilSample.toLong()))
                val text=cue.text.trim().replace("\r\n","\n")
                require(from>=lastEnd&&end>from&&text.isNotBlank()&&text.none{Character.isISOControl(it)&&it!='\n'&&it!='\t'}){"Invalid observed OVEST cue"}
                // A plain SRT sidecar must not interpret recognized literal
                // angle-bracket fragments as author-provided subtitle markup.
                require('<' !in text&&'>' !in text&&text.lines().none{it.isBlank()}){"Unqualified literal subtitle markup"}
                cueCount=Math.addExact(cueCount,1)
                writer.write(cueCount.toString());writer.newLine()
                writer.write(srtTime(from)+" --> "+srtTime(end));writer.newLine()
                writer.write(text);writer.newLine();writer.newLine()
                lastEnd=end;previous=cue.untilSample
            }
            base=Math.addExact(base,consumed.toLong())
            if(consumed<size)System.arraycopy(buffer,consumed,buffer,0,size-consumed)
            size-=consumed
        }
        fun finish(){while(size>0)advance()}
    }

    /** Interpolate within the actual adjacent decoded PCM samples. Real clock
     * gaps become zero samples; never infer dialogue from an absent stream. */
    private class PcmClock(private val total:Long,private val origin:Long,private val transcript:Transcript){
        var next=0L;private set
        private var priorPosition=Double.NaN
        private var priorValue=0f
        private var lastStep=1.0
        private var decodedFrames=0L
        private fun fill(before:Long){
            val limit=min(total,max(next,before))
            transcript.silence(limit-next);next=limit
        }
        private fun emit(value:Float){
            if(next<total){transcript.sample(value);next++}
        }
        fun offer(pts:Long,rate:Int,channels:Int,encoding:Int,buffer:ByteBuffer){
            require(rate>0&&channels>0)
            val stride=when(encoding){
                AudioFormat.ENCODING_PCM_16BIT->2
                AudioFormat.ENCODING_PCM_FLOAT->4
                else->throw IOException("Unsupported decoded main-audio PCM representation")
            }
            val frameBytes=Math.multiplyExact(channels,stride)
            require(buffer.remaining()%frameBytes==0){"Incomplete decoded PCM frame"}
            val count=buffer.remaining()/frameBytes
            decodedFrames=Math.addExact(decodedFrames,count.toLong())
            val step=RATE.toDouble()/rate
            val start=(pts.toDouble()-origin.toDouble())*RATE/1_000_000.0
            require(start.isFinite())
            for(i in 0 until count){
                var sum=0.0
                repeat(channels){
                    val v=if(stride==2)buffer.short.toDouble()/32768.0 else buffer.float.toDouble()
                    require(v.isFinite());sum+=v.coerceIn(-1.0,1.0)
                }
                val value=(sum/channels).toFloat()
                val position=start+i*step
                require(position<=total+max(2.0,step*2)){"Decoded main audio extends beyond verified source clock"}
                if(priorPosition.isNaN()){
                    fill(ceil(position).toLong())
                }else if(position<priorPosition-0.1){
                    throw IOException("Non-monotonic decoded main-audio clock")
                }else if(position>priorPosition+max(1.5,2.5*max(step,lastStep))){
                    // Actual discontinuity in timestamp evidence.
                    fill(ceil(position).toLong())
                }else if(position>priorPosition){
                    while(next<total&&next.toDouble()<=position+1e-8){
                        val f=((next-priorPosition)/(position-priorPosition)).coerceIn(0.0,1.0)
                        emit((priorValue+(value-priorValue)*f).toFloat())
                    }
                }
                if(next<total&&abs(next-position)<1e-8)emit(value)
                if(priorPosition.isNaN()||position>priorPosition){priorPosition=position;priorValue=value;lastStep=step}
            }
        }
        fun finish(lastPacketPts:Long){
            require(decodedFrames>0&&!priorPosition.isNaN()){"Selected audio decoder returned no actual PCM"}
            val lastPacketPosition=(lastPacketPts.toDouble()-origin.toDouble())*RATE/1_000_000.0
            require(priorPosition+lastStep+RATE/20.0>=lastPacketPosition){"Decoded main-audio stream did not reach its last input timestamp"}
            if(!priorPosition.isNaN()){
                val end=min(total,ceil(priorPosition+lastStep).toLong())
                while(next<end)emit(priorValue)
            }
            transcript.finish()
        }
    }

    private fun decode(source:File,track:Int,clock:PcmClock,stop:()->Boolean){
        val extractor=MediaExtractor()
        var codec:MediaCodec?=null
        try{
            extractor.setDataSource(source.absolutePath)
            require(track in 0 until extractor.trackCount){"Selected original main audio is missing"}
            val format=extractor.getTrackFormat(track)
            val mime=format.getString(MediaFormat.KEY_MIME).orEmpty()
            require(mime.startsWith("audio/")){"Selected source track is not audio"}
            extractor.selectTrack(track)
            val decoder=MediaCodec.createDecoderByType(mime);codec=decoder
            decoder.configure(format,null,null,0);decoder.start()
            var inputEnded=false;var outputEnded=false
            var outputFormat:MediaFormat?=null
            var lastPts=0L
            var lastActivity=SystemClock.elapsedRealtime()
            val info=MediaCodec.BufferInfo()
            while(!outputEnded){
                active(stop)
                var progressed=false
                if(!inputEnded){
                    val index=decoder.dequeueInputBuffer(10_000)
                    if(index>=0){
                        val input=checkNotNull(decoder.getInputBuffer(index));input.clear()
                        val size=extractor.readSampleData(input,0)
                        if(size<0){decoder.queueInputBuffer(index,0,0,lastPts,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputEnded=true}
                        else{
                            val pts=extractor.sampleTime
                            require(pts!=-1L){"Main audio has unresolved packet timestamps"}
                            decoder.queueInputBuffer(index,0,size,pts,0);lastPts=pts;extractor.advance()
                        }
                        progressed=true
                    }
                }
                val index=decoder.dequeueOutputBuffer(info,10_000)
                when{
                    index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED->{outputFormat=decoder.outputFormat;progressed=true}
                    index>=0->{
                        try{
                            if(info.size>0&&(info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                                val pcm=checkNotNull(decoder.getOutputBuffer(index)).duplicate().order(ByteOrder.LITTLE_ENDIAN)
                                require(info.offset>=0&&info.size>=0&&info.offset.toLong()+info.size<=pcm.capacity())
                                pcm.position(info.offset);pcm.limit(info.offset+info.size)
                                val f=outputFormat?:decoder.outputFormat
                                val rate=f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                val channels=f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                val encoding=if(f.containsKey(MediaFormat.KEY_PCM_ENCODING))f.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                                // Copy only one codec buffer so recognition
                                // never retains a media decoder-owned buffer.
                                val copy=ByteBuffer.allocate(info.size).order(ByteOrder.LITTLE_ENDIAN);copy.put(pcm);copy.flip()
                                val pts=info.presentationTimeUs
                                decoder.releaseOutputBuffer(index,false)
                                clock.offer(pts,rate,channels,encoding,copy)
                            }else decoder.releaseOutputBuffer(index,false)
                            outputEnded=(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0
                            progressed=true
                        }catch(e:Throwable){throw e}
                    }
                }
                if(progressed)lastActivity=SystemClock.elapsedRealtime()
                else if(SystemClock.elapsedRealtime()-lastActivity>30_000L)throw IOException("Main-audio decoder temporarily stopped progressing")
            }
            require(inputEnded){"Main audio ended before complete original packet input"}
            clock.finish(lastPts)
        }finally{
            codec?.let{runCatching{it.stop()};runCatching{it.release()}}
            extractor.release()
        }
    }

    fun generate(c:Context,source:File,expectedSha:String,mainAudioTrack:Int,sourceOriginUs:Long,
                 sourceDurationUs:Long,destination:File,stop:()->Boolean):Result {
        require(expectedSha.matches(Regex("[0-9a-f]{64}"))&&source.isFile&&source.canonicalFile!=destination.canonicalFile)
        require(destination.parentFile?.isDirectory==true)
        val length=source.length();val modified=source.lastModified()
        require(digest(source,stop)==expectedSha){"OVEST selected original changed"}
        val total=samplesFor(sourceDurationUs)
        val atomic=AtomicFile(destination)
        val raw=atomic.startWrite()
        var cues=0;var modelWindows=0;var identity=MODEL_ID
        try{
            val writer=OutputStreamWriter(raw,Charsets.UTF_8).buffered()
            if(mainAudioTrack<0){
                require(mainAudioTrack==-1)
                val ex=MediaExtractor()
                try{
                    ex.setDataSource(source.absolutePath)
                    require((0 until ex.trackCount).none{ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true}){"Original main audio was not resolved"}
                }finally{ex.release()}
                identity=NO_AUDIO_ID
            }else{
                NexusWhisperOfflineEngine.open(modelDirectory(c,stop),stop).use{engine->
                    val transcript=Transcript(engine,writer,stop)
                    decode(source,mainAudioTrack,PcmClock(total,sourceOriginUs,transcript),stop)
                    cues=transcript.cueCount;modelWindows=transcript.windows
                }
            }
            writer.flush()
            active(stop)
            require(source.length()==length&&source.lastModified()==modified){"OVEST original changed during decoding"}
            atomic.finishWrite(raw)
        }catch(e:Throwable){atomic.failWrite(raw);throw e}
        return Result(identity,expectedSha,mainAudioTrack,sourceDurationUs,cues,digest(destination,stop),destination.length(),modelWindows)
    }
}
