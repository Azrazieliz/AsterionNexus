package com.asterion.nexus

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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipFile

private typealias Source = NexusDownloadV11Contract.Source
private typealias Work = NexusDownloadV11Contract.Work
private typealias Member = NexusDownloadV11Contract.Member
private typealias Page = NexusDownloadV11Contract.Page
private typealias Output = NexusDownloadV11Contract.Output
private typealias Scope = NexusDownloadV11Contract.Scope
private typealias Adapter = NexusDownloadV11Contract.Adapter
private typealias Receipt = NexusDownloadV11Contract.Receipt

/** One ordinary acquisition implementation. The Android wake starts independent
 * module agents; it does not dispatch work. Each agent owns its own two byte
 * lanes, catalogue activity, continuation and retries. No network operation is
 * performed under the catalogue's short SQL transactions or a global mutex. */
internal object NexusDownloadV11Runtime {
    private const val WAKE_ID=61271
    private const val LEASE_MS=120_000L
    private const val RELEASE_POLL_MS=15*60_000L
    private val current=ConcurrentHashMap<String,AtomicBoolean>()
    private val reservations=ConcurrentHashMap<String,Long>()
    private val wakeRunning=AtomicBoolean(false)
    private val nudge=AtomicBoolean(false)
    private val deliveryHold=ConcurrentHashMap<String,Long>()
    private fun prefs(c:Context)=c.getSharedPreferences("nexus_download_revision11",Context.MODE_PRIVATE)
    private fun digest(raw:String)=MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
    private fun json(raw:String)=runCatching{JSONObject(raw)}.getOrDefault(JSONObject())
    private fun checkActive(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException("Download interrupted; verified progress retained")}
    private fun safeRoot(c:Context)=File(c.noBackupFilesDir,"nexus-download-work").also{check(it.isDirectory||it.mkdirs()||it.isDirectory)}
    private fun workspace(c:Context,w:Work)=File(safeRoot(c),digest(w.id+"\u0000"+w.edition)).also{check(it.isDirectory||it.mkdirs()||it.isDirectory)}
    private fun under(file:File,root:File)=file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())
    private fun adapter(source:Source):Adapter=listOf(NexusDownloadV11Artworks,NexusDownloadV11Torrents,NexusDownloadV11Specialist,NexusDownloadV11Web)
        .firstOrNull{it.supports(source)}?:error("No usable acquisition method for ${source.title}")
    private fun publish()=NexusDownloadV11Publication

    fun paused(c:Context,module:String)=prefs(c).getBoolean("paused:"+module,false)
    fun pause(c:Context,module:String,paused:Boolean){
        check(prefs(c).edit().putBoolean("paused:"+module,paused).commit())
        if(paused)current[module]?.set(true) else kick(c)
    }
    fun kick(context:Context){
        if(wakeRunning.get()){nudge.set(true);return}
        schedule(context,0L)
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
    internal fun beginWake():Boolean=wakeRunning.compareAndSet(false,true)
    internal fun endWake():Boolean{wakeRunning.set(false);return nudge.getAndSet(false)}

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
    fun register(context:Context,url:String,module:String?,title:String?=null):Source{
        val c=context.applicationContext;val canonical=site(url);val m=module?:detectModule(url)?:error("Choose the receiving module")
        val source=NexusDownloadV11Store(c).use{store->
            require(m in store.modules()){"Choose an existing module or create a custom module"}
            val id=digest("site\u0000$m\u0000$canonical")
            val previous=store.sources(m).firstOrNull{runCatching{site(it.url)==canonical}.getOrDefault(false)}
                ?:store.source(id,m)
            previous?.copy(enabled=true)?:Source(id,canonical,title?.takeIf{it.isNotBlank()}?:URI(canonical).host,m,method(url,m),
                JSONObject().put("websiteIdentity",canonical).put("entryUrl",url).toString())
        }
        NexusDownloadV11Store(c).use{it.putSource(source)};kick(c);return source
    }
    private fun transient(url:String,module:String,title:String):Source=Source(digest("work-source\u0000$module\u0000$url"),url,title,module,
        method(url,module),JSONObject().put("transient",true).put("workUrl",url).toString(),false)

    /** Search observes catalogue/source pages; it never creates an ongoing
     * objective or subscribes to an unfamiliar site. Public Search is routed
     * separately from private Library search. */
    fun search(context:Context,module:String?,sourceId:String?,query:String,stop:()->Boolean):List<Work>{
        val c=context.applicationContext;val term=query.trim();require(term.isNotBlank())
        checkActive(stop)
        val results=linkedMapOf<String,Work>()
        NexusDownloadV11Store(c).use{store->
            store.works(module,sourceId,term,100,0).forEach{results[it.id]=it}
            val sources=store.sources(module).filter{it.enabled&&(sourceId==null||it.id==sourceId)}
            val pool=Executors.newFixedThreadPool(maxOf(1,minOf(sources.size,6)))
            val futures=sources.map{s->pool.submit<List<Work>>{
                checkActive(stop)
                NexusDownloadV11Store(c).use{db->
                    val position=db.position(s.id,s.module,Scope.SEARCH,term)
                    if(position.complete)return@use emptyList()
                    val page=adapter(s).discover(c,s,Scope.SEARCH,position.cursor,term,stop)
                    checkActive(stop);db.recordPage(s,Scope.SEARCH,term,page,position.generation);page.works
                }
            }}
            try{for(f in futures){checkActive(stop);runCatching{f.get()}.getOrDefault(emptyList()).forEach{results[it.id]=it}}}
            finally{futures.forEach{if(!it.isDone)it.cancel(true)};pool.shutdownNow()}
            if(sourceId==null){
                val searchSource=transient("https://www.bing.com/",module?:"Unassigned","Public web search")
                val prior=store.position(searchSource.id,searchSource.module,Scope.SEARCH,term)
                if(!prior.complete){
                    val state=prior.cursor?.split(':',limit=2)
                    val page=KeywordSources.generalWeb(c,term,state?.getOrNull(1)?.toLongOrNull()?:1L,state?.firstOrNull()?:"bing")
                    for(hit in page.hits){
                        checkActive(stop)
                        // Opaque index redirect links are browser actions, never originals.
                        if(KeywordSources.generalPublisherUrl(hit.url)==null)continue
                        val m=module?:detectModule(hit.url)?:"Unassigned"
                        val src=transient(hit.url,m,hit.title)
                        val work=Work(digest("search\u0000${src.id}"),src.id,m,hit.title,SearchRanking.canonicalKey(hit.url),"discovery",emptyList(),false,
                            JSONObject().put("workUrl",hit.url).put("description",hit.description).put("preview",hit.thumbnail).put("searchCandidate",true).toString())
                        store.recordPage(src,Scope.SEARCH,term,Page(listOf(work),null,true));results[work.id]=work
                    }
                    checkActive(stop)
                    store.recordPage(searchSource,Scope.SEARCH,term,Page(emptyList(),page.nextFirst?.let{"${page.provider}:$it"},!page.incomplete&&page.nextFirst==null),prior.generation)
                }
            }
        }
        return results.values.distinctBy{it.identity to it.edition}
    }
    fun acquire(context:Context,url:String,module:String,title:String?=null,stop:()->Boolean):List<Work> =
        acquireExact(context,url,module,title,null,stop)
    private fun acquireExact(context:Context,url:String,module:String,title:String?,legacy:JSONObject?,stop:()->Boolean):List<Work>{
        require(SearchRanking.validUrl(url)){"Enter a specific original or work URL"};val c=context.applicationContext
        checkActive(stop)
        val raw=transient(url,module,title?:URI(url).host.orEmpty())
        val s=if(legacy==null)raw else raw.copy(id=digest(raw.id+legacy.optString("legacyRequest")),metadata=json(raw.metadata)
            .put("bookFormat",legacy.optString("bookFormat")).toString())
        val observed=adapter(s).discover(c,s,Scope.SEARCH,null,url,stop)
        val page=if(legacy==null)observed else observed.copy(works=observed.works.map{w->w.copy(metadata=json(w.metadata)
            .put("legacyDestination",legacy.optString("legacyDestination")).put("uploadScope",legacy.optString("uploadScope"))
            .put("destinationCategory",legacy.optString("legacyCategory")).put("destinationFolder",legacy.optString("legacyDestination")).toString())})
        val candidates=page.works.filter{it.members.isNotEmpty()}
        val exact=candidates.filter{json(it.metadata).optString("workUrl")==url||SearchRanking.canonicalKey(it.identity)==SearchRanking.canonicalKey(url)||
            it.members.any{m->SearchRanking.canonicalKey(m.url)==SearchRanking.canonicalKey(url)}}
        val chosen=when{exact.size==1->exact;exact.isEmpty()&&candidates.size==1->candidates;else->emptyList()}
        NexusDownloadV11Store(c).use{store->
            store.recordPage(s,Scope.SEARCH,url,page)
            for(w in chosen)store.select(w.id)
        }
        if(chosen.isNotEmpty())kick(c)
        return if(chosen.isNotEmpty())chosen else candidates
    }
    fun select(context:Context,work:Work,stop:()->Boolean):List<Work>{
        val c=context.applicationContext;checkActive(stop)
        require(work.module!="Unassigned"){"Choose a destination module"}
        if(work.members.isEmpty()||json(work.metadata).optBoolean("searchCandidate"))
            return acquire(c,json(work.metadata).optString("workUrl",work.identity),work.module,work.title,stop)
        NexusDownloadV11Store(c).use{it.select(work.id)};kick(c);return listOf(work)
    }
    fun selectMembers(context:Context,work:Work,memberIds:List<String>,stop:()->Boolean):List<Work>{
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
                chosen
            }
            exact.copy(members=members).also{store.putWork(it);store.select(it.id,memberIds)}
        };kick(c);return listOf(updated)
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
        kick(context);return page.works
    }

    /** Only persisted explicit ratings supply this preference evidence. No
     * downloaded, bookmarked or predicted content is added as supervision. */
    private data class Taste(val prefer:List<String>,val avoid:List<String>)
    private fun taste(c:Context):Taste{
        val p=c.getSharedPreferences("asterion_personal_topics_v1",Context.MODE_PRIVATE)
        fun read(key:String)=runCatching{val a=JSONArray(p.getString(key,"[]"));List(a.length()){a.getString(it)}}.getOrDefault(emptyList())
        return Taste(read("prefer"),read("avoid"))
    }
    private fun tasteWork(w:Work,taste:Taste):Work{
        val data=json(w.metadata)
        val tags=data.optJSONArray("tags")?.let{a->List(a.length()){a.optString(it)}}.orEmpty()
        val text=(listOf(w.title,data.optString("creator"),data.optString("series"))+tags).joinToString(" ").lowercase()
        fun match(t:String)=t.isNotBlank()&&Regex("(?<![\\p{L}\\p{N}])"+Regex.escape(t.lowercase())+"(?![\\p{L}\\p{N}])").containsMatchIn(text)
        val yes=taste.prefer.filter(::match);val no=taste.avoid.filter(::match)
        if(yes.isEmpty()&&no.isEmpty())return w
        // An interpretable decision from known associations, not a fabricated
        // personal rating. Followed artists carry additional weight in Audio.
        val eligible=yes.size+(if(w.followed&&w.module=="Audio")1 else 0)>no.size
        data.put("preferenceEligible",eligible).put("preferenceMatched",JSONArray(yes)).put("preferenceAvoided",JSONArray(no))
        return w.copy(metadata=data.toString())
    }
    private fun mentions(work:Work,terms:List<String>):Boolean{
        val meta=json(work.metadata)
        val tags=meta.optJSONArray("tags")?.let{a->List(a.length()){a.optString(it)}}.orEmpty()
        val facts=(listOf(work.title,meta.optString("creator"),meta.optString("author"),meta.optString("series"))+tags).joinToString(" ").lowercase()
        return terms.any{it.isNotBlank()&&Regex("(?<![\\p{L}\\p{N}])"+Regex.escape(it.lowercase())+"(?![\\p{L}\\p{N}])").containsMatchIn(facts)}
    }
    private fun recordDiscovery(c:Context,s:Source,scope:Scope,query:String?,page:Page,objective:NexusDownloadV11Store.Objective?=null,generation:Long?=null){
        val known=taste(c)
        NexusDownloadV11Store(c).use{db->db.recordPage(s,scope,query,page.copy(works=page.works.map{w->
            val scored=tasteWork(w,known)
            if(objective!=null&&objective.action=="maintain"&&w.module!="Games"&&mentions(w,listOf(objective.subject)+objective.aliases))
                scored.copy(required=true) else scored
        }),generation)}
    }
    private fun pollKey(s:Source,scope:Scope,query:String?)="poll:"+digest(s.id+"\u0000"+scope+"\u0000"+query.orEmpty())
    private fun poll(c:Context,s:Source,scope:Scope,query:String?,stop:()->Boolean,objective:NexusDownloadV11Store.Objective?=null):Boolean{
        checkActive(stop)
        val key=pollKey(s,scope,query);val p=prefs(c);val now=System.currentTimeMillis()
        if(now<p.getLong(key,0L))return false
        val position=NexusDownloadV11Store(c).use{db->
            val prior=db.position(s.id,s.module,scope,query)
            if(prior.complete&&scope==Scope.HISTORY&&s.module!="Artworks")return false
            if(prior.complete)db.resetPosition(s.id,s.module,scope,query) else prior
        }
        return try{
            val page=adapter(s).discover(c,s,scope,position.cursor,query,stop);checkActive(stop)
            recordDiscovery(c,s,scope,query,page,objective,position.generation)
            // A complete release pass is periodically refreshed, never on a
            // bookmark or download completion; history has its own cursor.
            val wait=if(page.nextCursor==null||page.nextCursor==position.cursor)RELEASE_POLL_MS else 0L
            p.edit().putLong(key,now+wait).apply()
            page.works.isNotEmpty()||page.nextCursor!=position.cursor
        }catch(e:InterruptedException){throw e}catch(e:Exception){
            p.edit().putLong(key,now+60_000L).apply()
            android.util.Log.w("NexusDownload","Discovery deferred: ${s.title}",e);false
        }
    }
    /** A recurring acquisition objective may find useful sources beyond the
     * registered catalogue. A search result is not an original; only an
     * adapter's complete observed work can become an eligible acquisition.
     * Register a website only after its catalogue contributes distinct works. */
    private fun externalObjective(c:Context,objective:NexusDownloadV11Store.Objective,stop:()->Boolean):Boolean{
        checkActive(stop)
        val module=objective.module
        val term=objective.subject.trim();if(term.isBlank())return false
        val probe=transient("https://www.bing.com/",module,"Objective discovery")
        val key=pollKey(probe,Scope.OBJECTIVE,objective.id);val p=prefs(c);val now=System.currentTimeMillis()
        if(now<p.getLong(key,0L))return false
        val objectiveMeta=json(objective.metadata)
        if(objective.action=="resume-exact"){
            val url=objectiveMeta.optString("exactWorkUrl")
            val scope=objectiveMeta.optString("uploadScope");val destination=objectiveMeta.optString("legacyDestination")
            val category=objectiveMeta.optString("legacyCategory")
            val authorized=objectiveMeta.optBoolean("legacyAccountVerified")&&objectiveMeta.optBoolean("legacyDestinationVerified")&&
                scope.isNotBlank()&&scope==com.azrael.pixivdumpsync.NduSettings.currentAccountScope(c)&&
                NexusPublicationFolders.configuredForJob(c,scope,category)==destination
            if(!authorized||!SearchRanking.validUrl(url))return false
            return try{
                val results=acquireExact(c,url,module,objective.subject,objectiveMeta,stop)
                if(results.size==1&&results.first().members.isNotEmpty())NexusDownloadV11Store(c).use{it.putObjective(objective.copy(enabled=false))}
                p.edit().putLong(key,now+RELEASE_POLL_MS).apply();results.isNotEmpty()
            }catch(e:Exception){p.edit().putLong(key,now+60_000L).apply();false}
        }
        val position=NexusDownloadV11Store(c).use{it.position(probe.id,module,Scope.OBJECTIVE,objective.id)}
        val cursor=position.cursor?.split(':',limit=2)
        return try{
            val page=KeywordSources.generalWeb(c,term,cursor?.getOrNull(1)?.toLongOrNull()?:1L,cursor?.firstOrNull()?:"bing")
            var added=false
            for(hit in page.hits){
                checkActive(stop)
                if(KeywordSources.generalPublisherUrl(hit.url)==null)continue
                val candidate=transient(hit.url,module,hit.title)
                val discovered=runCatching{adapter(candidate).discover(c,candidate,Scope.OBJECTIVE,null,hit.url,stop)}.getOrNull()?:continue
                val relevant=discovered.works.filter{it.completeInventory&&it.members.isNotEmpty()&&mentions(it,listOf(term)+objective.aliases)}
                if(relevant.isEmpty())continue
                val source=candidate.copy(enabled=true,metadata=json(candidate.metadata).put("autonomous",true).toString())
                val scored=relevant.map{w->
                    val pref=tasteWork(w,taste(c))
                    if(objective.action=="maintain"&&module!="Games")pref.copy(required=true) else pref
                }
                NexusDownloadV11Store(c).use{db->
                    val new=scored.any{!db.hasIdentity(it.identity,it.edition,module)}
                    db.putSource(source)
                    db.recordPage(source,Scope.OBJECTIVE,objective.id,Page(scored,null,true))
                    if(new)added=true
                }
                // A mirror is useful for a missing original without being a
                // permanent whole-site subscription. Qualify actual catalogue
                // coverage before the owner-authorized autonomous registration.
                val siteAddress=site(hit.url)
                val existing=NexusDownloadV11Store(c).use{it.sources(module).any{s->runCatching{site(s.url)==siteAddress}.getOrDefault(false)}}
                if(!existing){
                    val proposal=Source(digest("site\u0000$module\u0000$siteAddress"),siteAddress,URI(siteAddress).host,module,method(siteAddress,module),
                        JSONObject().put("websiteIdentity",siteAddress).toString())
                    val coverage=runCatching{adapter(proposal).discover(c,proposal,Scope.OBJECTIVE,null,term,stop)}.getOrNull()
                    if(coverage!=null){
                        val genuine=coverage.works.filter{it.completeInventory&&it.members.isNotEmpty()&&mentions(it,listOf(term)+objective.aliases)}
                        val distinct=NexusDownloadV11Store(c).use{db->genuine.any{!db.hasIdentity(it.identity,it.edition,module)}}
                        if(distinct){val registered=register(c,siteAddress,module,proposal.title)
                            recordDiscovery(c,registered,Scope.OBJECTIVE,term,coverage,objective);added=true}
                    }
                }
            }
            NexusDownloadV11Store(c).use{it.recordPage(probe,Scope.OBJECTIVE,objective.id,
                Page(emptyList(),page.nextFirst?.let{"${page.provider}:$it"},!page.incomplete&&page.nextFirst==null))}
            p.edit().putLong(key,now+(if(page.nextFirst==null)RELEASE_POLL_MS else 60_000L)).apply();added
        }catch(e:InterruptedException){throw e}catch(e:Exception){p.edit().putLong(key,now+60_000L).apply();false}
    }
    private fun catalogue(c:Context,module:String,stop:()->Boolean,activity:AtomicBoolean){
        val pool=Executors.newFixedThreadPool(4)
        try{
            while(!stop()){
                val sources=NexusDownloadV11Store(c).use{it.sources(module).filter(Source::enabled)}
                val objectives=NexusDownloadV11Store(c).use{it.objectives(module).filter{it.enabled}}
                val tasks=mutableListOf<java.util.concurrent.Future<Boolean>>()
                for(objective in objectives)tasks+=pool.submit<Boolean>{externalObjective(c,objective,stop)}
                // Only an actual, retained positive preference can propose an
                // unfamiliar subject. Never learn from these acquisitions.
                if(module in setOf("Books","Audio","3D Assets","Porn","Hentai")){
                    val topic=taste(c).prefer
                    if(topic.isNotEmpty()){
                        val slot=prefs(c).getLong("taste-cycle:$module",0L).coerceAtLeast(0L)
                        val subject=topic[(slot%topic.size).toInt()]
                        val preference=NexusDownloadV11Store.Objective("taste:"+digest(module+subject),module,subject,emptyList(),"history","preference")
                        tasks+=pool.submit<Boolean>{externalObjective(c,preference,stop)}
                        prefs(c).edit().putLong("taste-cycle:$module",if(slot==Long.MAX_VALUE)0 else slot+1).apply()
                    }
                }
                for(s in sources){
                    for(scope in listOf(Scope.RELEASES,Scope.HISTORY))tasks+=pool.submit<Boolean>{poll(c,s,scope,null,stop)}
                    for(objective in objectives){
                        if(objective.action=="maintain"||objective.action=="recommend")
                            tasks+=pool.submit<Boolean>{poll(c,s,Scope.OBJECTIVE,objective.subject,stop,objective)}
                    }
                }
                var progress=false
                for(f in tasks){checkActive(stop);if(runCatching{f.get()}.getOrDefault(false))progress=true}
                if(progress)activity.set(true)
                if(!progress)break
            }
        }finally{pool.shutdownNow()}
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
    private fun reserve(c:Context,claim:NexusDownloadV11Store.Claim,work:Work,store:NexusDownloadV11Store):Boolean{
        var bytes=0L
        for(m in work.members){val estimate=m.bytes?:0L;val staged=store.staged(work.id,m.id)?.bytes?:0L
            bytes=Math.addExact(bytes,(estimate-staged).coerceAtLeast(0L))}
        val root=safeRoot(c);val floor=(root.totalSpace/200L).coerceAtLeast(16L*1024*1024)
        reservations[claim.token]=bytes
        if(root.usableSpace-floor<reservations.values.fold(0L){a,b->if(Long.MAX_VALUE-a<b)Long.MAX_VALUE else a+b}){
            reservations.remove(claim.token);return false
        };return true
    }
    private fun stagingSpace(c:Context)=safeRoot(c).let{it.usableSpace>maxOf(16L*1024*1024,it.totalSpace/200L)}
    private fun restoreBookMember(c:Context,claim:NexusDownloadV11Store.Claim,m:Member,dir:File,
                                  store:NexusDownloadV11Store,target:File,stop:()->Boolean):Boolean{
        if(claim.work.module!="Books")return false
        val prior=store.previousMemberReceipt(claim.work.id,m.id)?:return false
        val metadata=store.previousMemberReceiptMetadata(claim.work.id,m.id)?.let(::json)?:return false
        val member=metadata.optJSONObject("archiveMembers")?.optJSONObject(m.id)?:return false
        val entry=member.optString("path");val expected=member.optString("sha256");val bytes=member.optLong("bytes",-1L)
        if(entry.isBlank()||bytes<=0||!expected.matches(Regex("[0-9a-f]{64}"))||
            m.bytes?.let{it!=bytes}==true||m.sha256?.let{!it.equals(expected,true)}==true)return false
        // Only a current member binding proves the old archived page represents
        // the same source revision. An updated member is fetched from its source.
        if(store.memberReceipts(claim.work.id,m.id).none{it.remoteId==prior.remoteId&&it.sha256==prior.sha256})return false
        val archive=File(dir,"prior-"+prior.sha256+".zip")
        if(!archive.isFile)publish().restore(c,prior,archive,stop)
        ZipFile(archive).use{zip->val z=zip.getEntry(entry)?:return false
            if(z.isDirectory||z.size!=bytes)return false
            zip.getInputStream(z).use{input->target.outputStream().buffered().use{output->
                val buffer=ByteArray(128*1024);while(true){checkActive(stop);val n=input.read(buffer);if(n<0)break;output.write(buffer,0,n)}
            }}
        }
        return target.length()==bytes&&hash(target,stop)==expected
    }
    private fun staged(c:Context,claim:NexusDownloadV11Store.Claim,m:Member,dir:File,store:NexusDownloadV11Store,a:Adapter,stop:()->Boolean):Pair<File,String>{
        val restored=store.staged(claim.work.id,m.id)
        if(restored!=null){val f=File(restored.path);if(under(f,dir)&&f.isFile&&f.length()==restored.bytes&&hash(f,stop)==restored.sha256){return f to restored.sha256};store.clearStage(claim,m.id)}
        val extension=m.name.substringAfterLast('.',"").takeIf{it.matches(Regex("[A-Za-z0-9]{1,12}"))}.orEmpty()
        val target=File(dir,digest(m.id)+if(extension.isEmpty())".part" else ".$extension")
        val recovered=restoreBookMember(c,claim,m,dir,store,target,stop)
        val result=if(recovered)target else a.retrieve(c,claim.source,claim.work,m,target,stop);checkActive(stop)
        val file=if(under(result,dir))result else result.copyTo(target,overwrite=true)
        val sha=hash(file,stop);require(m.bytes==null||m.bytes==file.length()){"Original extent differs from expected member"}
        require(m.sha256==null||m.sha256.equals(sha,true)){"Original checksum differs from expected member"}
        verifyFormat(file,m.mime,stop);checkActive(stop)
        store.stage(claim,m.id,file.canonicalPath,sha,file.length())
        check(!store.isRemovedOriginal(sha,file.length())){"This exact original was deliberately removed"}
        return file to sha
    }
    private fun directReusable(work:Work,m:Member,a:Adapter):Boolean=a!==NexusDownloadV11Specialist&&!a.requiresCompleteAssembly(work)&&(m.method=="direct"||a===NexusDownloadV11Torrents)&&
        m.sha256!=null&&m.bytes!=null&&m.mime.substringBefore('/') in setOf("image","video","audio")
    private fun runClaim(c:Context,claim:NexusDownloadV11Store.Claim,agentStop:()->Boolean){
        val store=NexusDownloadV11Store(c);val lost=AtomicBoolean(false)
        val renewal=Executors.newSingleThreadScheduledExecutor()
        val pulse=renewal.scheduleAtFixedRate({try{if(!store.renew(claim,LEASE_MS))lost.set(true)}catch(_:Exception){lost.set(true)}},30,30,TimeUnit.SECONDS)
        val w=claim.work
        var delivering=false
        val stop={agentStop()||lost.get()||!stagingSpace(c)||Thread.currentThread().isInterrupted}
        try{
            checkActive(stop);check(store.isCurrent(claim));check(reserve(c,claim,w,store)){"Insufficient disposable working space"}
            val a=adapter(claim.source);val dir=workspace(c,w)
            val completeAssembly=a.requiresCompleteAssembly(w)
            if(completeAssembly&&!w.completeInventory){store.release(claim,System.currentTimeMillis()+60_000L,"Waiting for complete source inventory");return}
            val published=mutableListOf<NexusDownloadV11Store.Published>()
            val missing=w.members.filter{store.memberReceipts(w.id,it.id).isEmpty()}
            val needed=if(completeAssembly)w.members else missing
            val files=linkedMapOf<String,File>();val hashes=linkedMapOf<File,String>()
            for(m in needed){
                checkActive(stop)
                if(directReusable(w,m,a)){
                    val candidate=store.lookupReceipt(checkNotNull(m.sha256),checkNotNull(m.bytes),m.destinationModule?:w.module)
                    val output=Output(File(dir,"unmaterialized"),m.name,m.mime,m.destinationModule?:w.module,listOf(m.id),m.relativePath)
                    if(candidate!=null&&publish().canReuse(c,w,output,candidate)&&publish().verify(c,candidate,stop)){
                        published+=NexusDownloadV11Store.Published(listOf(m.id),candidate);continue
                    }
                }
                val (file,sha)=staged(c,claim,m,dir,store,a,stop);files[m.id]=file;hashes[file.canonicalFile]=sha
                reservations.computeIfPresent(claim.token){_,n->(n-file.length()).coerceAtLeast(0L)}
            }
            if(files.isNotEmpty()){
                val processing=if(completeAssembly||a===NexusDownloadV11Specialist)w else w.copy(members=needed.filter{files.containsKey(it.id)})
                val outputs=a.outputs(c,claim.source,processing,files,dir,stop)
                val expected=files.keys
                check(outputs.isNotEmpty()&&outputs.flatMap{it.memberIds}.toSet()==expected){"Output roster does not account for every acquired member"}
                for(raw in outputs){
                    val output=raw.copy(file=raw.file.canonicalFile)
                    checkActive(stop);check(store.isCurrent(claim));require(under(output.file,dir)&&output.file.isFile){"Output is outside the private workspace"}
                    val retainedHash=hashes[output.file.canonicalFile]
                    if(retainedHash==null)verifyFormat(output.file,output.mime,stop)
                    val sha=retainedHash?:hash(output.file,stop)
                    check(!store.isRemovedOriginal(sha,output.file.length())){"This exact output was deliberately removed"}
                    val existing=store.lookupReceipt(sha,output.file.length(),output.module)
                    delivering=true
                    val receipt=if(existing!=null&&publish().canReuse(c,w,output,existing)&&publish().verify(c,existing,stop))existing
                        else publish().publish(c,w,output,sha,stop)
                    check(receipt.sha256.equals(sha,true)&&receipt.bytes==output.file.length()){"Published original does not match verified output"}
                    checkActive(stop);check(store.isCurrent(claim))
                    published+=NexusDownloadV11Store.Published(output.memberIds,receipt,output.metadata)
                    delivering=false
                }
            }
            checkActive(stop);check(store.isCurrent(claim))
            if(published.isNotEmpty())store.recordOutputs(claim,published)
            check(w.members.all{store.memberReceipts(w.id,it.id).isNotEmpty()}){"Required originals remain unresolved"}
            for(m in w.members)store.clearStage(claim,m.id)
            // Remove disposable data while this exact claim still owns the
            // workspace; a newer claimant must not lose its inputs.
            check(store.isCurrent(claim));dir.deleteRecursively()
            val full=store.finish(claim)
            if(full&&w.module=="Artworks"){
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
            val delay=if(e is InterruptedException)0L else 60_000L
            if(delivering&&e !is InterruptedException)deliveryHold[w.module]=System.currentTimeMillis()+delay
            runCatching{store.release(claim,System.currentTimeMillis()+delay,e.message?.take(240))}
            android.util.Log.w("NexusDownload","${w.module} work deferred: ${w.id.take(12)}",e)
            changed(c)
        }finally{pulse.cancel(true);renewal.shutdownNow();reservations.remove(claim.token);store.close()}
    }
    private fun changed(c:Context)=runCatching{c.contentResolver.notifyChange(Uri.parse("content://${c.packageName}.download-events/revision11"),null)}

    /** Each agent keeps independent producer/consumer execution. The only
     * shared wake outcome is when the OS can release this background slot. */
    private fun runModule(c:Context,module:String,overallStop:()->Boolean):Boolean{
        val cancelled=AtomicBoolean(false);if(current.putIfAbsent(module,cancelled)!=null)return false
        val stop={overallStop()||cancelled.get()||paused(c,module)||Thread.currentThread().isInterrupted}
        val progress=AtomicBoolean(false);val discoveryDone=AtomicBoolean(false)
        val executor=Executors.newFixedThreadPool(3){r->Thread(r,"nexus-v11-$module").apply{isDaemon=true}}
        try{
            val discover=executor.submit{
                try{catalogue(c,module,stop,progress)}finally{discoveryDone.set(true)}
            }
            val lanes=(1..2).map{number->executor.submit{
                val worker="$module:$number:${UUID.randomUUID()}"
                while(!stop()){
                    if(number==2&&!stagingSpace(c))break
                    if(System.currentTimeMillis()<(deliveryHold[module]?:0L))break
                    val claim=NexusDownloadV11Store(c).use{it.claim(module,worker,LEASE_MS)}
                    if(claim!=null){progress.set(true);runClaim(c,claim,stop);continue}
                    if(discoveryDone.get())break
                    Thread.sleep(500L)
                }
            }}
            for(f in lanes)runCatching{f.get()}
            runCatching{discover.get()}
            if(module=="Artworks"&&!stop())NexusDownloadV11Store(c).use{store->
                for(work in store.completeArtworkMarkers(32)){
                    checkActive(stop);val source=store.source(work.sourceId,module)?:continue
                    if(runCatching{NexusDownloadV11Artworks.afterOwned(c,source,work,stop)}.getOrDefault(false))store.markCompletedMarker(source.id,work.id)
                }
            }
        }finally{cancelled.set(true);executor.shutdownNow();current.remove(module,cancelled)}
        return progress.get()
    }
    internal fun runAgents(c:Context,cancelled:AtomicBoolean):Boolean{
        val ticket=AppPower.ticket(c);val end=SystemClock.elapsedRealtime()+7*60_000L
        val nextPower=AtomicLong(0);val powered=AtomicBoolean(true)
        val stop={
            val now=SystemClock.elapsedRealtime();val last=nextPower.get()
            if(now>=last&&nextPower.compareAndSet(last,now+500L))powered.set(AppPower.current(c,ticket))
            cancelled.get()||!powered.get()||now>=end||Thread.currentThread().isInterrupted
        }
        val modules=NexusDownloadV11Store(c).use{it.modules()}.filterNot{paused(c,it)}
        val pool=Executors.newCachedThreadPool{r->Thread(r,"nexus-v11-agent").apply{isDaemon=true}}
        val futures=modules.map{module->pool.submit<Boolean>{runModule(c,module,stop)}}
        var progress=false
        try{for(f in futures){if(runCatching{f.get()}.getOrDefault(false))progress=true}}
        finally{cancelled.set(true);pool.shutdownNow()}
        return progress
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
                    runCatching{NexusDownloadV11Runtime.schedule(applicationContext,if(nudged)0L else if(progress)30_000L else 15*60_000L)}
                }else runCatching{NexusDownloadV11Runtime.schedule(applicationContext,30_000L)}
            }
        },"nexus-download-v11-wake").apply{isDaemon=true;start()}
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{active.remove(params)?.set(true);return true}
}
