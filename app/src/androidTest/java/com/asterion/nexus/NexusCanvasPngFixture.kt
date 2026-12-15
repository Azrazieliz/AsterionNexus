package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import java.io.File
import java.security.MessageDigest

/** Opt-in device fixture: independent of learned models and the gallery. */
internal object NexusCanvasPngFixture {
    fun verify(c:Context){
        val raw=File.createTempFile("png-pixels-", ".rgba",c.cacheDir).canonicalFile
        val png=File.createTempFile("png-encoded-", ".png",c.cacheDir).canonicalFile
        val w=4097;val h=19;val signal=CancellationSignal()
        val p=NexusCorpusProtocol
        try{
            val bytes=ByteArray(w*h*4)
            java.util.Random(741).nextBytes(bytes)
            raw.writeBytes(bytes)
            NexusProgressiveCanvas.encodeRaw(raw,png,w,h,signal)
            val sha=p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
            val encoded=png.readBytes()
            val wire=p.hex(MessageDigest.getInstance("SHA-256").digest(encoded))
            val proof=NexusCanvasPngProof.read(png,w,h,sha,wire,signal)
            check(proof.getLong("bytes")==png.length())
            java.io.DataInputStream((encoded+byteArrayOf(23)).inputStream()).use{input->
                val reopened=NexusCanvasPngProof.decode(input,w,h){signal.throwIfCanceled()}
                NexusCanvasPngProof.verify(proof,w,h,reopened,wire,png.length())
                check(input.read()==23)
            }
            fun rejects(pixel:String=sha,x:Int=w,y:Int=h){
                check(runCatching{NexusCanvasPngProof.read(png,x,y,pixel,null,signal)}.isFailure)
            }
            rejects("0".repeat(64));rejects(x=h,y=w)
            png.appendBytes(byteArrayOf(0));rejects()
            png.writeBytes(encoded.copyOf(encoded.size-1));rejects()
            encoded[41]=(encoded[41].toInt() xor 1).toByte()
            png.writeBytes(encoded);rejects()
        }finally{png.delete();raw.delete()}
    }
}
