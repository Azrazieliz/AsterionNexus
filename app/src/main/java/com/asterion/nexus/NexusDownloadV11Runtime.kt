package com.asterion.nexus

import com.asterion.nexus.NexusDownloadV11Contract.Source
import com.asterion.nexus.NexusDownloadV11Contract.Work
import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Page
import com.asterion.nexus.NexusDownloadV11Contract.Output
import com.asterion.nexus.NexusDownloadV11Contract.Scope
import com.asterion.nexus.NexusDownloadV11Contract.Adapter
import com.asterion.nexus.NexusDownloadV11Contract.Receipt
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.azrael.pixivdumpsync.AppPower
import com.azrael.pixivdumpsync.KeywordSources
import com.azrael.pixivdumpsync.IndexedItem
import com.azrael.pixivdumpsync.NexusSourceScope
import com.azrael.pixivdumpsync.SiteControls
import com.azrael.pixivdumpsync.SearchRanking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipFile

/** One ordinary acquisition implementation. The Android wake starts independent
 * module agents; it does not dispatch work. Each agent owns its own two byte
 * lanes, catalogue activity, continuation and retries. No network operation is
 * performed under the catalogue's short SQL transactions or a global mutex. */
internal object NexusDownloadV11Runtime {
    private const val WAKE_ID=61271
    private const val LEASE_MS=120_000L
    private const val RELEASE_POLL_MS=15*60_000L
    private val current=ConcurrentHashMap<String,AtomicBoolean>()
    private val runningActivity=ConcurrentHashMap<String,NexusDownloadV11Concurrency.AgentActivity>()
    // Ordinary agent and exact owner-initiated network jobs share the same
    // two physical permits for each module, never a new/global byte lane.
    private val modulePermits=ConcurrentHashMap<String,Semaphore>()
    private fun permits(module:String)=modulePermits.computeIfAbsent(module){Semaphore(2,true)}
    private val reservations=ConcurrentHashMap<String,Long>()
    private val wakeRunning=AtomicBoolean(false)
    private val nudge=AtomicBoolean(false)
    private var wakeAdmission:NexusDownloadV11Concurrency.WakeAdmission?=null
    private val commonDeliveryHold=AtomicLong(0L)
    private val inFlightContent=ConcurrentHashMap<String,String>()
    private class SharedContentPending:IOException("Another module is delivering these exact bytes; staged original retained")
    private fun prefs(c:Context)=c.getSharedPreferences("nexus_download_revision11",Context.MODE_PRIVATE)
    private fun digest(raw:String)=MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
    private fun json(raw:String)=runCatching{JSONObject(raw)}.getOrDefault(JSONObject())
    private fun safeReason(reason:String?)=reason?.replace(Regex("(?i)https?://[^\\s]+"),"[source address]")
        ?.replace(Regex("(?i)(cookie|token|password|authorization|signature)=[^\\s&]+"),"$1=[private]")?.take(240)
    private fun checkActive(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException("Download interrupted; verified progress retained")}
    private fun safeRoot(c:Context)=File(c.noBackupFilesDir,"nexus-download-work").also{check(it.isDirectory||it.mkdirs()||it.isDirectory)}
    private fun workspace(c:Context,w:Work)=File(safeRoot(c),digest(w.id+"\u0000"+w.edition)).canonicalFile.also{dir->
        check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        val marker=File(dir,".workspace.json")
        val facts=JSONObject().put("work",w.id).put("edition",w.edition).put("module",w.module)
        // The owning work lease creates this marker before starting any
        // member lanes. A later crash can be reconciled without scanning
        // the complete catalogue or guessing from arbitrary filenames.
        if(!marker.isFile){
            val atomic=android.util.AtomicFile(marker);val file=atomic.startWrite()
            try{file.write(facts.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(file)}
            catch(t:Throwable){atomic.failWrite(file);throw t}
        }
    }

    private fun under(file:File,root:File)=file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())
    private fun adapter(source:Source):Adapter=listOf(NexusDownloadV11Artworks,NexusDownloadV11Torrents,NexusDownloadV11Specialist,NexusDownloadV11Web)
        .firstOrNull{it.supports(source)}?:error("No usable acquisition method for ${source.title}")
    private fun publish()=NexusDownloadV11Publication

    fun objectiveChanged(c:Context,objective:NexusDownloadV11Store.Objective){
        val probe=transient("https://www.bing.com/",objective.module,"Objective discovery")
        val edit=prefs(c).edit().remove(pollKey(probe,Scope.OBJECTIVE,objective.id)).remove("alias:"+pollKey(probe,Scope.OBJECTIVE,objective.id))
        NexusDownloadV11Store(c).use{store->for(source in store.sources(objective.module)){val key=pollKey(source,Scope.OBJECTIVE,objective.id);edit.remove(key).remove("alias:"+key)}}
        edit.apply();kick(c,objective.module)
    }
    /** Retry only the selected entry following an explicit refresh or
     * account recovery; other sites and history checkpoints are untouched. */
    fun refreshSource(context:Context,sourceId:String,module:String){
        val c=context.applicationContext
        NexusDownloadV11Store(c).use{db->
            val source=db.source(sourceId,module)?:return
            if(!source.enabled||NexusDownloadV11WebsitePolicy.removed(source))return
            require(!json(source.metadata).optBoolean("transient"))
            val edit=prefs(c).edit()
            for(scope in listOf(Scope.HISTORY,Scope.RELEASES))edit.remove(pollKey(source,scope,null))
            for(objective in db.objectives(module))edit.remove(pollKey(source,Scope.OBJECTIVE,objective.id))
            edit.apply()
        }
        kick(c,module)
    }
    /** Reconcile the independent roster after a verified user action; no
     * remote mutation, old history invalidation or other source reset here. */
    fun refreshFollowing(c:Context,source:Source){
        require(NexusDownloadV11Artworks.supports(source))
        val query=NexusDownloadV11Artworks.FOLLOWING_ROSTER_QUERY
        prefs(c).edit().remove(pollKey(source,Scope.OBJECTIVE,query)).apply()
        NexusDownloadV11Store(c).use{db->db.resetPosition(source.id,source.module,Scope.OBJECTIVE,query)}
        kick(c,source.module)
    }
    private fun publicSearchTerm(term:String)=com.azrael.pixivdumpsync.AsterionSearchHub.publicWebQuery(term)
    private fun exactSearchAddress(term:String):String?=
        KeywordSources.generalPublisherUrl(term)?.takeIf{it==term&&NexusControlDownloadAuthority.publicExact(it)}

