package com.asterion.nexus

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.OpenableColumns
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject
import kotlin.math.roundToInt

/** Explicitly selected, existing audio only. Preserve the original and
 * adapt its actual decoded samples to the timed-movie PCM container. No
 * synthesis, external retrieval, voice impersonation or invented intervals. */
internal object NexusAnimationOriginalAudio {
    private val p=NexusCorpusProtocol
    const val PROFILE="OriginalAudio"
    val producer get()=p.digest("nexus.animation.original-audio/1")
    private fun root(c:Context)=NexusAnimationTakes.directory(c.noBackupFilesDir.canonicalFile,"e04-original-audio")
    private fun directory(c:Context,sha:String)=NexusAnimationTakes.directory(root(c),sha).also{require(p.sha.matches(sha))}
    private fun identity(sha:String)=UUID.nameUUIDFromBytes(p.utf8("e04-original-audio/$sha")).toString()
    private fun digest(file:File,signal:CancellationSignal):String{
        val hash=MessageDigest.getInstance("SHA-256");file.inputStream().use{input->val bytes=ByteArray(131072);while(true){signal.throwIfCanceled();val n=input.read(bytes);if(n<0)break;require(n>0);hash.update(bytes,0,n)}};return p.hex(hash.digest())
    }
    private data class Pcm(val rate:Int,val channels:Int,val samples:Int)
    private fun checkFormat(rate:Int,channels:Int,acoustic:Boolean=false){require(if(acoustic)rate in 8000..192000&&channels in 1..64 else rate in 8000..65535&&channels in 1..2){if(acoustic)"The actual PCM clock or channel layout is unsupported by acoustic observation" else "This audio layout cannot be preserved in the current mono/stereo movie track"}}
    internal fun append24(out:RandomAccessFile,data:ByteBuffer,encoding:Int,channels:Int,check:()->Unit):Int{
        val bytes=when(encoding){8->1;16->2;24->3;32,132->4;else->error("Unsupported actual decoded PCM format")}
        require(data.remaining()%(channels*bytes)==0);val frames=data.remaining()/(channels*bytes)
        val block=ByteArray(3*channels*minOf(4096,frames));var done=0
        while(done<frames){check();val n=minOf(4096,frames-done)
            for(i in 0 until n*channels){val value=when(encoding){
                8->((data.get().toInt() and 255)-128) shl 16
                16->data.short.toInt() shl 8
                24->(data.get().toInt() and 255) or ((data.get().toInt() and 255) shl 8) or (data.get().toInt() shl 16)
                32->data.int shr 8
                else->{val f=data.float;require(f.isFinite()&&f in -1f..1f){"Source floating PCM is outside the actual movie PCM range"};(f*8388608.0).roundToInt().coerceIn(-8388608,8388607)}
            };val at=3*i;block[at]=value.toByte();block[at+1]=(value shr 8).toByte();block[at+2]=(value shr 16).toByte()}
            require(out.filePointer+n.toLong()*channels*3<=0xffff_ffffL+8L){"The actual PCM exceeds a word-aligned RIFF track"};out.write(block,0,n*channels*3);done+=n
        };return frames
    }
    private fun wave(source:File,out:RandomAccessFile,signal:CancellationSignal,acoustic:Boolean=false):Pcm?=RandomAccessFile(source,"r").use{input->
        if(input.length()<12)return null
        fun tag()=String(ByteArray(4).also(input::readFully),Charsets.US_ASCII)
        fun u16()=java.lang.Short.toUnsignedInt(java.lang.Short.reverseBytes(input.readShort()))
        fun u32()=Integer.toUnsignedLong(Integer.reverseBytes(input.readInt()))
        if(tag()!="RIFF")return null;val limit=u32()+8;require(limit in 12..input.length()&&tag()=="WAVE")
        var rate=0;var channels=0;var encoding=0;var dataOffset=-1L;var dataBytes=0L
        while(input.filePointer<limit){signal.throwIfCanceled();require(limit-input.filePointer>=8);val kind=tag();val size=u32();val begin=input.filePointer;val end=Math.addExact(begin,size);require(end<=limit)
            if(kind=="fmt "){
                require(rate==0&&size>=16);var format=u16();channels=u16();rate=Math.toIntExact(u32());checkFormat(rate,channels,acoustic);val byteRate=u32();val align=u16();val bits=u16()
                if(format==0xfffe){
                    if(size<40||u16()<22||u16()!=bits)return null
                    u32();val subtype=u32();val guid=ByteArray(12).also(input::readFully)
                    if(!guid.contentEquals(byteArrayOf(0,0,16,0,-128,0,0,-86,0,56,-101,113)))return null
                    format=subtype.toInt()
                }
                if(format!=1&&format!=3)return null // use actual platform decoder for compressed WAV
                require(bits in listOf(8,16,24,32)&&align==channels*bits/8&&byteRate==rate.toLong()*align)
                encoding=if(format==1)bits else{require(bits==32);132}
            }else if(kind=="data"){require(dataOffset<0);dataOffset=begin;dataBytes=size}
            val next=end+(size and 1L);require(next<=limit);input.seek(next)
        }
        require(rate>0&&dataOffset>=0&&dataBytes>0);val width=if(encoding==132)4 else encoding/8;val frameBytes=width*channels;require(dataBytes%frameBytes==0L)
        input.seek(dataOffset);var count=0L;val block=ByteArray(4096*frameBytes)
        while(count<dataBytes/frameBytes){signal.throwIfCanceled();val n=minOf(4096L,dataBytes/frameBytes-count).toInt();input.readFully(block,0,n*frameBytes)
            require(NexusPhoneBudget.spendable(checkNotNull(source.parentFile))>n.toLong()*channels*3);count+=append24(out,ByteBuffer.wrap(block,0,n*frameBytes).order(ByteOrder.LITTLE_ENDIAN),encoding,channels,signal::throwIfCanceled)}
        Pcm(rate,channels,Math.toIntExact(count))
    }
    private fun decode(source:File,out:RandomAccessFile,signal:CancellationSignal,acoustic:Boolean=false):Pcm{
        val extractor=MediaExtractor();var decoder:MediaCodec?=null
        try{
            extractor.setDataSource(source.path);val track=(0 until extractor.trackCount).firstOrNull{extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true}?:error("No actual audio track is available")
            val input=extractor.getTrackFormat(track);val mime=checkNotNull(input.getString(MediaFormat.KEY_MIME));extractor.selectTrack(track)
            val codec=MediaCodec.createDecoderByType(mime);decoder=codec;codec.configure(input,null,null,0);codec.start()
            var inEnd=false;var outEnd=false;var rate=0;var channels=0;var encoding=0;var samples=0L;var origin:Long?=null
            var progress=SystemClock.elapsedRealtime();val info=MediaCodec.BufferInfo()
            fun format(f:MediaFormat){val r=f.getInteger(MediaFormat.KEY_SAMPLE_RATE);val c=f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);checkFormat(r,c,acoustic)
                val actual=if(f.containsKey(MediaFormat.KEY_PCM_ENCODING))f.getInteger(MediaFormat.KEY_PCM_ENCODING)else AudioFormat.ENCODING_PCM_16BIT
                val bits=when(actual){AudioFormat.ENCODING_PCM_8BIT->8;AudioFormat.ENCODING_PCM_16BIT->16;AudioFormat.ENCODING_PCM_24BIT_PACKED->24;AudioFormat.ENCODING_PCM_32BIT->32;AudioFormat.ENCODING_PCM_FLOAT->132;else->error("Actual platform PCM format unavailable")}
                require(rate==0||rate==r&&channels==c&&encoding==bits){"Source audio layout changed during decoding"};rate=r;channels=c;encoding=bits}
            while(!outEnd){signal.throwIfCanceled();if(SystemClock.elapsedRealtime()-progress>15000)error("The actual audio decoder stopped progressing")
                if(!inEnd){val slot=codec.dequeueInputBuffer(1000);if(slot>=0){val b=checkNotNull(codec.getInputBuffer(slot));b.clear();val pts=extractor.sampleTime
                    if(pts<0){codec.queueInputBuffer(slot,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inEnd=true}else{
                        require(extractor.sampleFlags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0)
                        val n=extractor.readSampleData(b,0);require(n>0&&n<=b.capacity());codec.queueInputBuffer(slot,0,n,pts,0);extractor.advance()};progress=SystemClock.elapsedRealtime()}}
                val slot=codec.dequeueOutputBuffer(info,1000);if(slot==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){format(codec.outputFormat);progress=SystemClock.elapsedRealtime()}
                else if(slot>=0){try{if(info.size>0&&info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0){if(rate==0)format(codec.outputFormat)
                    val b=checkNotNull(codec.getOutputBuffer(slot));require(info.offset>=0&&info.offset.toLong()+info.size<=b.capacity());b.position(info.offset);b.limit(info.offset+info.size)
                    val start=origin?:info.presentationTimeUs.also{origin=it};val time=info.presentationTimeUs-start
                    // This PCM track has an exact contiguous sample clock.
                    // Do not fill missing source audio or pretend a jump was
                    // real samples; discontinuous originals remain intact.
                    require(kotlin.math.abs(time-samples*1_000_000L/rate)<=maxOf(2L,3_000_000L/rate)){"The original audio has a discontinuous sample clock"}
                    require(NexusPhoneBudget.spendable(checkNotNull(source.parentFile))>info.size.toLong()*3)
                    samples+=append24(out,b.slice().order(ByteOrder.LITTLE_ENDIAN),encoding,channels,signal::throwIfCanceled)
                };outEnd=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0}finally{codec.releaseOutputBuffer(slot,false)};progress=SystemClock.elapsedRealtime()}
            }
            require(samples>0);return Pcm(rate,channels,Math.toIntExact(samples))
        }finally{try{decoder?.release()}finally{extractor.release()}}
    }
    /** Reuse the already implemented original-audio decoder for other
     * media workspaces. This is a private conversion of actual samples,
     * never an E04 result or a generated Sound edition. */
    internal fun convertExistingToWav(source:File,target:File,signal:CancellationSignal):String=convertExistingToWav(source,target,signal,false)
    internal fun convertExistingToWav(source:File,target:File,signal:CancellationSignal,acoustic:Boolean):String{
        require(source.canonicalFile!=target.canonicalFile&&source.isFile&&target.isFile&&target.length()==0L)
        RandomAccessFile(target,"rw").use{out->
            out.seek(44)
            val pcm=wave(source,out,signal,acoustic)?:decode(source,out,signal,acoustic)
            NexusSoundWaveContainer.finalizePcm(out,pcm.samples.toLong(),pcm.channels,
                NexusArrangement.header(pcm.samples,pcm.rate,pcm.channels),signal::throwIfCanceled)
        }
        return digest(target,signal)
    }
    fun capture(c:Context,uri:Uri,signal:CancellationSignal):E04Sound=NexusPhoneBudget.exclusive(c,signal){
        val label=runCatching{c.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{r->if(r.moveToFirst())r.getString(0)else null}}.getOrNull()?.take(200)?:"Original audio"
        val base=root(c)
        val temp=File.createTempFile("e04-audio-",".source",base).canonicalFile
        try{
            val hash=MessageDigest.getInstance("SHA-256");var bytes=0L
            checkNotNull(c.contentResolver.openInputStream(uri)).use{input->temp.outputStream().use{output->val block=ByteArray(131072);while(true){signal.throwIfCanceled();val n=input.read(block);if(n<0)break;require(n>0&&NexusPhoneBudget.spendable(base)>n);output.write(block,0,n);hash.update(block,0,n);bytes+=n};output.fd.sync()}}
            require(bytes>0);val sha=p.hex(hash.digest());val dir=directory(c,sha);val source=File(dir,"original.source")
            val receipt=File(dir,"receipt.json");if(receipt.isFile){val prior=E04Sound.read(JSONObject(receipt.readText()).getJSONObject("sound"));reopen(c,prior,signal);return@exclusive prior}
            NexusAnimationTakes.publishStage(temp,source){require(source.length()==bytes&&digest(source,signal)==sha)}
            val stage=File.createTempFile("audio-",".wav",dir);try{
                val pcm=RandomAccessFile(stage,"rw").use{out->out.seek(44);val decoded=wave(source,out,signal)?:decode(source,out,signal)
                    NexusSoundWaveContainer.finalizePcm(out,decoded.samples.toLong(),decoded.channels,NexusArrangement.header(decoded.samples,decoded.rate,decoded.channels),signal::throwIfCanceled);decoded}
                val dataSha=digest(stage,signal);val id=identity(sha);val sound=E04Sound(PROFILE,id,"output-0.wav",dataSha,stage.length(),id,sha,producer,pcm.rate,pcm.channels,pcm.samples,label)
                val output=File(dir,sound.file);NexusAnimationTakes.publishStage(stage,output){require(output.length()==sound.bytes&&digest(output,signal)==sound.sha)}
                val proof=JSONObject().put("schema","nexus.e04-original-audio/1").put("sourceSha256",sha).put("sourceBytes",bytes).put("sound",sound.json())
                proof.put("receipt",p.digest(proof));NexusAnimationTakes.write(receipt,p.utf8(proof.toString()));reopen(c,sound,signal);sound
            }finally{stage.delete()}
        }finally{temp.delete()}
    }
    fun reopen(c:Context,sound:E04Sound,signal:CancellationSignal):File{
        require(sound.profile==PROFILE&&sound.result==identity(sound.revision)&&sound.namespace==sound.result&&sound.producer==producer)
        val dir=directory(c,sound.revision);val source=File(dir,"original.source");val receipt=File(dir,"receipt.json");require(receipt.isFile&&receipt.canonicalFile==receipt)
        val row=JSONObject(receipt.readText());val proof=row.remove("receipt");require(proof==p.digest(row)&&row.getString("schema")=="nexus.e04-original-audio/1"&&row.getString("sourceSha256")==sound.revision&&E04Sound.read(row.getJSONObject("sound"))==sound)
        require(source.isFile&&source.canonicalFile==source&&source.length()==row.getLong("sourceBytes")&&digest(source,signal)==sound.revision)
        val out=File(dir,sound.file);require(out.isFile&&out.canonicalFile==out&&out.length()==sound.bytes&&digest(out,signal)==sound.sha)
        RandomAccessFile(out,"r").use{file->NexusSoundWaveContainer.verify(file,sound.samples.toLong(),sound.channels,NexusSoundWaveContainer.pad(sound.samples.toLong(),sound.channels).takeIf{it>0},NexusArrangement.header(sound.samples,sound.rate,sound.channels))};return out
    }
}
