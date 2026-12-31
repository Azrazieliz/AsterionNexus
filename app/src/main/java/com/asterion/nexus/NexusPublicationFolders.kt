package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.DirectDownloadRetry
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
 * Only an unbound publication with complete evidence of absence may create
 * its conventional folder. Retained destinations never follow a new mapping. */
internal object NexusPublicationFolders {
    private const val PREF="nexus_publication_folders"
    private val worker=Executors.newSingleThreadExecutor()
    private val labels=linkedMapOf(
        "images" to "Images","kuroha" to "Pixiv","kyora" to "Cosplay","x" to "X",
        "comics" to "Comics","books" to "Books","videos" to "Video","games" to "Games",
        "assets" to "3D assets","koikatsu" to "Koikatsu","torrents" to "Torrents",
        "creators" to "Creators","audio" to "Audio","originals" to "Other files")
    private fun key(scope:String,category:String):String{
        require(scope.matches(Regex("[0-9a-f-]{36}"))&&category in labels)
        return scope+":"+category
    }
    // Conventional path hints may be checked through the authorized
    // account's metadata endpoint. Never create or use an unverified path.
    internal fun knownCandidates(category:String):List<String> = when(category){
        "images"->listOf("/Images")
        "kuroha"->listOf("/Art/Artworks")
        "kyora"->listOf("/Art/Cosplay","/Cosplay")
        "x"->listOf("/X")
        "comics"->listOf("/Comics","/Books/Comics")
        "books"->listOf("/Books")
        "videos"->listOf("/Video")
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
        "videos" to setOf("video"),
        "books" to setOf("books","book","ebooks","livres","e books","novels","novel","light novels","light novel"),
        "comics" to setOf("comics","comic","manga","manhwa","manhua","bd","bandes dessinées","webtoons"),
        "images" to setOf("images"),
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
        "kuroha"->"/Art/Artworks"
        "kyora"->"/Art/Cosplay"
        "koikatsu"->"/Apps/Koikatsu"
        else->null
    }
    internal fun matchingCandidates(category:String,folders:Collection<String>):List<String>{
        val names=categoryAliases[category].orEmpty()
        return folders.distinct().filter{path->
            runCatching{NduSettings.validateDirectory(path)==path}.getOrDefault(false)&&
                normalized(path.substringAfterLast('/')) in names
        }
    }

    /** Old automatic hints (such as Artworks or Films) are not an explicit
     * account choice. Ignore them on new generic jobs, keeping already
     * pinned destinations and manual/specialist mappings unchanged. */
    internal fun cacheMatchesCategory(category:String,path:String):Boolean =
        category !in setOf("images","videos")||matchingCandidates(category,listOf(path)).isNotEmpty()

    internal fun adaptiveCandidate(category:String,folders:Collection<String>):String?{
        val candidates=matchingCandidates(category,folders)
        // The observed owner hierarchy takes priority only when verified.
        ownerObserved(category)?.takeIf{it in candidates}?.let{return it}
        val general=when(category){
            "books"->setOf("books","book","ebooks","livres","e books")
            "comics"->setOf("comics","comic","manga","bd","bandes dessinées")
            "audio"->setOf("audio","music","musique")
            else->emptySet()
        }
        val preferred=candidates.filter{normalized(it.substringAfterLast('/')) in general}
        return (preferred.ifEmpty{candidates}).singleOrNull()
    }

