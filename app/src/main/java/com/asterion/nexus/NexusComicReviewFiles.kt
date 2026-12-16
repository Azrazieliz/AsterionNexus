package com.asterion.nexus

import android.content.Context
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.InterruptedIOException

/** At most two verified, still-open private originals during one lettering
 * review. Not a source resolver, durable approval, or publication credential.
 * The last edition decision always reopens and hashes both inputs itself. */
internal class NexusComicReviewFiles:Closeable {
    internal data class Key(val id:Long,val sha:String,val bytes:Long,val kind:String,
                            val account:String,val mime:String){
        constructor(item:NexusRegistry.Item):this(item.locationId,item.sha256,item.length,
            item.sourceKind,item.accountKey,item.mime)
    }
    internal data class Stamp(val device:Long,val inode:Long,val bytes:Long,val mode:Int,
        val links:Long,val modified:Long,val modifiedNs:Long,val changed:Long,val changedNs:Long){
        constructor(s:StructStat):this(s.st_dev,s.st_ino,s.st_size,s.st_mode,s.st_nlink.toLong(),
            s.st_mtime,s.st_mtim.tv_nsec,s.st_ctime,s.st_ctim.tv_nsec)
        // A provider with only whole-second timestamps is not suitable for
        // this shortcut. Recently written files get a fresh read as well.
        fun reusable(nowSeconds:Long)=links==1L && modifiedNs in 1L..999999999L &&
            changedNs in 1L..999999999L && changed>0L && changed<nowSeconds-1L
        fun current(input:FileInputStream,file:File)=runCatching{
            input.fd.valid() && this==Stamp(Os.fstat(input.fd)) && this==Stamp(Os.lstat(file.path))
        }.getOrDefault(false)
    }
    private class Held(val input:FileInputStream,val stamp:Stamp):Closeable{
        fun current(file:File)=stamp.current(input,file)
        override fun close(){runCatching{input.close()}}
    }

    private var pair:Pair<Key,Key>?=null
    private val held=mutableMapOf<Key,Held>()
    @Volatile private var closed=false

    private fun active(stop:()->Boolean){
        if(closed||stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Review closed")
    }
    @Synchronized private fun bind(original:NexusRegistry.Item,draft:NexusRegistry.Item){
        val exact=Key(original) to Key(draft)
        check(!closed && original.locationId>0 && draft.locationId>0 &&
            original.sha256!=draft.sha256 && (pair==null||pair==exact)){"The reviewed editions changed."}
        pair=exact
    }
    /** A changed or unavailable stat falls back to full readback before
     * writing. Never carry a local proof over to offline eviction or cloud. */
    private fun verify(app:Context,registry:NexusRegistry,item:NexusRegistry.Item,decision:Boolean,stop:()->Boolean){
        active(stop)
        val key=Key(item)
        val local=item.sourceKind!="cloud-verified" && registry.localPresent(item)
        val old=synchronized(this){held[key]}
        if(old!=null){
            if(local && old.current(registry.original(item)))return
            synchronized(this){held.remove(key)}?.close()
        }
        if(!local){
            if(decision)NexusEditionReadback.verify(app,item,stop)
            else NexusCloudRetention.requireProcessingSource(app,item)
            return
        }
        val file=registry.original(item)
        val stream=FileInputStream(file)
        var saved=false
        try{
            val before=runCatching{Stamp(Os.fstat(stream.fd))}.getOrNull()
            check(before==null||OsConstants.S_ISREG(before.mode)&&before.bytes==item.length)
            check(NexusTranslationCheckpoint.sha(stream){closed||stop()}==item.sha256 &&
                stream.channel.position()==item.length){"Local review file failed verification."}
            active(stop)
            if(before!=null){
                val hold=Held(stream,before)
                check(hold.current(file)){"The review file changed during verification."}
                if(before.reusable(System.currentTimeMillis()/1000L)){
                    synchronized(this){
                        check(!closed&&key !in held&&held.size<2)
                        held[key]=hold
                        saved=true
                    }
                }
            }else{
                // No reliable descriptor identity. Verify the currently
                // registered path as well, and retain nothing for later.
                NexusEditionReadback.verify(app,item,stop)
            }
        }finally{if(!saved)stream.close()}
    }

    /** The draft page already has a separately checked PNG and page proof.
     * Its whole-file readback can wait until the first region decision. */
    fun verifyPair(app:Context,registry:NexusRegistry,original:NexusRegistry.Item,draft:NexusRegistry.Item,
              decision:Boolean,stop:()->Boolean){
        bind(original,draft)
        verify(app,registry,original,decision,stop)
        if(decision)verify(app,registry,draft,true,stop)
        active(stop)
        recheck(registry,original,draft)
    }

    /** No network or bulk reads at the final transaction boundary. */
    fun recheck(registry:NexusRegistry,original:NexusRegistry.Item,draft:NexusRegistry.Item){
        bind(original,draft)
        for(item in listOf(original,draft)){
            val key=Key(item)
            val live=checkNotNull(registry.findLocation(key.id,key.sha)){"The review location is no longer available."}
            val descriptor=synchronized(this){held[key]}
            check(!closed && Key(live)==key && (descriptor==null||descriptor.current(registry.original(live)))){
                "The original or draft changed. Reopen this page."
            }
        }
    }
    override fun close(){
        val retained=synchronized(this){
            closed=true
            held.values.toList().also{held.clear()}
        }
        retained.forEach{it.close()}
    }
}
