package com.asterion.nexus

import android.content.Context
import com.ailm.android.runtime.DuplicateCopies
import com.ailm.android.runtime.DuplicateRetention

/** Only a Nexus-managed unpinned acquisition can yield its offline bytes
 * to this exact verified TeraBox survivor. Never delete an independent
 * device document, a second provider original, or a remote object. */
internal class NexusDuplicateRetention(private val context:Context):DuplicateRetention {
    private fun local(copies:DuplicateCopies):NexusRegistry.Item {
        check(copies.current())
        val keeper=copies.keeper
        val donor=copies.donor
        val item=NexusLibraryProvider.selectedOriginal(context,android.net.Uri.parse(donor.uri))
        check(donor.account==null && donor.sha256==item.sha256 && item.sourceKind!="cloud-verified" &&
            (donor.uri==NexusLibraryProvider.uriFor(context,item.sha256).toString() ||
                donor.uri==NexusLibraryProvider.uriForItem(context,item).toString()))
        check(keeper.account!=null && keeper.remoteId!=null && keeper.path!=null &&
            keeper.checksum?.matches(Regex("[a-f0-9]{32}"))==true &&
            keeper.sha256==item.sha256 && donor.bytes==item.length && keeper.bytes==item.length)
        return item
    }

    private fun matches(copies:DuplicateCopies,remote:NexusRegistry.RemoteLocation):Boolean {
        val pin=copies.keeper
        return pin.account==remote.account && pin.path==remote.path && pin.remoteId==remote.fsId &&
            pin.checksum==remote.md5 && pin.sha256==remote.sha256 && pin.bytes==remote.length
    }

    override fun eligible(copies:DuplicateCopies):Boolean = runCatching {
        val item=local(copies)
        NexusCloudRetention.candidates(context,item.sha256).any { matches(copies,it) }
    }.getOrDefault(false)

    override fun isOffline(copies:DuplicateCopies):Boolean {
        val item=local(copies)
        val registry=NexusRegistry(context)
        if(registry.localPresent(item)) {
            check(registry.verifyOriginal(item))
            return true
        }
        val retained=checkNotNull(registry.evictedLocation(item))
        check(matches(copies,retained))
        val current=NexusCloudOperations.inspect(context,retained.account,retained.path)
        check(current.fsId==retained.fsId && current.md5==retained.md5 && current.bytes==retained.length)
        check(copies.current())
        return false
    }

    override fun release(copies:DuplicateCopies,active:()->Boolean) {
        val item=local(copies)
        val selected=NexusCloudRetention.candidates(context,item.sha256).single { matches(copies,it) }
        val folder=selected.path.substringBeforeLast('/').ifEmpty{"/"}
        NexusPublicationLock.withFolderLock(context.filesDir,selected.account,folder,{!active()}){
            check(!NexusCloudTreeOrganization.conflicts(context,selected.account,listOf(selected.path)))
            val proof=NexusCloudRetention.verify(context,item.sha256,selected.account,selected.fsId){!active()}
            check(matches(copies,proof.remote))
            NexusCloudPublication.withArtworkIntakeLock(context) {
                check(active() && copies.current())
                NexusCloudRetention.evict(context,proof)
            }
        }
    }

    override fun restore(copies:DuplicateCopies,active:()->Boolean) {
        val item=local(copies)
        val remote=checkNotNull(NexusRegistry(context).evictedLocation(item))
        check(matches(copies,remote) && active())
        NexusCloudOperations.restoreDuplicate(context,item,remote){active() && copies.current()}
    }
}
