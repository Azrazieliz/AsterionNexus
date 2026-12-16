package com.asterion.nexus

import android.content.Context
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgRounderSources
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Account-specific, opt-in routing of standalone files from actual owner
 * registered ingress folders. Reuse Rounder's route authority and Nexus's
 * reversible move path; never use the legacy unjournaled organizer. */
object NexusAutomaticOrganization {
    private val sourceIds=FgRounderSources.IDS.toList()
    private val sourceKinds=setOf("book","comic","pdf","audio","midi","video","document")
    private val independentContainers=setOf("epub","cbz","cbr","cb7","pdf")
    data class Source(val id:String,val name:String,val root:String,val enabled:Boolean,val recursive:Boolean=false)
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
            for(i in 0 until profiles.length()){
                val j=profiles.getJSONObject(i)
                val id=j.getString("id")
                if(id in sourceIds)rows.add(Source(id,j.getString("name"),j.optString("root"),prefs(c).getBoolean(key(account,id)+":enabled",false),prefs(c).getBoolean(key(account,id)+":recursive",false)))
            }
        }
        return rows
    }
    fun configure(c:Context,account:String,id:String,root:String,enable:Boolean)=
        configure(c,account,id,root,enable,false)
    private val configuration=Any()
    fun configure(c:Context,account:String,id:String,root:String,enable:Boolean,recursive:Boolean){
        require(id in sourceIds)
        val base=key(account,id)
        val settings=prefs(c)
        val ticket=java.util.UUID.randomUUID().toString()
        // Pause immediately even if an earlier enable is waiting on network
        // validation. Re-enabling the same path does not revive that request.
        synchronized(configuration){
            check(settings.edit().putBoolean(base+":enabled",false).putString(base+":ticket",ticket).commit())
        }
        if(!enable){NexusOrganizationJob.schedule(c);return}
        check(com.azrael.pixivdumpsync.AppPower.enabled(c)){"Resume Nexus before enabling automatic organization"}
        synchronized(this){scoped(c,account){client,sources->
            val folder=root.trim()
            require(folder.isNotBlank()){"Choose the actual standalone-file ingress folder"}
            val identity=client.directoryIdentity(account,folder)
            check(identity>0){"A dedicated source folder is required"}
            client.listPage(folder,1)
            check(client.directoryIdentity(account,folder)==identity){"Source folder changed while enabling"}
            synchronized(configuration){
                check(settings.getString(base+":ticket",null)==ticket&&com.azrael.pixivdumpsync.AppPower.enabled(c)){
                    "Organization request was paused or superseded"
                }
                val changed=sources.root(id)!=folder||settings.getBoolean(base+":recursive",false)!=recursive||
                    settings.getLong(base+":source_id",0)!=identity
                sources.configure(id,folder,false) // legacy automatic worker remains disabled
                check(sources.root(id)==folder){"Source folder was not retained"}
                val edit=settings.edit().putBoolean(base+":enabled",true)
                    .putBoolean(base+":recursive",recursive).putString(base+":source_path",folder)
                    .putLong(base+":source_id",identity).remove(base+":pass_done")
                if(changed)edit.remove(base+":page").remove(base+":cursor")
                check(edit.commit())
            }
        }}
        NexusOrganizationJob.schedule(c,immediate=true)
    }
    fun anyEnabled(c:Context)=prefs(c).all.any{it.key.endsWith(":enabled")&&it.value==true}
    fun lastStatus(c:Context,account:String):String=if(!com.azrael.pixivdumpsync.AppPower.enabled(c))
        "Nexus paused · enabled sources and progress retained"
        else prefs(c).getString(account+":status","No automatic cycle recorded").orEmpty()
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
    // Persist a depth-first traversal, one folder page per scheduled cycle.
    // The parent is retained until its children finish; no giant in-memory
    // tree or cloud-to-device mirror is required.
    private data class Frame(val folder:String,var page:Int=1,var afterChild:String="",var filesDone:Boolean=false)
    private fun within(path:String,root:String)=path==root||path.startsWith(root+"/")
    private fun traversal(raw:String?,root:String):MutableList<Frame>{
        val saved=runCatching{
            val rows=JSONArray(raw?:"[]")
            (0 until rows.length()).map{ i ->
                val row=rows.getJSONObject(i)
                Frame(row.getString("folder"),row.optInt("page",1).coerceIn(1,100000),
                    row.optString("child"),row.optBoolean("filesDone"))
            }.toMutableList()
        }.getOrDefault(mutableListOf())
        if(saved.isEmpty()||saved.first().folder!=root||
            saved.any{!within(it.folder,root)}||
            saved.zipWithNext().any{(a,b)->b.folder.substringBeforeLast('/')!=a.folder})
            return mutableListOf(Frame(root))
        return saved
    }
    private fun saveTraversal(settings:android.content.SharedPreferences,key:String,stack:List<Frame>){
        val rows=JSONArray()
        for(frame in stack)rows.put(JSONObject().put("folder",frame.folder).put("page",frame.page)
            .put("child",frame.afterChild).put("filesDone",frame.filesDone))
        check(settings.edit().putString(key,rows.toString()).commit()){"Organization cursor not saved"}
    }
    fun run(c:Context,account:String,stop:()->Boolean):Cycle=run(c,account,false,stop)
    @Synchronized fun run(c:Context,account:String,continuation:Boolean,stop:()->Boolean):Cycle{
        val power=com.azrael.pixivdumpsync.AppPower.ticket()
        return runChecked(c,account,continuation){
            stop()||Thread.currentThread().isInterrupted||!com.azrael.pixivdumpsync.AppPower.current(c,power)
        }
    }
    private fun runChecked(c:Context,account:String,continuation:Boolean,stop:()->Boolean):Cycle{
        if(stop())return Cycle(0,0,0,0,"Organization paused · progress retained")
        var scanned=0;var moved=0;var review=0;var deferred=0
        var moreWork=false
        val failures=mutableSetOf<String>()
        val settings=prefs(c)
        if(!continuation){
            val edit=settings.edit()
            for(id in sourceIds)edit.remove(key(account,id)+":pass_done")
            check(edit.commit()){"Organization pass not saved"}
        }
        val registry=NexusRegistry(c)
        scoped(c,account){client,sources->
            val start=settings.getInt(account+":source_cursor",0).coerceIn(0,sourceIds.lastIndex)
            for(step in sourceIds.indices){
                if(stop())break
                if(moved>=12){moreWork=true;break}
                val position=(start+step)%sourceIds.size
                val id=sourceIds[position]
                settings.edit().putInt(account+":source_cursor",(position+1)%sourceIds.size).commit()
                val base=key(account,id)
                if(stop()||!settings.getBoolean(base+":enabled",false)||settings.getBoolean(base+":pass_done",false))continue
                val root=sources.root(id)
                if(root.isBlank()){check(settings.edit().putBoolean(base+":pass_done",true).commit());continue}
                val recursive=settings.getBoolean(base+":recursive",false)
                val stack=if(recursive)traversal(settings.getString(base+":cursor",null),root) else mutableListOf(Frame(root,settings.getInt(base+":page",1).coerceIn(1,100000)))
                val frame=stack.last()
                val folder=frame.folder
                val page=frame.page
                try{
                    val ticket=settings.getString(base+":ticket","").orEmpty()
                    fun canProceed()=!stop()&&settings.getBoolean(base+":enabled",false)&&settings.getString(base+":ticket","")==ticket
                    if(!canProceed())continue
                    // Legacy opt-ins retain their path scope. New grants also
                    // pin the exact folder object, not just its reusable path.
                    if(ticket.isNotEmpty()){
                        val sourceId=settings.getLong(base+":source_id",0)
                        if(sourceId<=0||settings.getString(base+":source_path","")!=root||
                            client.directoryIdentity(account,root)!=sourceId){
                            failures.add("Source folder changed · verify it in Manage sources")
                            deferred++
                            check(settings.edit().putBoolean(base+":pass_done",true).commit())
                            continue
                        }
                    }
                    val epoch=client.directoryObservationEpoch(account,folder)
                    val rows=client.listPage(folder,page)
                    check(rows.length()<=FgTeraboxClient.pageSize()&&client.directoryObservationEpoch(account,folder)==epoch){
                        "Source folder changed during listing"
                    }
                    val entries=List(rows.length()){NexusOrganizationListing.child(folder,rows.getJSONObject(it))}
                    check(entries.distinctBy{it.id}.size==entries.size&&entries.distinctBy{it.path}.size==entries.size){
                        "Repeated source entry"
                    }
                    var changed=false
                    var completed=true
                    val sidecars=Companions(entries.map{it.name})
                    if(!frame.filesDone&&entries.any{!it.folder}){
                        if(page==1&&entries.size<FgTeraboxClient.pageSize()){
                            entries.forEach{sidecars.observe(it.name)}
                        }else{
                            var observed=0
                            NexusOrganizationListing.walk(c,client,account,folder,{!canProceed()}){p,row->
                                sidecars.observe(row.name)
                                if(p==page){
                                    val expected=entries.getOrNull(observed++)
                                    check(expected!=null&&row.id==expected.id&&row.path==expected.path&&row.folder==expected.folder){
                                        "Source page changed during companion checks"
                                    }
                                }
                            }
                            check(observed==entries.size){"Source page incomplete"}
                        }
                    }
                    check(client.directoryObservationEpoch(account,folder)==epoch){"Source folder changed during companion checks"}
                    var admittedEpoch=epoch
                    val blocked=if(frame.filesDone)emptySet() else
                        NexusCloudOperations.priorMoves(c,account,entries.filterNot{it.folder}.mapTo(HashSet()){it.id}){!canProceed()}
                    if(!frame.filesDone)for(entry in entries){
                        if(!canProceed()||moved>=12){completed=false;break}
                        if(entry.folder)continue
                        val item=entry.raw
                        val path=entry.path
                        scanned++
                        val name=entry.name
                        val ext=name.substringAfterLast('.',"").lowercase(Locale.ROOT)
                        val kind=FgRounderSources.classify(name)
                        val fsId=entry.id
                        val bytes=FgCloudRevision.number(item,"size",-1L)
                        var observed=NexusOrganizationReview.observed(item)
                        fun needsReview(reason:String,folder:String=""){
                            review++
                            registry.noteOrganizationReview(account,path,fsId,bytes,reason,folder,observed)
                        }
                        val identityAsset=kind=="image"||kind=="model"
                        // Nested folders can carry package/collection structure. Only independent
                        // book/document containers are automatically detached there; the rest
                        // remain intact until the existing identity/dependency workflow resolves them.
                        val route=sources.route(path)
                        if(route!=null&&path.startsWith(route.destination+"/")){
                            registry.resolveOrganizationReview(account,path,fsId,bytes,observed?.suffix());continue
                        }
                        if(route==null||route.source!=id){
                            needsReview("No established destination");continue
                        }
                        if((folder!=root&&ext !in independentContainers)||sidecars.protects(name)){
                            needsReview("Related files or package structure need verification",route.destination);continue
                        }
                        if(kind !in sourceKinds&&!identityAsset){
                            needsReview("File type or dependency classification unresolved",route.destination);continue
                        }
                        try{
                            val details=client.selectedFileDetails(path)
                            val actual=NexusOrganizationReview.observed(details)
                            val listed=observed
                            val listedDigest=FgCloudRevision.checksum(item.opt("md5") as? String)
                            // A missing timestamp can be completed only by a
                            // matching full checksum, ID, path and extent.
                            if(actual==null||actual.objectId!=fsId||actual.size!=bytes||actual.path!=path||
                                (listed!=null&&runCatching{listed.requireDetails(details)}.isFailure)||
                                (listed==null&&(listedDigest==null||actual.md5!=listedDigest||
                                    (!item.isNull("server_mtime")&&FgCloudRevision.number(item,"server_mtime",-1L)!=0L)))){
                                needsReview("Listed source changed before organization",route.destination);continue
                            }
                            observed=actual
                            val current=NexusCloudOperations.Remote(account,fsId,path,bytes,actual.md5.orEmpty())
                            if(current.fsId in blocked){needsReview("Previous move needs reconciliation",route.destination);continue}
                            if(current.md5.isEmpty()){needsReview("Original checksum unavailable",route.destination);continue}
                            // Only use the existing accepted destination. Missing
                            // paths are reported, not silently guessed or created.
                            val destinationId=try{
                                val approved=NexusPublicationFolders.requireExisting(client,account,route.destination)
                                check(approved==route.destination)
                                client.directoryIdentity(account,approved)
                            }
                            catch(e:Exception){needsReview("Existing destination unavailable",route.destination);continue}
                            client.requireScope(account)
                            if(stop()||!settings.getBoolean(base+":enabled",false)){completed=false;break}
                            var outputName=name
                            var confirmation:NexusCanonicalNaming.Approval?=null
                            if(identityAsset){
                                val uri=FgTeraboxDocumentsProvider.uriForAccountSelection(account,actual)
                                val sha=NexusCloudIdentity.known(c,uri)
                                confirmation=sha?.let{NexusCanonicalNaming.approved(c,it)}
                                val identity=confirmation?.identity
                                if(identity==null||(kind=="image"&&identity.kind!="cosplay")||
                                    (kind=="model"&&identity.kind !in setOf("character_model","object_model"))){
                                    needsReview("Canonical identity needs confirmation",route.destination);continue
                                }
                                NexusCanonicalNaming.independentlyNamed(c,uri,name,identity){!canProceed()}
                                outputName=NexusCanonicalNaming.cloudCandidate(c,client,current,route.destination,identity,destinationId){!canProceed()}
                            }
                            if(stop()||!settings.getBoolean(base+":enabled",false)){completed=false;break}
                            fun authorized()=canProceed()&&(!identityAsset||confirmation?.current(c)==true)&&
                                client.directoryObservationEpoch(account,folder)==admittedEpoch&&
                                sources.root(id)==root&&sources.route(path)?.let{it.source==id&&it.destination==route.destination}==true
                            val receipt=NexusCloudOperations.move(c,current,route.destination,outputName,true,
                                selected=actual,destinationId=destinationId,canProceed=::authorized)
                            if(receipt.state=="CANCELLED"){completed=false;break}
                            if(receipt.state=="MOVED"){
                                moved++;changed=true
                                admittedEpoch=client.directoryObservationEpoch(account,folder)
                            }else{
                                needsReview("Move outcome requires reconciliation",route.destination);failures.add(receipt.state)
                                completed=false;break
                            }
                        }catch(e:Exception){
                            if(!canProceed()){completed=false;break}
                            needsReview("Organization incomplete: "+e.javaClass.simpleName,route.destination)
                            failures.add(e.javaClass.simpleName)
                        }
                    }
                    // A move changes listing offsets. Restart the first page
                    // after successful moves; otherwise advance bounded pages.
                    var passDone=false
                    if(!recursive){
                        val next=when{
                            changed->1
                            !completed->page
                            rows.length()<FgTeraboxClient.pageSize()->1
                            page==100000->error("Source listing incomplete")
                            else->page+1
                        }
                        passDone=!changed&&completed&&next==1
                        check(settings.edit().putInt(base+":page",next).putBoolean(base+":pass_done",passDone).commit())
                    }else{
                        when{
                            changed->{frame.page=1;frame.afterChild="";frame.filesDone=false}
                            !completed->Unit
                            else->{
                                frame.filesDone=true
                                val child=(0 until rows.length()).asSequence().mapNotNull{rows.optJSONObject(it)}
                                    .filter{it.optInt("isdir",0)==1}
                                    .map{it.optString("path")}
                                    .filter{it.substringBeforeLast('/')==folder&&within(it,root)&&it>frame.afterChild}
                                    .minOrNull()
                                if(child!=null){
                                    frame.afterChild=child
                                    stack.add(Frame(child))
                                }else if(rows.length()>=FgTeraboxClient.pageSize()){
                                    check(frame.page<100000){"Source listing incomplete"}
                                    frame.page++;frame.afterChild="";frame.filesDone=false
                                }else{
                                    stack.removeAt(stack.lastIndex)
                                    if(stack.isEmpty()){stack.add(Frame(root));passDone=true}
                                }
                            }
                        }
                        saveTraversal(settings,base+":cursor",stack)
                        check(settings.edit().putBoolean(base+":pass_done",passDone).commit())
                    }
                    if(!passDone&&!stop()&&settings.getBoolean(base+":enabled",false))moreWork=true
                }catch(e:Exception){
                    failures.add(e.javaClass.simpleName);deferred++
                    // Retain root failures for retry, but a removed/temporarily
                    // unavailable nested folder must not starve its siblings.
                    if(recursive&&stack.size>1&&!stop()){
                        stack.removeAt(stack.lastIndex)
                        saveTraversal(settings,base+":cursor",stack)
                        moreWork=true
                    }else if(!stop()){
                        // Root failure is retried by a new discovery wake or the
                        // watchdog, not a tight continuation loop.
                        check(settings.edit().putBoolean(base+":pass_done",true).commit())
                    }
                }
            }
        }
        val message="Scanned $scanned · moved $moved · review $review · deferred $deferred"+
            if(failures.isEmpty())"" else " · "+failures.joinToString(", ")
        settings.edit().putString(account+":status",message).putLong(account+":updated",System.currentTimeMillis()).commit()
        return Cycle(scanned,moved,review,deferred,message,moreWork&&!stop())
    }
}