    /** Complete means the retained recursive catalogue has a baseline
     * and no pending work, or all bounded collection containers were
     * checked. It never certifies a candidate's current existence. */
    private data class Snapshot(val paths:List<String>,val complete:Boolean,val at:Long)
    private val snapshots=java.util.concurrent.ConcurrentHashMap<String,Snapshot>()
    private fun checkpoint(cloud:FgTeraboxClient,scope:String){
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Destination mapping cancelled")
        cloud.requireScope(scope)
    }
    /** Read indexed folder names first, irrespective of catalogue age.
     * Only a cold or explicit refresh inspects collection containers.
     * No media bytes and no account-wide recursive scan for mapping. */
    private fun scanDestinations(context:Context,cloud:FgTeraboxClient,scope:String,force:Boolean=false):Snapshot{
        checkpoint(cloud,scope)
        val now=android.os.SystemClock.elapsedRealtime()
        if(!force)snapshots[scope]?.takeIf{now-it.at in 0L..60_000L}?.let{return it}
        val indexed=FgTeraboxSearchIndex(context,cloud,scope,null).use{it.destinationFolders()}
        if(indexed.complete&&!force)return Snapshot(indexed.paths,true,now).also{snapshots[scope]=it}
        val folders=linkedSetOf<String>().apply{addAll(indexed.paths)}
        val pending=java.util.ArrayDeque<Pair<String,Int>>().apply{add("/" to 0)}
        val visited=hashSetOf<String>()
        val deadline=now+20_000L
        var fetchedPages=0
        var collectionComplete=true
        while(pending.isNotEmpty()){
            val (parent,depth)=pending.removeFirst()
            if(!visited.add(parent))continue
            val entriesSeen=hashSetOf<String>()
            val observedFolders=linkedSetOf<String>()
            var page=1
            var parentComplete=false
            // A large Books/Assets container cannot starve the remaining
            // collection roots. Reuse its saved metadata on later attempts.
            val pageLimit=if(parent=="/")256 else 32
            while(page<=pageLimit){
                checkpoint(cloud,scope)
                if(android.os.SystemClock.elapsedRealtime()>=deadline)break
                val cached=if(!force||page>1)cloud.cachedDirectoryPage(parent,page,false) else null
                val entries=if(cached!=null)cached else{
                    if(fetchedPages>=16)break
                    fetchedPages++
                    cloud.refreshDirectoryPage(parent,page)
                }
                for(i in 0 until entries.length()){
                    val row=entries.optJSONObject(i)?:throw DestinationMappingPending("Incomplete directory listing")
                    val path=row.optString("path")
                    if(!NexusFolderPolicy.directChild(parent,path)||!entriesSeen.add(path))
                        throw DestinationMappingPending("Directory pagination changed; retry mapping")
                    if(row.optInt("isdir",0)==1)observedFolders.add(path)
                }
                if(entries.length()<FgTeraboxClient.pageSize()){
                    parentComplete=true
                    break
                }
                page++
            }
            // Replace only the direct folder evidence of an exhausted
            // container. Keep deep retained candidates for live verification.
            if(parentComplete)folders.removeAll{NexusFolderPolicy.directChild(parent,it)&&it !in observedFolders}
            else collectionComplete=false
            folders.addAll(observedFolders)
            if(depth<3)observedFolders.filter{normalized(it.substringAfterLast('/')) in collectionRoots}
                .forEach{pending.add(it to depth+1)}
            else if(observedFolders.any{normalized(it.substringAfterLast('/')) in collectionRoots})
                collectionComplete=false
            if(android.os.SystemClock.elapsedRealtime()>=deadline){collectionComplete=false;break}
        }
        checkpoint(cloud,scope)
        return Snapshot(folders.toList(),indexed.complete||collectionComplete&&pending.isEmpty(),
            android.os.SystemClock.elapsedRealtime()).also{snapshots[scope]=it}
    }

