package com.asterion.nexus

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Small, app-private proof journal for an exact cloud revision. Retains only
 * full-block digest state or a completed exact digest witness, never media. */
internal object NexusV11Readback {
    private const val MAGIC=0x4e563131 // NV11, versioned below
    private const val VERSION=1
    private const val PERIOD=8L*1024*1024
    private const val CHECKPOINT_NS=10_000_000_000L
    private const val RECORD_BYTES=4+4+32+1+56+32
    private fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun framed(vararg values:String):ByteArray=ByteArrayOutputStream().also{out->
        DataOutputStream(out).use{d->values.forEach{v->
            val b=v.toByteArray(Charsets.UTF_8);d.writeInt(b.size);d.write(b)
        }}
    }.toByteArray()
    // Local exact-file and remote account/object evidence have independent
    // identity bindings. Share only the digest checkpoint mechanism, not a
    // fabricated remote identity or custody authority.
    interface DigestBinding{
        val extent:Long
        val binding:ByteArray
        fun matches(digests:ByteArray):Boolean
    }
    data class Identity(val account:String,val path:String,val id:Long,val modified:Long,override val extent:Long,
                        val sha:String,val md5:String):DigestBinding{
        init{require(account.isNotBlank()&&path.startsWith("/")&&id>0&&modified>0&&extent>0&&
            sha.matches(Regex("[0-9a-f]{64}"))&&md5.matches(Regex("[0-9a-f]{32}")))}
        val key=objectKey(account,id,sha)
        override val binding=hash(framed("nexus-v11-readback/1",account,path,id.toString(),modified.toString(),extent.toString(),sha,md5))
        override fun matches(digests:ByteArray)=digests.size==48&&hex(digests.copyOfRange(0,32))==sha&&hex(digests.copyOfRange(32,48))==md5
    }
    /** Unknown original SHA is an acquisition observation, not a prior
     * claimed digest. Its journal binds the exact remote object, extent,
     * revision and independently established MD5; the actual SHA becomes
     * available only after reading every byte. */
    data class UnknownOriginalIdentity(val account:String,val path:String,val id:Long,val modified:Long,
                                       override val extent:Long,val md5:String):DigestBinding{
        init{require(account.isNotBlank()&&path.startsWith("/")&&id>0&&modified>0&&extent>0&&md5.matches(Regex("[a-f0-9]{32}")))}
        override val binding=hash(framed("nexus-unknown-original-readback/1",account,path,id.toString(),modified.toString(),extent.toString(),md5))
        override fun matches(digests:ByteArray)=digests.size==48&&hex(digests.copyOfRange(32,48))==md5
    }
    fun objectKey(account:String,id:Long,sha:String)=hex(hash(framed(account,id.toString(),sha)))
    private data class Saved(val state:NexusReadbackDigest?=null,val at:Long=0L,val digests:ByteArray?=null)
    class Journal(private val file:File,private val identity:DigestBinding,private val persist:Boolean=true){
        private fun decode():Saved{
            if(!persist||!file.isFile)return Saved()
            val raw=file.inputStream().use{input->
                if(input.channel.size()!=RECORD_BYTES.toLong())return Saved()
                val b=ByteArray(RECORD_BYTES);java.io.DataInputStream(input).readFully(b)
                if(input.read()!=-1)return Saved()
                b
            }
            val data=raw.copyOfRange(0,raw.size-32)
            if(!MessageDigest.isEqual(hash(data),raw.copyOfRange(data.size,raw.size)))return Saved()
            val b=ByteBuffer.wrap(data)
            if(b.int!=MAGIC||b.int!=VERSION)return Saved()
            val binding=ByteArray(32);b.get(binding)
            if(!MessageDigest.isEqual(binding,identity.binding))return Saved()
            return when(b.get().toInt()){
                0->{
                    val state=ByteArray(NexusReadbackDigest.STATE_BYTES);b.get(state)
                    val digest=runCatching{NexusReadbackDigest(state)}.getOrNull()?:return Saved()
                    if(digest.offset() in 1 until identity.extent)Saved(state=digest)else Saved()
                }
                1->{
                    val at=b.long;val digests=ByteArray(48);b.get(digests)
                    if(at>0&&identity.matches(digests))Saved(at=at,digests=digests)else Saved()
                }
                else->Saved()
            }
        }
        private fun write(kind:Int,body:ByteArray){
            if(!persist)return
            require(body.size==56)
            val data=ByteBuffer.allocate(RECORD_BYTES-32).putInt(MAGIC).putInt(VERSION)
                .put(identity.binding).put(kind.toByte()).put(body).array()
            val parent=checkNotNull(file.parentFile)
            require(parent.canonicalFile==parent&&(parent.isDirectory||parent.mkdirs()||parent.isDirectory))
            require(file.canonicalFile==file)
            val stage=File(parent,file.name+".new")
            require(stage.canonicalFile==stage)
            try{
                FileOutputStream(stage).use{out->out.write(data);out.write(hash(data));out.fd.sync()}
                Files.move(stage.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            }finally{if(stage.exists())stage.delete()}
        }
        fun forget(){if(persist&&file.exists()&&!file.delete())throw IOException("Readback checkpoint could not be removed")}
        /** A destructive-operation caller may require a fresh completed
         * whole-readback witness, not only a currently unchanged remote
         * revision. Preserve valid aligned progress; expire only a completed
         * witness outside that caller's time window, with its object lock held. */
        fun expireCompleted(maxAgeMillis:Long,now:Long=System.currentTimeMillis()){
            require(maxAgeMillis>0&&now>0)
            val at=decode().at
            if(at>0&&(at>now||now-at>maxAgeMillis))forget()
        }

        private fun partial(digest:NexusReadbackDigest){
            if(digest.offset() in 1 until identity.extent)write(0,digest.state())
        }
        private fun completed(at:Long,digests:ByteArray)=write(1,ByteBuffer.allocate(56).putLong(at).put(digests).array())

        /** Transfer a full completed digest witness only across an
         * acknowledged move of the same immutable object/revision. Caller
         * owns the exact object lock and verifies current source and target
         * through the move operation. Partial hashes never transfer. */
        fun rebindAcknowledgedMove(next:Identity):Long?{
            val identity=identity as? Identity?:return null
            if(!persist||identity.path==next.path||identity.account!=next.account||identity.id!=next.id||
                identity.modified!=next.modified||identity.extent!=next.extent||
                identity.sha!=next.sha||identity.md5!=next.md5)return null
            val prior=decode()
            if(prior.at<=0)return null
            fun bytes(hex:String)=hex.chunked(2).map{it.toInt(16).toByte()}.toByteArray()
            // decode() independently validated the completed saved digests
            // against this exact SHA and MD5, not a local transfer claim.
            Journal(file,next).completed(prior.at,bytes(identity.sha)+bytes(identity.md5))
            return prior.at
        }

        /** Reopen exactly at a durable block boundary after an interruption.
         * The open callback must validate range offset, total extent, and
         * authorization. Final metadata is confirmed before durable success. */
        fun verify(stop:()->Boolean,confirm:()->Unit,observe:(Long)->Unit={},open:(Long)->InputStream):Long=
            verifyDigests(stop,confirm,observe,open).first
        fun verifyDigests(stop:()->Boolean,confirm:()->Unit,observe:(Long)->Unit={},open:(Long)->InputStream):Pair<Long,ByteArray>{
            fun active(){if(stop()||Thread.currentThread().isInterrupted)throw NexusCloudReadback.Stopped()}
            active();confirm();active()
            val saved=decode()
            if(saved.at>0){observe(identity.extent);return saved.at to checkNotNull(saved.digests)}
            val digest=saved.state?:NexusReadbackDigest()
            observe(digest.offset())
            var last=digest.offset();var lastTime=System.nanoTime();var tail=0
            val buffer=ByteArray(256*1024+64)
            var rejected=false
            try{
                open(digest.offset()).use{input->
                    var empty=0
                    while(true){
                        active()
                        val n=try{input.read(buffer,tail,buffer.size-tail)}catch(e:java.io.EOFException){
                            active();throw NexusCloudReadback.Incomplete(digest.offset()+tail,identity.extent).also{it.initCause(e)}
                        }
                        active()
                        if(n<0)break
                        if(n==0){if(++empty>8)throw IOException("Readback made no progress");continue}
                        empty=0
                        if(n.toLong()>identity.extent-digest.offset()-tail)
                            throw com.openlocal.office.core.FgCloudRevision.RepresentationMismatch("Readback exceeded exact extent")
                        val length=tail+n;val aligned=length and -64
                        // Preserve the preceding prefix before the last body
                        // chunk: a wake can end before EOF/final metadata.
                        if(digest.offset()+length==identity.extent&&digest.offset()>last){
                            partial(digest);last=digest.offset()
                        }
                        digest.blocks(buffer,0,aligned)
                        tail=length-aligned
                        if(tail>0)buffer.copyInto(buffer,0,aligned,length)
                        observe(digest.offset()+tail)
                        // Bound lost progress for both fast transfers and
                        // slow streams that have not consumed a full 8 MiB.
                        val now=System.nanoTime()
                        if(digest.offset()>last&&digest.offset()<identity.extent&&
                            (digest.offset()-last>=PERIOD||now-lastTime>=CHECKPOINT_NS)){
                            partial(digest);last=digest.offset();lastTime=now
                        }
                    }
                }
                active()
                val count=digest.offset()+tail
                if(count!=identity.extent)throw NexusCloudReadback.Incomplete(count,identity.extent)
                val actual=digest.finish(buffer,tail)
                if(!identity.matches(actual)){
                    rejected=true;forget()
                    throw NexusCloudReadback.ChecksumMismatch("Remote bytes differ from the exact publication")
                }
                confirm();active()
                val at=System.currentTimeMillis()
                completed(at,actual)
                return at to actual
            }catch(t:Throwable){
                // A rejected digest never survives a retry. An incomplete or
                // interrupted body keeps only its fully consumed aligned prefix.
                if(!rejected&&digest.offset()>last&&digest.offset()<identity.extent)
                    try{partial(digest)}catch(saveFailure:Exception){t.addSuppressed(saveFailure)}
                throw t
            }
        }
    }
    fun file(root:File,key:String):File{
        require(key.matches(Regex("[0-9a-f]{64}")))
        val dir=File(root,"nexus-v11-readback/"+key.take(2))
        require(dir.canonicalFile==dir)
        return File(dir,key+".proof").also{require(it.canonicalFile==it)}
    }
}
