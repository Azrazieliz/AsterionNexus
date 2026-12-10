package com.azrael.pixivdumpsync

import org.json.JSONObject
import org.json.JSONArray
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Search for actual public EPUB files, downloadable game archives and torrent metadata.
 * A listing is not a completed download and does not imply engine compatibility.
 */
enum class CatalogKind { EPUB, BOOK_FILE, APK, GAME_ARCHIVE, TORRENT }
data class CatalogHit(val title:String, val source:String, val url:String,
                      val kind:CatalogKind, val filename:String="", val details:String="",
                      val coverUrl:String="")
data class CatalogOutcome(val hits:List<CatalogHit>, val failures:List<String>, val searched:Int,
    val successful:Int=searched,val hasMore:Boolean=false,val routePages:List<SearchRoutePage> = emptyList(),
    val totalHits:Int?=null)

object CatalogDiscovery {
    private fun enc(s:String)=URLEncoder.encode(s.trim(),"UTF-8")
    private fun get(url:String):String {
        require(SearchRanking.validUrl(url) && URI(url).scheme=="https")
        val response=Jsoup.connect(url).ignoreContentType(true)
            .userAgent("Mozilla/5.0 (Linux; Android 17; Asterion Downloader)")
            .timeout(16000).maxBodySize(3_000_000).followRedirects(true).execute()
        require(response.statusCode() in 200..299){"HTTP "+response.statusCode()}
        return response.body()
    }
    internal fun gutendex(json:String):List<CatalogHit> {
        val array=JSONObject(json).optJSONArray("results") ?: return emptyList()
        val hits=ArrayList<CatalogHit>()
        for(i in 0 until minOf(array.length(),32)) {
            val book=array.optJSONObject(i)?:continue
            val title=book.optString("title").trim()
            val epub=book.optJSONObject("formats")?.optString("application/epub+zip").orEmpty()
            if(title.isBlank() || !epub.startsWith("https://") || !SearchRanking.validUrl(epub))continue
            val author=book.optJSONArray("authors")?.optJSONObject(0)?.optString("name").orEmpty()
            hits+=CatalogHit(title,"Project Gutenberg",epub,CatalogKind.EPUB,
                safeFilename(title,"epub"),author)
        }
        return hits
    }

    /** Standard Ebooks uses a browsable catalog; each result is resolved to a real
     * compatible EPUB file, never an unverified or patron-only bulk archive. */
    private fun searchStandardEbooks(q:String):List<CatalogHit>{
        val address="https://standardebooks.org/ebooks?per-page=24&query="+enc(q)
        val doc=Jsoup.parse(get(address),address)
        val hits=ArrayList<CatalogHit>()
        for(book in doc.select("ol.ebooks-list li[typeof=schema:Book]").take(12)){
            val page=book.selectFirst("a[property=schema:url]")?.absUrl("href").orEmpty()
            if(!page.startsWith("https://standardebooks.org/ebooks/"))continue
            val title=book.selectFirst("[property=schema:name]")?.text()?.trim().orEmpty()
                .ifBlank{book.selectFirst("h3,h4")?.text()?.trim().orEmpty()}
            if(title.isBlank())continue
            val pageDoc=runCatching{Jsoup.parse(get(page),page)}.getOrNull()?:continue
            val direct=pageDoc.select("a.epub[href$=.epub]").map{it.absUrl("href")}
                .firstOrNull{it.startsWith("https://standardebooks.org/ebooks/") &&
                    !it.contains("_advanced.epub") && !it.contains(".kepub.epub")}
                ?:continue
            val author=book.selectFirst("[property=schema:author]")?.text().orEmpty()
            hits+=CatalogHit(title,"Standard Ebooks",direct,CatalogKind.EPUB,
                safeFilename(title,"epub"),author)
        }
        return hits
    }


