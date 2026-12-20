package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

class NexusStereoProjectionPixelsTest {
    private val w=16
    private val h=16
    private val transparent="0000000000000000"
    private val red="3f800000ed1734ff"
    private val blue="400000001237afff"

    private fun page(span:Int,rows:Int,vararg cells:String)=JSONObject().put("triangles",1)
        .put("projection",JSONObject().put("width",span).put("rows",rows).put("visibilityRgba",cells.joinToString("")))

    private fun sha(bytes:ByteArray)=NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun png(raster:ByteArray):ByteArray {
        val content=ByteArrayOutputStream()
        val out=DataOutputStream(content)
        fun chunk(name:String,data:ByteArray){
            val kind=name.toByteArray(Charsets.US_ASCII)
            val crc=CRC32().apply{update(kind);update(data)}
            out.writeInt(data.size);out.write(kind);out.write(data);out.writeInt(crc.value.toInt())
        }
        out.write(byteArrayOf(137.toByte(),80,78,71,13,10,26,10))
        val header=ByteArrayOutputStream()
        DataOutputStream(header).apply{writeInt(w);writeInt(h);write(byteArrayOf(8,6,0,0,0))}
        chunk("IHDR",header.toByteArray())
        val z=ByteArrayOutputStream()
        DeflaterOutputStream(z).use{dst->
            for(y in 0 until h){dst.write(0);dst.write(raster,y*w*4,w*4)}
        }
        chunk("IDAT",z.toByteArray())
        chunk("IEND",ByteArray(0))
        return content.toByteArray()
    }

    @Test fun visibilityOverlapAndTransparentMarginsSurviveExactPngPublication(){
        val dir=Files.createTempDirectory("nexus-stereo-pixels-").toRealPath().toFile()
        try{
            val raw=dir.resolve("view.rgba")
            val image=dir.resolve("view.png")
            val p=NexusStereoProjection(w,h){}
            RandomAccessFile(raw,"rw").use{
                p.append(page(2,2,red,transparent,red,red),2,5,2,2,it)
                p.append(page(2,2,blue,red,red,transparent),3,5,2,2,it)
                p.append(page(2,2,blue,transparent,red,blue),2,6,2,2,it)
            }
            val receipt=JSONObject()
            p.finish(raw,null,receipt)
            val data=raw.readBytes()
            assertEquals(w*h*4,data.size)
            fun px(x:Int,y:Int)=NexusCorpusProtocol.hex(data.copyOfRange((y*w+x)*4,(y*w+x+1)*4))
            assertEquals("00000000",px(2,4))
            assertEquals("ed1734ff",px(2,5))
            assertEquals("1237afff",px(3,5))
            assertEquals("ed1734ff",px(4,5))
            assertEquals("1237afff",px(2,6))
            assertEquals("ed1734ff",px(3,6))
            assertEquals("ed1734ff",px(2,7))
            assertEquals("1237afff",px(3,7))
            assertEquals("00000000",px(2,8))
            assertEquals(7,receipt.getInt("observedPixels"))
            assertEquals(249,receipt.getInt("transparentPixels"))
            val expected=receipt.getString("rgbaSha256")
            assertEquals(sha(data),expected)
            image.writeBytes(png(data))
            val proof=NexusCanvasPngProof.read(image,w,h,expected,null){}
            NexusCanvasPngProof.verify(proof,w,h,expected,sha(image.readBytes()),image.length())
            val changed=data.clone()
            changed[(5*w+2)*4]=1
            image.writeBytes(png(changed))
            assertTrue(runCatching{NexusCanvasPngProof.read(image,w,h,expected,null){}}.exceptionOrNull() is IllegalArgumentException)
        }finally{dir.deleteRecursively()}
    }

    @Test fun interruptedProjectionCannotSupplyAnImageProof(){
        val dir=Files.createTempDirectory("nexus-stereo-stop-").toRealPath().toFile()
        try{
            var cancelled=false
            val p=NexusStereoProjection(w,h){if(cancelled)throw CancellationException()}
            val raw=dir.resolve("view.rgba")
            RandomAccessFile(raw,"rw").use{p.append(page(1,1,blue),3,5,1,1,it)}
            cancelled=true
            val receipt=JSONObject()
            assertTrue(runCatching{p.finish(raw,null,receipt)}.exceptionOrNull() is CancellationException)
            assertFalse(receipt.has("rgbaSha256"))
        }finally{dir.deleteRecursively()}
    }
}
