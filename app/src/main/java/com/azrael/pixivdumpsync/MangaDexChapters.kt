package com.azrael.pixivdumpsync

import org.json.JSONObject
import android.content.Context
import com.asterion.videoflow.NetworkRoute
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * English MangaDex series and chapter originals through its published v5 API.
 * No HTML thumbnail guessing, translation substitutions or preview pages.
 *
 * Chapter media is selected ONLY by MangaDex's /at-home/server/<chapter-id>
 * manifest, keeping the publisher's exact ordered, full-resolution data[].
 * No downloader queue, user data, local files or signed URL is modified here.
 */
internal object MangaDexChapters {
    private const val API="https://api.mangadex.org"
    private val uuid=Regex(
        """(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"""
    )
    private val manga=Regex(
        """^/title/([0-9a-fA-F-]{36})(?:/[a-zA-Z0-9._~-]+)?/?$"""
    )
    private val chapter=Regex(
        """^/chapter/([0-9a-fA-F-]{36})/?$"""
    )
    private val name=Regex("""[A-Za-z0-9._~-]{5,210}""")
    private val hash=Regex("""[a-fA-F0-9]{16,128}""")
    @Volatile private var lastRequestMs=0L
    private val throttle=Any()

    private fun path(url:String):String?=runCatching{
        val u=URI(url)
        val host=u.host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.")
        if(u.scheme!="https" || host!="mangadex.org" || u.port !in setOf(-1,443) ||
            u.userInfo!=null || u.fragment!=null || u.query!=null)
            null else u.path
    }.getOrNull()

    fun isSeries(url:String):Boolean=path(url)?.let{p->
        manga.matchEntire(p)?.groupValues?.getOrNull(1)?.let{uuid.matches(it)}
    }==true

    fun isReader(url:String):Boolean=path(url)?.let{p->
        chapter.matchEntire(p)?.groupValues?.getOrNull(1)?.let{uuid.matches(it)}
    }==true

    internal fun mangaId(url:String):String {
        require(isSeries(url)){"Select a specific MangaDex title"}
        return requireNotNull(manga.matchEntire(path(url).orEmpty()))
            .groupValues[1].lowercase(Locale.ROOT)
    }
    internal fun chapterId(url:String):String {
        require(isReader(url)){"Select a specific MangaDex chapter"}
        return requireNotNull(chapter.matchEntire(path(url).orEmpty()))
            .groupValues[1].lowercase(Locale.ROOT)
    }

    data class TitleHit(val title:String,val url:String,val cover:String,val creators:List<String>)
    data class TitlePage(val titles:List<TitleHit>,val hasMore:Boolean)
    private const val TITLE_PAGE_SIZE=24

    fun searchTitles(term:String,page:Int):TitlePage{
        require(page>=0)
        val offset=page.toLong()*TITLE_PAGE_SIZE
        val title=URLEncoder.encode(term,"UTF-8").replace(".","%2E")
        val result=json("/manga?limit=$TITLE_PAGE_SIZE&offset=$offset&title=$title"+
            "&order%5Brelevance%5D=desc&availableTranslatedLanguage%5B%5D=en"+
            "&includes%5B%5D=cover_art&includes%5B%5D=author&includes%5B%5D=artist")
        return parseTitles(result,offset)
    }

    internal fun parseTitles(result:JSONObject,offset:Long):TitlePage{
        require(result.optString("result")=="ok"){"MangaDex title search unavailable"}
        val records=result.getJSONArray("data")
        val total=result.optLong("total",-1)
        require(total>=0&&result.optLong("offset",-1)==offset&&records.length()<=TITLE_PAGE_SIZE&&
            (records.length()==0&&offset>=total||records.length()>0&&total-offset>=records.length())){
            "MangaDex returned an incomplete or changed title page"
        }
        val titles=buildList{
            for(i in 0 until records.length()){
                val record=records.optJSONObject(i)?:continue
                val id=record.optString("id")
                if(record.optString("type")!="manga"||!uuid.matches(id))continue
                val attributes=record.optJSONObject("attributes")?:continue
                val names=attributes.optJSONObject("title")?:continue
                val title=names.optString("en")
                    .ifBlank{names.optString(attributes.optString("originalLanguage"))}
                    .ifBlank{names.keys().asSequence().map{names.optString(it)}.firstOrNull{it.isNotBlank()}.orEmpty()}
                if(title.isBlank())continue
                val relationships=record.optJSONArray("relationships")?:org.json.JSONArray()
                var cover=""
                val creators=linkedSetOf<String>()
                for(j in 0 until relationships.length()){
                    val relation=relationships.optJSONObject(j)?:continue
                    val metadata=relation.optJSONObject("attributes")?:continue
                    when(relation.optString("type")){
                        "cover_art"->{
                            val file=metadata.optString("fileName")
                            if(name.matches(file)&&!file.contains("..")){
                                cover="https://uploads.mangadex.org/covers/$id/$file.256.jpg"
                            }
                        }
                        "author","artist"->metadata.optString("name").takeIf{it.isNotBlank()}?.let(creators::add)
                    }
                }
                add(TitleHit(title.take(220),"https://mangadex.org/title/$id",cover,creators.toList()))
            }
        }
        return TitlePage(titles,records.length()>0&&offset+records.length()<total)
    }

