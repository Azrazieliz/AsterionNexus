package com.asterion.nexus

import android.app.usage.StorageStatsManager
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.system.Os
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/** Disposable exact-original cache. Its scope is the actual private volume,
 * live reader reservations and Android's cache quota, not an arbitrary image
 * size or age limit. The current provider binding is checked independently
 * and the native consumer still verifies the actual original hash. */
internal object NexusVerifiedOriginalCache{
    private val P=NexusCorpusProtocol
    private val active=HashMap<File,Long>()
    private val readers=HashMap<File,Int>()
    private val accessed=HashMap<File,Long>()
    private var catalog:MutableMap<File,Long>?=null
    private var catalogBytes=0L
    private data class Pin(val device:Long,val inode:Long,val size:Long,val modified:String,val changed:Long,val sha:String)
    private val verified=HashMap<File,Pin>()
    internal class Handle internal constructor(val descriptor:ParcelFileDescriptor,internal val file:File):java.io.Closeable{
        private val closed=java.util.concurrent.atomic.AtomicBoolean()
        override fun close(){if(closed.compareAndSet(false,true))try{descriptor.close()}finally{releaseReader(file)}}
    }
    @Synchronized private fun releaseReader(file:File){
        val count=readers[file]?:return
        if(count==1)readers.remove(file)else readers[file]=count-1
    }
    private fun root(c:Context)=File(c.cacheDir.canonicalFile,"asterion-verified-original-cache").apply{
        check(isDirectory||mkdirs()||isDirectory)
    }
    private fun pin(file:File,sha:String,bytes:Long):Pin?=runCatching{
        if(file.canonicalFile!=file||!file.isFile)return@runCatching null
        val stat=Os.stat(file.path)
        val attr=Files.readAttributes(file.toPath(),BasicFileAttributes::class.java)
        if(stat.st_size!=bytes||stat.st_nlink.toLong()!=1L||stat.st_mode and 0x92!=0||attr.size()!=bytes)return@runCatching null
        Pin(stat.st_dev,stat.st_ino,stat.st_size,attr.lastModifiedTime().toString(),stat.st_ctime,sha)
    }.getOrNull()
    private fun quota(c:Context,directory:File):Long=runCatching{
        val volume=checkNotNull(c.getSystemService(StorageManager::class.java)).getUuidForPath(directory)
        checkNotNull(c.getSystemService(StorageStatsManager::class.java)).getCacheQuotaBytes(volume)
    }.getOrElse{NexusPhoneBudget.spendable(directory)}.coerceAtLeast(0L)
    private fun catalogEntry(file:File,bytes:Long){
        val entries=catalog?:return
        val old=entries.put(file,bytes)?:0L
        catalogBytes=Math.addExact(catalogBytes-old,bytes)
    }
    private fun discard(file:File):Boolean{
        if(file in readers||file in active)return false
        if(file.exists()&&!file.delete())return false
        catalog?.remove(file)?.let{catalogBytes-=it}
        verified.remove(file);accessed.remove(file)
        return true
    }
    private fun catalogue(directory:File):MutableMap<File,Long>{
        catalog?.let{return it}
        // One startup census. Each later verified insertion/open/removal
        // updates the byte count; Android eviction is reconciled on demand.
        val entries=HashMap<File,Long>()
        for(file in directory.listFiles().orEmpty()){
            if(!file.isFile||file in active)continue
            if(file.name.endsWith(".part")){discard(file);continue}
            if(file.name.matches(Regex("[a-f0-9]{64}[.]original")))entries[file]=file.length()
        }
        catalogBytes=entries.values.fold(0L,Math::addExact);catalog=entries
        return entries
    }
    @Synchronized private fun clean(c:Context,needed:Long):Boolean{
        val directory=root(c)
        val retained=catalogue(directory)
        val activeGrant=active.values.fold(0L,Math::addExact)
        val pinned=readers.keys.fold(activeGrant){n,file->Math.addExact(n,retained[file]?:file.length())}
        // Permit one large original when real free space supports it even
        // if Android's normal disposable-cache quota is smaller than the file.
        val capacity=maxOf(quota(c,directory),Math.addExact(pinned,needed))
        val outstanding=active.entries.fold(0L){n,(file,extent)->Math.addExact(n,(extent-file.length()).coerceAtLeast(0L))}
        fun fits()=Math.addExact(catalogBytes,activeGrant)<=capacity-needed&&
            NexusPhoneBudget.spendable(directory)>=Math.addExact(needed,outstanding)
        if(fits())return true
        // Sort only when real pressure requires eviction. Never rescan or
        // resort a large retained cache for each ordinary training original.
        for(f in retained.keys.sortedBy{accessed[it]?:it.lastModified()}){
            if(fits())break
            if(f in readers)continue
            discard(f)
        }
        return fits()
    }
    @Synchronized private fun reserve(c:Context,bytes:Long):File?{
        if(bytes<=0||!clean(c,bytes))return null
        return File.createTempFile("verified-",".part",root(c)).also{active[it]=bytes}
    }
    @Synchronized private fun finish(c:Context,file:File,item:NexusRegistry.Item){
        P.require(P.sha.matches(item.sha256)&&file.length()==item.length,"INTEGRITY","Verified cache extent changed")
        val target=File(root(c),item.sha256+".original")
        if(target in readers)return
        val existing=pin(target,item.sha256,item.length)
        if(existing!=null&&verified[target]==existing)return
        // A same-length damaged cache must not win over newly verified bytes.
        if(target.exists()&&!discard(target))return
        if(file.renameTo(target)){
            target.setReadOnly()
            catalogEntry(target,item.length)
            pin(target,item.sha256,item.length)?.let{verified[target]=it}
            accessed[target]=System.currentTimeMillis()
        }
    }
    @Synchronized private fun release(file:File){active.remove(file);file.delete()}
    fun verify(c:Context,remote:NexusCloudOperations.Remote,uri:Uri,name:String,mime:String,stop:()->Boolean):NexusRegistry.Item{
        // Cache admission failure must not block an available original.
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
    @Synchronized private fun acquire(c:Context,sha:String,bytes:Long):Handle?{
        if(!P.sha.matches(sha)||bytes<=0)return null
        val target=File(root(c),sha+".original")
        if(target.canonicalFile!=target||!target.isFile||target.length()!=bytes){discard(target);return null}
        return runCatching{
            val fd=ParcelFileDescriptor.open(target,ParcelFileDescriptor.MODE_READ_ONLY)
            readers[target]=(readers[target]?:0)+1
            catalogEntry(target,bytes)
            accessed[target]=System.currentTimeMillis()
            Handle(fd,target)
        }.getOrNull()
    }
    fun open(c:Context,sha:String,bytes:Long,check:()->Unit={}):Handle?{
        val handle=acquire(c,sha,bytes)?:return null
        val target=handle.file
        try{
            check()
            val before=pin(target,sha,bytes)
            val trusted=before!=null&&synchronized(this){verified[target]==before}
            if(!trusted){
                // Old process, changed inode/clock or unsealed legacy file:
                // one exact local verification, not another remote transfer.
                if(!NexusOriginalStore.matches(target,bytes,sha,check)){
                    handle.close();synchronized(this){discard(target)};return null
                }
                val after=pin(target,sha,bytes)
                if(before!=null&&before!=after){
                    handle.close();synchronized(this){discard(target)};return null
                }
                if(after!=null)synchronized(this){verified[target]=after}
            }
            check()
            return handle
        }catch(failure:Throwable){handle.close();throw failure}
    }
}
