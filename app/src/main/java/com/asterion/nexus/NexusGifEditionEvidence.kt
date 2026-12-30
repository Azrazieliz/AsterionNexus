package com.asterion.nexus

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest

/** Compare complete GIF rendering semantics, not an extracted thumbnail,
 * compressed byte similarity or a declared frame count. Header/logical
 * screen, both palette types, every control/extension sub-block, frame
 * rectangles/interlace/disposal/transparency and loop metadata are exact.
 * Only LZW encoding and image-data sub-block partition may differ. The
 * complete decoded palette-index sequence of each frame is independently
 * streamed into the digest, using a fixed GIF dictionary, never full frames. */
internal object NexusGifEditionEvidence {
    const val METHOD="gif-exact-decoded-frames-timeline-smaller-storage/1"
    data class Proof(val width:Int,val height:Int,val frames:Long,val delayCentiseconds:Long,val digest:String)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("GIF proof paused")}
    private fun DataInputStream.bytes(n:Int)=ByteArray(n).also{readFully(it)}
    private fun ByteArray.u(i:Int)=this[i].toInt() and 255
    private fun ByteArray.le(i:Int)=u(i)+256*u(i+1)
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it)}

    /** GIF image data sub-block boundaries are only transport framing.
     * Preserve every decoded index, reject a truncated or surplus stream.
     * Padding bits after the end code are accepted only when zero, rather
     * than silently dropping a potentially authored trailer. */
    private class Bits(private val input:DataInputStream){
        private var remaining=0
        private var ended=false
        private var value=0
        private var bits=0
        private fun octet():Int{
            if(ended)return -1
            if(remaining==0){
                remaining=input.readUnsignedByte()
                if(remaining==0){ended=true;return -1}
            }
            remaining--;return input.readUnsignedByte()
        }
        fun code(width:Int):Int{
            while(bits<width){
                val n=octet();require(n>=0){"GIF LZW code missing"}
                value=value or (n shl bits);bits+=8
            }
            val code=value and ((1 shl width)-1)
            value=value ushr width;bits-=width
            return code
        }
        fun finish(){
            require(value==0&&octet()==-1){"Unverified trailing GIF image data"}
        }
    }

    private fun pixels(input:DataInputStream,minimum:Int,palette:Int,expected:Long,stop:()->Boolean):ByteArray {
        require(minimum in 2..8&&palette in 2..256&&expected>0)
        val clear=1 shl minimum;val end=clear+1;val firstCode=end+1
        val stream=Bits(input)
        val prefix=IntArray(4096);val suffix=ByteArray(4096);val stack=ByteArray(4096)
        var width=minimum+1;var slot=firstCode;var previous=-1;var previousFirst=-1
        var started=false;var emitted=0L
        val digest=MessageDigest.getInstance("SHA-256")
        val block=ByteArray(64*1024);var used=0
        fun emit(index:Int){
            require(index in 0 until palette&&emitted<expected){"GIF palette index or image extent changed"}
            block[used++]=index.toByte();emitted++
            if(used==block.size){active(stop);digest.update(block);used=0}
        }
        fun decode(code:Int):Int{
            var n=code;var depth=0
            while(n>=clear){
                require(n in firstCode until slot&&depth<stack.size){"GIF LZW dictionary out of bounds"}
                stack[depth++]=suffix[n]
                val next=prefix[n];require(next<n){"GIF LZW dictionary cycle"}
                n=next
            }
            emit(n)
            for(i in depth-1 downTo 0)emit(stack[i].toInt() and 255)
            return n
        }
        while(true){
            active(stop)
            val code=stream.code(width)
            if(!started){require(code==clear){"GIF LZW missing initial clear"};started=true}
            if(code==clear){width=minimum+1;slot=firstCode;previous=-1;previousFirst=-1;continue}
            if(code==end){
                require(emitted==expected){"GIF frame has incomplete decoded content"}
                stream.finish();digest.update(block,0,used);return digest.digest()
            }
            val first=if(code==slot&&previous>=0&&slot<4096){
                val value=decode(previous)
                require(value==previousFirst);emit(previousFirst);value
            }else{
                require(code<clear||code in firstCode until slot){"Invalid GIF LZW code"}
                decode(code)
            }
            if(previous>=0&&slot<4096){
                prefix[slot]=previous;suffix[slot]=first.toByte();slot++
                if(slot==(1 shl width)&&width<12)width++
            }
            previous=code;previousFirst=first
        }
    }

    private fun inspect(file:File,stop:()->Boolean):Proof{
        val digest=MessageDigest.getInstance("SHA-256")
        DataInputStream(file.inputStream().buffered()).use{input->
            val header=input.bytes(6);val version=header.toString(Charsets.US_ASCII)
            require(version=="GIF87a"||version=="GIF89a")
            digest.update(header)
            val screen=input.bytes(7);digest.update(screen)
            val width=screen.le(0);val height=screen.le(2);val screenFlags=screen.u(4)
            require(width>0&&height>0)
            val global=if(screenFlags and 128!=0)1 shl ((screenFlags and 7)+1)else 0
            if(global>0){require(screen.u(5)<global);digest.update(input.bytes(global*3))}
            var frames=0L;var duration=0L;var delay=0L;var transparent:Int?=null;var pending=false
            fun literalBlocks(first:Int?=null){
                var count=input.readUnsignedByte()
                if(first!=null)require(count==first)
                while(count>0){
                    active(stop);digest.update(count.toByte());digest.update(input.bytes(count))
                    count=input.readUnsignedByte()
                }
                digest.update(0.toByte())
            }
            while(true){
                active(stop)
                val tag=input.readUnsignedByte();digest.update(tag.toByte())
                when(tag){
                    0x3b->{
                        require(!pending&&frames>=2&&input.read()==-1){"Incomplete or non-animated GIF"}
                        return Proof(width,height,frames,duration,hex(digest.digest()))
                    }
                    0x21->{
                        require(version=="GIF89a"){"Unqualified GIF extension version"}
                        val label=input.readUnsignedByte();digest.update(label.toByte())
                        when(label){
                            0xf9->{
                                require(!pending&&input.readUnsignedByte()==4)
                                val control=input.bytes(4)
                                require(input.readUnsignedByte()==0)
                                val flags=control.u(0)
                                require(flags and 0xe0==0&&(flags shr 2 and 7)<=3)
                                digest.update(4.toByte());digest.update(control);digest.update(0.toByte())
                                delay=control.le(1).toLong()
                                transparent=if(flags and 1!=0)control.u(3)else null
                                pending=true
                            }
                            0xff->literalBlocks(11) // loop or other exact application metadata
                            0xfe->literalBlocks() // exact comments, including sub-block boundaries
                            else->throw IOException("Unqualified GIF graphic or metadata extension")
                        }
                    }
                    0x2c->{
                        val image=input.bytes(9);digest.update(image)
                        val left=image.le(0);val top=image.le(2);val w=image.le(4);val h=image.le(6)
                        val flags=image.u(8)
                        require(w>0&&h>0&&left.toLong()+w<=width&&top.toLong()+h<=height&&flags and 0x18==0)
                        val local=if(flags and 128!=0)1 shl ((flags and 7)+1)else 0
                        if(local>0)digest.update(input.bytes(local*3))
                        val palette=if(local>0)local else global
                        require(palette>0&&transparent?.let{it<palette}!=false)
                        val minimum=input.readUnsignedByte()
                        // LZW minimum code size/sub-block boundaries are not
                        // presentation data. Actual full index sequence is.
                        digest.update(pixels(input,minimum,palette,Math.multiplyExact(w.toLong(),h.toLong()),stop))
                        frames=Math.addExact(frames,1L);duration=Math.addExact(duration,delay)
                        delay=0;transparent=null;pending=false
                    }
                    else->throw IOException("Unknown GIF rendering block")
                }
            }
        }
        throw IOException("Incomplete GIF")
    }

    fun improvement(prior:File,next:File,stop:()->Boolean):Proof?{
        if(next.length()>=prior.length())return null
        val a=inspect(prior,stop);val b=inspect(next,stop)
        return a.takeIf{a==b}
    }

    /** The actual platform animated drawable must also reopen the exact
     * container at its declared canvas. Full frame/timing equivalence is
     * established independently by the streamed decoder above. */
    fun platformReopens(file:File,proof:Proof):Boolean{
        val drawable=android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(file)){decoder,info,_->
            require(info.isAnimated&&info.size.width==proof.width&&info.size.height==proof.height)
            decoder.setOnPartialImageListener{false}
        }
        return drawable is android.graphics.drawable.AnimatedImageDrawable&&
            drawable.intrinsicWidth==proof.width&&drawable.intrinsicHeight==proof.height
    }
}