    /** Wikimedia prefixsearch avoids index scans of inaccessible book pages.
     * WS Export produces a real EPUB, not a loan or HTML listing. */
    private fun searchWikisource(name:String):List<CatalogHit>{
        val api="https://en.wikisource.org/w/api.php?action=query&list=prefixsearch"+
            "&pssearch="+enc(name)+"&psnamespace=0&pslimit=30&format=json"
        val rows=JSONObject(get(api)).optJSONObject("query")?.optJSONArray("prefixsearch")
            ?:return emptyList()
        val hits=ArrayList<CatalogHit>()
        for(i in 0 until rows.length()){
            val title=rows.optJSONObject(i)?.optString("title").orEmpty()
            if(title.isBlank()||title.contains("/")||title.startsWith("Index:"))continue
            val export="https://ws-export.wmcloud.org/?lang=en&format=epub&page="+enc(title)
            hits+=CatalogHit(title,"Wikisource",export,CatalogKind.EPUB,
                safeFilename(title,"epub"),"Wikimedia WS Export · EPUB")
            if(hits.size>=15)break
        }
        return hits
    }

    private fun searchGutenberg(q:String):List<CatalogHit> =
        gutendex(get("https://gutendex.com/books/?mime_type=application%2Fepub&search="+enc(q)))

    internal fun archiveSearch(json:String):List<Pair<String,String>> {
        val arr=JSONObject(json).optJSONObject("response")?.optJSONArray("docs")
            ?:return emptyList()
        val results=ArrayList<Pair<String,String>>()
        for(i in 0 until minOf(arr.length(),12)) {
            val row=arr.optJSONObject(i)?:continue
            val id=row.optString("identifier")
            val title=row.optString("title").ifBlank{id}.take(180)
            if(id.matches(Regex("[a-zA-Z0-9_.-]{3,150}")) && title.isNotBlank())
                results+=id to title
        }
        return results
    }
    internal fun archiveFiles(json:String,id:String,title:String,games:Boolean):List<CatalogHit> {
        val obj=JSONObject(json)
        val metadata=obj.optJSONObject("metadata")?:return emptyList()
        if(obj.optBoolean("is_restricted") ||
            metadata.optString("access-restricted-item").equals("true",true)) return emptyList()
        val files=obj.optJSONArray("files")?:return emptyList()
        val hits=ArrayList<CatalogHit>()
        for(i in 0 until minOf(files.length(),1000)) {
            val f=files.optJSONObject(i)?:continue
            if(f.optString("private").equals("true",true))continue
            val name=f.optString("name").trim()
            val lower=name.lowercase(Locale.ROOT)
            if(name.startsWith("/")||name.contains('\\')||name.contains("../")||
                lower.endsWith("_lcp.epub")||lower.endsWith(".acsm"))continue
            val kind=when{
                !games && lower.endsWith(".epub")->CatalogKind.EPUB
                games && lower.endsWith(".apk")->CatalogKind.APK
                games && lower.endsWith(".zip")->CatalogKind.GAME_ARCHIVE
                else->continue
            }
            val parts=name.split('/').map{enc(it).replace("+","%20")}
            val url="https://archive.org/download/"+id+"/"+parts.joinToString("/")
            val file=name.substringAfterLast('/')
            val extension=file.substringAfterLast('.', "zip").lowercase().take(6)
            hits+=CatalogHit(title,"Internet Archive",url,kind,
                safeFilename(file,extension),file+" · "+(f.optLong("size")/1024/1024)+" MiB",
                "https://archive.org/services/img/"+id)
            if(hits.size>=6)break
        }
        return hits
    }
    private fun searchArchive(query:String,games:Boolean):List<CatalogHit> {
        val title=query.replace(Regex("[^\\p{L}\\p{N}\\s-]")," ")
            .replace(Regex("\\s+")," ").trim()
        if(title.length<2)return emptyList()
        val q="title:("+title+") AND mediatype:"+(if(games)"software" else "texts")
        val url="https://archive.org/advancedsearch.php?q="+enc(q)+
            "&output=json&rows=12&fl%5B%5D=identifier&fl%5B%5D=title"
        val entries=archiveSearch(get(url))
        val hits=ArrayList<CatalogHit>()
        for((id,name) in entries.take(4)) {
            val metadata=runCatching{get("https://archive.org/metadata/"+id)}.getOrNull()?:continue
            hits+=archiveFiles(metadata,id,name,games)
        }
        return hits
    }
    internal fun torrentRss(xml:String,base:String,source:String):List<CatalogHit> {
        val doc=Jsoup.parse(xml,base,Parser.xmlParser())
        return doc.select("item").take(100).mapNotNull{item->
            val title=item.selectFirst("title")?.text()?.trim().orEmpty()
            val link=item.selectFirst("link")?.text()?.trim().orEmpty().ifBlank{
                item.selectFirst("guid")?.text()?.trim().orEmpty()
            }
            val enclosure=item.selectFirst("enclosure")?.attr("url").orEmpty()
            val selected=when{
                enclosure.startsWith("https://") &&
                    enclosure.substringBefore('?').endsWith(".torrent",true)->enclosure
                SearchRanking.isIndexPage(link)->link
                else->return@mapNotNull null
            }
            if(title.isBlank()||!SearchRanking.validUrl(selected))null
            else CatalogHit(title,source,selected,CatalogKind.TORRENT,"",
                "Torrent metadata; select actual game files before transfer")
        }
    }
    internal fun safeFilename(input:String,extension:String):String {
        val base=input.replace(Regex("[^\\p{L}\\p{N}_. -]"),"_")
            .trim().take(95).ifBlank{"download"}
        return if(base.endsWith("."+extension,true))base else base+"."+extension
    }
    internal fun relevance(query:String,title:String):Int {
        val words=query.lowercase(Locale.ROOT).split(Regex("\\s+")).filter{it.length>1}
        if(words.isEmpty())return 0
        val t=title.lowercase(Locale.ROOT)
        val count=words.count{t.contains(it)}
        return if(count==0)0 else count*20+(if(t.contains(query.lowercase(Locale.ROOT)))100 else 0)
    }

