package com.azrael.pixivdumpsync

import android.content.Context
import android.net.Uri
import com.openlocal.office.core.FgProviderRateGate
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.min

/**
 * Unofficial TeraBox web uploader based on the documented open-source
 * OpenList/rclone-extra flows. NDUS remains on device; all requests are HTTPS
 * and restricted to TeraBox hosts. No browser, Round Sync, or secondary copy.
 */
class NduTeraboxClient private constructor(private val app:Context,private val account:NduSettings.UploadAccount,
                                            private val remoteImport:Boolean) {
    private val ndus=account.token
    private val domain=account.host
    private var jsToken = ""
    private var bdstoken = ""
    private val remoteImportRateContext=app.takeIf{remoteImport}
    private val createdFolders = hashSetOf<String>()
    // nephobox.com redirects its homepage (HTTP 301) to www.nephobox.com.
    // Canonicalize BEFORE sending the encrypted NDUS session, never replay
    // credentialed requests through arbitrary HTTP redirects.
    private val canonicalHost=if(domain=="nephobox.com")"www.nephobox.com" else domain
    private val base = "https://$canonicalHost"
    private val userAgent = "terabox;1.37.0.7;PC;PC-Windows;10.0.22631;WindowsTeraBox"

    init { require(domain in setOf("www.terabox.com","nephobox.com")) }

    companion object {
        const val CHUNK_SIZE = 4*1024*1024
        private val sessionCodes=setOf(-6,-9,2)
        /** Endpoint error codes are not a login verdict. Only a separate
         * read-only probe on the exact client/lease can park this account. */
        internal fun resolveImportRejection(code:Int,error:java.io.IOException,probe:()->Unit):Nothing{
            if(code in sessionCodes)try{probe()}catch(login:SessionRejected){
                if(login.code in sessionCodes)throw login
            }
            throw error
        }
        internal fun forAccount(context:Context,account:NduSettings.UploadAccount,remoteImport:Boolean=false)=
            NduTeraboxClient(context.applicationContext,account,remoteImport)
        // Cache only short-lived transport parameters. Never reuse a mutable
        // client, upload ID, folder observation or receipt across operations.
        private class Bootstrap(val generation:String,val js:String,val bds:String,val until:Long)
        private val bootstrapLock=Any()
        @Volatile private var shared:Bootstrap?=null
        private val inflightBootstrap=hashMapOf<Pair<String,Boolean>,java.util.concurrent.CompletableFuture<Bootstrap>>()
        /** TeraBox increases part size above 4 GiB to keep block counts bounded.
         * Matching the provider's transfer strategy avoids oversize block lists for games.
         */
        internal fun chunkSizeFor(fileSize:Long):Int {
            require(fileSize>0)
            var chunk=CHUNK_SIZE.toLong()
            var threshold=4L*1024*1024*1024
            while(fileSize>threshold){
                chunk*=2
                threshold*=2
            }
            return chunk.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
        // Values used by the open-source TeraBox web backend for precreate.
        private const val DUMMY_MD5_A = "5910a591dd8fc18c32a8f3df4fdc1761"
        private const val DUMMY_MD5_B = "a5fc157d78e6ad1c7e114b056c92821e"
        fun checkedUploadHost(host: String): String {
            val clean = host.trim().lowercase(Locale.ROOT)
            require(clean.matches(Regex("[a-z0-9.-]{4,200}")) &&
                (clean.endsWith(".terabox.com") || clean.endsWith(".nephobox.com"))) {
                "Upload endpoint was not a trusted TeraBox host"
            }
            return clean
        }
        fun safeFileName(raw: String): String {
            val name = raw.substringAfterLast('/').trim()
            require(name.length in 1..180 && !name.contains("..") &&
                name.none { it in "\\/\r\n\t" || it.code < 32 }) { "Invalid filename" }
            return name
        }
        internal fun operationDirectory(path:String):String=if(path=="/")"/" else NduSettings.validateDirectory(path)
        internal fun operationPath(folder:String,name:String):String=operationDirectory(folder).trimEnd('/')+"/"+name
        fun formEncode(values: Map<String,String>): String =
            values.entries.joinToString("&") {
                java.net.URLEncoder.encode(it.key,"UTF-8") + "=" +
                    java.net.URLEncoder.encode(it.value,"UTF-8")
            }
        fun partHashes(bytes: ByteArray): String = MessageDigest.getInstance("MD5")
            .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun connection(url: String, method: String, attachCookie: Boolean): HttpURLConnection {
        requireCurrent()
        FgProviderRateGate.admit(app)
        val uri = Uri.parse(url)
        val host=uri.host?.lowercase(Locale.ROOT).orEmpty()
        require(uri.scheme=="https" &&
            (host=="www.terabox.com" || host=="nephobox.com" ||
             host=="www.nephobox.com" ||
             host.endsWith(".terabox.com") || host.endsWith(".nephobox.com"))) {
            "Refusing untrusted TeraBox endpoint"
        }
        val conn=com.openlocal.office.core.FgDownloadNetwork.open(app,URL(url))
        conn.instanceFollowRedirects=false
        conn.requestMethod=method
        conn.connectTimeout=20000
        conn.readTimeout=60000
        conn.setRequestProperty("User-Agent",userAgent)
        conn.setRequestProperty("Accept","application/json, text/plain, */*")
        conn.setRequestProperty("Referer",base)
        conn.setRequestProperty("X-Requested-With","XMLHttpRequest")
        if (attachCookie) conn.setRequestProperty("Cookie","ndus=$ndus")
        return conn
    }
    private fun read(conn: HttpURLConnection,maximum:Int=1_000_000): String {
        try {
            val status=conn.responseCode
            val retry=conn.getHeaderField("Retry-After")
            if(status==429||retry!=null&&status in 502..504)throw FgProviderRateGate.throttle(app,retry)
            if (status !in 200..299)
                throw java.io.IOException("TeraBox HTTP $status")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { input->
                val out=StringBuilder()
                val block=CharArray(8192)
                while(true){
                    if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("TeraBox request stopped")
                    val n=input.read(block)
                    if(n<0)break
                    if(n==0||n>maximum-out.length)throw java.io.IOException("TeraBox response is incomplete or exceeds the limit")
                    out.append(block,0,n)
                }
                out.toString()
            }
        } finally { conn.disconnect() }
    }
    private fun urlFor(path: String, params: Map<String,String> = emptyMap()): String {
        val common=linkedMapOf("app_id" to "250528","web" to "1",
            "channel" to "dubox","clienttype" to "0")
        // An expired write token is not evidence that the underlying
        // authenticated browser session or account has expired.
        if (jsToken.isNotBlank()&&path!="/api/check/login") common["jsToken"]=jsToken
        common.putAll(params)
        return base+path+"?"+formEncode(common)
    }
    private fun request(path: String, method: String="GET",
                        query: Map<String,String> = emptyMap(),
                        fields: Map<String,String>? = null): JSONObject {
        val result=requestOnce(path,method,query,fields)
        if(path=="/api/check/login"||result.optString("errno") !in setOf("4000023","450016"))return result
        // Explicit web-token rejection. Refresh the short-lived transport
        // parameters without touching account identity or the NDUS. Only
        // repeat reads here. Writes must re-enter their pinned recovery path.
        synchronized(bootstrapLock){
            if(shared?.generation==account.cipherIdentity&&shared?.js==jsToken)shared=null
        }
        connect()
        if(method!="GET"&&fields?.get("method")!="query_task"&&path!="/api/webmaster/remoteupload/record")
            throw UploadBootstrapUnavailable()
        val refreshed=if("bdstoken" in query)query+("bdstoken" to bdstoken) else query
        return requestOnce(path,method,refreshed,fields)
    }
    private fun requestOnce(path:String,method:String,query:Map<String,String>,fields:Map<String,String>?):JSONObject{
        val c=connection(urlFor(path,query),method,true)
        if (fields!=null) {
            c.doOutput=true
            c.setRequestProperty("Content-Type","application/x-www-form-urlencoded")
            val body=formEncode(fields).toByteArray(Charsets.UTF_8)
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
        }
        val text=read(c)
        return try { JSONObject(text) }
        catch (e: Exception) { throw java.io.IOException("TeraBox did not return JSON",e) }
    }
    private class ProviderRejected(val step:String,val code:Int):java.io.IOException("$step rejected by TeraBox (code $code)")
    private fun ok(json: JSONObject, step: String) {
        val raw=json.opt("errno")?.toString().orEmpty()
        val code=raw.takeIf{it.matches(Regex("-?[0-9]{1,10}"))}?.toIntOrNull()
            ?:throw java.io.IOException("$step returned no explicit provider status")
        if(code!=0){
            if(code in sessionCodes)reject(code,false)
            throw ProviderRejected(step,code)
        }
    }
    private fun requireCurrent(){
        com.openlocal.office.core.FgDownloadNetwork.checkLiveIfScoped()
        if(!NduSettings.stillAuthorized(app,account))throw java.io.IOException("Filesystem session changed")
        if(NduSettings.expired(app))throw SessionRejected(-6)
    }
    private fun reject(code:Int,login:Boolean){
        synchronized(bootstrapLock){
            if(shared?.generation==account.cipherIdentity)shared=null
        }
        val cloud=com.openlocal.office.core.FgTeraboxClient.forScope(app,account.browserScope)
        if(cloud.confirmWriterRejection(account.cipherIdentity,login))throw SessionRejected(code)
    }
    private fun remoteImportOk(json:JSONObject,step:String)=ok(json,step)

    internal class SessionRejected(val code:Int):java.io.IOException("TeraBox session rejected (code $code)")
    internal class UploadBootstrapUnavailable(cause:Exception?=null):
        java.io.IOException("TeraBox accepted account access but its upload session is unavailable",cause)

    private fun authenticatedLogin():JSONObject {
        val login=request("/api/check/login")
        val status=login.opt("errno")?.toString()?.takeIf{it.matches(Regex("-?[0-9]{1,10}"))}?.toIntOrNull()
            ?:throw java.io.IOException("TeraBox login returned no explicit provider status")
        if(status!=0){
            if(status in sessionCodes)reject(status,true)
            throw java.io.IOException("Temporary upload access failure")
        }
        return login
    }

    /** Use the donor Rounder authenticated HTML bootstrap, not the JSON
     * request headers used by the API. Only the already authorized host and
     * its canonical www alias are eligible for a credentialed redirect.
     * API writes continue on the exact configured account host. */
    private fun webBootstrap(start:String,agent:String):String{
        var url=URL(base+start)
        val trusted=if(domain=="nephobox.com")setOf("nephobox.com","www.nephobox.com")
            else setOf("terabox.com","www.terabox.com")
        repeat(4){
            requireCurrent()
            FgProviderRateGate.admit(app)
            if(url.protocol!="https"||url.host.lowercase(Locale.ROOT) !in trusted||
                url.userInfo!=null||url.port !in setOf(-1,443))throw java.io.IOException("Untrusted TeraBox web redirect")
            val web=com.openlocal.office.core.FgDownloadNetwork.open(app,url)
            web.instanceFollowRedirects=false
            web.connectTimeout=10000;web.readTimeout=20000
            web.setRequestProperty("Cookie","ndus=$ndus")
            web.setRequestProperty("User-Agent",agent)
            web.setRequestProperty("Referer",base+"/")
            web.setRequestProperty("Accept","text/html,application/xhtml+xml,*/*")
            web.setRequestProperty("Accept-Encoding","identity")
            try{
                val status=web.responseCode
                if(status in setOf(301,302,303,307,308)){
                    val next=web.getHeaderField("Location")?.takeIf{it.length<=2048}
                        ?:throw java.io.IOException("Invalid TeraBox web redirect")
                    url=URL(url,next)
                }else return read(web,5*1024*1024)
            }finally{web.disconnect()}
        }
        throw java.io.IOException("TeraBox web bootstrap redirected repeatedly")
    }

    fun connect(){
        requireCurrent()
        // Single flight only for the genuine shared session-bootstrap
        // prerequisite. No cache monitor is held across network requests.
        val key=account.cipherIdentity to remoteImport
        var leader=false
        val future=synchronized(bootstrapLock){
            val cached=shared
            if(cached!=null&&cached.generation==account.cipherIdentity&&
                android.os.SystemClock.elapsedRealtime()<cached.until&&
                (!remoteImport||cached.js.isNotEmpty()&&cached.bds.isNotEmpty())){
                jsToken=cached.js
                bdstoken=cached.bds
                return
            }
            inflightBootstrap.getOrPut(key){leader=true;java.util.concurrent.CompletableFuture()}
        }
        if(leader){
            try{
                bootstrap();requireCurrent()
                val observed=Bootstrap(account.cipherIdentity,jsToken,bdstoken,
                    android.os.SystemClock.elapsedRealtime()+if(jsToken.isEmpty())30_000L else 180_000L)
                synchronized(bootstrapLock){shared=observed}
                future.complete(observed)
            }catch(failure:Throwable){future.completeExceptionally(failure);throw failure}
            finally{synchronized(bootstrapLock){inflightBootstrap.remove(key,future)}}
        }else{
            val observed=try{future.get()}catch(e:java.util.concurrent.ExecutionException){throw (e.cause?:e)}
            requireCurrent()
            jsToken=observed.js;bdstoken=observed.bds
        }
    }
    private fun bootstrap(){
        jsToken=""
        bdstoken=if(canonicalHost=="www.terabox.com"){
            val cloud=com.openlocal.office.core.FgTeraboxClient.forScope(app,account.browserScope)
            try{cloud.writerAccess(account.cipherIdentity)}
            catch(denied:com.openlocal.office.core.FgTeraboxClient.MetadataFailure){
                if(denied.sessionExpired&&NduSettings.expired(app))throw SessionRejected(denied.providerCode)
                throw denied
            }
        }else authenticatedLogin().optJSONObject("data")?.optString("bdstoken").orEmpty()
        val agents=listOf(userAgent,"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36")
        var cause:Exception?=null
        for(path in listOf("/","/disk/home"))for(agent in agents){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("TeraBox upload stopped")
            try{
                val html=webBootstrap(path,agent)
                jsToken=com.openlocal.office.core.FgProviderWriteToken.extract(html,8)
                bdstoken=listOf(
                    Regex("""(?i)["']bdstoken["']\s*:\s*["']([A-Za-z0-9_-]{8,1024})["']"""),
                    Regex("""(?i)bdstoken%22%3A%22([A-Za-z0-9_-]{8,1024})%22""")
                ).firstNotNullOfOrNull { it.find(html)?.groupValues?.get(1) }?:bdstoken
                if(jsToken.isNotBlank())return
            }catch(throttle:FgProviderRateGate.RateLimitedException){throw throttle}
            catch(denied:SessionRejected){throw denied}
            catch(e:Exception){
                if(Thread.currentThread().isInterrupted)throw e
                cause=e
            }
        }
        // Rounder already uses the verified cookie-only provider API when
        // the web homepage is unavailable. Do not equate missing HTML with
        // authorization failure: precreate/create still require explicit
        // provider success and full independent remote verification. URL
        // imports retain their own required bdstoken and bootstrap policy.
        if(remoteImportRateContext!=null)throw UploadBootstrapUnavailable(cause)
    }

    fun createDirectory(path: String) {
        val verified=NduSettings.validateDirectory(path)
        if (verified in createdFolders) return
        var dir=""
        for (segment in verified.split('/').drop(1)) {
            dir+="/$segment"
            val result=request("/api/create","POST",
                mapOf("a" to "commit"),
                mapOf("path" to dir,"isdir" to "1","block_list" to "[]"))
            if (result.optInt("errno",0)!=0) {
                // Directory already existing: verify via API before ignoring failure.
                val check=request("/api/list","GET",mapOf("dir" to dir,"page" to "1","num" to "1"))
                ok(check,"Check directory")
            }
            createdFolders.add(dir)
        }
    }

    /** A zero-length original has no chunks. Use the existing provider
     * precreate/finalize protocol, without introducing any placeholder bytes.
     * This response alone is NOT an empty-file publication receipt. */
    internal fun createEmptyStagedFile(folder:String,name:String,checkDestination:()->Unit){
        val directory=operationDirectory(folder)
        require(name==safeFileName(name)&&name.matches(Regex("nexus-folder-[0-9a-f]{64}")))
        val path=operationPath(directory,name)
        checkDestination()
        val pre=request("/api/precreate","POST",emptyMap(),mapOf(
            "path" to path,"autoinit" to "1","target_path" to directory,
            "block_list" to JSONArray(listOf(DUMMY_MD5_A)).toString(),
            "local_mtime" to (System.currentTimeMillis()/1000).toString(),
            "file_limit_switch_v34" to "true"))
        ok(pre,"Empty-file precreate")
        checkDestination()
        if(pre.opt("return_type")?.toString()=="2")return
        val id=pre.optString("uploadid").takeIf{it.isNotBlank()&&it.length<=1024&&it.none{c->c.isISOControl()}}
            ?:throw java.io.IOException("TeraBox did not negotiate an empty-file upload")
        val created=request("/api/create","POST",mapOf("isdir" to "0","rtype" to "0"),mapOf(
            "path" to path,"size" to "0","uploadid" to id,"target_path" to directory,
            "block_list" to "[]","local_mtime" to (System.currentTimeMillis()/1000).toString()))
        ok(created,"Empty-file finalize")
        checkDestination()
    }

    private fun exactFileObservation(path:String,cancelled:()->Boolean={false}):JSONObject{
        NduBoundUpload.active(cancelled)
        val response=request("/api/filemetas","GET",mapOf(
            "target" to JSONArray(listOf(path)).toString(),"dlink" to "0"))
        NduBoundUpload.active(cancelled)
        try{
            if(remoteImportRateContext!=null)remoteImportOk(response,"File metadata")else ok(response,"File metadata")
            NduRemoteProof.exactPathRow(response,path)
            return response
        }catch(e:SessionRejected){throw e}
        catch(e:FgProviderRateGate.RateLimitedException){throw e}
        catch(e:java.io.InterruptedIOException){throw e}
        catch(metadata:java.io.IOException){
            // Missing metadata is ordinary for a new file. A successful,
            // exhaustive live parent listing is stronger evidence of absence.
            requireCurrent()
            val parent=path.substringBeforeLast('/').ifEmpty{"/"}
            val row=try{NduRemoteProof.exactChildFromDirectory(path,100){page->
                NduBoundUpload.active(cancelled)
                val listing=request("/api/list","GET",mapOf("dir" to parent,"num" to "100",
                    "page" to page.toString(),"order" to "name","desc" to "0"))
                NduBoundUpload.active(cancelled)
                ok(listing,"Check directory")
                listing
            }}catch(probe:Exception){
                if(probe is SessionRejected)throw probe
                if(probe is java.io.InterruptedIOException||probe is FgProviderRateGate.RateLimitedException)throw probe

                throw java.io.IOException("Exact TeraBox destination could not be verified",probe).also{it.addSuppressed(metadata)}
            }
            return JSONObject().put("errno",0).put("info",JSONArray().apply{if(row!=null)put(row)})
        }
    }

    /** One exact publication-name observation. A missing filemetas row
     * rejected by this provider is reconciled via the existing verified
     * parent enumeration, not mistaken for an inaccessible original.
     * Null is proven absence; a file or directory row is exact occupancy. */
    internal fun exactPublicationPath(path:String,cancelled:()->Boolean):JSONObject?{
        val parent=path.substringBeforeLast('/').ifEmpty{"/"}
        require(operationPath(parent,safeFileName(path.substringAfterLast('/')))==path)
        connect()
        val row=NduRemoteProof.exactPathRow(exactFileObservation(path,cancelled),path)?:return null
        require(com.openlocal.office.core.FgCloudRevision.number(row,"fs_id",-1L)>0L&&
            com.openlocal.office.core.FgCloudRevision.number(row,"isdir",-1L) in 0L..1L){"Exact destination type unavailable"}
        NduBoundUpload.active(cancelled);requireCurrent();return row
    }

    /** Do not mark an upload complete just because /api/create accepted the request.
     * Check that the remote object exists at the expected path with exact file size.
     * When a remote whole-file hash is available, require it to match as well.
     */
    private fun confirmRemote(path:String,size:Long,localMd5:String,
                              requireRemoteHash:Boolean=false,cancelled:()->Boolean={false},settle:Boolean=true,
                              reviewedPhoneName:(()->Unit)?=null):NduRemoteReceipt? {
        val item=NduRemoteProof.observe(path,settle,{wait->
            NduBoundUpload.active(cancelled)
            Thread.sleep(wait)
        }){
            NduBoundUpload.active(cancelled)
            exactFileObservation(path,cancelled)
        }?:return null
        val observed=NduRemoteProof.exactFile(item)
        val remoteMd5=item.optString("md5").trim()
        if(reviewedPhoneName!=null&&NduRemoteProof.differentOriginal(size,localMd5,observed,remoteMd5)){
            // Recheck the authorized folder object after the observation,
            // not just before it. A swapped folder is not a name conflict.
            reviewedPhoneName()
            throw NduRemoteProof.ReviewedNameOccupied()
        }
        if(observed.size!=size)
            throw java.io.IOException("Existing cloud path is not the selected original")
        if(remoteMd5.isNotBlank() && !remoteMd5.equals(localMd5,true))
            throw java.io.IOException("TeraBox remote hash does not match the local file")
        if(!NduRemoteProof.matches(path,size,localMd5,path,
            observed.size,observed.fsId,remoteMd5,requireRemoteHash))
            throw java.io.IOException("Existing cloud path lacks the required hash proof")
        NduBoundUpload.active(cancelled)
        return NduRemoteReceipt(path,size,observed.fsId,
            remoteMd5.ifBlank{null},System.currentTimeMillis(),observed.modified,
            if(item.has("thumbs")) com.openlocal.office.core.FgTeraboxClient.previewUnavailable(item) else null)
    }
    /** Recheck historical completed records before crediting them as verified. */
    fun verifyExisting(context:Context,uri:Uri,fileName:String,
                       categoryPath:String,cancelled:()->Boolean={false}):NduRemoteReceipt?{
        val plan=NduBoundUpload.scan(context,uri,cancelled)
        return verifyPinned(plan,fileName,categoryPath,cancelled)
    }
    internal fun verifyPinned(plan:NduBoundUpload.Plan,fileName:String,categoryPath:String,
                              cancelled:()->Boolean,settle:Boolean=true,reviewedPhoneName:(()->Unit)?=null):NduRemoteReceipt?{
        val path=operationPath(categoryPath,safeFileName(fileName))
        return confirmRemote(path,plan.bytes,plan.md5,true,cancelled,settle,reviewedPhoneName)
    }
    fun upload(context: Context, uri: Uri, fileName: String, categoryPath: String,
               cancelled: () -> Boolean = { false },
               progress: (Long,Long) -> Unit = { _,_ -> }):NduRemoteReceipt =
        uploadInternal(context,uri,fileName,categoryPath,true,cancelled,progress)
    internal fun uploadToExisting(context:Context,uri:Uri,fileName:String,categoryPath:String,
               cancelled:()->Boolean={false},progress:(Long,Long)->Unit={_,_->}):NduRemoteReceipt =
        uploadInternal(context,uri,fileName,categoryPath,false,cancelled,progress)
    internal fun uploadPinned(context:Context,uri:Uri,fileName:String,categoryPath:String,
                              account:String,plan:NduBoundUpload.Plan,cancelled:()->Boolean,
                              progress:(Long,Long)->Unit,destinationFolderId:Long?=null,
                              finalName:String?=null,destinationCheck:()->Unit={},
                              openPrivate:(()->InputStream)?=null,sharedVideoKey:String?=null):NduRemoteReceipt{
        val name=safeFileName(fileName);val folder=NduSettings.validateDirectory(categoryPath)
        if(sharedVideoKey==null)NduBoundUpload.requireStageName(name,plan.sha256,destinationFolderId,finalName)
        else require(openPrivate!=null&&destinationFolderId!=null&&destinationFolderId>0&&finalName!=null&&
            name==NduBoundUpload.operationStageName(destinationFolderId,plan.sha256,finalName,sharedVideoKey)){
            "Exact shared video staging path required"}
        return NduBoundUpload.Session.open(context,account,canonicalHost,folder+"/"+name,plan).use{session->
            transfer(context,uri,name,folder,plan,session,cancelled,progress,destinationCheck,openPrivate)
        }
    }
    /** Separate operation-owned stage from ordinary publication obligations. */
    internal fun uploadOperationPinned(context:Context,uri:Uri,name:String,folder:String,account:String,
        plan:NduBoundUpload.Plan,folderId:Long,finalName:String,operation:String,cancelled:()->Boolean,
        destinationCheck:()->Unit):NduRemoteReceipt{
        val exact=NduBoundUpload.operationStageName(folderId,plan.sha256,finalName,operation)
        require(name==exact&&name==safeFileName(name)&&operationDirectory(folder)==folder&&
            (folderId==0L)==(folder=="/"))
        return NduBoundUpload.Session.open(context,account,canonicalHost,operationPath(folder,name),plan).use{session->
            transfer(context,uri,name,folder,plan,session,cancelled,{_,_->},destinationCheck)
        }
    }
    private fun uploadInternal(context:Context,uri:Uri,fileName:String,categoryPath:String,
               createMissing:Boolean,cancelled:()->Boolean,progress:(Long,Long)->Unit):NduRemoteReceipt{
        val name=safeFileName(fileName);val folder=NduSettings.validateDirectory(categoryPath)
        val plan=NduBoundUpload.scan(context,uri,cancelled)
        NduBoundUpload.active(cancelled)
        if(createMissing)createDirectory(folder)
        return transfer(context,uri,name,folder,plan,null,cancelled,progress)
    }
    private fun transfer(context:Context,uri:Uri,name:String,folder:String,plan:NduBoundUpload.Plan,
                         session:NduBoundUpload.Session?,cancelled:()->Boolean,progress:(Long,Long)->Unit,
                         destinationCheck:()->Unit={},openPrivate:(()->InputStream)?=null):NduRemoteReceipt{
        val path=operationPath(folder,name);val size=plan.bytes
        val feedback=progress as? NduUploadFeedback
        fun active(){NduBoundUpload.active(cancelled);requireCurrent()}
        fun checkFolder(){active();destinationCheck();active()}
        fun source():InputStream?=if(openPrivate!=null)openPrivate() else context.contentResolver.openInputStream(uri)
        fun complete():NduRemoteReceipt{
            active()
            val proof=confirmRemote(path,size,plan.md5,true,cancelled)
                ?:throw java.io.IOException("TeraBox has not verified the exact uploaded bytes")
            checkFolder();session?.clear();progress(size,size);return proof
        }
        active()
        // Only a matching read-after-write final receipt can complete a
        // recovered session, including death after /api/create.
        verifyPinned(plan,name,folder,cancelled,settle=session==null||session.uploadId!=null)
            ?.let{checkFolder();session?.clear();progress(size,size);return it}
        fun negotiate():JSONObject{
            // Preserve the established provider negotiation. A new upload ID
            // does not inherit the acknowledgements of an older ID.
            val blocks=if(size>CHUNK_SIZE)JSONArray(listOf(DUMMY_MD5_A,DUMMY_MD5_B))else JSONArray(listOf(DUMMY_MD5_A))
            checkFolder()
            val pre=request("/api/precreate","POST",emptyMap(),mapOf(
                "path" to path,"autoinit" to "1","target_path" to folder,
                "block_list" to blocks.toString(),"local_mtime" to (System.currentTimeMillis()/1000).toString(),
                "file_limit_switch_v34" to "true"))
            ok(pre,"Precreate");active()
            return pre
        }
        fun negotiatedId(pre:JSONObject)=pre.optString("uploadid").takeIf{it.isNotBlank()&&it.length<=1024&&it.none{c->c.isISOControl()}}
            ?:throw java.io.IOException("TeraBox did not return a valid upload ID")
        var uploadId=session?.uploadId
        var recovered=uploadId!=null
        if(uploadId==null){
            val pre=negotiate()
            if(pre.opt("return_type")?.toString()=="2")return complete()
            uploadId=negotiatedId(pre)
            session?.begin(uploadId)
        }
        while(true){
        val id=checkNotNull(uploadId)
        val accepted=session?.count?:0
        try{
            // A retained acknowledgement is a checkpoint, not new wire
            // traffic. Start a replacement ID at zero, never borrow a rate.
            if(feedback!=null)feedback.acknowledged((0 until accepted).sumOf{plan.parts[it].bytes.toLong()},size)
            val host=if(accepted<plan.parts.size){
                active()
                val locate=JSONObject(read(connection("https://jp-data.terabox.com/rest/2.0/pcs/file?method=locateupload","GET",false)))
                checkedUploadHost(locate.optString("host"))
            }else ""
            // Revalidate all source chunks even when remote acknowledged
            // parts need not be retransmitted. A mutable donor cannot supply
            // a new file under the old original's staging identity.
            var uploaded=0L
            source()?.buffered()?.use{stream->
                for((index,part) in plan.parts.withIndex()){
                    // Replaying an acknowledged prefix is strictly a local
                    // read. Do not query the same remote folder for each
                    // replayed part. Every mutation still checks its identity.
                    if(index<accepted)NduBoundUpload.copyPart(stream,null,part,cancelled)
                    else{
                        active()
                        // An older queued transfer can outlive the space
                        // estimate made at intake. Recheck the real part
                        // and the journal replacement before each write.
                        require(context.cacheDir.usableSpace>part.bytes.toLong()+32L*1024*1024&&
                            (session==null||NduBoundUpload.freeAfterTransfer(context,part.bytes+NduBoundUpload.JOURNAL_ROOM)>=0L)){
                            "Insufficient temporary part space"
                        }
                        val cache=session?.partFile()?:File.createTempFile("asterion-cloud-part-",".tmp",context.cacheDir)
                        try{
                            FileOutputStream(cache).buffered().use{output->NduBoundUpload.copyPart(stream,output,part,cancelled)}
                            val noteWire=feedback?.let{observer->
                                {observer.startWriting(uploaded,part.bytes.toLong(),size)}
                            }
                            checkFolder();uploadChunk(host,path,id,index,name,cache,part.md5,cancelled,noteWire,feedback?.cancellationOwner)
                            active();session?.acknowledged(index,part.md5)
                        }finally{cache.delete()}
                    }
                    uploaded+=part.bytes
                    if(index>=accepted)feedback?.acknowledged(uploaded,size)
                    progress(uploaded,size)
                }
                active();require(stream.read()==-1){"Original grew during publication"}
            }?:throw java.io.IOException("Cannot read exact upload source")
            active()
            // A concurrent publication may have populated the stage while
            // parts were in flight. Accept exact bytes only; do not finalize
            // across a conflict or an unconfirmed metadata response.
            verifyPinned(plan,name,folder,cancelled,settle=recovered||session==null)
                ?.let{checkFolder();session?.clear();progress(size,size);return it}
            checkFolder()
            val finalized=request("/api/create","POST",mapOf("isdir" to "0","rtype" to "0"),mapOf(
                "path" to path,"size" to size.toString(),"uploadid" to id,"target_path" to folder,
                "block_list" to JSONArray(plan.parts.map{it.md5}).toString(),
                "local_mtime" to (System.currentTimeMillis()/1000).toString()))
            ok(finalized,"Finalize upload")
            return complete()
        }catch(e:ProviderRejected){
            // Metadata rejection is failed evidence, not a rejected write
            // or permission to replace a multipart session.
            if(e.step=="File metadata")throw e
            // A lost network reply, cancellation or malformed response never
            // reaches here. Reconcile the exact path before any renewal.
            active()
            val verified=try{verifyPinned(plan,name,folder,cancelled)}catch(probe:Exception){
                e.addSuppressed(probe);throw e
            }
            if(verified!=null){checkFolder();session?.clear();progress(size,size);return verified}
            if(!recovered||session==null||!session.canReplace(e.step,e.code))throw e
            // Do not guess whether this rejection is expiry, quota or a
            // different provider condition. Renew at most once in this call,
            // after live account authentication and fresh exact source proof.
            try{
                source()?.buffered()?.use{
                    NduBoundUpload.verifyStream(it,plan,cancelled)
                }?:throw java.io.IOException("Cannot reopen original for upload recovery")
                active()
                synchronized(bootstrapLock){if(shared?.generation==account.cipherIdentity)shared=null}
                connect()
                active()
                verifyPinned(plan,name,folder,cancelled)?.let{checkFolder();session.clear();progress(size,size);return it}
                val pre=negotiate()
                if(pre.opt("return_type")?.toString()=="2")return complete()
                val next=negotiatedId(pre)
                verifyPinned(plan,name,folder,cancelled)?.let{checkFolder();session.clear();progress(size,size);return it}
                if(next==id)throw java.io.IOException("Provider did not issue a distinct replacement upload ID")
                active();session.replaceRejected(id,next,e.step,e.code)
                uploadId=next;recovered=false
            }catch(probe:Exception){
                probe.addSuppressed(e);throw probe
            }
        }
        }
    }

    /** Public URL -> TeraBox cloud. It does not touch Android file storage.
     * TeraBox accepted != file saved; callers must query remote file metadata
     * later before crediting a cloud receipt. Never send login cookies or
     * private origin headers to the URL host from the Android device.
     */
    internal data class RemoteImportTicket(val taskId:String?)
    internal fun submitRemoteOriginal(source:String,directory:String,createMissing:Boolean=true):RemoteImportTicket {
        require(TeraBoxRemoteOriginals.verifiedPublicFileLink(source)){
            "Remote import requires a publicly fetchable original-file HTTPS link"
        }
        val destination=NduSettings.validateDirectory(directory)
        if(createMissing)createDirectory(destination)
        val response=request("/api/webmaster/remoteupload/submit","POST",
            fields=mapOf("urls" to source,"upload_to" to destination))
        remoteImportOk(response,"TeraBox remote original submission")
        val data=response.optJSONObject("data")
        val first=data?.optJSONArray("list")?.optJSONObject(0)
            ?:data?.optJSONArray("tasks")?.optJSONObject(0)
        val task=listOfNotNull(
            data?.optString("task_id")?.takeIf{it.isNotBlank()},
            data?.optString("taskid")?.takeIf{it.isNotBlank()},
            first?.optString("task_id")?.takeIf{it.isNotBlank()},
            first?.optString("taskid")?.takeIf{it.isNotBlank()},
            response.optString("task_id").takeIf{it.isNotBlank()}
        ).firstOrNull()?.take(120)
        return RemoteImportTicket(task)
    }
    /**
     * TeraBox cloud_dl backend for magnet links, no phone-side pieces.
     * A task ticket is NOT an original-file receipt.
     */
    data class CloudTorrentTicket(val taskId:String)
    fun submitCloudMagnet(magnet:String,savePath:String):CloudTorrentTicket {
        require(CloudTorrentPolicy.infoHash(magnet)!=null){
            "Require a valid selected BitTorrent v1 magnet info hash"
        }
        require(bdstoken.isNotBlank()){
            "TeraBox did not expose the authorized cloud-download token"
        }
        val directory=NduSettings.validateDirectory(savePath)
        val response=request("/rest/2.0/services/cloud_dl","POST",
            query=mapOf("bdstoken" to bdstoken),
            fields=mapOf("method" to "add_task","type" to "4",
                "task_from" to "1","source_url" to magnet,
                "selected_idx" to "","save_path" to directory))
        val errno=response.optInt("errno",
            response.optInt("error_code",0))
        if(errno in sessionCodes)reject(errno,false)
        check(errno==0){"TeraBox refused cloud torrent task ($errno)"}
        val data=response.optJSONObject("data")
        val task=listOf(response.optString("task_id"),
            data?.optString("task_id").orEmpty(),
            response.optString("taskid")).firstOrNull{
                it.matches(Regex("[A-Za-z0-9_-]{1,120}"))
            }?:throw java.io.IOException("Cloud torrent task ID missing")
        return CloudTorrentTicket(task)
    }
    fun cloudTorrentTask(taskId:String):JSONObject {
        require(taskId.matches(Regex("[A-Za-z0-9_-]{1,120}")))
        require(bdstoken.isNotBlank()){"Missing cloud-download token"}
        val response=request("/rest/2.0/services/cloud_dl","POST",
            query=mapOf("bdstoken" to bdstoken),
            fields=mapOf("method" to "query_task","op_type" to "0",
                "task_ids" to taskId))
        val error=response.optInt("errno",
            response.optInt("error_code",0))
        if(error in sessionCodes)reject(error,false)
        check(error==0){"TeraBox torrent query failed ($error)"}
        return response
    }
    /** A task status must be corroborated by actual nonempty files in its
     * isolated output directory. Do not treat an empty directory as complete.
     */
    fun cloudTorrentRemoteFiles(path:String):Pair<Int,Long>{
        val directory=NduSettings.validateDirectory(path)
        val response=request("/api/list","GET",
            query=mapOf("dir" to directory,"num" to "1000",
                "page" to "1","order" to "name"))
        ok(response,"TeraBox torrent file inventory")
        val files=response.optJSONArray("list")?:return 0 to 0L
        var count=0
        var total=0L
        for(i in 0 until files.length()){
            val row=files.optJSONObject(i)?:continue
            val size=row.optLong("size",0L)
            if(row.optInt("isdir",0)!=0 || size<=0L ||
                com.openlocal.office.core.FgCloudRevision.number(row,"fs_id",0L)<=0L)continue
            val name=row.optString("path")
            if(!name.startsWith(directory+"/"))continue
            count++
            total+=size
        }
        return count to total
    }
    /** Real TeraBox transfer record: never interpret a task-submitted
     * response alone as full file delivery. The server may not expose every
     * pending task or task URL; missing record is unknown, not a success.
     */
    fun remoteImportRecords(page:Int=1,limit:Int=30):JSONObject {
        require(page in 1..1000 && limit in 1..50)
        val response=request("/api/webmaster/remoteupload/record","POST",
            fields=mapOf("page" to page.toString(),
                "page_size" to limit.toString(),"order" to "desc","by" to "ctime"))
        remoteImportOk(response,"TeraBox remote original task listing")
        return response
    }
    /** Remote read-after-write. Returns evidence that *a file* exists at
     * the newly reserved cloud path with a positive byte size and fs_id;
     * publisher-original identity requires separate source proof.
     */
    fun remoteOriginalReceipt(path:String):NduRemoteReceipt?=remoteOriginalReceipt(path){false}
    internal fun remoteOriginalReceipt(path:String,cancelled:()->Boolean):NduRemoteReceipt? {
        NduBoundUpload.active(cancelled)
        require(NduSettings.validateDirectory(path.substringBeforeLast('/'))+
            "/"+safeFileName(path.substringAfterLast('/'))==path){
            "Untrusted TeraBox remote receipt path"
        }
        val response=exactFileObservation(path,cancelled)
        NduBoundUpload.active(cancelled)
        val item=NduRemoteProof.exactPathRow(response,path)?:return null
        val observed=NduRemoteProof.exactFile(item)
        return NduRemoteReceipt(path,observed.size,observed.fsId,
            item.optString("md5").trim().takeIf{it.isNotBlank()},
            System.currentTimeMillis(),observed.modified,
            if(item.has("thumbs"))com.openlocal.office.core.FgTeraboxClient.previewUnavailable(item) else null)
    }

    private class BodyAborted:java.io.InterruptedIOException("Phone upload stopped before part acknowledgement")
    private fun uploadChunk(host:String, path:String, uploadId:String, part:Int,
                            name:String, data:File, md5:String,cancelled:()->Boolean,
                            wire:(()->NduUploadWireMeter.Attempt?)?,owner:NduPhoneBodyCancellation.Owner?) {
        val uri="https://$host/rest/2.0/pcs/superfile2?"+formEncode(
            linkedMapOf("method" to "upload","path" to path,
                "uploadid" to uploadId,"partseq" to part.toString(),
                "app_id" to "250528","web" to "1"))
        val boundary="----Nocturne"+System.nanoTime().toString(16)
        val prefix=("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" +
            name.replace("\"","") + "\"\r\nContent-Type: application/octet-stream\r\n\r\n").toByteArray()
        val suffix="\r\n--$boundary--\r\n".toByteArray()
        var failure:Exception?=null
        repeat(4) { attempt ->
            NduBoundUpload.active(cancelled)
            if(attempt>0) Thread.sleep(1200L*(attempt+1))
            NduBoundUpload.active(cancelled)
            try {
                val conn=connection(uri,"POST",true)
                conn.doOutput=true
                conn.setRequestProperty("Content-Type","multipart/form-data; boundary=$boundary")
                conn.setFixedLengthStreamingMode(prefix.size.toLong()+data.length()+
                    suffix.size.toLong())
                try{
                    val stream=conn.outputStream
                    // Generic HttpURLConnection does not promise concurrent
                    // cancellation. The Android HTTPS delegate cancels the
                    // established request stream, not an application stream
                    // being closed by another thread. Use no hidden API.
                    val bodyLease=owner?.let{
                        NduPhoneBodyCancellation.live.bind(it){
                            if(conn.javaClass.name=="com.android.okhttp.internal.huc.HttpsURLConnectionImpl")
                                conn.disconnect()
                        }
                    }
                    try{
                        stream.use { output ->
                            NduBoundUpload.active(cancelled)
                            output.write(prefix)
                            val attemptMeter=wire?.invoke()
                            try{
                                var sent=0L
                                data.inputStream().buffered().use { input ->
                                    val buffer=ByteArray(128*1024)
                                    while(true){
                                        NduBoundUpload.active(cancelled)
                                        com.openlocal.office.core.FgDownloadNetwork.checkLiveIfScoped()
                                        val n=input.read(buffer);if(n<0)break
                                        if(n==0)throw java.io.IOException("Upload part made no progress")
                                        output.write(buffer,0,n)
                                        sent+=n
                                        attemptMeter?.wrote(sent)
                                    }
                                }
                                NduBoundUpload.active(cancelled);output.write(suffix)
                            }finally{
                                // Waiting for the server response is not sending.
                                attemptMeter?.close()
                            }
                        }
                    }finally{
                        // Include closing/flush in the abortable body. A
                        // late event cannot close a reused reply connection.
                        if(bodyLease?.finish()==true)throw BodyAborted()
                    }
                    NduBoundUpload.active(cancelled)
                    val result=JSONObject(read(conn))
                    if(result.has("errno"))ok(result,"Upload part")
                    val remoteHash=result.optString("md5")
                    if(!remoteHash.equals(md5,true))
                        throw java.io.IOException("TeraBox chunk integrity mismatch")
                    NduBoundUpload.active(cancelled)
                    return
                }finally{conn.disconnect()}
            } catch (e:ProviderRejected) {throw e}
              catch (e:BodyAborted) {throw e}
              catch (e:Exception) {NduBoundUpload.active(cancelled);failure=e}
        }
        throw java.io.IOException("TeraBox upload chunk failed: " +
            (failure?.message ?: "unknown"))
    }
}
