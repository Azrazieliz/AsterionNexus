package com.azrael.pixivdumpsync

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock

/**
 * Durable continuation of explicitly submitted public discovery only.
 * No acquisition, subscription, account credential or private Library
 * query is admitted by restoration. A restored request never executes
 * until the owner selects Continue or Retry.
 */
internal object NexusPublicSearchJournal {
    private const val VERSION=1
    private const val SEALED="nexus-public-receipt:1\n"
    private val pageHeader=Regex("""^nexus-public-order:1:([1-9][0-9]{0,18}):([0-9]{1,19})\n""")
    private data class Slot(val number:Int,val order:Long,val responseOrder:Long)
    private val locks=Array(64){ReentrantLock(true)}
    data class Session(val id:String,val query:String,val mode:Int)
    data class Page(val number:Int,val order:Long,val responseOrder:Long,val state:String,val response:JSONObject?,val problem:String)

    private fun validId(id:String):Boolean {
        // The UUID:epoch form remains usable by the older direct search
        // controller. A session is always bound to its exact public query.
        val parts=id.split(':')
        return parts.size in 1..2&&runCatching{UUID.fromString(parts[0]).toString()==parts[0]}.getOrDefault(false)&&
            (parts.size==1||parts[1].toIntOrNull()!=null)
    }
    private fun checkSession(id:String,query:String,mode:Int){
        require(validId(id)&&AsterionSearchHub.watchable(query)&&mode in 0..AsterionSearchHub.MODELS)
    }
    private fun root(c:Context)=File(c.noBackupFilesDir,"nexus-public-search")
    private fun prefs(c:Context)=c.getSharedPreferences("nexus_public_search_session",Context.MODE_PRIVATE)
    fun newSession(c:Context,query:String,mode:Int):Session{
        require(mode in 0..7)
        val session=Session(UUID.randomUUID().toString(),query,mode)
        checkSession(session.id,query,if(mode==7)0 else mode)
        check(prefs(c).edit().putString("last_public_session",JSONObject().put("version",VERSION)
            .put("id",session.id).put("query",query).put("mode",mode).toString()).commit()){
            "Unable to retain public search request"
        }
        return session
    }
    fun lastSession(c:Context):Session?{
        val value=prefs(c).getString("last_public_session",null)?:return null
        val row=JSONObject(value);check(row.getInt("version")==VERSION)
        val session=Session(row.getString("id"),row.getString("query"),row.getInt("mode"))
        require(session.mode in 0..7)
        checkSession(session.id,session.query,if(session.mode==7)0 else session.mode)
        return session
    }
    private fun active(){
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Public search interrupted")
    }
    // A public provider can return a signed candidate or a temporary
    // referer. Preserve the exact resolver bytes behind the same private
    // Android Keystore as direct retries, not plaintext URL substitutions.
    private fun domain(file:AtomicFile):String{
        val mode=checkNotNull(file.baseFile.parentFile)
        return SEALED+checkNotNull(mode.parentFile).name+"/"+mode.name+"/"+file.baseFile.name+"\n"
    }
    // No query, result or provider appears in the compact replay hint.
    // Its two numbers must match the authenticated record before use.
    private fun orderHeader(file:AtomicFile,row:JSONObject):String{
        if(!file.baseFile.name.startsWith("page-"))return ""
        val order=row.getLong("order")
        val response=row.optLong("response_order",if(row.optJSONObject("response")==null)0L else order)
        return "nexus-public-order:1:$order:$response\n"
    }
    private fun read(file:AtomicFile):JSONObject?{
        if(!file.baseFile.exists()&&!File(file.baseFile.path+".bak").exists())return null
        val raw=String(file.readFully(),Charsets.UTF_8)
        val hint=pageHeader.find(raw)?.value.orEmpty()
        if(raw.startsWith(SEALED,hint.length)){
            val clear=DirectRetryVault.reveal(raw.substring(hint.length+SEALED.length))
            val expected=domain(file)
            check(clear.startsWith(expected)){"Public search receipt belongs to a different request"}
            val row=JSONObject(clear.substring(expected.length))
            val actual=orderHeader(file,row)
            if(hint.isEmpty()&&actual.isNotEmpty())write(file,row)
            else check(actual==hint){"Public search page order changed"}
            return row
        }
        val legacy=JSONObject(raw)
        // Migrate on the original session's lease. Never enqueue a
        // request or follow a locator while opening prior local receipts.
        if(file.baseFile.name!="binding.json")write(file,legacy)
        return legacy
    }
    private fun write(file:AtomicFile,row:JSONObject){
        val saved=if(file.baseFile.name=="binding.json")row.toString()
            else orderHeader(file,row)+SEALED+DirectRetryVault.protect(domain(file)+row.toString())
        val bytes=saved.toByteArray(Charsets.UTF_8)
        val out=file.startWrite()
        try{
            out.write(bytes);out.fd.sync();file.finishWrite(out)
        }catch(e:Throwable){file.failWrite(out);throw e}
        // Android AtomicFile may log a rename failure rather than throwing.
        // A failed receipt or order reservation must not advance a page.
        val digest=MessageDigest.getInstance("SHA-256")
        val expected=digest.digest(bytes)
        file.openRead().use{input->
            check(input.channel.size()==bytes.size.toLong()){"Search receipt did not commit"}
            val block=ByteArray(minOf(64*1024,bytes.size))
            while(true){
                val count=input.read(block)
                if(count<0)break
                digest.update(block,0,count)
            }
        }
        check(MessageDigest.isEqual(expected,digest.digest())){"Search receipt did not commit"}
    }
    private fun <T> locked(c:Context,id:String,query:String,mode:Int,action:(File)->T):T{
        checkSession(id,query,mode);active()
        val dir=File(root(c),id+"/mode-"+mode)
        val local=locks[(dir.path.hashCode() and Int.MAX_VALUE)%locks.size]
        local.lockInterruptibly()
        try{
            check(dir.isDirectory||dir.mkdirs()||dir.isDirectory){"Public search journal unavailable"}
            RandomAccessFile(File(dir,"lease"),"rw").use{handle->
                handle.channel.lock().use{
                    active()
                    val file=AtomicFile(File(dir,"binding.json"))
                    val value=read(file)
                    if(value==null){
                        check(checkNotNull(dir.list()).all{it=="lease"||it=="binding.json.new"}){
                            "Missing binding for an earlier public search"
                        }
                        write(file,JSONObject().put("version",VERSION).put("id",id)
                            .put("query",query).put("mode",mode).put("last_order",0L))
                    }
                    else check(value.getInt("version")==VERSION&&value.getString("id")==id&&
                        value.getString("query")==query&&value.getInt("mode")==mode){"Public search session identity changed"}
                    return action(dir)
                }
            }
        }finally{local.unlock()}
    }
    internal class Engine(private val dir:File,val cursor:SearchIndexCursor=SearchIndexCursor()){
        private fun file(kind:String):AtomicFile{
            require(kind=="books"||kind=="games")
            return AtomicFile(File(dir,"engine-"+kind+".json"))
        }
        fun read(kind:String):JSONObject?=NexusPublicSearchJournal.read(file(kind))
        fun save(kind:String,state:JSONObject)=NexusPublicSearchJournal.write(file(kind),state)
    }
    private fun pageFile(dir:File,page:Int)=AtomicFile(File(dir,"page-"+page+".json"))
    private fun responseMatches(row:JSONObject,query:String,mode:Int,page:Int):Boolean=
        row.getString("query")==query&&row.getInt("mode")==mode&&row.getInt("page")==page
    private fun decode(row:JSONObject,query:String,mode:Int,page:Int):Page{
        check(row.getInt("version")==VERSION&&row.getInt("page")==page)
        val state=row.getString("state")
        require(state in setOf("PENDING","RECEIVED","FAILED"))
        val response=row.optJSONObject("response")
        check(response==null||responseMatches(response,query,mode,page))
        check(state!="RECEIVED"||response!=null)
        val order=row.getLong("order");check(order>0)
        val responseOrder=row.optLong("response_order",if(response==null)0L else order)
        check(responseOrder in 0..order&&(response==null)==(responseOrder==0L))
        return Page(page,order,responseOrder,state,response,row.optString("problem"))
    }
    private fun readPage(dir:File,query:String,mode:Int,page:Int):Page?{
        active()
        return read(pageFile(dir,page))?.let{decode(it,query,mode,page)}
    }
    private fun pageNumbers(dir:File):Sequence<Int>{
        val files=dir.listFiles()?:error("Public search journal unavailable")
        return files.asSequence().mapNotNull{f->
            val name=f.name.removeSuffix(".bak")
            Regex("page-([0-9]+)\\.json").matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()
        }.distinct().onEach{require(it in 0..1000)}
    }
    private fun slot(dir:File,query:String,mode:Int,n:Int):Slot{
        active()
        val file=pageFile(dir,n)
        val hint=file.openRead().use{input->
            val buffer=ByteArray(96)
            var size=0
            while(size<buffer.size){
                val read=input.read(buffer,size,buffer.size-size)
                if(read<=0)break
                size+=read
            }
            pageHeader.find(String(buffer,0,size,Charsets.US_ASCII))
        }
        if(hint!=null)return Slot(n,hint.groupValues[1].toLong(),hint.groupValues[2].toLong())
        val old=checkNotNull(readPage(dir,query,mode,n))
        return Slot(n,old.order,old.responseOrder)
    }
    // Reserving an order before the pending receipt makes a crash a gap,
    // never two attempts with one identity. Only the first pre-upgrade
    // request needs to walk all files, one page in memory at a time.
    private fun reserveOrder(dir:File,query:String,mode:Int,minimum:Long):Long{
        val file=AtomicFile(File(dir,"binding.json"))
        val binding=checkNotNull(read(file))
        val latest=if(binding.has("last_order"))binding.getLong("last_order")
            else pageNumbers(dir).maxOfOrNull{checkNotNull(readPage(dir,query,mode,it)).order}?:0L
        check(latest>=minimum){"Public search order changed"}
        val next=Math.addExact(latest,1L)
        active()
        write(file,binding.put("last_order",next))
        return next
    }
    /** A later failed retry does not change the order in which the user
     * received the last successful matches. Retain only compact order
     * hints and visit one response at a time under this session lease. */
    fun replay(c:Context,id:String,query:String,mode:Int,accept:(Page)->Unit){
        locked(c,id,query,mode){dir->
            val slots=pageNumbers(dir).map{slot(dir,query,mode,it)}.toList()
                .sortedBy{if(it.responseOrder==0L)it.order else it.responseOrder}
            val used=hashSetOf<Long>()
            for(slot in slots){
                val row=checkNotNull(readPage(dir,query,mode,slot.number))
                check(row.order==slot.order&&row.responseOrder==slot.responseOrder&&used.add(row.order)&&
                    (row.responseOrder==0L||row.responseOrder==row.order||used.add(row.responseOrder))){
                    "Conflicting public search receipt order"
                }
                accept(row)
            }
        }
    }

