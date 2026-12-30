package com.asterion.nexus

import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.InterruptedIOException
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

/** Full ordinary SHA-256 of one exact app-private immutable file. Only
 * existing FIPS/RFC digest chaining state and private stat evidence are
 * retained; no source data. A changed or unreliable stamp never reuses a
 * durable witness. This is not remote publication or account authority. */
internal object NexusPrivateResumableHash {
    private const val SCHEMA="nexus.private-complete-sha/1"
    private const val PERIOD=8L*1024*1024
    private val p=NexusCorpusProtocol
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Private file verification paused")}
    private fun stamp(s:NexusPrivateFileStamp)=JSONObject().put("device",s.device).put("inode",s.inode).put("bytes",s.bytes)
        .put("mode",s.mode).put("links",s.links).put("modified",s.modified).put("modifiedNs",s.modifiedNs)
        .put("changed",s.changed).put("changedNs",s.changedNs)
    private fun binding(file:File,scope:String,s:NexusPrivateFileStamp)=JSONObject().put("schema",SCHEMA)
        .put("path",file.absolutePath).put("scope",scope).put("stat",stamp(s))
    private fun reusable(s:NexusPrivateFileStamp)=s.reusable(System.currentTimeMillis()/1000L)&&OsConstants.S_ISREG(s.mode)
    private fun read(file:File):JSONObject?=try{
        AtomicFile(file).openRead().use{input->
            if(input.channel.size() !in 1L..16384L)null else {
                val row=JSONObject(input.readBytes().toString(Charsets.UTF_8))
                val payload=row.getJSONObject("payload")
                if(row.getString("checksum")!=p.digest(payload))null else payload
            }
        }
    }catch(_:Exception){null}
    private fun write(file:File,payload:JSONObject){
        val atomic=AtomicFile(file);val out=atomic.startWrite()
        try{out.write(p.utf8(p.canonical(JSONObject().put("payload",payload).put("checksum",p.digest(payload)))));atomic.finishWrite(out)}
        catch(e:Throwable){atomic.failWrite(out);throw e}
    }
    data class Measurement internal constructor(val file:File,val sha:String,val stamp:NexusPrivateFileStamp){
        val bytes get()=stamp.bytes
        fun current():Boolean=runCatching{
            FileInputStream(file).use{stamp.current(it,file)}
        }.getOrDefault(false)
        fun requireCurrent():String{check(current()){"The independently hashed private file changed"};return sha}
    }
    private fun completed(journal:File,identity:JSONObject,value:String){
        write(journal,JSONObject().put("binding",identity).put("complete",true).put("sha256",value))
    }
    fun measure(file:File,journal:File,scope:String,stop:()->Boolean):Measurement{
        require(file.canonicalFile==file.absoluteFile&&journal.canonicalFile==journal.absoluteFile&&file!=journal)
        active(stop)
        FileInputStream(file).use{input->
            val before=NexusPrivateFileStamp(Os.fstat(input.fd))
            check(OsConstants.S_ISREG(before.mode)&&before.bytes>0&&before.current(input,file)){"Private reading original unavailable"}
            val identity=binding(file,scope,before)
            val saved=if(reusable(before))read(journal)?.takeIf{row->
                row.optJSONObject("binding")?.let{p.canonical(it)==p.canonical(identity)}==true
            }else null
            if(saved?.optBoolean("complete")==true){
                val sha=saved.optString("sha256")
                if(sha.matches(Regex("[0-9a-f]{64}"))&&before.current(input,file))return Measurement(file,sha,before)
            }
            // Coarse or multiply-linked files cannot support a reusable
            // witness. Use the ordinary full digest with change fencing;
            // never guess a completed prefix on those filesystems.
            if(before.links!=1L||before.modifiedNs !in 1L..999999999L||before.changedNs !in 1L..999999999L){
                val digest=MessageDigest.getInstance("SHA-256");val block=ByteArray(256*1024);var count=0L
                while(true){active(stop);val n=input.read(block);if(n<0)break;if(n<=0||n>before.bytes-count)throw IOException("Private file extent changed");digest.update(block,0,n);count+=n}
                check(count==before.bytes&&before.current(input,file)){"Private file changed during verification"}
                return Measurement(file,p.hex(digest.digest()),before)
            }
            val state=if(saved!=null&&!saved.optBoolean("complete"))runCatching{
                NexusReadbackDigest(Base64.getDecoder().decode(saved.getString("state"))).takeIf{it.offset() in 1L until before.bytes}
            }.getOrNull()else null
            val digest=state?:NexusReadbackDigest()
            input.channel.position(digest.offset())
            val block=ByteArray(256*1024+64);var tail=0;var last=digest.offset()
            var lastTime=System.nanoTime();val deadline=android.os.SystemClock.elapsedRealtime()+180_000L
            fun savePrefix(){
                if(reusable(before)&&digest.offset() in 1L until before.bytes&&before.current(input,file)){
                    write(journal,JSONObject().put("binding",identity).put("complete",false)
                        .put("state",Base64.getEncoder().encodeToString(digest.state())))
                    last=digest.offset();lastTime=System.nanoTime()
                }
            }
            try{
                while(true){
                    active(stop)
                    val n=input.read(block,tail,block.size-tail)
                    if(n<0)break
                    if(n<=0||n>before.bytes-digest.offset()-tail)throw IOException("Private file extent changed")
                    val length=tail+n;val aligned=length and -64
                    // Preserve the preceding aligned prefix before the final
                    // block, until actual EOF and source custody are checked.
                    if(digest.offset()+length==before.bytes&&digest.offset()>last)savePrefix()
                    digest.blocks(block,0,aligned);tail=length-aligned
                    if(tail>0)block.copyInto(block,0,aligned,length)
                    if(digest.offset()>last&&(digest.offset()-last>=PERIOD||System.nanoTime()-lastTime>=10_000_000_000L))
                        savePrefix()
                    if(android.os.SystemClock.elapsedRealtime()>=deadline&&reusable(before)&&digest.offset() in 1L until before.bytes){
                        savePrefix();throw NexusBookEnglishStaging.Pending("Private file hash verification will resume at its exact block")
                    }
                }
                active(stop)
                check(digest.offset()+tail==before.bytes&&before.current(input,file)){"Private file changed during verification"}
                val result=p.hex(digest.finish(block,tail).copyOfRange(0,32))
                // First complete read is actual evidence even if the file
                // was very recently written; durable reuse still checks age
                // and exact ctime/mtime/inode on the next invocation.
                completed(journal,identity,result)
                return Measurement(file,result,before)
            }catch(e:Throwable){
                if(digest.offset()>last)try{savePrefix()}catch(save:Exception){e.addSuppressed(save)}
                throw e
            }
        }
    }
    /** Same-directory atomic promotion by the exact owned writer. No
     * arbitrary equivalent object or hash-only alias may inherit a witness.
     * ctime can legitimately change for rename, so rebind only after proving
     * exact inode, length, links and unmodified data timestamps at new path. */
    fun rebindPromotion(prior:Measurement,destination:File,journal:File,scope:String,stop:()->Boolean):Measurement{
        active(stop)
        require(prior.file.parentFile==destination.parentFile&&!prior.file.exists()&&destination.canonicalFile==destination.absoluteFile)
        FileInputStream(destination).use{input->
            val now=NexusPrivateFileStamp(Os.fstat(input.fd));val old=prior.stamp
            check(now.device==old.device&&now.inode==old.inode&&now.bytes==old.bytes&&now.mode==old.mode&&
                now.links==1L&&old.links==1L&&now.modified==old.modified&&now.modifiedNs==old.modifiedNs&&now.current(input,destination)){
                "Promoted reading archive is not the independently verified file"
            }
            completed(journal,binding(destination,scope,now),prior.sha)
            return Measurement(destination,prior.sha,now)
        }
    }
}