    /** Filter stale names before resolving ambiguity. Missing candidates
     * are excluded only after a successful metadata absence check. An
     * unavailable provider throws and leaves the saved mapping intact. */
    internal fun verifiedCandidate(category:String,observed:Collection<String>,
                                   complete:Boolean,exists:(String)->Boolean):String?{
        val owner=ownerObserved(category)
        if(owner!=null&&exists(owner))return owner
        val candidates=matchingCandidates(category,observed+knownCandidates(category))
            .filter{it!=owner}
        if(candidates.size>24)throw DestinationMappingRequired(labels.getValue(category)+
            " has multiple candidate folders; choose an existing folder")
        val verified=candidates.filter(exists)
        val selected=adaptiveCandidate(category,verified)
        if(selected==null){
            if(verified.isNotEmpty())throw DestinationMappingRequired(labels.getValue(category)+
                " has multiple existing candidate folders")
            if(!complete)throw DestinationMappingPending(labels.getValue(category)+
                " folder catalogue incomplete; retry or select an existing folder")
            return null
        }
        if(!complete&&selected !in knownCandidates(category))
            throw DestinationMappingPending(labels.getValue(category)+
                " folder catalogue incomplete; retry or select an existing folder")
        return selected
    }
    internal fun requireExisting(cloud:FgTeraboxClient,scope:String,path:String):String{
        val folder=NduSettings.validateDirectory(path)
        checkpoint(cloud,scope)
        if(!cloud.existingDirectory(folder))
            throw DestinationMappingRequired("Existing folder not found: "+folder)
        checkpoint(cloud,scope)
        return folder
    }
    /** One live observation proves both the path type and the provider id.
     * An already-pinned id can never be replaced by a same-named folder. */
    internal fun requireIdentity(cloud:FgTeraboxClient,scope:String,path:String,expected:Long?=null):Pair<String,Long>{
        val folder=NduSettings.validateDirectory(path)
        checkpoint(cloud,scope)
        val id=cloud.directoryIdentity(scope,folder)
        check(id>0&&(expected==null||expected==id)){"Reserved publication folder identity changed"}
        checkpoint(cloud,scope)
        return folder to id
    }
    internal fun configured(context:Context,scope:String,category:String):String?=
        context.getSharedPreferences(PREF,0).getString(key(scope,category),null)
    private fun automatic(context:Context,scope:String,category:String):String?=
        context.getSharedPreferences(PREF,0).getString("automatic:"+key(scope,category),null)
    @Synchronized private fun store(context:Context,scope:String,category:String,folder:String,folderId:Long?=null){
        val mapping=key(scope,category)
        val edit=context.getSharedPreferences(PREF,0).edit().putString(mapping,folder).remove("automatic:"+mapping)
            .remove("v11-bound-mode:"+mapping).remove("v11-bound-path:"+mapping).remove("v11-bound-id:"+mapping)
        if(folderId!=null&&folderId>0)edit.putString("v11-bound-mode:"+mapping,"manual").putString("v11-bound-path:"+mapping,folder).putLong("v11-bound-id:"+mapping,folderId)
        check(edit.commit()){"Folder selection not saved"}
    }
    /** Adopt legacy explicit folder settings exactly once for the previously
     * bound account. Never inherit another account's global directory choices. */
    @Synchronized internal fun migrateLegacy(context:Context,browserScope:String,uploadScope:String){
        if(browserScope.isBlank()||uploadScope.isBlank()||NduSettings.currentAccountScope(context)!=uploadScope)return
        val prefs=context.getSharedPreferences(PREF,0)
        if(prefs.getBoolean("legacy_adopted",false))return
        // Global folder preferences belonged only to the original donor.
        val former=context.getSharedPreferences("nocturne_ndus_cloud",0)
        if(former.getString("account_scope",null)!=uploadScope)return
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
        // The worker obtains the live directory ID inside the folder lock
        // and compares it to this exact row before opening a source. Probing
        // the same path outside the lock would provide no additional fence.
        job.destination?.let{path->
            require(NduSettings.validateDirectory(path)==path)
            return path
        }
        val selected=resolveForAccount(context,account,job.category)
        check(NduSettings.stillAuthorized(context,account)){"Publication account changed"}
        val pinned=queue.pinDestination(job,selected)
        return if(pinned==selected)pinned else requireExisting(cloud,account.browserScope,pinned)
    }
    private fun wakeUnrouted(context:Context,account:NduSettings.UploadAccount,category:String){
        NduCloudQueue(context).use{it.retryUnroutedCategory(account.scope,category)}
        TeraBoxRemoteQueue(context).use{it.retryUnroutedCategory(account.scope,category)}
        NexusDownloadV11Runtime.kick(context)
    }
    /** Core's media-category correction resolves existing folders only.
     * Never create a path as a side effect of identifying a Character.
     * An explicit mapping remains authoritative; actual provider identity
     * is rechecked at the destination mutation boundary. */
    internal fun organizationRoot(context:Context,cloud:FgTeraboxClient,scope:String,category:String):Pair<String,Long>?{
        require(category=="kuroha"||category=="kyora")
        configured(context,scope,category)?.let{return requireIdentity(cloud,scope,it)}
        val observed=automatic(context,scope,category)
        if(observed!=null&&cacheMatchesCategory(category,observed)&&cloud.existingDirectory(observed))
            return requireIdentity(cloud,scope,observed)
        val owner=ownerObserved(category)
        if(owner!=null&&cloud.existingDirectory(owner))return requireIdentity(cloud,scope,owner)
        val retained=FgTeraboxSearchIndex(context,cloud,scope,null).use{it.destinationFolders()}
        val selected=verifiedCandidate(category,retained.paths,retained.complete){path->cloud.existingDirectory(path)}
            ?:return null
        return requireIdentity(cloud,scope,selected)
    }