    private fun array(row:JSONObject?,key:String):List<JSONObject>{
        val a=row?.optJSONArray(key)?:return emptyList()
        return (0 until a.length()).map{a.getJSONObject(it)}
    }
    private fun strings(row:JSONObject,key:String):List<String>{
        val a=row.optJSONArray(key)?:return emptyList()
        return (0 until a.length()).map{a.getString(it)}
    }
    /** A retry preserves every previously retained candidate and successful
     * route observation. Latest failure evidence is not replaced by an
     * earlier optimistic status. A display alias is not a resolver identity. */
    internal fun mergeResponse(previous:JSONObject?,next:JSONObject):JSONObject {
        if(previous==null)return JSONObject(next.toString())
        check(previous.getString("query")==next.getString("query")&&
            previous.getInt("mode")==next.getInt("mode")&&previous.getInt("page")==next.getInt("page"))
        val items=linkedMapOf<String,JSONObject>()
        for(row in array(previous,"items")+array(next,"items")){
            val key=SearchRanking.discoveryKey(row.getString("url"))
            val prior=items[key]
            if(prior==null)items[key]=JSONObject(row.toString())
            else{
                for(field in listOf("thumbnail","detail"))
                    if(prior.optString(field).isBlank()&&row.optString(field).isNotBlank())prior.put(field,row.getString(field))
                // The referrer can carry an exact signed selection; absent
                // is also part of the original request. Never graft one from
                // another observation, even if its display key matches.
                if(prior.getString("url")==row.getString("url")&&
                    prior.optString("referer")==row.optString("referer")&&
                    prior.optString("kind")==row.optString("kind")&&
                    prior.optString("filename").isBlank()&&row.optString("filename").isNotBlank())
                    prior.put("filename",row.getString("filename"))
                for(field in listOf("creators","sources"))
                    prior.put(field,JSONArray((strings(prior,field)+strings(row,field)).distinct()))
            }
        }
        val routes=(array(previous,"route_pages")+array(next,"route_pages")).associateBy{it.getString("id")}
        val current=next.optInt("searched")
        val problems=strings(next,"errors").ifEmpty{if(current==0)listOf("No provider responded") else emptyList()}
        return JSONObject(next.toString()).put("items",JSONArray(items.values.toList()))
            .put("route_pages",JSONArray(routes.values.toList()))
            .put("searched",maxOf(previous.optInt("searched"),current))
            .put("errors",JSONArray(problems))
            .put("has_more",if(current==0)previous.optBoolean("has_more") else next.optBoolean("has_more"))
    }
    private fun record(page:Int,order:Long,responseOrder:Long,state:String,response:JSONObject?,problem:String)=JSONObject()
        .put("version",VERSION).put("page",page).put("order",order).put("response_order",responseOrder).put("state",state)
        .put("response",response?:JSONObject.NULL).put("problem",problem)

