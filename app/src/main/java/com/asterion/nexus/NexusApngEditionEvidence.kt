package com.asterion.nexus

import java.io.DataInputStream
import java.io.File
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.CRC32

/** Exact APNG chunk-reframing equality only. Complete zlib streams are
 * byte-identical per frame (and fallback poster), all other chunk content
 * and order unchanged except required animation sequence renumbering.
 * Decode/reopen every animation frame separately through ordinary renderer
 * before admitting retirement. No recompression or visible-only equivalence. */
internal object NexusApngEditionEvidence {
    const val METHOD="same-member-apng-exact-streams-timeline-metadata-smaller/1"
    data class Proof(val width:Int,val height:Int,val frames:Long,val plays:Long,val digest:String)
    private val signature=byteArrayOf(-119,80,78,71,13,10,26,10)
    private fun md()=MessageDigest.getInstance("SHA-256")
    private fun MessageDigest.number(n:Long)=update(ByteBuffer.allocate(8).putLong(n).array())
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("APNG verification paused")}
    private fun u32(b:ByteArray,at:Int=0)=ByteBuffer.wrap(b,at,4).int.toLong() and 0xffffffffL
    private fun inspect(file:File,stop:()->Boolean):Proof=DataInputStream(file.inputStream().buffered()).use{input->
        val max=file.length();var offset=8L;val sig=ByteArray(8);input.readFully(sig);require(sig.contentEquals(signature))
        val digest=md();var stream:MessageDigest?=null;var streamType="";var streamBytes=0L
        var width=0;var height=0;var declared=0L;var plays=0L;var frames=0L;var sequence=0L
        var seenIdat=false;var idatClosed=false;var frameData=false;var frameClosed=false;var ended=false
        val buf=ByteArray(64*1024)
        fun finishStream(){
            val s=stream?:return
            require(streamBytes>0)
            digest.update(streamType.toByteArray(Charsets.US_ASCII));digest.number(streamBytes);digest.update(s.digest())
            if(streamType=="IDAT")idatClosed=true
            if(streamType=="fdAT")frameClosed=true
            stream=null;streamType="";streamBytes=0L
        }
        while(offset<max){
            active(stop)
            require(max-offset>=12)
            val length=input.readInt().toLong() and 0xffffffffL
            val tag=ByteArray(4);input.readFully(tag);val type=tag.toString(Charsets.US_ASCII)
            require(type.matches(Regex("[A-Za-z]{4}"))&&length<=Int.MAX_VALUE&&length<=max-offset-12)
            require(width!=0||type=="IHDR")
            val crc=CRC32();crc.update(tag)
            if(type!=streamType)finishStream()
            fun read(n:Int):ByteArray=ByteArray(n).also{input.readFully(it);crc.update(it)}
            fun sequence(){require(u32(read(4))==sequence&&sequence<=0xffffffffL);sequence++}
            fun consume(n:Long,target:MessageDigest){
                var left=n
                while(left>0){active(stop);val count=minOf(left,buf.size.toLong()).toInt();input.readFully(buf,0,count)
                    crc.update(buf,0,count);target.update(buf,0,count);left-=count}
            }
            if(type=="IDAT"||type=="fdAT"){
                require(declared>0)
                val skip=if(type=="fdAT")4L else 0L
                require(length>=skip)
                if(type=="IDAT"){
                    require(!idatClosed&&frames<=1);seenIdat=true
                    if(frames==1L)frameData=true
                }else{
                    require(seenIdat&&frames>0&&!frameClosed&&(!frameData||streamType=="fdAT"));sequence();frameData=true
                }
                if(stream==null){stream=md();streamType=type}
                consume(length-skip,checkNotNull(stream));streamBytes=Math.addExact(streamBytes,length-skip)
            }else{
                digest.update(tag)
                when(type){
                    "IHDR"->{require(width==0&&offset==8L&&length==13L);val b=read(13)
                        width=ByteBuffer.wrap(b).int;height=ByteBuffer.wrap(b,4,4).int
                        require(width>0&&height>0);digest.number(length);digest.update(b)}
                    "acTL"->{require(declared==0L&&!seenIdat&&frames==0L&&length==8L)
                        val b=read(8);declared=u32(b);plays=u32(b,4);require(declared>=2);digest.number(length);digest.update(b)}
                    "fcTL"->{require(declared>0&&frames<declared&&length==26L&&(frames==0L||frameData));sequence()
                        val b=read(22);val w=u32(b);val h=u32(b,4);val x=u32(b,8);val y=u32(b,12)
                        require(w>0&&h>0&&x+w<=width.toLong()&&y+h<=height.toLong()&&b[20].toInt() in 0..2&&b[21].toInt() in 0..1)
                        if(frames==0L&&!seenIdat)require(w==width.toLong()&&h==height.toLong()&&x==0L&&y==0L)
                        frames++;frameData=false;frameClosed=false;digest.number(22);digest.update(b)}
                    "IEND"->{require(length==0L&&seenIdat&&frames==declared&&frameData);digest.number(0);ended=true}
                    else->{require(type=="PLTE"||type[0].isLowerCase()&&(type[3].isLowerCase()||type in setOf("tRNS","gAMA","cHRM","sRGB","iCCP","sBIT","pHYs","bKGD","tIME","hIST","sPLT","eXIf")));digest.number(length);consume(length,digest)}
                }
            }
            require((input.readInt().toLong() and 0xffffffffL)==crc.value)
            offset=Math.addExact(offset,length+12)
            if(ended)break
        }
        require(ended&&offset==max&&input.read()==-1)
        Proof(width,height,frames,plays,digest.digest().joinToString(""){"%02x".format(it)})
    }
    fun improvement(prior:File,next:File,stop:()->Boolean):Proof?{
        if(next.length()>=prior.length())return null
        return try{
            val a=inspect(prior,stop);val b=inspect(next,stop)
            b.takeIf{a==b}
        }catch(e:InterruptedIOException){throw e}
        catch(e:InterruptedException){Thread.currentThread().interrupt();throw InterruptedIOException("APNG verification paused")}
        catch(_:Exception){null}
    }
}
