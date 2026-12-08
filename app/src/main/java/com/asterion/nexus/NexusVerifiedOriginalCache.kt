package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileOutputStream

/** Bounded, disposable byte cache for the actual verification pass. It never
 * creates Library records, offline pins or an alternative authority. A hit
 * is used only after the actual source revision and existing proof are
 * checked by NexusCorpusProvider; the native consumer verifies SHA again.
 * A miss simply uses the real provider stream. */
internal object NexusVerifiedOriginalCache{
    private val P=NexusCorpusProtocol
    private const val CAP=512L*1024*1024
    private const val MAX_ORIGINAL=64L*1024*1024
    private const val AGE=24L*60*60*1000
    private val active=HashMap<File,Long>()
    private fun root(c:Context)=File(c.cacheDir,"asterion-verified-original-cache").apply{
        check(isDirectory||mkdirs()||isDirectory)
    }
    @Synchronized private fun clean(c:Context,needed:Long):Boolean{
        val directory=root(c)
        val now=System.currentTimeMillis()
        val files=directory.listFiles().orEmpty().filter{it.isFile&&it !in active}
        for(f in files)if(f.name.endsWith(".part")||now-f.lastModified()>AGE)f.delete()
        val retained=directory.listFiles().orEmpty().filter{it.isFile&&it !in active}.sortedBy{it.lastModified()}
        var used=retained.sumOf{it.length()}+active.values.sum()
        for(f in retained){
            if(used+needed<=CAP)break
            val size=f.length();if(f.delete())used-=size
        }
        return used+needed<=CAP&&directory.usableSpace>=needed+64L*1024*1024
    }
    @Synchronized private fun reserve(c:Context,bytes:Long):File?{
        if(bytes<=0||bytes>MAX_ORIGINAL||!clean(c,bytes))return null
        return File.createTempFile("verified-",".part",root(c)).also{active[it]=bytes}
    }
    @Synchronized private fun finish(c:Context,file:File,item:NexusRegistry.Item){
        P.require(P.sha.matches(item.sha256)&&file.length()==item.length,"INTEGRITY","Verified cache extent changed")
        val target=File(root(c),item.sha256+".original")
        if(target.isFile&&target.length()==item.length){target.setLastModified(System.currentTimeMillis());return}
        if(target.exists()&&!target.delete())return
        if(file.renameTo(target)){
            target.setReadOnly()
            target.setLastModified(System.currentTimeMillis())
        }
    }
    @Synchronized private fun release(file:File){active.remove(file);file.delete()}
    fun verify(c:Context,remote:NexusCloudOperations.Remote,uri:Uri,name:String,mime:String,stop:()->Boolean):NexusRegistry.Item{
        // Cache admission failure must not block an otherwise available
        // original. Once streaming starts, a failed cache write is a real
        // interrupted verification, not a successful receipt.
        val temp=runCatching{reserve(c,remote.bytes)}.getOrNull()
        if(temp==null)return NexusCloudIdentity.verifySelected(c,uri,name,mime,remote,stop){_,_->}
        try{
            val item=FileOutputStream(temp).use{out->
                NexusCloudIdentity.verifySelectedTo(c,uri,name,mime,remote,out,stop){_,_->}.also{out.flush();out.fd.sync()}
            }
            if(!stop())runCatching{finish(c,temp,item)}
            return item
        }finally{release(temp)}
    }
    @Synchronized fun open(c:Context,sha:String,bytes:Long):ParcelFileDescriptor?{
        if(!P.sha.matches(sha)||bytes<=0)return null
        val directory=root(c)
        val target=File(directory,sha+".original")
        if(!target.isFile||target.length()!=bytes||System.currentTimeMillis()-target.lastModified()>AGE){
            target.delete();return null
        }
        return runCatching{ParcelFileDescriptor.open(target,ParcelFileDescriptor.MODE_READ_ONLY).also{
            target.setLastModified(System.currentTimeMillis())
        }}.getOrNull()
    }
}