    /** The lease covers request admission, provider-engine checkpoints and
     * publishing the page receipt. If killed after a provider checkpoint
     * but before receipt publication, retry reconstructs that same page.
     * A failed receipt write is never treated as an advanced UI cursor. */
    fun request(c:Context,id:String,query:String,mode:Int,page:Int,action:(Engine)->JSONObject):JSONObject =
        locked(c,id,query,mode){dir->
            require(page in 0..1000)
            val old=readPage(dir,query,mode,page)
            val previous=if(page>0&&(old==null||mode<=2))readPage(dir,query,mode,page-1)else null
            require(old!=null||page==0||previous?.response!=null){
                "Earlier public search page has not been retained"
            }
            val order=reserveOrder(dir,query,mode,old?.order?:previous?.order?:0L)
            val file=pageFile(dir,page)
            write(file,record(page,order,old?.responseOrder?:0L,"PENDING",old?.response,"Request interrupted before a complete response"))
            val combined=try{
                active()
                val cursor=SearchIndexCursor(
                    SearchIndexCursor.decode(previous?.response?.optJSONObject(SearchIndexCursor.FIELD)),
                    SearchIndexCursor.decode(old?.response?.optJSONObject(SearchIndexCursor.FIELD)))
                val next=action(Engine(dir,cursor))
                active();check(responseMatches(next,query,mode,page))
                mergeResponse(old?.response,next)
            }catch(e:Exception){
                if(!Thread.currentThread().isInterrupted&&e !is InterruptedException&&e !is InterruptedIOException)
                    write(file,record(page,order,old?.responseOrder?:0L,"FAILED",old?.response,"Provider request incomplete. Retry this page."))
                throw e
            }
            // If publication itself is interrupted, leave that exact
            // atomic record (pending or committed) for the next local read.
            active()
            write(file,record(page,order,order,"RECEIVED",combined,""))
            combined
        }
}
