package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import org.json.JSONObject
import com.openlocal.office.core.FgPermanentStorage

/** Games are projected from the existing verified delivery ledger, never a
 * second catalogue or guessed folders. Exactly selected original releases
 * own their dependencies. No secondary archive browsing or execution occurs
 * here; Android installation and Control's player retain their boundaries. */
internal object NexusGalleryGames {
    data class Release(val id:String,val title:String,val edition:String,val platform:String,
                       val admission:NexusGameInstall.Admission?,val files:List<NexusDownloadV11Contract.Receipt>)
    data class Entry(val key:String,val title:String,val previewFolder:String,val releases:List<Release>)
    private fun below(root:String,path:String)=path.startsWith(root.trimEnd('/')+"/")
    private fun commonFolder(root:String,files:List<NexusDownloadV11Contract.Receipt>):String{
        val parents=files.map{it.path.substringBeforeLast('/')}.distinct()
        val common=parents.firstOrNull()?.split('/')?.takeWhileIndexed { index,part ->
            parents.all{it.split('/').getOrNull(index)==part}
        }?.joinToString("/") ?: root
        return common.ifBlank{root}.takeIf{it==root||below(root,it)}?:root
    }

    /** null means the physical directory is not the verified Games root.
     * An empty result means no admitted selected release is available yet. */
    fun load(c:Context,account:String,path:String,folderId:Long?=null):List<Entry>?{
        if(FgPermanentStorage.current(c)?.browser!=account)return null
        return NexusDownloadV11Store(c).use{store->
            val explicit=store.destination("Games","default")?.takeIf{it.account==account}
            val retained=explicit?.let{it.path to it.remoteId}?:NexusPublicationFolders.retainedVerifiedV11Root(c,account,"games")
            if(retained==null||retained.first!=path||folderId!=null&&folderId!=retained.second)return@use null
            val groups=linkedMapOf<String,MutableList<Release>>()
            val complete=linkedMapOf<NexusDownloadV11Contract.Work,List<NexusDownloadV11Contract.Receipt>>()
            for(id in store.galleryGameWorkIds(account,path)){
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                val work=store.work(id)?:continue
                if(!work.completeInventory||work.members.isEmpty())continue
                if(work.members.any{(it.destinationModule?:work.module)!="Games"})continue
                val files=work.members.map{store.memberReceipt(id,it.id)}
                if(files.any{it==null})continue
                val exact=files.filterNotNull()
                if(exact.any{it.account!=account||it.remoteId<=0||!below(path,it.path)})continue
                if(store.status(id).state!="complete")continue
                complete[work]=exact
            }
            val updates=complete.entries.filter{NexusDownloadV11Specialist.gameUpdate(it.key)}
                .groupBy{runCatching{JSONObject(it.key.metadata).optString("baseEdition")}.getOrDefault("")}
            for((work,exact) in complete){
                if(!work.explicit||NexusDownloadV11Specialist.gameUpdate(work))continue
                val id=work.id
                val verified=work.members.zip(exact).associate{(member,receipt)->member.id to receipt.sha256}
                // Attach only verified compatible current updates. An
                // unrelated release of a similarly named game cannot hide
                // a physical folder behind this entry.
                val maintained=updates[work.edition].orEmpty().filter{(update,_)->
                    update!=work&&NexusDownloadV11Specialist.matchesOwnedBase(update,work,verified)
                }.flatMap{it.value}
                val meta=runCatching{JSONObject(work.metadata)}.getOrDefault(JSONObject())
                val title=meta.optString("gameTitle").ifBlank{work.title}
                val identity=work.identity.ifBlank{work.id}
                val admission=NexusGameInstall.admission(c,id)
                groups.getOrPut(identity){mutableListOf()}.add(Release(id,title,work.edition,meta.optString("platform"),admission,(exact+maintained).distinctBy{it.remoteId}))
            }
            groups.map{(identity,releases)->
                // Keep genuinely distinct editions and platforms behind the
                // same game band; a title collision cannot merge identities.
                val stable=releases.sortedWith(compareByDescending<Release>{it.admission!=null}.thenBy{it.edition}.thenBy{it.id})
                val representative=commonFolder(path,stable.first().files).takeUnless{it==path}.orEmpty()
                Entry(identity,stable.first().title,representative,stable)
            }.sortedWith(compareBy<Entry>{it.title.lowercase(java.util.Locale.ROOT)}.thenBy{it.key})
        }
    }

    fun open(activity:Activity,entry:Entry){
        val installs=entry.releases.mapNotNull{release->release.admission?.let{release to it}}
            .distinctBy{it.second.rosterSha}
        if(installs.isEmpty()){
            // Control does not yet expose a game execution handoff in this
            // Nexus integration. Never launch an arbitrary package member,
            // run a non-Android package, port or rebuild it here.
            AlertDialog.Builder(activity).setTitle(entry.title)
                .setMessage("This game is preserved with its verified package. A compatible Android installation or Control game-player handoff is not available.")
                .setPositiveButton("Back",null).show()
            return
        }
        fun confirm(admission:NexusGameInstall.Admission){
            AlertDialog.Builder(activity).setTitle(entry.title)
                .setMessage("Install this verified game through Android? Its Gallery files remain unchanged.")
                .setPositiveButton("Install"){_,_->NexusGameInstall.open(activity,admission)}
                .setNegativeButton("Cancel",null).show()
        }
        if(installs.size==1){confirm(installs.single().second);return}
        // User chooses between real complete verified Android editions,
        // never between package files or dependency parts.
        AlertDialog.Builder(activity).setTitle(entry.title)
            .setItems(installs.map{(release,_)->release.edition.ifBlank{release.title}}.toTypedArray()){_,index->
                confirm(installs[index].second)
            }.setNegativeButton("Cancel",null).show()
    }

    private inline fun <T>List<T>.takeWhileIndexed(predicate:(Int,T)->Boolean):List<T>{
        var count=0
        while(count<size&&predicate(count,this[count]))count++
        return subList(0,count)
    }
}
