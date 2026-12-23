package com.azrael.pixivdumpsync

import org.jsoup.Jsoup
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Searches independent PUBLIC web indexes for downloadable original 3D model
 * files, not just the two configured asset libraries. These are search
 * candidates, never proof of a complete/downloadable original. No new site
 * subscription or paid marketplace is added, and result pages/ads are not
 * disguised as model downloads.
 */
internal object OpenWebModelSearch {
    data class Candidate(val title:String,val url:String,val format:String,
                         val host:String,val thumbnail:String?=null,
                         val referer:String?=null,val tags:List<String> = emptyList(),
                         val sources:List<String> = emptyList())
    data class Report(val candidates:List<Candidate>,val errors:List<String>,val successful:Int,
                      val routePages:List<SearchRoutePage> = emptyList())
    private data class IndexPage(val candidates:List<Candidate>,val observed:List<String>,val paged:Boolean,
                                 val failures:List<String> = emptyList())

    private fun tags(item:JSONObject):List<String>{
        val array=item.optJSONArray("tags")?:return emptyList()
        return (0 until minOf(array.length(),200)).mapNotNull{array.opt(it) as? String}
            .filter{it.isNotBlank()}.distinct()
    }
    private fun matches(term:String,hit:Candidate):Boolean=
        SearchExactness.matches(term,hit.title+" "+
            runCatching{URI(hit.url).path.orEmpty().substringAfterLast('/')}.getOrDefault("")
                .replace('_',' ').replace('-',' ')+" "+hit.tags.joinToString(" "))

    private val modelExtensions=setOf(
        "blend","fbx","obj","stl","gltf","glb","dae",
        "usd","usdz","abc","ply","3mf","x3d","unitypackage",
        "vrm","pmx")
    private fun extension(url:String):String? = runCatching{
        val path=URI(url).path.orEmpty()
        path.substringAfterLast('/').substringAfterLast('.',missingDelimiterValue="")
            .lowercase(Locale.ROOT).takeIf{it in modelExtensions}
    }.getOrNull()

    internal fun parseWebIndex(html:String,base:String,engine:String):List<Candidate> {
        val doc=Jsoup.parse(html,base)
        if(engine!="Bing")return emptyList()
        val anchors=doc.select("li.b_algo h2 a[href]")
        val discovered=LinkedHashMap<String,Candidate>()
        for(anchor in anchors.take(120)){
            val raw=anchor.absUrl("href").ifBlank{anchor.attr("href")}
            val selected=KeywordSources.organicPublisherDestination(raw,"Bing Web")?:continue
            val url=OpenWebModelPageDiscovery.directOriginal(selected)?:continue
            val uri=runCatching{URI(url)}.getOrNull()?:continue
            val ext=extension(url)?:continue
            if(uri.scheme!="https" || uri.userInfo!=null || uri.port!=-1 ||
                uri.rawFragment!=null || !SearchRanking.validUrl(url) ||
                ProviderRetirement.isRetired(url))continue
            val host=uri.host.orEmpty().lowercase(Locale.ROOT)
            if(host.isBlank())continue
            val name=anchor.text().trim().take(180)
                .ifBlank{uri.path.substringAfterLast('/').take(120)}
            if(name.isBlank() || IndexedMediaQuality.navigationTitle(name))continue
            discovered.putIfAbsent(SearchRanking.discoveryKey(url),
                Candidate(name,url,ext.uppercase(Locale.ROOT),host))
            if(discovered.size>=90)break
        }
        return discovered.values.toList()
    }


