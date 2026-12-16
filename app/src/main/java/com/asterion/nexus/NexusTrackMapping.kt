package com.asterion.nexus

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** Track mapping is explicit; selected compressed packet bytes are checked after staging. */
internal object NexusTrackMapping {
    // Conservative space to finish MP4 headers, chunk/sample tables,
    // timestamps and sync indexes. Also used for the final encoder.
    const val INDEX_PREFIX=65536L
    const val PACKET_INDEX_BYTES=128L
    fun resolve(available:List<Int>,requested:Int,mute:Boolean):Int{
        if(mute||requested==-1)return -1
        if(available.isEmpty()){
            require(requested==-2){"Selected audio track unavailable"}
            return -1
        }
        if(requested==-2){
            require(available.size==1){"Select an audio track explicitly"}
            return available.first()
        }
        require(requested in available){"Selected audio track unavailable"}
        return requested
    }
    /** Hash the packets actually submitted to the muxer and compare one
     * interleaved pass of the reopened file. No extra full read of each
     * source stream, no new header or buffer object for every packet. */
    internal class Packets(private val before:Packets?=null){
        private val count=LongArray(2)
        private val hash=Array(2){MessageDigest.getInstance("SHA-256")}
        private val header=ByteArray(5)
        private val clock:NexusEpisodePacketClock=if(before==null)NexusEpisodePacketClock()
            else NexusEpisodePacketClock(before.clock.also{it.endSpan()})
        private var closed=false

        fun observe(track:Int,time:Long,sync:Boolean,packet:ByteBuffer){
            check(!closed && track in 0..1)
            val n=count[track]
            // First, last, and interior anchors. At most 512 anchors in
            // each doubling of the packet count, even for long episodes.
            val stride=java.lang.Long.highestOneBit(n).ushr(9).coerceAtLeast(256L)
            clock.observe(track,n,time,sync,n%stride==0L)
            count[track]=Math.addExact(n,1L)
            val size=packet.remaining()
            check(size>0)
            header[0]=(size ushr 24).toByte();header[1]=(size ushr 16).toByte()
            header[2]=(size ushr 8).toByte();header[3]=size.toByte()
            header[4]=(if(track==0 && sync)1 else 0).toByte()
            val digest=hash[track]
            digest.update(header)
            val start=packet.position()
            try{digest.update(packet)}finally{packet.position(start)}
        }
        fun verify(){
            val expected=checkNotNull(before)
            check(!closed && !expected.closed)
            closed=true;expected.closed=true
            clock.requireComplete()
            for(i in 0..1)check(count[i]>0L && count[i]==expected.count[i] &&
                MessageDigest.isEqual(hash[i].digest(),expected.hash[i].digest())){
                "Selected-track packet readback differs"
            }
        }
    }

    private fun capacity(data:ByteBuffer,size:Long):ByteBuffer{
        val ceiling=32*1024*1024
        require(size in 1L..ceiling.toLong()){"Unsupported selected sample size"}
        // Geometric growth avoids a chain of almost-identical large
        // native allocations when successive keyframes grow a little.
        return if(size<=data.capacity())data else
            ByteBuffer.allocateDirect(maxOf(size.toInt(),data.capacity()*2).coerceAtMost(ceiling))
    }
    fun stage(input:File,output:File,video:Int,audio:Int,cancel:AtomicBoolean,
              room:(packetBytes:Long,indexBytes:Long)->Unit={_,_->}){
        require(video>=0&&audio>=0&&video!=audio)
        val ex=MediaExtractor()
        var mux:MediaMuxer?=null
        var started=false
        try{
            ex.setDataSource(input.absolutePath)
            val vf=ex.getTrackFormat(video);val af=ex.getTrackFormat(audio)
            require(vf.getString("mime").orEmpty().startsWith("video/")&&af.getString("mime").orEmpty().startsWith("audio/"))
            // The MP4 sample tables are finalized at stop, so price their
            // accumulated entries before each packet, not only its data.
            var indexBytes=INDEX_PREFIX
            room(0L,indexBytes)
            val m=MediaMuxer(output.absolutePath,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            mux=m
            if(vf.containsKey("rotation-degrees"))m.setOrientationHint(vf.getInteger("rotation-degrees"))
            val vi=m.addTrack(vf);val ai=m.addTrack(af)
            ex.selectTrack(video);ex.selectTrack(audio)
            m.start();started=true
            val info=MediaCodec.BufferInfo()
            var data=ByteBuffer.allocateDirect(1024*1024)
            val expected=Packets()
            while(ex.sampleTrackIndex>=0){
                check(!cancel.get()&&!Thread.currentThread().isInterrupted){"Export cancelled"}
                val size=ex.sampleSize;val flags=ex.sampleFlags
                require(size in 1..(32L*1024*1024)&&ex.sampleTime>=0){"Unsupported selected sample"}
                require(flags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0){"Encrypted or partial samples cannot be staged"}
                indexBytes=Math.addExact(indexBytes,PACKET_INDEX_BYTES)
                room(size,indexBytes)
                data=capacity(data,size)
                data.clear();check(ex.readSampleData(data,0)==size.toInt()){"Selected sample truncated"}
                info.set(0,size.toInt(),ex.sampleTime,if(flags and MediaExtractor.SAMPLE_FLAG_SYNC!=0)MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                data.position(0);data.limit(size.toInt())
                val track=when(ex.sampleTrackIndex){video->0;audio->1;else->error("Unexpected selected track")}
                expected.observe(track,ex.sampleTime,flags and MediaExtractor.SAMPLE_FLAG_SYNC!=0,data)
                m.writeSampleData(if(track==0)vi else ai,data,info)
                ex.advance()
            }
            room(0L,indexBytes)
            m.stop();started=false;m.release();mux=null
            val read=MediaExtractor()
            var v=-1;var a=-1
            try{
                read.setDataSource(output.absolutePath)
                require(read.trackCount==2){"Staged track count differs"}
                for(i in 0 until read.trackCount){
                    val mime=read.getTrackFormat(i).getString("mime")
                    if(mime==vf.getString("mime"))v=i
                    if(mime==af.getString("mime"))a=i
                }
                check(v>=0&&a>=0){"Selected track codec differs"}
                val actual=Packets(expected)
                read.selectTrack(v);read.selectTrack(a)
                while(read.sampleTrackIndex>=0){
                    check(!cancel.get()&&!Thread.currentThread().isInterrupted){"Export cancelled"}
                    val track=when(read.sampleTrackIndex){v->0;a->1;else->error("Unexpected staged track")}
                    val flags=read.sampleFlags
                    check(flags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0){
                        "A staged packet was not complete"
                    }
                    val size=read.sampleSize
                    data=capacity(data,size)
                    data.clear()
                    check(read.readSampleData(data,0)==size.toInt()){"Reopened track packet truncated"}
                    data.position(0);data.limit(size.toInt())
                    actual.observe(track,read.sampleTime,flags and MediaExtractor.SAMPLE_FLAG_SYNC!=0,data)
                    if(!read.advance())break
                }
                actual.verify()
            }finally{read.release()}
        }catch(e:Exception){throw IOException("Selected-track staging failed: "+e.message,e)}
        finally{ex.release();mux?.let{if(started)runCatching{it.stop()};runCatching{it.release()}}}
    }
}