    internal fun resolveForAccount(context:Context,account:NduSettings.UploadAccount,category:String):String =
        resolve(context,account,category,null,false)

    /** Revision 11 obtains an existing destination only. No routine
     * media acquisition is allowed to create a guessed Library folder. */
    internal fun existingForV11(context:Context,account:NduSettings.UploadAccount,category:String):String =
        resolve(context,account,category,null,false,existingOnly=true)


    /** Resolve a moved folder only when the very same provider ID is
     * independently observed at exactly one current path. A stale index
     * entry, inaccessible provider or similarly-named folder is not proof. */
    internal fun relocatedV11Folder(context:Context,cloud:FgTeraboxClient,scope:String,path:String,folderId:Long):String?{
        require(folderId>0)
        val candidates=FgTeraboxSearchIndex(context,cloud,scope,null).use{it.folderPathsForIdentity(scope,folderId)}
        val verified=candidates.filter{candidate->
            candidate!=path&&candidate!="/"&&cloud.existingDirectory(candidate)&&cloud.directoryIdentity(scope,candidate)==folderId
        }.distinct()
        checkpoint(cloud,scope)
        return verified.singleOrNull()
    }

    /** Persist positive provider identity evidence for an ordinary V11 route.
     * A user-selected folder may follow its own rename/move, never silently
     * become another folder that happens to occupy the old name. No remote
     * operation is performed under the short preference compare-and-set. */
    /** Read the last independently verified destination identity without
     * account probing, migration, folder creation or refreshing on Gallery
     * composition. The caller must fence it to the retained folder id. */
    internal fun retainedVerifiedV11Root(context:Context,scope:String,category:String):Pair<String,Long>?{
        val mapping=key(scope,category)
        val prefs=context.getSharedPreferences(PREF,0)
        val manual=configured(context,scope,category)
        val path=manual?:automatic(context,scope,category)?:return null
        val mode=if(manual!=null)"manual" else "automatic"
        val id=prefs.getLong("v11-bound-id:"+mapping,0)
        return (path to id).takeIf{id>0&&prefs.getString("v11-bound-path:"+mapping,null)==path&&
            prefs.getString("v11-bound-mode:"+mapping,null)==mode}
    }

    internal fun verifiedV11Root(context:Context,account:NduSettings.UploadAccount,category:String):Pair<String,Long>{
        check(NduSettings.stillAuthorized(context,account))
        val scope=account.browserScope;val mapping=key(scope,category)
        val cloud=FgTeraboxClient.forScope(context,scope)
        val manual=configuredForJob(context,account.scope,category)
        val prefs=context.getSharedPreferences(PREF,0)
        val current=manual?:automatic(context,scope,category)
        val mode=if(manual!=null)"manual" else "automatic"
        val savedPath=prefs.getString("v11-bound-path:"+mapping,null)
        val savedMode=prefs.getString("v11-bound-mode:"+mapping,null)
        val savedId=prefs.getLong("v11-bound-id:"+mapping,0L)
        if(current!=null&&savedPath==current&&savedMode==mode&&savedId>0L){
            val observed=try{cloud.directoryIdentity(scope,current)}catch(e:Exception){
                // Absence needs a successful exact-parent observation.
                // Transport/authentication failure never clears the mapping.
                if(cloud.existingDirectory(current))throw e
                -1L
            }
            if(observed==savedId)return current to savedId
            val moved=relocatedV11Folder(context,cloud,scope,current,savedId)
                ?:throw DestinationMappingPending("Previously verified "+labels.getValue(category)+" folder is not yet located")
            synchronized(this){
                check(configured(context,scope,category)==manual&&
                    (manual!=null||automatic(context,scope,category)==current)){"Destination selection changed"}
                check(prefs.getString("v11-bound-path:"+mapping,null)==savedPath&&prefs.getLong("v11-bound-id:"+mapping,0L)==savedId)
                check(NduSettings.stillAuthorized(context,account))
                val bindingKey=if(manual!=null)mapping else "automatic:"+mapping
                check(prefs.edit().putString(bindingKey,moved).putString("v11-bound-path:"+mapping,moved).commit())
            }
            // Require exact actual identity again before returning a path.
            return requireIdentity(cloud,scope,moved,savedId)
        }
        val path=manual?:existingForV11(context,account,category)
        val verified=requireIdentity(cloud,scope,path)
        synchronized(this){
            check(NduSettings.stillAuthorized(context,account))
            check(configured(context,scope,category)==manual&&
                (manual!=null||automatic(context,scope,category)==path)){"Destination selection changed"}
            check(prefs.edit().putString("v11-bound-mode:"+mapping,mode).putString("v11-bound-path:"+mapping,path)
                .putLong("v11-bound-id:"+mapping,verified.second).commit())
        }
        return verified
    }

