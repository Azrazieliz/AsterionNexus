package com.azrael.galleryflow

import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.zip.GZIPInputStream

/** A Unity export is a gzip-compressed TAR of asset GUID folders, not ZIP.
 * Validate the stream without extracting any member or interpreting its path. */
internal object UnityPackageOriginal {
    private const val BLOCK=512
    private val assetRecord=Regex("^(?:\\./)?[0-9a-fA-F]{32}/(?:asset|asset\\.meta|pathname)$")
    fun matchesPrefix(bytes:ByteArray):Boolean=bytes.size>=10&&
        bytes[0]==0x1f.toByte()&&bytes[1]==0x8b.toByte()&&bytes[2]==8.toByte()&&
        (bytes[3].toInt() and 0xe0)==0

    private fun number(bytes:ByteArray,start:Int,size:Int,binary:Boolean):Long{
        var value=0L
        fun append(radix:Int,digit:Int){
            check(value<=(Long.MAX_VALUE-digit)/radix){"Unity package member extent overflow"}
            value=value*radix+digit
        }
        val first=bytes[start].toInt() and 255
        if(binary&&first and 128!=0){
            check(first and 64==0){"Negative Unity package member extent"}
            append(256,first and 127)
            for(i in start+1 until start+size)append(256,bytes[i].toInt() and 255)
        }else{
            val field=String(bytes,start,size,Charsets.US_ASCII).trim(' ','\u0000')
            check(field.all{it in '0'..'7'}){"Invalid Unity package TAR integer"}
            for(c in field)append(8,c-'0')
        }
        return value
    }

    private fun active(){
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Unity package verification cancelled")
    }

    fun verify(file:File){
        file.inputStream().buffered().use{original->
            GZIPInputStream(original,64*1024).use(::verifyTar)
        }
    }

    private fun verifyTar(input:InputStream){
        val header=ByteArray(BLOCK)
        val buffer=ByteArray(64*1024)
        fun consume(bytes:ByteArray,count:Int){
            var read=0
            while(read<count){
                active()
                val available=input.read(bytes,read,count-read)
                if(available<=0)throw EOFException("Incomplete Unity package TAR")
                read+=available
            }
        }
        var hasAssetRecord=false
        while(true){
            consume(header,BLOCK)
            if(header.all{it==0.toByte()}){
                consume(header,BLOCK)
                check(hasAssetRecord&&header.all{it==0.toByte()}){"Unity package is missing asset records or the TAR terminator"}
                // Finish gzip verification, including its CRC/trailer. TAR
                // permits only zero padding after the two end blocks.
                while(true){
                    active()
                    val read=input.read(buffer)
                    if(read<0)return
                    check(read>0&&(0 until read).all{buffer[it]==0.toByte()}){"Unexpected data after Unity package TAR"}
                }
            }
            val checksum=header.indices.sumOf{index->
                if(index in 148..155)32 else header[index].toInt() and 255
            }
            check(number(header,148,8,false)==checksum.toLong()){"Invalid Unity package TAR header checksum"}
            val size=number(header,124,12,true)
            val name=String(header,0,100,Charsets.UTF_8).substringBefore('\u0000')
            if(size>0L&&header[156] in byteArrayOf(0,'0'.code.toByte())&&assetRecord.matches(name))
                hasAssetRecord=true
            var remaining=size
            while(remaining>0){
                val count=minOf(remaining,buffer.size.toLong()).toInt()
                consume(buffer,count)
                remaining-=count
            }
            consume(buffer,((-size) and (BLOCK-1).toLong()).toInt())
        }
    }
}
