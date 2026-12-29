package com.asterion.nexus

import android.content.Context
import com.azrael.galleryflow.AdaptiveFileFormat
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.AdaptiveCatalogueResources
import com.azrael.galleryflow.GalleryListing
import com.azrael.galleryflow.SiteSession
import org.json.JSONObject
import org.jsoup.nodes.Document
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.UUID

/** An explicitly downloadable same-origin non-player Blob is a selected
 * source attachment, not an arbitrary URL or browser-memory extraction.
 * Retain only stable publisher member identity and exact declared bytes,
 * and reopen the same authorized page before any byte is read. */
internal object NexusDownloadV11BrowserBlob {
    private const val schema="nexus.explicit-browser-blob/1"
    private const val excluded="header,nav,footer,aside,.related,.recommendations,.recommended,.advertisement,.ads,[data-ad],.carousel,.preview,.trailer,.teaser,[hidden],[aria-hidden=true]"
    private val imageExtensions=mapOf("image/jpeg" to setOf("jpg","jpeg"),"image/png" to setOf("png"),
        "image/gif" to setOf("gif"),"image/webp" to setOf("webp"),"image/avif" to setOf("avif"))
    private val archives=mapOf("application/zip" to setOf("zip"),"application/x-rar-compressed" to setOf("rar"),"application/x-7z-compressed" to setOf("7z"))
    private val prohibitedRole=setOf("preview","trailer","sample","thumbnail","excerpt")
    private val hash=Regex("[0-9a-f]{64}")
    data class Spec(val page:String,val id:String,val name:String,val mime:String,val bytes:Long,val sha:String,val revision:String){
        val key:String get()="browser-blob:"+NexusCorpusProtocol.digest(page+"\n"+id)
        fun wire()=JSONObject().put("schema",schema).put("page",page).put("id",id).put("name",name)
            .put("mime",mime).put("bytes",bytes).put("sha256",sha).put("revision",revision)
    }
    data class Observed(val spec:Spec,val href:String,val language:String?)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Selected download paused")}
    private fun allowed(mime:String,name:String):Boolean{
        val suffix=name.substringAfterLast('.',"").lowercase(java.util.Locale.ROOT)
        if(mime.startsWith("video/")||mime.startsWith("audio/")||mime in setOf("application/octet-stream","text/html","application/xhtml+xml"))return false
        return suffix in (imageExtensions[mime]?:archives[mime]?:AdaptiveFileFormat.fromMime(mime)?.let{setOf(it.extension)}
            ?:if(mime=="text/plain")setOf("txt")else NexusDownloadV11WrittenProse.extension(mime)?.let{setOf(it)}.orEmpty())
    }
    private fun valid(spec:Spec):Boolean=
        GalleryListing.retainable(spec.page)&&AdaptiveProviderUrl.parse(spec.page)!=null&&
            spec.id.length in 1..1024&&!spec.id.contains("://")&&!spec.id.any(Char::isISOControl)&&
            spec.name.isNotBlank()&&spec.name.length<=255&&spec.name !in setOf(".","..")&&spec.name.none{it=='/'||it=='\\' ||it.isISOControl()}&&
            spec.bytes in 1L..9_007_199_254_740_991L&&hash.matches(spec.sha)&&
            spec.revision.length<=1024&&!spec.revision.any(Char::isISOControl)&&allowed(spec.mime,spec.name)
    private fun sameOrigin(page:String,href:String):Boolean{
        if(!href.startsWith("blob:"))return false
        val source=AdaptiveProviderUrl.parse(page)?:return false
        val nested=href.substringAfter("blob:")
        if(nested.contains('#')||nested.contains('?'))return false
        val blob=AdaptiveProviderUrl.parse(nested)?:return false
        return blob.scheme==source.scheme&&blob.host==source.host&&blob.port==source.port
    }
    fun from(row:JSONObject):Spec?=runCatching{
        require(row.optString("schema")==schema)
        Spec(row.getString("page"),row.getString("id"),row.getString("name"),row.getString("mime"),
            row.getLong("bytes"),row.getString("sha256"),row.getString("revision")).also{require(valid(it))}
    }.getOrNull()
    private fun declared(doc:Document):List<Observed>{
        return doc.select("a[download][data-original-id][data-bytes][data-sha256][type]").mapNotNull{anchor->
            if(anchor.closest(excluded)!=null||anchor.attr("data-kind").ifBlank{anchor.attr("data-role")}.lowercase() in prohibitedRole)return@mapNotNull null
            val href=anchor.attr("href")
            if(!sameOrigin(doc.location(),href))return@mapNotNull null
            val spec=Spec(doc.location(),anchor.attr("data-original-id"),anchor.attr("download"),
                anchor.attr("type").substringBefore(';').trim().lowercase(java.util.Locale.ROOT),
                anchor.attr("data-bytes").toLongOrNull()?:return@mapNotNull null,
                anchor.attr("data-sha256").lowercase(java.util.Locale.ROOT),anchor.attr("data-revision"))
            if(!valid(spec))return@mapNotNull null
            Observed(spec,href,anchor.attr("hreflang").takeIf{it.isNotBlank()})
        }
    }
    fun observe(doc:Document)=declared(doc).groupBy{it.spec.id}.values.mapNotNull{same->same.singleOrNull()}
    fun hasDeclaration(doc:Document)=declared(doc).isNotEmpty()
    fun unresolved(doc:Document)=hasDeclaration(doc)&&(!NexusDownloadV11Rendered.liveEvidence(doc)||declared(doc).size!=observe(doc).size)
    /** Positive publisher declaration of an entire selected attachment
     * roster. The absence of other observed links is never enough. */
    fun declaredComplete(doc:Document,specs:List<Spec>):Boolean{
        if(specs.isEmpty()||specs.map{it.id}.distinct().size!=specs.size)return false
        val scope=doc.select("main[data-complete-inventory=true],article[data-complete-inventory=true],[role=main][data-complete-inventory=true]")
            .filter{it.closest(excluded)==null}.singleOrNull()?:return false
        if(scope.select("[data-has-more=true],[data-has-more=1],[data-next-url],a[rel~=next]").any{it.closest(excluded)==null})return false
        val actual=scope.select("a[download]").filter{it.closest(excluded)==null}
        if(actual.size!=specs.size||actual.map{it.attr("data-original-id")}.toSet()!=specs.map{it.id}.toSet())return false
        return observe(doc).map{it.spec}.toSet()==specs.toSet()
    }