    /** HTTP is restricted to the MangaDex API, with bounded responses. */
    private fun json(route:String,limit:Int=3_000_000,binding:NetworkRoute.AcquisitionBinding?=null):JSONObject {
        require(route.startsWith("/") && !route.startsWith("//") &&
            !route.contains("..") && !route.contains('\n'))
        synchronized(throttle){
            val gap=System.currentTimeMillis()-lastRequestMs
            if(gap in 0..349)Thread.sleep(350-gap)
            lastRequestMs=System.currentTimeMillis()
        }
        val conn=(binding?.open(API+route)?:URL(API+route).openConnection() as HttpURLConnection).apply{
            instanceFollowRedirects=false
            connectTimeout=12_000
            readTimeout=25_000
            setRequestProperty("Accept","application/json")
            setRequestProperty("User-Agent","AsterionDownloader/1.3 (Android; MangaDex English reader)")
        }
        try {
            val code=conn.responseCode
            if(code!=200)
                throw java.io.IOException("MangaDex API HTTP $code")
            val contentType=conn.contentType.orEmpty()
            require(contentType.startsWith("application/json",true)){
                "MangaDex API returned HTML, not a chapter manifest"
            }
            val bytes=conn.inputStream.use{stream->
                val output=java.io.ByteArrayOutputStream()
                val buffer=ByteArray(16*1024)
                while(true){
                    val count=stream.read(buffer)
                    if(count<0)break
                    require(output.size()+count<=limit){
                        "MangaDex API response exceeds bounded JSON size"
                    }
                    output.write(buffer,0,count)
                }
                output.toByteArray()
            }
            binding?.checkCurrent()
            val body=JSONObject(String(bytes,Charsets.UTF_8))
            require(body.optString("result")=="ok"){
                "MangaDex API did not verify the request"
            }
            return body
        }finally{conn.disconnect()}
    }

    internal fun parseFeed(response:JSONObject):List<ChapterLink> {
        require(response.optString("result")=="ok"){
            "MangaDex API did not validate the English chapter listing"
        }
        val entries=response.optJSONArray("data")
            ?:error("MangaDex did not provide its chapter list")
        val found=LinkedHashMap<String,ChapterLink>()
        for(i in 0 until entries.length()){
            val row=entries.optJSONObject(i)?:continue
            val id=row.optString("id")
            if(!uuid.matches(id))continue
            val attr=row.optJSONObject("attributes")?:continue
            if(attr.optString("translatedLanguage")!="en")continue
            if(!attr.isNull("externalUrl")&&attr.optString("externalUrl").isNotBlank())continue
            val number=attr.optString("chapter").take(25)
                .takeIf{it.matches(Regex("""\d{1,5}(?:\.\d{1,4})?"""))}
            val volume=attr.optString("volume").take(16)
                .takeIf{it.matches(Regex("""\d{1,4}(?:\.\d{1,4})?"""))}
            val label=buildString{
                if(volume!=null)append("Volume $volume · ")
                if(number!=null)append("Chapter $number")
                else append("Unnumbered chapter")
                val title=if(attr.isNull("title"))"" else attr.optString("title").trim().take(110)
                if(title.isNotEmpty())append(" · ").append(title)
            }
            val address="https://mangadex.org/chapter/"+id.lowercase(Locale.ROOT)
            found.putIfAbsent(address,ChapterLink(address,label,attr.optInt("pages",0).takeIf{it>0}))
        }
        return found.values.toList()
    }

