package com.asterion.nexus

import android.util.AtomicFile
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest

/** A durable translation cursor is not proof of its part bytes. A part and
 * its exact source/revision receipt must both be committed before progress
 * advances. Output is verified during copying, not by trusting file names. */
internal object NexusTranslationCheckpoint {
    data class Identity(val sourceSha:String,val revision:String,val index:Int,val member:String){
        init{
            require(sourceSha.matches(Regex("[0-9a-f]{64}"))&&revision.isNotBlank()&&index>=0&&member.isNotBlank())
        }
    }
    class Invalid(val index:Int,detail:String,cause:Throwable?=null):IOException(detail,cause)

    private fun hex(bytes:ByteArray)=bytes.joinToString(""){b->"%02x".format(b.toInt() and 255)}
    private fun data(work:File,id:Identity)=AtomicFile(File(work,"part-"+id.index))
    private fun receipt(work:File,id:Identity)=AtomicFile(File(work,"part-"+id.index+".receipt.json"))
    private fun atomic(file:AtomicFile,bytes:ByteArray){
        val out=file.startWrite()
        try{out.write(bytes);file.finishWrite(out)}
        catch(e:Exception){file.failWrite(out);throw e}
    }
    fun write(work:File,id:Identity,text:String){
        val bytes=text.toByteArray(Charsets.UTF_8)
        val hash=hex(MessageDigest.getInstance("SHA-256").digest(bytes))
        val proof=JSONObject().put("schema","nexus.translation-part/1")
            .put("source",id.sourceSha).put("revision",id.revision)
            .put("index",id.index).put("member",id.member)
            .put("bytes",bytes.size.toLong()).put("sha256",hash)
        atomic(data(work,id),bytes)
        atomic(receipt(work,id),proof.toString().toByteArray(Charsets.UTF_8))
    }
    private fun proof(work:File,id:Identity):JSONObject{
        try{
            val bytes=receipt(work,id).openRead().use{input->
                val out=ByteArrayOutputStream()
                val buffer=ByteArray(4096)
                while(true){
                    val n=input.read(buffer)
                    if(n<0)break
                    if(n==0||out.size()+n>64*1024)throw IOException("Invalid part receipt extent")
                    out.write(buffer,0,n)
                }
                out.toByteArray()
            }
            val row=JSONObject(bytes.toString(Charsets.UTF_8))
            require(row.getString("schema")=="nexus.translation-part/1"&&row.getString("source")==id.sourceSha&&
                row.getString("revision")==id.revision&&row.getInt("index")==id.index&&row.getString("member")==id.member)
            require(row.getLong("bytes")>=0&&row.getString("sha256").matches(Regex("[0-9a-f]{64}")))
            return row
        }catch(e:Exception){
            if(e is InterruptedIOException||Thread.currentThread().isInterrupted)throw InterruptedException()
            throw Invalid(id.index,"Missing or invalid exact translation part receipt",e)
        }
    }

    /** Caller must discard the uncommitted output if any part is invalid.
     * Destination failures propagate as IO errors rather than invalidating
     * known-good source checkpoints. */
    fun copy(work:File,id:Identity,out:OutputStream,stop:()->Boolean){
        val row=proof(work,id)
        val input=try{data(work,id).openRead()}catch(e:IOException){
            if(e is InterruptedIOException||Thread.currentThread().isInterrupted)throw InterruptedException()
            throw Invalid(id.index,"Translation part unavailable",e)
        }
        input.use{verifyAndCopy(id.index,it,out,row.getLong("bytes"),row.getString("sha256"),stop)}
    }
    internal fun verifyAndCopy(index:Int,input:InputStream,out:OutputStream,expected:Long,sha:String,stop:()->Boolean){
        val digest=MessageDigest.getInstance("SHA-256")
        val buffer=ByteArray(65536)
        var copied=0L
        while(true){
            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()
            val n=try{input.read(buffer)}catch(e:IOException){
                if(e is InterruptedIOException||Thread.currentThread().isInterrupted)throw InterruptedException()
                throw Invalid(index,"Translation part read failed",e)
            }
            if(n<0)break
            if(n==0||n.toLong()>expected-copied)throw Invalid(index,"Translation part extent changed")
            digest.update(buffer,0,n)
            out.write(buffer,0,n)
            copied+=n
        }
        if(copied!=expected||hex(digest.digest())!=sha)throw Invalid(index,"Translation part byte proof changed")
    }
}
