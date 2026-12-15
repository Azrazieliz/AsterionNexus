package com.asterion.nexus

import java.io.*
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater

/** E04's streaming publication codec. One full straight-alpha RGBA picture
 * per control, absolute clock 1/fps; no timing quantization, endpoint
 * duplication or accumulated blend. Only an explicit owner export has
 * infinite play count; an ordinary project take must always play once. */
internal class NexusAnimationFrames(val w:Int,val h:Int,val count:Int,val fps:Int,val repeating:Boolean=false) {
    private val plays=if(repeating)0 else 1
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

    fun write(file:File,admit:(Long)->Unit={},render:(Writer)->Unit):ByteArray =
        emit(file,admit,null,render)

    /** An unpublished repeat derivative can resume at an authenticated
     * whole-chunk boundary. The caller owns the private unlinked stage and
     * signs a rolling picture hash only after the supplied sync completes. */
    class Resume(val through:Int,val extent:Long,val observe:(ByteArray)->Unit,
                 val verify:()->Unit,val checkpoint:(Int,Long,()->Unit)->Unit)
    fun resume(file:File,admit:(Long)->Unit,prior:Resume,render:(Writer)->Unit):ByteArray{
        require(repeating&&prior.through in 0..count&&prior.extent in 0..limit&&
            (prior.through==0)==(prior.extent==0L))
        return emit(file,admit,prior,render)
    }
    private fun emit(file:File,admit:(Long)->Unit,prior:Resume?,render:(Writer)->Unit):ByteArray {
        val digest=MessageDigest.getInstance("SHA-256")
        var frame=prior?.through?:0
        if(prior!=null&&frame>0){
            require(file.length()==prior.extent)
            DataInputStream(BufferedInputStream(file.inputStream())).use{input->
                Reader(input,ByteArray(32)).use{prefix->
                    repeat(frame){
                        val rgba=prefix.next()
                        digest.update(rgba)
                        prior.observe(rgba)
                    }
                    require(input.read()==-1){"The last repeat frame did not end on a full chunk"}
                    prior.verify()
                }
            }
        }
        val begin=if(frame==0)signature.size.toLong() else checkNotNull(prior).extent
        admit(begin)
        FileOutputStream(file,frame>0).use{fd->
            val output=DataOutputStream(BufferedOutputStream(fd))
            var encoded=begin
            fun chunk(type:String,body:ByteArray){
                encoded=Math.addExact(encoded,body.size.toLong()+12L)
                admit(encoded)
                val tag=type.toByteArray(Charsets.US_ASCII)
                output.writeInt(body.size);output.write(tag);output.write(body);output.writeInt(checksum(tag,body))
            }
            if(frame==0){
                output.write(signature)
                chunk("IHDR",block{writeInt(w);writeInt(h);writeByte(8);writeByte(6);repeat(3){writeByte(0)}})
                chunk("acTL",block{writeInt(count);writeInt(plays)})
            }
            var ordinal=if(frame==0)0L else 2L*frame-1L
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
                if(prior!=null){
                    prior.observe(bytes)
                    prior.checkpoint(frame,encoded){output.flush();fd.fd.sync()}
                }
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
        open(file,expected).use{reader->
            repeat(count){check();reader.next()}
            reader.finish()
        }
    }

    /** The same strict streaming decoder is used for preview and replay of
     * protected cuts. A publication may not commit before finish() succeeds. */
    fun open(file:File,expected:ByteArray):Reader{
        require(file.length() in 1..limit&&expected.size==32)
        val input=DataInputStream(BufferedInputStream(file.inputStream()))
        try{return Reader(input,expected.copyOf())}
        catch(e:Throwable){input.close();throw e}
    }
    inner class Reader internal constructor(private val input:DataInputStream,private val expected:ByteArray):Closeable{
        private val digest=MessageDigest.getInstance("SHA-256")
        private val pixels=ByteArray(raw+1)
        private var sequence=0L
        private var frame=0
        private var seeking=false
        internal var offset=signature.size.toLong()
            private set
        private fun chunk(tag:String,minimum:Int,maximum:Int=minimum):ByteArray {
            val n=input.readInt();require(n in minimum..maximum)
            val type=ByteArray(4).also{input.readFully(it)}
            require(type.contentEquals(tag.toByteArray(Charsets.US_ASCII)))
            val bytes=ByteArray(n).also{input.readFully(it)}
            require(input.readInt()==checksum(type,bytes))
            offset=Math.addExact(offset,n.toLong()+12)
            return bytes
        }
        private fun fields(name:String,n:Int)=DataInputStream(ByteArrayInputStream(chunk(name,n)))
        init{
            require(ByteArray(8).also{input.readFully(it)}.contentEquals(signature))
            fields("IHDR",13).run {
                require(readInt()==w&&readInt()==h&&readUnsignedByte()==8&&readUnsignedByte()==6)
                repeat(3){require(readByte().toInt()==0)}
            }
            fields("acTL",8).run{require(readInt()==count&&readInt()==plays)}
        }
        /** Only for an in-process index made by a completed strict pass.
         * A positioned reader cannot provide whole-take assurance. */
        internal fun position(first:Int,at:Long,check:()->Unit){
            require(!seeking&&frame==0&&first in 0 until count&&at in offset..limit)
            seeking=true
            while(offset<at){
                check()
                val n=input.skip(at-offset)
                require(n in 1..at-offset){"The indexed frame no longer exists."}
                offset+=n
            }
            frame=first
            sequence=if(first==0)0L else 2L*first-1L
        }
        fun next(png:((ByteArray)->Unit)?=null):ByteArray {
            require(frame<count)
            fields("fcTL",26).run{
                require(readInt()==(sequence++).toInt()&&readInt()==w&&readInt()==h&&readLong()==0L)
                require(readUnsignedShort()==1&&readUnsignedShort()==fps&&readUnsignedShort()==0)
            }
            val start=if(frame==0)0 else 4
            val data=chunk(if(frame==0)"IDAT" else "fdAT",start+1,bound+start)
            if(start!=0)require(DataInputStream(ByteArrayInputStream(data)).readInt()==(sequence++).toInt())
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
            val result=ByteArray(stride)
            repeat(h){y->
                val offset=y*(4*w+1)
                require(pixels[offset].toInt()==0)
                pixels.copyInto(result,4*w*y,offset+1,offset+1+4*w)
            }
            if(png!=null){
                // One full SOURCE sample per APNG frame. Rewrap its checked
                // zlib stream, excluding fdAT sequence numbers. No raster
                // conversion or another compression pass changes the picture.
                val compressed=if(start==0)data else data.copyOfRange(start,data.size)
                png(block{
                    fun atom(type:String,body:ByteArray){
                        val tag=type.toByteArray(Charsets.US_ASCII)
                        writeInt(body.size);write(tag);write(body);writeInt(checksum(tag,body))
                    }
                    write(signature)
                    atom("IHDR",block{writeInt(w);writeInt(h);writeByte(8);writeByte(6);repeat(3){writeByte(0)}})
                    atom("IDAT",compressed)
                    atom("IEND",byteArrayOf())
                })
            }
            digest.update(result)
            frame++
            return result
        }
        fun finish(){
            require(!seeking&&frame==count)
            chunk("IEND",0);require(input.read()==-1)
            require(MessageDigest.isEqual(expected,digest.digest())){"Published animation differs from the directed frame sequence"}
        }
        override fun close()=input.close()
    }
}
