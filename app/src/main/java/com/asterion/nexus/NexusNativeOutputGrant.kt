package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import java.io.IOException

/** Operational destination admission, not a native result or file-authority
 * decision. Android document IDs catch equivalent tree/document URI forms.
 * The upstream runtime still owns streaming, digest and readback verification. */
internal object NexusNativeOutputGrant {
    data class Identity(val uri:String,val authority:String?,val documentId:String?)
    fun identity(c:Context,uri:Uri):Identity{
        val doc=runCatching{
            if(DocumentsContract.isDocumentUri(c,uri))DocumentsContract.getDocumentId(uri) else null
        }.getOrNull()
        return Identity(uri.toString(),uri.authority,doc)
    }
    fun overlaps(first:Identity,second:Identity):Boolean =
        first.uri==second.uri||
            (first.authority!=null&&first.authority==second.authority&&
                (first.documentId==null||second.documentId==null||first.documentId==second.documentId))
    internal fun empty(firstByte:Int):Boolean=firstByte==-1
    /** The native export opens its destination with a truncating writer.
     * Verify a genuinely empty new document before handing it to that writer.
     * The native runtime still verifies the produced bytes by readback. */
    fun requireEmpty(c:Context,uri:Uri,signal:CancellationSignal){
        signal.throwIfCanceled()
        val fd=c.contentResolver.openFileDescriptor(uri,"r",signal)?:throw IOException("Cannot inspect export destination")
        ParcelFileDescriptor.AutoCloseInputStream(fd).use{input->
            signal.setOnCancelListener{runCatching{input.close()}}
            try{
                require(empty(input.read())){"Export rejected: destination already contains data. Create a new document."}
                signal.throwIfCanceled()
            }finally{signal.setOnCancelListener(null)}
        }
    }
    fun admitted(flags:Int,required:Int,destination:Identity,protected:Collection<Identity>):Boolean{
        if((flags and required)!=required||destination.authority.isNullOrBlank()||
            destination.documentId.isNullOrBlank())return false
        // A non-document URI at the same authority cannot be shown to
        // identify a different original. Do not accept an unknown alias.
        return protected.none{overlaps(it,destination)}
    }
}
