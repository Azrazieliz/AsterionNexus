package com.asterion.nexus

import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Transport for a single unpublished integrated edition. This is not a
 * second checkpoint format: logical bytes and all signed typed chunk hashes
 * stay unchanged. Input comes only from the native lowering callback, never
 * from an imported file name or a proposal. Only one bounded index is live. */
internal object NexusEditionPack {
    private const val FORMAT="nexus-verified-pack-runs/1"
    private const val ROW=24L
    private const val PAGE=1 shl 20
    private const val ZERO=-1L
    internal class Result(val plan:ByteArray,val locator:JSONObject,val logical:Long,
                          val payload:Long,val stored:Long,val indexDigest:String?)
    private class Digest(val bytes:ByteArray){
        override fun equals(other:Any?)=other is Digest&&bytes.contentEquals(other.bytes)
        override fun hashCode()=bytes.contentHashCode()
    }
    private class Writer(
        val file:RandomAccessFile,val runs:RandomAccessFile,val limit:Long,val room:Long,
        capacity:Int,val check:()->Unit
    ):OutputStream(){
        var logical=0L;private set
        var payload=0L;private set
        private val md=MessageDigest.getInstance("SHA-256")
        private val buffer=ByteArray(64*1024)
        private val entries=object:LinkedHashMap<Digest,Pair<Long,Int>>(16,0.75f,true){
            override fun removeEldestEntry(eldest:MutableMap.MutableEntry<Digest,Pair<Long,Int>>?)=size>capacity
        }
        override fun write(b:Int)=write(byteArrayOf(b.toByte()),0,1)
        private fun same(at:Long,data:ByteArray,off:Int,size:Int):Boolean{
            require(at>=0&&at<=payload-size)
            file.seek(at)
            try{
                var offset=0
                while(offset<size){
                    check()
                    val n=minOf(buffer.size,size-offset)
                    file.readFully(buffer,0,n)
                    for(i in 0 until n)if(buffer[i]!=data[off+offset+i])return false
                    offset+=n
                }
                return true
            }finally{file.seek(payload)}
        }
        private fun page(data:ByteArray,off:Int,size:Int){
            check()
            require(size in 1..PAGE&&size<=limit-logical){"Lowered bytes exceed the approved source limit"}
            val zero=size>=64&&(off until off+size).all{data[it]==0.toByte()}
            val digest=if(size>=64&&!zero){
                md.update(data,off,size)
                Digest(md.digest())
            }else null
            val old=digest?.let{entries[it]}
            val prior=when{
                zero->ZERO
                old!=null&&old.second==size&&same(old.first,data,off,size)->old.first
                else->null
            }
            // Journal and its final appended bytes briefly coexist. Only
            // emit rows where this extra space is less than the saved page.
            val rowBytes=Math.addExact(runs.filePointer,if(prior!=null)ROW else 0L)
            val peak=Math.addExact(Math.addExact(payload,if(prior==null)size.toLong() else 0L),Math.multiplyExact(rowBytes,2L))
            require(peak<=room){"The unique source bytes would consume the candidate or phone reserve"}
            if(prior!=null){
                runs.writeLong(logical);runs.writeLong(size.toLong());runs.writeLong(prior)
            }else{
                file.write(data,off,size)
                if(digest!=null)entries[digest]=payload to size
                payload+=size
            }
            logical+=size
        }
        override fun write(data:ByteArray,off:Int,len:Int){
            require(off>=0&&len>=0&&off<=data.size-len)
            var done=0
            while(done<len){
                val size=minOf(PAGE,len-done)
                page(data,off+done,size);done+=size
            }
        }
        fun finish(target:File,plan:ByteArray):Result{
            require(payload==file.filePointer&&logical in 1..limit)
            val length=runs.length()
            val locator=JSONObject().put("path",target.path).put("bytes",logical)
            require(length==runs.filePointer&&length%ROW==0L&&length/ROW<=(logical-payload)/64)
            entries.clear()
            runs.seek(0);md.reset()
            while(runs.filePointer<length){
                check()
                val n=minOf(buffer.size.toLong(),length-runs.filePointer).toInt()
                runs.readFully(buffer,0,n);file.write(buffer,0,n);md.update(buffer,0,n)
            }
            file.fd.sync()
            val stored=file.length()
            require(stored==payload+length&&stored<=logical)
            val hash=if(length==0L)null else NexusCorpusProtocol.hex(md.digest()).also{
                locator.put("format",FORMAT).put("payloadBytes",payload).put("indexSha256",it)
            }
            return Result(plan,locator,logical,payload,stored,hash)
        }
    }
    internal fun indexCapacity(nativeMemory:Long,heapFree:Long):Int{
        // The live lookup is only an optimization: eviction always falls
        // back to a literal. Never size a HashMap from the model extent.
        val slots=minOf(nativeMemory,heapFree)/64/256
        if(slots<1L)throw NexusResidentBudget.MemoryPressure()
        return minOf(slots,Int.MAX_VALUE.toLong()).toInt()
    }
    internal fun write(target:File,limit:Long,room:Long,memory:Long,check:()->Unit,
                       lower:(OutputStream)->ByteArray):Result{
        require(limit in 1..NexusCreatorSpans.STORAGE_LIMIT&&room in 1..limit)
        val vm=Runtime.getRuntime()
        val capacity=indexCapacity(memory,vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()))
        val index=File(target.parentFile,target.name+".runs")
        require(target.canonicalFile==target&&index.canonicalFile==index)
        check()
        require(target.createNewFile()){"Private staging file already exists"}
        require(index.createNewFile()){"Unfinished packing index is still in use"}
        try{
            return RandomAccessFile(target,"rw").use{data->RandomAccessFile(index,"rw").use{runs->
                val writer=Writer(data,runs,limit,room,capacity,check)
                val plan=lower(writer)
                check()
                writer.finish(target,plan)
            }}
        }finally{kotlin.check(!index.exists()||index.delete()){"Could not retire temporary packing index"}}
    }

    /** Independent streaming host readback before handing the compact file
     * to Files. The native consumer replays the table from a pinned descriptor
     * and checks all signed raw + typed chunk hashes again before publication. */
    internal class Reader(target:File,private val pack:Result):InputStream(){
        private val file=RandomAccessFile(target,"r")
        private val digest=MessageDigest.getInstance("SHA-256")
        private var index=pack.payload
        private var logical=0L
        private var literal=0L
        private var start=Long.MAX_VALUE
        private var length=0L
        private var prior=0L
        private var done=false
        private val raw=ByteArray(ROW.toInt())
        private val view=java.nio.ByteBuffer.wrap(raw)
        private fun next(){
            if(index==pack.stored){start=Long.MAX_VALUE;return}
            require(index<=pack.stored-ROW)
            file.seek(index);file.readFully(raw);digest.update(raw)
            index+=ROW;view.position(0)
            start=view.long;length=view.long;prior=view.long
            require(start>=logical&&length in 64L..PAGE.toLong()&&start<=pack.logical-length)
        }
        override fun read():Int{
            val byte=ByteArray(1)
            return if(read(byte,0,1)<0)-1 else byte[0].toInt() and 255
        }
        override fun read(dst:ByteArray,off:Int,len:Int):Int{
            require(off>=0&&len>=0&&off<=dst.size-len)
            if(len==0)return 0
            if(done)return -1
            if(logical==0L)next()
            if(logical==pack.logical){
                require(start==Long.MAX_VALUE&&index==pack.stored&&literal==pack.payload&&file.length()==pack.stored)
                if(pack.indexDigest!=null)require(NexusCorpusProtocol.hex(digest.digest())==pack.indexDigest){"Packing index changed"}
                done=true;return -1
            }
            if(logical<start){
                val n=minOf(len.toLong(),minOf(start,pack.logical)-logical).toInt()
                require(n>0&&n<=pack.payload-literal)
                file.seek(literal);file.readFully(dst,off,n)
                literal+=n;logical+=n
                return n
            }
            val delta=logical-start
            val n=minOf(len.toLong(),length-delta).toInt()
            require(n>0&&n<=pack.logical-logical)
            if(prior==ZERO)dst.fill(0,off,off+n)
            else{
                require(prior>=0&&prior<=literal-length)
                file.seek(prior+delta);file.readFully(dst,off,n)
            }
            logical+=n
            if(logical-start==length)next()
            return n
        }
        override fun close()=file.close()
    }
}