    private fun resolve(context:Context,account:NduSettings.UploadAccount,category:String,shared:Snapshot?,refresh:Boolean,existingOnly:Boolean=false):String{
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
                if(cacheMatchesCategory(category,cached)&&cloud.existingDirectory(cached)){
                    checkpoint(cloud,scope)
                    check(NduSettings.stillAuthorized(context,account)){"Publication account changed"}
                    configured(context,scope,category)?.let{return requireExisting(cloud,scope,it)}
                    return cached
                }
                check(prefs.edit().remove(automaticKey).commit()){"Stale destination could not be cleared"}
                snapshots.remove(scope)
            }
        }
        // An explicitly observed owner hierarchy needs no account-wide
        // enumeration. Verify it directly on this authorized account.
        val checked=hashMapOf<String,Boolean>()
        fun exists(path:String):Boolean=checked.getOrPut(path){
            checkpoint(cloud,scope)
            cloud.existingDirectory(path).also{checkpoint(cloud,scope)}
        }
        val owner=ownerObserved(category)
        fun discover():String?{
            val snapshot=shared?:scanDestinations(context,cloud,scope,refresh)
            return verifiedCandidate(category,snapshot.paths,snapshot.complete,::exists)
        }
        val selected = (if(owner!=null&&exists(owner))owner else if(shared==null&&!refresh){
            DownloadDestinationDiscovery.resolve(knownCandidates(category),{
                // Read the already indexed names only. A cold library can
                // still resolve its known root; listing children of other
                // collection roots is not a dependency of that transfer.
                val retained=FgTeraboxSearchIndex(context,cloud,scope,null).use{it.destinationFolders()}
                matchingCandidates(category,retained.paths + snapshots[scope]?.paths.orEmpty())
            },::exists,::discover)
        }else discover())
            ?:if(refresh||existingOnly)throw DestinationMappingRequired("No existing folder for "+labels.getValue(category))
            else createMissingDestination(context,account,category,cloud)
        check(NduSettings.stillAuthorized(context,account)){"Publication account changed"}
        checkpoint(cloud,scope)
        // A manual choice made during automatic discovery wins without
        // redirecting any existing pinned publication obligation.
        configured(context,scope,category)?.let{return requireExisting(cloud,scope,it)}
        check(prefs.edit().putString(automaticKey,selected).commit()){"Automatic destination not saved"}
        return selected
    }
    // Only a completed, unambiguous absence observation can reach this
    // path. Never synthesize a replacement for a pinned or manual folder.
    private val creationLock=Any()
    private fun createMissingDestination(context:Context,account:NduSettings.UploadAccount,category:String,
                                         cloud:FgTeraboxClient):String=synchronized(creationLock){
        val scope=account.browserScope
        fun current()=NduSettings.configured(context)&&NduSettings.stillAuthorized(context,account)&&
            com.azrael.pixivdumpsync.AppPower.enabled(context)&&!Thread.currentThread().isInterrupted
        check(current())
        configured(context,scope,category)?.let{return@synchronized requireExisting(cloud,scope,it)}
        val target=ownerObserved(category)?:knownCandidates(category).firstOrNull()?:"/Originals"
        var parent="/"
        for(name in target.drop(1).split('/')){
            val path=parent.trimEnd('/')+"/"+name
            if(!cloud.existingDirectory(path)){
                val id=cloud.createDirectorySelected(scope,parent,cloud.directoryIdentity(scope,parent),name){
                    current()&&configured(context,scope,category)==null
                }
                check(cloud.directoryIdentity(scope,path)==id){"New folder changed"}
            }
            parent=path
        }
        check(current())
        snapshots.remove(scope)
        target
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
                        val upload=NduSettings.uploadAccount(context,scope)?:throw DestinationMappingRequired("Waiting for the original storage connection")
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
                        val (selected,id)=requireIdentity(cloud,scope,folder)
                        store(context,scope,category,selected,id)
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