    /** Actual provider cursors for a single explicit book search. The
     * request for each logical page is retained: retrying a failed source
     * neither resets successful sources nor skips its original cursor. */
    internal data class BookRouteResult(
        val hits:List<CatalogHit>, val observed:List<String>, val next:String?,
        val errors:List<String> = emptyList()
    )
    internal fun hitJson(h:CatalogHit)=JSONObject().put("title",h.title).put("source",h.source)
        .put("url",h.url).put("kind",h.kind.name).put("filename",h.filename).put("details",h.details).put("cover",h.coverUrl)
    internal fun parseHit(j:JSONObject)=CatalogHit(j.getString("title"),j.getString("source"),j.getString("url"),
        CatalogKind.valueOf(j.getString("kind")),j.getString("filename"),j.getString("details"),j.getString("cover"))
    private fun stringList(a:JSONArray):List<String> = (0 until a.length()).map{a.getString(it)}
    private fun hitList(a:JSONArray):List<CatalogHit> = (0 until a.length()).map{parseHit(a.getJSONObject(it))}
    private fun nullable(j:JSONObject,key:String):String?=if(j.isNull(key))null else j.getString(key)
    private fun resultJson(r:BookRouteResult)=JSONObject().put("hits",JSONArray(r.hits.map(::hitJson)))
        .put("observed",JSONArray(r.observed)).put("next",r.next?:JSONObject.NULL).put("errors",JSONArray(r.errors))
    private fun parseResult(j:JSONObject)=BookRouteResult(hitList(j.getJSONArray("hits")),stringList(j.getJSONArray("observed")),
        nullable(j,"next"),stringList(j.getJSONArray("errors")))
    internal class BookPages(
        private val query:String,
        retained:JSONObject?=null,
        private val checkpoint:(JSONObject)->Unit={},
        private val fetch:(String,String)->BookRouteResult
    ){
        private data class Route(var cursor:String?="1",var blocked:Int?=null,
            val seen:MutableSet<String> = linkedSetOf(),val pages:MutableSet<String> = linkedSetOf())
        private data class LogicalPage(
            val requests:Map<String,String>,
            val results:MutableMap<String,BookRouteResult> = linkedMapOf(),
            val failures:MutableMap<String,List<String>> = linkedMapOf()
        )
        private val routes=linkedMapOf("Internet Archive" to Route(),"Project Gutenberg" to Route(),
            "Standard Ebooks" to Route(),"Wikisource" to Route())
        private val history=linkedMapOf<Int,LogicalPage>()
        init{
            if(retained!=null){
                check(retained.getInt("version")==1&&retained.getString("query")==query){"Book search checkpoint belongs to another request"}
                val routeRows=retained.getJSONObject("routes")
                check(routeRows.keys().asSequence().toSet()==routes.keys)
                for((id,r) in routes){
                    val j=routeRows.getJSONObject(id)
                    r.cursor=nullable(j,"cursor");r.blocked=if(j.isNull("blocked"))null else j.getInt("blocked")
                    r.seen.addAll(stringList(j.getJSONArray("seen")));r.pages.addAll(stringList(j.getJSONArray("fingerprints")))
                }
                val entries=retained.getJSONArray("history")
                for(i in 0 until entries.length()){
                    val row=entries.getJSONObject(i);check(row.getInt("page")==i)
                    val requests=row.getJSONObject("requests")
                    val requested=requests.keys().asSequence().associateWith{requests.getString(it)}
                    check(requested.keys.all{it in routes})
                    val result=row.getJSONObject("results");val failure=row.getJSONObject("failures")
                    val results=result.keys().asSequence().associateWith{parseResult(result.getJSONObject(it))}
                    val failures=failure.keys().asSequence().associateWith{stringList(failure.getJSONArray(it))}
                    check(results.keys.all{it in requested}&&failures.keys.all{it in requested})
                    history[i]=LogicalPage(requested,results.toMutableMap(),failures.toMutableMap())
                }
                for((id,r) in routes){
                    val blocked=r.blocked
                    if(blocked!=null)check(history[blocked]?.requests?.get(id)==r.cursor&&id in history.getValue(blocked).failures)
                }
            }
        }
        @Synchronized fun snapshot():JSONObject{
            val routeRows=JSONObject()
            for((id,r) in routes)routeRows.put(id,JSONObject().put("cursor",r.cursor?:JSONObject.NULL)
                .put("blocked",r.blocked?:JSONObject.NULL).put("seen",JSONArray(r.seen.toList()))
                .put("fingerprints",JSONArray(r.pages.toList())))
            val pages=JSONArray()
            for((number,p) in history){
                val results=JSONObject();p.results.forEach{(id,r)->results.put(id,resultJson(r))}
                val errors=JSONObject();p.failures.forEach{(id,r)->errors.put(id,JSONArray(r))}
                pages.put(JSONObject().put("page",number).put("requests",JSONObject(p.requests))
                    .put("results",results).put("failures",errors))
            }
            return JSONObject().put("version",1).put("query",query).put("routes",routeRows).put("history",pages)
        }
        @Synchronized fun page(number:Int):CatalogOutcome{
            require(number in 0..1000)
            val state=history[number]?:run{
                require(number==history.size){"Search pages must be requested in sequence"}
                val selected=routes.mapNotNull{(id,r)->r.cursor?.takeIf{r.blocked==null}?.let{id to it}}.toMap()
                LogicalPage(selected).also{p->
                    history[number]=p
                    for(id in selected.keys){
                        routes.getValue(id).blocked=number
                        p.failures[id]=listOf("Provider request pending")
                    }
                    checkpoint(snapshot())
                }
            }
            val missing=state.requests.filterKeys{it !in state.results||it in state.failures}
            if(missing.isNotEmpty()){
                val pool=Executors.newFixedThreadPool(missing.size)
                val completed=ExecutorCompletionService<Pair<String,Result<BookRouteResult>>>(pool)
                val pending=missing.keys.toMutableSet()
                val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(32)
                try{
                    for((id,cursor) in missing)completed.submit(Callable{id to runCatching{fetch(id,cursor)}})
                    while(pending.isNotEmpty()){
                        val remaining=deadline-System.nanoTime()
                        if(remaining<=0)break
                        val answer=completed.poll(remaining,TimeUnit.NANOSECONDS)?:break
                        val (id,result)=answer.get();pending.remove(id)
                        val route=requireNotNull(routes[id])
                        val requested=requireNotNull(missing[id])
                        result.onSuccess{value->
                            val fingerprint=SearchRoutePage.observed(id,value.next!=null,value.observed).fingerprint
                            val problems=value.errors.toMutableList()
                            if(value.next!=null&&(value.next==requested||value.next in route.seen||
                                fingerprint in route.pages))problems+="Repeated provider continuation; coverage incomplete"
                            val previous=state.results[id]
                            // Preserve valid detail resolutions from partial
                            // responses, while refusing to advance the source
                            // until all listed rows have been accounted for.
                            state.results[id]=value.copy(hits=mergeBookHits(previous?.hits.orEmpty()+value.hits,query))
                            if(problems.isEmpty()){
                                state.failures.remove(id)
                                route.seen.add(requested);route.pages.add(fingerprint)
                                route.cursor=value.next;route.blocked=null
                            }else{
                                state.failures[id]=problems;route.blocked=number
                            }
                        }.onFailure{error->
                            state.failures[id]=listOf((error.message?:error.javaClass.simpleName).take(240))
                            route.blocked=number
                        }
                        checkpoint(snapshot())
                    }
                    for(id in pending){
                        state.failures[id]=listOf("Catalogue deadline exceeded")
                        routes.getValue(id).blocked=number
                    }
                    checkpoint(snapshot())
                }finally{pool.shutdownNow()}
            }
            val errors=state.failures.flatMap{(id,messages)->messages.map{"$id: $it"}}
            val observed=state.results.map{(id,result)->
                SearchRoutePage.observed(id,result.next!=null&&id !in state.failures,result.observed,id)
            }
            return CatalogOutcome(mergeBookHits(state.results.values.flatMap{it.hits},query),errors,
                state.requests.size,state.results.size,routes.values.any{it.cursor!=null&&it.blocked==null},observed)
        }
    }
    private fun mergeBookHits(hits:List<CatalogHit>,query:String):List<CatalogHit> = hits
        .filter{it.kind==CatalogKind.EPUB&&SearchExactness.matches(query,it.title+" "+it.details)}
        .distinctBy{SearchRanking.canonicalKey(it.url)}
        .sortedWith(compareByDescending<CatalogHit>{relevance(query,it.title+" "+it.details)}.thenBy{it.source})

