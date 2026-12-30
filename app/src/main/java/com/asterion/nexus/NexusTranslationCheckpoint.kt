package com.asterion.nexus

import android.util.AtomicFile
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry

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
    /** A normalized catalog label never addresses a ZIP stream. Both EPUB
     * and Word retain the exact entry name plus its inspected extent/CRC. */
    fun member(entry:ZipEntry,exactName:String,length:Long,crc:Long,input:InputStream,
               stop:()->Boolean,write:(ByteArray,Int)->Unit):String {
        check(length>=0&&entry.name==exactName&&entry.size==length&&crc>=0&&entry.crc==crc&&!entry.isDirectory){
            "The selected document member changed."
        }
        val sha=MessageDigest.getInstance("SHA-256")
        val checksum=CRC32()
        val block=ByteArray(65536)
        var read=0L
        while(true){
            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()
            val n=input.read(block)
            if(n<0)break
            check(n>0&&n<=length-read){"Document member exceeded its inspected extent."}
            checksum.update(block,0,n)
            sha.update(block,0,n)
            write(block,n)
            read+=n
        }
        check(read==length&&checksum.value==crc){"Document member is incomplete or changed."}
        return hex(sha.digest())
    }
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
    /** One file per bounded source block, not one file per physical line. */
    fun writeBlock(work:File,id:Identity,produce:(OutputStream)->Unit):Long {
        val target=data(work,id)
        val out=target.startWrite()
        val digest=MessageDigest.getInstance("SHA-256")
        val length:Long
        try {
            val stream=BufferedOutputStream(java.security.DigestOutputStream(out,digest))
            produce(stream)
            stream.flush()
            length=out.channel.position()
            target.finishWrite(out)
        }catch(error:Throwable){target.failWrite(out);throw error}
        val proof=JSONObject().put("schema","nexus.translation-part/1")
            .put("source",id.sourceSha).put("revision",id.revision)
            .put("index",id.index).put("member",id.member)
            .put("bytes",length).put("sha256",hex(digest.digest()))
        atomic(receipt(work,id),proof.toString().toByteArray(Charsets.UTF_8))
        return length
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

    /** Used when a retained cursor has rewound: do not infer again for
     * a subsequent independently verified part. */
    fun retained(work:File,id:Identity,stop:()->Boolean):Boolean=try{
        copy(work,id,discard,stop);true
    }catch(_:Invalid){false}

    private val discard=object:OutputStream(){
        override fun write(b:Int){}
        override fun write(b:ByteArray,off:Int,len:Int){}
    }

    /** Existing page-based adapters use their original receipt schemas.
     * Verify the exact selected fields and all declared bytes without
     * converting historical receipts to another format. A lost or damaged
     * checkpoint is recoverable; cancellation is not a damaged checkpoint. */
    internal fun retainedPage(receipt:File,maximumReceiptBytes:Int,stop:()->Boolean,
            binding:(JSONObject)->Boolean,members:Map<String,File>):JSONObject?{
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()
        return try{
            val row=AtomicFile(receipt).openRead().use{input->
                val out=ByteArrayOutputStream();val buffer=ByteArray(8192)
                while(true){
                    if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()
                    val n=input.read(buffer);if(n<0)break
                    if(n==0||out.size()+n>maximumReceiptBytes)throw IOException("Invalid retained receipt extent")
                    out.write(buffer,0,n)
                }
                JSONObject(out.toString("UTF-8"))
            }
            if(!binding(row))return null
            for((field,file) in members){
                val hash=row.getString(field)
                if(!hash.matches(Regex("[0-9a-f]{64}")))return null
                val digest=AtomicFile(file).openRead().use{sha(it,stop)}
                if(digest!=hash)return null
            }
            row
        }catch(e:InterruptedException){throw e}
        catch(e:InterruptedIOException){throw e}
        catch(e:Exception){
            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()
            null
        }
    }

    internal fun sha(input:InputStream,stop:()->Boolean):String{
        val digest=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(65536)
        while(true){
            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Edition verification paused")
            val n=input.read(buffer);if(n<0)break
            if(n==0)throw IOException("Edition stream made no progress")
            digest.update(buffer,0,n)
        }
        return hex(digest.digest())
    }

    /** Only the already sealed exact receipt supplies a writer extent.
     * copy() and independently reopened readback still verify every byte. */
    fun extent(work:File,id:Identity):Long=proof(work,id).getLong("bytes")
    fun verifyDecodedProof(work:File,id:Identity,bytes:Long,sha:String){
        val row=proof(work,id)
        if(row.getLong("bytes")!=bytes||row.getString("sha256")!=sha)
            throw Invalid(id.index,"Independent decoded EPUB part differs from its sealed byte proof")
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
    /** Compare the bytes decoded from a finished container to the same
     * retained proof used during assembly, not just its ZIP header. */
    fun readback(work:File,id:Identity,input:InputStream,stop:()->Boolean) {
        val row=proof(work,id)
        verifyAndCopy(id.index,input,discard,row.getLong("bytes"),row.getString("sha256"),stop)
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
