package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/** Reopen the same exact registered Library original, including retained
 * cloud proof and account. A title, URI or browser connection is not a
 * teaching grant. The full signed vocal source approval is checked separately. */
internal object NexusVoiceLibrarySource {
    private val p=NexusCorpusProtocol
    fun library(c:Context,uri:Uri)=uri.scheme=="content"&&uri.authority==c.packageName+".library"
    private fun item(c:Context,uri:Uri):NexusRegistry.Item {
        require(library(c,uri))
        val row=NexusLibraryProvider.selectedOriginal(c,uri)
        require(NexusLibraryProvider.uriForItem(c,row)==uri){"Choose the exact registered vocal original."}
        val registry=NexusRegistry(c)
        if(row.sourceKind=="cloud-verified"){
            val connected=NexusLibraryNativeTraining.exactSource(row.accountKey,NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))
            require(connected!=null&&registry.exactVerifiedCloudLocation(row)!=null){"The approved cloud vocal original is unavailable."}
        }else require(registry.localPresent(row)){"The approved local vocal original is unavailable."}
        return row
    }
    fun permitted(c:Context,uri:Uri):Boolean=if(library(c,uri))runCatching{item(c,uri);true}.getOrDefault(false) else NexusCreatorWriting.local(c,uri)
    fun uri(c:Context,row:NexusRegistry.Item):Uri?=NexusLibraryProvider.uriForItem(c,row).takeIf{permitted(c,it)}
    fun find(c:Context,sha:String,account:String,expectedMaximum:Int):Uri?=NexusRegistry(c).voiceStudySources(sha,account).asSequence()
        .filter{it.length in 1..expectedMaximum.toLong()}.mapNotNull{uri(c,it)}.firstOrNull()
    fun read(c:Context,uri:Uri,maximum:Int,signal:CancellationSignal):ByteArray{
        signal.throwIfCanceled();val exact=item(c,uri);require(exact.length in 1..maximum.toLong())
        val size=exact.length.toInt();val raw=ByteArrayOutputStream(size);val digest=MessageDigest.getInstance("SHA-256")
        val fd=checkNotNull(c.contentResolver.openFileDescriptor(uri,"r",signal))
        ParcelFileDescriptor.AutoCloseInputStream(fd).use{input->
            signal.setOnCancelListener{runCatching{input.close()}}
            try{
                val block=ByteArray(65536);var n=0
                while(true){signal.throwIfCanceled();val got=input.read(block);if(got<0)break
                    require(got>0&&got<=size-n){"Vocal original extent changed."};raw.write(block,0,got);digest.update(block,0,got);n+=got}
                require(n==size&&p.hex(digest.digest())==exact.sha256){"Vocal original bytes changed."}
            }finally{signal.setOnCancelListener(null)}
        }
        signal.throwIfCanceled();val latest=item(c,uri)
        require(latest.registeredSelectionKey()==exact.registeredSelectionKey()){ "Vocal original selection changed." }
        return raw.toByteArray()
    }
}
