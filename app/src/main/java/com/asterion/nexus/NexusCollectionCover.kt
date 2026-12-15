package com.asterion.nexus

import java.security.MessageDigest

/** A collection tile remembers only which member the owner chose and a
 * revision commitment. Neither a provider URI nor any authority or image
 * bytes live in the preference. A missing choice means automatic sampling. */
internal data class NexusCollectionCover private constructor(
    val artwork:Boolean,val id:Long,private val proof:String
){
    fun encoded()=(if(artwork)"art:" else "file:")+id+":"+proof

    companion object {
        fun decode(raw:String?):NexusCollectionCover? {
            if(raw==null||raw.length !in 70..90)return null
            val parts=raw.split(':')
            if(parts.size!=3||!parts[2].matches(Regex("[0-9a-f]{64}")))return null
            val artwork=when(parts[0]){"art"->true;"file"->false;else->return null}
            val id=parts[1].toLongOrNull()?:return null
            if(id<=0||id.toString()!=parts[1]||artwork&&id>Int.MAX_VALUE)return null
            return NexusCollectionCover(artwork,id,parts[2])
        }

        fun bind(collection:String,artwork:Boolean,id:Long,joined:Long,vararg facts:Any?):NexusCollectionCover{
            require(collection.isNotBlank()&&id>0&&(!artwork||id<=Int.MAX_VALUE)&&facts.isNotEmpty())
            val hash=MessageDigest.getInstance("SHA-256")
            for(value in listOf("nexus-collection-cover-1",collection,artwork,id,joined)+facts.toList()){
                val bytes=value?.toString()?.toByteArray(Charsets.UTF_8)
                hash.update(("" + (bytes?.size?:-1) + ":").toByteArray(Charsets.US_ASCII))
                if(bytes!=null)hash.update(bytes)
            }
            val proof=hash.digest().joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
            return NexusCollectionCover(artwork,id,proof)
        }
    }
}
