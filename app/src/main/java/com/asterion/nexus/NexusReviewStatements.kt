package com.asterion.nexus

import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.security.MessageDigest

/** Evidence is not a normal production request. Never pass paths, keys or
 * arbitrary operations through this port. It is accepted on the native side
 * only by an independently enrolled read-only embedded producer. */
internal object NexusReviewStatements {
    private const val PAGE=32768
    private const val HOST=64 shl 20
    internal fun recordWindow(heap:Long):Int{
        require(heap>0)
        // Retain the historical 8 MiB syntax. Transient admission and the
        // structural meter still apply; a ceiling is never an allocation.
        return (heap/16L).coerceIn(8L shl 20,HOST.toLong()).toInt()
    }
    fun window()=recordWindow(Runtime.getRuntime().maxMemory())
    fun liveWindow():Int{
        val vm=Runtime.getRuntime()
        val free=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
        return minOf(window().toLong(),free/12).also{if(it<=0L)throw NexusResidentBudget.MemoryPressure()}.toInt()
    }

    /** Typed equality for signed records. JSON's ordinary text path can
     * collapse 1000.0 into 1000 and duplicate whole retained statements. */
    fun same(a:Any,b:Any):Boolean=when{
        a===b->true
        a is JSONObject&&b is JSONObject->a.length()==b.length()&&
            a.keys().asSequence().all{b.has(it)&&same(a.get(it),b.get(it))}
        a is JSONArray&&b is JSONArray->a.length()==b.length()&&(0 until a.length()).all{same(a.get(it),b.get(it))}
        a is Number&&b is Number->a.toString()==b.toString()
        else->a==b
    }

    internal class Pages(private val limit:Int,private val cancel:()->Unit):OutputStream(){
        init{require(limit in 1..HOST)}
        private val blocks=ArrayList<ByteArray>()
        private val digest=MessageDigest.getInstance("SHA-256")
        private var count=0
        private var closed=false
        override fun write(value:Int)=write(byteArrayOf(value.toByte()),0,1)
        override fun write(bytes:ByteArray,offset:Int,length:Int){
            check(!closed)
            require(offset>=0&&length>=0&&offset<=bytes.size-length)
            if(length>limit-count)throw NexusResidentBudget.MemoryPressure()
            var consumed=0
            while(consumed<length){
                cancel()
                val at=count%PAGE
                if(at==0){
                    NexusJournalWire.admit(PAGE,HOST,6)
                    blocks.add(ByteArray(PAGE))
                }
                val n=minOf(PAGE-at,length-consumed)
                bytes.copyInto(blocks.last(),at,offset+consumed,offset+consumed+n)
                digest.update(bytes,offset+consumed,n)
                count+=n
                consumed+=n
            }
        }
        fun <T> send(action:(Array<ByteArray>,Int,String)->T):T{
            require(!closed&&count>0)
            cancel()
            closed=true
            return action(blocks.toTypedArray(),count,NexusCorpusProtocol.hex(digest.digest()))
        }
        override fun close(){
            for(block in blocks)block.fill(0)
            blocks.clear()
            closed=true
        }
    }

    fun verify(native:NativePackage,request:JSONObject,signal:CancellationSignal):JSONObject{
        require(request.getString("method") in setOf("nativeCompetenceReview","nativeLearningDiagnosisReview"))
        val maximum=liveWindow()
        val wire=Pages(maximum,signal::throwIfCanceled).use{pages->
            NexusSymbolicRequest.stream(request.put("maximumReplyBytes",maximum),pages)
            pages.send(native::verifyReviewRecord)
        }
        signal.throwIfCanceled()
        return NexusIntegratedControl.verified(wire,signal)
    }
}
