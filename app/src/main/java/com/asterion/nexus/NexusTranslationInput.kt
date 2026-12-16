package com.asterion.nexus

import android.content.Context
import android.os.ParcelFileDescriptor
import android.system.Os
import java.io.FileInputStream
import java.io.IOException
import java.io.InterruptedIOException

/** Admission of an exact original for translation is separate from
 * validation of the produced draft, and from later owner acceptance. */
internal object NexusTranslationInput {
    private fun live(registry:NexusRegistry,item:NexusRegistry.Item){
        val now=registry.findLocation(item.locationId,item.sha256)
        check(now!=null && same(item,now)){"The original changed. Reopen the selected copy."}
    }

    internal fun same(a:NexusRegistry.Item,b:NexusRegistry.Item)=
        a.locationId>0 && a.locationId==b.locationId && a.sha256==b.sha256 && a.length==b.length &&
        a.mime==b.mime && a.sourceKind==b.sourceKind && a.accountKey==b.accountKey

    /** A private sealed handoff can survive interruption; it isn't an issued
     * Library item. Require every source byte before registration even for
     * the first complete comic, not just after recovering a saved handoff. */
    fun verifyFinal(app:Context,registry:NexusRegistry,item:NexusRegistry.Item,stop:()->Boolean){
        if(stop())throw InterruptedException()
        live(registry,item)
        if(item.sourceKind=="cloud-verified" || !registry.localPresent(item)){
            val expected=NexusCloudRetention.archiveLocation(registry,item)
                ?:throw NexusCloudRetention.SourceUnavailable()
            try {
                NexusCloudRetention.readSelectedRange(app,item,expected){fd->
                    val own=ParcelFileDescriptor.dup(fd.fileDescriptor)
                    ParcelFileDescriptor.AutoCloseInputStream(own).use{
                        NexusEditionReadback.requireBytes(it,item,stop)
                    }
                }
            }catch(cancel:InterruptedIOException){throw cancel}
            catch(unavailable:NexusCloudRetention.SourceUnavailable){throw unavailable}
            catch(io:IOException){throw NexusCloudRetention.SourceUnavailable(io)}
        }else{
            val file=registry.original(item)
            FileInputStream(file).use{input->
                val before=runCatching{NexusPrivateFileStamp(Os.fstat(input.fd))}.getOrNull()
                NexusEditionReadback.requireBytes(input,item,stop)
                if(before!=null)check(before.current(input,registry.original(item))){
                    "The original changed during final verification."
                }else check(NexusOriginalStore.matches(registry.original(item),item.length,item.sha256){
                    if(stop())throw InterruptedException()
                }){"The current local copy failed verification."}
            }
        }
        if(stop())throw InterruptedException()
        live(registry,item)
    }
}
