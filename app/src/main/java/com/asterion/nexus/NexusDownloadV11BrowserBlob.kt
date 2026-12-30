package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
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
import java.io.RandomAccessFile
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

    private fun prefix(file:File,extent:Long,stop:()->Boolean):MessageDigest{
        require(file.isFile&&extent>=0&&file.length()>=extent)
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use{input->
            val buffer=ByteArray(256*1024);var left=extent
            while(left>0){
                active(stop);val n=input.read(buffer,0,minOf(left,buffer.size.toLong()).toInt())
                require(n>0){"Exact browser attachment prefix is missing"};digest.update(buffer,0,n);left-=n
            }
        }
        return digest
    }
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it.toInt()and 255)}
    private fun sha(file:File,stop:()->Boolean)=hex(prefix(file,file.length(),stop).digest())
    private fun cloneHash(digest:MessageDigest):String?=runCatching{hex((digest.clone() as MessageDigest).digest())}.getOrNull()
    private fun journal(part:File)=AtomicFile(File(part.parentFile,part.name+".prefix.json"))
    private fun binding(spec:Spec)=NexusCorpusProtocol.digest(spec.wire().toString())
    private fun readPin(part:File,spec:Spec):JSONObject?=runCatching{
        JSONObject(journal(part).readFully().toString(Charsets.UTF_8)).takeIf{row->
            row.optString("schema")=="nexus.explicit-browser-blob-prefix/1"&&row.optString("binding")==binding(spec)&&
                row.optLong("offset") in 1L until spec.bytes&&part.isFile&&part.length()>=row.optLong("offset")&&
                hash.matches(row.optString("sha256"))
        }
    }.getOrNull()
    private fun seal(part:File,spec:Spec,offset:Long,sha:String){
        require(offset in 1L until spec.bytes&&hash.matches(sha))
        val target=journal(part);val out=target.startWrite()
        try{out.write(JSONObject().put("schema","nexus.explicit-browser-blob-prefix/1").put("binding",binding(spec))
            .put("offset",offset).put("sha256",sha).toString().toByteArray(Charsets.UTF_8));target.finishWrite(out)}
        catch(t:Throwable){target.failWrite(out);throw t}
    }
    /** Envelope validation is independent of the browser's streamed byte
     * counter. Content-Range denotes an interval, not the original EOF. */
    internal fun interval(status:Int,range:String?,length:Long?,requested:Long,total:Long):Pair<Long,Long>?{
        if(total<=0||requested !in 0L until total||length!=null&&length<=0)return null
        if(status==200)return (0L to total).takeIf{range==null&&(length==null||length==total)}
        if(status!=206||requested<=0)return null
        val fields=Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)",RegexOption.IGNORE_CASE).matchEntire(range.orEmpty())?:return null
        val (a,b,c)=fields.destructured
        val first=a.toLongOrNull()?:return null;val last=b.toLongOrNull()?:return null;val extent=c.toLongOrNull()?:return null
        if(first!=requested||last<first||last>=extent||extent!=total||length!=null&&length!=last-first+1)return null
        return first to last+1
    }
    /** The live WebView is provided by the existing authorized page
     * observation, with the same cookies, origin, route and cancellation.
     * Each call consumes at most one bounded slice; no unrestricted bridge. */
    fun read(context:Context,publisher:String,spec:Spec,destination:File,stop:()->Boolean,verify:(File)->Unit):File{
        require(valid(spec)&&AdaptiveProviderUrl.samePublisher(publisher,spec.page)&&
            (SiteSession.bound(context,spec.page)||SiteSession.mayUseAnonymousDirect(context,spec.page))&&
            !SiteSession.explicitlyDisconnected(context,spec.page))
        val part=File(destination.parentFile,destination.name+".explicit-blob.part")
        if(destination.isFile&&destination.length()==spec.bytes&&sha(destination,stop)==spec.sha){
            verify(destination);journal(part).delete();return destination
        }
        require(part.canonicalFile.parentFile==destination.parentFile?.canonicalFile)
        fun finish():File{
            active(stop);verify(part)
            if(destination.exists())require(destination.delete())
            require(part.renameTo(destination)){"Verified browser attachment could not enter private staging"}
            journal(part).delete()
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
        }finally{
            // Exact private prefixes may survive cancellation or a process
            // restart. Unsealed incomplete bytes cannot be resumed.
            if(!complete&&part.length()!=spec.bytes&&readPin(part,spec)==null)part.delete()
        }
    }

    /** Called only by the selected live-document receiver; no general
     * evaluate-script entry point is exposed to acquisition agents. */
    internal fun consumeLive(spec:Spec,doc:Document,part:File,stop:()->Boolean,
                             evaluate:(String)->Any?,live:()->Unit){
        val expected=spec.wire()
        require(observe(doc).count{it.spec==spec}==1)
        val retained=readPin(part,spec)
        var offset=retained?.optLong("offset")?:0L
        var digest=if(offset>0L)prefix(part,offset,stop)else MessageDigest.getInstance("SHA-256")
        var witness=if(offset>0L)cloneHash(digest)?:hex(digest.digest())else null
        if(offset>0L&&witness!=retained?.optString("sha256")){
            journal(part).delete();offset=0L;witness=null;digest=MessageDigest.getInstance("SHA-256")
        }else if(offset>0L&&cloneHash(digest)==null)digest=prefix(part,offset,stop)
        var finished=false
        while(!finished){
            active(stop);live()
            val requested=offset
            val boundary=witness
            val slot=JSONObject.quote("__nexus_selected_blob_"+UUID.randomUUID().toString().replace("-",""))
            val init=evaluate("""(function(){
                const expected=$expected, requested=$requested, matches=[];
                const excluded=${JSONObject.quote(excluded)};
                const roles=new Set(['preview','trailer','sample','thumbnail','excerpt']);
                for(const a of document.querySelectorAll('a[download][data-original-id][data-bytes][data-sha256][type]')){
                    if(a.getAttribute('data-original-id')===expected.id)matches.push(a);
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
                const state={a,href,reader:null,waiting:true,error:false,invalid:false,eof:false,piece:null,at:0,bytes:0,ready:false};
                Object.defineProperty(window,$slot,{value:state,writable:false,enumerable:false,configurable:true});
                const headers=requested>0?{'Range':'bytes='+requested+'-'}:{};
                fetch(href,{mode:'same-origin',credentials:'same-origin',cache:'no-store',headers}).then(response=>{
                    const type=(response.headers.get('Content-Type')||'').split(';')[0].trim().toLowerCase();
                    const length=response.headers.get('Content-Length'),range=response.headers.get('Content-Range');
                    if(response.url!==href||response.redirected||type!==expected.mime||!response.body||
                       (length!==null&&(!/^\d+$/.test(length)||!Number.isSafeInteger(Number(length)))))throw Error('extent');
                    let begin=0,end=expected.bytes;
                    if(response.status===206){
                        const m=/^bytes (\d+)-(\d+)\/(\d+)$/i.exec(range||'');
                        if(!m||requested<=0)throw Error('range');
                        const first=Number(m[1]),last=Number(m[2]),total=Number(m[3]);
                        if(![first,last,total].every(Number.isSafeInteger)||first!==requested||last<first||
                           last>=total||total!==expected.bytes)throw Error('range');
                        begin=first;end=last+1;
                    }else if(response.status!==200||range!==null)throw Error('range');
                    if(length!==null&&Number(length)!==end-begin)throw Error('extent');
                    state.status=response.status;state.range=range;state.length=length;
                    state.bytes=begin;state.end=end;
                    try{state.reader=response.body.getReader({mode:"byob"});state.byob=true;}catch(e){state.reader=response.body.getReader();state.byob=false;}
                }).catch(()=>{state.error=true;}).finally(()=>{state.waiting=false;});
                return true;
            })()""")
            require(init==true){"Exact explicit browser attachment is no longer available"}
            var begin=-1L;var end=-1L;var bytes=-1L;var checkpointed=-1L
            var running=digest
            var lastSeal=boundary
            var started=false;var malformed=false;var intervalDone=false
            try{
                RandomAccessFile(part,"rw").use{out->
                    fun reject(message:String):Nothing{
                        malformed=true
                        if(started&&begin==requested&&requested>0){
                            out.setLength(requested);out.fd.sync();seal(part,spec,requested,checkNotNull(boundary))
                        }else if(started)journal(part).delete()
                        throw IOException(message)
                    }
                    fun checkpoint(recompute:Boolean=false){
                        if(!started||bytes<=checkpointed||bytes>=spec.bytes)return
                        val proof=cloneHash(running)?:if(recompute){
                            out.fd.sync();hex(prefix(part,bytes,stop).digest())
                        }else return
                        out.fd.sync();seal(part,spec,bytes,proof)
                        checkpointed=bytes;lastSeal=proof
                    }
                    var deadline=android.os.SystemClock.elapsedRealtime()+40_000L
                    try{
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
                                if(s.invalid)return {status:'invalid'};
                                if(s.waiting)return {status:'pending'};
                                if(!s.ready){
                                    s.ready=true;return {status:'ready',code:s.status,range:s.range,length:s.length};
                                }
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
                                    const p=r.value;
                                    if(!(p instanceof Uint8Array)||p.byteLength>$maximum||s.bytes+p.byteLength>s.end){s.invalid=true;return;}
                                    s.bytes+=p.byteLength;if(p.byteLength){s.piece=p;s.at=0;}
                                }).catch(()=>{s.error=true;}).finally(()=>{s.waiting=false;});
                                return {status:'pending'};
                            })()""") as? JSONObject?:throw IOException("Browser attachment transfer became unavailable")
                            when(row.optString("status")){
                                "pending"->{if(android.os.SystemClock.elapsedRealtime()>=deadline)throw IOException("Browser attachment stream stopped responding");Thread.sleep(50L)}
                                "ready"->{
                                    if(begin>=0)reject("Browser attachment response changed")
                                    val range=row.optString("range").takeIf{it.isNotBlank()&&it!="null"}
                                    val length=row.optString("length").takeIf{it.isNotBlank()&&it!="null"}?.let{
                                        it.toLongOrNull()?:reject("Invalid browser attachment response extent")
                                    }
                                    val actual=interval(row.optInt("code"),range,length,requested,spec.bytes)
                                        ?:reject("Invalid browser attachment response interval")
                                    begin=actual.first;end=actual.second;bytes=begin;checkpointed=begin
                                    if(begin==0L){running=MessageDigest.getInstance("SHA-256");lastSeal=null}
                                    deadline=android.os.SystemClock.elapsedRealtime()+40_000L
                                }
                                "bytes"->{
                                    if(begin<0)reject("Browser attachment bytes preceded their response proof")
                                    val encoded=row.getString("base64");if(encoded.length>32768)reject("Oversized browser attachment slice")
                                    val decoded=android.util.Base64.decode(encoded,android.util.Base64.DEFAULT)
                                    if(decoded.isEmpty()||decoded.size>24576)reject("Invalid browser attachment slice")
                                    val next=Math.addExact(bytes,decoded.size.toLong())
                                    if(next>end)reject("Browser attachment exceeded its exact response interval")
                                    if(!started){
                                        // A range refusal returning a valid 200 is a
                                        // new full body, never an append to old bytes.
                                        if(begin==0L)journal(part).delete()
                                        out.setLength(begin);out.seek(begin);started=true
                                    }
                                    require(decoded.size.toLong()<=NexusPhoneBudget.spendable(part.parentFile!!))
                                    out.write(decoded);running.update(decoded);bytes=next
                                    if(bytes-checkpointed>=8L*1024L*1024L)checkpoint()
                                    deadline=android.os.SystemClock.elapsedRealtime()+40_000L
                                }
                                "end"->{
                                    if(!started||bytes!=end||row.optLong("bytes")!=end)reject("Browser attachment ended before its exact interval")
                                    out.fd.sync()
                                    if(bytes<spec.bytes){
                                        checkpoint(recompute=true)
                                        require(checkpointed==bytes){"Completed browser attachment range could not be retained"}
                                        offset=bytes;digest=running;witness=checkNotNull(lastSeal)
                                    }else{
                                        finished=true
                                        if(hex(running.digest())!=spec.sha){
                                            journal(part).delete();malformed=true
                                            throw IOException("Explicit browser attachment no longer matches declared source bytes")
                                        }
                                    }
                                    intervalDone=true;break
                                }
                                "invalid"->reject("Browser attachment returned an invalid byte interval")
                                else->throw IOException("Exact browser attachment changed or its stream was refused")
                            }
                        }
                    }finally{if(!malformed&&!intervalDone&&!finished)checkpoint()}
                }
            }finally{
                runCatching{evaluate("""(function(){const s=window[$slot];if(s&&s.reader)s.reader.cancel().catch(()=>{});delete window[$slot];return true;})()""")}
                if(finished&&!intervalDone)part.delete()
            }
        }
        require(part.length()==spec.bytes)
    }

}