    fun searchCanContinue(context:Context,module:String?,sourceId:String?,query:String):Boolean{
        val term=query.trim()
        if(term.isBlank())return false
        if(!publicSearchTerm(term)){
            if(sourceId!=null||exactSearchAddress(term)==null)return false
            return NexusDownloadV11Store(context.applicationContext).use{it.pendingSearchProbes(module,term,1,false).isNotEmpty()}
        }
        return NexusDownloadV11Store(context.applicationContext).use{db->
            val sitePending=db.sources(module).any{s->
                s.enabled&&!json(s.metadata).optBoolean("gameMaintenanceOnly")&&(sourceId==null||s.id==sourceId)&&!db.position(s.id,s.module,Scope.SEARCH,term).complete
            }
            if(sitePending)return@use true
            if(sourceId!=null)return@use false
            val public=transient("https://www.bing.com/",module?:"Unassigned","Public web search")
            !db.position(public.id,public.module,Scope.SEARCH,term).complete||
                db.pendingSearchProbes(module,term,1,false).isNotEmpty()||db.legacySearchProbes(module,term,1).isNotEmpty()||
                db.searchAliasSources(module,term,true,false,1).isNotEmpty()
        }
    }
    fun searchHasReadyWork(context:Context,module:String?,sourceId:String?,query:String):Boolean{
        val term=query.trim();if(term.isBlank())return false
        if(!publicSearchTerm(term)){
            if(sourceId!=null||exactSearchAddress(term)==null)return false
            return NexusDownloadV11Store(context.applicationContext).use{it.pendingSearchProbes(module,term,1).isNotEmpty()}
        }
        val now=System.currentTimeMillis()
        return NexusDownloadV11Store(context.applicationContext).use{db->
            if(db.sources(module).any{s->
                val p=db.position(s.id,s.module,Scope.SEARCH,term)
                s.enabled&&!json(s.metadata).optBoolean("gameMaintenanceOnly")&&(sourceId==null||s.id==sourceId)&&!p.complete&&p.updated<=now
            })return@use true
            if(sourceId!=null)return@use false
            val public=transient("https://www.bing.com/",module?:"Unassigned","Public web search")
            val p=db.position(public.id,public.module,Scope.SEARCH,term)
            !p.complete&&p.updated<=now||db.pendingSearchProbes(module,term,1).isNotEmpty()||
                db.legacySearchProbes(module,term,1).isNotEmpty()||db.searchAliasSources(module,term,true,true,1).isNotEmpty()
        }
    }
    fun removeWebsite(c:Context,id:String,module:String):Boolean {
        val removed=NexusDownloadV11Store(c).use{it.removeWebsite(id,module)}
        if(removed)kick(c,module)
        return removed
    }
    fun kick(context:Context)=kickModules(context,null)
    fun kick(context:Context,module:String)=kickModules(context,listOf(module))
    @Synchronized private fun kickModules(context:Context,modules:List<String>?){
        if(modules==null||"Books" in modules)NexusDownloadV11LocalBookPreparation.schedule(context,0L)
        if(wakeRunning.get()){
            // A live module may be in the middle of a large original. Nudge
            // its own parked discovery/byte path without waiting for its
            // active claim or launching a second agent.
            if(modules==null)runningActivity.values.forEach{it.signalKick()}
            else modules.distinct().forEach{runningActivity[it]?.signalKick()}
            // A live Android wake can admit the actual module now. Only
            // a nudge racing its admission closure needs the next OS wake.
            if(modules==null){
                if(wakeAdmission?.request()!=true)nudge.set(true)
            }else for(module in modules.distinct())if(wakeAdmission?.request(module)!=true)nudge.set(true)
            return
        }
        schedule(context,0L)
    }
    fun kickReceiving(context:Context,module:String){
        val agents=runCatching{NexusDownloadV11Store(context.applicationContext).use{it.receivingAgents(module)}}.getOrNull()
        kickModules(context,agents?.let{listOf(module)+it})
    }
    @Synchronized internal fun schedule(context:Context,delay:Long){
        val c=context.applicationContext
        if(!AppPower.enabled(c)||wakeRunning.get())return
        val scheduler=checkNotNull(c.getSystemService(JobScheduler::class.java)) { "Android background scheduler unavailable" }
        if(delay>0L&&scheduler.getPendingJob(WAKE_ID)!=null)return
        val info=JobInfo.Builder(WAKE_ID,ComponentName(c,NexusDownloadV11WakeJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
            .setMinimumLatency(delay.coerceAtLeast(0L)).setBackoffCriteria(30_000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build()
        check(scheduler.schedule(info)==JobScheduler.RESULT_SUCCESS){"Download agent wake was not scheduled"}
    }
    /** JobScheduler still decides the physical wake. Request the earliest
     * known eligible durable retry rather than making a five-second recovery
     * wait for the next fifteen-minute catalogue poll. */
    private fun nextModuleWakeDelay(c:Context,module:String,progress:Boolean):Long{
        val now=System.currentTimeMillis()
        var delay=if(progress)30_000L else RELEASE_POLL_MS
        fun consider(whenMs:Long?){if(whenMs!=null&&whenMs>now)delay=minOf(delay,whenMs-now)}
        NexusDownloadV11Store(c).use{db->
            val owner=com.openlocal.office.core.FgPermanentStorage.current(c)?.browser
            if(owner!=null)consider(db.nextRetryAt(listOf(module),owner))
            if(module=="Torrents")consider(db.nextDescriptorRetryAt())
            val p=prefs(c)
            val objectives=db.objectives(module).filter{it.enabled}
            val probe=transient("https://www.bing.com/",module,"Objective discovery")
            for(o in objectives)consider(p.getLong(pollKey(probe,Scope.OBJECTIVE,o.id),0L))
            for(source in db.sources(module).filter{it.enabled&&json(it.metadata).optString("legacyExactObjective").isBlank()&&!json(it.metadata).optBoolean("gameMaintenanceOnly")}){
                for(scope in listOf(Scope.HISTORY,Scope.RELEASES))consider(p.getLong(pollKey(source,scope,null),0L))
                if(NexusDownloadV11Artworks.supports(source))consider(p.getLong(pollKey(source,Scope.OBJECTIVE,NexusDownloadV11Artworks.FOLLOWING_ROSTER_QUERY),0L))
                for(o in objectives)if((o.action in setOf("maintain","recommend",NexusDownloadV11SubjectPolicy.MONITOR))&&!NexusDownloadV11SubjectPolicy.legacySelectedBook(o)&&json(o.metadata).optString("relatedOrigin").isBlank())
                    consider(p.getLong(pollKey(source,Scope.OBJECTIVE,o.id),0L))
            }
        }
        return delay.coerceAtLeast(1_000L)
    }
    internal fun nextWakeDelay(context:Context,progress:Boolean,nudged:Boolean):Long{
        if(nudged)return 0L
        val c=context.applicationContext
        val modules=NexusDownloadV11Store(c).use{it.modules()}
        return modules.minOfOrNull{module->nextModuleWakeDelay(c,module,progress)}
            ?:if(progress)30_000L else RELEASE_POLL_MS
    }
    @Synchronized internal fun beginWake():Boolean{
        if(!wakeRunning.compareAndSet(false,true))return false
        wakeAdmission=NexusDownloadV11Concurrency.WakeAdmission()
        return true
    }
    @Synchronized internal fun signalWakeStop(){wakeAdmission?.signalCompletion()}
    @Synchronized internal fun endWake():Boolean{
        wakeAdmission?.close();wakeAdmission=null
        wakeRunning.set(false);return nudge.getAndSet(false)
    }
    @Synchronized private fun currentWakeAdmission()=checkNotNull(wakeAdmission){"Download wake admission is unavailable"}

    /** Source registration always registers a website, never a pasted work. */
    private fun site(url:String):String{
        require(SearchRanking.validUrl(url)){"Enter a public website address"}
        val u=URI(url.trim());return URI(u.scheme.lowercase(),null,u.host.lowercase(),u.port,"/",null,null).toASCIIString()
    }
    private fun detectModule(url:String):String?{
        val u=runCatching{URI(url)}.getOrNull()?:return null
        val host=u.host.orEmpty().lowercase().removePrefix("www.")
        val ext=u.path.orEmpty().substringAfterLast('.',"").lowercase()
        return when{
            host=="pixiv.net"||host.endsWith(".pixiv.net")||host in setOf("x.com","twitter.com","mobile.twitter.com")->"Artworks"
            ext in setOf("epub","pdf","cbz")->"Books"
            ext in setOf("apk","apks","xapk")->"Games"
            ext in setOf("wav","flac","ogg","m4a","mp3","aac")->"Audio"
            ext in setOf("glb","gltf","fbx","obj","blend","pmx","pmd")->"3D Assets"
            ext in setOf("jpg","jpeg","png","webp","gif","avif")->"Artworks"
            ext=="torrent"->"Torrents"
            else->null
        }
    }
    private fun method(url:String,module:String):String{
        val host=runCatching{URI(url).host.orEmpty().lowercase().removePrefix("www.")}.getOrDefault("")
        return when{
            module=="Torrents"->"torrent"
            module=="Artworks"&&(host=="pixiv.net"||host.endsWith(".pixiv.net"))->"pixiv"
            module=="Artworks"&&host in setOf("x.com","twitter.com","mobile.twitter.com")->"x"
            else->"adaptive"
        }
    }
    fun register(context:Context,url:String,module:String?,title:String?=null,ownerRegistered:Boolean=true):Source{
        val c=context.applicationContext;val canonical=site(url)
        require(ownerRegistered||!NexusDownloadV11WebsitePolicy.historicalRemoval(canonical)){
            "Historical removed entry is not automatically re-registered"
        }
        val inferred=module?:detectModule(url)?:runCatching{
            val probe=Source(digest("probe:$canonical"),canonical,URI(canonical).host,"Unassigned","adaptive",JSONObject().put("entryUrl",url).toString())
            val observed=NexusDownloadV11Web.discover(c,probe,Scope.HISTORY,null,null){Thread.currentThread().isInterrupted}
            val destinations=observed.works.filter{it.completeInventory}.mapNotNull(::observedSearchModule).distinct()
            // Image rosters alone cannot distinguish a cosplay archive
            // from an illustration publication. That ambiguity needs the
            // receiver selection, not a keyword-driven prediction.
            destinations.singleOrNull()?.takeUnless{it=="Artworks"}
        }.getOrNull()
        val m=inferred?:error("Choose the receiving module")
        val source=NexusDownloadV11Store(c).use{store->
            require(m in store.modules()){"Choose an existing module or create a custom module"}
            val id=digest("site\u0000$m\u0000$canonical")
            require(ownerRegistered||NexusDownloadV11WebsitePolicy.mayRegisterAutomatically(canonical,store.sources(m,includeRemoved=true))){
                "Removed website is not automatically re-registered"
            }
            val previous=store.sources(m,includeRemoved=true).firstOrNull{runCatching{site(it.url)==canonical}.getOrDefault(false)}
                ?:store.source(id,m)
            if(previous==null){
                Source(id,canonical,title?.takeIf{it.isNotBlank()}?:URI(canonical).host,m,method(url,m),
                    JSONObject().put("websiteIdentity",canonical).put("entryUrl",url)
                        .put("entryUrls",JSONArray(listOf(url))).put("ownerRegistered",ownerRegistered).toString()).also{
                        check(store.replaceSource(null,it,ownerRestore=ownerRegistered)){"Website changed during registration; try again"}
                    }
            }else{
                val metadata=json(previous.metadata)
                val existing=metadata.optJSONArray("entryUrls")?.let{a->List(a.length()){a.optString(it)}}.orEmpty()
                    .plus(metadata.optString("entryUrl").ifBlank{previous.url})
                    .filter{it.isNotBlank()&&runCatching{site(it)==canonical}.getOrDefault(false)}.distinct()
                val updated=(existing+url).distinct()
                if(ownerRegistered)metadata.put("ownerRegistered",true)
                val revised=previous.copy(enabled=true,metadata=metadata.put("entryUrls",JSONArray(updated)).toString())
                val result=if(ownerRegistered)NexusDownloadV11WebsitePolicy.restore(revised) else revised
                // The source edit and every affected generation are one
                // database transaction, not two independent writes.
                check(store.replaceSource(previous,result,ownerRestore=ownerRegistered)){"Website changed during registration; try again"}
                if(updated!=existing||!previous.enabled){
                    val edit=prefs(c).edit()
                    for(scope in listOf(Scope.HISTORY,Scope.RELEASES))edit.remove(pollKey(result,scope,null))
                    edit.apply()
                }
                result
            }
        }
        kick(c,m);return source
    }

    private fun transient(url:String,module:String,title:String):Source=Source(digest("work-source\u0000$module\u0000$url"),url,title,module,
        method(url,module),JSONObject().put("transient",true).put("workUrl",url).toString(),false)

    /** Search observes catalogue/source pages; it never creates an ongoing
     * objective or subscribes to an unfamiliar site. Public Search is routed
     * separately from private Library search. */
    fun search(context:Context,module:String?,sourceId:String?,query:String,stop:()->Boolean):List<Work> =
        searchPass(context,module,sourceId,query,query.trim(),false,stop)
    /** Exact public taxonomy name research on an already registered,
     * enabled source. This is a private metadata search membership, not
     * an acquisition objective, follow, transfer or owner selection. */
    internal fun regionalAnnotationSearch(c:Context,source:Source,publicName:String,key:String,stop:()->Boolean):Boolean{
        require(key.startsWith("e08-regional-evidence:")&&source.module in setOf("Artworks","Cosplays","Books")&&publicSearchTerm(publicName))
        require(source.enabled&&NexusDownloadV11SourceFrontier.registered(source))
        val current=NexusDownloadV11Store(c).use{it.source(source.id,source.module)}
        require(current==source)
        searchPass(c,source.module,source.id,publicName,key,false,stop)
        return NexusDownloadV11Store(c).use{it.position(source.id,source.module,Scope.SEARCH,key).complete}
    }
    private fun searchProbe(url:String,module:String,title:String,variant:String?=null):Source{
        val raw=transient(url,module,title)
        val prefix="search-probe\u0000"+module+"\u0000"+url
        return raw.copy(id=digest(if(variant==null)prefix else prefix+"\u0000"+variant),
            metadata=json(raw.metadata).put("searchProbe",true).put("entryUrl",url).put("queryVariant",variant).toString())
    }
    private fun searchAlias(module:String,variant:String,qualification:String=variant):Source {
        val raw=transient("https://www.bing.com/search?q="+java.net.URLEncoder.encode(variant,"UTF-8"),module,"Search alias")
        // The public query is not always an identity alias: media-directed
        // discovery words only help the index find candidates. Keep their
        // frontier independent and qualify returned works by the owner term.
        val id=if(qualification==variant)raw.id else digest(raw.id+"\u0000qualification:"+qualification)
        return raw.copy(id=id,metadata=json(raw.metadata).put("searchAlias",true).put("queryVariant",variant)
            .put("qualificationTerm",qualification).toString())
    }
    private fun retainAliases(db:NexusDownloadV11Store,module:String,retainedQuery:String,variants:Iterable<String>){
        for(variant in variants.filter(::publicSearchTerm).distinct()){
            val alias=searchAlias(module,variant)
            if(db.searchProbeUnseen(alias,retainedQuery))
                db.recordPage(alias,Scope.SEARCH,retainedQuery,Page(emptyList(),null,false))
        }
    }


    private fun retainMediaProbes(db:NexusDownloadV11Store,module:String?,retainedQuery:String,term:String){
        for(probe in NexusDownloadSearchRelevance.mediaProbeVariants(term,module)){
            if(!com.azrael.pixivdumpsync.AsterionSearchHub.publicWebQuery(probe.retrieval))continue
            val source=searchAlias(module?:"Unassigned",probe.retrieval,probe.qualification)
            if(db.searchProbeUnseen(source,retainedQuery))
                db.recordPage(source,Scope.SEARCH,retainedQuery,Page(emptyList(),null,false))
        }
    }

    private fun observedSearchAliases(term:String,facts:JSONObject):List<String>{
        val arr=facts.optJSONArray("searchIdentityAliases")?:return emptyList()
        val groups=(0 until arr.length()).mapNotNull{arr.optJSONArray(it)}.map{group->
            (0 until group.length()).map{group.optString(it)}
        }
        return NexusDownloadSearchRelevance.qualifiedAliasVariants(term,groups)
    }

    /** Infer a receiver only from actual resolved media and package evidence.
     * Ambiguous generic video/archive sets must be qualified in a named
     * receiving module rather than misleadingly labelled as adult content. */
    private fun observedSearchModule(w:Work):String?=
        NexusDownloadObservedCatalogue.classify(w)?.compatibleModule

    private fun discoverPublicIndex(c:Context,store:NexusDownloadV11Store,searchSource:Source,module:String?,
                                    term:String,retainedQuery:String,primaryTerm:String,externalOnly:Boolean,stop:()->Boolean,qualificationTerm:String=term){
        val excludedHosts=if(externalOnly)NexusSourceScope.registeredHosts(c)+store.sources().map{SiteControls.key(it.url)} else emptySet()
        val prior=store.position(searchSource.id,searchSource.module,Scope.SEARCH,retainedQuery)
        if(prior.complete||prior.updated>System.currentTimeMillis())return
        val state=prior.cursor?.split(':',limit=2)
        val page=try{KeywordSources.generalWeb(c,term,state?.getOrNull(1)?.toLongOrNull()?:1L,state?.firstOrNull()?:"bing")}
        catch(e:Exception){
            checkActive(stop)
            store.recordPage(searchSource,Scope.SEARCH,retainedQuery,Page(emptyList(),prior.cursor,false),prior.generation)
            store.deferSearch(searchSource,retainedQuery,Math.addExact(prior.generation,1),60_000L)
            return
        }
        // An unrelated successful HTTP response is not a useful media
        // search. Open exact-identity alternate retrieval without promoting
        // its added category words into work qualification.
        if(term==primaryTerm&&page.hits.none{NexusDownloadSearchRelevance.publisher(qualificationTerm,it.title,it.description,it.url)>0})
            retainMediaProbes(store,module,retainedQuery,primaryTerm)
        for(hit in page.hits.sortedByDescending{NexusDownloadSearchRelevance.publisher(qualificationTerm,it.title,it.description,it.url)}){
            checkActive(stop)
            if(KeywordSources.generalPublisherUrl(hit.url)==null||
                externalOnly&&NexusSourceScope.covered(excludedHosts,hit.url))continue
            val m=module?:detectModule(hit.url)?:"Unassigned"
            val probe=searchProbe(hit.url,m,hit.title,qualificationTerm.takeUnless{it==primaryTerm})
            if(store.searchProbeUnseen(probe,retainedQuery))
                store.recordPage(probe,Scope.SEARCH,retainedQuery,Page(emptyList(),null,false))
            else if(NexusDownloadV11WatchPolicy.isResultKey(retainedQuery)&&
                store.position(probe.id,probe.module,Scope.SEARCH,retainedQuery).complete)
                store.resetPosition(probe.id,probe.module,Scope.SEARCH,retainedQuery)
        }
        checkActive(stop)
        store.recordPage(searchSource,Scope.SEARCH,retainedQuery,Page(emptyList(),page.nextFirst?.let{"bing:$it"},
            !page.incomplete&&page.nextFirst==null),prior.generation)
    }

    /** Search results are resolved before exposure. Publisher index hits
     * are durable private probes with their own position, never selectable
     * works. Registered catalogues keep an independent discovery frontier. */
    private fun searchPass(context:Context,module:String?,sourceId:String?,query:String,retainedQuery:String,externalOnly:Boolean,stop:()->Boolean):List<Work>{
        val c=context.applicationContext;val term=query.trim();require(term.isNotBlank()&&retainedQuery.isNotBlank())
        checkActive(stop)
        val direct=if(!publicSearchTerm(term)&&sourceId==null)exactSearchAddress(term)else null
        // Do not turn a private pasted URL or credentials into normalized
        // words and send them to unrelated publishers or search providers.
        if(!publicSearchTerm(term)&&direct==null)return emptyList()
        val sources=NexusDownloadV11Store(c).use{store->
            if(direct!=null){
                val probe=searchProbe(direct,module?:detectModule(direct)?:"Unassigned","Selected public publisher")
                if(store.searchProbeUnseen(probe,retainedQuery))
                    store.recordPage(probe,Scope.SEARCH,retainedQuery,Page(emptyList(),null,false))
                return@use emptyList<Source>()
            }
            if(sourceId==null&&retainedQuery==term&&!externalOnly)store.recoverCreatorProfileSearch(retainedQuery)
            if(sourceId==null)retainAliases(store,module?:"Unassigned",retainedQuery,NexusDownloadSearchRelevance.normalizedVariants(term))
            if(sourceId==null)for(old in store.legacySearchProbes(module,retainedQuery,32)){
                val url=KeywordSources.generalPublisherUrl(json(old.metadata).optString("workUrl"))
                if(url!=null){
                    val candidate=searchProbe(url,old.module,old.title)
                    if(store.searchProbeUnseen(candidate,retainedQuery))
                        store.recordPage(candidate,Scope.SEARCH,retainedQuery,Page(emptyList(),null,false))
                    // Mark the old discovery placeholder as handled even if
                    // a publisher wrapper normalized to a different URL.
                    store.retireLegacySearchCandidate(old.id)
                }else store.retireLegacySearchCandidate(old.id)
            }
            store.sources(module).filter{source->
                val p=store.position(source.id,source.module,Scope.SEARCH,retainedQuery)
                !externalOnly&&source.enabled&&!json(source.metadata).optBoolean("gameMaintenanceOnly")&&(sourceId==null||source.id==sourceId)&&!p.complete&&p.updated<=System.currentTimeMillis()
            }
        }
        val pool=Executors.newFixedThreadPool(maxOf(1,minOf(sources.size,6)+if(sourceId==null)13 else 0))
        val completion=java.util.concurrent.ExecutorCompletionService<Unit>(pool)
        val futures=mutableListOf<java.util.concurrent.Future<Unit>>()
        try{
            if(sourceId==null&&direct==null){
                futures+=completion.submit{
                    checkActive(stop)
                    NexusDownloadV11Store(c).use{store->
                        val public=transient("https://www.bing.com/",module?:"Unassigned","Public web search")
                        discoverPublicIndex(c,store,public,module,term,retainedQuery,term,externalOnly,stop)
                    }
                    changed(c)
                }
                val aliases=NexusDownloadV11Store(c).use{it.searchAliasSources(module,retainedQuery)}
                for(alias in aliases)futures+=completion.submit{
                    checkActive(stop)
                    NexusDownloadV11Store(c).use{store->
                        val facts=json(alias.metadata)
                        val variant=facts.getString("queryVariant")
                        val qualification=facts.optString("qualificationTerm").ifBlank{variant}
                        discoverPublicIndex(c,store,alias,module,variant,retainedQuery,term,externalOnly,stop,qualification)
                    }
                    changed(c)
                }
            }
            for(source in sources)futures+=completion.submit{
                checkActive(stop)
                NexusDownloadV11Store(c).use{db->
                    val position=db.beginRegisteredPosition(source,Scope.SEARCH,retainedQuery,false)
                        ?:return@use
                    val page=try{adapter(source).discover(c,source,Scope.SEARCH,position.cursor,term,stop)}
                    catch(e:Exception){
                        checkActive(stop);db.deferSearch(source,retainedQuery,position.generation,60_000L);return@use
                    }
                    checkActive(stop)
                    val qualified=page.works.filter{w->
                        !NexusDownloadPublisherAccess.blocks(w)&&
                            (w.completeInventory&&w.members.isNotEmpty()&&w.kind !in setOf("preview","trailer","excerpt")||
                                w.module=="Torrents"&&w.kind=="torrent")&&
                            NexusDownloadSearchRelevance.qualifiedWork(term,w.title,json(w.metadata),w.members.map{it.url})
                    }
                    db.recordPage(source,Scope.SEARCH,retainedQuery,page,position.generation,
                        qualifiedSearchWorkIds=qualified.map{it.id}.toSet())
                    if(sourceId==null)for(w in qualified)
                        retainAliases(db,module?:"Unassigned",retainedQuery,observedSearchAliases(term,json(w.metadata)).filter{it!=term})
                    if(!page.complete&&page.nextCursor==position.cursor&&page.works.isEmpty())
                        db.deferSearch(source,retainedQuery,Math.addExact(position.generation,1),60_000L)
                    changed(c)
                }
            }
            // Resolve six independent publisher probes each durable turn;
            // subsequent turns take the oldest untouched frontiers first.
            if(sourceId==null){
                val probes=NexusDownloadV11Store(c).use{it.pendingSearchProbes(module,retainedQuery,6)}
                for(probe in probes)futures+=completion.submit{
                    checkActive(stop)
                    NexusDownloadV11Store(c).use{db->
                        val position=db.position(probe.id,probe.module,Scope.SEARCH,retainedQuery)
                        if(position.complete)return@use
                        val variant=json(probe.metadata).optString("queryVariant").takeIf{it.isNotBlank()&&it!="null"}
                        val selectedTerm=variant?:term
                        val page=try{
                            // Account-specific adapters understand exact
                            // publication/profile URLs and resume those
                            // inventories without an unrelated global search.
                            val selected=if(probe.method in setOf("pixiv","x","torrent"))probe.url else selectedTerm
                            adapter(probe).discover(c,probe,Scope.SEARCH,position.cursor,selected,stop)
                        }catch(e:Exception){
                            checkActive(stop)
                            // A failed attempt remains pending but is moved to
                            // the end of the fair probe frontier.
                            db.deferSearch(probe,retainedQuery,position.generation,60_000L)
                            return@use
                        }
                        checkActive(stop)
                        val selectable=page.works.filter{w->
                            !NexusDownloadPublisherAccess.blocks(w)&&(w.completeInventory&&w.members.isNotEmpty()&&w.kind !in setOf("preview","trailer","excerpt") ||
                                w.module=="Torrents"&&w.kind=="torrent")
                        }
                        val local=mutableListOf<Work>()
                        for(w in selectable){
                            val receiving=if(w.module=="Unassigned")observedSearchModule(w)?:"Unassigned" else w.module
                            val facts=json(w.metadata)
                            val relevant=NexusDownloadSearchRelevance.publisherBoundWork(selectedTerm,probe.title,
                                probe.url,w.title,facts,w.members.map{it.url})
                            if(!relevant)continue
                            val discoveredAliases=observedSearchAliases(selectedTerm,facts).filter{it!=term}
                            retainAliases(db,module?:"Unassigned",retainedQuery,discoveredAliases)
                            if(receiving==probe.module)local.add(w)
                            else{
                                val target=probe.copy(module=receiving,method=method(probe.url,receiving))
                                val resolved=w.copy(id=digest(w.id+"\u0000"+receiving),module=receiving)
                                // Re-run the receiving specialist before a
                                // generic package is exposed if it requires
                                // whole-title or package qualification.
                                if(receiving in setOf("Books","Audio","3D Assets")){
                                    val exact=searchProbe(json(w.metadata).optString("workUrl",probe.url),receiving,w.title,variant)
                                    if(db.searchProbeUnseen(exact,retainedQuery))
                                        db.recordPage(exact,Scope.SEARCH,retainedQuery,Page(emptyList(),null,false))
                                }else db.recordPage(target,Scope.SEARCH,retainedQuery,Page(listOf(resolved),null,true),qualifiedSearchWorkIds=setOf(resolved.id))
                            }
                        }
                        db.recordPage(probe,Scope.SEARCH,retainedQuery,page.copy(works=local),position.generation,
                            qualifiedSearchWorkIds=local.map{it.id}.toSet())
                        if(!page.complete&&page.nextCursor==position.cursor&&local.isEmpty())
                            db.deferSearch(probe,retainedQuery,Math.addExact(position.generation,1),60_000L)
                        changed(c)
                    }
                }
            }
            var completed=0
            while(completed<futures.size){
                checkActive(stop)
                val f=completion.poll(250L,TimeUnit.MILLISECONDS)?:continue
                completed++
                runCatching{f.get()}
            }
        }finally{futures.forEach{if(!it.isDone)it.cancel(true)};pool.shutdownNow()}
        return NexusDownloadV11Store(c).use{store->
            val matches=store.searchWorks(module,sourceId,retainedQuery,100,0)
            // Even a query with plausible page hits can fail to resolve any
            // complete original. Continue through media-directed index
            // variants once the ordinary primary search has closed. Existing
            // persisted alias positions prevent repeat traffic.
            if(sourceId==null&&direct==null&&matches.isEmpty()){
                val public=transient("https://www.bing.com/",module?:"Unassigned","Public web search")
                if(store.position(public.id,public.module,Scope.SEARCH,retainedQuery).complete)
                    retainMediaProbes(store,module,retainedQuery,term)
            }
            // Store already consolidates exact equivalent identity/edition
            // within a receiving module. Do not collapse distinct modules or
            // independent publisher identities a second time here.
            matches
        }
    }
    /** The legacy index has a public, retained observation, not an
     * acquisition receipt. Restore its exact selectable discovery route. */
    fun retainLegacyWatchMatch(store:NexusDownloadV11Store,key:String,module:String,item:IndexedItem){
        if(!SearchRanking.validUrl(item.url))return
        val src=transient(item.url,module,item.title)
        val work=Work(digest("search\u0000${src.id}"),src.id,module,item.title.ifBlank{"Retained search result"},
            SearchRanking.canonicalKey(item.url),"discovery",emptyList(),false,
            JSONObject().put("workUrl",item.url).put("preview",item.preview)
                .put("searchCandidate",true).put("legacyDiscovery",true).toString())
        // Do not overwrite a newer already resolved catalogue work.
        val retained=store.work(work.id)?:work
        require(retained.sourceId==src.id&&retained.module==module)
        store.recordPage(src,Scope.SEARCH,NexusDownloadV11WatchPolicy.resultKey(key),Page(listOf(retained),null,true))
    }
    private fun discoveryWatch(c:Context,o:NexusDownloadV11Store.Objective,pollKey:String,now:Long,stop:()->Boolean):Boolean{
        val term=o.subject.trim();val query=NexusDownloadV11WatchPolicy.resultKey(o.id)
        val facts=json(o.metadata)
        val externalOnly=facts.optBoolean("externalOnly")
        val maintainedGame=facts.optString("gameMaintenanceBase").takeIf{it.isNotBlank()}
        if(maintainedGame!=null&&!NexusDownloadV11Store(c).use{it.selectedGameBaseCurrent(maintainedGame)}){
            prefs(c).edit().putLong(pollKey,now+RELEASE_POLL_MS).apply();return false
        }
        val liveStop={stop()||!NexusDownloadV11Store(c).use{it.objectiveCurrent(o)&&(maintainedGame==null||it.selectedGameBaseCurrent(maintainedGame))}}
        fun pending(reset:Boolean):Boolean=NexusDownloadV11Store(c).use{db->
            val public=transient("https://www.bing.com/",o.module,"Public web search")
            val sources=(if(externalOnly)emptyList()else db.sources(o.module).filter{it.enabled&&NexusDownloadV11SourceFrontier.registered(it)})+public
            val unfinished=sources.any{!db.position(it.id,it.module,Scope.SEARCH,query).complete}||db.pendingSearchProbes(o.module,query,1,false).isNotEmpty()||db.legacySearchProbes(o.module,query,1).isNotEmpty()||db.searchAliasSources(o.module,query,true,false,1).isNotEmpty()
            if(!unfinished&&reset){
                for(source in sources)db.resetPosition(source.id,source.module,Scope.SEARCH,query)
                // Reopen known independent variants without a growing in-memory
                // roster; read bounded windows from the previously complete set.
                while(true){
                    val aliases=db.searchAliasSources(o.module,query,false,false,32,completeOnly=true)
                    if(aliases.isEmpty())break
                    for(alias in aliases)db.resetPosition(alias.id,alias.module,Scope.SEARCH,query)
                }
            }
            unfinished
        }
        return try{
            checkActive(liveStop)
            pending(true)
            if(maintainedGame!=null)NexusDownloadV11Store(c).use{db->
                retainAliases(db,"Games",query,listOf("$term update","$term patch","$term DLC","$term expansion","$term English patch"))
            }
            val observed=searchPass(c,o.module,null,term,query,externalOnly,liveStop)
            checkActive(liveStop)
            prefs(c).edit().putLong(pollKey,now+if(pending(false))60_000L else RELEASE_POLL_MS).apply()
            observed.isNotEmpty()
        }catch(e:InterruptedException){throw e}
        catch(e:Exception){prefs(c).edit().putLong(pollKey,now+60_000L).apply();false}
    }
    fun acquire(context:Context,url:String,module:String,title:String?=null,stop:()->Boolean):List<Work> =
        acquireExact(context,url,module,title,null,stop)
    fun acquireUser(context:Context,url:String,module:String,title:String?=null,stop:()->Boolean):List<Work> =
        acquireExact(context,url,module,title,null,stop,userInitiated=true)
    private fun selectTransfer(c:Context,store:NexusDownloadV11Store,id:String,members:List<String>?=null,userInitiated:Boolean=false){
        if(userInitiated&&NexusDownloadV11UserTransfers.available()){
            val prior=store.userTransfer(id)
            val request=store.selectUserTransfer(id,members)
            if(request!=null){
                // The exact selection and reservation already committed
                // atomically before Android accepts or declines this job.
                if(prior!=null)NexusDownloadV11UserTransfers.cancelPlatform(c,prior)
                if(!NexusDownloadV11UserTransfers.schedule(c,request))store.releaseUserTransferForOrdinary(request)
            }
        }else if(userInitiated)store.selectUserChoice(id,members)else store.select(id,members)
        if(userInitiated){
            // The durable outbox arrived only through this explicit UI
            // route. No automatic transfer or retry may impersonate it.
            store.work(id)?.module?.let{module->runCatching{store.drainOwnerAcquisitionChoices(module){Thread.currentThread().isInterrupted}}}
        }
    }
    private fun acquireExact(context:Context,url:String,module:String,title:String?,legacy:JSONObject?,stop:()->Boolean,userInitiated:Boolean=false):List<Work>{
        require(SearchRanking.validUrl(url)){"Enter a specific original or work URL"};val c=context.applicationContext
        checkActive(stop)
        val raw=transient(url,module,title?:URI(url).host.orEmpty()).let{
            if(module=="Torrents")it.copy(metadata=json(it.metadata).put("ownerSelectedDescriptor",true).toString())else it
        }
        val s=if(legacy==null)raw else raw.copy(id=digest(raw.id+legacy.optString("legacyRequest")),metadata=json(raw.metadata)
            .put("bookFormat",legacy.optString("bookFormat")).toString())
        val observed=adapter(s).discover(c,s,Scope.SEARCH,null,url,stop)
        val page=if(legacy==null)observed else observed.copy(works=observed.works.map{w->w.copy(metadata=json(w.metadata)
            .put("legacyDestination",legacy.optString("legacyDestination")).put("uploadScope",legacy.optString("uploadScope"))
            .put("destinationCategory",legacy.optString("legacyCategory")).put("destinationFolder",legacy.optString("legacyDestination"))
            .put("legacyRequest",legacy.optString("legacyRequest")).put("legacyCategory",legacy.optString("legacyCategory"))
            .put("legacyAccountVerified",legacy.optBoolean("legacyAccountVerified"))
            .put("legacyDestinationVerified",legacy.optBoolean("legacyDestinationVerified")).toString())})
        if(module=="Torrents"){
            // Descriptor metadata may still be pending (especially an
            // unfamiliar typed release page). Preserve and return the
            // observed job, and let its separate metadata worker resolve
            // it. No original member is selected simply by pasting a page.
            NexusDownloadV11Store(c).use{it.recordPage(s,Scope.SEARCH,url,page,qualifiedSearchWorkIds=page.works.filter{w->w.kind=="torrent"&&NexusDownloadSearchRelevance.qualifiedWork(url,w.title,json(w.metadata),w.members.map{it.url})}.map{w->w.id}.toSet())}
            if(page.works.isNotEmpty())kick(c,module)
            return page.works
        }
        val candidates=page.works.filter{it.members.isNotEmpty()&&!NexusDownloadPublisherAccess.blocks(it)}
        val exact=candidates.filter{json(it.metadata).optString("workUrl")==url||SearchRanking.canonicalKey(it.identity)==SearchRanking.canonicalKey(url)||
            it.members.any{m->SearchRanking.canonicalKey(m.url)==SearchRanking.canonicalKey(url)}}
        val chosen=when{exact.size==1->exact;exact.isEmpty()&&candidates.size==1->candidates;else->emptyList()}
        NexusDownloadV11Store(c).use{store->
            store.recordPage(s,Scope.SEARCH,url,page,qualifiedSearchWorkIds=chosen.map{it.id}.toSet())
            for(w in chosen)if(w.module!="Torrents"&&w.kind!="torrent")selectTransfer(c,store,w.id,userInitiated=userInitiated)
        }
        if(chosen.isNotEmpty())kick(c,module)
        return if(chosen.isNotEmpty())chosen else candidates
    }
    fun selectUser(context:Context,work:Work,stop:()->Boolean):List<Work> = selectExact(context,work,stop,true)
    fun select(context:Context,work:Work,stop:()->Boolean):List<Work> = selectExact(context,work,stop,false)
    private fun selectExact(context:Context,work:Work,stop:()->Boolean,userInitiated:Boolean):List<Work>{
        val c=context.applicationContext;checkActive(stop)
        require(work.module!="Unassigned"){"Choose a destination module"}
        require(!NexusDownloadPublisherAccess.blocks(work)){"This source requires payment; use another source"}
        if(work.kind=="torrent"||work.module=="Torrents")return if(work.members.isEmpty())resolveTorrent(c,work,stop,ownerSelection=true) else listOf(work)
        val retained=NexusDownloadV11Store(c).use{it.work(work.id)}
        require(retained==null||!NexusDownloadPublisherAccess.blocks(retained)){"This source now requires payment; use another source"}
        if(retained?.module=="Unassigned"&&retained.identity==work.identity&&retained.edition==work.edition||
            work.members.isEmpty()||json(work.metadata).optBoolean("searchCandidate"))
            return acquireExact(c,json(work.metadata).optString("workUrl",work.identity),work.module,work.title,null,stop,userInitiated)
        NexusDownloadV11Store(c).use{selectTransfer(c,it,work.id,userInitiated=userInitiated)};kick(c,work.module);return listOf(work)
    }
    fun selectUserMembers(context:Context,work:Work,memberIds:List<String>,stop:()->Boolean):List<Work> =
        selectExactMembers(context,work,memberIds,stop,true)
    fun selectMembers(context:Context,work:Work,memberIds:List<String>,stop:()->Boolean):List<Work> =
        selectExactMembers(context,work,memberIds,stop,false)
    private fun selectExactMembers(context:Context,work:Work,memberIds:List<String>,stop:()->Boolean,userInitiated:Boolean):List<Work>{
        val c=context.applicationContext;checkActive(stop)
        require(work.module=="Torrents"&&memberIds.isNotEmpty()&&memberIds.distinct().size==memberIds.size)
        val updated=NexusDownloadV11Store(c).use{store->
            val exact=checkNotNull(store.work(work.id));require(exact.identity==work.identity&&exact.edition==work.edition&&exact.sourceId==work.sourceId)
            val proposal=work.members.associateBy(Member::id)
            require(memberIds.all{proposal.containsKey(it)}&&exact.members.map(Member::id).toSet().containsAll(memberIds))
            val receiving=store.modules().minus("Torrents").toSet()
            val members=exact.members.map{original->
                if(original.id !in memberIds)return@map original
                val chosen=proposal.getValue(original.id)
                require(chosen.copy(destinationModule=original.destinationModule)==original){"Selected descriptor member changed"}
                require(chosen.destinationModule in receiving){"Choose the receiving Library module for each selected file"}
                val relative=if(chosen.destinationModule in setOf("Games","3D Assets"))
                    json(original.metadata).optString("path",original.relativePath) else original.name
                chosen.copy(relativePath=relative)
            }
            exact.copy(members=members).also{store.putWork(it);selectTransfer(c,store,it.id,memberIds,userInitiated)}
        };kick(c,updated.module);return listOf(updated)
    }
    fun resolveTorrent(context:Context,work:Work,stop:()->Boolean,ownerSelection:Boolean=false):List<Work>{
        val c=context.applicationContext;checkActive(stop)
        require(work.module=="Torrents"&&work.kind=="torrent")
        val data=json(work.metadata);val url=data.optString("workUrl")
        val intended=data.optString("intendedModule").takeUnless{it.isBlank()||it=="null"||it=="Torrents"}
        val registered=NexusDownloadV11Store(c).use{it.source(work.sourceId,"Torrents")}
            ?.takeIf{it.enabled&&!json(it.metadata).optBoolean("transient")}
        val observed=NexusDownloadV11Torrents.retryObservedDescriptor(c,if(ownerSelection)work.copy(explicit=true)else work,registered,stop)
        val (source,page)=observed?:if(url.startsWith("magnet:",true))NexusDownloadV11Torrents.importMagnet(c,url,intended)
        else{
            val temporary=transient(url,"Torrents",work.title).copy(metadata=JSONObject().put("transient",true)
                .put("intendedModule",intended).put("ownerSelectedDescriptor",ownerSelection).toString())
            temporary to NexusDownloadV11Torrents.discover(c,temporary,Scope.SEARCH,null,url,stop)
        }
        // An exact pending release's actual publisher cover is a display
        // fact only. Keep it when its one descriptor resolves; never copy
        // one release image across multiple unrelated resolved works.
        val releasePage=if(page.works.size==1&&data.optString("cover").isNotBlank()&&
            com.azrael.galleryflow.GalleryListing.retainable(data.optString("cover"))&&
            com.azrael.galleryflow.GalleryListing.retainable(data.optString("previewReferer"))){
            page.copy(works=page.works.map{w->w.copy(metadata=json(w.metadata).apply{
                if(optString("cover").isBlank()){
                    put("cover",data.getString("cover"));put("previewReferer",data.getString("previewReferer"))
                }
            }.toString())})
        }else page
        val resolved=if(registered!=null){
            // A stalled descriptor from a subscribed website keeps its
            // original automatic acquisition authority and receiving rules;
            // an explicitly pasted/magnet work remains selection-only.
            val bound=releasePage.copy(works=releasePage.works.map{w->w.copy(sourceId=registered.id,id=digest(registered.id+"\n"+w.identity))})
            recordDiscovery(c,registered,Scope.OBJECTIVE,"descriptor:"+work.id,bound)
            bound.works
        }else retainTorrent(c,source,releasePage)
        val exact=resolved.filter{it.completeInventory&&it.members.isNotEmpty()}
        if(exact.isNotEmpty())NexusDownloadV11Store(c).use{store->
            val old=store.work(work.id)
            if(old!=null&&!old.completeInventory&&exact.none{it.id==old.id})store.putWork(old.copy(metadata=json(old.metadata).put("resolvedTo",exact.first().id).toString()))
        }
        return if(exact.isNotEmpty())exact else resolved
    }
    fun importTorrent(context:Context,uri:Uri,module:String?=null):List<Work>{
        val (source,page)=NexusDownloadV11Torrents.importDescriptor(context,uri,module)
        return retainTorrent(context,source,page)
    }
    fun importMagnet(context:Context,magnet:String,module:String?=null):List<Work>{
        val (source,page)=NexusDownloadV11Torrents.importMagnet(context,magnet,module)
        return retainTorrent(context,source,page)
    }
    private fun retainTorrent(context:Context,source:Source,page:Page):List<Work>{
        NexusDownloadV11Store(context).use{it.recordPage(source,Scope.SEARCH,null,page)}
        kick(context,"Torrents");return page.works
    }

    /** The shared personal understanding supplies item predictions and
     * independent discovery seeds; topic association is not a decision. */
    private fun taste(c:Context,module:String)=NexusDownloadV11Preference.current(c,module)
    private fun scoreForReceivingModule(c:Context,w:Work,objective:NexusDownloadV11Store.Objective?=null):Work{
        return NexusDownloadV11Store(c).use{store->
            runCatching{store.projectPreference(w)}.getOrElse{NexusDownloadV11Preference.unknown(w)}
        }
    }
    private fun updateCataloguePreference(c:Context,module:String,stop:()->Boolean):Boolean {
        val prefs=prefs(c);val key="preference-catalogue:"+module
        val revision=NexusPersonalUnderstanding.revision(c)
        var changed=false
        NexusDownloadV11Store(c).use{store->
            checkActive(stop)
            if(store.repairMediaAliasIndex())changed=true

            // Process a changed typed dependency via the existing catalogue
            // index first. This includes formerly ineligible items. The
            // revision frontier is held until its current page finishes.
            val domains=if(module=="Torrents")store.modules().filter{it!="Torrents"}else listOf(module)
            val domainCycle=prefs.getLong(key+":receiving-cycle",0L).coerceAtLeast(0L)
            val domain=domains[(domainCycle%domains.size).toInt()]
            prefs.edit().putLong(key+":receiving-cycle",if(domainCycle==Long.MAX_VALUE)0 else domainCycle+1).apply()
            val frontierKey=key+":domain:"+domain
            val done=prefs.getLong(frontierKey+":completed",0L)
            val target=prefs.getLong(frontierKey+":target",done).takeIf{it>done}?:revision
            if(target>done){
                val prior=prefs.getString(frontierKey+":term-after","").orEmpty()
                val active=prefs.getString(frontierKey+":term-active","").orEmpty().ifBlank{
                    NexusPersonalUnderstanding.changedDependencies(c,domain,done,prior,1,target).firstOrNull().orEmpty()}
                if(active.isEmpty()){
                    prefs.edit().putLong(frontierKey+":completed",target).remove(frontierKey+":term-after").remove(frontierKey+":term-active")
                        .remove(frontierKey+":work-after").apply()
                }else{
                    val cursor=prefs.getString(frontierKey+":work-after","").orEmpty()
                    val batch=store.preferenceWindow(module,cursor,32,active,domain)
                    var last=cursor
                    for(id in batch){checkActive(stop);if(store.updatePreference(id))changed=true;last=id
                        prefs.edit().putLong(frontierKey+":target",target).putString(frontierKey+":term-active",active).putString(frontierKey+":work-after",last).apply()}
                    if(batch.size<32)prefs.edit().putLong(frontierKey+":target",target).putString(frontierKey+":term-after",active)
                        .remove(frontierKey+":term-active").remove(frontierKey+":work-after").apply()
                }
            }
            // Independent rolling fallback for unresolved dependencies,
            // previously unscored members and source metadata changes.
            val after=prefs.getString(key+":rolling","").orEmpty()
            val candidates=store.preferenceWindow(module,after,32)
            for(id in candidates){
                checkActive(stop)
                if(store.updatePreference(id))changed=true
                prefs.edit().putString(key+":rolling",id).apply()
            }
            if(candidates.size<32)prefs.edit().putString(key+":rolling","").apply()
        }
        return changed
    }
    /** Pick observed unfamiliar catalogue facets first. When knowledge
     * is sparse, explore the ordinary module itself instead of recycling
     * its favourites. This only proposes catalogue observations. */
    private fun unfamiliarTopic(c:Context,module:String,known:Set<String>):NexusDownloadV11Preference.ExplorationDirection{
        val state=prefs(c);val key="preference-exploration-frontier:"+module
        val prior=runCatching{JSONArray(state.getString(key+":directions","[]"))}.getOrDefault(JSONArray())
        var offset=state.getInt(key+":direction-offset",0).coerceAtLeast(0)
        while(offset<prior.length()){
            val item=prior.opt(offset++)
            state.edit().putInt(key+":direction-offset",offset).apply()
            // Older retained catalogue direction strings remain just
            // discovery leads, never automatically authorized acquisitions.
            val value=if(item is JSONObject)item.optString("term")else item as? String?:continue
            val information=(item as? JSONObject)?.optDouble("information",Double.NaN)
                ?.takeIf{it.isFinite()&&it in 0.0..1.0}?:1.0/kotlin.math.sqrt(1.0+known.size)
            if(value.isNotBlank())return NexusDownloadV11Preference.ExplorationDirection(value,information)
        }
        val after=state.getString(key,"").orEmpty()
        return NexusDownloadV11Store(c).use{store->
            val candidates=store.explorationSeeds(module,after,24)
            val terms=candidates.flatMap{w->NexusDownloadV11Preference.explorationDirections(c,w,known)}
                .groupBy{it.term.lowercase(java.util.Locale.ROOT)}.values.map{it.maxBy{direction->direction.information}}
                .sortedWith(compareByDescending<NexusDownloadV11Preference.ExplorationDirection>{it.information}.thenBy{it.term})
            state.edit().putString(key,if(candidates.size<24)""else candidates.last().id)
                .putString(key+":directions",JSONArray(terms.map{JSONObject().put("term",it.term).put("information",it.information)}).toString())
                .putInt(key+":direction-offset",if(terms.isEmpty())0 else 1).apply()
            terms.firstOrNull()?:NexusDownloadV11Preference.ExplorationDirection(
                store.customModules().firstOrNull{it.name==module}?.description?.takeIf{it.isNotBlank()}?:module,
                1.0/kotlin.math.sqrt(1.0+known.size))
        }
    }
    private fun discoveryHistory(c:Context,key:String):NexusDownloadPreferenceChoice.DiscoveryHistory{
        val state=prefs(c);val base="preference-discovery-outcome:"+key
        val pages=state.getLong(base+":pages",0).coerceAtLeast(0)
        val mass=state.getString(base+":mass","0")?.toDoubleOrNull()?.takeIf{it.isFinite()&&it in 0.0..pages.toDouble()}?:0.0
        return NexusDownloadPreferenceChoice.DiscoveryHistory(pages,mass)
    }
    /** Successful catalogue observations measure discovery effectiveness,
     * not whether the owner appreciated or consumed the resulting material. */
    private fun discoveryOutcome(c:Context,objective:NexusDownloadV11Store.Objective,distinct:Int,promising:Int){
        if(objective.action !in setOf("preference","exploration"))return
        val state=prefs(c);val key="preference-discovery-outcome:"+objective.id
        val next=discoveryHistory(c,objective.id).observed(distinct,promising)
        val pages="preference-discovery-pages:"+objective.module
        state.edit().putLong(key+":pages",next.pages).putString(key+":mass",next.productiveMass.toString())
            .putLong(pages,Math.addExact(state.getLong(pages,0).coerceAtLeast(0),1L)).apply()
    }
    private fun objectiveAuthorizes(w:Work,o:NexusDownloadV11Store.Objective):Boolean =
        NexusDownloadV11SubjectPolicy.maintainsSelectedBook(o)&&!NexusDownloadV11SubjectPolicy.legacySelectedBook(o)&&matchesScope(w,o)&&objectiveMatches(w,o)
    private fun objectiveMatches(w:Work,o:NexusDownloadV11Store.Objective):Boolean {
        // Preferences may use descriptive facets for discovery, never an
        // independent acquisition grant. Subject monitoring uses identities.
        if(o.action=="exploration")return w.module==o.module
        if(o.action=="preference"||o.module=="Games"){
            val excluded=json(o.metadata).optJSONArray("exceptions")?.let{a->List(a.length()){a.optString(it)}}.orEmpty()
            return mentions(w,objectiveTerms(o),o.module=="Games")&&!mentions(w,excluded,o.module=="Games")
        }
        return NexusDownloadV11SubjectPolicy.matches(o,w.title,w.metadata)
    }
    private fun mentions(work:Work,terms:List<String>,legacyGameScope:Boolean=false):Boolean{
        val meta=json(work.metadata)
        fun strings(key:String)=meta.optJSONArray(key)?.let{a->List(a.length()){a.optString(it)}}.orEmpty()
        val facts=(listOf(work.title,meta.optString("creator"),meta.optString("artist"),meta.optString("author"),
            meta.optString("series"))+strings("tags")+strings("creditedNames")).joinToString(" ").lowercase()
        fun exact(term:String)=term.isNotBlank()&&Regex("(?<![\\p{L}\\p{N}])"+Regex.escape(term.lowercase())+"(?![\\p{L}\\p{N}])").containsMatchIn(facts)
        // Discovery relevance only. This never grants acquisition authority.
        return terms.any{term->
            if(legacyGameScope)term.split(Regex("\\s+\\+\\s+")).map(String::trim).filter(String::isNotEmpty).let{parts->parts.isNotEmpty()&&parts.all(::exact)} else exact(term.trim())
        }
    }
    /** A future-only watch must not silently turn a historical search into
     * Backfill. Use actual publisher dates; undated observations remain
     * catalogue candidates until their release boundary can be established. */
    private fun matchesScope(w:Work,objective:NexusDownloadV11Store.Objective):Boolean{
        if(objective.scope!="future")return true
        val since=json(objective.metadata).optLong("since",0L);if(since<=0L)return false
        val m=json(w.metadata)
        for(key in listOf("publishedAt","releasedAt","releaseDate","datePublished","createDate","createdAt","published","timestamp")){
            val raw=m.opt(key)?:continue
            val time=when(raw){
                is Number->raw.toLong().let{if(it>0L&&it<100_000_000_000L)it*1000L else it}
                is String->runCatching{java.time.Instant.parse(raw).toEpochMilli()}.getOrNull()
                    ?:runCatching{java.time.LocalDate.parse(raw).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()}.getOrNull()
                else->null
            }
            if(time!=null&&time>0L)return time>=since
        }
        return false
    }
    /** Storage decisions describe measured marginal collection cost, not
     * an imposed percentage of unrelated Library contents. A collection
     * within measured owner-selected retained asset cost may be admitted
     * comprehensively. With no verified history, preference and explicit
     * selection decide; temporary workspace is never a catalogue grant. */
    private fun updateStorageDecision(c:Context,s:Source,db:NexusDownloadV11Store){
        val storageAware=s.module=="3D Assets"||db.customModules().any{it.name==s.module&&it.policy=="storage-aware"}
        if(!storageAware)return
        val estimate=db.storageEstimate(s.id,s.module)
        if(!estimate.completeInventory||estimate.unknownMembers>0||estimate.uniqueMembers==0)return
        com.openlocal.office.core.FgPermanentStorage.current(c)?.browser?:return
        val (observedPackageBytes,works,explicitRetainedBytes)=db.observedAssetCost(s.id,s.module)
        val workspaceBytes=safeRoot(c).usableSpace
        val modest=NexusAssetStoragePolicy.comprehensive(estimate.marginalKnownBytes,observedPackageBytes,explicitRetainedBytes,workspaceBytes)
        db.setStorageDecision(s.id,s.module,modest,JSONObject()
            .put("basis","verified same-module package costs and exact marginal inventory")
            .put("knownBytes",estimate.totalKnownBytes).put("marginalBytes",estimate.marginalKnownBytes)
            .put("observedMedianPackageBytes",observedPackageBytes?:JSONObject.NULL)
            .put("ownerSelectedRetainedBytes",explicitRetainedBytes).put("temporaryWorkspaceUsableBytes",workspaceBytes).put("collectionWorks",works)
            .put("cloudQuotaKnown",false).toString())
    }
    private fun reclaimVerifiedStages(c:Context,module:String,stop:()->Boolean){
        NexusDownloadV11Store(c).use{store->for(stage in store.reclaimableStages(module,128)){
            checkActive(stop)
            val work=store.work(stage.workId)?:continue
            NexusPublicationLock.withObjectLock(c.filesDir,"v11-work",digest(work.id),{stop()}){
                val file=File(stage.path)
                if(under(file,safeRoot(c)))store.clearVerifiedStage(stage.workId,stage.memberId,stage.path,stage.version){
                    !file.exists()||file.isFile&&file.length()==stage.bytes&&file.delete()
                }
                if(store.status(work.id).state=="complete"){
                    val root=File(safeRoot(c),digest(work.id+"\u0000"+work.edition))
                    if(under(root,safeRoot(c))&&root.exists())root.deleteRecursively()
                };Unit
            }
        }}
    }
    private fun reclaimCompletedWorkspaces(c:Context,module:String,stop:()->Boolean){
        val root=safeRoot(c)
        NexusDownloadV11Store(c).use{store->
            for(dir in root.listFiles().orEmpty()){
                checkActive(stop)
                if(!dir.isDirectory||dir.canonicalFile!=dir||!dir.name.matches(Regex("[0-9a-f]{64}")))continue
                val marker=File(dir,".workspace.json")
                if(!marker.isFile)continue
                val facts=runCatching{JSONObject(marker.readText())}.getOrNull()?:continue
                if(facts.optString("module")!=module)continue
                val id=facts.optString("work");val edition=facts.optString("edition")
                if(id.isBlank()||edition.isBlank()||digest(id+"\u0000"+edition)!=dir.name)continue
                val work=store.work(id)?:continue
                if(work.edition!=edition||store.status(id).state!="complete")continue
                NexusPublicationLock.withObjectLock(c.filesDir,"v11-work",digest(id),{stop()}){
                    // Acquired object receipts remain durable independently
                    // of disposable local data. Recheck after the work lock.
                    if(store.work(id)?.edition==edition&&store.status(id).state=="complete"&&under(dir,root))dir.deleteRecursively()
                    Unit
                }
            }
        }
    }
    private fun recordDiscovery(c:Context,s:Source,scope:Scope,query:String?,page:Page,objective:NexusDownloadV11Store.Objective?=null,generation:Long?=null){
        val scored=page.copy(works=page.works.filter{w->objective==null||objective.action!=NexusDownloadV11SubjectPolicy.MONITOR||objectiveMatches(w,objective)}.map{w->
            val observed=NexusDownloadObservedCatalogue.annotate(w)
            if(NexusDownloadPublisherAccess.blocks(observed))observed else scoreForReceivingModule(c,observed,objective)
        })
        val linked=if(objective!=null)scored.works.filter{!NexusDownloadPublisherAccess.blocks(it)&&objectiveAuthorizes(it,objective)}.map(Work::id).toSet()else emptySet()
        val independent=objective
        NexusDownloadV11Store(c).use{db->
            if(objective!=null&&!db.objectiveCurrent(objective))return
            db.recordPage(s,scope,query,scored,generation,independent,linked)
            if(objective!=null)db.observeSiteCoverage(objective,s,scored.works.filter{objectiveMatches(it,objective)})
            if(page.complete&&scope!=Scope.SEARCH)runCatching{updateStorageDecision(c,s,db)}
        }
    }
    private fun pollKey(s:Source,scope:Scope,query:String?)="poll:"+digest(
        listOf(s.id,s.module,s.url,s.method,s.metadata,s.enabled.toString(),scope.name,query.orEmpty()).joinToString("\u0000"))
    private fun objectiveTerms(o:NexusDownloadV11Store.Objective)=
        (listOf(o.subject)+o.aliases).map(String::trim).filter(String::isNotEmpty).distinctBy{it.lowercase()}
    private fun objectiveTerm(c:Context,o:NexusDownloadV11Store.Objective,key:String):String{
        val terms=objectiveTerms(o)
        require(terms.isNotEmpty())
        val slot=prefs(c).getLong("alias:"+key,0L).coerceAtLeast(0L)
        return terms[(slot%terms.size).toInt()]
    }
    private fun advanceObjectiveTerm(c:Context,o:NexusDownloadV11Store.Objective,key:String){
        val size=objectiveTerms(o).size
        if(size<=1)return
        val slot=prefs(c).getLong("alias:"+key,0L).coerceAtLeast(0L)
        prefs(c).edit().putLong("alias:"+key,(slot%size+1L)%size).apply()
    }
    private fun poll(c:Context,s:Source,scope:Scope,query:String?,stop:()->Boolean,objective:NexusDownloadV11Store.Objective?=null):Boolean{
        checkActive(stop)
        val frontier=objective?.id?:query
        val key=pollKey(s,scope,frontier);val p=prefs(c);val now=System.currentTimeMillis()
        if(now<p.getLong(key,0L))return false
        val position=NexusDownloadV11Store(c).use{db->
            db.beginRegisteredPosition(s,scope,frontier,scope!=Scope.HISTORY||s.module=="Artworks")
        }?:return false
        return try{
            val requested=objective?.let{objectiveTerm(c,it,key)}?:query
            val page=adapter(s).discover(c,s,scope,position.cursor,requested,stop);checkActive(stop)
            recordDiscovery(c,s,scope,frontier,page,objective,position.generation)
            // A complete release pass is periodically refreshed, never on a
            // bookmark or download completion; history has its own cursor.
            val wait=if(page.complete||page.nextCursor==null||page.nextCursor==position.cursor)RELEASE_POLL_MS else 0L
            if(page.complete&&objective!=null)advanceObjectiveTerm(c,objective,key)
            p.edit().putLong(key,now+wait).apply()
            val health=if(!page.complete&&(page.nextCursor==null||page.nextCursor==position.cursor))
                NexusDownloadV11SourceHealth.State.INCOMPLETE else NexusDownloadV11SourceHealth.State.CHECKED
            if(NexusDownloadV11Store(c).use{it.currentSource(s)})
                NexusDownloadV11SourceHealth.record(c,s,scope,health,System.currentTimeMillis(),now+wait)
            page.works.isNotEmpty()||page.nextCursor!=position.cursor
        }catch(e:InterruptedException){throw e}catch(e:Exception){
            p.edit().putLong(key,now+60_000L).apply()
            if(NexusDownloadV11Store(c).use{it.currentSource(s)})
                NexusDownloadV11SourceHealth.record(c,s,scope,NexusDownloadV11SourceHealth.State.UNAVAILABLE,System.currentTimeMillis(),now+60_000L)
            android.util.Log.w("NexusDownload","Discovery deferred for ${s.id.take(12)}: ${e.javaClass.simpleName}");false
        }
    }
    /** Exact signed browser intent: observe only the specified work. The
     * native agent owns all actual retrieval, verification and publication.
     * Its independent request-scoped authority can be withdrawn without
     * recording the media as removed or disturbing another user's work. */
    private fun controlExact(c:Context,objective:NexusDownloadV11Store.Objective,key:String,now:Long,stop:()->Boolean):Boolean{
        val policy=NexusControlDownloadAuthority;val facts=policy.facts(objective);val p=prefs(c)
        fun defer(delay:Long){p.edit().putLong(key,System.currentTimeMillis()+delay).apply()}
        if(!policy.current(c,objective)){defer(60_000L);return false}
        val workId=policy.workId(objective.id)
        NexusDownloadV11Store(c).use{store->
            if(!store.objectiveCurrent(objective))return false
            val existing=store.work(workId)
            if(existing!=null){
                // The exact roster remains immutable for this one-off even
                // if the publisher subsequently edits its current listing.
                val state=store.status(workId).state
                if(state=="complete"||state=="removed"){
                    if(store.completeObjective(objective)&&state=="removed")policy.note(c,objective.id,"original_removed")
                    defer(RELEASE_POLL_MS);return true
                }
                defer(30_000L);return false
            }
        }
        val url=facts.getString("exactWorkUrl")
        val source=transient(url,objective.module,URI(url).host.orEmpty()).let{raw->raw.copy(id=policy.sourceId(objective.id),
            metadata=json(raw.metadata).put("controlRequest",objective.id).toString(),enabled=false)}
        val liveStop={stop()||Thread.currentThread().isInterrupted||!policy.current(c,objective)||
            !NexusDownloadV11Store(c).use{it.objectiveCurrent(objective)}}
        return try{
            checkActive(liveStop)
            val observed=adapter(source).discover(c,source,Scope.SEARCH,null,url,liveStop)
            // No singleton fallback or heuristic similarity may turn a
            // signed original URL into permission for another work.
            fun exact(address:String)=policy.sameExact(address,url)
            val matching=observed.works.filter{w->w.completeInventory&&w.members.isNotEmpty()&&w.module==objective.module&&
                w.kind!="torrent"&&w.members.all{it.destinationModule==null||it.destinationModule==objective.module}&&
                (exact(json(w.metadata).optString("workUrl"))||exact(w.identity)||w.members.size==1&&exact(w.members.single().url))}
            if(matching.size!=1){
                if(matching.size>1||observed.complete){
                    if(NexusDownloadV11Store(c).use{it.completeObjective(objective)})
                        policy.note(c,objective.id,if(matching.size>1)"selection_required" else "exact_original_unresolved")
                }else{policy.note(c,objective.id,"resolving");defer(60_000L)}
                return false
            }
            val selected=matching.single();val work=selected.copy(id=workId,sourceId=source.id,explicit=false,followed=false,required=false,
                metadata=json(selected.metadata).put("controlRequest",objective.id).put("controlAccount",facts.getString("account")).toString())
            checkActive(liveStop)
            NexusDownloadV11Store(c).use{it.admitControlWork(objective,source,work)}
            defer(30_000L);true
        }catch(e:InterruptedException){throw e}catch(_:Exception){defer(60_000L);false}
    }

    /** A recurring acquisition objective may find useful sources beyond the
     * registered catalogue. A search result is not an original; only an
     * adapter's complete observed work can become an eligible acquisition.
     * Register a website only after its catalogue contributes distinct works. */
    private fun externalObjective(c:Context,objective:NexusDownloadV11Store.Objective,stop:()->Boolean):Boolean{
        checkActive(stop)
        val module=objective.module
        if(objective.subject.isBlank()||objective.action=="current-reference")return false
        val probe=transient("https://www.bing.com/",module,"Objective discovery")
        val key=pollKey(probe,Scope.OBJECTIVE,objective.id);val p=prefs(c);val now=System.currentTimeMillis()
        if(now<p.getLong(key,0L))return false
        if(objective.action==NexusControlDownloadAuthority.ACTION)return controlExact(c,objective,key,now,stop)
        if(objective.action==NexusDownloadV11WatchPolicy.ACTION)return discoveryWatch(c,objective,key,now,stop)
        if(objective.action==NexusAssetKnowledgeDiscovery.ACTION&&!NexusAssetKnowledgeDiscovery.current(c,objective))return false
        val term=objectiveTerm(c,objective,key)
        val objectiveMeta=json(objective.metadata)
        if(NexusDownloadV11SubjectPolicy.legacySelectedBook(objective)){
            val authority=NexusDownloadV11SubjectPolicy
            val url=objectiveMeta.optString("exactWorkUrl")
            if(!authority.currentLegacyBook(c,objective)||!SearchRanking.validUrl(url)){
                p.edit().putLong(key,now+RELEASE_POLL_MS).apply();return false
            }
            val scope=objectiveMeta.optString("uploadScope");val destination=objectiveMeta.optString("legacyDestination")
            val category=objectiveMeta.optString("legacyCategory")
            val raw=transient(url,module,objective.subject)
            val source=raw.copy(id=digest(raw.id+objectiveMeta.optString("legacyRequest")),enabled=true,
                metadata=json(raw.metadata).put("bookFormat",objectiveMeta.optString("bookFormat"))
                    .put("legacyExactObjective",objective.id).toString())
            val before=NexusDownloadV11Store(c).use{db->
                if(!db.objectiveCurrent(objective))return false
                db.putSource(source)
                val old=db.position(source.id,module,Scope.OBJECTIVE,objective.id)
                if(old.complete)db.resetPosition(source.id,module,Scope.OBJECTIVE,objective.id)else old
            }
            return try{
                val liveStop={stop()||!authority.currentLegacyBook(c,objective)||
                    !NexusDownloadV11Store(c).use{it.objectiveCurrent(objective)}}
                val page=adapter(source).discover(c,source,Scope.SEARCH,before.cursor,url,liveStop)
                checkActive(liveStop)
                val works=page.works.filter{w->w.module=="Books"&&w.members.all{it.destinationModule==null||it.destinationModule=="Books"}&&
                    authority.exactLegacyBook(objective,w.identity,w.metadata)}.map{w->scoreForReceivingModule(c,w.copy(
                    explicit=false,required=false,metadata=json(w.metadata)
                        .put("legacyExactObjective",objective.id)
                        .put("legacyDestination",destination).put("uploadScope",scope).put("destinationCategory",category)
                        .put("destinationFolder",destination).put("legacyRequest",objectiveMeta.optString("legacyRequest"))
                        .put("legacyCategory",category).put("legacyAccountVerified",true).put("legacyDestinationVerified",true)
                        .toString()),objective)}
                NexusDownloadV11Store(c).use{db->
                    if(!db.objectiveCurrent(objective)||!authority.currentLegacyBook(c,objective))return false
                    db.recordPage(source,Scope.OBJECTIVE,objective.id,page.copy(works=works),before.generation,objective,
                        works.filter{it.completeInventory&&it.members.isNotEmpty()&&!NexusDownloadPublisherAccess.blocks(it)}.map(Work::id).toSet())
                }
                p.edit().putLong(key,now+if(page.complete||page.nextCursor==null||page.nextCursor==before.cursor)RELEASE_POLL_MS else 0L).apply()
                works.isNotEmpty()||page.nextCursor!=before.cursor
            }catch(interrupted:InterruptedException){throw interrupted}
            catch(problem:Exception){p.edit().putLong(key,now+60_000L).apply();false}
        }
        if(objective.action=="resume-exact"){
            val url=objectiveMeta.optString("exactWorkUrl")
            val scope=objectiveMeta.optString("uploadScope");val destination=objectiveMeta.optString("legacyDestination")
            val category=objectiveMeta.optString("legacyCategory")
            val authorized=objectiveMeta.optBoolean("legacyAccountVerified")&&objectiveMeta.optBoolean("legacyDestinationVerified")&&
                scope.isNotBlank()&&scope==com.azrael.pixivdumpsync.NduSettings.currentAccountScope(c)&&
                NexusPublicationFolders.configuredForJob(c,scope,category)==destination
            if(!authorized||!SearchRanking.validUrl(url))return false
            return try{
                if(!NexusDownloadV11Store(c).use{it.objectiveCurrent(objective)})return false
                val liveStop={stop()||!NexusDownloadV11Store(c).use{it.objectiveCurrent(objective)}}
                val results=acquireExact(c,url,module,objective.subject,objectiveMeta,liveStop)
                if(results.size==1&&results.first().members.isNotEmpty())NexusDownloadV11Store(c).use{it.completeObjective(objective)}
                p.edit().putLong(key,now+RELEASE_POLL_MS).apply();results.isNotEmpty()
            }catch(e:Exception){p.edit().putLong(key,now+60_000L).apply();false}
        }
        if(objective.action=="related-discovery"&&module=="Books"){
            val origin=NexusDownloadV11Store(c).use{db->
                db.work(objectiveMeta.optString("relatedOrigin"))?.takeIf{db.status(it.id).state=="complete"}
            }
            if(origin==null){p.edit().putLong(key,now+RELEASE_POLL_MS).apply();return false}
            if(!NexusDownloadV11Store(c).use{it.objectiveCurrent(objective)})return false
            val state=NexusDownloadV11Store(c).use{db->
                val old=db.position(probe.id,module,Scope.OBJECTIVE,objective.id)
                if(old.complete)db.resetPosition(probe.id,module,Scope.OBJECTIVE,objective.id)else old
            }
            return try{
                val rawCursor=state.cursor?.split(':',limit=2)
                val directions=listOf("sequel","prequel","spin-off","adaptation")
                val direction=rawCursor?.takeIf{it.size==2}?.firstOrNull()?.toIntOrNull()?.takeIf{it in directions.indices}?:0
                val cursor=rawCursor?.lastOrNull()?.toLongOrNull()?:1L
                val creator=json(origin.metadata).optString("creator")
                val query=origin.title+" "+creator+" "+directions[direction]
                val (targets,next)=NexusDownloadV11Specialist.discoverReverseBooks(c,origin,query,cursor,stop)
                val continuation=if(next!=null)"$direction:$next"
                    else if(direction<directions.lastIndex)"${direction+1}:1" else null
                checkActive(stop)
                NexusDownloadV11Store(c).use{db->
                    if(!db.objectiveCurrent(objective))return false
                    for(target in targets){
                        val id="related:"+digest(origin.identity+"\u0000Books\u0000"+target.relation+"\u0000"+target.address)
                        db.putDerivedBookObjectiveIfAbsent(NexusDownloadV11Store.Objective(
                            id,"Books",target.title,emptyList(),"past+future","maintain",
                            JSONObject().put("relatedOrigin",origin.id).put("relatedAddress",target.address).put("relation",target.relation)
                                .put("verifiedReverseTarget",target.evidence).toString()))
                    }
                    db.recordPage(probe,Scope.OBJECTIVE,objective.id,Page(emptyList(),continuation,continuation==null),state.generation,objective)
                }
                p.edit().putLong(key,now+if(continuation==null)RELEASE_POLL_MS else if(next==cursor)60_000L else 0L).apply()
                targets.isNotEmpty()||continuation!=null&&continuation!=state.cursor
            }catch(e:InterruptedException){throw e}
            catch(e:Exception){p.edit().putLong(key,now+60_000L).apply();false}
        }
        val relatedOrigin=objectiveMeta.optString("relatedOrigin")
        if(relatedOrigin.isNotBlank()){
            val origin=NexusDownloadV11Store(c).use{db->
                db.work(relatedOrigin)?.takeIf{it.module!="Games"||db.selectedGameBaseCurrent(it.id)}
            }?:return false
            val target=NexusDownloadV11Specialist.relatedTargets(origin).singleOrNull{
                it.address==objectiveMeta.optString("relatedAddress")&&it.relation==objectiveMeta.optString("relation")&&it.module==module
            }?:objectiveMeta.optJSONObject("verifiedReverseTarget")?.takeIf{module=="Books"}?.let{proof->
                NexusDownloadV11Specialist.RelatedTarget(objectiveMeta.optString("relation"),objectiveMeta.optString("relatedAddress"),
                    module,objective.subject,proof)
            }?:return false
            val marker=NexusDownloadV11Store(c).use{db->
                val old=db.position(probe.id,module,Scope.OBJECTIVE,objective.id)
                if(old.complete)db.resetPosition(probe.id,module,Scope.OBJECTIVE,objective.id)else old
            }
            return try{
                val discovery=NexusDownloadV11Specialist.resolveRelated(c,origin,target,marker.cursor,stop)
                checkActive(stop)
                NexusDownloadV11Store(c).use{db->
                    if(!db.objectiveCurrent(objective))return false
                    db.putSource(discovery.source)
                    val works=discovery.page.works.map{scoreForReceivingModule(c,it,objective)}
                    val link=if(NexusDownloadV11SubjectPolicy.maintainsSelectedBook(objective))works.map(Work::id).toSet() else emptySet()
                    db.recordPage(discovery.source,Scope.OBJECTIVE,objective.id,discovery.page.copy(works=works),
                        objective=objective.takeIf{module=="Books"||module=="Games"},objectiveWorkIds=link)
                    db.recordPage(probe,Scope.OBJECTIVE,objective.id,Page(emptyList(),discovery.page.nextCursor,discovery.page.complete),marker.generation,objective)
                }
                val wait=if(discovery.page.complete||discovery.page.nextCursor==null||discovery.page.nextCursor==marker.cursor)RELEASE_POLL_MS else 0L
                p.edit().putLong(key,now+wait).apply()
                discovery.page.works.isNotEmpty()||discovery.page.nextCursor!=marker.cursor
            }catch(e:InterruptedException){throw e}
            catch(e:Exception){p.edit().putLong(key,now+60_000L).apply();false}
        }
        val position=NexusDownloadV11Store(c).use{db->
            val old=db.position(probe.id,module,Scope.OBJECTIVE,objective.id)
            if(old.complete)db.resetPosition(probe.id,module,Scope.OBJECTIVE,objective.id)else old
        }
        val cursor=position.cursor?.split(':',limit=2)
        return try{
            val page=KeywordSources.generalWeb(c,term,cursor?.getOrNull(1)?.toLongOrNull()?:1L,cursor?.firstOrNull()?:"bing")
            var added=false
            val explorationCandidates=linkedSetOf<String>()
            val distinctDiscoveries=linkedSetOf<String>()
            val promisingDiscoveries=linkedSetOf<String>()
            for(hit in page.hits){
                checkActive(stop)
                if(KeywordSources.generalPublisherUrl(hit.url)==null)continue
                val candidate=transient(hit.url,module,hit.title)
                val discovered=runCatching{adapter(candidate).discover(c,candidate,Scope.OBJECTIVE,null,hit.url,stop)}.getOrNull()?:continue
                val exploring=objective.action=="exploration"
                val relevant=discovered.works.filter{it.completeInventory&&it.members.isNotEmpty()&&
                    (if(objective.action==NexusAssetKnowledgeDiscovery.ACTION)NexusAssetKnowledgeDiscovery.matches(it,objective)
                    else if(exploring)it.module==module else objectiveMatches(it,objective))}
                if(relevant.isEmpty())continue
                val source=candidate.copy(enabled=true,metadata=json(candidate.metadata).put("autonomous",true).toString())
                val scored=relevant.map{w->
                    val discoveredWork=if(exploring)w.copy(metadata=json(w.metadata).put("preferenceExploration",true).toString())else w
                    scoreForReceivingModule(c,discoveredWork,objective)
                }
                val persisted=objective.takeUnless{it.action in setOf("preference","exploration")}
                val linked=if(persisted!=null)scored.filter{objectiveAuthorizes(it,persisted)}.map(Work::id).toSet()else emptySet()
                val independent=persisted
                NexusDownloadV11Store(c).use{db->
                    val newlyDiscovered=scored.filter{!db.hasIdentity(it.identity,it.edition,module)}
                    val new=newlyDiscovered.isNotEmpty()
                    if(persisted!=null&&!db.objectiveCurrent(persisted))return false
                    db.putSource(source)
                    db.recordPage(source,Scope.OBJECTIVE,objective.id,Page(scored,null,true),objective=independent,objectiveWorkIds=linked)
                    if(persisted!=null)db.observeSiteCoverage(persisted,source,scored)
                    if(new)added=true
                    for(w in newlyDiscovered){
                        val identity=w.identity+"\u0000"+w.edition
                        distinctDiscoveries.add(identity)
                        val meta=json(w.metadata)
                        if(meta.optBoolean("preferenceEligible")||meta.optDouble("preferenceExplorationPotential",0.0)>0.0)
                            promisingDiscoveries.add(identity)
                    }
                    if(exploring)explorationCandidates.addAll(scored.map(Work::id))
                }
                // A mirror is useful for a missing original without being a
                // permanent whole-site subscription. Qualify actual catalogue
                // coverage before the owner-authorized autonomous registration.
                val siteAddress=site(hit.url)
                val existing=NexusDownloadV11Store(c).use{it.sources(module).any{s->runCatching{site(s.url)==siteAddress}.getOrDefault(false)}}
                if(!existing&&!exploring&&NexusDownloadV11Store(c).use{NexusDownloadV11WebsitePolicy.mayRegisterAutomatically(siteAddress,it.sources(module,includeRemoved=true))}){
                    val proposal=Source(digest("site\u0000$module\u0000$siteAddress"),siteAddress,URI(siteAddress).host,module,method(siteAddress,module),
                        JSONObject().put("websiteIdentity",siteAddress).toString())
                    val coverage=runCatching{adapter(proposal).discover(c,proposal,Scope.OBJECTIVE,null,term,stop)}.getOrNull()
                    if(coverage!=null){
                        val genuine=coverage.works.filter{it.completeInventory&&it.members.isNotEmpty()&&objectiveMatches(it,objective)}
                        val distinct=NexusDownloadV11Store(c).use{db->genuine.any{db.coverageContribution(it,proposal.id)==NexusDownloadV11Store.CoverageContribution.NEW_EXACT_EVIDENCE}}
                        // Unknown cross-publisher identity is not evidence that
                        // a mirror supplies additional material.
                        if(distinct){val registered=register(c,siteAddress,module,proposal.title,ownerRegistered=false)
                            recordDiscovery(c,registered,Scope.OBJECTIVE,objective.id,coverage,persisted);added=true}
                    }
                }
            }
            checkActive(stop)
            if(explorationCandidates.isNotEmpty())NexusDownloadV11Store(c).use{if(it.selectExploration(module,explorationCandidates))added=true}
            NexusDownloadV11Store(c).use{it.recordPage(probe,Scope.OBJECTIVE,objective.id,
                Page(emptyList(),page.nextFirst?.let{"${page.provider}:$it"},!page.incomplete&&page.nextFirst==null),position.generation,objective.takeUnless{it.action in setOf("preference","exploration")})}
            if(!page.incomplete){
                discoveryOutcome(c,objective,distinctDiscoveries.size,promisingDiscoveries.size)
                if(page.nextFirst==null)advanceObjectiveTerm(c,objective,key)
            }
            p.edit().putLong(key,now+(if(page.nextFirst==null)RELEASE_POLL_MS else 60_000L)).apply();added
        }catch(e:InterruptedException){throw e}catch(e:Exception){p.edit().putLong(key,now+60_000L).apply();false}
    }
    private fun catalogue(c:Context,module:String,stop:()->Boolean,activity:AtomicBoolean,onWork:()->Unit){
        if(module=="3D Assets")try{if(NexusAssetKnowledgeDiscovery.advance(c,stop))activity.set(true)}
        catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(_:Exception){checkActive(stop)} // unavailable native K07 does not block ordinary acquisition
        // Reconcile local completed stages independently from source enumeration.
        // Each network task below is a single discovery page, not a blocking
        // barrier across every registered website and persistent objective.
        var preferenceTask:NexusDownloadV11Discovery.Task?=null
        var preferenceProposed=false
        val refreshed=AtomicBoolean(false)
        NexusDownloadV11Discovery.run(stop=stop,tasks={
            val storeState=NexusDownloadV11Store(c).use{db->
                Triple(db.sources(module).filter{it.enabled&&json(it.metadata).optString("legacyExactObjective").isBlank()&&!json(it.metadata).optBoolean("gameMaintenanceOnly")},
                    db.objectives(module).filter{it.enabled},
                    if(module=="Torrents")db.pendingDescriptors(24)else emptyList())
            }
            val (sources,objectives,pending)=storeState
            val result=mutableListOf<NexusDownloadV11Discovery.Task>()
            fun task(key:String,group:String,action:()->Boolean){
                result+=NexusDownloadV11Discovery.Task(key,group,action)
            }
            fun due(key:String)=System.currentTimeMillis()>=prefs(c).getLong(key,0L)
            fun group(s:Source)=runCatching{URI(s.url).host?.lowercase()?.removePrefix("www.")}.getOrNull()?:s.id
            if(module=="Torrents"||module !in NexusDownloadV11Contract.modules){
                // Only retained catalogue metadata with a stale custom
                // policy generation: separate durable bounded turns, no
                // publisher requests or repeated numerical taste inference.
                task("custom-policy-projection","local-policy"){
                    NexusDownloadV11Store(c).use{it.refreshCustomPolicyProjection(module,32,stop)}
                }
            }
            run {
                task("maintenance","local-maintenance"){
                    reclaimVerifiedStages(c,module,stop)
                    reclaimCompletedWorkspaces(c,module,stop)
                    var gameSweepProgress=false
                    if(module=="Games"){
                        val account=com.openlocal.office.core.FgPermanentStorage.current(c)?.browser
                        val sweep=account?.let{"game-maintenance-seed:"+digest(it)}
                        if(sweep!=null&&!prefs(c).getBoolean(sweep+":completed",false)){
                            val after=prefs(c).getLong(sweep,0L)
                            val next=NexusDownloadV11Store(c).use{it.seedSelectedGameMaintenance(after)}
                            gameSweepProgress=next>after
                            prefs(c).edit().putLong(sweep,next).putBoolean(sweep+":completed",!gameSweepProgress).apply()
                        }
                    }
                    var bookSweepProgress=false
                    if(module=="Books"){
                        NexusDownloadV11BookReplacement.recover(c,stop)
                        val owner=com.openlocal.office.core.FgPermanentStorage.current(c)?.browser
                        val sweep=owner?.let{"related-book-origin-sweep:"+digest(it)}
                        if(owner!=null&&sweep!=null&&!prefs(c).getBoolean(sweep+":completed",false)){
                            val after=prefs(c).getLong(sweep,0L)
                            val next=NexusDownloadV11Store(c).use{db->
                                val (cursor,origins)=db.selectedOwnedBookOrigins(after,owner)
                                for(origin in origins){
                                    checkActive(stop)
                                    val id="related-discovery:"+digest(origin.identity+"\u0000"+origin.edition)
                                    db.putDerivedBookObjectiveIfAbsent(NexusDownloadV11Store.Objective(id,"Books",origin.title,emptyList(),
                                        "past+future","related-discovery",JSONObject().put("relatedOrigin",origin.id).toString()))
                                }
                                cursor
                            }
                            bookSweepProgress=next>after
                            prefs(c).edit().putLong(sweep,next).putBoolean(sweep+":completed",!bookSweepProgress).apply()
                        }
                    }
                    NexusDownloadV11MediaReplacement.recover(c,module,stop)
                    val choices=runCatching{NexusDownloadV11Store(c).use{it.drainOwnerAcquisitionChoices(module,stop)}}.getOrDefault(false)
                    (if(refreshed.compareAndSet(false,true))updateCataloguePreference(c,module,stop)else false)||choices||bookSweepProgress||gameSweepProgress
                }
                // Maintenance will remain a candidate until it has actually
                // entered a slot; the discovery pump parks it when complete.
            }
            for(objective in objectives){
                val probe=transient("https://www.bing.com/",module,"Objective discovery")
                if(due(pollKey(probe,Scope.OBJECTIVE,objective.id))){
                    // Related links and exact migration jobs have their own
                    // publisher; ordinary internet search shares one index slot.
                    val raw=json(objective.metadata)
                    val exact=raw.optString("relatedAddress").ifBlank{raw.optString("exactWorkUrl")}
                    val owner=runCatching{URI(exact).host?.lowercase()}.getOrNull()?.takeIf{it.isNotBlank()}?:"public-index"
                    task("external:${objective.id}",owner){externalObjective(c,objective,stop)}
                }
            }
            for(work in pending){
                val key="descriptor:"+work.id
                if(due(key))task(key,"torrent-descriptor"){
                    try{resolveTorrent(c,work,stop).any{it.completeInventory}}
                    finally{
                        val after=System.currentTimeMillis()+60_000L
                        prefs(c).edit().putLong(key,after).apply()
                        NexusDownloadV11Store(c).use{it.deferPendingDescriptor(work.id,after)}
                    }
                }
            }
            if(!preferenceProposed&&(module in setOf("Books","Audio","3D Assets","Porn","Hentai","Games")||
                    NexusDownloadV11Store(c).use{db->db.customModules().any{it.name==module&&it.policy in setOf("preference","storage-aware")}})){
                val topics=runCatching{taste(c,module)}.getOrDefault(NexusDownloadV11Preference.Topics(emptyList(),emptyList()))
                val state=prefs(c)
                val known=topics.established.map{it.lowercase(java.util.Locale.ROOT)}.toSet()
                val probe=transient("https://www.bing.com/",module,"Objective discovery")
                val pages=state.getLong("preference-discovery-pages:"+module,0L).coerceAtLeast(0L)
                fun proposal(subject:String,exploration:Boolean):NexusDownloadV11Store.Objective{
                    val mode=if(exploration)"exploration"else "preference"
                    return NexusDownloadV11Store.Objective(mode+":"+digest(module+subject),module,subject,emptyList(),"history",mode)
                }
                data class Proposal(val objective:NexusDownloadV11Store.Objective,val direction:NexusDownloadPreferenceChoice.Direction)
                fun dueProposal(subject:String,signal:Double,exploration:Boolean):Proposal?{
                    val candidate=proposal(subject,exploration)
                    if(!due(pollKey(probe,Scope.OBJECTIVE,candidate.id)))return null
                    return Proposal(candidate,NexusDownloadPreferenceChoice.Direction(candidate.id,signal.coerceIn(0.0,1.0),
                        discoveryHistory(c,candidate.id)))
                }
                val options=topics.prefer.mapNotNull{subject->
                    dueProposal(subject,topics.strength[subject.lowercase(java.util.Locale.ROOT)]?:0.0,false)
                }.toMutableList()
                // Keep a not-yet-selected unfamiliar direction rather than
                // advancing its catalogue cursor on every ordinary preference
                // turn. No fixed alternation or every-N wake quota.
                val pendingKey="preference-discovery-unfamiliar:"+module
                val pending=runCatching{JSONObject(state.getString(pendingKey,"{}"))}.getOrDefault(JSONObject())
                val potential=if(pending.optString("term").isNotBlank()&&pending.optDouble("information",Double.NaN).let{it.isFinite()&&it in 0.0..1.0}){
                    NexusDownloadV11Preference.ExplorationDirection(pending.getString("term"),pending.getDouble("information"))
                }else unfamiliarTopic(c,module,known).also{
                    state.edit().putString(pendingKey,JSONObject().put("term",it.term).put("information",it.information).toString()).apply()
                }
                val explore=dueProposal(potential.term,potential.information,true)
                if(explore!=null)options.add(explore)
                else state.edit().remove(pendingKey).apply() // a cooling query is not lost; ordinary retained direction polling may return it later.
                val selected=NexusDownloadPreferenceChoice.chooseDirection(options.map{it.direction},pages)?.let{choice->
                    options.firstOrNull{it.direction.key==choice.key}
                }
                if(selected!=null){
                    val preference=selected.objective
                    preferenceTask=NexusDownloadV11Discovery.Task("preference:"+preference.id,"public-index"){
                        try{externalObjective(c,preference,stop)}
                        finally{if(preference.action=="exploration")state.edit().remove(pendingKey).apply()}
                    }
                }
                preferenceProposed=true
            }
            preferenceTask?.let(result::add)
            for(s in sources){
                for(scope in listOf(Scope.RELEASES,Scope.HISTORY)){
                    val key=pollKey(s,scope,null)
                    if(due(key))task(key,group(s)){poll(c,s,scope,null,stop)}
                }
                if(NexusDownloadV11Artworks.supports(s)){
                    val query=NexusDownloadV11Artworks.FOLLOWING_ROSTER_QUERY
                    val key=pollKey(s,Scope.OBJECTIVE,query)
                    if(due(key))task(key,group(s)){poll(c,s,Scope.OBJECTIVE,query,stop)}
                }
                for(objective in objectives){
                    if((objective.action in setOf("maintain","recommend",NexusDownloadV11SubjectPolicy.MONITOR))&&!NexusDownloadV11SubjectPolicy.legacySelectedBook(objective)&&json(objective.metadata).optString("relatedOrigin").isBlank()){
                        val key=pollKey(s,Scope.OBJECTIVE,objective.id)
                        if(due(key))task(key,group(s)){poll(c,s,Scope.OBJECTIVE,objective.subject,stop,objective)}
                    }
                }
            }
            result
        },onProgress={activity.set(true);onWork();changed(c)})
    }

    private fun hash(file:File,stop:()->Boolean):String{
        require(file.isFile&&file.length()>0){"No complete original bytes"}
        val before=file.length();val modified=file.lastModified();val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(128*1024).use{input->val bytes=ByteArray(128*1024);while(true){checkActive(stop);val n=input.read(bytes);if(n<0)break;if(n>0)digest.update(bytes,0,n)}}
        check(file.length()==before&&file.lastModified()==modified){"Original changed during verification"}
        return digest.digest().joinToString(""){"%02x".format(it)}
    }
    private fun verifyFormat(file:File,mime:String,stop:()->Boolean){
        val extension=file.extension.lowercase();if(mime.contains("zip")||mime=="application/epub+zip"||extension in setOf("zip","epub","apk","cbz","apks","xapk")){
            ZipFile(file).use{zip->val names=hashSetOf<String>();val iterator=zip.entries();var entries=0
                while(iterator.hasMoreElements()){
                    checkActive(stop);val entry=iterator.nextElement();val name=entry.name.replace('\\','/')
                    require(name.isNotBlank()&&!name.startsWith('/')&&!name.split('/').contains("..")&&names.add(name)){"Invalid archive member path"}
                    if(entry.isDirectory)continue;entries++
                    val crc=java.util.zip.CRC32();var count=0L
                    zip.getInputStream(entry).use{input->val b=ByteArray(128*1024);while(true){checkActive(stop);val n=input.read(b);if(n<0)break;crc.update(b,0,n);count+=n}}
                    check((entry.size<0||count==entry.size)&&(entry.crc<0||crc.value==entry.crc)){"Archive member integrity failed"}
                };check(entries>0){"Archive contains no original members"}
            }
        }
    }
    /** Reservation is a byte counter, not a download lock. Existing staged
     * bytes count in the real free-space reading; claims reserve only their
     * remaining estimated originals. Unknown sizes remain interruptible. */
    private fun reserve(c:Context,key:String,work:Work,members:List<Member>,store:NexusDownloadV11Store,assembly:Boolean=false):Boolean{
        var bytes=0L
        for(m in members){
            if(!assembly&&store.memberReceipts(work.id,m.id).isNotEmpty())continue
            val estimate=m.bytes?:0L
            val staged=store.staged(work.id,m.id)?.bytes?:0L
            bytes=Math.addExact(bytes,(estimate-staged).coerceAtLeast(0L))
        }
        // Completed staged originals must be allowed to drain even when
        // working space is low. Only additional physical bytes are reserved.
        if(bytes==0L)return true
        val root=safeRoot(c);val floor=(root.totalSpace/200L).coerceAtLeast(16L*1024*1024)
        return synchronized(reservations){
            val already=reservations.values.fold(0L){a,b->if(Long.MAX_VALUE-a<b)Long.MAX_VALUE else a+b}
            val available=(root.usableSpace-floor).coerceAtLeast(0L)
            if(already>available||bytes>available-already)false
            else{reservations[key]=bytes;true}
        }
    }
    private fun stagingSpace(c:Context)=safeRoot(c).let{it.usableSpace>maxOf(16L*1024*1024,it.totalSpace/200L)}
    private data class BookInput(val receipt:Receipt,val metadata:JSONObject)
    private data class BookSeal(val bytes:Long,val sha:String,val modified:Long)
    private fun bookInput(claim:NexusDownloadV11Store.Claim,m:Member,store:NexusDownloadV11Store):BookInput?{
        if(claim.work.module!="Books")return null
        val prior=store.previousMemberReceipt(claim.work.id,m.id)?:return null
        val metadata=store.previousMemberReceiptMetadata(claim.work.id,m.id)?.let(::json)?:return null
        val member=metadata.optJSONObject("archiveMembers")?.optJSONObject(m.id)?:return null
        val source=NexusDownloadV11EnglishAdmission.sourceProof(member)?:return null
        val known=store.knownOriginal(claim,m.id)
        if((member.optString("path").isBlank()&&member.optString("kind").isBlank())||
            m.bytes?.let{it!=source.bytes}==true||m.sha256?.let{!it.equals(source.sha256,true)}==true||
            known?.let{it.first!=source.sha256||it.second!=source.bytes}==true)return null
        if(store.memberReceipts(claim.work.id,m.id).none{it.account==prior.account&&it.remoteId==prior.remoteId&&it.sha256==prior.sha256})return null
        return BookInput(prior,member)
    }
    /** Restore each exact prior package once per work, and verify a surviving
     * private temporary archive before reusing it after interruption. */
    private fun bookArchive(c:Context,input:BookInput,dir:File,seals:ConcurrentHashMap<String,BookSeal>,stop:()->Boolean):File{
        val prior=input.receipt
        val archive=File(dir,"prior-"+prior.sha256+".zip").canonicalFile
        require(under(archive,dir))
        NexusPublicationLock.withObjectLock(c.filesDir,"v11-book-prior",digest(archive.canonicalPath),{stop()}){
            val key=archive.canonicalPath
            val expected=BookSeal(prior.bytes,prior.sha256,archive.lastModified())
            if(!archive.isFile||seals[key]!=expected){
                if(archive.isFile&&(archive.length()!=prior.bytes||hash(archive,stop)!=prior.sha256))require(archive.delete())
                if(!archive.isFile)publish().restore(c,prior,archive,stop)
                require(archive.length()==prior.bytes)
                seals[key]=BookSeal(prior.bytes,prior.sha256,archive.lastModified())
            };Unit
        }
        return archive
    }
    private fun restoreBookMember(c:Context,claim:NexusDownloadV11Store.Claim,m:Member,dir:File,
                                  store:NexusDownloadV11Store,target:File,seals:ConcurrentHashMap<String,BookSeal>,stop:()->Boolean):Boolean{
        val input=bookInput(claim,m,store)?:return false
        val member=input.metadata
        // Translated reading bytes are not original source bytes. Their
        // separate retained-page/component route handles actual reuse.
        if(member.optBoolean("englishDerived"))return false
        val entry=member.optString("path");val expected=member.getString("sha256");val bytes=member.getLong("bytes")
        val archive=bookArchive(c,input,dir,seals,stop)
        if(member.optString("kind").isNotBlank()){
            return NexusDownloadV11Specialist.restoreArchiveMember(archive,member,target,stop)&&target.length()==bytes&&hash(target,stop)==expected
        }
        ZipFile(archive).use{zip->val z=zip.getEntry(entry)?:return false
            if(z.isDirectory||z.size!=bytes)return false
            zip.getInputStream(z).use{stream->target.outputStream().buffered().use{output->
                val buffer=ByteArray(128*1024);while(true){checkActive(stop);val n=stream.read(buffer);if(n<0)break;output.write(buffer,0,n)}
            }}
        }
        return target.length()==bytes&&hash(target,stop)==expected
    }
    private fun staged(c:Context,claim:NexusDownloadV11Store.Claim,m:Member,dir:File,store:NexusDownloadV11Store,a:Adapter,
                       seals:ConcurrentHashMap<String,BookSeal>,stop:()->Boolean):Pair<File,String>{
        val known=store.knownOriginal(claim,m.id)
        val restored=store.staged(claim.work.id,m.id)
        if(restored!=null){val f=File(restored.path);if(under(f,workspace(c,claim.work))&&f.isFile&&f.length()==restored.bytes&&hash(f,stop)==restored.sha256&&
            (known==null||known.first==restored.sha256&&known.second==restored.bytes)){
            check(!store.isRemovedOriginal(restored.sha256,restored.bytes));return f to restored.sha256
        };store.clearStage(claim,m.id)}
        val extension=m.name.substringAfterLast('.', "").takeIf{it.matches(Regex("[A-Za-z0-9]{1,12}"))}.orEmpty()
        val target=File(dir,digest(m.id)+if(extension.isEmpty())".part" else ".$extension")
        val transferStop={stop()||!stagingSpace(c)}
        val account=com.openlocal.office.core.FgPermanentStorage.current(c)?.takeUnless{it.paused||it.expired}?.browser
            ?:throw IOException("Verified permanent Library unavailable")
        var decision=store.electRetrieval(claim,m.id,account)
        if(decision is NexusDownloadV11Store.RetrievalDecision.VerifiedStage){
            val sibling=decision.stage;val file=File(sibling.path)
            if(!under(file,workspace(c,claim.work))||!file.isFile||file.length()!=sibling.bytes||hash(file,stop)!=sibling.sha256)
                decision=store.electRetrieval(claim,m.id,account,ignoreSibling=true)
        }
        if(decision==NexusDownloadV11Store.RetrievalDecision.Pending)throw SharedContentPending()
        // Only members that still require actual temporary bytes reserve
        // storage. Verified cloud membership reuse never consumes this budget.
        val reservationKey=claim.token+":"+m.id
        check(reserve(c,reservationKey,claim.work,listOf(m.copy(bytes=known?.second?:m.bytes)),store,true)){"Insufficient disposable working space for additional original bytes"}
        try{
            checkActive(transferStop)
            val result=if(decision is NexusDownloadV11Store.RetrievalDecision.VerifiedStage){
                val sibling=File(decision.stage.path)
                require(sibling.canonicalFile!=target.canonicalFile)
                sibling.inputStream().buffered().use{input->target.outputStream().buffered().use{out->
                    val buffer=ByteArray(128*1024);while(true){checkActive(transferStop);val n=input.read(buffer);if(n<0)break;if(n>0)out.write(buffer,0,n)}
                }}
                target
            }else{
                val recovered=restoreBookMember(c,claim,m,dir,store,target,seals,transferStop)
                // A prior physical exact original can satisfy incompatible
                // placement or assembly without obtaining it from the site
                // a second time. Publication still checks destination.
                val same=if(!recovered&&known!=null)store.lookupReceipts(known.first,known.second).firstOrNull{it.account==account}else null
                if(recovered)target
                else if(same!=null&&!target.exists())publish().restore(c,same,target,transferStop)
                else a.retrieve(c,claim.source,claim.work,m,target,transferStop)
            }
            checkActive(stop)
            val file=if(under(result,dir))result else result.copyTo(target,overwrite=true)
            val sha=hash(file,stop)
            require(m.bytes==null||m.bytes==file.length()){"Original extent differs from expected member"}
            require(m.sha256==null||m.sha256.equals(sha,true)){"Original checksum differs from expected member"}
            require(known==null||known.first==sha&&known.second==file.length()){"Original differs from retained exact source revision"}
            verifyFormat(file,m.mime,stop);checkActive(stop)
            store.stage(claim,m.id,file.canonicalPath,sha,file.length())
            if(store.isRemovedOriginal(sha,file.length())){
                // The exact mirror identity has been durably observed above.
                // Delete only this private staged copy; if interrupted or
                // unable to release it, background tombstone reclamation
                // performs the same operation under the exact version lock.
                if(!file.exists()||file.delete())store.clearStage(claim,m.id)
                throw IOException("This exact original was deliberately removed")
            }
            return file to sha
        }finally{reservations.remove(reservationKey)}
    }
    private fun directReusable(work:Work,m:Member,a:Adapter):Boolean=(m.destinationModule?:work.module)!="Books"&&a!==NexusDownloadV11Specialist&&!a.requiresCompleteAssembly(work)&&
        (m.method in setOf("direct","pixiv-original","x-original")||a===NexusDownloadV11Torrents)&&
        m.mime.substringBefore('/') in setOf("image","video","audio")
    /** Two unrelated source entries can discover identical bytes only after
     * retrieval. Elect an exact account/content publisher now, not a global
     * uploader. A matching waiter keeps its verified stage, releases its
     * work lease, and may serve other work while the original is reconciled. */
    /** Reconcile only the prior exact write obligation: it is not permission
     * to revive an ended objective or start another upload. */
    private fun contentIdentity(account:String,sha256:String,bytes:Long)=account+"\u0000"+sha256+"\u0000"+bytes
    private fun recoverPublication(c:Context,election:NexusDownloadV11Store.PendingContentElection,stop:()->Boolean):Boolean {
        val key=contentIdentity(election.account,election.sha256,election.bytes)
        val token="recover:"+election.token
        if(inFlightContent.putIfAbsent(key,token)!=null)return false
        try{
            val result=NexusDownloadV11ElectionRecovery.reconcile(c,election,stop)
            return NexusDownloadV11Store(c).use{store->
                when(result){
                    is NexusDownloadV11ElectionRecovery.Outcome.Verified->store.settleContentElection(election,result.receipt)
                    NexusDownloadV11ElectionRecovery.Outcome.NoWrite->store.settleContentElection(election,null,noWrite=true)
                    is NexusDownloadV11ElectionRecovery.Outcome.Pending->{
                        store.deferContentElection(election,System.currentTimeMillis()+60_000L);false
                    }
                }
            }
        }finally{inFlightContent.remove(key,token)}
    }
    private fun deliverExact(c:Context,store:NexusDownloadV11Store,claim:NexusDownloadV11Store.Claim,
                             work:Work,output:Output,sha:String,stop:()->Boolean,authority:()->Boolean):Receipt{
        checkActive(stop)
        if(!runCatching{authority()&&store.isCurrent(claim)}.getOrDefault(false))throw InterruptedException("Current acquisition authority changed")
        val owner=com.openlocal.office.core.FgPermanentStorage.current(c)?.takeUnless{it.paused||it.expired}
            ?:throw IOException("Verified permanent Library unavailable")
        val account=owner.browser;val bytes=output.file.length()
        require(bytes>0L&&!store.isRemovedOriginal(sha,bytes))
        fun reusable():Receipt?=store.lookupReceipts(sha,bytes).firstOrNull{r->
            r.account==account&&publish().canReuse(c,work,output,r)&&publish().verify(c,r,stop)
        }
        reusable()?.let{return it}
        val key=contentIdentity(account,sha,bytes)
        if(inFlightContent.putIfAbsent(key,claim.token)!=null)throw SharedContentPending()
        var elected=false;var started=false
        try{
            if(!store.claimContent(account,sha,bytes,claim,NexusDownloadV11Publication.deliveryKey(work,output,sha),output.module))throw SharedContentPending()
            elected=true
            // The previous publisher may have finished between the first
            // lookup and the atomic election. Its verified physical object
            // exists independently of logical work/member completion.
            reusable()?.let{receipt->check(store.releaseContent(account,sha,bytes,claim));elected=false;return receipt}
            // Work may have spent considerable time assembling or
            // verifying before acquiring the content election. Recheck
            // current preference/project authority before a NEW external
            // write rather than relying on the next periodic lease pulse.
            checkActive(stop)
            if(!runCatching{authority()&&store.isCurrent(claim)}.getOrDefault(false))throw InterruptedException("Current acquisition authority changed")
            check(store.markContentPublicationStarted(account,sha,bytes,claim))
            started=true
            val receipt=publish().publish(c,work,output,sha,stop)
            check(receipt.account==account&&receipt.sha256.equals(sha,true)&&receipt.bytes==bytes){"Publication identity differs from elected original"}
            check(store.isCurrent(claim));store.observePublishedObject(claim,receipt,output.module)
            check(store.releaseContent(account,sha,bytes,claim));elected=false
            store.clearDeliveryHold(account);commonDeliveryHold.set(0L)
            return receipt
        }finally{
            // A started but uncertain publication retains its exact owner for
            // durable retry/reconciliation. Never authorize a second write.
            if(elected&&!started)runCatching{store.releaseContent(account,sha,bytes,claim)}
            inFlightContent.remove(key,claim.token)
        }
    }
    private fun runClaim(c:Context,claim:NexusDownloadV11Store.Claim,agentStop:()->Boolean,permits:Semaphore,first:NexusDownloadV11Concurrency.FirstTurns){
        // The lease remains live while waiting for an older process's exact
        // workspace lock, but an invalidated claim is denied before it can
        // touch private files. Unrelated work never waits on this lock.
        val store=NexusDownloadV11Store(c);val lost=AtomicBoolean(false)
        val lastAuthority=AtomicLong(Long.MIN_VALUE)
        val lastCalibration=AtomicLong(Long.MIN_VALUE)
        fun currentAuthority():Boolean{
            val revision=runCatching{NexusPersonalUnderstanding.revision(c)}.getOrNull()
            val calibration=runCatching{NexusPreferencePredictionJournal.revision(c,claim.work.module)}.getOrNull()
            // Long unchanged books and other packages need only the cheap
            // claim/objective fence on each pulse. Changed source facts are
            // independently fenced when the catalogue commits them. Audio
            // and mixed archives also reconsider live artist-follow scope.
            val reproject=revision==null||lastAuthority.get()!=revision||calibration==null||lastCalibration.get()!=calibration||
                claim.work.module in setOf("Audio","Torrents")
            val valid=store.refreshClaimAuthority(claim,reproject)
            if(valid&&revision!=null)lastAuthority.set(revision)
            if(valid&&calibration!=null)lastCalibration.set(calibration)
            return valid
        }
        val renewal=Executors.newSingleThreadScheduledExecutor()
        val pulse=renewal.scheduleAtFixedRate({try{if(!currentAuthority()||!store.renew(claim,LEASE_MS))lost.set(true)}catch(_:Exception){lost.set(true)}},30,30,TimeUnit.SECONDS)
        try{
            NexusPublicationLock.withObjectLock(c.filesDir,"v11-work",digest(claim.work.id),{
                agentStop()||lost.get()||!runCatching{store.isCurrent(claim)}.getOrDefault(false)
            }){
                check(currentAuthority()&&!lost.get())
                runClaimLeased(c,claim,agentStop,permits,first,store,lost,::currentAuthority);Unit
            }
        }catch(e:Exception){runCatching{store.release(claim,System.currentTimeMillis()+30_000L,safeReason(e.message))}}
        finally{
            pulse.cancel(true);renewal.shutdownNow();store.close()
            if(claim.work.module=="Books")NexusDownloadV11LocalBookPreparation.schedule(c,1_000L)
        }
    }
    /** A preparation marker is only a scheduler hint. Ordinary publication
     * still performs all existing exact source/English certificate/remote
     * verification, using the same deterministic private assembly and
     * certified English staging. No marker grants publication authority. */
    private fun stagedBookGroup(c:Context,w:Work):File{
        val dir=File(safeRoot(c),digest(w.id+"\u0000"+w.edition)).canonicalFile
        return File(dir,digest(w.members.joinToString("\u0000"){it.id})).canonicalFile
    }
    private fun stagedBookBinding(w:Work,store:NexusDownloadV11Store):String?{
        val data=json(w.metadata)
        val digest=MessageDigest.getInstance("SHA-256")
        fun add(raw:String){val bytes=raw.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(8).putLong(bytes.size.toLong()).array());digest.update(bytes)}
        add(w.id);add(w.edition);add(w.identity);add(w.title)
        for(field in listOf("bookFormat","language","sourceLanguage","sourceEditionLanguageEvidence","englishSourceVariant","originalChapterCoverage"))
            add(data.opt(field)?.toString().orEmpty())
        val stages=store.stagedBookSources(w.id)
        for(m in w.members){
            val stage=stages[m.id]?:return null
            add(m.id);add(m.url);add(m.method);add(m.mime);add(m.name);add(m.relativePath);add(m.metadata)
            add(stage.sha256);add(stage.bytes.toString())
        }
        return digest.digest().joinToString(""){"%02x".format(it)}
    }
    private fun preparedHint(c:Context,w:Work,store:NexusDownloadV11Store):Boolean{
        val group=stagedBookGroup(c,w)
        val marker=File(group,".local-english-prepared.json")
        if(!marker.isFile&&!File(marker.path+".bak").isFile)return false
        return runCatching{
            val row=JSONObject(android.util.AtomicFile(marker).readFully().toString(Charsets.UTF_8))
            val output=File(row.getString("output")).canonicalFile
            val binding=stagedBookBinding(w,store)
            binding!=null&&row.optString("binding")==binding&&row.optString("schema")=="nexus.local-english-preparation/1"&&
                under(output,checkNotNull(group.parentFile))&&output.isFile&&row.optLong("bytes")==output.length()&&
                row.optString("sha256").matches(Regex("[0-9a-f]{64}"))
        }.getOrDefault(false)
    }
    /** Exact staged-source preparation, without provider, TeraBox, remote
     * placement, account recovery or publication calls. The existing
     * per-module physical permits and work lease prevent concurrent
     * assembly over a live online claim's private source files. */
    internal fun runLocalBookPreparation(c:Context,cancelled:AtomicBoolean):Boolean{
        val ticket=AppPower.ticket(c)
        val nextPower=AtomicLong(0);val powered=AtomicBoolean(true)
        val agentStop={
            val now=SystemClock.elapsedRealtime();val last=nextPower.get()
            if(now>=last&&nextPower.compareAndSet(last,now+500L))powered.set(AppPower.current(c,ticket))
            cancelled.get()||!powered.get()||Thread.currentThread().isInterrupted
        }
        val permit=permits("Books")
        NexusDownloadV11Store(c).use{store->
            val skip:(Work)->Boolean={w->preparedHint(c,w,store)}
            while(!agentStop()){
                if(!permit.tryAcquire(500L,TimeUnit.MILLISECONDS)){
                    if(!store.hasStagedBookPreparation(skip,includeReady=true))return false
                    continue
                }
                try{
                    val claim=store.claimStagedBookPreparation("Books:local-preparation:"+UUID.randomUUID(),LEASE_MS,skip)
                        ?:return store.hasStagedBookPreparation(skip)
                    val lost=AtomicBoolean(false)
                    val renewal=Executors.newSingleThreadScheduledExecutor()
                    val pulse=renewal.scheduleAtFixedRate({try{
                        if((claim.userTransfer==null&&!store.refreshClaimAuthority(claim))||!store.renew(claim,LEASE_MS))lost.set(true)
                    }catch(_:Exception){lost.set(true)}},30,30,TimeUnit.SECONDS)
                    val nextClaimCheck=AtomicLong(0L)
                    val stop={
                        val now=SystemClock.elapsedRealtime();val last=nextClaimCheck.get()
                        if(now>=last&&nextClaimCheck.compareAndSet(last,now+500L)&&
                            !runCatching{store.isCurrent(claim)}.getOrDefault(false))lost.set(true)
                        agentStop()||lost.get()
                    }
                    try{
                        NexusPublicationLock.withObjectLock(c.filesDir,"v11-work",digest(claim.work.id),stop){
                            check(store.isCurrent(claim)&&(claim.userTransfer!=null||store.refreshClaimAuthority(claim)))
                            prepareStagedBook(c,claim,store,stop);Unit
                        }
                        store.release(claim,0L,null)
                        changed(c)
                        // Request the ordinary network wake; it still
                        // requires actual connectivity and TeraBox authority.
                        kick(c,"Books")
                    }catch(e:Exception){
                        val delay=if(agentStop())0L else 60_000L
                        runCatching{store.release(claim,System.currentTimeMillis()+delay,safeReason(e.message))}
                        changed(c)
                    }finally{pulse.cancel(true);renewal.shutdownNow()}
                }finally{permit.release()}
            }
            return store.hasStagedBookPreparation(skip)
        }
    }
    private fun prepareStagedBook(c:Context,claim:NexusDownloadV11Store.Claim,store:NexusDownloadV11Store,stop:()->Boolean){
        val w=claim.work
        require(w.module=="Books"&&w.completeInventory&&!claim.referenceOnly&&!claim.controlOnly)
        if(claim.userTransfer!=null)require(store.userTransfer(w.id)?.let{
            it.nonce==claim.userTransfer&&store.userTransferState(it)==NexusDownloadV11Store.UserTransferState.READY
        }==true)
        NexusDownloadV11BookCoverage.requireCompleteComparison(w)
        val dir=workspace(c,w)
        val group=stagedBookGroup(c,w)
        require(under(group,dir)&&(group.isDirectory||group.mkdirs()||group.isDirectory))
        val files=linkedMapOf<String,File>();val hashes=linkedMapOf<File,String>()
        val stages=store.stagedBookSources(w.id)
        for(m in w.members){
            checkActive(stop)
            val stage=stages[m.id]?:throw IOException("An exact local book source is no longer retained")
            val file=File(stage.path).canonicalFile
            val known=store.knownOriginal(claim,m.id)
            if(!under(file,dir)||!file.isFile||file.length()!=stage.bytes||hash(file,stop)!=stage.sha256||
                known?.let{it.first!=stage.sha256||it.second!=stage.bytes}==true||
                m.sha256?.equals(stage.sha256,true)==false||m.bytes?.let{it!=stage.bytes}==true){
                store.clearStage(claim,m.id)
                throw IOException("Retained book original changed; ordinary acquisition must recover it")
            }
            check(!store.isRemovedOriginal(stage.sha256,stage.bytes))
            files[m.id]=file;hashes[file]=stage.sha256
        }
        val binding=stagedBookBinding(w,store)?:throw IOException("Exact staged book roster changed")
        val assemblyIdentity=digest(w.id+"\n"+w.edition+"\n"+w.members.joinToString("\n"){m->
            val file=files.getValue(m.id);m.id+":"+hashes.getValue(file)+":"+file.length()
        })
        val source=NexusDownloadV11Specialist.assembleBook(w,files,group,stop,emptyMap(),assemblyIdentity=assemblyIdentity,context=c).single()
        val canonical=source.copy(file=source.file.canonicalFile)
        require(canonical.module=="Books"&&under(canonical.file,dir)&&canonical.file.isFile&&canonical.memberIds.toSet()==files.keys)
        val sourceSha=hashes[canonical.file]?:hash(canonical.file,stop)
        val provenance=json(canonical.metadata)
        provenance.optJSONObject("archiveMembers")?.let{members->
            for((id,file) in files)members.optJSONObject(id)?.put("sha256",hashes.getValue(file))?.put("bytes",file.length())
        }
        val original=canonical.copy(metadata=provenance.toString())
        val language=NexusDownloadV11BookLanguage.assess(w,original,emptySet())
        provenance.put("sourceLanguageAssessment",language.provenance.put("sourcePackageSha256",sourceSha)
            .put("sourcePackageBytes",canonical.file.length()))
        val (prepared,sha)=NexusDownloadV11EnglishAdmission.prepare(c,original.copy(metadata=provenance.toString()),
            sourceSha,language.sourceHint,group,stop)
        checkActive(stop);check(store.isCurrent(claim)&&stagedBookBinding(w,store)==binding)
        require(under(prepared.file,dir)&&prepared.file.isFile&&prepared.file.length()>0)
        val marker=android.util.AtomicFile(File(group,".local-english-prepared.json"))
        val out=marker.startWrite()
        try{
            out.write(JSONObject().put("schema","nexus.local-english-preparation/1").put("binding",binding)
                .put("output",prepared.file.canonicalPath).put("bytes",prepared.file.length()).put("sha256",sha)
                .put("sourcePackageSha256",sourceSha).toString().toByteArray(Charsets.UTF_8))
            marker.finishWrite(out)
        }catch(t:Throwable){marker.failWrite(out);throw t}
    }
    private data class MemberIntake(val member:Member,val file:File?,val sha:String?,val reuse:NexusDownloadV11Store.Published?,
                                    val retained:NexusDownloadV11Specialist.RetainedBookPage?=null,
                                    val english:NexusDownloadV11Specialist.RetainedEnglishChapter?=null)
    private fun runClaimLeased(c:Context,claim:NexusDownloadV11Store.Claim,agentStop:()->Boolean,permits:Semaphore,first:NexusDownloadV11Concurrency.FirstTurns,
                               store:NexusDownloadV11Store,lost:AtomicBoolean,authority:()->Boolean){
        val w=claim.work
        val delivering=AtomicBoolean(false)
        val nextClaimCheck=AtomicLong(0L)
        val stop={
            val now=SystemClock.elapsedRealtime();val last=nextClaimCheck.get()
            if(now>=last&&nextClaimCheck.compareAndSet(last,now+500L)){
                if(!runCatching{store.isCurrent(claim)}.getOrDefault(false))lost.set(true)
            }
            agentStop()||lost.get()||Thread.currentThread().isInterrupted
        }
        try{
            checkActive(stop);check(store.isCurrent(claim))
            val a=adapter(claim.source);val dir=workspace(c,w)
            val completeAssembly=a.requiresCompleteAssembly(w)
            if(a===NexusDownloadV11Specialist&&w.module in setOf("Games","3D Assets"))NexusDownloadV11Specialist.validatePackageDeclarations(w)
            if(completeAssembly&&!w.completeInventory){store.release(claim,System.currentTimeMillis()+60_000L,"Waiting for complete source inventory");return}
            val missing=w.members.filter{store.memberReceipts(w.id,it.id).isEmpty()}
            // A whole book needs all source members. Independent originals
            // (including distinct torrent receiving groups) instead flow
            // through verify -> publish -> attach as they finish. A failed
            // book delivery cannot roll back a completed game or recording.
            val groups:List<List<Member>> = when{
                completeAssembly->listOf(w.members)
                a===NexusDownloadV11Torrents->missing.groupBy{it.destinationModule}.flatMap{(module,group)->
                    if(module=="Books")listOf(w.members.filter{it.destinationModule=="Books"})
                    else if(module in setOf("Games","3D Assets"))listOf(group) else group.map(::listOf)
                }
                a===NexusDownloadV11Specialist&&w.module in setOf("Games","3D Assets")->listOf(missing)
                else->missing.map(::listOf)
            }.filter{it.isNotEmpty()}
            val placementChecks=ConcurrentHashMap<String,java.util.concurrent.CompletableFuture<Unit>>()
            fun preflight(output:Output){
                val key=NexusDownloadV11Publication.preflightKey(w,output)
                val ours=java.util.concurrent.CompletableFuture<Unit>()
                val prior=placementChecks.putIfAbsent(key,ours)
                if(prior==null){
                    try{NexusDownloadV11Publication.preflight(c,w,output);ours.complete(Unit)}
                    catch(t:Throwable){ours.completeExceptionally(t);throw t}
                    return
                }
                // One bounded shared root observation per work/category.
                // Unrelated receiving routes still have independent lanes.
                while(true){
                    checkActive(stop)
                    try{prior.get(250L,TimeUnit.MILLISECONDS);return}
                    catch(_:java.util.concurrent.TimeoutException){}
                    catch(e:java.util.concurrent.ExecutionException){throw (e.cause?:e)}
                }
            }
            fun deliver(group:List<Member>,borrow:Boolean){
                checkActive(stop);check(store.isCurrent(claim))
                val groupDir=File(dir,digest(group.joinToString("\u0000"){it.id})).canonicalFile.also{check(it.isDirectory||it.mkdirs()||it.isDirectory)}
                val bookSeals=ConcurrentHashMap<String,BookSeal>()
                val retainedPages=linkedMapOf<String,NexusDownloadV11Specialist.RetainedBookPage>()
                val englishChapters=linkedMapOf<String,NexusDownloadV11Specialist.RetainedEnglishChapter>()
                // Proof of the receiving root is checked before fetching new
                // originals, not after accumulating undeliverable phone data.
                val routes=group.groupBy{it.destinationModule?:w.module}
                // Claim subsets must not turn a loose selection into a
                // complete title. Reopen the exact descriptor catalogue,
                // independently of unrelated audio/cosplay obligations.
                val torrentBook=if(a===NexusDownloadV11Torrents&&routes.containsKey("Books")){
                    val full=checkNotNull(store.work(w.id))
                    val selected=routes.getValue("Books")
                    require(full.completeInventory&&selected.map{it.id}.toSet()==full.members.filter{it.destinationModule=="Books"}.map{it.id}.toSet()){
                        "Select the whole intended book edition before delivery"
                    }
                    NexusDownloadV11Torrents.bookEdition(w,selected)
                }else null
                for((receiving,members) in routes){
                    val member=members.first()
                    val format=json((torrentBook?:w).metadata).optString("bookFormat")
                    val mime=if(receiving=="Books"&&format=="illustrated")"application/zip" else if(receiving=="Books"&&format=="written")"application/epub+zip" else member.mime
                    val name=if(mime=="application/zip"&&receiving=="Books")"package.zip" else member.name
                    val placeholder=Output(File(groupDir,"unmaterialized"),name,mime,receiving,members.map{it.id},name)
                    preflight(placeholder)
                }
                val published=mutableListOf<NexusDownloadV11Store.Published>()
                val files=linkedMapOf<String,File>();val hashes=linkedMapOf<File,String>()
                val acquired=NexusDownloadV11Concurrency.withSpareLane(group,permits,borrow&&first.secondaryAllowed(claim.work.module)&&a!==NexusDownloadV11Torrents,stop){m->
                    checkActive(stop)
                    val output=Output(File(dir,"unmaterialized"),m.name,m.mime,m.destinationModule?:w.module,listOf(m.id),m.relativePath)
                    fun assembled(hash:String,bytes:Long):NexusDownloadV11Store.Published?{
                        if((m.destinationModule?:w.module)!="Hentai"||!m.mime.startsWith("video/")||
                            claim.referenceOnly||claim.controlOnly)return null
                        val account=com.openlocal.office.core.FgPermanentStorage.current(c)?.browser?:return null
                        val previous=store.assembledEpisode(account,hash,bytes,m.id)?:return null
                        return previous.takeIf{publish().verify(c,it.receipt,stop)}
                    }
                    val incorporated=store.knownOriginal(claim,m.id)?.let{assembled(it.first,it.second)}
                    if(incorporated!=null){
                        val source=checkNotNull(store.knownOriginal(claim,m.id))
                        store.observeOriginal(claim,m.id,source.first,source.second)
                        return@withSpareLane MemberIntake(m,null,null,incorporated)
                    }
                    val resource=NexusDownloadV11SharedResource.proof(w,m)?.let{proof->
                        val account=com.openlocal.office.core.FgPermanentStorage.current(c)?.browser
                        if(account==null)null else NexusDownloadV11SharedResource.candidates(store,account,proof)
                            .firstOrNull{publish().verify(c,it.receipt,stop)}
                    }
                    if(resource!=null){
                        store.observeOriginal(claim,m.id,resource.receipt.sha256,resource.receipt.bytes)
                        return@withSpareLane MemberIntake(m,null,null,NexusDownloadV11SharedResource.attach(w,m,resource))
                    }
                    val candidates=if(directReusable(w,m,a)){
                        val shared=store.knownOriginal(claim,m.id)?.let{store.lookupReceipts(it.first,it.second)}.orEmpty()
                        (shared+NexusDownloadV11LegacyOwnership.candidates(c,m)).distinct()
                    }else emptyList()
                    val currentOwner=com.openlocal.office.core.FgPermanentStorage.current(c)?.browser
                    val candidate=candidates.firstOrNull{r->r.account==currentOwner&&publish().canReuse(c,w,output,r)&&publish().verify(c,r,stop)}
                    if(candidate!=null){
                        store.observeOriginal(claim,m.id,candidate.sha256,candidate.bytes)
                        MemberIntake(m,null,null,NexusDownloadV11Store.Published(listOf(m.id),candidate))
                    }else{
                        val prior=if(completeAssembly&&w.module=="Books")bookInput(claim,m,store)else null
                        val derived=if(!json(w.metadata).optJSONObject("originalChapterCoverage")
                            .let{it?.optBoolean("archiveComparisonRequired")==true}&&prior!=null&&m.name.endsWith(".epub",true)&&
                            prior.metadata.optString("kind") in setOf("english-whole-archive-v1","english-chapter-epub-v1")){
                            val archive=bookArchive(c,prior,groupDir,bookSeals,{stop()||!stagingSpace(c)})
                            val target=File(groupDir,digest(m.id)+".retained-english.epub")
                            NexusDownloadV11Specialist.restoreEnglishChapter(archive,prior.metadata,target,{stop()||!stagingSpace(c)})
                        }else null
                        if(derived!=null)return@withSpareLane MemberIntake(m,derived.file,hash(derived.file,stop),null,english=derived)
                        val leaf=prior?.let{input->
                            if(input.metadata.optString("kind").isNotBlank())null else {
                                val archive=bookArchive(c,input,groupDir,bookSeals,{stop()||!stagingSpace(c)})
                                NexusDownloadV11Specialist.retainedPage(w,m,archive,input.metadata)
                            }
                        }
                        if(leaf!=null) MemberIntake(m,null,null,null,leaf)
                        else{
                            val (file,sha)=staged(c,claim,m,groupDir,store,a,bookSeals,stop)
                            val incorporatedAfterRead=assembled(sha,file.length())
                            if(incorporatedAfterRead!=null)MemberIntake(m,null,null,incorporatedAfterRead)
                            else MemberIntake(m,file,sha,null)
                        }
                    }
                }
                for(member in acquired){
                    member.reuse?.let(published::add)
                    member.retained?.let{retainedPages[member.member.id]=it}
                    member.english?.let{englishChapters[member.member.id]=it}
                    member.file?.let{file->files[member.member.id]=file;hashes[file.canonicalFile]=checkNotNull(member.sha)}
                }
                val disposable=mutableListOf<File>()
                if(files.isNotEmpty()||retainedPages.isNotEmpty()){
                    val processing=if(completeAssembly||a===NexusDownloadV11Specialist&&w.module in setOf("Games","3D Assets"))w
                        else w.copy(members=group.filter{files.containsKey(it.id)})
                    val outputs=if(completeAssembly&&w.module=="Books"){
                        val identity=digest(w.id+"\n"+w.edition+"\n"+w.members.joinToString("\n"){member->
                            val f=files[member.id]
                            val retained=retainedPages[member.id]
                            member.id+":"+(if(f!=null)checkNotNull(hashes[f.canonicalFile])+":"+f.length()
                                else checkNotNull(retained).sha256+":"+retained.bytes)
                        })
                        NexusDownloadV11Specialist.assembleBook(w,files,groupDir,stop,retainedPages,identity,context=c)
                    }else a.outputs(c,claim.source,processing,files,groupDir,stop)
                    check(outputs.isNotEmpty()&&outputs.flatMap{it.memberIds}.toSet()==files.keys+retainedPages.keys){"Output roster does not account for every acquired member"}
                    val deliveries=NexusDownloadV11Concurrency.withSpareLane(outputs,permits,borrow&&first.secondaryAllowed(claim.work.module),stop){raw->
                        val canonical=raw.copy(file=raw.file.canonicalFile)
                        checkActive(stop);check(store.isCurrent(claim));require(under(canonical.file,dir)&&canonical.file.isFile){"Output is outside the private workspace"}
                        val retainedHash=hashes[canonical.file.canonicalFile]
                        if(retainedHash==null)verifyFormat(canonical.file,canonical.mime,stop)
                        val sourceSha=retainedHash?:hash(canonical.file,stop)
                        val provenance=json(canonical.metadata)
                        provenance.optJSONObject("archiveMembers")?.let{members->
                            for((id,file) in files){members.optJSONObject(id)?.let{entry->
                                entry.put("sha256",checkNotNull(hashes[file.canonicalFile])).put("bytes",file.length())
                                englishChapters[id]?.let{derived->
                                    require(file.canonicalFile==derived.file.canonicalFile)
                                    entry.put("englishDerived",true).put("sourceSha256",derived.sourceSha256)
                                        .put("sourceBytes",derived.sourceBytes)
                                        .put("kind",if(entry.optString("kind")=="whole-archive-v1")"english-whole-archive-v1" else "english-chapter-epub-v1")
                                }
                            }}
                        }
                        // Apply receiving-module rules even when Torrents or
                        // a custom mixed work supplied source bytes. Never
                        // conflate one known member with unknown/mixed spans.
                        val (prepared,sha)=if(canonical.module=="Books"){
                            val original=canonical.copy(metadata=provenance.toString())
                            val assessed=NexusDownloadV11BookLanguage.assess(torrentBook?:w,original,englishChapters.keys+retainedPages.keys)
                            provenance.put("sourceLanguageAssessment",assessed.provenance.put("sourcePackageSha256",sourceSha).put("sourcePackageBytes",canonical.file.length()))
                            NexusDownloadV11EnglishAdmission.prepare(c,original.copy(metadata=provenance.toString()),sourceSha,assessed.sourceHint,groupDir,stop)
                        }else canonical.copy(metadata=provenance.toString()) to sourceSha
                        val output=if(w.module=="Books")NexusDownloadV11BookReplacement.prepare(c,store,w,prepared,files,
                            hashes+mapOf(prepared.file.canonicalFile to sha),groupDir,stop,retainedPages,englishChapters)
                            else NexusDownloadV11MediaReplacement.prepare(c,store,w,prepared,sha,groupDir,stop)
                        check(!store.isRemovedOriginal(sha,output.file.length())){"This exact output was deliberately removed"}
                        if(claim.referenceOnly){
                            val expected=w.members.single()
                            require(output.memberIds==listOf(expected.id)&&output.file==canonical.file&&
                                sha.equals(expected.sha256,true)&&output.file.length()==expected.bytes){"Current project requires the exact original bytes, not a derivative"}
                        }
                        val receipt=try{deliverExact(c,store,claim,w,output,sha,stop,authority)}
                        catch(e:Exception){if(e !is SharedContentPending&&e !is InterruptedException)delivering.set(true);throw e}
                        check(receipt.sha256.equals(sha,true)&&receipt.bytes==output.file.length()){"Published original does not match verified output"}
                        checkActive(stop);check(store.isCurrent(claim))
                        val metadata=json(output.metadata)
                        metadata.optJSONObject("verifiedResource")?.put("sha256",receipt.sha256)?.put("bytes",receipt.bytes)
                        NexusDownloadV11Store.Published(output.memberIds,receipt,metadata.toString())
                    }
                    published.addAll(deliveries);disposable+=outputs.map{it.file}
                }
                checkActive(stop);check(store.isCurrent(claim))
                // Attach a complete expanded member's output roster atomically;
                // separate delivery obligations do not share a commit barrier.
                if(published.isNotEmpty()){
                    store.recordOutputs(claim,published)
                    if(w.module=="Books")runCatching{NexusDownloadV11BookReplacement.complete(c,store,w,published,stop)}
                    else runCatching{NexusDownloadV11MediaReplacement.complete(c,store,w,published,stop)}
                }
                check(group.all{store.memberReceipts(w.id,it.id).isNotEmpty()}){"Required originals remain unresolved"}
                if(!completeAssembly){
                    for(member in group)store.clearStage(claim,member.id)
                    for(file in (files.values+disposable).distinct())if(under(file,dir))file.delete()
                    // This exact group is committed; no unrelated torrent
                    // member or deferred group can need its private English
                    // conversion/output sidecars now.
                    if(under(groupDir,dir))groupDir.deleteRecursively()
                }
                changed(c)
            }
            val outcomes=if(groups.size==1)listOf(runCatching{deliver(groups.single(),true)})
                else NexusDownloadV11Concurrency.withSpareLane(groups,permits,first.secondaryAllowed(claim.work.module),stop){group->
                    if(System.currentTimeMillis()<commonDeliveryHold.get())Result.failure(IllegalStateException("The shared Library destination is temporarily unavailable"))
                    else runCatching{deliver(group,false)}
                }
            outcomes.firstOrNull{it.isFailure}?.getOrThrow()
            checkActive(stop);check(store.isCurrent(claim))
            check(w.members.all{store.memberReceipts(w.id,it.id).isNotEmpty()}){"Required originals remain unresolved"}
            for(m in w.members)store.clearStage(claim,m.id)
            // Remove disposable data while this exact claim still owns the
            // workspace; a newer claimant must not lose its inputs.
            check(store.isCurrent(claim));dir.deleteRecursively()
            val full=store.finish(claim)
            if(full&&w.module=="Books"&&!claim.referenceOnly&&!claim.controlOnly){
                val relatedSearchId="related-discovery:"+digest(w.identity+"\u0000"+w.edition)
                store.putDerivedBookObjectiveIfAbsent(NexusDownloadV11Store.Objective(relatedSearchId,"Books",w.title,emptyList(),
                    "past+future","related-discovery",JSONObject().put("relatedOrigin",w.id).toString()))
                for(target in NexusDownloadV11Specialist.relatedTargets(w)){
                    val id="related:"+digest(w.identity+"\u0000"+target.module+"\u0000"+target.relation+"\u0000"+target.address)
                    if(store.objectives(target.module).none{it.id==id}){
                        store.putObjective(NexusDownloadV11Store.Objective(id,target.module,target.title,
                            emptyList(),"past+future",when(target.module){"Books"->"maintain";"Games"->"recommend";else->"related"},
                            JSONObject().put("relatedOrigin",w.id).put("relatedAddress",target.address).put("relation",target.relation).toString()))
                        kick(c,target.module)
                    }
                }
            }
            if(full&&w.module=="Artworks"&&!claim.referenceOnly&&!claim.controlOnly){
                if(runCatching{NexusDownloadV11Artworks.afterOwned(c,claim.source,w,agentStop)}.getOrDefault(false))
                    store.markCompletedMarker(claim.source.id,w.id)
            }
            if(a===NexusDownloadV11Torrents){
                if(full)NexusDownloadV11Torrents.cleanup(c,w)else NexusDownloadV11Torrents.cleanupPayload(c,w)
            }
            changed(c)
        }catch(e:Exception){
            // Keep every verified staged file and the publication journal. A
            // genuine provider hold cannot change another module's progress.
            val delay=when(e){is InterruptedException->0L;is SharedContentPending->5_000L;else->60_000L}
            val reason=if(delivering.get())com.azrael.pixivdumpsync.NexusPublicationIssue.storable(e.message.orEmpty()) else safeReason(e.message)
            val owner=com.openlocal.office.core.FgPermanentStorage.current(c)
            // A mapping or object-specific verification failure cannot stop
            // unrelated transfers. Only actual account/space failure has a
            // common effect; preserve resumable bytes until it recovers.
            if(delivering.get()&&e !is InterruptedException&&(owner==null||owner.paused||owner.expired||
                reason?.contains("storage limit",true)==true)){
                val until=System.currentTimeMillis()+delay
                commonDeliveryHold.set(until)
                owner?.browser?.let{account->runCatching{store.rememberDeliveryHold(account,until,reason?:"Permanent Library unavailable")}}
            }
            runCatching{store.release(claim,System.currentTimeMillis()+delay,reason)}
            android.util.Log.w("NexusDownload","${w.module} work deferred: ${w.id.take(12)}: ${e.javaClass.simpleName}")
            changed(c)
        }
    }
    private fun changed(c:Context)=runCatching{c.contentResolver.notifyChange(Uri.parse("content://${c.packageName}.download-events/revision11"),null)}

    /** Each agent keeps independent producer/consumer execution. The only
     * shared wake outcome is when the OS can release this background slot. */
    private fun runModule(c:Context,module:String,overallStop:()->Boolean,first:NexusDownloadV11Concurrency.FirstTurns):Boolean{
        val cancelled=AtomicBoolean(false);if(current.putIfAbsent(module,cancelled)!=null){first.attempted(module);return false}
        val stop={overallStop()||cancelled.get()||Thread.currentThread().isInterrupted}
        val progress=AtomicBoolean(false);val activity=NexusDownloadV11Concurrency.AgentActivity()
        runningActivity[module]=activity
        val permits=permits(module)
        val recoveryTurns=NexusDownloadV11Concurrency.RecoveryTurns()
        try{
            NexusDownloadV11Concurrency.runAgent(module,discover={
                try{
                    while(!stop()&&activity.busy(0)){
                        val revision=activity.discoveryRevision()
                        catalogue(c,module,stop,progress,activity::signalWork)
                        // A long download in either lane must not suspend
                        // further release discovery or backfill in this module.
                        if(!activity.idle(0,revision))continue
                        if(!activity.awaitDiscovery(nextModuleWakeDelay(c,module,false),revision,stop))break
                    }
                }finally{activity.finish(0)}
            },lane={number->
                val worker="$module:$number:${UUID.randomUUID()}"
                // Recovery does full original readback and is therefore byte
                // work, not a catalogue request. Alternate it with ordinary
                // claims using the same two physical permits. Neither a
                // slow recovery nor a slow catalogue monopolizes a module.
                var preferRecovery=true
                fun recoverNext(account:String):Boolean{
                    val candidates=NexusDownloadV11Store(c).use{it.pendingContentElections(module,account=account)}
                    val election=recoveryTurns.next(candidates,revision={it.updated}){contentIdentity(it.account,it.sha256,it.bytes)}
                        ?:return false
                    if(number==1)first.attempted(module)
                    if(recoverPublication(c,election,stop)){progress.set(true);changed(c)}
                    return true
                }
                try{
                    if(number==2)first.awaitSecondary(module,stop)
                    while(!stop()&&activity.busy(number)){
                        val revision=activity.workRevision()
                        val owner=com.openlocal.office.core.FgPermanentStorage.current(c)
                        // Read-only recovery can reconcile existing files even
                        // during a storage-limit hold on new publication.
                        // It still requires the same valid permanent account.
                        if(owner==null||owner.paused||owner.expired)break
                        if(!permits.tryAcquire(500L,TimeUnit.MILLISECONDS))continue
                        val worked=try{
                            val writeHeld=System.currentTimeMillis()<commonDeliveryHold.get()
                            if((preferRecovery||writeHeld)&&recoverNext(owner.browser)){
                                preferRecovery=false;true
                            }else{
                                val claim=if(writeHeld)null else NexusDownloadV11Store(c).use{it.claim(module,worker,LEASE_MS)}
                                if(number==1)first.attempted(module)
                                if(claim!=null){
                                    preferRecovery=true;progress.set(true);runClaim(c,claim,stop,permits,first);true
                                }else if(!preferRecovery&&!writeHeld&&recoverNext(owner.browser)){
                                    preferRecovery=false;true
                                }else false
                            }
                        }finally{permits.release()}
                        if(worked){activity.signalWork();continue}
                        if(System.currentTimeMillis()<commonDeliveryHold.get())break
                        // Keep this lane available during discovery and long
                        // claims. The atomic rendezvous parks the whole agent
                        // only when both byte paths AND discovery are idle.
                        if(!activity.idle(number,revision))continue
                        // Catalogue commits and explicit acquisition wake it
                        // immediately. A bounded fallback also notices claims
                        // becoming eligible after their durable retry time.
                        if(!activity.awaitWork(2_000L,revision,stop))break
                    }
                }finally{activity.finish(number);if(number==1)first.attempted(module)}
            })
            if(module=="Artworks"&&!stop())NexusDownloadV11Store(c).use{store->
                for(work in store.completeArtworkMarkers(32)){
                    checkActive(stop);val source=store.source(work.sourceId,module)?:continue
                    if(runCatching{NexusDownloadV11Artworks.afterOwned(c,source,work,stop)}.getOrDefault(false))store.markCompletedMarker(source.id,work.id)
                }
            }
        }finally{cancelled.set(true);runningActivity.remove(module,activity);current.remove(module,cancelled);first.attempted(module)}
        return progress.get()
    }
    /** A user-initiated job transfers only its durably reserved exact
     * selected members. It never runs catalogue/discretionary work. */
    internal fun runUserTransfer(c:Context,request:NexusDownloadV11Store.UserTransfer,cancelled:AtomicBoolean):Boolean{
        val ticket=AppPower.ticket(c)
        val nextPower=AtomicLong(0);val powered=AtomicBoolean(true)
        val stop={
            val now=SystemClock.elapsedRealtime();val last=nextPower.get()
            if(now>=last&&nextPower.compareAndSet(last,now+500L))powered.set(AppPower.current(c,ticket))
            cancelled.get()||!powered.get()||Thread.currentThread().isInterrupted
        }
        val permits=permits(request.module)
        val first=NexusDownloadV11Concurrency.FirstTurns(listOf(request.module)).also{it.attempted(request.module)}
        // Waiting for a module permit is interruptible; another module's
        // current acquisition never enters this condition.
        while(!stop()){
            val state=NexusDownloadV11Store(c).use{it.userTransferState(request)}
            when(state){
                NexusDownloadV11Store.UserTransferState.COMPLETE->{NexusDownloadV11Store(c).use{it.completeUserTransfer(request)};return false}
                NexusDownloadV11Store.UserTransferState.HELD->{NexusDownloadV11Store(c).use{it.holdUserTransfer(request)};return false}
                else->Unit
            }
            val owner=com.openlocal.office.core.FgPermanentStorage.current(c)
            if(owner==null||owner.paused||owner.expired||owner.browser!=request.account)return true
            val hold=NexusDownloadV11Store(c).use{it.deliveryHold(owner.browser)?.until?:0L}
            if(hold>System.currentTimeMillis())return true
            if(!permits.tryAcquire(500L,TimeUnit.MILLISECONDS))continue
            try{
                val claim=NexusDownloadV11Store(c).use{it.claimUserTransfer(request,LEASE_MS)}
                if(claim!=null){
                    runClaim(c,claim,stop,permits,first)
                    val remaining=NexusDownloadV11Store(c).use{it.userTransferState(request)}
                    if(remaining==NexusDownloadV11Store.UserTransferState.COMPLETE){NexusDownloadV11Store(c).use{it.completeUserTransfer(request)};return false}
                    if(remaining==NexusDownloadV11Store.UserTransferState.HELD){NexusDownloadV11Store(c).use{it.holdUserTransfer(request)};return false}
                    return true
                }
                // Existing ordinary claim may have been running before the
                // explicit reservation. It cannot be transferred mid-socket;
                // its exact progress is retained and the next claim is UIDT.
                return true
            }finally{permits.release()}
        }
        return true
    }
    internal fun runAgents(c:Context,cancelled:AtomicBoolean):Boolean{
        NexusDownloadV11Migration.prepareAgents(c)
        NexusDownloadV11Migration.repairSearchWatchAuthority(c)
        NexusDownloadV11UserTransfers.reconcilePlatform(c)
        // JobScheduler owns the physical lifetime. A private seven-minute
        // timer used to cancel even productive non-resumable originals and
        // publication, and idle unrelated modules while a long claim drained.
        // Each module already parks exhausted/delayed work and only the real
        // OS stop, power/owner cancellation, or lost claim interrupts bytes.
        val ticket=AppPower.ticket(c)
        val nextPower=AtomicLong(0);val powered=AtomicBoolean(true)
        val stop={
            val now=SystemClock.elapsedRealtime();val last=nextPower.get()
            if(now>=last&&nextPower.compareAndSet(last,now+500L))powered.set(AppPower.current(c,ticket))
            cancelled.get()||!powered.get()||Thread.currentThread().isInterrupted
        }
        NexusDownloadV11Store(c).use{db->
            val owner=com.openlocal.office.core.FgPermanentStorage.current(c)?.browser
            commonDeliveryHold.set(owner?.let{db.deliveryHold(it)?.until}?:0L)
        }
        val admission=currentWakeAdmission()
        return try{NexusDownloadV11Concurrency.runAdmittedModules(admission,
            modules={NexusDownloadV11Store(c).use{it.modules()}},enabled={true},stop=stop,
            cancel={cancelled.set(true)},onFailure={module,e->
                if(e is java.util.concurrent.RejectedExecutionException||e is OutOfMemoryError)nudge.set(true)
                android.util.Log.w("NexusDownload","Independent $module agent deferred: "+e.javaClass.simpleName)
            },rearmAfter={module,progress->
                nextModuleWakeDelay(c,module,progress)
            }
        ){module,first->runModule(c,module,stop,first)}}
        finally{cancelled.set(true)}
    }
}

/** A durable Android wake, not a global byte queue. Every module is started
 * concurrently by the runtime, and its own lanes continue until interruption. */
class NexusDownloadV11WakeJob:JobService(){
    private val active=ConcurrentHashMap<JobParameters,AtomicBoolean>()
    override fun onStartJob(params:JobParameters):Boolean{
        if(!NexusDownloadV11Runtime.beginWake())return false
        val stop=AtomicBoolean(false);active[params]=stop
        Thread({
            var progress=false
            try{progress=NexusDownloadV11Runtime.runAgents(applicationContext,stop)}
            catch(e:Exception){android.util.Log.w("NexusDownload","Agent wake deferred",e)}
            finally{
                val nudged=NexusDownloadV11Runtime.endWake()
                if(active.remove(params,stop)){
                    jobFinished(params,false)
                    // Do not immediately rescan recommendation feeds after a
                    // transfer; each agent has its own retained poll positions.
                    runCatching{NexusDownloadV11Runtime.schedule(applicationContext,NexusDownloadV11Runtime.nextWakeDelay(applicationContext,progress,nudged))}
                }else runCatching{NexusDownloadV11Runtime.schedule(applicationContext,30_000L)}
            }
        },"nexus-download-v11-wake").apply{isDaemon=true;start()}
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{active.remove(params)?.set(true);NexusDownloadV11Runtime.signalWakeStop();return true}
}
