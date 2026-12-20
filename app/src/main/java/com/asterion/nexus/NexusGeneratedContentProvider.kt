package com.asterion.nexus

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import java.io.InterruptedIOException
import java.security.MessageDigest

/** Read-only originals for the application's existing media and document viewers. */
class NexusGeneratedContentProvider:ContentProvider(){
    private val verified=NexusGeneratedResultReadback<NexusPrivateFileStamp>()
    override fun onCreate()=true
    private fun selected(uri:Uri):Pair<NexusIntegratedResults.Saved,java.io.File>{
        require(Binder.getCallingUid()==Process.myUid())
        return NexusGeneratedAudioPlayback.selected(checkNotNull(context),uri)
    }
    override fun getType(uri:Uri)=selected(uri).first.mime
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor{
        val saved=selected(uri).first
        val columns=projection?.map{it}?.toTypedArray()?:arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(columns).apply{addRow(columns.map{when(it){
            OpenableColumns.DISPLAY_NAME->saved.name+"."+saved.file.substringAfterLast('.')
            OpenableColumns.SIZE->saved.bytes
            else->null
        }})}
    }
    override fun openFile(uri:Uri,mode:String)=openFile(uri,mode,null)
    override fun openFile(uri:Uri,mode:String,signal:CancellationSignal?):ParcelFileDescriptor{
        require(mode=="r")
        fun active(){
            signal?.throwIfCanceled()
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Result opening cancelled")
        }
        active()
        val (saved,file)=selected(uri)
        val fd=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)
        try{
            fun stamp():NexusPrivateFileStamp{
                val held=NexusPrivateFileStamp(Os.fstat(fd.fileDescriptor))
                require(OsConstants.S_ISREG(held.mode)&&held.bytes==saved.bytes&&
                    held==NexusPrivateFileStamp(Os.lstat(file.path))){"Retained result changed"}
                return held
            }
            val before=stamp()
            // No URI-only cache: pin the receipt and full stat of the very
            // descriptor the viewer will read, not another open of this path.
            val key="${saved.profile}/${saved.locator}/${saved.producer}/${saved.revision}/${saved.bytes}/${saved.sha}"
            verified.verify(key,before,before.reusable(System.currentTimeMillis()/1000L),{
                require(selected(uri)==(saved to file)){"Retained result receipt changed"}
                stamp()
            },{
                val digest=MessageDigest.getInstance("SHA-256")
                ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd.fileDescriptor)).use{input->
                    val block=ByteArray(65536)
                    var bytes=0L
                    while(true){
                        active()
                        val size=input.read(block)
                        if(size<0)break
                        require(size>0&&size<=saved.bytes-bytes){"Retained result extent changed"}
                        digest.update(block,0,size);bytes+=size
                    }
                    require(bytes==saved.bytes&&NexusCorpusProtocol.hex(digest.digest())==saved.sha){"Retained result bytes changed"}
                }
            },::active)
            Os.lseek(fd.fileDescriptor,0L,OsConstants.SEEK_SET)
            active()
            return fd
        }catch(failure:Throwable){
            try{fd.close()}catch(close:Exception){failure.addSuppressed(close)}
            throw failure
        }
    }
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
}
