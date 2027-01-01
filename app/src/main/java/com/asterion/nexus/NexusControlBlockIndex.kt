package com.asterion.nexus

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Private, bounded-memory block verification index. Its header is committed
 * only after the actual source SHA-256 agrees with the exact selected pin.
 * The retained index is hashed again before reuse and each delivered range
 * must agree with the corresponding hash. No whole original is staged. */
internal class NexusControlBlockIndex private constructor(private val handle:RandomAccessFile,private val temporary:File?,
    private val destination:File?,private val extent:Long,private val key:String,private val sha:String,var ready:Boolean):AutoCloseable{
    companion object{
        private val magic="NCBI0001".toByteArray(Charsets.US_ASCII)
        private const val BLOCK=64L*1024
        private const val HASH=32L
        private const val HEADER=8L+8L+64L+64L+HASH
        fun count(bytes:Long):Long{require(bytes>0);return (bytes-1)/BLOCK+1}
        fun storage(bytes:Long)=Math.addExact(HEADER,Math.multiplyExact(count(bytes),HASH))
        fun open(root:File?,extent:Long,key:String,sha:String,check:()->Unit):NexusControlBlockIndex{
            require(NexusCorpusProtocol.sha.matches(key)&&NexusCorpusProtocol.sha.matches(sha))
            val expected=storage(extent)
            if(root!=null){require(root.canonicalFile==root&&(root.isDirectory||root.mkdirs()||root.isDirectory))}
            val destination=root?.let{File(it,"$key.idx").also{file->require(file.canonicalFile==file)}}
            if(destination?.isFile==true){
                val handle=RandomAccessFile(destination,"r")
                try{
                    val found=NexusControlBlockIndex(handle,null,destination,extent,key,sha,true)
                    if(found.valid(check)){destination.setLastModified(System.currentTimeMillis());return found}
                }catch(e:Throwable){handle.close();throw e}
                handle.close()
            }
            // Old indexes are disposable verification metadata, not media.
            // Prune stale entries lazily and use only measured available space.
            if(root!=null){
                val prior=System.currentTimeMillis()-2*NexusControlGrants.MAX_AGE_MS
                Files.newDirectoryStream(root.toPath()).use{files->for(path in files){check();val file=path.toFile();if(file.canonicalFile==file&&file.isFile&&file.lastModified() in 1 until prior&&
                        (file.name.matches(Regex("[0-9a-f]{64}\\.idx"))||file.name.startsWith("pending-index-")))file.delete()}}
                if(expected>NexusPhoneBudget.spendable(root))throw NexusControlSources.Failure("BUSY")
            }
            val temporary=File.createTempFile("pending-index-",".tmp",root)
            try{
                if(root==null&&expected>temporary.usableSpace)throw java.io.IOException("Block index storage unavailable")
                val handle=RandomAccessFile(temporary,"rw")
                try{handle.setLength(expected);return NexusControlBlockIndex(handle,temporary,destination,extent,key,sha,false)}catch(e:Throwable){handle.close();throw e}
            }catch(e:Throwable){temporary.delete();throw e}
        }
    }
    val blocks=count(extent)
    private fun header(digest:ByteArray){handle.seek(0);handle.write(magic);handle.writeLong(extent);handle.write(key.toByteArray(Charsets.US_ASCII));handle.write(sha.toByteArray(Charsets.US_ASCII));handle.write(digest)}
    private fun indexDigest(check:()->Unit):ByteArray{
        val digest=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(64*1024);handle.seek(HEADER);var remaining=blocks*HASH
        while(remaining>0){check();val n=minOf(remaining,buffer.size.toLong()).toInt();handle.readFully(buffer,0,n);digest.update(buffer,0,n);remaining-=n}
        return digest.digest()
    }
    private fun valid(check:()->Unit):Boolean{
        if(handle.length()!=storage(extent))return false
        handle.seek(0);val m=ByteArray(8);val k=ByteArray(64);val s=ByteArray(64);val d=ByteArray(32)
        handle.readFully(m);if(!m.contentEquals(magic)||handle.readLong()!=extent)return false
        handle.readFully(k);handle.readFully(s);handle.readFully(d)
        if(String(k,Charsets.US_ASCII)!=key||String(s,Charsets.US_ASCII)!=sha)return false
        return MessageDigest.isEqual(d,indexDigest(check))
    }
    fun append(index:Long,hash:ByteArray){require(!ready&&index in 0 until blocks&&hash.size==32);handle.seek(HEADER+index*HASH);handle.write(hash)}
    fun get(index:Long,buffer:ByteArray){require(ready&&index in 0 until blocks&&buffer.size==32);handle.seek(HEADER+index*HASH);handle.readFully(buffer)}
    fun commit(check:()->Unit){require(!ready);header(indexDigest(check));check();handle.fd.sync();check()
        if(destination!=null&&temporary!=null){try{Files.move(temporary.toPath(),destination.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)}catch(_:java.nio.file.AtomicMoveNotSupportedException){/* keep verified private temporary descriptor for this session; no reusable index */}}
        ready=true
    }
    override fun close(){try{handle.close()}finally{temporary?.delete()}}
}
