package com.asterion.nexus

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Physical RIFF framing for retained native PCM24. A pad is not an
 * extra sample and must never be hashed into a native PCM window. */
internal object NexusSoundWaveContainer {
    private fun payload(frames:Long,channels:Int):Long {
        require(frames>0&&channels>0)
        return Math.multiplyExact(frames,Math.multiplyExact(3L,channels.toLong()))
    }
    fun pad(frames:Long,channels:Int)=(payload(frames,channels)and 1L).toInt()

    fun alignedBytes(frames:Long,channels:Int):Long {
        val data=payload(frames,channels)
        val count=Math.addExact(data,data and 1L)
        require(count<=0xffff_ffffL-36L){"This score exceeds a word-aligned RIFF WAV. Shorten it or divide it into separate takes."}
        return 44L+count
    }

    /** Legacy receipts have exactly the original unpadded extent. Only a
     * sealed pad marker can admit the new aligned odd extent. */
    fun requireSavedExtent(frames:Long,channels:Int,bytes:Long,marker:Any?):Int {
        val data=payload(frames,channels)
        require(data<=0xffff_ffffL-36L)
        val padding=if(marker==null)0 else {
            require(marker==1&&(data and 1L)==1L){"The retained WAV pad receipt differs."}
            1
        }
        require(bytes==if(padding==0)44L+data else alignedBytes(frames,channels)){
            "The retained WAV length differs from its retained sample count and container receipt."
        }
        return padding
    }

    fun verify(file:RandomAccessFile,frames:Long,channels:Int,marker:Any?,legacyHeader:ByteArray){
        val padding=requireSavedExtent(frames,channels,file.length(),marker)
        file.seek(0)
        val actual=ByteArray(44).also(file::readFully)
        require(actual.contentEquals(expectedHeader(legacyHeader,padding))){"The retained WAV header changed."}
        if(padding!=0){
            file.seek(file.length()-1L)
            require(file.readUnsignedByte()==0){"The retained WAV pad changed."}
        }
    }

    /** Finalize Voice from its already checked PCM. The extra byte does
     * not belong to the payload, phrase hashes, or frame count. */
    fun finalizePcm(file:RandomAccessFile,frames:Long,channels:Int,legacyHeader:ByteArray,check:()->Unit):Int{
        val pad=pad(frames,channels)
        val pcmEnd=alignedBytes(frames,channels)-pad
        require(file.length()>=pcmEnd){"The complete native samples must exist before WAV finalization."}
        val head=expectedHeader(legacyHeader,pad)
        check()
        file.setLength(pcmEnd);file.seek(0);file.write(head)
        if(pad!=0){file.seek(pcmEnd);file.write(0)}
        file.fd.sync()
        check()
        verify(file,frames,channels,pad.takeIf{it!=0},legacyHeader)
        return pad
    }

    fun expectedHeader(old:ByteArray,pad:Int):ByteArray {
        require(old.size==44&&pad in 0..1)
        if(pad==0)return old
        val copy=old.clone()
        val h=ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN)
        val data=h.getInt(40).toLong()and 0xffff_ffffL
        val riff=h.getInt(4).toLong()and 0xffff_ffffL
        require((data and 1L)==1L&&riff==data+36&&riff<0xffff_ffffL)
        h.putInt(4,(riff+1).toInt())
        return copy
    }
}