    /** Public first-party JSON search results, not fabricated model files.
     * The federated endpoint reports per-provider download eligibility;
     * only free downloadable GLB entries are offered as originals.
     */
    internal fun parseFederatedModels(json:String,term:String):List<Candidate>{
        val array=JSONObject(json).optJSONArray("results")?:error("Model index returned no results array")
        val out=LinkedHashMap<String,Candidate>()
        for(i in 0 until minOf(200,array.length())){
            val entry=array.optJSONObject(i)?:continue
            if(!entry.optBoolean("downloadable") ||
                !entry.optJSONObject("price")?.optBoolean("free").orFalse())
                continue
            val formats=entry.optJSONArray("formats")?:continue
            if((0 until formats.length()).none{
                formats.optString(it).equals("glb",true)})continue
            val title=entry.optString("title").trim().take(160)
            val id=entry.optString("id")
            val keywords=tags(entry)
            if(!id.matches(Regex("[A-Za-z0-9_-]{2,45}:[A-Za-z0-9._-]{3,180}")) ||
                !SearchExactness.matches(term,title+" "+keywords.joinToString(" ")))continue
            val page=entry.optString("url").takeIf{SearchRanking.validUrl(it)}
            val encoded=URLEncoder.encode(id,"UTF-8")
            val url="https://3d.shep.bot/v1/assets/"+encoded+"/download?format=glb"
            val photo=entry.optString("thumbnailUrl").takeIf{
                SearchRanking.validUrl(it)}
            val provider=entry.optString("provider").take(45).ifBlank{"federated"}
            out.putIfAbsent(SearchRanking.discoveryKey(url),
                Candidate(title,url,"GLB","3d.shep.bot / "+provider,
                    photo,page,keywords))
            if(out.size>=90)break
        }
        return out.values.toList()
    }
    private fun Boolean?.orFalse():Boolean=this==true

    /** An independent public CC0 library with declared actual file URLs.
     * A landing page or preview GLB is NEVER substituted for a full file.
     */
    internal fun parseGrab3DModels(json:String,term:String):List<Candidate>{
        val array=JSONObject(json).optJSONArray("models")?:error("Model catalogue returned no models array")
        val out=LinkedHashMap<String,Candidate>()
        for(i in 0 until array.length()){
            val item=array.optJSONObject(i)?:continue
            val name=item.optJSONObject("name")?.optString("en")
                .orEmpty().trim().take(160)
            val slug=item.optString("slug")
            val keywords=tags(item)
            if(!slug.matches(Regex("[A-Za-z0-9_-]{2,180}")) ||
                !SearchExactness.matches(term,name+" "+keywords.joinToString(" ")))continue
            val files=item.optJSONArray("files")?:continue
            val file=(0 until files.length()).mapNotNull{
                files.optJSONObject(it)
            }.firstOrNull{
                it.optString("format").equals("glb",true) &&
                    it.optString("variant").equals("full",true) &&
                    runCatching {
                        val address=URI(it.optString("url"))
                        address.scheme=="https" &&
                            address.host.orEmpty().lowercase(Locale.ROOT) in
                                setOf("grab3d.com","www.grab3d.com") &&
                            address.path.orEmpty().endsWith(".glb",true)
                    }.getOrDefault(false)
            }?:continue
            val url=file.optString("url")
            val poster=item.optJSONObject("media")?.optString("thumbnail")
                ?.takeIf{SearchRanking.validUrl(it)}
            out.putIfAbsent(SearchRanking.discoveryKey(url),
                Candidate(name,url,"GLB","grab3d.com",
                    poster,"https://grab3d.com/models/"+slug,keywords))
        }
        return out.values.toList()
    }

    private fun publicJson(url:String,maxSize:Int):String{
        val response=Jsoup.connect(url)
            .userAgent("AsterionDownloader/1.3 Android")
            .timeout(11_000).maxBodySize(maxSize)
            .ignoreContentType(true).ignoreHttpErrors(true)
            .followRedirects(false).execute()
        require(response.statusCode() in 200..299){
            "Public model index HTTP "+response.statusCode()
        }
        return response.body()
    }
    private fun federated(term:String):List<Candidate> =
        parseFederatedModels(publicJson(
            "https://3d.shep.bot/v1/search?q="+
                URLEncoder.encode(term,"UTF-8")+
                "&type=model&free=true&downloadable=true&limit=90",2_500_000),
            term)

