package com.asterion.nexus

import org.json.JSONArray
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Exact interleaved PCM24 and the pause preceding it; neither the WAV header
 * nor another phrase is part of this journal member. */
internal object NexusVoicePhraseAudio {
    private val p=NexusCorpusProtocol

    fun diskDigest(file:RandomAccessFile,start:Long,end:Long,block:ByteArray,check:()->Unit):String?{
        require(start>=44&&end>start&&block.isNotEmpty())
        check()
        if(file.length()<end)return null
        file.seek(start)
        val hash=MessageDigest.getInstance("SHA-256")
        var at=start
        try{
            while(at<end){
                check()
                val n=minOf(block.size.toLong(),end-at).toInt()
                file.readFully(block,0,n)
                hash.update(block,0,n)
                at+=n
            }
        }catch(_:EOFException){return null}
        return p.hex(hash.digest())
    }

    private fun encoded(start:Long,end:Long,silence:Long,samples:JSONArray,block:ByteArray,
                        check:()->Unit,accept:(Int)->Unit):String{
        val count=Math.addExact(silence,samples.length().toLong())
        require(start>=44&&silence>=0&&samples.length()>0&&block.size>=3&&
            end==Math.addExact(start,Math.multiplyExact(3L,count)))
        val hash=MessageDigest.getInstance("SHA-256")
        var at=0L
        while(at<count){
            check()
            val n=minOf((block.size/3).toLong(),count-at).toInt()
            for(i in 0 until n){
                val source=at+i-silence
                val x=if(source<0)0 else samples.getInt(source.toInt())
                require(x in -8388608..8388607)
                for(k in 0..2)block[3*i+k]=(x shr (8*k)).toByte()
            }
            check()
            val bytes=3*n
            hash.update(block,0,bytes)
            accept(bytes)
            at+=n
        }
        return p.hex(hash.digest())
    }

    fun write(file:RandomAccessFile,start:Long,end:Long,silence:Long,samples:JSONArray,block:ByteArray,
              check:()->Unit):String{
        file.seek(start)
        return encoded(start,end,silence,samples,block,check){file.write(block,0,it)}
            .also{require(file.filePointer==end)}
    }

    /** A legacy signed prefix can be interrupted while replacing its
     * unchanged sample-clock header; both exact representations still
     * identify the same PCM. No other header can adopt that journal. */
    fun resumeHeader(file:RandomAccessFile,header:ByteArray,legacy:ByteArray?,check:()->Unit){
        require(header.size==44&&(legacy==null||legacy.size==44))
        file.seek(0)
        val found=ByteArray(header.size).also(file::readFully)
        if(found.contentEquals(header))return
        require(legacy!=null&&found.contentEquals(legacy)){"The saved Voice edit has a different WAV clock."}
        check()
        file.seek(0);file.write(header)
    }

    /** A RIFF header change is not a changed performance. Compare only
     * the admitted sample ranges, excluding both takes' pauses and pad. */
    fun differs(a:File,at:Long,b:File,bt:Long,count:Long,check:()->Unit):Boolean{
        require(at>=44L&&bt>=44L&&count>0L)
        val left=ByteArray(32768)
        val right=ByteArray(left.size)
        RandomAccessFile(a,"r").use{first->
            RandomAccessFile(b,"r").use{second->
                require(at<=first.length()-count&&bt<=second.length()-count)
                first.seek(at);second.seek(bt)
                var remaining=count
                while(remaining>0){
                    check()
                    val n=minOf(remaining,left.size.toLong()).toInt()
                    first.readFully(left,0,n);second.readFully(right,0,n)
                    check()
                    if(!java.util.Arrays.equals(left,0,n,right,0,n))return true
                    remaining-=n
                }
            }
        }
        return false
    }

    fun restore(file:RandomAccessFile,start:Long,end:Long,silence:Long,samples:JSONArray,block:ByteArray,
                expected:String,check:()->Unit,authorize:()->Unit){
        require(p.sha.matches(expected))
        // Do not write anything if the native replay differs. The existing
        // checkpoint and any good neighbouring phrases remain authoritative.
        require(encoded(start,end,silence,samples,block,check){}==expected){
            "The original Voice samples could not be reproduced. The saved progress was kept."
        }
        authorize()
        check()
        require(write(file,start,end,silence,samples,block,check)==expected)
        file.fd.sync()
        require(diskDigest(file,start,end,block,check)==expected){
            "The restored phrase could not be verified on disk. Resume the same take."
        }
    }
}