    private fun sha(file:File,stop:()->Boolean):String{
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use{input->
            val buffer=ByteArray(256*1024)
            while(true){active(stop);val n=input.read(buffer);if(n<0)break;if(n>0)digest.update(buffer,0,n)}
        }
        return digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    /** The live WebView is provided by the existing authorized page
     * observation, with the same cookies, origin, route and cancellation.
     * Each call consumes at most one bounded slice; no unrestricted bridge. */
    fun read(context:Context,publisher:String,spec:Spec,destination:File,stop:()->Boolean,verify:(File)->Unit):File{
        require(valid(spec)&&AdaptiveProviderUrl.samePublisher(publisher,spec.page)&&SiteSession.bound(context,spec.page)&&
            !SiteSession.explicitlyDisconnected(context,spec.page))
        if(destination.isFile&&destination.length()==spec.bytes&&sha(destination,stop)==spec.sha){verify(destination);return destination}
        val part=File(destination.parentFile,destination.name+".explicit-blob.part")
        require(part.canonicalFile.parentFile==destination.parentFile?.canonicalFile)
        fun finish():File{
            active(stop);verify(part)
            if(destination.exists())require(destination.delete())
            require(part.renameTo(destination)){"Verified browser attachment could not enter private staging"}
            return destination
        }
        if(part.isFile&&part.length()==spec.bytes&&sha(part,stop)==spec.sha)return finish()
        require(spec.bytes<=Math.addExact(NexusPhoneBudget.spendable(destination.parentFile!!),part.length())){
            "Not enough private staging space for the selected original"
        }
        var complete=false
        try{
            NexusDownloadV11Rendered.explicitBlob(context,publisher,spec,part,stop)
            complete=true
            return finish()
        }finally{if(!complete&&part.length()!=spec.bytes)part.delete()}
    }

    /** Called only by the selected live-document receiver; no general
     * evaluate-script entry point is exposed to acquisition agents. */
    internal fun consumeLive(spec:Spec,doc:Document,part:File,stop:()->Boolean,
                             evaluate:(String)->Any?,live:()->Unit){
        val slot=JSONObject.quote("__nexus_selected_blob_"+UUID.randomUUID().toString().replace("-",""))
        val expected=spec.wire()
        require(observe(doc).count{it.spec==spec}==1)
        val init=evaluate("""(function(){
            const expected=$expected, matches=[];
            const excluded=${JSONObject.quote(excluded)};
            const roles=new Set(['preview','trailer','sample','thumbnail','excerpt']);
            for(const a of document.querySelectorAll('a[download][data-original-id][data-bytes][data-sha256][type]')){
                if(a.getAttribute('data-original-id')!==expected.id)continue;
                // Ambiguous repeated member identifiers are not selected.
                matches.push(a);
            }
            if(matches.length!==1)return false;
            const a=matches[0];
            if(a.closest(excluded)||roles.has((a.getAttribute('data-kind')||a.getAttribute('data-role')||'').toLowerCase()))return false;
            for(let n=a;n;n=n.parentElement){const s=getComputedStyle(n);if(s.display==='none'||s.visibility==='hidden'||s.visibility==='collapse')return false;}
            const href=a.getAttribute('href')||'';
            let url;try{url=new URL(href);}catch(e){return false;}
            if(url.protocol!=='blob:'||url.origin!==location.origin||url.search||url.hash)return false;
            if(a.getAttribute('download')!==expected.name||
               (a.getAttribute('type')||'').split(';')[0].trim().toLowerCase()!==expected.mime||
               (a.getAttribute('data-sha256')||'').toLowerCase()!==expected.sha256||
               !/^\d+$/.test(a.getAttribute('data-bytes')||'')||Number(a.getAttribute('data-bytes'))!==expected.bytes||
               (a.getAttribute('data-revision')||'')!==expected.revision)return false;
            const state={a,href,reader:null,waiting:true,error:false,eof:false,piece:null,at:0,bytes:0};
            Object.defineProperty(window,$slot,{value:state,writable:false,enumerable:false,configurable:true});
            fetch(href,{mode:'same-origin',credentials:'same-origin',cache:'no-store'}).then(response=>{
                const type=(response.headers.get('Content-Type')||'').split(';')[0].trim().toLowerCase();
                const length=response.headers.get('Content-Length');
                if(response.status!==200||response.url!==href||response.redirected||type!==expected.mime||
                   (length!==null&&(!/^\d+$/.test(length)||Number(length)!==expected.bytes))||!response.body)throw Error('extent');
                try{state.reader=response.body.getReader({mode:"byob"});state.byob=true;}catch(e){state.reader=response.body.getReader();state.byob=false;}
            }).catch(()=>{state.error=true;}).finally(()=>{state.waiting=false;});
            return true;
        })()""")
        require(init==true){"Exact explicit browser attachment is no longer available"}
        val digest=MessageDigest.getInstance("SHA-256")
        var bytes=0L
        try{
            java.io.FileOutputStream(part).use{out->
                var deadline=android.os.SystemClock.elapsedRealtime()+40_000L
                while(true){
                    live();active(stop)
                    val maximum=AdaptiveCatalogueResources.projectionCharacters().coerceAtLeast(32*1024L)
                    val row=evaluate("""(function(){
                        const s=window[$slot], expected=$expected;if(!s||s.error||!s.a.isConnected||s.a.getAttribute('href')!==s.href||
                        s.a.getAttribute('data-original-id')!==expected.id||s.a.getAttribute('download')!==expected.name||
                        (s.a.getAttribute('type')||'').split(';')[0].trim().toLowerCase()!==expected.mime||
                        (s.a.getAttribute('data-sha256')||'').toLowerCase()!==expected.sha256||
                        Number(s.a.getAttribute('data-bytes'))!==expected.bytes||
                        (s.a.getAttribute('data-revision')||'')!==expected.revision||
                        s.a.closest(${JSONObject.quote(excluded)}))return {status:'error'};
                        if(s.waiting)return {status:'pending'};
                        if(s.piece){
                            const end=Math.min(s.piece.length,s.at+24576);let text='';
                            for(let i=s.at;i<end;i++)text+=String.fromCharCode(s.piece[i]);
                            s.at=end;
                            if(s.at===s.piece.length){s.piece=null;s.at=0;}
                            return {status:'bytes',base64:btoa(text)};
                        }
                        if(s.eof)return {status:'end',bytes:s.bytes};
                        if(!s.reader)return {status:'error'};
                        s.waiting=true;(s.byob?s.reader.read(new Uint8Array(65536)):s.reader.read()).then(r=>{
                            if(r.done){s.eof=true;return;}
                            const p=r.value;if(!(p instanceof Uint8Array)||p.byteLength>$maximum||s.bytes+p.byteLength>${spec.bytes})
                                throw Error('extent');
                            s.bytes+=p.byteLength;if(p.byteLength){s.piece=p;s.at=0;}
                        }).catch(()=>{s.error=true;}).finally(()=>{s.waiting=false;});
                        return {status:'pending'};
                    })()""") as? JSONObject?:throw IOException("Browser attachment transfer became unavailable")
                    when(row.optString("status")){
                        "pending"->{if(android.os.SystemClock.elapsedRealtime()>=deadline)throw IOException("Browser attachment stream stopped responding");Thread.sleep(50L)}
                        "bytes"->{
                            val encoded=row.getString("base64");require(encoded.length<=32768)
                            val decoded=android.util.Base64.decode(encoded,android.util.Base64.DEFAULT)
                            require(decoded.isNotEmpty()&&decoded.size<=24576)
                            bytes=Math.addExact(bytes,decoded.size.toLong());require(bytes<=spec.bytes)
                            require(decoded.size.toLong()<=NexusPhoneBudget.spendable(part.parentFile!!))
                            out.write(decoded);digest.update(decoded);deadline=android.os.SystemClock.elapsedRealtime()+40_000L
                        }
                        "end"->{require(row.optLong("bytes")==spec.bytes&&bytes==spec.bytes);break}
                        else->throw IOException("Exact browser attachment changed or its stream was refused")
                    }
                }
                out.fd.sync()
            }
            require(part.length()==spec.bytes&&digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}==spec.sha){
                "Explicit browser attachment no longer matches declared source bytes"}
        }finally{runCatching{evaluate("""(function(){const s=window[$slot];if(s&&s.reader)s.reader.cancel().catch(()=>{});delete window[$slot];return true;})()""")}}
    }
}
