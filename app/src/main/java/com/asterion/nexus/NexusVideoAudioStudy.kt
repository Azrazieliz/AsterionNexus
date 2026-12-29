package com.asterion.nexus

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.CancellationSignal
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/** Native Android PCM decode of the exact already authenticated temporary
 * visual-study original. Only commutative/coarse acoustic statistics and
 * the actual presentation clock survive; never PCM, transcript, melody,
 * per-window spectrum, pitch or ordered envelope. No acquisition. */
internal object NexusVideoAudioStudy {
    const val SCHEMA="nexus.exact-video-acoustic-study/1"
    fun observe(source:File,sha:String,track:Int,signal:CancellationSignal,recordingOnly:Boolean=false):JSONObject{
        require(NexusCorpusProtocol.sha.matches(sha)&&source.isFile&&source.length()>0)
        val ex=MediaExtractor();var decoder:MediaCodec?=null
        try{
            ex.setDataSource(source.path)
            require(track in 0 until ex.trackCount)
            val format=ex.getTrackFormat(track)
            val mime=checkNotNull(format.getString(MediaFormat.KEY_MIME));require(mime.startsWith("audio/"))
            val duration=if(format.containsKey(MediaFormat.KEY_DURATION))format.getLong(MediaFormat.KEY_DURATION)else -1L
            val codec=MediaCodec.createDecoderByType(mime);decoder=codec
            codec.configure(format,null,null,0);codec.start();ex.selectTrack(track)
            var inputEnded=false;var outputEnded=false;var clockStart:Long?=null
            var rate=0;var channels=0;var encoding=0;var frames=0L;var packets=0L
            var firstPacket:Long?=null;var lastPacket:Long?=null
            var texture:NexusAcousticTexture?=null
            var energy=0.0;var peak=0.0;var crossings=0L;var previous:Double?=null
            var progress=SystemClock.elapsedRealtime();val info=MediaCodec.BufferInfo()
            fun outputFormat(f:MediaFormat){
                val r=f.getInteger(MediaFormat.KEY_SAMPLE_RATE);val c=f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val e=if(f.containsKey(MediaFormat.KEY_PCM_ENCODING))f.getInteger(MediaFormat.KEY_PCM_ENCODING)else AudioFormat.ENCODING_PCM_16BIT
                require(r>0&&c>0&&e in listOf(AudioFormat.ENCODING_PCM_8BIT,AudioFormat.ENCODING_PCM_16BIT,
                    AudioFormat.ENCODING_PCM_24BIT_PACKED,AudioFormat.ENCODING_PCM_32BIT,AudioFormat.ENCODING_PCM_FLOAT))
                require(rate==0||r==rate&&c==channels&&e==encoding){"Changing decoded audio layout"}
                if(rate==0)texture=NexusAcousticTexture(r)
                rate=r;channels=c;encoding=e
            }
            while(!outputEnded){
                signal.throwIfCanceled()
                check(SystemClock.elapsedRealtime()-progress<15_000L){"Native audio decoder stopped progressing"}
                if(!inputEnded){
                    val slot=codec.dequeueInputBuffer(1000)
                    if(slot>=0){
                        val input=checkNotNull(codec.getInputBuffer(slot));input.clear()
                        val pts=ex.sampleTime
                        if(pts<0){
                            codec.queueInputBuffer(slot,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputEnded=true
                        }else{
                            require(ex.sampleTrackIndex==track&&ex.sampleFlags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0)
                            val size=ex.readSampleData(input,0);require(size>0&&size<=input.capacity())
                            val previousPacket=lastPacket;require(previousPacket==null||pts>=previousPacket)
                            if(firstPacket==null)firstPacket=pts
                            lastPacket=pts;packets=Math.addExact(packets,1)
                            codec.queueInputBuffer(slot,0,size,pts,0);ex.advance()
                        }
                        progress=SystemClock.elapsedRealtime()
                    }
                }
                val slot=codec.dequeueOutputBuffer(info,1000)
                if(slot==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){outputFormat(codec.outputFormat);progress=SystemClock.elapsedRealtime()}
                else if(slot>=0){
                    try{
                        if(info.size>0&&info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0){
                            if(rate==0)outputFormat(codec.outputFormat)
                            val data=checkNotNull(codec.getOutputBuffer(slot)).duplicate().order(ByteOrder.LITTLE_ENDIAN)
                            require(info.offset>=0&&info.offset.toLong()+info.size<=data.capacity())
                            data.position(info.offset);data.limit(info.offset+info.size)
                            val width=when(encoding){
                                AudioFormat.ENCODING_PCM_8BIT->1;AudioFormat.ENCODING_PCM_16BIT->2
                                AudioFormat.ENCODING_PCM_24BIT_PACKED->3;else->4
                            }
                            val frameBytes=Math.multiplyExact(width,channels);require(data.remaining()%frameBytes==0)
                            val origin=clockStart?:info.presentationTimeUs.also{clockStart=it}
                            // No inferred silence or fabricated continuity across
                            // timestamps. Discontinuous audio is not admissible.
                            val expected=frames/rate*1_000_000L+(frames%rate)*1_000_000L/rate
                            require(abs((info.presentationTimeUs-origin)-expected)<=maxOf(2L,3_000_000L/rate))
                            var checked=0
                            while(data.hasRemaining()){
                                if(checked++%4096==0)signal.throwIfCanceled()
                                var first=0.0;var sum=0.0;var power=0.0
                                repeat(channels){channel->
                                    val value=when(encoding){
                                        AudioFormat.ENCODING_PCM_8BIT->((data.get().toInt() and 255)-128)/128.0
                                        AudioFormat.ENCODING_PCM_16BIT->data.short.toDouble()/32768.0
                                        AudioFormat.ENCODING_PCM_24BIT_PACKED->((data.get().toInt() and 255) or
                                            ((data.get().toInt() and 255) shl 8) or (data.get().toInt() shl 16))/8388608.0
                                        AudioFormat.ENCODING_PCM_32BIT->data.int.toDouble()/2147483648.0
                                        else->data.float.toDouble()
                                    }
                                    require(value.isFinite()&&value in -1.0..1.0)
                                    if(channel==0)first=value
                                    sum+=value;power+=value*value;peak=maxOf(peak,abs(value))
                                }
                                val mean=sum/channels;val meanPower=power/channels
                                energy+=meanPower
                                previous?.let{if((it<0&&mean>=0)||(it>=0&&mean<0))crossings++};previous=mean
                                checkNotNull(texture).frame(first,mean,meanPower)
                                frames=Math.addExact(frames,1)
                            }
                        }
                        outputEnded=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                    }finally{codec.releaseOutputBuffer(slot,false)}
                    progress=SystemClock.elapsedRealtime()
                }
            }
            require(inputEnded&&outputEnded&&frames>0&&packets>0&&clockStart!=null&&firstPacket!=null&&lastPacket!=null)
            val decodedUs=frames/rate*1_000_000L+(frames%rate)*1_000_000L/rate
            require(decodedUs>0)
            val tolerance=maxOf(3_000_000L/rate,50_000L)
            val declaredAgreement=duration>0&&abs(decodedUs-duration)<=tolerance
            val start=checkNotNull(clockStart);val end=Math.addExact(start,decodedUs)
            val compact=checkNotNull(texture).finish()
            return JSONObject().put("schema",if(recordingOnly)"nexus.exact-recording-acoustic-study/1"else SCHEMA).put("originalSha256",sha).put("originalBytes",source.length())
                .put("track",track).put("codec",mime).put("sampleRate",rate).put("channels",channels).put("frames",frames)
                .put("firstPacketPtsUs",firstPacket).put("lastPacketPtsUs",lastPacket).put("packetCount",packets)
                .put("decodedStartPtsUs",start).put("decodedEndPtsUs",end).put("declaredDurationUs",duration)
                .put("decodedDurationUs",decodedUs).put("continuousDecodedClock",true).put("inputAndOutputEos",true)
                .put("declaredDurationAgreement",declaredAgreement).put("rms",sqrt(energy/frames)).put("peak",peak)
                .put("zeroCrossingFraction",crossings.toDouble()/frames).put("texture",JSONArray(compact))
                .put("waveformRetained",false).put("semanticSpeechClaim",false).put("junkClassification",false)
        }finally{try{decoder?.release()}finally{ex.release()}}
    }
}
