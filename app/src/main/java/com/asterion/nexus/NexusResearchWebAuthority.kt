package com.asterion.nexus

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.URI

/** Host admission of the pinned runtime's actual WebResearch capability.
 * Endpoints and rights come from the selected owner opening, not from search
 * results, a filename, an inferred source or the investigation itself. */
internal object NexusResearchWebAuthority {
    private val P=NexusCorpusProtocol
    private val imageMime=setOf("image/png","image/apng","image/jpeg","image/webp","image/gif","image/tiff")
    private val textMime=setOf("text/plain","text/markdown","text/csv","text/tab-separated-values",
        "application/json","application/x-ndjson","text/html","application/xhtml+xml","application/xml","text/xml")
    private fun exact(value:JSONObject,required:Set<String>,optional:Set<String> = emptySet()){
        val keys=value.keys().asSequence().toSet()
        require(keys.containsAll(required)&&keys.all{it in required||it in optional}){"Unexpected or incomplete authorized HTTPS source fields"}
    }
    private fun label(value:JSONObject,key:String,maximum:Int):String=P.text(value,key,maximum).also{
        require(it.toByteArray(Charsets.UTF_8).size<=maximum&&it.none{ch->ch.isISOControl()})
    }
    private fun number(value:JSONObject,key:String,max:Long):Long=NexusNativeTaskOptions.positiveInteger(value,key).also{require(it<=max)}
    private fun https(address:String):URI=URI(address).also{
        require(it.scheme=="https"&&it.host!=null&&it.rawUserInfo==null&&it.rawFragment==null&&it.port in setOf(-1,443)){
            "Exact HTTPS endpoint required"
        }
    }
    private fun origin(uri:URI)="https://"+uri.host+(if(uri.port==443)":443" else "")
    fun validate(value:JSONObject,maximumOriginalBytes:Long,now:Long=System.currentTimeMillis()){
        exact(value,setOf("maximumCacheBytes","maximumReadWork","chunkBytes","maximumTextWindowScalars",
            "maximumApiBytes","timeoutMs","userAgent","providers"))
        number(value,"maximumCacheBytes",1L shl 36)
        number(value,"maximumReadWork",Long.MAX_VALUE)
        require(number(value,"chunkBytes",1L shl 20)>=4096)
        number(value,"maximumTextWindowScalars",65536)
        require(number(value,"maximumApiBytes",64L*1024*1024)>=4096)
        require(number(value,"timeoutMs",60000)>=1000)
        label(value,"userAgent",512)
        val rows=value.getJSONArray("providers")
        require(rows.length() in 1..64)
        val ids=HashSet<String>()
        for(i in 0 until rows.length()){
            val provider=rows.getJSONObject(i)
            val kind=provider.optString("kind","mediawiki")
            require(kind in setOf("mediawiki","pinned-https"))
            exact(provider,setOf("id","api","researchAuthorized","researchRightsReference","lineageGroup","expiresAtEpochMs")+
                (if(kind=="mediawiki")setOf("imageOrigins") else setOf("documents")),
                setOf("kind","constructionAuthorized","constructionRightsReference"))
            val id=label(provider,"id",512);require(ids.add(id))
            val address=label(provider,"api",8192);val api=https(address)
            require(provider.get("researchAuthorized")==true&&number(provider,"expiresAtEpochMs",Long.MAX_VALUE)>now){
                "HTTPS research rights are missing or expired"
            }
            label(provider,"researchRightsReference",4096);val lineage=label(provider,"lineageGroup",512)
            if(provider.has("constructionAuthorized"))require(provider.get("constructionAuthorized") is Boolean)
            if(provider.optBoolean("constructionAuthorized"))label(provider,"constructionRightsReference",4096)
            if(kind=="mediawiki"){
                require(api.rawQuery==null&&api.path.endsWith("/api.php"))
                val origins=provider.getJSONArray("imageOrigins");require(origins.length()<=64)
                for(j in 0 until origins.length()){
                    val raw=origins.getString(j);require(raw==origin(https(raw))){"Exact approved image origin required"}
                }
            }else{
                val docs=provider.getJSONArray("documents");require(docs.length() in 1..4096)
                val pins=HashSet<String>()
                for(j in 0 until docs.length()){
                    val pin=docs.getJSONObject(j)
                    exact(pin,setOf("contract","sourceKind","providerId","api","assetId","assetRevision","locator","remoteSha256",
                        "mime","originalBytes","metadata","sourceGroups","claimsCanonicalTruth"))
                    require(pin.getString("contract")=="asterion.web-original/1"&&pin.getString("sourceKind")=="HTTPS-PINNED"&&
                        pin.getString("providerId")==id&&pin.getString("api")==address&&pin.get("claimsCanonicalTruth")==false)
                    label(pin,"assetId",8192);label(pin,"assetRevision",8192)
                    https(label(pin,"locator",2048))
                    val hash=label(pin,"remoteSha256",64);require(P.sha.matches(hash))
                    require(pin.getString("mime") in imageMime+textMime)
                    number(pin,"originalBytes",maximumOriginalBytes)
                    label(pin.getJSONObject("metadata"),"title",8192)
                    val groups=pin.getJSONArray("sourceGroups");require(groups.length() in 1..4096)
                    val seen=HashSet<String>()
                    for(k in 0 until groups.length()){
                        val group=groups.getString(k);require(group.isNotBlank()&&group.toByteArray(Charsets.UTF_8).size<=4096&&
                            group.none{it.isISOControl()}&&seen.add(group))
                    }
                    require(lineage in seen&&"content-sha256:$hash" in seen&&pins.add(P.digest(pin))){"Exact independent source lineage required"}
                }
            }
        }
    }
    private fun prefs(c:Context)=c.getSharedPreferences("nexus-research-web-authority-v1",Context.MODE_PRIVATE)
    private fun key(g:NexusNativeResearch.Grant)="grant:"+g.identity
    private fun policy(g:NexusNativeResearch.Grant)=g.research.optJSONObject("webOriginalCapture")
    fun authorize(c:Context,g:NexusNativeResearch.Grant){
        val value=policy(g)?:return
        validate(value,g.research.getLong("maximumOriginalBytes"))
        val pin=P.digest(value);val pref=prefs(c);val id=key(g)
        val prior=pref.getString(id,null)?.let{JSONObject(it)}
        if(prior!=null){
            require(prior.getString("pin")==pin&&!prior.getBoolean("revoked")){"Exact HTTPS research authorization revoked or changed"}
            return
        }
        check(pref.edit().putString(id,JSONObject().put("pin",pin).put("revoked",false).toString()).commit())
    }
    fun requireLive(c:Context,g:NexusNativeResearch.Grant){
        val value=policy(g)?:return
        val row=prefs(c).getString(key(g),null)?.let{JSONObject(it)}
        require(row!=null&&row.getString("pin")==P.digest(value)&&!row.getBoolean("revoked")){"Owner HTTPS research authorization unavailable or revoked"}
        val providers=value.getJSONArray("providers");val now=System.currentTimeMillis()
        for(i in 0 until providers.length())require(providers.getJSONObject(i).getLong("expiresAtEpochMs")>now){"Owner HTTPS research authorization expired"}
    }
    fun revoke(c:Context,g:NexusNativeResearch.Grant){
        val value=policy(g)?:return
        check(prefs(c).edit().putString(key(g),JSONObject().put("pin",P.digest(value)).put("revoked",true).toString()).commit())
    }
    /** Called with the exact research metadata store exclusively owned. Only
     * abandoned temporary web-transfer files are removed. Native captured
     * originals, source receipts and signed journals live elsewhere. */
    fun privateCache(root:File):File{
        val path=File(root,"web-original-staging")
        require(path.canonicalFile==path.absoluteFile&&path.parentFile==root)
        check(path.isDirectory||path.mkdirs()||path.isDirectory)
        for(file in checkNotNull(path.listFiles())){
            require(file.canonicalFile==file.absoluteFile&&file.parentFile==path)
            if(file.name.startsWith("asterion-web-original-")&&file.name.endsWith(".tmp")){
                require(file.isFile);check(file.delete()){"Abandoned temporary web transfer could not be removed"}
            }
        }
        return path
    }
}
