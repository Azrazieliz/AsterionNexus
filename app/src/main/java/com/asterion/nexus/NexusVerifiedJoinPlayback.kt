package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.InterruptedIOException

/** Open the selected local join clip without staging or changing Continue.
 * Each consumer gets the descriptor checked for this exact row; a stable
 * already verified inode may serve both the metadata probe and player. */
internal object NexusVerifiedJoinPlayback {
    private val readback=NexusGeneratedResultReadback<NexusPrivateFileStamp>()

    @JvmStatic fun open(context:Context,registry:NexusRegistry,item:NexusRegistry.Item,
                       uri:Uri,signal:CancellationSignal?):ParcelFileDescriptor{
        fun active(){
            signal?.throwIfCanceled()
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Clip verification cancelled")
        }
        active()
        val file=registry.original(item)
        val opened=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)
        try{
            fun stamp():NexusPrivateFileStamp{
                val held=NexusPrivateFileStamp(Os.fstat(opened.fileDescriptor))
                check(OsConstants.S_ISREG(held.mode)&&held.bytes==item.length&&
                    held==NexusPrivateFileStamp(Os.lstat(file.path))){"Selected local clip changed"}
                return held
            }
            val selection=item.registeredSelectionKey()
            val before=stamp()
            readback.verify(selection,before,before.reusable(System.currentTimeMillis()/1000L),{
                check(NexusLibraryProvider.selectedOriginal(context,uri).registeredSelectionKey()==selection)
                stamp()
            },{
                ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(opened.fileDescriptor)).use{input->
                    NexusVerifiedNativeExport.transfer(input,null,item.length,item.sha256,::active)
                }
            },::active)
            Os.lseek(opened.fileDescriptor,0L,OsConstants.SEEK_SET)
            active()
            return opened
        }catch(failure:Throwable){
            try{opened.close()}catch(close:Exception){failure.addSuppressed(close)}
            throw failure
        }
    }
}