    private fun numericCursor(cursor:String):Int = cursor.toInt().also{require(it>=1)}
    private fun queryParams(uri:URI):Map<String,String> {
        val pairs=uri.rawQuery.orEmpty().split('&').filter{it.isNotEmpty()}.map{
            java.net.URLDecoder.decode(it.substringBefore('='),"UTF-8") to
                java.net.URLDecoder.decode(it.substringAfter('=',""),"UTF-8")
        }
        require(pairs.map{it.first}.distinct().size==pairs.size){"Ambiguous provider cursor"}
        return pairs.toMap()
    }
    /** Accept actual next-link evidence, but reconstruct the next request
     * from the original query and known host. Never forward a provider-
     * supplied arbitrary address or an unrelated query. */
    internal fun nextBookPage(raw:String,host:String,path:String,queryKey:String,query:String,current:Int):String?{
        if(raw.isBlank()||raw=="null")return null
        val uri=URI(raw)
        require(uri.scheme=="https"&&uri.host==host&&uri.path.trimEnd('/')==path.trimEnd('/')&&
            uri.userInfo==null&&uri.port in setOf(-1,443)&&uri.fragment==null){"Invalid provider continuation address"}
        val params=queryParams(uri)
        require(params[queryKey]==query){"Provider continuation changed the query"}
        val next=params["page"]?.toIntOrNull()?:error("Provider continuation lacks page number")
        require(next>current){"Provider continuation did not advance"}
        return next.toString()
    }

