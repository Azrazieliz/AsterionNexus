package com.asterion.nexus

import android.content.Context
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.File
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

    internal fun mayHold(item:NexusRegistry.Item,local:Boolean,staged:Boolean)=
        item.locationId>0 && item.length>0 && item.sourceKind!="cloud-verified" && local && !staged

    private fun exactPin(registry:NexusRegistry,item:NexusRegistry.Item):NexusRegistry.RemoteLocation? =
        if(registry.localPresent(item) && !registry.isPublicationStaging(item.sha256))
            registry.exactOfflinePin(item)?.takeIf{it.pinned && it.sha256==item.sha256 &&
                it.length==item.length && it.account==item.accountKey} else null

    /** Availability is only a wake-up hint. The worker must independently
     * verify all exact bytes and the selected object's current custody. */
    fun locallyAvailable(app:Context,registry:NexusRegistry,item:NexusRegistry.Item):Boolean=
        NexusTranslationSourceStage.available(app,registry,item)||exactPin(registry,item)!=null||mayHold(item,registry.localPresent(item),registry.isPublicationStaging(item.sha256))

    fun selectedUri(app:Context,registry:NexusRegistry,item:NexusRegistry.Item)=
        NexusTranslationSourceStage.retained(app,registry,item)?.let{android.net.Uri.fromFile(it)}
            ?:NexusLibraryProvider.uriForCollection(app,item.sha256,item.locationId,exactPin(registry,item)!=null)

    /** At most one private file descriptor in the current bounded worker
     * slice. A saved path, mtime or SHA by itself is not reusable evidence.
     * This is not used for final admission, review, acceptance or publication. */
    internal class Session:Closeable{
        private class Held(val item:NexusRegistry.Item,val file:File,val input:FileInputStream,
                           val stamp:NexusPrivateFileStamp,val pin:NexusRegistry.RemoteLocation?,val temporary:Context?=null)
        private var held:Held?=null
        private var fallback:Pair<NexusRegistry.Item,NexusRegistry.RemoteLocation>?=null
        fun temporarySource()=held?.temporary!=null

        /** Cheap in-flight fence alongside the existing cancellation and
         * token check. Never continue reading a replaced path. */
        fun guard(){
            val source=held?:return
            check(source.stamp.current(source.input,source.file)){
                "The private original changed. Reopen the selected copy."
            }
        }

        fun recheck(registry:NexusRegistry,item:NexusRegistry.Item){
            val backup=fallback
            if(backup!=null){
                live(registry,item)
                check(same(item,backup.first) && NexusOfflinePins.same(backup.second,exactPin(registry,item))){
                    "The selected retained original changed."
                }
                return
            }
            val source=held?:return
            if(source.temporary!=null){
                check(same(source.item,item)&&NexusTranslationSourceStage.retained(source.temporary,registry,item)==source.file)
                live(registry,item);guard();return
            }
            check(same(source.item,item) && source.file==registry.original(item) &&
                !registry.isPublicationStaging(item.sha256) &&
                source.stamp.reusable(System.currentTimeMillis()/1000L)){
                "The private copy is no longer available for this translation."
            }
            live(registry,item)
            if(source.pin!=null)check(NexusOfflinePins.same(source.pin,exactPin(registry,item))){
                "The selected retained original changed."
            }
            guard()
        }

        fun prepare(app:Context,registry:NexusRegistry,item:NexusRegistry.Item,stop:()->Boolean){
            if(stop())throw InterruptedException()
            if(held!=null || fallback!=null){recheck(registry,item);return}
            val pin=exactPin(registry,item)
            if(item.sourceKind=="cloud-verified"&&pin==null){
                val file=NexusTranslationSourceStage.obtain(app,registry,item,stop)
                val measured=NexusTranslationSourceStage.measure(app,item,file,stop)
                val input=FileInputStream(file)
                try{
                    check(measured.stamp.current(input,file))
                    held=Held(item,file,input,measured.stamp,null,app.applicationContext)
                    recheck(registry,item);return
                }catch(e:Throwable){held=null;input.close();throw e}
            }
            if(pin==null && !mayHold(item,registry.localPresent(item),registry.isPublicationStaging(item.sha256))){
                NexusCloudRetention.requireProcessingSource(app,item)
                return
            }
            val file=registry.original(item)
            val input=FileInputStream(file)
            var retained=false
            try{
                val before=runCatching{NexusPrivateFileStamp(Os.fstat(input.fd))}.getOrNull()
                if(before!=null && before.reusable(System.currentTimeMillis()/1000L)){
                    check(OsConstants.S_ISREG(before.mode) && before.bytes==item.length && before.current(input,file))
                    NexusEditionReadback.requireBytes(input,item,stop)
                    check(before.current(input,file)){"The private original changed during verification."}
                    held=Held(item,file,input,before,pin)
                    recheck(registry,item)
                    retained=true
                }
            }finally{
                if(!retained){held=null;input.close()}
            }
            // Coarse, recent or unreliable stat: use the ordinary full
            // verification path on this part and retain no shortcut.
            if(!retained){
                if(pin!=null){
                    fallback=item to pin
                    recheck(registry,item)
                    verifyFinal(app,registry,item,stop)
                }else NexusCloudRetention.requireProcessingSource(app,item)
            }
        }

        /** File adapters can use the already checked private copy only
         * while fenced by the original descriptor and the current lease. */
        fun <T> file(app:Context,registry:NexusRegistry,item:NexusRegistry.Item,stop:()->Boolean,
                     body:(File)->T):T{
            if(stop())throw InterruptedException()
            if(fallback!=null){
                recheck(registry,item)
                verifyFinal(app,registry,item,stop)
                return body(registry.original(item)).also{
                    recheck(registry,item);verifyFinal(app,registry,item,stop)
                }
            }
            val source=held?:return NexusCloudRetention.processingFile(app,item,stop).use{body(it.file)}
            recheck(registry,item)
            return body(source.file).also{recheck(registry,item)}
        }

        override fun close(){
            val prior=held
            held=null
            fallback=null
            prior?.input?.close()
        }
    }

    /** A private sealed handoff can survive interruption; it isn't an issued
     * Library item. Require every source byte before registration even for
     * the first complete comic, not just after recovering a saved handoff. */
    fun verifyFinal(app:Context,registry:NexusRegistry,item:NexusRegistry.Item,stop:()->Boolean){
        if(stop())throw InterruptedException()
        live(registry,item)
        val temporary=NexusTranslationSourceStage.retained(app,registry,item)
        if(temporary!=null){
            NexusTranslationSourceStage.measure(app,item,temporary,stop)
            live(registry,item);return
        }
        val pin=exactPin(registry,item)
        if(pin==null && (item.sourceKind=="cloud-verified" || !registry.localPresent(item))){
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
        if(pin!=null)check(NexusOfflinePins.same(pin,exactPin(registry,item))){
            "The selected retained original changed during verification."
        }
    }
}
