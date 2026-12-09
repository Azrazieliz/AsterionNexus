package com.asterion.nexus

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

/** A draft belongs to exact original bytes, source location and editor kind.
 * A prepared copy is immutable until registered or explicitly discarded.
 * The journal contains no provider credentials and never writes an original. */
internal class NexusOfficeDraft private constructor(
    private val directory:File,private val identity:String,
    private val originalHash:String,private val kind:String,
    private var revision:String?
){
    data class Opened(val session:NexusOfficeDraft,val snapshot:JSONObject?,val prepared:Boolean)
    data class Prepared(val file:File,val sha:String,val bytes:Long)
    companion object{
        private val hashPattern=Regex("[0-9a-f]{64}")
        private val gates=ConcurrentHashMap<String,Any>()
        internal fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString(""){"%02x".format(java.util.Locale.ROOT,it.toInt() and 255)}
        private fun hash(text:String)=hash(text.toByteArray(Charsets.UTF_8))
        fun open(root:File,source:String,sha:String,kind:String):Opened{
            require(hashPattern.matches(sha)&&kind in setOf("docx","xlsx","csv","sdocx","pdf"))
            val dir=root.canonicalFile
            check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
            val identity=hash(JSONObject().put("source",source).put("sha256",sha).put("kind",kind).toString())
            val session=NexusOfficeDraft(dir,identity,sha,kind,null)
            return session.locked{
                val state=session.read()
                session.revision=state?.getString("revision")
                Opened(session,state?.optJSONObject("draft"),state?.optJSONObject("prepared")!=null)
            }
        }
        private fun atomic(file:File,bytes:ByteArray){
            val temporary=File(file.parentFile,file.name+"."+UUID.randomUUID()+".tmp")
            try{
                FileOutputStream(temporary).use{out->out.write(bytes);out.fd.sync()}
                Files.move(temporary.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            }finally{temporary.delete()}
        }
    }
    private val journal=File(directory,identity+".json")
    private fun <T> locked(action:()->T):T=synchronized(gates.computeIfAbsent(journal.path){Any()}){
        RandomAccessFile(File(directory,identity+".lock"),"rw").use{handle->
            val lease=handle.channel.tryLock()?:error("This Office draft is being updated")
            lease.use{action()}
        }
    }
    private fun read():JSONObject?{
        if(!journal.exists())return null
        require(journal.canonicalFile==journal&&journal.isFile){"Office draft journal changed"}
        val state=JSONObject(journal.readText(Charsets.UTF_8))
        require(state.getString("schema")=="nexus-office-draft/1"&&state.getString("source")==identity&&
            state.getString("originalSha256")==originalHash&&state.getString("kind")==kind)
        return state
    }
    private fun current():JSONObject?{
        val state=read()
        check(state?.getString("revision")==revision){"Another editor changed this draft; reopen the original to recover it"}
        return state
    }
    private fun write(draft:JSONObject?,prepared:JSONObject?,lastSaved:String?){
        val next=UUID.randomUUID().toString()
        val state=JSONObject().put("schema","nexus-office-draft/1").put("source",identity)
            .put("originalSha256",originalHash).put("kind",kind).put("revision",next)
            .put("draft",draft?:JSONObject.NULL).put("prepared",prepared?:JSONObject.NULL)
            .put("lastSaved",lastSaved?:JSONObject.NULL)
        atomic(journal,state.toString().toByteArray(Charsets.UTF_8));revision=next
    }
    private fun equal(a:JSONObject?,b:JSONObject)=a!=null&&NexusCorpusProtocol.same(a,b)
    private fun artifact(sha:String):File{
        require(hashPattern.matches(sha))
        return File(directory,identity+"-"+sha+".copy").also{require(it.canonicalFile==it)}
    }
    private fun prepared(state:JSONObject):Prepared{
        val sha=state.getString("sha256");val bytes=state.getLong("bytes")
        val file=artifact(sha)
        require(bytes>0&&file.isFile&&file.length()==bytes){"Prepared Office copy is missing or changed"}
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->
            val block=ByteArray(128*1024);var total=0L
            while(true){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Office save interrupted")
                val n=input.read(block);if(n<0)break
                require(n>0&&n<=bytes-total);digest.update(block,0,n);total+=n
            }
            require(total==bytes&&NexusCorpusProtocol.hex(digest.digest())==sha){"Prepared Office copy changed"}
        }
        return Prepared(file,sha,bytes)
    }
    fun retain(snapshot:JSONObject)=locked{
        val state=current()
        if(equal(state?.optJSONObject("draft"),snapshot))return@locked
        check(state?.optJSONObject("prepared")==null){"Resume or explicitly discard the prepared copy first"}
        write(snapshot,null,state?.optString("lastSaved")?.takeIf{hashPattern.matches(it)})
    }
    fun hasPrepared():Boolean=locked{current()?.optJSONObject("prepared")!=null}
    /** Save intent first. Only the exact retained generated bytes can be
     * registered on retry. Failure leaves both the draft and output intact. */
    fun <T> publish(snapshot:JSONObject,generate:()->ByteArray,register:(Prepared)->T):T=
        publishFile(snapshot,{file->FileOutputStream(file).use{out->out.write(generate());out.fd.sync()}},register)
    /** A structural document can exceed a reasonable Java heap allocation.
     * Keep an immutable verified file, not a byte-array copy of a large PDF. */
    fun <T> publishFile(snapshot:JSONObject,generate:(File)->Unit,register:(Prepared)->T):T=locked{
        val old=current()
        val last=old?.optString("lastSaved")?.takeIf{hashPattern.matches(it)}
        val existing=old?.optJSONObject("prepared")
        val candidate=if(existing!=null){
            require(equal(old?.optJSONObject("draft"),snapshot)){"Prepared copy belongs to different staged edits"}
            prepared(existing)
        }else{
            write(snapshot,null,last)
            val temporary=File(directory,identity+"."+UUID.randomUUID()+".prepare")
            try{
                generate(temporary)
                check(temporary.isFile&&temporary.length()>0){"Prepared document is empty"}
                RandomAccessFile(temporary,"rw").use{it.fd.sync()}
                val extent=temporary.length()
                val digest=MessageDigest.getInstance("SHA-256")
                temporary.inputStream().use{input->
                    val block=ByteArray(128*1024);var received=0L
                    while(true){
                        if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Document save interrupted")
                        val n=input.read(block);if(n<0)break
                        check(n>0&&n<=extent-received);digest.update(block,0,n);received+=n
                    }
                    check(received==extent&&temporary.length()==extent)
                }
                val sha=NexusCorpusProtocol.hex(digest.digest());val file=artifact(sha)
                Files.move(temporary.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
                val descriptor=JSONObject().put("sha256",sha).put("bytes",extent)
                write(snapshot,descriptor,last)
                prepared(descriptor)
            }finally{temporary.delete()}
        }
        val result=register(candidate)
        // The registered copy is independent. Clear only this exact draft.
        write(null,null,candidate.sha)
        candidate.file.delete()
        result
    }
    fun discard()=locked{
        val state=current()
        val old=state?.optJSONObject("prepared")?.getString("sha256")
        write(null,null,state?.optString("lastSaved")?.takeIf{hashPattern.matches(it)})
        // Never remove registry items or source files, even if a save was
        // interrupted after registration and before recording completion.
        if(old!=null)artifact(old).delete()
    }
}
