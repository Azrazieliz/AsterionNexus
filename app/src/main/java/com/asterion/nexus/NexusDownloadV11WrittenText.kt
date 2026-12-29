package com.asterion.nexus

import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.PushbackInputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** A typed, explicitly selected UTF text source, not a generic HTML/error
 * response. Physical text integrity is verified here; B04 still requires
 * complete actual English reading conversion before publication. */
internal object NexusDownloadV11WrittenText {
    private fun encoding(bytes:ByteArray,count:Int):Pair<Charset,Int> = when{
        count>=3&&bytes[0]==0xef.toByte()&&bytes[1]==0xbb.toByte()&&bytes[2]==0xbf.toByte()->Charsets.UTF_8 to 3
        count>=2&&bytes[0]==0xff.toByte()&&bytes[1]==0xfe.toByte()->Charsets.UTF_16LE to 2
        count>=2&&bytes[0]==0xfe.toByte()&&bytes[1]==0xff.toByte()->Charsets.UTF_16BE to 2
        else->Charsets.UTF_8 to 0
    }
    private fun decoder(charset:Charset)=charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    private fun accepted(c:Char)=!c.isISOControl()||c in setOf('\n','\r','\t')
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Written original paused")}
    private fun notAccessPage(value:String):Boolean{
        val prefix=value.trimStart().lowercase(java.util.Locale.ROOT)
        return listOf("<!doctype html","<html","<head","<body","<script","<?xml").none(prefix::startsWith)&&
            !Regex("""(?is)^\s*(?:access denied|unauthorized|forbidden|not found|service unavailable|too many requests)\s*[.!]?\s*$""").matches(prefix)
    }
    internal fun prefix(bytes:ByteArray,count:Int):Boolean{
        if(count<=0)return false
        val (charset,skip)=encoding(bytes,count)
        val input=ByteBuffer.wrap(bytes,skip,count-skip)
        val out=CharBuffer.allocate(count)
        val status=decoder(charset).decode(input,out,false)
        if(status.isError)return false
        out.flip()
        val value=out.toString()
        return value.all(::accepted)&&notAccessPage(value)
    }
    fun replacement(input:BufferedInputStream,extent:Long,stop:()->Boolean){
        val window=32*1024
        val target=if(extent in 1L until window.toLong())extent.toInt()+1 else window
        val bytes=ByteArray(target);var count=0
        input.mark(target+1)
        while(count<target){
            active(stop)
            val n=input.read(bytes,count,target-count)
            if(n<0)break;if(n==0)throw IOException("Written source did not advance")
            count+=n
        }
        require(count>0&&(extent<0||count.toLong()==minOf(extent,window.toLong()))&&prefix(bytes,count)){
            "Selected written original is not the expected complete UTF text stream"
        }
        input.reset();active(stop)
    }
    fun verify(file:File,stop:()->Boolean){
        val head=file.inputStream().use{it.readNBytes(32*1024)}
        require(prefix(head,head.size)){"Written source is not readable UTF text"}
        val stream=PushbackInputStream(file.inputStream().buffered(),3)
        stream.use{raw->
            val start=raw.readNBytes(3)
            val (charset,skip)=encoding(start,start.size)
            if(start.size>skip)raw.unread(start,skip,start.size-skip)
            java.io.InputStreamReader(raw,decoder(charset)).use{reader->
                val chars=CharArray(32*1024);var content=false
                val opening=StringBuilder(512)
                while(true){
                    active(stop)
                    val n=reader.read(chars);if(n<0)break;if(n==0)continue
                    for(i in 0 until n){
                        val ch=chars[i];require(accepted(ch)){"Written source contains nontext controls"}
                        if(!ch.isWhitespace())content=true
                        if(content&&opening.length<512)opening.append(ch)
                    }
                }
                require(content&&notAccessPage(opening.toString())){"Written source has no actual text or returned an access page"}
            }
        }
    }
}
