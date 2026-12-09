package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.Os
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** Portable copy of an already authenticated native artifact. It confers no
 * publication, canonical write or acceptance capability on its destination. */
internal object NexusVerifiedNativeExport {
    private val P=NexusCorpusProtocol
    internal fun transfer(input:InputStream,output:OutputStream?,extent:Long,expected:String,active:()->Unit){
        require(extent>0&&P.sha.matches(expected))
        val digest=MessageDigest.getInstance("SHA-256")
        val block=ByteArray(128*1024);var total=0L
        while(true){
            active();val n=input.read(block);if(n<0)break
            require(n>0&&n<=extent-total){"Native artifact extent changed"}
            digest.update(block,0,n);output?.write(block,0,n);total+=n
        }
        active()
        require(total==extent&&P.hex(digest.digest())==expected){"Native artifact byte identity changed"}
    }
    fun copy(c:Context,file:File,extent:Long,expected:String,uri:Uri,protected:List<Uri>,signal:CancellationSignal){
        require(uri.scheme=="content"&&file.canonicalFile==file&&file.isFile&&file.length()==extent)
        val identity=NexusNativeOutputGrant.identity(c,uri)
        require(NexusNativeOutputGrant.admitted(0,0,identity,protected.map{NexusNativeOutputGrant.identity(c,it)})){
            "Output must not be a selected original, key, reviewer or dependency"
        }
        // Hold one actual local file descriptor across verification and
        // streaming; concurrent pathname replacement cannot swap the bytes.
        java.io.FileInputStream(file).use{input->
            val source=Os.fstat(input.fd)
            transfer(input,null,extent,expected,signal::throwIfCanceled)
            input.channel.position(0)
            val fd=c.contentResolver.openFileDescriptor(uri,"rw",signal)?:throw IOException("Selected output unavailable")
            fd.use{
                val destination=Os.fstat(it.fileDescriptor)
                require(it.statSize==0L&&(source.st_dev!=destination.st_dev||source.st_ino!=destination.st_ino)){
                    "Choose a new empty portable document; existing files are not overwritten"
                }
                ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(it.fileDescriptor)).use{output->
                    transfer(input,output,extent,expected,signal::throwIfCanceled)
                    output.flush();output.fd.sync()
                }
            }
        }
        val read=c.contentResolver.openFileDescriptor(uri,"r",signal)?:throw IOException("Portable copy readback unavailable")
        ParcelFileDescriptor.AutoCloseInputStream(read).use{input->
            transfer(input,null,extent,expected,signal::throwIfCanceled)
            read.checkError()
        }
    }
}
