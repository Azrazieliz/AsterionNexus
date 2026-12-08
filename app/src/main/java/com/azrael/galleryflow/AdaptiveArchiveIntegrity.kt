package com.azrael.galleryflow

import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32
import java.util.zip.ZipFile

/**
 * Structural verification of an acquired archive, without extraction, password
 * guessing, or loading expanded member contents. This is not a member-level
 * integrity or decompression guarantee.
 */
internal object AdaptiveArchiveIntegrity {
    fun verify(file:File) {
        RandomAccessFile(file,"r").use { input ->
            val prefix=ByteArray(minOf(input.length(),8L).toInt())
            input.readFully(prefix)
            OriginalPayloadVerifier.verify(MediaKind.ARCHIVE,input.length(),prefix,prefix.size)
            when(OriginalPayloadVerifier.detectedMime(prefix)){
                "application/zip" -> ZipFile(file).use { zip ->
                    // Read the actual directory, not just the local-file magic.
                    val entries=zip.entries()
                    while(entries.hasMoreElements()){
                        val entry=entries.nextElement()
                        if(entry.size<0 || entry.compressedSize<0 || entry.compressedSize>input.length())
                            throw AdapterException("Invalid ZIP member extent")
                    }
                }
                "application/x-7z-compressed" -> verify7z(input)
                "application/x-rar-compressed" -> verifyRar(input,prefix)
                else -> throw AdapterException("Unsupported archive signature")
            }
        }
    }
    private fun little(bytes:ByteArray,offset:Int,count:Int):Long {
        var result=0L
        repeat(count){ i -> result=result or ((bytes[offset+i].toLong() and 255L) shl (i*8)) }
        return result
    }
    private fun verify7z(input:RandomAccessFile) {
        if(input.length()<32)throw AdapterException("Incomplete 7z start header")
        input.seek(0)
        val header=ByteArray(32)
        input.readFully(header)
        val crc=CRC32().apply{update(header,12,20)}.value
        if(crc!=little(header,8,4))throw AdapterException("Invalid 7z start-header checksum")
        val offset=little(header,12,8)
        val size=little(header,20,8)
        val available=input.length()-32
        if(offset<0||size<0||offset>available||size>available-offset)
            throw AdapterException("Incomplete 7z next header")
        input.seek(32+offset)
        val nextCrc=CRC32()
        val buffer=ByteArray(64*1024)
        var remaining=size
        while(remaining>0){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
            val n=minOf(remaining,buffer.size.toLong()).toInt()
            input.readFully(buffer,0,n)
            nextCrc.update(buffer,0,n)
            remaining-=n
        }
        if(nextCrc.value!=little(header,28,4))throw AdapterException("Invalid 7z next-header checksum")
    }
    private fun verifyRar(input:RandomAccessFile,prefix:ByteArray) {
        // RAR4/5 header encryption and split volumes require their own reader.
        // Never mistake a six-byte magic-only response for an archive.
        val rar4=prefix.size>=7 && prefix[6].toInt()==0
        val rar5=prefix.size>=8 && prefix[6].toInt()==1 && prefix[7].toInt()==0
        if(!rar4&&!rar5)throw AdapterException("Invalid RAR format marker")
        if(rar4)verifyRar4(input) else verifyRar5(input)
    }
    private fun verifyRar4(input:RandomAccessFile) {
        input.seek(7)
        var main=false
        while(input.filePointer<input.length()){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
            val start=input.filePointer
            if(input.length()-start<7)throw AdapterException("Incomplete RAR4 block")
            val base=ByteArray(7)
            input.readFully(base)
            val type=base[2].toInt() and 255
            val flags=little(base,3,2).toInt()
            val size=little(base,5,2).toInt()
            if(size<7||size.toLong()>input.length()-start)throw AdapterException("Invalid RAR4 header extent")
            val header=ByteArray(size)
            base.copyInto(header)
            input.readFully(header,7,size-7)
            // HEAD_CRC is the low 16 bits of CRC32 of the remaining header.
            val crc=CRC32().apply{update(header,2,size-2)}.value and 65535L
            if(crc!=little(header,0,2))throw AdapterException("Invalid RAR4 header checksum")
            if(!main){
                if(type!=0x73)throw AdapterException("Missing RAR4 main header")
                main=true
                // Encrypted headers are opaque; the transport extent is
                // verified separately. Do not try to parse ciphertext.
                if(flags and 0x0080!=0){
                    if(input.filePointer>=input.length())throw AdapterException("Missing encrypted RAR4 body")
                    return
                }
            }
            if(type==0x7b)return
            var data=0L
            if(flags and 0x8000!=0){
                if(size<11)throw AdapterException("Missing RAR4 data extent")
                data=little(header,7,4)
                if(type==0x74 && flags and 0x0100!=0){
                    if(size<40)throw AdapterException("Missing RAR4 large-file extent")
                    val high=little(header,32,4)
                    if(high>Int.MAX_VALUE.toLong())throw AdapterException("RAR4 extent overflow")
                    data=data or (high shl 32)
                }
            }
            if(data<0||data>input.length()-input.filePointer)throw AdapterException("Incomplete RAR4 block data")
            input.seek(input.filePointer+data)
        }
        throw AdapterException("Missing RAR4 end header")
    }
    private fun vint(read:()->Int):Long {
        var result=0L
        for(i in 0..8){
            val b=read()
            if(b<0)throw AdapterException("Incomplete RAR5 integer")
            result=result or ((b.toLong() and 127L) shl (i*7))
            if(b and 128==0)return result
        }
        throw AdapterException("RAR5 integer overflow")
    }
    private fun verifyRar5(input:RandomAccessFile) {
        input.seek(8)
        var main=false
        while(input.filePointer<input.length()){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
            if(input.length()-input.filePointer<5)throw AdapterException("Incomplete RAR5 block")
            val crcBytes=ByteArray(4)
            input.readFully(crcBytes)
            val crc=CRC32()
            val size=vint { input.read().also{if(it>=0)crc.update(it)} }
            if(size<2||size>2*1024*1024||size>input.length()-input.filePointer)
                throw AdapterException("Invalid RAR5 header extent")
            val header=ByteArray(size.toInt())
            input.readFully(header)
            crc.update(header)
            if(crc.value!=little(crcBytes,0,4))throw AdapterException("Invalid RAR5 header checksum")
            var position=0
            fun read():Int=if(position<header.size)header[position++].toInt() and 255 else -1
            val type=vint(::read)
            val flags=vint(::read)
            val extra=if(flags and 1L!=0L)vint(::read) else 0L
            val data=if(flags and 2L!=0L)vint(::read) else 0L
            if(extra>header.size-position||data>input.length()-input.filePointer)
                throw AdapterException("Incomplete RAR5 block data")
            if(type==4L){
                if(input.filePointer>=input.length())throw AdapterException("Missing encrypted RAR5 body")
                return
            }
            if(!main){
                if(type!=1L)throw AdapterException("Missing RAR5 main header")
                main=true
            }
            if(type==5L)return
            input.seek(input.filePointer+data)
        }
        throw AdapterException("Missing RAR5 end header")
    }
}
