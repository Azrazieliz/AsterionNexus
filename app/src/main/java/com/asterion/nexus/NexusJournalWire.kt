package com.asterion.nexus

import org.json.JSONObject
import java.io.OutputStream

/** Managed side of the stored V2 journal window. Files uses the lesser of
 * this heap ceiling and its admitted native lease on every JNI call. Work
 * admits 64 MiB per control record at most. Neither model size nor the
 * owner's disk allocation determines how much JSON may become resident. */
internal object NexusJournalWire {
    // Existing Files initial_acquisition_store::check_reference wire
    // boundary. A sample is not a tensor span or an approval to compute.
    const val SAMPLE=4 shl 20

    /** The caller owns the private File/AtomicFile transaction. Check the
     * exact bytes still needed against fresh, reserve-adjusted space, not
     * the capacity observed at job review. A failed window cannot publish. */
    internal class Pending(private val out:OutputStream,expected:Long,
                           private val spendable:()->Long,private val check:()->Unit):OutputStream(){
        private var left=expected
        private var admitted=0
        init{require(expected>0L)}
        override fun write(value:Int)=write(byteArrayOf(value.toByte()),0,1)
        override fun write(data:ByteArray,offset:Int,length:Int){
            require(offset>=0&&length>=0&&offset<=data.size-length&&length.toLong()<=left)
            var at=offset
            val end=offset+length
            while(at<end){
                if(admitted==0){
                    check()
                    if(spendable()<left)throw NexusCreatorSpans.StorageUnavailable()
                    admitted=minOf(left,64L shl 10).toInt()
                }
                val take=minOf(end-at,admitted)
                out.write(data,at,take)
                at+=take;left-=take;admitted-=take
            }
        }
        override fun flush()=out.flush()
        fun finish(){check();require(left==0L){"Incomplete signed journal write"};flush()}
    }

    private const val PROGRESS_WIRE=64 shl 20

    /** A truncated or impossible signed record is not a transient shortage.
     * Validate file framing before making a platform-specific heap decision. */
    internal fun signedLength(size:Int,proof:Int,request:Boolean):Long{
        val ceiling=if(request)PROGRESS_WIRE/2 else PROGRESS_WIRE
        require(size in 1..ceiling&&proof in 1..128){"Invalid signed acquisition frame"}
        return 8L+size+proof
    }

    val progress = (Runtime.getRuntime().maxMemory() / 32L)
        .coerceIn(2L shl 20, PROGRESS_WIRE.toLong()).toInt()
    val request = progress / 2

    /** Mirrors InitialAcquisition.planLimit() and native JournalBudget.plan.
     * The final 2 MiB of the 64 MiB control ABI are reserved for independent
     * host fields, not source bytes. Retain the prior 6 MiB plan syntax and
     * check live headroom separately so a transient refusal is recoverable. */
    internal fun planWindow(heap:Long):Int {
        require(heap>0)
        return (heap/32L).coerceIn(6L shl 20,62L shl 20).toInt()
    }
    val plan=planWindow(Runtime.getRuntime().maxMemory())
    val envelope=Math.addExact(plan,2 shl 20)
    fun selectedPlanLimit():Int{
        val vm=Runtime.getRuntime()
        val available=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
        return minOf(plan.toLong(),available/16).also{
            if(it<=0L)throw NexusResidentBudget.MemoryPressure()
        }.toInt()
    }
    fun planText(bytes:ByteArray):String {
        admit(bytes.size,plan,16)
        return NexusGenesisInput.exact(bytes,plan)
    }
    fun stageWire(text:String):ByteArray{
        // Check before making even the transient UTF-8 copy. The character
        // count is a lower bound on the encoded byte count.
        admit(text.length,envelope,8)
        return NexusCorpusProtocol.utf8(text).also{admit(it.size,envelope,4)}
    }

    /** Local on-disk records are not JNI messages. Their materialization
     * is bounded by the current heap and Java array representation only. */
    fun residentLimit(copies:Int):Int{
        require(copies>0)
        val vm=Runtime.getRuntime()
        val free=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
        return minOf(Int.MAX_VALUE.toLong(),free/copies).takeIf{it>0}?.toInt()
            ?:throw NexusResidentBudget.MemoryPressure()
    }
    /** Count the actual UTF-8 wire without first allocating a second copy
     * of a potentially large native result. JNI/native strings are valid
     * Unicode; reject a malformed surrogate instead of changing its pin. */
    fun utf8Extent(text:String,check:()->Unit={}):Long{
        var bytes=0L;var i=0
        while(i<text.length){
            if(i%4096==0)check()
            val ch=text[i++]
            val n=when{
                ch.code<0x80->1
                ch.code<0x800->2
                Character.isHighSurrogate(ch)->{
                    require(i<text.length&&Character.isLowSurrogate(text[i]))
                    i++;4
                }
                else->{require(!Character.isLowSurrogate(ch));3}
            }
            bytes=Math.addExact(bytes,n.toLong())
        }
        check();return bytes
    }
    fun utf8Digest(text:String,check:()->Unit={}):String{
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        var at=0
        while(at<text.length){
            check();var end=minOf(text.length.toLong(),at.toLong()+8192L).toInt()
            if(end<text.length&&Character.isHighSurrogate(text[end-1]))end--
            val part=text.substring(at,end)
            utf8Extent(part,check)
            digest.update(NexusCorpusProtocol.utf8(part));at=end
        }
        check();return NexusCorpusProtocol.hex(digest.digest())
    }
    fun admitLocal(bytes:Long,copies:Int=8):Boolean{
        if(bytes<=0||bytes>Int.MAX_VALUE)return false
        admit(bytes.toInt(),Int.MAX_VALUE,copies)
        return true
    }

    fun admit(bytes: Int, limit: Int, copies: Int = 4) {
        require(bytes > 0 && copies > 0)
        if (bytes > limit) throw NexusResidentBudget.MemoryPressure()
        val vm = Runtime.getRuntime()
        val available = vm.maxMemory() - (vm.totalMemory() - vm.freeMemory())
        if (bytes.toLong() > available / copies) throw NexusResidentBudget.MemoryPressure()
    }

    /** The signed UTF-8, strict round-trip check, decoded text and structural
     * objects transiently coexist. Do not retain decoded predecessor chains. */
    fun decode(raw: ByteArray, limit: Int): JSONObject {
        admit(raw.size, limit, 12)
        return JSONObject(NexusGenesisInput.exact(raw, limit))
    }
}
