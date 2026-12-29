package com.asterion.nexus

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.json.JSONObject

/**
 * Exact lossless recording equivalence, not an acoustic similarity score.
 * Work only on already verified private originals. Decode into bounded
 * transient native buffers and retain checksums/counts only; no waveform,
 * recording, melody, stems or synthesized output is written anywhere.
 * Unsupported containers, ambiguous precision and incomplete decoders hold.
 */
internal object NexusFlacEditionEvidence {
    private fun active(stop:()->Boolean){
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Lossless edition proof paused")
    }
    private fun digest(name:String="SHA-256")=MessageDigest.getInstance(name)
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it.toInt() and 255)}
    private data class Header(val rate:Int,val channels:Int,val bits:Int,val frames:Long,
                              val contentMd5:String,val metadata:String,val audioOffset:Long,val encoderOnlyMetadata:Boolean){
        val durationUs get()=Math.multiplyExact(frames,1_000_000L)/rate
        val frameBytes get()=channels*(bits/8)
        fun sameMeaning(other:Header)=rate==other.rate&&channels==other.channels&&bits==other.bits&&
            frames==other.frames&&contentMd5==other.contentMd5&&metadata==other.metadata
    }
    data class Proof(val pcmSha256:String,val pcmMd5:String,val frames:Long,val rate:Int,val channels:Int,
                     val bits:Int,val metadataSha256:String,val priorBytes:Long,val nextBytes:Long,
                     val priorContainer:String="flac"){
        val durationUs get()=Math.multiplyExact(frames,1_000_000L)/rate
        fun json()=JSONObject().put("schema",if(priorContainer=="wav")"nexus.wav-flac-exact-lossless-equivalence/1" else "nexus.flac-exact-lossless-equivalence/1")
            .put("pcmSha256",pcmSha256).put("pcmMd5",pcmMd5).put("frames",frames)
            .put("sampleRate",rate).put("channels",channels).put("bits",bits)
            .put("metadataSha256",metadataSha256).put("priorBytes",priorBytes).put("nextBytes",nextBytes).put("priorContainer",priorContainer)
    }

    /** FLAC byte-level metadata: compare every meaningful block verbatim.
     * Only all-zero padding and STREAMINFO compression/block bookkeeping may
     * differ; stream duration, physical precision and native PCM digest must
     * match. Seek tables, comments, images, cue sheets and application data
     * are not silently dropped or guessed equivalent. */
    private fun header(file:File,stop:()->Boolean):Header {
        val metadata=digest();val buffer=ByteArray(128*1024)
        return RandomAccessFile(file,"r").use{input->
            require(input.readInt()==0x664c6143){"Native FLAC required"}
            var stream:ByteArray?=null
            var last=false
            var encoderOnlyMetadata=true
            var commentSeen=false
            while(!last){
                active(stop)
                val code=input.readUnsignedByte()
                last=(code and 128)!=0
                val type=code and 127
                require(type!=127)
                val length=(input.readUnsignedByte() shl 16) or (input.readUnsignedByte() shl 8) or input.readUnsignedByte()
                require(length.toLong()<=input.length()-input.filePointer)
                if(stream==null)require(type==0&&length==34)
                if(type==0){
                    require(stream==null&&length==34)
                    stream=ByteArray(length).also{input.readFully(it)}
                }else{
                    // Cross-container admission only: FLAC padding/codec
                    // seek index and an empty encoder-vendor comment are
                    // not authored recording metadata. Everything else
                    // remains meaningful and disqualifies this narrow route.
                    if(type==4){
                        val start=input.filePointer
                        val safe=if(commentSeen||length<8)false else{
                            val vendor=Integer.toUnsignedLong(Integer.reverseBytes(input.readInt()))
                            if(vendor>length-8L||vendor+8L!=length.toLong())false
                            else{input.seek(start+4+vendor);input.readInt()==0}
                        }
                        input.seek(start);commentSeen=true
                        if(!safe)encoderOnlyMetadata=false
                    }else if(type==3){
                        // This path has not independently validated every
                        // seek point against decoded packet boundaries. A
                        // nonempty index may alter seeking behaviour; retain
                        // both originals rather than silently accepting it.
                        if(length!=0)encoderOnlyMetadata=false
                    }else if(type!=1)encoderOnlyMetadata=false
                    if(type!=1){
                        metadata.update(type.toByte());metadata.update(ByteBuffer.allocate(4).putInt(length).array())
                    }
                    var remaining=length
                    while(remaining>0){
                        active(stop);val n=minOf(remaining,buffer.size);input.readFully(buffer,0,n)
                        if(type==1)require((0 until n).all{buffer[it]==0.toByte()}){"Nonzero FLAC padding"}
                        else metadata.update(buffer,0,n)
                        remaining-=n
                    }
                }
            }
            val info=checkNotNull(stream)
            val layout=ByteBuffer.wrap(info)
            val minBlock=layout.short.toInt() and 65535
            val maxBlock=layout.short.toInt() and 65535
            require(minBlock>0&&maxBlock>=minBlock)
            val packed=ByteBuffer.wrap(info,10,8).long
            val rate=(packed ushr 44).toInt()
            val channels=((packed ushr 41) and 7L).toInt()+1
            val bits=((packed ushr 36) and 31L).toInt()+1
            val frames=packed and 0xFFFFFFFFFL
            val declared=hex(info.copyOfRange(18,34))
            require(rate>0&&channels in 1..8&&bits in setOf(16,24)&&frames>0&&
                declared.any{it!='0'}&&input.filePointer<input.length()){"Exact native FLAC stream facts unavailable"}
            Header(rate,channels,bits,frames,declared,hex(metadata.digest()),input.filePointer,encoderOnlyMetadata)
        }
    }

    /** Verify that the platform extractor consumed exactly the authored
     * compressed frames, not a normalized subset or a valid prefix followed
     * by unobserved bytes. Validate native decoder PCM precision, sample
     * counts, channel order, timebase and actual STREAMINFO MD5. */
    private fun decoded(file:File,h:Header,stop:()->Boolean):String {
        require(ByteOrder.nativeOrder()==ByteOrder.LITTLE_ENDIAN){"Native PCM byte order unavailable"}
        val requiredEncoding=if(h.bits==16)AudioFormat.ENCODING_PCM_16BIT else AudioFormat.ENCODING_PCM_24BIT_PACKED
        val extractor=MediaExtractor()
        var decoder:MediaCodec?=null
        try{
            extractor.setDataSource(file.path)
            require(extractor.trackCount==1)
            val format=extractor.getTrackFormat(0)
            require(format.getString(MediaFormat.KEY_MIME)=="audio/flac"&&
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)==h.rate&&
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)==h.channels)
            if(format.containsKey(MediaFormat.KEY_DURATION))
                require(kotlin.math.abs(format.getLong(MediaFormat.KEY_DURATION)-h.durationUs)<=1_000L)
            extractor.selectTrack(0)
            format.setInteger(MediaFormat.KEY_PCM_ENCODING,requiredEncoding)
            val codec=MediaCodec.createDecoderByType("audio/flac");decoder=codec
            codec.configure(format,null,null,0);codec.start()
            return RandomAccessFile(file,"r").use{raw->
                raw.seek(h.audioOffset)
                val compressed=ByteArray(128*1024);val packetBytes=ByteArray(compressed.size)
                val pcm=ByteArray(128*1024)
                val sha=digest();val md5=digest("MD5");val info=MediaCodec.BufferInfo()
                var inputEnded=false;var outputEnded=false;var checkedEncoding=false
                var frames=0L;var lastPts=-1L;var lastProgress=android.os.SystemClock.elapsedRealtime()
                fun progress(){lastProgress=android.os.SystemClock.elapsedRealtime()}
                fun exactFormat(observed:MediaFormat){
                    // Android's omitted PCM encoding is the established
                    // 16-bit decoder default (also used by Nexus's existing
                    // native audio path). This never excuses missing 24-bit
                    // precision: the complete actual STREAMINFO MD5 and
                    // frame extent still have to match independently.
                    val encoding=if(observed.containsKey(MediaFormat.KEY_PCM_ENCODING))
                        observed.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                    require(encoding==requiredEncoding&&
                        observed.getInteger(MediaFormat.KEY_SAMPLE_RATE)==h.rate&&
                        observed.getInteger(MediaFormat.KEY_CHANNEL_COUNT)==h.channels){"Decoder did not expose exact source PCM precision"}
                    checkedEncoding=true
                }
                while(!outputEnded){
                    active(stop)
                    if(!inputEnded){
                        val index=codec.dequeueInputBuffer(10_000L)
                        if(index>=0){
                            val target=checkNotNull(codec.getInputBuffer(index));target.clear()
                            val extent=extractor.sampleSize
                            if(extent<0){
                                require(raw.filePointer==raw.length()){"Unobserved original FLAC payload"}
                                codec.queueInputBuffer(index,0,0,maxOf(0L,lastPts),MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEnded=true
                            }else{
                                require(extent>0L&&extent<=target.capacity()&&extent<=raw.length()-raw.filePointer)
                                val pts=extractor.sampleTime
                                require(pts>=0L&&pts>lastPts)
                                require((extractor.sampleFlags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME))==0)
                                val n=extractor.readSampleData(target,0);require(n.toLong()==extent)
                                val actual=target.duplicate().apply{clear();limit(n)}
                                var left=n
                                while(left>0){
                                    active(stop);val used=minOf(left,compressed.size)
                                    raw.readFully(compressed,0,used);actual.get(packetBytes,0,used)
                                    for(i in 0 until used)require(compressed[i]==packetBytes[i]){"Extractor changed original FLAC packets"}
                                    left-=used
                                }
                                codec.queueInputBuffer(index,0,n,pts,0);lastPts=pts
                                extractor.advance()
                            }
                            progress()
                        }
                    }
                    val out=codec.dequeueOutputBuffer(info,10_000L)
                    when{
                        out==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED->{exactFormat(codec.outputFormat);progress()}
                        out>=0->{
                            try{
                                if(info.size>0){
                                    if(!checkedEncoding)exactFormat(codec.outputFormat)
                                    require((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0&&
                                        info.size%h.frameBytes==0)
                                    val expectedPts=Math.multiplyExact(frames,1_000_000L)/h.rate
                                    require(info.presentationTimeUs>=0&&kotlin.math.abs(info.presentationTimeUs-expectedPts)<=maxOf(2L,3_000_000L/h.rate)){"Noncontiguous native audio timeline"}
                                    frames=Math.addExact(frames,(info.size/h.frameBytes).toLong())
                                    require(frames<=h.frames)
                                    val data=checkNotNull(codec.getOutputBuffer(out)).duplicate()
                                    require(info.offset>=0&&info.size<=data.capacity()-info.offset)
                                    data.position(info.offset);data.limit(info.offset+info.size)
                                    while(data.hasRemaining()){
                                        active(stop);val n=minOf(data.remaining(),pcm.size);data.get(pcm,0,n)
                                        sha.update(pcm,0,n);md5.update(pcm,0,n)
                                    }
                                }
                                outputEnded=(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0
                            }finally{codec.releaseOutputBuffer(out,false)}
                            progress()
                        }
                    }
                    if(android.os.SystemClock.elapsedRealtime()-lastProgress>30_000L)
                        throw java.io.IOException("Native lossless decoder made no progress")
                }
                pcm.fill(0)
                require(inputEnded&&checkedEncoding&&frames==h.frames&&raw.filePointer==raw.length())
                require(hex(md5.digest())==h.contentMd5){"Native decoded samples differ from FLAC STREAMINFO"}
                hex(sha.digest())
            }
        }finally{
            try{decoder?.release()}finally{extractor.release()}
        }
    }

    private data class Wave(val rate:Int,val channels:Int,val bits:Int,val frames:Long,val sha:String,val md5:String)
    /** Restrict cross-container replacement to genuinely undecorated
     * integer PCM RIFF/WAVE. No LIST/INFO, BWF, cue points, channel maps,
     * custom chunks, floating PCM, surround reordering or hidden trailing
     * payload can be discarded. The exact authored sample bytes are hashed,
     * not converted or reproduced. */
    private fun wave(file:File,stop:()->Boolean):Wave=RandomAccessFile(file,"r").use{input->
        fun u16()=(java.lang.Short.reverseBytes(input.readShort()).toInt() and 65535)
        fun u32()=Integer.toUnsignedLong(Integer.reverseBytes(input.readInt()))
        require(input.length()>=44&&input.readInt()==0x52494646)
        require(u32()==input.length()-8L&&input.readInt()==0x57415645){"Complete native RIFF/WAVE required"}
        require(input.readInt()==0x666d7420&&u32()==16L&&u16()==1){"Exact unadorned integer PCM format required"}
        val channels=u16();val rate=u32();val byteRate=u32();val block=u16();val bits=u16()
        require(channels in 1..2&&rate in 1L..Int.MAX_VALUE.toLong()&&bits in setOf(16,24)&&
            block==channels*(bits/8)&&byteRate==rate*block)
        require(input.readInt()==0x64617461){"Additional WAV metadata or ambiguous data layout"}
        val bytes=u32()
        require(bytes>0&&bytes%block==0L&&bytes+(bytes and 1L)==input.length()-input.filePointer)
        val sha=digest();val md5=digest("MD5");val chunk=ByteArray(128*1024)
        var remaining=bytes
        while(remaining>0){
            active(stop)
            val n=minOf(remaining,chunk.size.toLong()).toInt();input.readFully(chunk,0,n)
            sha.update(chunk,0,n);md5.update(chunk,0,n);remaining-=n
        }
        chunk.fill(0)
        if((bytes and 1L)!=0L)require(input.readUnsignedByte()==0)
        require(input.read()==-1)
        Wave(rate.toInt(),channels,bits,bytes/block,hex(sha.digest()),hex(md5.digest()))
    }

    /** Same exact canonical source/member is required by caller. Only a
     * smaller native FLAC with exact mono/stereo PCM byte equivalence and
     * no lost container metadata qualifies. */
    fun waveImprovement(prior:File,next:File,stop:()->Boolean):Proof?{
        if(next.length()<=0L||next.length()>=prior.length())return null
        val before=wave(prior,stop);val after=header(next,stop)
        if(!after.encoderOnlyMetadata||before.rate!=after.rate||before.channels!=after.channels||before.bits!=after.bits||
            before.frames!=after.frames||before.md5!=after.contentMd5)return null
        val actual=decoded(next,after,stop)
        if(actual!=before.sha)return null
        return Proof(actual,before.md5,before.frames,before.rate,before.channels,before.bits,after.metadata,
            prior.length(),next.length(),"wav")
    }
    fun improvement(prior:File,next:File,stop:()->Boolean):Proof?{
        if(next.length()<=0L||next.length()>=prior.length())return null
        val a=header(prior,stop);val b=header(next,stop)
        if(!a.sameMeaning(b))return null
        // Both actual complete decoded representations are required. The
        // untrusted STREAMINFO MD5 alone never authorizes replacement.
        val before=decoded(prior,a,stop);val after=decoded(next,b,stop)
        if(before!=after)return null
        return Proof(before,a.contentMd5,a.frames,a.rate,a.channels,a.bits,a.metadata,prior.length(),next.length())
    }
}
