package com.asterion.nexus

import android.os.CancellationSignal
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Inflater

/**
 * Read Studio's delivered file, not BitmapFactory's header or the colour-
 * managed preview. Each decoded channel must be identical to the completed
 * straight-RGBA raster, including alpha. A second stream, transform,
 * missing trailer or trailing bytes are not part of this writer's format.
 * This is transport integrity, not a visual quality or competence score.
 */
internal object NexusCanvasPngProof {
    private const val BLOCK=65536
    private const val SCHEMA="nexus.canvas-png-roundtrip/1"
    private val p=NexusCorpusProtocol
    private val signature=byteArrayOf(137.toByte(),80,78,71,13,10,26,10)
    private class Pixels(w:Int,h:Int,val capture:((ByteArray,Int,Int)->Unit)?){
        private val line=NexusFrameExtent.scanlineBytes(w)
        private var at=0
        private var left=Math.multiplyExact(line.toLong(),h.toLong())
        private val sha=MessageDigest.getInstance("SHA-256")
        fun take(source:ByteArray,count:Int){
            require(count<=left){"Too many decoded PNG scanlines"}
            left-=count
            var i=0
            while(i<count){
                if(at==0){
                    require(source[i++]==0.toByte()){"Unexpected progressive PNG filter"}
                    at=1
                }
                val n=minOf(count-i,line-at)
                sha.update(source,i,n)
                if(n>0)capture?.invoke(source,i,n)
                at=(at+n)%line
                i+=n
            }
        }
        fun end():String{
            require(left==0L&&at==0){"Incomplete progressive PNG scanlines"}
            return p.hex(sha.digest())
        }
    }

    fun read(file:File,width:Int,height:Int,rgba:String,encoded:String?,signal:CancellationSignal):JSONObject=
        read(file,width,height,rgba,encoded,signal::throwIfCanceled)

    fun read(file:File,width:Int,height:Int,rgba:String,encoded:String?,active:()->Unit):JSONObject=
        read(file,width,height,rgba,encoded,null,active)

    fun read(file:File,width:Int,height:Int,rgba:String,encoded:String?,capture:((ByteArray,Int,Int)->Unit)?,active:()->Unit):JSONObject{
        val extent=file.length()
        require(file.isFile&&file.absoluteFile==file.canonicalFile&&extent in 57L..NexusCanvasCapacity.encoded(width,height))
        val bytes=MessageDigest.getInstance("SHA-256")
        val actual=DataInputStream(DigestInputStream(file.inputStream().buffered(BLOCK),bytes)).use{input->
            val digest=decode(input,width,height,capture,active)
            require(input.read()==-1){"Trailing PNG bytes"}
            digest
        }
        val digest=p.hex(bytes.digest())
        require(file.length()==extent&&actual==rgba&&(encoded==null||digest==encoded)){
            "Published PNG bytes do not match the completed canvas"
        }
        return JSONObject().put("schema",SCHEMA).put("width",width).put("height",height)
            .put("rgbaSha256",rgba).put("encodedSha256",digest).put("bytes",extent)
    }

    /** Consume exactly one PNG. The caller owns both the stream and its
     * outer extent: an embedded GLB texture may have padding after IEND. */
    fun decode(input:DataInputStream,width:Int,height:Int,check:()->Unit):String=
        decode(input,width,height,null,check)

    fun decode(input:DataInputStream,width:Int,height:Int,capture:((ByteArray,Int,Int)->Unit)?,check:()->Unit):String{
        NexusCanvasCapacity.pixels(width,height)
        val pixels=Pixels(width,height,capture)
        val source=ByteArray(BLOCK);val dest=ByteArray(BLOCK)
        val type=ByteArray(4)
        val inflater=Inflater()
        try{
            input.readFully(source,0,8)
            require(signature.indices.all{source[it]==signature[it]})
            var first=true
            while(true){
                check()
                val n=input.readInt()
                require(n in 0..BLOCK){"Progressive PNG chunk exceeds the writer's block size"}
                input.readFully(type)
                input.readFully(source,0,n)
                val crc=CRC32();crc.update(type);crc.update(source,0,n)
                require(crc.value.toInt()==input.readInt()){"Corrupt progressive PNG block"}
                val name=String(type,Charsets.US_ASCII)
                if(first){
                    require(name=="IHDR"&&n==13)
                    val header=java.nio.ByteBuffer.wrap(source,0,13)
                    require(header.int==width&&header.int==height&&source[8]==8.toByte()&&source[9]==6.toByte()&&
                        (10..12).all{source[it]==0.toByte()}){"Unexpected progressive PNG format"}
                    first=false
                    continue
                }
                if(name=="IEND"){
                    require(n==0&&inflater.finished()){"Incomplete PNG stream"}
                    break
                }
                require(name=="IDAT"&&n>0&&inflater.needsInput()&&!inflater.finished()){"Unexpected progressive PNG payload"}
                inflater.setInput(source,0,n)
                while(!inflater.finished()){
                    check()
                    val produced=inflater.inflate(dest)
                    if(produced==0){
                        require(inflater.finished()||inflater.needsInput()&&!inflater.needsDictionary()){"Stalled PNG decoder"}
                        break
                    }
                    pixels.take(dest,produced)
                }
                require(inflater.remaining==0){"Extra compressed PNG data"}
            }
        }finally{inflater.end()}
        return pixels.end()
    }

    fun verify(proof:JSONObject,w:Int,h:Int,rgba:String,encoded:String,bytes:Long){
        require(proof.getString("schema")==SCHEMA&&proof.getInt("width")==w&&proof.getInt("height")==h&&
            p.sha.matches(encoded)&&proof.getString("encodedSha256")==encoded&&
            p.sha.matches(rgba)&&proof.getString("rgbaSha256")==rgba&&
            bytes in 57L..NexusCanvasCapacity.encoded(w,h)&&proof.getLong("bytes")==bytes){
            "Missing or changed progressive PNG evidence"
        }
    }

    /** Stored in the signed paired observation and rechecked before replay. */
    fun requireBound(canvas:JSONObject,w:Int,h:Int){
        require(canvas.getInt("width")==w&&canvas.getInt("height")==h)
        val proof=canvas.getJSONObject("progressivePng")
        verify(proof,w,h,canvas.getString("rgbaSha256"),proof.getString("encodedSha256"),proof.getLong("bytes"))
    }
}
