package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Author a NEW local document, never a training proof. Capture one explicit
 * interval with a canonical 44-byte WAV header. No resampling, mono promotion,
 * gain changes, hidden padding or automatic selection of study/evaluation data. */
internal object NexusAudioExcerpt {
    private val p=NexusCorpusProtocol
    enum class Kind(val title:String,val rate:Int,val size:Int,val channels:Int=2,val variable:Boolean=false){
        SOUND("Sound",NexusSoundIntake.RATE,NexusSoundIntake.FRAMES),
        SPEECH("Speech",8000,NexusVoiceIntake.FRAMES,variable=true),
        SINGING("Singing",8000,NexusVoiceIntake.FRAMES),
        SPEECH_48K("Speech",48000,48000,1,true),
        SINGING_48K("Singing",48000,48000,1);
        val stride get()=channels*2
        val last get()=(0xffff_ffffL-36)/stride
    }
    data class Range(val kind:Kind,val first:Long,val count:Int){
        init {
            require(count in 1..kind.size&&(kind.variable||count==kind.size)){
                "Use the full study length, or 1–${kind.size} frames for speech."
            }
            require(first in 0..kind.last-count){"Choose a start within a standard WAV."}
        }
        val end get()=first+count
    }
    fun range(kind:Kind,start:String,ms:Boolean,length:String):Range {
        fun number(text:String)=text.trim().let{
            require(it.isNotEmpty()&&it.all{ch->ch in '0'..'9'}){"Enter a whole number, starting at zero."}
            requireNotNull(it.toLongOrNull()){"This position is too large for a WAV."}
        }
        val units=if(ms)kind.rate/1000 else 1
        val first=number(start)
        require(first<=kind.last/units){"Choose a start within a standard WAV."}
        val count=if(kind.variable)number(length).also{require(it in 1L..kind.size.toLong()){
            "Use 1–${kind.size} frames of speech."
        }}.toInt() else kind.size
        return Range(kind,first*units,count)
    }
    private fun header(kind:Kind,frames:Long):ByteArray {
        require(frames in 1L..kind.last)
        val data=frames*kind.stride;val rate=kind.rate
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply{
            put(p.utf8("RIFF"));putInt((36L+data).toInt());put(p.utf8("WAVEfmt "));putInt(16)
            putShort(1);putShort(kind.channels.toShort());putInt(rate);putInt(rate*kind.stride);putShort(kind.stride.toShort());putShort(16)
            put(p.utf8("data"));putInt(data.toInt())
        }.array()
    }
    class Clip(val range:Range,val originalFrames:Long,val originalSha:String,val sha:String,val pcmPeak:Int,
               private val retained:ByteArray){
        val originalBytes get()=44L+originalFrames*range.kind.stride
        fun wave():ByteArray=retained.copyOf()
        fun verify(other:Clip){
            require(range==other.range&&originalFrames==other.originalFrames&&originalSha==other.originalSha&&
                sha==other.sha&&retained.contentEquals(other.retained)){"The source changed. Review the interval again."}
        }
    }

    fun select(input:InputStream,range:Range,check:()->Unit={}):Clip{
        check()
        val h=ByteArray(44)
        DataInputStream(input).readFully(h)
        val data=ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN).getInt(40).toLong() and 0xffff_ffffL
        val stride=range.kind.stride;val frames=data/stride
        require(data%stride==0L&&frames in 1L..range.kind.last&&h.contentEquals(header(range.kind,frames))){
            "Use a standard 44-byte-header, ${range.kind.channels}-channel PCM16 WAV at ${range.kind.rate} Hz. No other chunks are accepted."
        }
        require(range.end<=frames){"The recording has $frames frames. Choose an earlier interval."}
        require(range.count.toLong()!=frames){"That is already a complete study-sized WAV. Use the original with its approval."}
        val digest=MessageDigest.getInstance("SHA-256").apply{update(h)}
        val selected=ByteArray(44+range.count*stride)
        header(range.kind,range.count.toLong()).copyInto(selected)
        val block=ByteArray(64*1024)
        var used=0L
        var copied=0
        while(used<data){
            check()
            val n=input.read(block,0,minOf(block.size.toLong(),data-used).toInt())
            require(n>0){"The source WAV ends before its declared length."}
            digest.update(block,0,n)
            val lo=maxOf(used,range.first*stride)
            val hi=minOf(used+n,range.end*stride)
            if(hi>lo){
                block.copyInto(selected,44+copied,(lo-used).toInt(),(hi-used).toInt())
                copied+=(hi-lo).toInt()
            }
            used+=n
        }
        check()
        require(input.read()==-1&&copied==range.count*stride){"The source WAV has unaccounted bytes."}
        val parent=p.hex(digest.digest())
        val sha=p.hex(digest.digest(selected))
        val pcm=ByteBuffer.wrap(selected).order(ByteOrder.LITTLE_ENDIAN)
        var peak=0
        for(i in 44 until selected.size step 2)peak=maxOf(peak,kotlin.math.abs(pcm.getShort(i).toInt()))
        return Clip(range,frames,parent,sha,peak,selected)
    }

    fun review(c:Context,source:Uri,interval:Range,signal:CancellationSignal):Clip {
        require(NexusCreatorWriting.local(c,source)){"Choose one original from device storage."}
        return NexusBaselineDocuments.reading(c,source,signal){select(it,interval,signal::throwIfCanceled)}
    }
    fun write(c:Context,source:Uri,requested:Clip,destination:Uri,protected:List<Uri>,signal:CancellationSignal){
        require(NexusCreatorWriting.local(c,source)&&NexusCreatorWriting.local(c,destination))
        val checked=review(c,source,requested.range,signal)
        requested.verify(checked)
        signal.throwIfCanceled()
        NexusBaselineDocuments.exportLocalBytes(c,destination,protected+source,checked.wave(),signal)
        // The destination is reopened by exportLocalBytes. A source change
        // during the write also prevents a positive lineage confirmation.
        val current=NexusBaselineDocuments.reading(c,source,signal){
            NexusBaselineDocuments.copy(it,null,checked.originalBytes,signal::throwIfCanceled)
        }
        require(current.first==checked.originalSha&&current.second==checked.originalBytes)
        signal.throwIfCanceled()
    }
}