    // Published catalog is a multi-megabyte immutable JSON snapshot;
    // cache it rather than redownloading ~2,500 records on every query.
    @Volatile private var cachedCatalog:Pair<Long,String>?=null
    private fun grab3d(term:String,page:Int):IndexPage{
        val now=System.currentTimeMillis()
        val existing=cachedCatalog
        val json=if(existing!=null && now-existing.first<12L*3600_000L)
            existing.second else synchronized(this){
                val recent=cachedCatalog
                if(recent!=null && now-recent.first<12L*3600_000L)
                    recent.second
                else publicJson("https://grab3d.com/api/v1/models.json",12_000_000)
                    .also{cachedCatalog=System.currentTimeMillis() to it}
            }
        val rows=parseGrab3DModels(json,term)
        val offset=(page.toLong()*90L).coerceAtMost(rows.size.toLong()).toInt()
        val slice=rows.drop(offset).take(90)
        return IndexPage(slice,slice.map{it.url},offset+slice.size<rows.size)
    }

    private fun searchOne(term:String,engine:String,mode:Int,page:Int):IndexPage {
        val phrase=if(mode==0)
            term.trim()+" 3d model (filetype:glb OR filetype:fbx OR filetype:obj OR filetype:blend)"
        else term.trim()+" free 3d model download original glb fbx obj"
        val q=URLEncoder.encode(phrase,"UTF-8")
        require(engine=="Bing"){"Unsupported search index"}
        val target="https://www.bing.com/search?q="+q+"&count=50&first="+(page.toLong()*50L+1L)
        val response=Jsoup.connect(target)
            .userAgent("Mozilla/5.0 (Linux; Android 17; Mobile)")
            .timeout(9_000).maxBodySize(2_000_000)
            .ignoreHttpErrors(true).followRedirects(false).execute()
        require(response.statusCode() in 200..299){
            "$engine search returned HTTP "+response.statusCode()
        }
        val html=response.body()
        val base=response.url().toString()
        var hits=KeywordSources.parseWebIndex(html,base,"Bing Web")
        var paged=true
        if(hits.isEmpty()){
            check(page==0){"Web model index returned no parseable organic page "+(page+1)}
            val rss=Jsoup.connect(target+"&format=rss").userAgent("Mozilla/5.0 (Android)")
                .timeout(6_000).maxBodySize(2_000_000)
                .ignoreHttpErrors(true).followRedirects(false).execute()
            require(rss.statusCode() in 200..299){"Web model index RSS HTTP "+rss.statusCode()}
            hits=KeywordSources.parseBingRss(rss.body())
            check(hits.isNotEmpty()){"Web model index returned no parseable publisher results"}
            paged=false
        }
        val observed=hits.map{it.url}.distinct()
        // Publisher result titles are often generic (e.g. Download model);
        // their exact URL path may still name the requested subject. Do not
        // discard such a result before its declared originals can be resolved.
        val relevant=hits.filter{hit->
            val address=runCatching{URI(hit.url).path.orEmpty()}.getOrDefault("")
            SearchExactness.matches(term,hit.title+" "+address.replace('_',' ').replace('-',' ').replace('/',' '))
        }
        val direct=relevant.mapNotNull{hit->
            val address=OpenWebModelPageDiscovery.directOriginal(hit.url)?:return@mapNotNull null
            val ext=extension(address)?:return@mapNotNull null
            Candidate(hit.title,address,ext.uppercase(Locale.ROOT),URI(address).host.orEmpty(),
                hit.thumbnail)
        }
        val pages=relevant.filter{OpenWebModelPageDiscovery.directOriginal(it.url)==null}
            .map{it.url}.distinct()
        // Consume all eligible publisher links from this page, with a single
        // deadline. Keep successful originals and account for each unfinished
        // or rejected request instead of reporting an empty successful scan.
        val pool=Executors.newFixedThreadPool(minOf(8,pages.size.coerceAtLeast(1)))
        val completion=java.util.concurrent.ExecutorCompletionService<Pair<String,Result<List<Candidate>>>>(pool)
        val pending=linkedMapOf<java.util.concurrent.Future<Pair<String,Result<List<Candidate>>>>,String>()
        val recovered=ArrayList<Candidate>()
        val failures=ArrayList<String>()
        try{
            for(address in pages){
                val task=completion.submit(java.util.concurrent.Callable{
                    address to runCatching{
                        val detail=Jsoup.connect(address)
                            .userAgent("Mozilla/5.0 (Linux; Android 17; Mobile)")
                            .timeout(4_500).maxBodySize(1_800_000)
                            .ignoreHttpErrors(true).followRedirects(false).execute()
                        require(detail.statusCode() in 200..299){"HTTP "+detail.statusCode()}
                        require(detail.contentType().orEmpty().contains("html",true)){"No model detail document"}
                        OpenWebModelPageDiscovery.originals(detail.body(),address,term)
                    }
                })
                pending[task]=address
            }
            val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10)
            fun accept(task:java.util.concurrent.Future<Pair<String,Result<List<Candidate>>>>){
                val address=pending.remove(task)?:return
                val result=task.get().second
                result.onSuccess{recovered.addAll(it)}.onFailure{
                    failures.add(URI(address).host.orEmpty()+": "+(it.message?:"model page unavailable"))
                }
            }
            while(pending.isNotEmpty()){
                val remaining=deadline-System.nanoTime()
                if(remaining<=0)break
                val task=completion.poll(remaining,TimeUnit.NANOSECONDS)?:break
                accept(task)
            }
            for(task in pending.keys.toList())if(task.isDone&&!task.isCancelled)accept(task)
            if(pending.isNotEmpty())failures.add("${pending.size} model detail pages did not finish")
        }finally{pool.shutdownNow()}
        return IndexPage((direct+recovered).distinctBy{SearchRanking.discoveryKey(it.url)},
            observed,paged,failures.distinct())
    }

    /** Errors stay visible, never substituted with paid pages or fake assets. */
    fun find(term:String,onFound:((List<Candidate>)->Unit)?=null):
        Pair<List<Candidate>,List<String>> = findDetailed(term,onFound).let{it.candidates to it.errors}

    fun findDetailed(term:String,onFound:((List<Candidate>)->Unit)?=null):Report =
        findPage(term,0,onFound)

    fun findPage(term:String,page:Int,onFound:((List<Candidate>)->Unit)?=null):Report{
        require(term.trim().length>=2){"Enter a model name"}
        require(page>=0){"Negative search page"}
        val errors=ArrayList<String>()
        val gathered=LinkedHashMap<String,Candidate>()
        val routePages=ArrayList<SearchRoutePage>()
        var successful=0
        val tasks=LinkedHashMap<String,()->IndexPage>()
        if(page==0)tasks["Federated 3D"]={
            val rows=federated(term)
            IndexPage(rows,rows.map{it.url},false)
        }
        tasks["Grab3D CC0 originals"]={grab3d(term,page)}
        for(mode in 0..1)tasks["Bing models-"+mode]={searchOne(term,"Bing",mode,page)}
        val pool=Executors.newFixedThreadPool(tasks.size)
        val completion=java.util.concurrent.ExecutorCompletionService<Pair<String,Result<IndexPage>>>(pool)
        val pending=tasks.keys.toMutableSet()
        try{
            for((label,task) in tasks)completion.submit(java.util.concurrent.Callable{
                label to runCatching{task()}
            })
            val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(22)
            while(pending.isNotEmpty()){
                val remaining=deadline-System.nanoTime()
                if(remaining<=0L)break
                val result=completion.poll(remaining,TimeUnit.NANOSECONDS)?:break
                val (label,outcome)=result.get()
                pending.remove(label)
                outcome.onSuccess{index->
                    successful++
                    routePages.add(SearchRoutePage.observed(label,index.paged,index.observed,label))
                    errors.addAll(index.failures.map{label+": "+it})
                    val matching=index.candidates.filter{matches(term,it)}.map{
                        it.copy(sources=(it.sources+label).distinct())
                    }
                    for(hit in matching){
                        val key=SearchRanking.discoveryKey(hit.url)
                        val prior=gathered[key]
                        gathered[key]=prior?.copy(
                            thumbnail=prior.thumbnail?:hit.thumbnail,
                            referer=prior.referer?:hit.referer,
                            tags=(prior.tags+hit.tags).distinct(),
                            sources=(prior.sources+hit.sources).distinct()
                        )?:hit
                    }
                    if(matching.isNotEmpty()&&onFound!=null)runCatching{onFound(matching)}
                }.onFailure{errors.add(label+": "+(it.message?:it.javaClass.simpleName).take(120))}
            }
            for(label in pending)errors.add(label+": model-index request timed out")
        }finally{pool.shutdownNow()}
        return Report(gathered.values.toList(),errors,successful,routePages)
    }
}
