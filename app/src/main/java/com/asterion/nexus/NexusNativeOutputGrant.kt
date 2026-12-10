package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract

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
    fun admitted(flags:Int,required:Int,destination:Identity,protected:Collection<Identity>):Boolean{
        if((flags and required)!=required||destination.authority.isNullOrBlank()||
            destination.documentId.isNullOrBlank())return false
        // A non-document URI at the same authority cannot be shown to
        // identify a different original. Do not accept an unknown alias.
        return protected.none{overlaps(it,destination)}
    }
}
