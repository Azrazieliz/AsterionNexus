package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.TeraBoxRemoteQueue
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import com.openlocal.office.core.FgProviderRateGate
import java.util.concurrent.Executors
import java.util.Locale
import java.text.Normalizer
import java.io.IOException
import java.io.InterruptedIOException

internal class DestinationMappingRequired(message:String):IOException("Download destination: "+message)
internal class DestinationMappingPending(message:String):IOException("Download destination: "+message)

/** The provider's existing, account-specific folder hierarchy is authoritative.
 * Auto-mapping never creates a folder, guesses an ambiguous route or changes
 * the destination of a possibly submitted publication. */
internal object NexusPublicationFolders {
    private const val PREF="nexus_publication_folders"
    private val worker=Executors.newSingleThreadExecutor()
    private val labels=linkedMapOf(
        "images" to "Artwork","kuroha" to "Pixiv","kyora" to "Cosplay","x" to "X",
        "comics" to "Comics","books" to "Books","videos" to "Videos","games" to "Games",
        "assets" to "3D assets","koikatsu" to "Koikatsu","torrents" to "Torrents",
        "creators" to "Creators","audio" to "Audio","originals" to "Other files")
    private fun key(scope:String,category:String):String{
        require(scope.matches(Regex("[0-9a-f-]{36}"))&&category in labels)
        return scope+":"+category
    }
    // Hints only; never probes guessed paths as if they were authorized.
    internal fun knownCandidates(category:String):List<String> = when(category){
        "images","kuroha"->listOf("/Art/Artworks")
        "kyora"->listOf("/Art/Cosplay","/Cosplay")
        "x"->listOf("/X")
        "comics"->listOf("/Comics","/Books/Comics")
        "books"->listOf("/Books")
        "videos"->listOf("/Videos")
        "games"->listOf("/Games")
        "assets"->listOf("/Assets")
        "koikatsu"->listOf("/Apps/Koikatsu","/Koikatsu","/Assets/Koikatsu")
        "torrents"->listOf("/Torrents")
        "creators"->listOf("/Creators")
        "audio"->listOf("/Audio","/Music")
        else->emptyList()
    }
    private fun normalized(value:String):String =
        Normalizer.normalize(value,Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .trim().replace(Regex("[\\s_-]+")," ")
    private val categoryAliases=mapOf(
        "videos" to setOf("videos","video","vidéos","vidéo","movies","films","anime","animation","tv shows"),
        "books" to setOf("books","book","ebooks","livres","e books","novels","novel","light novels","light novel"),
        "comics" to setOf("comics","comic","manga","manhwa","manhua","bd","bandes dessinées","webtoons"),
        "images" to setOf("artworks","illustrations","artwork","images"),
        "kuroha" to setOf("artworks","pixiv","illustrations"),
        "kyora" to setOf("cosplay"),
        "x" to setOf("x","twitter"),
        "games" to setOf("games","jeux","video games","visual novels"),
        "assets" to setOf("assets","3d assets","3d models","modèles 3d"),
        "koikatsu" to setOf("koikatsu"),
        "torrents" to setOf("torrents"),
        "creators" to setOf("creators","créateurs"),
        "audio" to setOf("audio","music","musique","sound","songs"),
        "originals" to setOf("originals","other files","autres fichiers"))
    private val collectionRoots=setOf("media","médias","library","bibliothèque","art","collections",
        "entertainment","downloads","téléchargements","books","livres","assets","apps","applications","software")
    private fun ownerObserved(category:String):String?=when(category){
        "images","kuroha"->"/Art/Artworks"
        "kyora"->"/Art/Cosplay"
        "koikatsu"->"/Apps/Koikatsu"
        else->null
    }
    internal fun adaptiveCandidate(category:String,folders:Collection<String>):String?{
        val names=categoryAliases[category].orEmpty()
        if(names.isEmpty())return null
        val candidates=folders.distinct().filter{path->
            runCatching{NduSettings.validateDirectory(path)==path}.getOrDefault(false)&&
                normalized(path.substringAfterLast('/')) in names
        }
        // The observed owner hierarchy takes priority only if that exact
        // existing folder was actually returned by this account.
        ownerObserved(category)?.takeIf{it in candidates}?.let{return it}
        val general=when(category){
            "videos"->setOf("videos","video","vidéos","vidéo")
            "books"->setOf("books","book","ebooks","livres","e books")
            "comics"->setOf("comics","comic","manga","bd","bandes dessinées")
            "audio"->setOf("audio","music","musique")
            else->emptySet()
        }
        val preferred=candidates.filter{normalized(it.substringAfterLast('/')) in general}
        return (preferred.ifEmpty{candidates}).singleOrNull()
    }

    private data class Snapshot(val paths:List<String>,val complete:Boolean,val at:Long)
    private val snapshots=java.util.concurrent.ConcurrentHashMap<String,Snapshot>()
    private fun checkpoint(cloud:FgTeraboxClient,scope:String){
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Destination mapping cancelled")
        cloud.requireScope(scope)
    }
    /** Reuse a complete recursive metadata index. During a cold/incomplete
     * index inspect the actual collection containers (including Apps) once.
     * Do not enumerate 400K media files or probe every category separately. */
    private fun scanDestinations(context:Context,cloud:FgTeraboxClient,scope:String,force:Boolean=false):Snapshot{
        checkpoint(cloud,scope)
        val now=android.os.SystemClock.elapsedRealtime()
        if(!force)snapshots[scope]?.takeIf{now-it.at in 0L..60_000L}?.let{return it}
        val indexed=FgTeraboxSearchIndex(context,cloud,scope,null).use{it.destinationFolders()}
        if(indexed.complete)return Snapshot(indexed.paths,true,now).also{snapshots[scope]=it}
        val folders=linkedSetOf<String>()
        val pending=java.util.ArrayDeque<Pair<String,Int>>().apply{add("/" to 0)}
        val seen=hashSetOf<String>()
        val deadline=now+20_000L
        var pages=0
        var complete=true
        while(pending.isNotEmpty()){
            val (parent,depth)=pending.removeFirst()
            if(!seen.add(parent))continue
            val entriesSeen=hashSetOf<String>()
            var page=1
            while(true){
                checkpoint(cloud,scope)
                if(pages>=64||android.os.SystemClock.elapsedRealtime()>=deadline){complete=false;break}
                val entries=cloud.refreshDirectoryPage(parent,page);pages++
                for(i in 0 until entries.length()){
                    val row=entries.optJSONObject(i)?:throw DestinationMappingPending("Incomplete directory listing")
                    val path=row.optString("path")
                    if(!NexusFolderPolicy.directChild(parent,path)||!entriesSeen.add(path))
                        throw DestinationMappingPending("Directory pagination changed; retry mapping")
                    if(row.optInt("isdir",0)==1){
                        folders.add(path)
                        if(depth<4&&normalized(path.substringAfterLast('/')) in collectionRoots)
                            pending.add(path to depth+1)
                    }
                }
                if(entries.length()<FgTeraboxClient.pageSize())break
                page++
            }
            if(!complete)break
        }
        checkpoint(cloud,scope)
        // The complete recursive snapshot can supply deep locations outside
        // the collection-container scan. Refresh cannot erase its evidence.
        if(indexed.complete){
            folders.addAll(indexed.paths)
        }
        return Snapshot(folders.toList(),complete||indexed.complete,
            android.os.SystemClock.elapsedRealtime()).also{snapshots[scope]=it}
    }
    internal fun requireExisting(cloud:FgTeraboxClient,scope:String,path:String):String{
        val folder=NduSettings.validateDirectory(path)
        checkpoint(cloud,scope)
        if(!cloud.existingDirectory(folder))
            throw DestinationMappingRequired("Existing folder not found: "+folder)
        checkpoint(cloud,scope)
        return folder
    }
    private fun configured(context:Context,scope:String,category:String):String?=
        context.getSharedPreferences(PREF,0).getString(key(scope,category),null)
    private fun automatic(context:Context,scope:String,category:String):String?=
        context.getSharedPreferences(PREF,0).getString("automatic:"+key(scope,category),null)
    private fun store(context:Context,scope:String,category:String,folder:String){
        check(context.getSharedPreferences(PREF,0).edit().putString(key(scope,category),folder)
            .remove("automatic:"+key(scope,category)).commit()){"Folder selection not saved"}
    }
    /** Adopt legacy explicit folder settings exactly once for the previously
     * bound account. Never inherit another account's global directory choices. */
    @Synchronized internal fun migrateLegacy(context:Context,browserScope:String,uploadScope:String){
        if(browserScope.isBlank()||uploadScope.isBlank()||NduSettings.currentAccountScope(context)!=uploadScope)return
        val prefs=context.getSharedPreferences(PREF,0)
        if(prefs.getBoolean("legacy_adopted",false))return
        val editor=prefs.edit()
        for(category in labels.keys){
            val target=key(browserScope,category)
            val old=NduSettings.configuredDestination(context,category)
            if(!prefs.contains(target)&&old!=null)editor.putString(target,old)
        }
        check(editor.putBoolean("legacy_adopted",true).commit()){"Legacy folder binding could not be preserved"}
    }
    internal fun configuredForJob(context:Context,uploadScope:String,category:String):String?{
        if(uploadScope.isBlank())return null
        val account=NduSettings.uploadAccounts(context).firstOrNull{it.scope==uploadScope}?:return null
        val active=NexusCloudPublication.publicationScope(context)
        if(active==account.browserScope)migrateLegacy(context,account.browserScope,account.scope)
        // Only explicit choices are pinned at enqueue. Automatic evidence is
        // verified by the shared worker immediately before pinning.
        return configured(context,account.browserScope,category)
    }
    internal fun forJob(context:Context,queue:NduCloudQueue,job:NduCloudQueue.Job,account:NduSettings.UploadAccount):String{
        check(job.accountScope==account.scope&&NduSettings.stillAuthorized(context,account)){"Publication account changed"}
        val cloud=FgTeraboxClient.forScope(context,account.browserScope)
        job.destination?.let{return requireExisting(cloud,account.browserScope,it)}
        val selected=resolveForAccount(context,account,job.category)
        val pinned=queue.pinDestination(job,selected)
        return if(pinned==selected)pinned else requireExisting(cloud,account.browserScope,pinned)
    }
    private fun wakeUnrouted(context:Context,account:NduSettings.UploadAccount,category:String){
        NduCloudQueue(context).use{it.retryUnroutedCategory(account.scope,category)}
        TeraBoxRemoteQueue(context).use{it.retryUnroutedCategory(account.scope,category)}
    }
    internal fun resolveForAccount(context:Context,account:NduSettings.UploadAccount,category:String):String =
        resolve(context,account,category,null,false)

    private fun resolve(context:Context,account:NduSettings.UploadAccount,category:String,shared:Snapshot?,refresh:Boolean):String{
        check(NduSettings.stillAuthorized(context,account)){"Publication account changed"}
        val cloud=FgTeraboxClient.forScope(context,account.browserScope)
        val scope=account.browserScope
        val explicit=configuredForJob(context,account.scope,category)
        if(explicit!=null)return requireExisting(cloud,scope,explicit)
        val prefs=context.getSharedPreferences(PREF,0)
        val automaticKey="automatic:"+key(scope,category)
        if(!refresh){
            automatic(context,scope,category)?.let{cached->
                // A failed network/session/rate check is not a missing path.
                if(cloud.existingDirectory(cached))return cached
                check(prefs.edit().remove(automaticKey).commit()){"Stale destination could not be cleared"}
                snapshots.remove(scope)
            }
        }
        val snapshot=shared?:scanDestinations(context,cloud,scope,refresh)
        val candidate=adaptiveCandidate(category,snapshot.paths)
        if(!snapshot.complete&&(candidate==null||candidate!=ownerObserved(category)))
            throw DestinationMappingPending(labels.getValue(category)+" folder catalogue incomplete; retry or select an existing folder")
        if(candidate==null)throw DestinationMappingRequired(labels.getValue(category)+" has no unique existing folder; choose one in Library")
        val selected=requireExisting(cloud,scope,candidate)
        check(NduSettings.stillAuthorized(context,account)){"Publication account changed"}
        // A manual choice made during automatic discovery wins without
        // redirecting any existing pinned publication obligation.
        configured(context,scope,category)?.let{return requireExisting(cloud,scope,it)}
        check(prefs.edit().putString(automaticKey,selected).commit()){"Automatic destination not saved"}
        return selected
    }
    private fun errorText(error:Throwable):String=when(error){
        is DestinationMappingRequired,is DestinationMappingPending,is FgTeraboxClient.MetadataFailure,is FgProviderRateGate.RateLimitedException->error.message.orEmpty()
        else->"Folder verification unavailable ("+error.javaClass.simpleName+")"
    }
    /** Downloading's contextual action displays the actual route table, not a
     * second settings store or a new destination hierarchy. */
    fun showMappings(activity:Activity,scope:String,notice:String=""){
        if(activity.isFinishing||activity.isDestroyed)return
        val context=activity.applicationContext
        val account=FgTeraboxClient.accounts(context).firstOrNull{it.scope==scope}?:return
        val message=buildString{
            if(notice.isNotBlank())append(notice).append("\n\n")
            for((category,label) in labels){
                val explicit=configured(context,scope,category)
                val mapped=automatic(context,scope,category)
                append(label).append(" — ").append(if(explicit!=null)"Manual" else if(mapped!=null)"Automatic (saved)" else "Not mapped").append('\n')
                append(explicit?:mapped?:"Choose existing folder or auto-map").append("\n\n")
            }
            append("Manual choices stay in force. Already pinned jobs keep their destinations.")
        }
        AlertDialog.Builder(activity).setTitle("Download destinations · "+account.label)
            .setMessage(message).setNegativeButton("Close",null)
            .setPositiveButton("Auto-map"){_,_->
                val progress=AlertDialog.Builder(activity).setMessage("Checking existing download folders").setCancelable(false).show()
                worker.execute{
                    val result=runCatching{
                        val upload=NduSettings.uploadAccount(context,scope)?:throw DestinationMappingRequired("Connect this download account")
                        val cloud=FgTeraboxClient.forScope(context,scope)
                        val snapshot=scanDestinations(context,cloud,scope,true)
                        val problems=mutableListOf<String>()
                        var mapped=0
                        for(category in labels.keys){
                            checkpoint(cloud,scope)
                            try{
                                resolve(context,upload,category,snapshot,true)
                                wakeUnrouted(context,upload,category);mapped++
                            }catch(failure:Exception){
                                if(failure is InterruptedException||Thread.currentThread().isInterrupted)throw failure
                                problems.add(labels.getValue(category)+": "+errorText(failure))
                                if(failure is FgProviderRateGate.RateLimitedException||
                                    (failure is FgTeraboxClient.MetadataFailure&&failure.sessionExpired))break
                            }
                        }
                        com.azrael.pixivdumpsync.NduCloudScheduler.requestImmediate(context)
                        "$mapped of ${labels.size} routes verified"+if(problems.isEmpty())"" else "\n"+problems.joinToString("\n")
                    }
                    activity.runOnUiThread{
                        if(!activity.isFinishing&&!activity.isDestroyed){
                            progress.dismiss()
                            showMappings(activity,scope,result.getOrElse(::errorText))
                        }
                    }
                }
            }.show()
    }
    fun choose(activity:Activity,scope:String,folder:String){
        val categories=labels.keys.toList()
        AlertDialog.Builder(activity).setTitle("Use "+folder+" for")
            .setItems(labels.values.toTypedArray()){_,index->
                val category=categories[index]
                val progress=AlertDialog.Builder(activity).setMessage("Checking existing folder").setCancelable(false).show()
                worker.execute{
                    val result=runCatching{
                        val context=activity.applicationContext
                        val cloud=FgTeraboxClient.forScope(context,scope)
                        val selected=requireExisting(cloud,scope,folder)
                        store(context,scope,category,selected)
                        snapshots.remove(scope)
                        NduSettings.uploadAccount(context,scope)?.let{wakeUnrouted(context,it,category)}
                        com.azrael.pixivdumpsync.NduCloudScheduler.requestImmediate(context)
                    }
                    activity.runOnUiThread{
                        if(!activity.isFinishing&&!activity.isDestroyed){
                            progress.dismiss()
                            android.widget.Toast.makeText(activity,
                                result.fold({"Destination saved"},{errorText(it)}),
                                android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }.setNegativeButton("Cancel",null).show()
    }
}
