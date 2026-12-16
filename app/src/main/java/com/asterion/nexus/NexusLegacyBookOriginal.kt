package com.asterion.nexus

import android.content.Context
import android.net.Uri

/** Old books stored a digest URI and their publisher URL, but no selected
 * location. Require the old source identity too. If the local copy was
 * released, both the exact eviction and an unambiguous verified publication
 * must describe the same remote object. Never probe a cloud stream on scroll. */
internal object NexusLegacyBookOriginal {
    fun device(app:Context,registry:NexusRegistry,item:NexusRegistry.Item):NexusSavedOriginal.Evidence{
        if(!registry.localPresent(item))return NexusSavedOriginal.unavailable
        return NexusSavedOriginal.Evidence(NexusSavedOriginal.State.ON_DEVICE,
            NexusSavedOriginal.Local(NexusLibraryProvider.uriForLocalReceipt(app,item),item.length))
    }
    fun evidence(app:Context,url:String,saved:String,comic:Boolean):NexusSavedOriginal.Evidence{
        val uri=Uri.parse(saved)
        if(uri.scheme=="content"&&uri.authority in setOf("media","downloads"))
            return NexusSavedOriginal.device(app,uri)
        val sha=uri.lastPathSegment?:return NexusSavedOriginal.unavailable
        if(!sha.matches(Regex("[0-9a-f]{64}"))||NexusLibraryProvider.uriFor(app,sha)!=uri)
            return NexusSavedOriginal.unavailable
        val registry=NexusRegistry(app)
        val kind=if(comic)"nexus-comic" else "nexus-novel"
        val item=registry.findSourceIdentity(kind,"owner",url)
            ?.takeIf{it.sha256==sha&&it.length>0}?:return NexusSavedOriginal.unavailable
        val category=if(comic)"comics" else "books"
        val evidence=NexusSavedOriginal.registered(app,registry,item,sha,item.length,
            NexusSavedOriginal.Reservation(null,category))
        if(evidence.state==NexusSavedOriginal.State.ON_DEVICE)return evidence
        val evicted=registry.evictedLocation(item)?:return NexusSavedOriginal.unavailable
        val row=evidence.publication?:return NexusSavedOriginal.unavailable
        if(evidence.binding?.browser!=evicted.account||row.fsId!=evicted.fsId||
            row.path!=evicted.path||row.sha256!=evicted.sha256||row.size!=evicted.length||
            !evicted.md5.equals(row.md5,true))return NexusSavedOriginal.unavailable
        return evidence
    }
}
