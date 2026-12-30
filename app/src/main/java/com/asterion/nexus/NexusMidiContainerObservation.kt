package com.asterion.nexus

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.io.InterruptedIOException

/** Standard MIDI File framing and timed events, not inferred genre,
 * recording identity or perceptual quality. No event list is retained. */
internal object NexusMidiContainerObservation {
    fun inspect(original:InputStream,bytes:Long,stop:()->Boolean):JSONObject {
        require(bytes>=14)
        val stream=DataInputStream(BufferedInputStream(original,65536))
        val file=Window(stream,bytes,stop)
        check(file.code()==0x4d546864){"Missing MIDI header"}
        val headerBytes=file.u32()
        check(headerBytes>=6&&headerBytes<=file.left){"Invalid MIDI header extent"}
        val format=file.u16()
        val declared=file.u16()
        val division=file.u16()
        check(format in 0..2&&declared>0&&(format!=0||declared==1)){"Invalid MIDI track declaration"}
        val divisionMode=if((division and 0x8000)==0){
            check(division>0){"Missing MIDI timebase"};"quarter-note"
        }else{
            val frames=(division shr 8).toByte().toInt()
            check(frames in setOf(-24,-25,-29,-30)&&(division and 255)>0){"Invalid SMPTE timebase"}
            "smpte"
        }
        file.discard(headerBytes-6)
        var tracks=0
        var events=0L
        var notes=0L
        var tempos=0L
        var longest=0L
        var channels=0
        while(file.left>0){
            file.active()
            val code=file.code()
            val length=file.u32()
            check(length<=file.left){"Truncated MIDI chunk"}
            if(code!=0x4d54726b){file.discard(length);continue} // extensible chunks
            check(tracks<declared){"Unexpected MIDI track"}
            val track=Window(stream,length,stop)
            var running=0
            var ticks=0L
            var ended=false
            while(track.left>0){
                track.active()
                ticks=Math.addExact(ticks,track.variable())
                val initial=track.byte()
                var first:Int?=null
                val status=if(initial<128){
                    check(running in 0x80..0xef){"Invalid MIDI running status"}
                    first=initial;running
                }else initial
                when(status){
                    in 0x80..0xef->{
                        running=status
                        channels=channels or (1 shl (status and 15))
                        val a=first?:track.data()
                        val high=status and 0xf0
                        val b=if(high==0xc0||high==0xd0)0 else track.data()
                        if(high==0x90&&b>0)notes=Math.addExact(notes,1L)
                        // a is consumed even for one-byte channel events.
                        check(a in 0..127)
                    }
                    0xf0,0xf7->{
                        running=0;track.discard(track.variable())
                    }
                    0xff->{
                        running=0
                        val type=track.byte()
                        val extent=track.variable()
                        when(type){
                            0x2f->{
                                check(extent==0L&&track.left==0L){"MIDI track end is not terminal"}
                                ended=true
                            }
                            0x51->{
                                check(extent==3L){"Invalid MIDI tempo event"}
                                val tempo=(track.byte() shl 16) or (track.byte() shl 8) or track.byte()
                                check(tempo>0){"Invalid MIDI tempo"}
                                tempos=Math.addExact(tempos,1L)
                            }
                            else->track.discard(extent)
                        }
                    }
                    else->error("Unsupported status in standard MIDI file")
                }
                events=Math.addExact(events,1L)
            }
            check(ended){"Missing MIDI end-of-track event"}
            file.consume(length)
            longest=maxOf(longest,ticks)
            tracks++
        }
        check(tracks==declared&&stream.read()==-1){"Incomplete MIDI track roster"}
        return JSONObject().put("container","standard-midi-file").put("midiFormat",format)
            .put("midiTracks",tracks).put("timeDivision",division).put("timeDivisionMode",divisionMode)
            .put("eventCount",events).put("noteOnCount",notes).put("tempoEventCount",tempos)
            .put("channelMask",channels).put("maximumTrackTicks",longest)
            .put("completeMidiEventFraming",true)
    }

    private class Window(private val input:DataInputStream,size:Long,private val stop:()->Boolean){
        var left=size;private set
        fun active(){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("MIDI inspection paused")}
        fun consume(n:Long){check(n>=0&&n<=left){"MIDI event crosses its declared boundary"};left-=n}
        fun byte():Int{consume(1);return input.readUnsignedByte()}
        fun data():Int=byte().also{check(it<128){"Invalid MIDI channel data"}}
        fun u16()=(byte() shl 8) or byte()
        fun code()=(u16() shl 16) or u16()
        fun u32()=code().toLong() and 0xffffffffL
        fun variable():Long{
            var value=0L
            repeat(4){
                val b=byte()
                value=(value shl 7) or (b and 127).toLong()
                if((b and 128)==0)return value
            }
            error("Invalid MIDI variable-length field")
        }
        fun discard(n:Long){
            consume(n)
            var remaining=n
            while(remaining>0){
                active()
                val count=input.skip(remaining)
                if(count>0){remaining-=count;continue}
                input.readUnsignedByte();remaining--
            }
        }
    }
}
