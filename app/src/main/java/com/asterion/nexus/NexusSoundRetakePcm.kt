package com.asterion.nexus

import org.json.JSONObject
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Only the framing of a new private E05 edit changes. Each protected
 * sample remains a byte comparison; RIFF padding is never audio evidence. */
internal class NexusSoundRetakePcm(frames:Int,rate:Int,private val channels:Int){
    private val p=NexusCorpusProtocol
    private val sampleFrames=frames.toLong()
    private val stride=3L*channels
    private val unaligned:ByteArray=NexusArrangement.header(frames,rate,channels)
    val pad=NexusSoundWaveContainer.pad(sampleFrames,channels)
    val extent=NexusSoundWaveContainer.alignedBytes(sampleFrames,channels)
    val pcmEnd=extent-pad
    val header:ByteArray=NexusSoundWaveContainer.expectedHeader(unaligned,pad)

    data class Cursor(val bytes:Long,val legacy:Boolean)

    fun cursor(row:JSONObject?,work:String,originalExtent:Long,available:Long):Cursor{
        if(row==null)return Cursor(0L,false)
        require(row.get("schema")=="nexus.sound-retake-prefix/1"&&row.get("work")==work)
        val writtenExtent=row.getLong("extent")
        val legacy=pad==1&&writtenExtent==pcmEnd&&originalExtent==pcmEnd
        require(writtenExtent==extent||legacy){"The Sound edit prefix has a different WAV extent."}
        val real=p.integer(row,"bytes",44L,writtenExtent)
        require(real<=available){"The signed Sound edit prefix is incomplete."}
        return Cursor(real,legacy)
    }

    /** A crash during legacy header migration can leave either exact header.
     * Both describe the same PCM. No other header may adopt a signed prefix. */
    fun start(file:RandomAccessFile,cursor:Cursor,check:()->Unit){
        check()
        file.seek(0)
        if(cursor.bytes==0L){file.write(header);return}
        require(file.length()>=cursor.bytes)
        val found=ByteArray(header.size).also(file::readFully)
        if(found.contentEquals(header))return
        require(cursor.legacy&&found.contentEquals(unaligned)){"The saved Sound edit has a different WAV clock."}
        check()
        file.seek(0)
        file.write(header)
    }

    fun finish(file:RandomAccessFile,cursor:Cursor,allow:(Int)->Unit,check:()->Unit){
        check()
        require(file.filePointer==pcmEnd)
        if(pad!=0){
            if(cursor.bytes==extent)require(file.readUnsignedByte()==0){"The private WAV pad changed."}
            else{allow(1);check();file.write(0)}
        }
        require(file.length()==extent&&file.filePointer==extent)
    }

    fun compare(left:RandomAccessFile,right:RandomAccessFile,originalMarker:Any?,editedMarker:Any?,
                start:Long,end:Long,expectedReplacement:String,check:()->Unit){
        require(start>=44L&&end>start&&end<=pcmEnd&&(start-44)%stride==0L&&(end-44)%stride==0L&&
            p.sha.matches(expectedReplacement))
        check()
        NexusSoundWaveContainer.verify(left,sampleFrames,channels,originalMarker,unaligned)
        NexusSoundWaveContainer.verify(right,sampleFrames,channels,editedMarker,unaligned)
        left.seek(44L);right.seek(44L)
        val digest=MessageDigest.getInstance("SHA-256")
        val x=ByteArray(65536);val y=ByteArray(x.size)
        var changed=false
        fun range(bytes:Long,inside:Boolean){
            var remaining=bytes
            while(remaining>0){
                check()
                val n=minOf(remaining,x.size.toLong()).toInt()
                left.readFully(x,0,n);right.readFully(y,0,n)
                if(!java.util.Arrays.equals(x,0,n,y,0,n)){
                    require(inside){"Samples outside the requested section changed."}
                    changed=true
                }
                if(inside)digest.update(y,0,n)
                remaining-=n
            }
        }
        range(start-44L,false);range(end-start,true);range(pcmEnd-end,false)
        check()
        require(changed&&p.hex(digest.digest())==expectedReplacement){"The exact replacement PCM did not reopen."}
    }
}
