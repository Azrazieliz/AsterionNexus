package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Portable copy of an already authenticated native artifact. It confers no
 * publication, canonical write or acceptance capability on its destination.
 * A resumed write can append only the missing suffix of a previously admitted
 * destination, after exact prefix comparison. Never truncate or repair foreign
 * bytes, even if a provider returns a document with the same name. */
internal object NexusVerifiedNativeExport {
    private val P=NexusCorpusProtocol
    private const val BLOCK=128*1024
    internal fun transfer(input:InputStream,output:OutputStream?,extent:Long,expected:String,active:()->Unit){
        require(extent>0&&P.sha.matches(expected))
        val digest=MessageDigest.getInstance("SHA-256")
        val block=ByteArray(BLOCK);var total=0L
        while(true){
            active();val n=input.read(block);if(n<0)break
            require(n>0&&n<=extent-total){"Native artifact extent changed"}
            digest.update(block,0,n);output?.write(block,0,n);total+=n
        }
        active()
        require(total==extent&&P.hex(digest.digest())==expected){"Native artifact byte identity changed"}
    }
    private fun readExact(input:InputStream,buffer:ByteArray,length:Int,active:()->Unit){
        var at=0
        while(at<length){
            active();val n=input.read(buffer,at,length-at)
            require(n>0&&n<=length-at){"Interrupted destination or source changed extent"}
            at+=n
        }
    }
    /** Verify every existing byte before the first append. Digest the entire
     * source again during the actual transfer; the prior pass is not proof
     * that a mutable underlying source stayed unchanged. */
    internal fun appendVerified(source:InputStream,existing:InputStream,output:OutputStream,extent:Long,
                                prefix:Long,expected:String,active:()->Unit,beforeAppend:()->Unit){
        require(extent>0&&prefix in 0..extent&&P.sha.matches(expected))
        val digest=MessageDigest.getInstance("SHA-256")
        val a=ByteArray(BLOCK);val b=ByteArray(BLOCK);var remaining=prefix
        while(remaining>0){
            val n=minOf(BLOCK.toLong(),remaining).toInt()
            readExact(source,a,n,active);readExact(existing,b,n,active)
            for(i in 0 until n)require(a[i]==b[i]){"Interrupted destination differs from the exact artifact; select a new document"}
            digest.update(a,0,n);remaining-=n
        }
        active();beforeAppend()
        remaining=extent-prefix
        while(remaining>0){
            val n=minOf(BLOCK.toLong(),remaining).toInt()
            readExact(source,a,n,active)
            digest.update(a,0,n);output.write(a,0,n);remaining-=n
        }
        active()
        require(source.read()==-1&&P.hex(digest.digest())==expected){"Native artifact changed during export"}
    }
    private fun key(value:String)=P.hex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))
    private fun journalRoot(c:Context)=File(c.noBackupFilesDir,"nexus-native-portable-exports").canonicalFile.apply{
        check(isDirectory||mkdirs()||isDirectory)
    }
    private fun read(journal:AtomicFile):JSONObject?{
        val bytes=try{journal.readFully()}catch(_:FileNotFoundException){return null}
        require(bytes.size in 1..8192){"Portable export journal is invalid"}
        return JSONObject(bytes.toString(Charsets.UTF_8))
    }
    private fun write(journal:AtomicFile,state:JSONObject){
        val stream=journal.startWrite()
        try{
            stream.write(state.toString().toByteArray(Charsets.UTF_8))
            journal.finishWrite(stream)
        }catch(e:Throwable){journal.failWrite(stream);throw e}
    }
    internal fun destinationKey(identity:NexusNativeOutputGrant.Identity)=key(if(identity.documentId!=null)
            JSONObject().put("authority",identity.authority).put("documentId",identity.documentId).toString()
            else identity.uri)
    /** Hint only, for interrupted callers that may have bound the document
     * but not reached admission. Do not read a possibly in-flight AtomicFile.
     * copy() still rechecks all bindings and the prefix under its own lock. */
    internal fun hasPrior(c:Context,identity:NexusNativeOutputGrant.Identity):Boolean{
        val journal=File(journalRoot(c),destinationKey(identity)+".json")
        return journal.exists()||File(journal.path+".bak").exists()
    }
    fun copy(c:Context,file:File,extent:Long,expected:String,uri:Uri,protected:List<Uri>,signal:CancellationSignal,
             artifactScope:String,resume:Boolean=false){
        require(uri.scheme=="content"&&file.canonicalFile==file&&file.isFile&&file.length()==extent)
        require(artifactScope.isNotBlank()&&extent>0&&P.sha.matches(expected))
        val identity=NexusNativeOutputGrant.identity(c,uri)
        require(NexusNativeOutputGrant.admitted(0,0,identity,protected.map{NexusNativeOutputGrant.identity(c,it)})){
            "Output must not be a selected original, key, reviewer or dependency"
        }
        val destinationKey=destinationKey(identity)
        val root=journalRoot(c)
        val journal=AtomicFile(File(root,destinationKey+".json"))
        val binding=JSONObject().put("schema","nexus-portable-export/1").put("destination",destinationKey)
            .put("scope",key(artifactScope)).put("sha256",expected).put("bytes",extent)
        RandomAccessFile(File(root,destinationKey+".lock"),"rw").use{handle->
            val lock=handle.channel.tryLock()?:throw IOException("This portable destination is already active")
            lock.use{
                val prior=read(journal)
                if(resume){
                    require(prior!=null&&P.same(prior.getJSONObject("binding"),binding)&&
                        prior.getString("state") in setOf("pending","verified")){
                        "No matching previously authorized export for this destination"
                    }
                }else require(prior==null){"This destination already has an export journal; select Resume instead"}
                // Pin the actual source descriptor across both verification passes.
                FileInputStream(file).use{input->
                    val source=Os.fstat(input.fd)
                    transfer(input,null,extent,expected,signal::throwIfCanceled)
                    input.channel.position(0)
                    val fd=c.contentResolver.openFileDescriptor(uri,"rw",signal)?:throw IOException("Selected output unavailable")
                    fd.use{
                        val destination=Os.fstat(it.fileDescriptor)
                        val length=it.statSize
                        require(OsConstants.S_ISREG(destination.st_mode)&&length in 0..extent&&
                            (source.st_dev!=destination.st_dev||source.st_ino!=destination.st_ino)){
                            "Select a bounded seekable document distinct from the original"
                        }
                        if(prior==null){
                            require(length==0L){"Choose a new empty portable document; existing files are not overwritten"}
                            // Commit admission before the first output byte. The
                            // receipt grants this document only, not a path or a folder.
                            write(journal,JSONObject().put("binding",binding).put("state","pending")
                                .put("device",destination.st_dev).put("inode",destination.st_ino))
                        }else{
                            // A non-DocumentsProvider URI has no stable document ID.
                            // Require the same actual inode in that case, fail closed.
                            if(identity.documentId==null)require(prior.getLong("device")==destination.st_dev&&
                                prior.getLong("inode")==destination.st_ino){"Destination identity changed"}
                            if(prior.getString("state")=="verified")require(length==extent){"Previously verified copy changed; select a new document"}
                        }
                        Os.lseek(it.fileDescriptor,0,OsConstants.SEEK_SET)
                        ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(it.fileDescriptor)).use{existing->
                            ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(it.fileDescriptor)).use{output->
                                appendVerified(input,existing,output,extent,length,expected,signal::throwIfCanceled){
                                    require(it.statSize==length){"Destination extent changed during prefix verification"}
                                    Os.lseek(it.fileDescriptor,length,OsConstants.SEEK_SET)
                                }
                                output.flush();output.fd.sync()
                            }
                        }
                        require(it.statSize==extent){"Portable output extent changed"}
                    }
                }
                // Provider publication can occur on close. Reopen the actual
                // selected document and verify every byte, not the staging FD.
                val readback=c.contentResolver.openFileDescriptor(uri,"r",signal)?:throw IOException("Portable copy readback unavailable")
                ParcelFileDescriptor.AutoCloseInputStream(readback).use{input->
                    transfer(input,null,extent,expected,signal::throwIfCanceled)
                    readback.checkError()
                }
                signal.throwIfCanceled()
                val current=checkNotNull(read(journal))
                require(P.same(current.getJSONObject("binding"),binding))
                write(journal,current.put("state","verified"))
            }
        }
    }
}
