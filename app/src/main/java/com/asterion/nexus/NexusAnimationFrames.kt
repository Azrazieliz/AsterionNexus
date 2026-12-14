package com.asterion.nexus

import java.io.*
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater

/** E04's streaming publication codec. One full straight-alpha RGBA picture
 * per control, absolute clock 1/fps; no timing quantization, endpoint
 * duplication, accumulated blend, or promise of an authored loop. */
internal class NexusAnimationFrames(val w:Int,val h:Int,val count:Int,val fps:Int) {
    val stride=Math.multiplyExact(Math.multiplyExact(w,h),4)
    private val raw=Math.addExact(stride,h)
    // Includes zlib worst-case overhead even for incompressible filtered rows.
    private val bound=Math.addExact(raw,Math.addExact(raw/8,128))
    val limit=Math.addExact(128L,Math.multiplyExact(count.toLong(),bound.toLong()+64L))
    private val signature=byteArrayOf(-119,80,78,71,13,10,26,10)

    init {
        require(w>0&&h>0&&count>0&&fps in 1..65535)
        require(bound<Int.MAX_VALUE-4)
    }
    private fun block(action:DataOutputStream.()->Unit):ByteArray {
        val bytes=ByteArrayOutputStream()
        DataOutputStream(bytes).use(action)
        return bytes.toByteArray()
    }
    private fun checksum(tag:ByteArray,body:ByteArray)=CRC32().apply{update(tag);update(body)}.value.toInt()

    class Writer internal constructor(private val append:(ByteArray)->Unit) {
        fun frame(bytes:ByteArray)=append(bytes)
    }

    fun write(file:File,render:(Writer)->Unit):ByteArray {
        val digest=MessageDigest.getInstance("SHA-256")
        FileOutputStream(file).use{fd->
            val output=DataOutputStream(BufferedOutputStream(fd))
            fun chunk(type:String,body:ByteArray){
                val tag=type.toByteArray(Charsets.US_ASCII)
                output.writeInt(body.size);output.write(tag);output.write(body);output.writeInt(checksum(tag,body))
            }
            output.write(signature)
            chunk("IHDR",block{writeInt(w);writeInt(h);writeByte(8);writeByte(6);repeat(3){writeByte(0)}})
            chunk("acTL",block{writeInt(count);writeInt(1)})
            var ordinal=0L
            var frame=0
            render(Writer{bytes->
                require(frame<count&&bytes.size==stride)
                chunk("fcTL",block{
                    writeInt((ordinal++).toInt());writeInt(w);writeInt(h);writeLong(0L)
                    writeShort(1);writeShort(fps);writeShort(0)
                })
                val data=ByteArrayOutputStream()
                if(frame!=0)DataOutputStream(data).writeInt((ordinal++).toInt())
                DeflaterOutputStream(data).use{z->
                    for(y in 0 until h){z.write(0);z.write(bytes,y*4*w,4*w)}
                }
                require(data.size()<=bound+4)
                chunk(if(frame==0)"IDAT" else "fdAT",data.toByteArray())
                digest.update(bytes);frame++
            })
            require(frame==count){"Animation stopped before the final frame"}
            chunk("IEND",byteArrayOf())
            output.flush();fd.fd.sync()
        }
        return digest.digest()
    }

    /** Parse actual persisted chunks, CRCs, decoded bytes and all clock words.
     * This is deterministic format readback, not independent artistic review. */
    fun readback(file:File,expected:ByteArray,check:()->Unit){
        require(file.length() in 1..limit)
        val digest=MessageDigest.getInstance("SHA-256")
        DataInputStream(BufferedInputStream(file.inputStream())).use{input->
            fun chunk(tag:String,minimum:Int,maximum:Int=minimum):ByteArray {
                val n=input.readInt();require(n in minimum..maximum)
                val type=ByteArray(4).also{input.readFully(it)}
                require(type.contentEquals(tag.toByteArray(Charsets.US_ASCII)))
                val bytes=ByteArray(n).also{input.readFully(it)}
                require(input.readInt()==checksum(type,bytes))
                return bytes
            }
            fun fields(name:String,n:Int)=DataInputStream(ByteArrayInputStream(chunk(name,n)))
            require(ByteArray(8).also{input.readFully(it)}.contentEquals(signature))
            fields("IHDR",13).run {
                require(readInt()==w&&readInt()==h&&readUnsignedByte()==8&&readUnsignedByte()==6)
                repeat(3){require(readByte().toInt()==0)}
            }
            fields("acTL",8).run{require(readInt()==count&&readInt()==1)}
            var next=0L
            val pixels=ByteArray(raw+1)
            repeat(count){frame->
                check()
                fields("fcTL",26).run{
                    require(readInt()==(next++).toInt()&&readInt()==w&&readInt()==h&&readLong()==0L)
                    require(readUnsignedShort()==1&&readUnsignedShort()==fps&&readUnsignedShort()==0)
                }
                val start=if(frame==0)0 else 4
                val data=chunk(if(frame==0)"IDAT" else "fdAT",start+1,bound+start)
                if(start!=0)require(DataInputStream(ByteArrayInputStream(data)).readInt()==(next++).toInt())
                val inflater=Inflater()
                try{
                    inflater.setInput(data,start,data.size-start)
                    var n=0
                    while(!inflater.finished()){
                        val decoded=inflater.inflate(pixels,n,pixels.size-n)
                        require(decoded>0||inflater.finished());n+=decoded;require(n<=raw)
                    }
                    require(n==raw&&inflater.remaining==0)
                }finally{inflater.end()}
                repeat(h){y->
                    val offset=y*(4*w+1)
                    require(pixels[offset].toInt()==0)
                    digest.update(pixels,offset+1,4*w)
                }
            }
            chunk("IEND",0);require(input.read()==-1)
        }
        require(MessageDigest.isEqual(expected,digest.digest())){"Published animation differs from the directed frame sequence"}
    }
}
