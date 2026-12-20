package com.asterion.videoflow

import java.net.URI
import java.util.UUID

/** A public whole original only. Incomplete or private inputs do not
 * acquire a shared key. The sealed value, not its index key, owns replay. */
internal data class SharedDirectVideoPlan(val url:String,val browser:String,val upload:String,
                                          val path:String,val folder:Long,val egress:String) {
    init {
        require(publicLeaf(url)!=null && canonicalUuid(browser) && canonicalUuid(upload))
        require(path.startsWith('/') && path.length>1 && path.length<=1024 &&
            path.split('/').drop(1).all{it.isNotBlank()&&it!="."&&it!=".."} &&
            path.none{it.isISOControl()||it=='\\'})
        require(folder>0 && egress.matches(Regex("[0-9a-f]{64}")))
    }
    fun encode():String=listOf(VERSION,url,browser,upload,path,folder,egress).joinToString("\n")
    fun key():String=DirectRangeJournal.digest(encode())
    companion object{
        // Authorization (no Cookie / explicit referrer) and media form are
        // immutable in this version. An audio or session-bound request
        // cannot decode as, or inherit ownership from, this plan.
        private const val VERSION="nexus-shared-direct-v1/public-anonymous/no-referrer/whole-video-mp4"
        private val publicArgument=Regex("(?i)(?:id|v|video|episode|chapter|page|p|lang|format)=[a-z0-9_-]{1,48}")
        private fun canonicalUuid(text:String)=runCatching{UUID.fromString(text).toString()==text}.getOrDefault(false)
        fun publicLeaf(url:String):String? {
            if(url.length>=4096||url.any(Char::isISOControl))return null
            val uri=runCatching{URI(url)}.getOrNull()?:return null
            if(uri.scheme!="https"||uri.host==null||uri.rawUserInfo!=null||uri.rawFragment!=null||
                uri.port !in setOf(-1,443)||uri.toASCIIString()!=url)return null
            if(uri.rawQuery?.split('&')?.all(publicArgument::matches)==false)return null
            // Preserve the actual filename instead of inferring it from a
            // card title or changing a Unicode/reserved basename.
            val leaf=uri.rawPath.orEmpty().substringAfterLast('/')
            return leaf.takeIf{it.matches(Regex("(?i)[a-z0-9][a-z0-9._ -]{0,95}\\.mp4"))}
        }
        fun compatible(url:String,referrer:String?,filename:String?,anonymous:Boolean,video:Boolean):Boolean {
            val leaf=publicLeaf(url)?:return false
            return anonymous&&video&&(referrer.isNullOrEmpty()||referrer==url)&&(filename==null||filename==leaf)
        }
        fun decode(encoded:String):SharedDirectVideoPlan {
            val fields=encoded.split('\n')
            require(fields.size==7&&fields[0]==VERSION)
            val plan=SharedDirectVideoPlan(fields[1],fields[2],fields[3],fields[4],fields[5].toLong(),fields[6])
            require(plan.encode()==encoded)
            return plan
        }
    }
}
