package com.asterion.nexus

import android.content.Context
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Job-private exact source range custody. No Gallery original, pin, or
 * general offline cache is created. Committed bytes survive process death
 * and temporary failure until the exact subtitle job resolves. */
internal object NexusStandaloneVideoStage{
    private const val RANGE=2*1024*1024
    private const val PERIOD=8L*1024*1024
    data class Staged(val item:NexusRegistry.Item,val file:File)
    data class Binding(val scope:String,val id:Long,val bytes:Long,val md5:String,val path:String,val modified:Long)
    private fun root(c:Context,scope:String)=File(File(c.noBackupFilesDir.canonicalFile,"nexus-standalone-video-stages"),
        NexusOriginalStore.sourceKey(scope)).canonicalFile
    private fun key(scope:String,id:Long,bytes:Long)=NexusOriginalStore.sourceKey("$scope:$id:$bytes")
    private fun dir(c:Context,scope:String,id:Long,bytes:Long)=File(root(c,scope),key(scope,id,bytes)).canonicalFile
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Temporary subtitle source paused")}
    private fun read(f:File):JSONObject?=try{AtomicFile(f).openRead().use{JSONObject(it.bufferedReader().use{r->r.readText()})}}catch(_:Exception){null}
    private fun write(f:File,value:JSONObject){val a=AtomicFile(f);val out=a.startWrite()
        try{out.write(value.toString().toByteArray(Charsets.UTF_8));a.finishWrite(out)}catch(t:Throwable){a.failWrite(out);throw t}}
    private fun binding(scope:String,p: FgCloudRevision.Selection)=JSONObject().put("scope",scope).put("id",p.objectId)
        .put("bytes",p.size).put("md5",p.md5).put("path",p.path).put("modified",p.modified)
    private fun unbind(b:JSONObject)=Binding(b.getString("scope"),b.getLong("id"),b.getLong("bytes"),
        b.getString("md5"),b.getString("path"),b.getLong("modified"))
    private fun sameBytes(b:JSONObject?,scope:String,p:FgCloudRevision.Selection)=b!=null&&
        b.optString("scope")==scope&&b.optLong("id")==p.objectId&&b.optLong("bytes")==p.size&&b.optString("md5")==p.md5
    private fun sameExact(b:JSONObject?,scope:String,p:FgCloudRevision.Selection)=sameBytes(b,scope,p)&&
        b!!.optString("path")==p.path&&b.optLong("modified")==p.modified
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it.toInt()and 255)}
    private data class Digests(val sha:String,val md5:String,val stamp:NexusPrivateFileStamp)
    private fun digest(file:File,bytes:Long,stop:()->Boolean):Digests{
        val a=MessageDigest.getInstance("SHA-256");val b=MessageDigest.getInstance("MD5")
        FileInputStream(file).use{input->
            val stamp=NexusPrivateFileStamp(Os.fstat(input.fd))
            require(stamp.bytes==bytes&&OsConstants.S_ISREG(stamp.mode)&&stamp.current(input,file))
            val buf=ByteArray(256*1024);var count=0L
            while(true){active(stop);val n=input.read(buf);if(n<0)break;if(n==0)continue
                count=Math.addExact(count,n.toLong());require(count<=bytes);a.update(buf,0,n);b.update(buf,0,n)}
            require(count==bytes&&stamp.current(input,file)){"Temporary subtitle original changed"}
            return Digests(hex(a.digest()),hex(b.digest()),stamp)
        }
    }
    private fun stamp(s:NexusPrivateFileStamp)=JSONObject().put("device",s.device).put("inode",s.inode).put("bytes",s.bytes)
        .put("mode",s.mode).put("links",s.links).put("modified",s.modified).put("modifiedNs",s.modifiedNs)
        .put("changed",s.changed).put("changedNs",s.changedNs)
    private fun clear(c:Context,dir:File){
        read(File(dir,"ready.json"))?.optJSONObject("inference")?.let{proof->
            runCatching{NexusOvestOffline.release(c,proof.getString("sha"),proof.getInt("track"),
                proof.getLong("originUs"),proof.getLong("durationUs"))}
        }
        for(name in listOf("original","partial","partial.json","partial.json.bak","ready.json","ready.json.bak"))
            File(dir,name).let{if(it.exists()&&!it.delete())throw IOException("Cannot release obsolete subtitle source stage")}
    }
    fun obtain(c:Context,scope:String,p:FgCloudRevision.Selection,title:String,mime:String,stop:()->Boolean):Staged{
        require(p.md5!=null&&p.size>0&&p.objectId>0&&mime.startsWith("video/"))
        val dir=dir(c,scope,p.objectId,p.size)
        check(dir.parentFile==root(c,scope)&&(dir.isDirectory||dir.mkdirs()||dir.isDirectory))
        val registry=NexusRegistry(c);val client=FgTeraboxClient.forScope(c,scope)
        fun current(){
            active(stop);client.requireScope(scope);p.requireDetails(client.selectedFileMetadata(p.path));client.requireScope(scope)
        }
        return NexusPublicationLock.withObjectLock(c.filesDir,"standalone-ovest-source",key(scope,p.objectId,p.size),stop){
            current()
            val original=File(dir,"original");val partial=File(dir,"partial")
            val journal=File(dir,"partial.json");val ready=File(dir,"ready.json")
            val exact=binding(scope,p)
            fun finish(file:File,measured:Digests):Staged{
                check(measured.md5==p.md5){"Complete source differs from selected TeraBox checksum"}
                if(file!=original)java.nio.file.Files.move(file.toPath(),original.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                // Promotion may change ctime. Retain the actual new stamp only
                // after the exact same inode/extent has reached its final path.
                val promoted=NexusPrivateFileStamp(Os.lstat(original.path))
                require(promoted.device==measured.stamp.device&&promoted.inode==measured.stamp.inode&&promoted.bytes==p.size)
                current()
                val item=registry.registerVerifiedRemote(measured.sha,scope,p.objectId,p.path,p.size,p.md5,mime,title)
                runCatching{registry.resolveCloudObjectRating(scope,p.objectId,p.size,p.modified,p.md5,measured.sha)}
                val retainedInference=read(ready)?.takeIf{it.optString("sha")==measured.sha&&it.optLong("location")==item.locationId}?.optJSONObject("inference")
                write(ready,JSONObject().put("binding",exact).put("sha",measured.sha).put("location",item.locationId).put("stamp",stamp(promoted))
                    .also{if(retainedInference!=null)it.put("inference",retainedInference)})
                AtomicFile(journal).delete()
                return Staged(item,original)
            }
            val saved=read(ready)
            if(original.isFile&&original.length()==p.size&&sameBytes(saved?.optJSONObject("binding"),scope,p)){
                val priorSha=saved!!.optString("sha")
                val stat=NexusPrivateFileStamp(Os.lstat(original.path))
                val measured=if(stat.reusable(System.currentTimeMillis()/1000L)&&priorSha.matches(Regex("[0-9a-f]{64}"))&&
                    saved.optJSONObject("stamp")?.let{NexusCorpusProtocol.same(it,stamp(stat))}==true)
                    Digests(priorSha,p.md5,stat) else digest(original,p.size,stop)
                if(measured.sha==priorSha&&measured.md5==p.md5)return@withObjectLock finish(original,measured)
                clear(c,dir)
            }
            // A crash after atomic promotion but before publishing its
            // receipt still leaves the entire exact private original.
            if(original.isFile&&original.length()==p.size){
                val measured=digest(original,p.size,stop)
                if(measured.md5==p.md5)return@withObjectLock finish(original,measured)
                clear(c,dir)
            }
            // If an existing video session has the exact bytes, adopt it
            // before a network read. The source session remains leased
            // through hardlink/copy verification; its own cleanup is safe.
            val remote=NexusCloudOperations.Remote(scope,p.objectId,p.path,p.size,p.md5)
            val registered=NexusCloudIdentity.verifiedRegistration(c,remote)
            if(registered!=null&&!partial.exists()){
                write(journal,JSONObject().put("binding",exact).put("committed",0L))
                NexusVideoInputs.begin(c)
                try{
                    if(NexusVideoInputs.adoptCached(c,registered,partial,stop)){
                        val measured=digest(partial,p.size,stop)
                        require(measured.sha==registered.sha256)
                        return@withObjectLock finish(partial,measured)
                    }
                }finally{NexusVideoInputs.end(c)}
            }
            val old=read(journal)
            val committed=old?.takeIf{sameExact(it.optJSONObject("binding"),scope,p)}?.optLong("committed",-1L)
                ?.takeIf{it in 0..p.size&&partial.isFile&&partial.length()>=it}?:0L
            // Recover a complete candidate independently even if process
            // death fell between the final range and its journal commit.
            if(partial.isFile&&partial.length()==p.size){
                val measured=digest(partial,p.size,stop)
                if(measured.md5==p.md5)return@withObjectLock finish(partial,measured)
            }
            if(original.exists()&&!original.delete())throw IOException("Cannot reset invalid subtitle source")
            AtomicFile(ready).delete()
            if(p.size-committed>NexusPhoneBudget.spendable(dir))throw IOException("Waiting for private subtitle source storage")
            var cursor=committed
            fun checkpoint(){write(journal,JSONObject().put("binding",exact).put("committed",cursor))}
            RandomAccessFile(partial,"rw").use{out->
                out.setLength(committed);out.seek(committed);checkpoint()
                var sealed=committed
                try{
                    while(cursor<p.size){
                        active(stop)
                        val count=minOf(RANGE.toLong(),p.size-cursor).toInt()
                        if(count.toLong()>NexusPhoneBudget.spendable(dir))throw IOException("Waiting for private source storage")
                        val bytes=client.readOriginalVerificationRange(p,cursor,count)
                        require(bytes.size==count){"Incomplete exact video source range"}
                        active(stop);out.write(bytes);cursor+=count
                        if(cursor-sealed>=PERIOD||cursor==p.size){out.fd.sync();checkpoint();sealed=cursor}
                    }
                }finally{if(cursor>sealed){out.fd.sync();checkpoint()}}
            }
            check(cursor==p.size)
            val measured=digest(partial,p.size,stop)
            if(measured.md5!=p.md5){clear(c,dir);throw IOException("Complete subtitle source checksum changed")}
            finish(partial,measured)
        }
    }
    /** Only the actual job-owned source path can bind its in-flight model
     * checkpoint. Assembly sources elsewhere are not enrolled or released. */
    fun recordInference(c:Context,source:NexusVideoExport.Source,track:Int,originUs:Long,durationUs:Long){
        val remote=NexusRegistry(c).exactVerifiedCloudLocation(source.item)?:return
        val dir=dir(c,remote.account,remote.fsId,remote.length)
        if(source.file!=File(dir,"original"))return
        NexusPublicationLock.withObjectLock(c.filesDir,"standalone-ovest-source",key(remote.account,remote.fsId,remote.length),
            {Thread.currentThread().isInterrupted}){
            val ready=File(dir,"ready.json");val row=read(ready)?:return@withObjectLock
            check(row.optString("sha")==source.item.sha256&&row.optLong("location")==source.item.locationId)
            write(ready,row.put("inference",JSONObject().put("sha",source.item.sha256).put("track",track)
                .put("originUs",originUs).put("durationUs",durationUs)))
        }
    }
    /** The caller decides which exact completed/obsolete/cancelled work
     * may release its temporary bytes. Nothing under Gallery is touched. */
    fun release(c:Context,scope:String,id:Long,bytes:Long,md5:String?,path:String,modified:Long){
        val dir=dir(c,scope,id,bytes)
        if(!dir.isDirectory)return
        NexusPublicationLock.withObjectLock(c.filesDir,"standalone-ovest-source",key(scope,id,bytes),{Thread.currentThread().isInterrupted}){
            val row=read(File(dir,"ready.json"))?:read(File(dir,"partial.json"))?:return@withObjectLock
            val b=row.optJSONObject("binding")?:return@withObjectLock
            if(b.optString("scope")==scope&&b.optLong("id")==id&&b.optLong("bytes")==bytes&&
                (if(!md5.isNullOrEmpty())b.optString("md5")==md5 else b.optString("path")==path&&b.optLong("modified")==modified)){
                clear(c,dir);dir.delete()
            }
        }
    }
    fun cleanup(c:Context,scope:String,retain:(Binding)->Boolean){
        for(dir in root(c,scope).listFiles().orEmpty()){
            if(Thread.currentThread().isInterrupted)return
            if(!dir.isDirectory||dir.canonicalFile!=dir.absoluteFile)continue
            val b=(read(File(dir,"ready.json"))?:read(File(dir,"partial.json")))?.optJSONObject("binding")?:continue
            val value=runCatching{unbind(b)}.getOrNull()?:continue
            if(value.scope==scope&&!retain(value))
                runCatching{release(c,scope,value.id,value.bytes,value.md5,value.path,value.modified)}
        }
    }
}
