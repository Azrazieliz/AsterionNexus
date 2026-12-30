package com.asterion.nexus

import android.content.Context
import com.azrael.pixivdumpsync.AppPower
import com.openlocal.office.core.FgRounderSources
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Automation uses the whole retained Library agenda. Historical source
 * configurations are preserved for migration/interoperability, not used as
 * processing scope or reactivated as a competing scanner. */
object NexusAutomaticOrganization {
    private val sourceIds=FgRounderSources.IDS.toList()
    private val sourceKinds=setOf("book","comic","pdf","audio","midi","video","document")
    private val independentContainers=setOf("epub","cbz","cbr","cb7","pdf")
    data class Source(val id:String,val name:String,val root:String,val enabled:Boolean,val recursive:Boolean=false,
                      val sourceId:Long=0L,val ticket:String="")
    data class Cycle(val scanned:Int,val moved:Int,val review:Int,val deferred:Int,val message:String,val moreWork:Boolean=false)
    private fun prefs(c:Context)=c.getSharedPreferences("nexus_automatic_organization_v1",Context.MODE_PRIVATE)
    private fun key(account:String,id:String)=account+":"+id
    private fun scoped(c:Context,account:String,block:(FgTeraboxClient,FgRounderSources)->Unit){
        val client=FgTeraboxClient.forScope(c,account)
        client.requireScope(account)
        FgTeraboxSearchIndex(c,client,account,null).use{index->
            block(client,FgRounderSources(c,index))
        }
    }
    fun sources(c:Context,account:String):List<Source>{
        val rows=mutableListOf<Source>()
        scoped(c,account){_,sources->
            val profiles=sources.profiles()
            val saved=prefs(c).all
            for(i in 0 until profiles.length()){
                val j=profiles.getJSONObject(i)
                val id=j.getString("id")
                if(id !in sourceIds)continue
                val base=key(account,id)
                val root=j.optString("root")
                val identity=if(saved[base+":source_path"]==root)(saved[base+":source_id"] as? Long)?:0L else 0L
                rows.add(Source(id,j.getString("name"),root,saved[base+":enabled"]==true,
                    saved[base+":recursive"]==true,identity,(saved[base+":ticket"] as? String).orEmpty()))
            }
        }
        return rows
    }
    private val configuration=Any()
    internal fun configure(c:Context,account:String,previous:Source,
                           choice:NexusOrganizationFolders.Folder?,recursive:Boolean,power:AppPower.Ticket){
        val id=previous.id
        require(id in sourceIds)
        val base=key(account,id)
        val settings=prefs(c)
        val ticket=java.util.UUID.randomUUID().toString()
        // Pause immediately even if an earlier enable is waiting on network
        // validation. Re-enabling the same path does not revive that request.
        synchronized(configuration){
            if(choice!=null){
                check(AppPower.current(c,power)){"Resume Nexus and review this choice again."}
                check(settings.getString(base+":ticket","")==previous.ticket){"Source settings changed. Open them again."}
            }
            check(settings.edit().putBoolean(base+":enabled",false).putString(base+":ticket",ticket).commit())
        }
        if(choice==null){NexusOrganizationJob.schedule(c);return}
        synchronized(this){scoped(c,account){client,sources->
            val folder=choice.path
            check(AppPower.current(c,power)){"Resume Nexus and review this choice again."}
            val identity=client.directoryIdentity(account,folder)
            check(choice.matches(account,folder,identity)){"Source folder changed. Choose it again."}
            check(AppPower.current(c,power)){"Resume Nexus and review this choice again."}
            client.listPage(folder,1)
            check(client.directoryIdentity(account,folder)==identity){"Source folder changed while enabling"}
            synchronized(configuration){
                check(settings.getString(base+":ticket",null)==ticket&&AppPower.current(c,power)){
                    "Organization request was paused or superseded"
                }
                val changed=sources.root(id)!=folder||settings.getBoolean(base+":recursive",false)!=recursive||
                    settings.getLong(base+":source_id",0)!=identity
                sources.configure(id,folder,false) // legacy automatic worker remains disabled
                check(sources.root(id)==folder){"Source folder was not retained"}
                val edit=settings.edit().putBoolean(base+":enabled",true)
                    .putBoolean(base+":recursive",recursive).putString(base+":source_path",folder)
                    .putLong(base+":source_id",identity).remove(base+":pass_done")
                    .remove(account+":status")
                if(changed)edit.remove(base+":page").remove(base+":cursor")
                check(edit.commit())
            }
        }}
        NexusOrganizationJob.schedule(c,immediate=true)
    }
    fun anyEnabled(c:Context)=com.openlocal.office.core.FgPermanentStorage.current(c)?.let{!it.expired}==true
    fun lastStatus(c:Context,account:String):String=when{
        !com.azrael.pixivdumpsync.AppPower.enabled(c)->"Nexus paused · Library progress retained"
        !com.ailm.android.runtime.NexusAutomationPolicy.enabled(c,com.ailm.android.runtime.NexusAutomationPolicy.Feature.ORGANIZATION)->
            "Organization disabled · saved progress retained"
        else->prefs(c).getString(account+":status","No automatic cycle recorded").orEmpty()
    }
    internal fun standalone(name:String):Boolean{
        return FgRounderSources.classify(name) in sourceKinds
    }
    private val companionExtensions=setOf("srt","ass","ssa","vtt","sub","idx","nfo","cue","m3u","m3u8","lrc","xmp","json","sup","smi","sami","ttml","dfxp","sbv","usf","chapters","edl","xml","sfv","md5","sha256","mtl")
    private fun folded(value:String)=com.openlocal.office.core.FgFilenameSearch.fold(value)
    private fun candidateStem(name:String)=folded(name).substringBeforeLast('.').trimEnd()
    /** Language, accessibility and forced-track qualifiers are not limited to
     * known locale codes. Related tracks need the owner, not a guessed split. */
    private fun stems(name:String,emit:(String)->Unit){
        val lower=folded(name)
        if(lower.substringAfterLast('.',"") !in companionExtensions)return
        for(i in lower.indices)if(i>0&&lower[i] in "._- [("){
            val stem=lower.substring(0,i).trimEnd()
            if(stem.isNotEmpty())emit(stem)
        }
    }
    internal fun companionStems(names:Collection<String>):Set<String> = buildSet {
        for(name in names)stems(name){add(it)}
    }
    /** Keep only decisions for this source page even if the associated tracks
     * occur many thousands of pages later. */
    internal class Companions(names:Collection<String>){
        private val watched=names.mapTo(HashSet()){candidateStem(it)}
        private val blocked=HashSet<String>()
        fun observe(name:String){stems(name){stem->if(stem in watched)blocked.add(stem)}}
        fun protects(name:String)=candidateStem(name) in blocked
    }
    fun run(c:Context,account:String,stop:()->Boolean):Cycle=run(c,account,false,stop)
    @Synchronized fun run(c:Context,account:String,continuation:Boolean,stop:()->Boolean):Cycle{
        com.ailm.android.runtime.StandaloneRuntime.initialize(c.applicationContext)
        val cycle=NexusLibraryOrganizationAgenda.run(c,account,stop)
        prefs(c).edit().putString(account+":status",cycle.message).putLong(account+":updated",System.currentTimeMillis()).commit()
        return cycle
    }
}
