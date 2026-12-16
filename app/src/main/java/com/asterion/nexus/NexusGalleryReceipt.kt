package com.asterion.nexus

import android.content.Context
import android.net.Uri
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduSettings
import java.io.Closeable

/** Rejoin a Gallery receipt to its registered source. The hash-only key
 * remains the upload ledger key, not the authority for a viewer to open
 * an arbitrary equal-content Library row. No provider requests here. */
internal class NexusGalleryReceipt(private val context:Context):Closeable{
    private val registry=NexusRegistry(context)
    private val reader=registry.galleryReceipts()
    override fun close()=reader.close()

    fun resolve(source:String,raw:String?,sha:String?,bytes:Long?=null,requireStored:Boolean=false):Uri?{
        if(raw.isNullOrBlank())return null
        val saved=Uri.parse(raw)
        if(saved.scheme!="content"||saved.authority.isNullOrBlank())return null
        // Existing Android media records keep their own provider grants.
        if(saved.authority!=context.packageName+".library")return saved.takeIf{it.authority=="media"}
        val origin=NexusOriginalStore.sourceKey(source)
        val item=reader.current(origin,sha)?:return null
        if(bytes!=null&&bytes>0L&&bytes!=item.length)return null
        val exact=bound(context,item,origin)
        // A genuine old hash-only record may be upgraded on read. Never
        // overwrite a conflicting selection, suffix, pin or extra argument.
        if(saved!=exact&&saved!=NexusLibraryProvider.uriForItem(context,item)&&
            saved!=NexusLibraryProvider.uriFor(context,item.sha256))return null
        if(requireStored)try{
            if(registry.localPresent(item))registry.original(item)
            else published(context,item)
        }catch(_:Exception){return null}
        return exact
    }

    /** Metadata for the exact saved slot, with no attempt to reopen a
     * provider or retain a locator from the original publisher. */
    fun selected(origin:String,raw:String?,bytes:Long):NexusRegistry.Item?{
        if(raw==null||bytes<=0L)return null
        val saved=Uri.parse(raw)
        val item=reader.current(origin,saved.lastPathSegment)?:return null
        return item.takeIf{it.length==bytes&&saved==bound(context,item,origin)}
    }

    companion object{
        const val PARAMETER="galleryOrigin"
        private fun bound(context:Context,item:NexusRegistry.Item,origin:String)=
            NexusLibraryProvider.uriForItem(context,item).buildUpon().appendQueryParameter(PARAMETER,origin).build()

        fun forItem(context:Context,item:NexusRegistry.Item,source:String):Uri{
            val origin=NexusOriginalStore.sourceKey(source)
            val exact=bound(context,item,origin)
            require(current(context,exact,item)){"Gallery source changed"}
            return exact
        }

        @JvmStatic fun current(context:Context,uri:Uri,item:NexusRegistry.Item):Boolean{
            val origin=uri.getQueryParameter(PARAMETER)?:return false
            if(uri!=bound(context,item,origin))return false
            return NexusRegistry(context).galleryReceipts().use{
                it.current(origin,item.sha256)?.locationId==item.locationId
            }
        }

        /** The ordinary provider can seek another verified copy for a
         * hash-only open. An evicted Gallery selection instead requires the
         * publication receipt for its own account, destination and object. */
        fun published(context:Context,item:NexusRegistry.Item):NexusRegistry.RemoteLocation{
            val registry=NexusRegistry(context)
            val route=registry.galleryRouteForLocation(item.locationId)
            check(route?.accountScope==item.accountKey||route==null&&item.accountKey=="device")
            val category=route?.category?:item.sourceKind.removePrefix("downloader/")
            val key=NexusLibraryProvider.uriFor(context,item.sha256).toString()
            val (scope,proof)=NduCloudQueue(context).use{queue->
                val account=route?.accountScope?:checkNotNull(
                    queue.publicationScopes(key,category,item.displayName).singleOrNull())
                account to checkNotNull(queue.receiptForPublication(key,account,category,item.displayName,route?.destination))
            }
            check(NexusCloudPublication.publicationProven(proof,item.sha256,item.length))
            val browser=checkNotNull(NduSettings.browserForReceipt(context,scope))
            // Publishing an original records a verified remote location.
            // It need not create a second cloud-only Library item.
            val exact=checkNotNull(registry.remote(browser,proof.fsId))
            check(exact.account==browser&&exact.fsId==proof.fsId&&exact.sha256==item.sha256&&
                exact.length==item.length&&exact.md5.equals(proof.remoteMd5,true)&&exact.path==proof.path&&
                registry.hasVerifiedCloudLocation(exact))
            if(route==null){
                val old=checkNotNull(registry.evictedLocation(item))
                check(old.account==exact.account&&old.fsId==exact.fsId)
            }
            return exact
        }
    }
}
