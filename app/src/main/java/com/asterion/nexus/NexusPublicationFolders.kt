package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduSettings
import com.openlocal.office.core.FgTeraboxClient
import java.util.concurrent.Executors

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
        val selected=when{
            explicit!=null->validate(explicit)
            else->{
                val existing=knownCandidates(category).mapNotNull{path->runCatching{validate(path)}.getOrNull()}.distinct()
                check(existing.size==1){"Choose an existing TeraBox folder for "+labels.getValue(category)}
                existing.single()
            }
        }
        check(NduSettings.stillAuthorized(context,account)){"Publication account changed"}
        store(context,account.browserScope,category,selected)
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
