package com.azrael.pixivdumpsync

import org.json.JSONObject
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
    val successful:Int=searched,val hasMore:Boolean=false)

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
    private data class Snapshot(val outcome:CatalogOutcome,val created:Long)
    private val pageLock=Any()
    private val pageSnapshots=LinkedHashMap<Pair<String,Boolean>,Snapshot>(8,.75f,true)
    private const val PAGE_SIZE=30
    internal fun pageSlice(outcome:CatalogOutcome,page:Int):CatalogOutcome{
        require(page in 0..1000)
        val first=page*PAGE_SIZE
        return outcome.copy(
            hits=outcome.hits.drop(first).take(PAGE_SIZE),
            hasMore=first+PAGE_SIZE<outcome.hits.size
        )
    }

    /** Stable pagination over the actual bounded provider snapshot. Providers
     * that only expose a single search response are never queried repeatedly
     * under a fake next-page parameter. An expired snapshot must be refreshed. */
    fun searchPage(query:String,games:Boolean,page:Int):CatalogOutcome{
        require(page in 0..1000)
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
        require(title.length in 2..150){"Enter a title (2–150 characters)"}
        if(games){
            // The canonical torrent engine already searches Nyaa and Sukebei
            // independently. Do not query them twice or discard partial errors.
            val report=MultiTorrentSearch.searchDetailed(title)
            return CatalogOutcome(report.hits,report.failures,report.searched,report.successful)
        }
        val providers: List<Pair<String, () -> List<CatalogHit>>> =
            listOf("Internet Archive" to {searchArchive(title,false)},
                "Project Gutenberg" to {searchGutenberg(title)},
                "Standard Ebooks" to {searchStandardEbooks(title)},
                "Wikisource" to {searchWikisource(title)})
        val pool=Executors.newFixedThreadPool(providers.size)
        val work=ExecutorCompletionService<Pair<List<CatalogHit>,String?>>(pool)
        val outstanding=linkedMapOf<java.util.concurrent.Future<Pair<List<CatalogHit>,String?>>,String>()
        val all=ArrayList<CatalogHit>()
        val failures=ArrayList<String>()
        var completed=0
        var successful=0
        // One deadline across every publisher, not 50 seconds multiplied
        // by the number of results still outstanding. Preserve every fast
        // completed provider result even when a different source hangs.
        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(32)
        try {
            for((name,fn) in providers){
                val future=work.submit(Callable{
                    try{fn() to null}
                    catch(e:Exception){emptyList<CatalogHit>() to (name+": "+(e.message?:e.javaClass.simpleName))}
                })
                outstanding[future]=name
            }
            fun consume(future:java.util.concurrent.Future<Pair<List<CatalogHit>,String?>>){
                val name=outstanding.remove(future)?:return
                completed++
                try{
                    val (hits,error)=future.get()
                    all+=hits
                    if(error!=null)failures+=error else successful++
                }catch(interrupted:InterruptedException){throw interrupted}
                catch(error:Exception){failures+=name+": "+(error.cause?.message?:error.message?:error.javaClass.simpleName)}
            }
            while(completed<providers.size){
                val remaining=deadline-System.nanoTime()
                if(remaining<=0L)break
                val future=work.poll(remaining,TimeUnit.NANOSECONDS)?:break
                consume(future)
            }
            for(future in outstanding.keys.toList()){
                if(future.isDone&&!future.isCancelled)consume(future)
            }
            outstanding.forEach{(future,name)->
                failures+=name+": catalogue deadline exceeded"
                future.cancel(true)
            }
        }finally{pool.shutdownNow()}
        val results=all.filter{if(games)it.kind==CatalogKind.TORRENT else
            it.kind==CatalogKind.EPUB}
            .filter{SearchExactness.matches(title,it.title+" "+(if(games)"" else it.details))}
            .filter{!games || !GameTorrentPolicy.clearlyNonGameTitle(it.title)}
            .distinctBy{if(it.url.startsWith("magnet:?"))it.url.substringAfter("urn:btih:").substringBefore("&").uppercase() else SearchRanking.canonicalKey(it.url)}
            .sortedWith(compareByDescending<CatalogHit>{relevance(title,it.title+" "+(if(games)"" else it.details))}
                .thenBy{it.source}).take(100)
        return CatalogOutcome(results,failures,completed,successful)
    }
}