    private fun gutenbergPage(query:String,cursor:String):BookRouteResult{
        val page=numericCursor(cursor)
        val address="https://gutendex.com/books/?mime_type=application%2Fepub&search="+enc(query)+"&page="+page
        val payload=get(address);val doc=JSONObject(payload)
        val rows=doc.getJSONArray("results")
        val ids=(0 until rows.length()).map{rows.getJSONObject(it).getInt("id")}
        require(ids.all{it>0}&&ids.distinct().size==ids.size){"Invalid Gutenberg catalogue identities"}
        val next=nextBookPage(if(doc.isNull("next"))"" else doc.optString("next"),
            "gutendex.com","/books/","search",query,page)
        return BookRouteResult(gutendex(payload),ids.map{"https://gutendex.com/books/$it"},next)
    }

    private fun wikiPage(query:String,cursor:String):BookRouteResult{
        // The continuation token and offset come from the API, rather than
        // guessing that a filtered response contains no further results.
        val continuation=if(cursor=="1")null else JSONObject(cursor)
        val offset=continuation?.getInt("psoffset")?:0
        require(offset>=0)
        val base="https://en.wikisource.org/w/api.php?action=query&list=prefixsearch"+
            "&pssearch="+enc(query)+"&psnamespace=0&pslimit=30&format=json"
        val address=if(continuation==null)base else base+"&psoffset="+offset+
            "&continue="+enc(continuation.getString("continue"))
        val doc=JSONObject(get(address))
        if(doc.has("error"))error("Wikisource: "+doc.getJSONObject("error").optString("code","API error"))
        val rows=doc.getJSONObject("query").getJSONArray("prefixsearch")
        val hits=ArrayList<CatalogHit>();val observed=ArrayList<String>()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i);val id=row.getLong("pageid")
            require(id>0);observed+="https://en.wikisource.org/?curid=$id"
            val title=row.optString("title").trim()
            if(title.isBlank()||title.contains("/")||title.startsWith("Index:"))continue
            val export="https://ws-export.wmcloud.org/?lang=en&format=epub&page="+enc(title)
            hits+=CatalogHit(title,"Wikisource",export,CatalogKind.EPUB,safeFilename(title,"epub"),"Wikimedia WS Export · EPUB")
        }
        val next=doc.optJSONObject("continue")?.let{
            val n=it.getInt("psoffset");val token=it.getString("continue")
            require(n>offset&&token.length<=4096){"Invalid Wikisource continuation"}
            JSONObject().put("psoffset",n).put("continue",token).toString()
        }
        return BookRouteResult(hits,observed,next)
    }

    /** Resolve every admitted listing row, preserving successful detail
     * resolutions and returning explicit failures for unresolved rows. */
    private fun <T> resolveDetails(items:List<T>,label:(T)->String,load:(T)->List<CatalogHit>):Pair<List<CatalogHit>,List<String>>{
        if(items.isEmpty())return emptyList<CatalogHit>() to emptyList()
        val pool=Executors.newFixedThreadPool(minOf(4,items.size))
        val work=ExecutorCompletionService<Pair<Int,Result<List<CatalogHit>>>>(pool)
        val pending=items.indices.toMutableSet()
        val hits=ArrayList<CatalogHit>();val errors=ArrayList<String>()
        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(18)
        try{
            items.forEachIndexed{i,item->work.submit(Callable{i to runCatching{load(item)}})}
            while(pending.isNotEmpty()){
                val remaining=deadline-System.nanoTime();if(remaining<=0)break
                val completed=work.poll(remaining,TimeUnit.NANOSECONDS)?:break
                val (i,result)=completed.get();pending.remove(i)
                result.onSuccess{hits+=it}.onFailure{errors+=label(items[i])+": "+(it.message?:it.javaClass.simpleName).take(150)}
            }
            pending.forEach{errors+=label(items[it])+": detail resolution exceeded deadline"}
        }finally{pool.shutdownNow()}
        return hits to errors
    }

    private fun standardPage(query:String,cursor:String):BookRouteResult{
        val page=numericCursor(cursor)
        val address="https://standardebooks.org/ebooks?per-page=8&query="+enc(query)+"&page="+page
        val doc=Jsoup.parse(get(address),address)
        data class Listing(val url:String,val title:String,val author:String)
        val rows=doc.select("ol.ebooks-list li[typeof=schema:Book]").mapNotNull{book->
            val url=book.selectFirst("a[property=schema:url]")?.absUrl("href").orEmpty()
            val uri=runCatching{URI(url)}.getOrNull()
            if(uri?.scheme!="https"||uri.host!="standardebooks.org"||!uri.path.startsWith("/ebooks/")||
                uri.userInfo!=null||uri.port !in setOf(-1,443))return@mapNotNull null
            val title=book.selectFirst("[property=schema:name]")?.text()?.trim().orEmpty()
                .ifBlank{book.selectFirst("h3,h4")?.text()?.trim().orEmpty()}
            if(title.isBlank())return@mapNotNull null
            Listing(url,title,book.selectFirst("[property=schema:author]")?.text().orEmpty())
        }.distinctBy{it.url}
        require(rows.isNotEmpty()||doc.selectFirst("ol.ebooks-list,nav.pagination")!=null||
            doc.text().contains("No ebooks",ignoreCase=true)){"Standard Ebooks catalogue structure unavailable"}
        val (hits,errors)=resolveDetails(rows,{it.title}){row->
            val detail=Jsoup.parse(get(row.url),row.url)
            val direct=detail.select("a.epub[href$=.epub]").map{it.absUrl("href")}
                .firstOrNull{it.startsWith("https://standardebooks.org/ebooks/")&&
                    !it.contains("_advanced.epub")&&!it.contains(".kepub.epub")}
            if(direct==null)error("No eligible EPUB link in edition response")
            listOf(CatalogHit(row.title,"Standard Ebooks",direct,CatalogKind.EPUB,safeFilename(row.title,"epub"),row.author))
        }
        val raw=doc.selectFirst("nav.pagination a[rel=next][href]")?.absUrl("href").orEmpty()
        val next=nextBookPage(raw,"standardebooks.org","/ebooks","query",query,page)
        return BookRouteResult(hits,rows.map{it.url},next,errors)
    }

    private fun archivePage(query:String,cursor:String):BookRouteResult{
        val page=numericCursor(cursor);val size=8
        val title=query.replace(Regex("[^\\p{L}\\p{N}\\s-]")," ").replace(Regex("\\s+")," ").trim()
        require(title.length>=2){"Title cannot be searched by this catalogue"}
        val q="title:("+title+") AND mediatype:texts"
        val address="https://archive.org/advancedsearch.php?q="+enc(q)+
            "&output=json&rows="+size+"&page="+page+"&sort%5B%5D=identifier%20asc&fl%5B%5D=identifier&fl%5B%5D=title"
        val payload=get(address);val doc=JSONObject(payload).getJSONObject("response")
        val count=doc.getLong("numFound");val raw=doc.getJSONArray("docs")
        val entries=archiveSearch(payload)
        require(entries.size==raw.length()){"Internet Archive returned malformed or unsupported record identities"}
        val (hits,errors)=resolveDetails(entries,{it.first}){(id,name)->
            archiveFiles(get("https://archive.org/metadata/"+id),id,name,false)
        }
        val more=page.toLong()*size<count
        val problems=errors.toMutableList()
        // Advanced Search's sorted pagination is limited to 10,000 rows.
        // Do not label the remaining range as exhausted.
        if(more&&page.toLong()*size>=10000L)problems+="Provider advanced-search limit reached; refine query"
        val next=if(more&&page.toLong()*size<10000L)(page+1).toString()else null
        return BookRouteResult(hits,entries.map{"https://archive.org/details/"+it.first},next,problems)
    }

    private fun bookPages(query:String,retained:JSONObject?=null,checkpoint:(JSONObject)->Unit={})=
        BookPages(query,retained,checkpoint){id,cursor->
        when(id){
            "Internet Archive"->archivePage(query,cursor)
            "Project Gutenberg"->gutenbergPage(query,cursor)
            "Standard Ebooks"->standardPage(query,cursor)
            "Wikisource"->wikiPage(query,cursor)
            else->error("Unknown book catalogue route")
        }
    }
    private data class BookSession(val pages:BookPages,var used:Long)
    private val bookLock=Any()
    private val bookSessions=LinkedHashMap<Triple<String,String,Boolean>,BookSession>(8,.75f,true)
    private fun searchBooks(query:String,page:Int,session:String?,engine:NexusPublicSearchJournal.Engine?):CatalogOutcome{
        val title=query.trim()
        require(title.length in 2..180&&page in 0..1000)
        if(engine!=null)return bookPages(title,engine.read("books")){state->engine.save("books",state)}.page(page)
        val key=Triple(title,session.orEmpty(),false)
        val now=System.nanoTime()
        val selected=synchronized(bookLock){
            bookSessions.entries.removeAll{now-it.value.used>=TimeUnit.MINUTES.toNanos(10)}
            val existing=bookSessions[key]
            if(existing!=null){
                existing.used=now;existing
            }else if(page==0){
                BookSession(bookPages(title),now).also{bookSessions[key]=it
                    while(bookSessions.size>8)bookSessions.remove(bookSessions.keys.first())}
            }else null
        }?:return CatalogOutcome(emptyList(),listOf("Provider search session expired. Refresh the first page."),0,0)
        return selected.pages.page(page)
    }

    private data class Snapshot(val outcome:CatalogOutcome,val created:Long)
    private val pageLock=Any()
    private val pageSnapshots=LinkedHashMap<Pair<String,Boolean>,Snapshot>(8,.75f,true)
    private const val PAGE_SIZE=30
    internal fun pageSlice(outcome:CatalogOutcome,page:Int):CatalogOutcome{
        require(page in 0..1000)
        val first=page*PAGE_SIZE
        return outcome.copy(
            hits=outcome.hits.drop(first).take(PAGE_SIZE),
            hasMore=first+PAGE_SIZE<outcome.hits.size,
            // An unavailable search is not an authoritative empty catalogue.
            totalHits=if(outcome.successful==0&&outcome.hits.isEmpty())outcome.totalHits
                else outcome.hits.size
        )
    }

    /** Stable pagination over the actual bounded provider snapshot. Providers
     * that only expose a single search response are never queried repeatedly
     * under a fake next-page parameter. An expired snapshot must be refreshed. */
    fun searchPage(query:String,games:Boolean,page:Int,session:String?=null):CatalogOutcome=
        searchPage(query,games,page,session,null)
    internal fun searchPage(query:String,games:Boolean,page:Int,session:String?,
                            engine:NexusPublicSearchJournal.Engine?):CatalogOutcome{
        require(page in 0..1000)
        if(!games)return searchBooks(query,page,session,engine)
        if(engine!=null){
            val old=engine.read("games")?.let{j->
                check(j.getInt("version")==1&&j.getString("query")==query)
                CatalogOutcome(hitList(j.getJSONArray("hits")),stringList(j.getJSONArray("errors")),
                    j.getInt("searched"),j.getInt("successful"))
            }
            val outcome=if(old==null||page==0&&old.failures.isNotEmpty()){
                check(page==0){"Original torrent catalogue request is not retained"}
                val next=search(query,true)
                val hits=MultiTorrentSearch.mergeExactResults(old?.hits.orEmpty()+next.hits)
                CatalogOutcome(hits,next.failures,maxOf(old?.searched?:0,next.searched),maxOf(old?.successful?:0,next.successful)).also{result->
                    engine.save("games",JSONObject().put("version",1).put("query",query)
                        .put("hits",JSONArray(result.hits.map(::hitJson))).put("errors",JSONArray(result.failures))
                        .put("searched",result.searched).put("successful",result.successful))
                }
            }else old
            val result=pageSlice(outcome,page)
            return if(page==0)result else result.copy(failures=emptyList())
        }
        val key=query.trim() to games
        val now=System.nanoTime()
        val outcome=if(page==0){
            search(key.first,games).also{result->
                synchronized(pageLock){
                    pageSnapshots[key]=Snapshot(result,System.nanoTime())
                    while(pageSnapshots.size>8)pageSnapshots.remove(pageSnapshots.keys.first())
                }
            }
        }else synchronized(pageLock){
            pageSnapshots[key]?.takeIf{now-it.created<TimeUnit.MINUTES.toNanos(10)}?.outcome
        }?:return CatalogOutcome(emptyList(),listOf("Search snapshot expired. Refresh the first page."),0,0)
        return pageSlice(outcome,page)
    }

    fun search(query:String,games:Boolean):CatalogOutcome {
        val title=query.trim()
        require(title.length in 2..180){"Enter a title (2–180 characters)"}
        if(games){
            // The canonical torrent engine already searches Nyaa and Sukebei
            // independently. Do not query them twice or discard partial errors.
            val report=MultiTorrentSearch.searchDetailed(title)
            return CatalogOutcome(report.hits,report.failures,report.searched,report.successful)
        }
        return bookPages(title).page(0)
    }
}