    /** Keep the offset, count, language and exact publisher membership
     * coherent across pages. A shifted or partial feed is not a complete
     * English title. External chapters cannot be filled with a preview. */
    internal fun enumerate(id:String,stop:()->Boolean,load:(Long,Int)->JSONObject):List<ChapterLink>{
        require(uuid.matches(id))
        val found=LinkedHashMap<String,ChapterLink>()
        val allowance=ChapterInventory.Allowance()
        val limit=100
        var offset=0L
        var expected:Long?=null
        while(true){
            if(stop()||Thread.currentThread().isInterrupted)
                throw java.util.concurrent.CancellationException("Archive paused")
            val page=load(offset,limit)
            val data=page.optJSONArray("data")?:error("MangaDex returned an incomplete chapter page")
            val returned=data.length()
            val total=page.optLong("total",-1L)
            require(total>=0L&&page.optLong("offset",-1L)==offset&&returned<=limit&&
                total-offset>=returned&&(expected==null||expected==total)){
                "MangaDex chapter inventory changed during pagination; retry this title"
            }
            expected=total
            for(i in 0 until returned){
                val row=data.getJSONObject(i)
                require(row.optString("type")=="chapter"){"MangaDex returned a non-chapter feed item"}
                val relationships=row.optJSONArray("relationships")
                if(relationships!=null){
                    val bindings=buildSet{
                        for(n in 0 until relationships.length()){
                            val rel=relationships.getJSONObject(n)
                            if(rel.optString("type")=="manga")add(rel.optString("id").lowercase(Locale.ROOT))
                        }
                    }
                    require(bindings.isEmpty()||bindings==setOf(id)){"MangaDex feed belongs to another title"}
                }
                val attr=row.getJSONObject("attributes")
                require(attr.optString("translatedLanguage")=="en"){
                    "MangaDex returned a different language; refusing a mixed edition"
                }
                require(attr.isNull("externalUrl")||attr.optString("externalUrl").isBlank()){
                    "MangaDex lists an externally hosted chapter; complete English archive unavailable"
                }
                require(!attr.has("pages")||attr.optInt("pages",0)>0){
                    "MangaDex lists a chapter without accessible pages"
                }
            }
            val parsed=parseFeed(page)
            require(parsed.size==returned){"Incomplete or duplicate chapter identities in the MangaDex feed"}
            for(item in parsed){
                allowance.add(item.url,item.title)
                require(found.putIfAbsent(item.url,item)==null){
                    "MangaDex repeated a chapter across pages; retry this title"
                }
            }
            offset=Math.addExact(offset,returned.toLong())
            if(offset==total)break
            require(returned>0){"MangaDex pagination ended before all English chapters were enumerated"}
        }
        require(found.isNotEmpty()){"MangaDex title has no publicly readable English chapters"}
        return ChapterScraper.sort(found.values.toList())
    }

    fun chapters(seriesUrl:String,stop:()->Boolean={false},context:Context?=null):List<ChapterLink>{
        val id=mangaId(seriesUrl)
        val binding=context?.let{NetworkRoute.bindAcquisition(it,seriesUrl,API)}
        return enumerate(id,stop){offset,limit->
            json("/manga/$id/feed?translatedLanguage%5B%5D=en&"+
                "order%5Bchapter%5D=asc&limit=$limit&offset=$offset",binding=binding)
        }
    }

    /** Require the exact original-resolution filenames in the selected
     * chapter manifest. A dataSaver[] rendition is NOT a full original.
     */
    internal fun parseAtHome(response:JSONObject):List<String>{
        require(response.optString("result")=="ok"){
            "MangaDex did not verify the original chapter manifest"
        }
        val base=response.optString("baseUrl").trimEnd('/')
        val remote=URI(base)
        val h=remote.host.orEmpty().lowercase(Locale.ROOT)
        require(remote.scheme=="https" && remote.port in setOf(-1,443) && remote.userInfo==null &&
            remote.query==null && remote.fragment==null &&
            remote.path.orEmpty() in listOf("","/") &&
            (h=="mangadex.network" || h.endsWith(".mangadex.network") ||
                h=="uploads.mangadex.org")){
            "MangaDex served an unrecognized media host"
        }
        val chapter=response.optJSONObject("chapter")
            ?:error("MangaDex did not provide chapter originals")
        val mdHash=chapter.optString("hash")
        require(hash.matches(mdHash)){"Invalid MangaDex chapter hash"}
        val originals=chapter.optJSONArray("data")
            ?:error("MangaDex offered no full-resolution image list")
        require(originals.length()>0){
            "MangaDex original chapter has no valid page count"
        }
        val result=ArrayList<String>(originals.length())
        for(i in 0 until originals.length()){
            val filename=originals.optString(i)
            require(name.matches(filename) && filename!=".." &&
                !filename.contains("..")){
                "Invalid original chapter page filename"
            }
            result.add(base+"/data/"+mdHash+"/"+filename)
        }
        require(result.distinct().size==result.size){
            "MangaDex repeated chapter image filenames"
        }
        return result
    }
    fun pageImages(chapterUrl:String,context:Context?=null):List<String>{
        val id=chapterId(chapterUrl)
        val binding=context?.let{NetworkRoute.bindAcquisition(it,chapterUrl,API)}
        return parseAtHome(json("/at-home/server/$id",800_000,binding))
    }
}
