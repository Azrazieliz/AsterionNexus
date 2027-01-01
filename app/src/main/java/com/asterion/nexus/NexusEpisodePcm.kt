package com.asterion.nexus

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.nio.ByteOrder

/** Actual Android audio decode for an already admitted episode interval.
 * No generated audio, whole-file copy or provider retrieval. Missing
 * timestamps/samples remain missing and cannot prove a repeated scene. */
internal object NexusEpisodePcm {
    fun read(file:File,track:Int,startMs:Long,endMs:Long,stop:()->Boolean):FloatArray=
        readBound(track,startMs,endMs,stop){it.setDataSource(file.absolutePath)}
    fun read(source:android.media.MediaDataSource,track:Int,startMs:Long,endMs:Long,stop:()->Boolean):FloatArray=
        readBound(track,startMs,endMs,stop){it.setDataSource(source)}
    private fun readBound(track:Int,startMs:Long,endMs:Long,stop:()->Boolean,bind:(MediaExtractor)->Unit):FloatArray{
        require(track>=0&&startMs>=0&&endMs>startMs&&endMs-startMs<=180000L)
        val rate=NexusDecodedSceneAgreement.RATE
        val bins=Math.toIntExact(Math.multiplyExact(endMs-startMs,rate.toLong())/1000L)
        val sums=LongArray(bins);val counts=IntArray(bins)
        val startUs=Math.multiplyExact(startMs,1000L);val endUs=Math.multiplyExact(endMs,1000L)
        fun checkpoint(){
            if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Scene verification cancelled")
        }
        val extractor=MediaExtractor();var decoder:MediaCodec?=null
        try{
            bind(extractor)
            require(track<extractor.trackCount)
            val input=extractor.getTrackFormat(track)
            val mime=input.getString(MediaFormat.KEY_MIME).orEmpty()
            require(mime.startsWith("audio/"))
            extractor.selectTrack(track)
            extractor.seekTo(maxOf(0L,startUs-1_000_000L),MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val codec=MediaCodec.createDecoderByType(mime);decoder=codec
            codec.configure(input,null,null,0);codec.start()
            var fedEnd=false;var finished=false;var sampleRate=0;var channels=0
            var lastProgress=SystemClock.elapsedRealtime()
            val deadline=lastProgress+maxOf(30_000L,endMs-startMs+15_000L)
            val info=MediaCodec.BufferInfo()
            fun format(value:MediaFormat){
                val nextRate=value.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val nextChannels=value.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val encoding=if(value.containsKey(MediaFormat.KEY_PCM_ENCODING))value.getInteger(MediaFormat.KEY_PCM_ENCODING)else AudioFormat.ENCODING_PCM_16BIT
                require(nextRate in 8000..192000&&nextChannels in 1..8&&encoding==AudioFormat.ENCODING_PCM_16BIT){"Unsupported decoded audio layout"}
                require(sampleRate==0||sampleRate==nextRate&&channels==nextChannels){"Decoded audio layout changed"}
                sampleRate=nextRate;channels=nextChannels
            }
            while(!finished){
                checkpoint()
                val now=SystemClock.elapsedRealtime()
                if(now>deadline||now-lastProgress>10000L)throw IOException("Audio scene decoder did not complete")
                if(!fedEnd){
                    val index=codec.dequeueInputBuffer(1000)
                    if(index>=0){
                        val buffer=codec.getInputBuffer(index)?:throw IOException("Missing decoder input")
                        buffer.clear()
                        val time=extractor.sampleTime
                        if(time<0||time>=endUs+500_000L){
                            codec.queueInputBuffer(index,0,0,endUs,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            fedEnd=true
                        }else{
                            require(extractor.sampleFlags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0)
                            val size=extractor.readSampleData(buffer,0)
                            require(size>0&&size<=buffer.capacity()){"Invalid audio packet"}
                            codec.queueInputBuffer(index,0,size,time,0);extractor.advance()
                        }
                        lastProgress=SystemClock.elapsedRealtime()
                    }
                }
                val out=codec.dequeueOutputBuffer(info,1000)
                if(out==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){format(codec.outputFormat);lastProgress=SystemClock.elapsedRealtime()}
                else if(out>=0){
                    try{
                        if(info.size>0&&info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0){
                            if(sampleRate==0)format(codec.outputFormat)
                            val buffer=codec.getOutputBuffer(out)?:throw IOException("Missing decoded PCM")
                            require(info.offset>=0&&info.size>=0&&info.offset.toLong()+info.size<=buffer.capacity()&&info.size%(channels*2)==0)
                            buffer.order(ByteOrder.LITTLE_ENDIAN);buffer.position(info.offset);buffer.limit(info.offset+info.size)
                            val frames=info.size/(channels*2)
                            for(i in 0 until frames){
                                if(i%4096==0)checkpoint()
                                val time=info.presentationTimeUs+i.toLong()*1_000_000L/sampleRate
                                var mono=0
                                repeat(channels){mono+=buffer.short.toInt()}
                                if(time>=startUs&&time<endUs){
                                    val bin=((time-startUs)*rate/1_000_000L).toInt()
                                    if(bin in 0 until bins){
                                        // Overlapping decoded timestamps must not
                                        // give a duplicated interval extra weight.
                                        require(counts[bin]<sampleRate/rate+3){"Overlapping decoded audio timestamps"}
                                        sums[bin]+=mono.toLong()/channels;counts[bin]++
                                    }
                                }
                            }
                        }
                        finished=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                    }finally{codec.releaseOutputBuffer(out,false)}
                    lastProgress=SystemClock.elapsedRealtime()
                }
            }
            return FloatArray(bins){i->if(counts[i]==0)Float.NaN else sums[i].toFloat()/counts[i]/32768f}
        }finally{
            try{decoder?.release()}finally{extractor.release()}
        }
    }
}
