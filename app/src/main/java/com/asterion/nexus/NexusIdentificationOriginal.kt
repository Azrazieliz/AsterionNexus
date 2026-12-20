package com.asterion.nexus

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** One bounded pass over the selected original. The extra byte at the
 * admission boundary witnesses oversize without reading an unbounded suffix. */
internal object NexusIdentificationOriginal {
    private const val BLOCK=65536
    data class Copy(val size:Long,val digest:ByteArray)

    fun copy(input:InputStream,output:OutputStream,maximum:Long,check:()->Unit,
             beforeWrite:(Long,Int)->Unit):Copy {
        require(maximum>0)
        val digest=MessageDigest.getInstance("SHA-256")
        val bytes=ByteArray(BLOCK)
        var copied=0L
        while(true){
            check()
            val remaining=maximum-copied
            val wanted=if(remaining>=bytes.size)bytes.size else remaining.toInt()+1
            val count=input.read(bytes,0,wanted)
            check()
            if(count==-1)break
            require(count in 1..wanted){"Could not read the selected original."}
            require(count<=remaining){"This edition accepts at most $maximum original bytes. No thumbnail was substituted."}
            beforeWrite(copied,count)
            output.write(bytes,0,count)
            digest.update(bytes,0,count)
            copied+=count
        }
        check()
        return Copy(copied,digest.digest())
    }
}
