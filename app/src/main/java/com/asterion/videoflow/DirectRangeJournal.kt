package com.asterion.videoflow

import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/**
 * Per-job, private and non-backed-up. Never contains the locator or a cookie.
 * A strong validator is scoped to the exact final representation URL; neither
 * a matching suffix nor the same byte count proves a prefix belongs to it.
 * SHA-256 records are appended only AFTER their bytes have been synced. A
 * killed writer loses at most the uncommitted tail, not the whole transfer.
 */
internal class DirectRangeJournal(private val media:File, private val source:String) {
    private val file=File(media.parentFile,media.name+".ranges")
    data class Revision(val target:String,val tag:String,val total:Long){
        fun admits(destination:String,etag:String,totalBytes:Long)=
            target==digest(destination) && tag==etag && total==totalBytes
    }
    var revision:Revision?=null
        private set
    var completed:Boolean=false
        private set

    companion object {
        private const val BLOCK=4*1024*1024
        private const val MAGIC=0x4e525331 // NRS1
        private val hash=Regex("[0-9a-f]{64}")
        fun digest(value:String):String=MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
        fun strong(tag:String):Boolean=tag.length in 2..8192 && tag.first()=='"' && tag.last()=='"' &&
            tag.substring(1,tag.lastIndex).all{it.code==33 || it.code in 35..126 || it.code in 128..255}
    }

    private fun header(rev:Revision)=ByteArrayOutputStream().apply{
        DataOutputStream(this).apply{
            writeInt(MAGIC)
            writeUTF(source)
            writeUTF(rev.target)
            writeUTF(rev.tag)
            writeLong(rev.total)
            flush()
        }
    }.toByteArray()

    fun discard(){
        revision=null
        completed=false
        // Disarm before releasing bytes, even if the unlink is interrupted.
        Files.deleteIfExists(file.toPath())
        Files.deleteIfExists(media.toPath())
    }

    fun begin(target:String,tag:String,total:Long?,active:()->Unit={}){
        if(total==null || total<=0L || !strong(tag)){
            active()
            discard()
            return
        }
        val rev=Revision(digest(target),tag,total)
        val header=header(rev)
        val next=File(file.parentFile,file.name+".new")
        try{
            next.outputStream().use{
                it.write(header)
                it.write(MessageDigest.getInstance("SHA-256").digest(header))
                it.fd.sync()
            }
            // Metadata allocation can fail even if the payload fits after
            // replacement. Keep the old revision and bytes until this
            // header is durable and the original job remains current.
            active()
            discard()
            Files.move(next.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
            revision=rev
        }finally{next.delete()}
    }

    /** A zero-length record is a separate, durable transport EOF proof.
     * It commits the exact source/revision header and every range record,
     * and cannot be inferred merely from seeing the advertised byte count. */
    private fun completionProof(index:RandomAccessFile,end:Long,active:()->Unit):ByteArray{
        val digest=MessageDigest.getInstance("SHA-256")
        digest.update("direct-transport-complete-v1".toByteArray(Charsets.US_ASCII))
        val buffer=ByteArray(8192)
        index.seek(0L)
        var remaining=end
        while(remaining>0L){
            active()
            val n=minOf(remaining,buffer.size.toLong()).toInt()
            index.readFully(buffer,0,n)
            digest.update(buffer,0,n)
            remaining-=n
        }
        return digest.digest()
    }

    fun markComplete(active:()->Unit){
        val rev=revision?:return
        check(!completed&&media.length()==rev.total){"Completed range extent changed"}
        RandomAccessFile(file,"rw").use{index->
            val end=index.length()
            val proof=completionProof(index,end,active)
            active()
            index.seek(end)
            index.writeInt(0)
            index.write(proof)
            index.fd.sync()
        }
        completed=true
    }

    /** Verify local bytes even if Android killed us without running finally.
     * A torn or changed record cannot authorize later records. */
    fun recover(cancelled:()->Boolean){
        revision=null
        completed=false
        fun active(){
            if(cancelled() || Thread.currentThread().isInterrupted)
                throw CancellationException("Direct download recovery stopped")
        }
        if(!media.isFile || media.length()==0L || !file.isFile){discard();return}
        var verified=0L
        RandomAccessFile(file,"rw").use{index->
            val rev=try{
                val magic=index.readInt()
                val identity=index.readUTF()
                val row=Revision(index.readUTF(),index.readUTF(),index.readLong())
                val checksum=ByteArray(32).also{index.readFully(it)}
                row.takeIf{magic==MAGIC && identity==source && hash.matches(row.target) &&
                    strong(row.tag) && row.total>0 && MessageDigest.isEqual(checksum,
                        MessageDigest.getInstance("SHA-256").digest(header(row)))}
            }catch(_:EOFException){null}catch(_:UTFDataFormatException){null}
            if(rev==null)return@use
            var committed=index.filePointer
            RandomAccessFile(media,"rw").use{input->
                val buffer=ByteArray(131072)
                val target=ByteArray(32)
                val sha=MessageDigest.getInstance("SHA-256")
                while(index.length()-index.filePointer>=36L){
                    active()
                    var left=index.readInt()
                    if(left==0){
                        val end=index.length()
                        if(verified==rev.total&&input.length()==rev.total&&index.filePointer+32L==end){
                            index.readFully(target)
                            if(MessageDigest.isEqual(target,completionProof(index,committed,::active))){
                                committed=end
                                completed=true
                            }
                        }
                        break
                    }
                    if(left !in 1..BLOCK || left>rev.total-verified || left>input.length()-verified)break
                    index.readFully(target)
                    while(left>0){
                        val count=minOf(left,buffer.size)
                        input.readFully(buffer,0,count)
                        sha.update(buffer,0,count)
                        left-=count
                    }
                    if(!MessageDigest.isEqual(target,sha.digest()))break
                    committed=index.filePointer
                    verified=input.filePointer
                }
                index.setLength(committed)
                input.setLength(verified)
                revision=rev
            }
        }
        if(verified==0L)discard()
    }

    fun output(append:Boolean):OutputStream {
        val rev=revision?:return FileOutputStream(media,append).buffered(131072)
        val data=FileOutputStream(media,append)
        val records=try{FileOutputStream(file,true)}catch(e:Exception){data.close();throw e}
        return object:OutputStream(){
            private val index=DataOutputStream(records)
            private val sha=MessageDigest.getInstance("SHA-256")
            private var pending=0
            private var length=media.length()
            private var failed=false
            private fun checkpoint(){
                if(pending==0 || failed)return
                failed=true
                data.fd.sync()
                index.writeInt(pending)
                index.write(sha.digest())
                index.flush()
                records.fd.sync()
                pending=0
                failed=false
            }
            override fun write(b:Int)=write(byteArrayOf(b.toByte()),0,1)
            override fun write(b:ByteArray,off:Int,len:Int){
                require(!failed && len<=rev.total-length){"Response exceeds admitted extent"}
                var pos=off
                while(pos<off+len){
                    val amount=minOf(BLOCK-pending,off+len-pos)
                    data.write(b,pos,amount)
                    sha.update(b,pos,amount)
                    pos+=amount
                    pending+=amount
                    length+=amount
                    if(pending==BLOCK)checkpoint()
                }
            }
            override fun close(){
                try{checkpoint()}finally{try{index.close()}finally{data.close()}}
            }
        }
    }
}
