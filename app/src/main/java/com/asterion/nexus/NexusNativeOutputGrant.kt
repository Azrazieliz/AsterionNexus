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

    /** A retained result is immutable. Verify that exact file before opening
     * the output, check the streamed bytes again, then reopen the provider.
     * Never delete or overwrite another document to recover from a failure. */
    fun export(c:Context,source:java.io.File,size:Long,sha:String,destination:Uri,
               signal:CancellationSignal,progress:(String)->Unit){
        signal.throwIfCanceled()
        require(destination.scheme=="content"&&destination.authority.orEmpty() !in
            setOf(c.packageName+".native-review",c.packageName+".generated-content")&&
            DocumentsContract.isDocumentUri(c,destination)){"Choose a new document outside the private store"}
        require(size>0&&NexusCorpusProtocol.sha.matches(sha)&&source.isFile&&source.canonicalFile==source&&source.length()==size)
        val block=ByteArray(65536)
        fun transfer(phase:String,input:java.io.InputStream,out:java.io.OutputStream?=null){
            val digest=java.security.MessageDigest.getInstance("SHA-256")
            var count=0L
            input.use{stream->
                var next=0L
                while(true){
                    signal.throwIfCanceled()
                    if(count>=next){
                        progress(phase+" · "+count+" / "+size+" bytes")
                        next=count+(8L shl 20)
                    }
                    val n=stream.read(block)
                    if(n<0)break
                    require(n>0&&n.toLong()<=size-count){"Unexpected export length"}
                    signal.throwIfCanceled()
                    digest.update(block,0,n)
                    out?.write(block,0,n)
                    count+=n
                }
            }
            signal.throwIfCanceled()
            require(count==size&&NexusCorpusProtocol.hex(digest.digest())==sha){"Export differs from the original"}
        }
        transfer("Checking original",source.inputStream())
        requireEmpty(c,destination,signal)
        signal.throwIfCanceled()
        val target=c.contentResolver.openFileDescriptor(destination,"wt",signal)?:throw IOException("Cannot open the new document")
        ParcelFileDescriptor.AutoCloseOutputStream(target).use{out->transfer("Writing",source.inputStream(),out)}
        signal.throwIfCanceled()
        val readback=c.contentResolver.openFileDescriptor(destination,"r",signal)?:throw IOException("Cannot reopen the exported document")
        transfer("Checking copy",ParcelFileDescriptor.AutoCloseInputStream(readback))
    }
}
