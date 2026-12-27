package com.asterion.nexus

import java.security.MessageDigest

/**
 * Compact conservative membership of an already exhausted source closure.
 * This is only an invalidation accelerator: a possible hit requires real
 * re-audit, never a new independent-source approval. Every inserted SHA
 * and grouping key has no false negatives; collisions only cause extra work.
 */
internal class NexusPartitionMembership(val bytes:ByteArray){
    init{require(bytes.isNotEmpty())}
    private val hash=MessageDigest.getInstance("SHA-256")
    private val bits=bytes.size.toLong()*8L
    private fun visit(kind:String,value:String,use:(Long)->Unit){
        hash.reset();hash.update("nexus-independent-partition-membership/1".toByteArray(Charsets.UTF_8))
        hash.update(0.toByte());hash.update(kind.toByteArray(Charsets.UTF_8));hash.update(0.toByte())
        val raw=hash.digest(value.toByteArray(Charsets.UTF_8))
        for(i in 0 until 4){
            var n=0L
            for(j in 0 until 8)n=(n shl 8) or (raw[i*8+j].toLong() and 255L)
            use(java.lang.Long.remainderUnsigned(n,bits))
        }
    }
    fun add(kind:String,value:String)=visit(kind,value){bit->
        val slot=(bit/8).toInt()
        bytes[slot]=(bytes[slot].toInt() or (1 shl (bit%8).toInt())).toByte()
    }
    fun mayContain(kind:String,value:String):Boolean{
        var all=true
        visit(kind,value){bit->if((bytes[(bit/8).toInt()].toInt() and (1 shl (bit%8).toInt()))==0)all=false}
        return all
    }
    fun digest():String=NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    companion object{
        fun sized(nodes:Long,maximumBytes:Long):NexusPartitionMembership?{
            require(nodes>=0&&maximumBytes>=0)
            if(nodes==0L||maximumBytes==0L)return null
            // Only metadata scratch changes with the numerical grant. A
            // smaller saturated filter remains safe and merely re-audits more.
            val preferred=if(nodes>Long.MAX_VALUE/2)Long.MAX_VALUE else nodes*2
            val bytes=minOf(preferred,maximumBytes,Int.MAX_VALUE.toLong()).coerceAtLeast(1L).toInt()
            return NexusPartitionMembership(ByteArray(bytes))
        }
    }
}
