package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduSettings
import com.openlocal.office.core.FgTeraboxClient
import java.util.concurrent.Executors
import java.util.Locale
import java.text.Normalizer

/** Account-specific existing directory destinations. A default donor path is
 * never authorization to manufacture a new hierarchy in Nexus. */
internal object NexusPublicationFolders {
    private const val PREF="nexus_publication_folders"
    private val worker=Executors.newSingleThreadExecutor()
    private val labels=linkedMapOf(
        "images" to "Artwork","kuroha" to "Pixiv","kyora" to "Cosplay","x" to "X",
        "comics" to "Comics","books" to "Books","videos" to "Videos","games" to "Games",
        "assets" to "3D assets","koikatsu" to "Koikatsu","torrents" to "Torrents",
        "creators" to "Creators","originals" to "Other files")
    private fun key(scope:String,category:String):String{
        require(scope.matches(Regex("[0-9a-f-]{36}"))&&category in labels)
        return scope+":"+category
    }
    internal fun knownCandidates(category:String):List<String> = when(category){
        // The owner identified this existing artwork collection explicitly.
        "images","kuroha"->listOf("/Art/Artworks")
        "kyora"->listOf("/Art/Cosplay","/Cosplay")
        "x"->listOf("/X")
        "comics"->listOf("/Comics","/Books/Comics")
        "books"->listOf("/Books")
        "videos"->listOf("/Videos")
        "games"->listOf("/Games")
        "assets"->listOf("/Assets")
        "koikatsu"->listOf("/Koikatsu","/Assets/Koikatsu")
        "torrents"->listOf("/Torrents")
        "creators"->listOf("/Creators")
        else->emptyList()
    }
    private fun normalized(value:String):String =
        Normalizer.normalize(value,Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .trim().replace(Regex("[\\s_-]+")," ")
    private val categoryAliases=mapOf(
        "videos" to setOf("videos","video","vidéos","vidéo","movies","films","anime","animation","tv shows"),
        "books" to setOf("books","ebooks","livres","e books","novels","light novels"),
        "comics" to setOf("comics","manga","manhwa","manhua","bd","bandes dessinées"),
        "images" to setOf("artworks","illustrations","artwork","images"),
        "kuroha" to setOf("artworks","pixiv","illustrations"),
        "kyora" to setOf("cosplay"),
        "x" to setOf("x","twitter"),
        "games" to setOf("games","jeux","video games","visual novels"),
        "assets" to setOf("assets","3d assets","3d models","modèles 3d"),
        "koikatsu" to setOf("koikatsu"),
        "torrents" to setOf("torrents"),
        "creators" to setOf("creators","créateurs"),
        "originals" to setOf("originals","other files","autres fichiers"))
    private val collectionRoots=setOf("media","médias","library","bibliothèque","art","collections",
        "entertainment","downloads","téléchargements","books","livres","assets")
    /** Use actual folder names, not provider domains or a guessed new path.
     * A unique high-confidence match is automatic; ties are never guessed. */
    internal fun adaptiveCandidate(category:String,folders:Collection<String>):String?{
        val names=categoryAliases[category].orEmpty()
        if(names.isEmpty())return null
        val candidates=folders.distinct().filter{path->
            path.startsWith("/") && !path.endsWith("/") &&
                normalized(path.substringAfterLast('/')) in names
        }
        // Prefer a general video collection over narrower subcollections
        // such as anime or films. Never infer a provider-specific subfolder.
        val general=when(category){
            "videos"->setOf("videos","video","vidéos","vidéo")
            "books"->setOf("books","ebooks","livres","e books")
            "comics"->setOf("comics","manga","bd","bandes dessinées")
            else->emptySet()
        }
        val preferred=candidates.filter{normalized(it.substringAfterLast('/')) in general}
        return (preferred.ifEmpty{candidates}).singleOrNull()
    }
    private fun scanDestinations(cloud:FgTeraboxClient,scope:String):List<String>{
        val folders=linkedSetOf<String>()
        fun collect(parent:String){
            var page=1
            while(page<=12){
                cloud.requireScope(scope)
                val entries=cloud.listPage(parent,page)
                for(i in 0 until entries.length()){
                    val row=entries.optJSONObject(i)?:continue
                    val path=row.optString("path")
                    if(row.optInt("isdir",0)==1&&NexusFolderPolicy.directChild(parent,path))folders.add(path)
                }
                if(entries.length()<FgTeraboxClient.pageSize())return
                page++
            }
            // Incomplete listing cannot prove the match is unique.
            error("Destination catalogue incomplete; choose an existing folder")
        }
        collect("/")
        for(parent in folders.toList().filter{normalized(it.substringAfterLast('/')) in collectionRoots}.take(12))collect(parent)
        cloud.requireScope(scope)
        return folders.toList()
    }
    internal fun requireExisting(cloud:FgTeraboxClient,scope:String,path:String):String{
        val folder=NduSettings.validateDirectory(path)
        cloud.requireScope(scope)
        val details=cloud.fileDetails(folder)
        check(details.optString("path")==folder&&details.optInt("isdir",0)==1){"Existing TeraBox folder unavailable"}
        cloud.requireScope(scope)
        return folder
    }
    private fun configured(context:Context,scope:String,category:String):String?=
        context.getSharedPreferences(PREF,0).getString(key(scope,category),null)
    private fun store(context:Context,scope:String,category:String,folder:String){
        check(context.getSharedPreferences(PREF,0).edit().putString(key(scope,category),folder).commit()){"Folder selection not saved"}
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
        return configured(context,account.browserScope,category)
    }
    internal fun forJob(context:Context,queue:NduCloudQueue,job:NduCloudQueue.Job,account:NduSettings.UploadAccount):String{
        check(job.accountScope==account.scope&&NduSettings.stillAuthorized(context,account)){"Publication account changed"}
        val cloud=FgTeraboxClient.forScope(context,account.browserScope)
        fun validate(path:String)=requireExisting(cloud,account.browserScope,path)
        job.destination?.let{return validate(it)}
        val selected=resolveForAccount(context,account,job.category)
        return validate(queue.pinDestination(job,selected))
    }
    internal fun resolveForAccount(context:Context,account:NduSettings.UploadAccount,category:String):String{
        check(NduSettings.stillAuthorized(context,account)){"Publication account changed"}
        val cloud=FgTeraboxClient.forScope(context,account.browserScope)
        fun validate(path:String)=requireExisting(cloud,account.browserScope,path)
        val explicit=configuredForJob(context,account.scope,category)
        val prefs=context.getSharedPreferences(PREF,0)
        val automaticKey="automatic:"+key(account.browserScope,category)
        val cached=prefs.getString(automaticKey,null)?.let{runCatching{validate(it)}.getOrNull()}
        val selected=when{
            explicit!=null->validate(explicit)
            cached!=null->cached
            else->{
                val existing=knownCandidates(category).mapNotNull{path->runCatching{validate(path)}.getOrNull()}.distinct()
                val candidate=existing.singleOrNull()?:adaptiveCandidate(category,scanDestinations(cloud,account.browserScope))
                check(candidate!=null){"Choose an existing TeraBox folder for "+labels.getValue(category)+" (no unique matching destination)"}
                validate(candidate)
            }
        }
        check(NduSettings.stillAuthorized(context,account)){"Publication account changed"}
        if(explicit==null)check(prefs.edit().putString(automaticKey,selected).commit()){"Automatic destination not saved"}
        return selected
    }
    fun choose(activity:Activity,scope:String,folder:String){
        val categories=labels.keys.toList()
        AlertDialog.Builder(activity).setTitle("Use "+folder+" for")
            .setItems(labels.values.toTypedArray()){_,index->
                val category=categories[index]
                val progress=AlertDialog.Builder(activity).setMessage("Checking existing folder").setCancelable(false).show()
                worker.execute{
                    val result=runCatching{
                        val cloud=FgTeraboxClient.forScope(activity.applicationContext,scope)
                        val selected=requireExisting(cloud,scope,folder)
                        store(activity.applicationContext,scope,category,selected)
                        val upload=NduSettings.uploadAccount(activity.applicationContext,scope)
                        if(upload!=null)NduCloudQueue(activity.applicationContext).use{q->
                            q.retryUnroutedCategory(upload.scope,category)
                        }
                        com.azrael.pixivdumpsync.NduCloudScheduler.requestImmediate(activity.applicationContext)
                    }
                    activity.runOnUiThread{
                        if(!activity.isFinishing&&!activity.isDestroyed){
                            progress.dismiss()
                            android.widget.Toast.makeText(activity,
                                result.fold({"Destination saved"},{it.message?:"Folder unavailable"}),
                                android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }.setNegativeButton("Cancel",null).show()
    }
}
