package com.azrael.pixivdumpsync

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.io.InterruptedIOException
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
        require(validId(id)&&query==query.trim()&&query.length in 2..180&&
            !AsterionSearchHub.isDirectAddress(query)&&mode in 0..AsterionSearchHub.MODELS)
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
    private fun read(file:AtomicFile):JSONObject?{
        if(!file.baseFile.exists()&&!File(file.baseFile.path+".bak").exists())return null
        return JSONObject(String(file.readFully(),Charsets.UTF_8))
    }
    private fun write(file:AtomicFile,row:JSONObject){
        val out=file.startWrite()
        try{
            out.write(row.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)
        }catch(e:Throwable){file.failWrite(out);throw e}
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
                    if(value==null)write(file,JSONObject().put("version",VERSION).put("id",id)
                        .put("query",query).put("mode",mode))
                    else check(value.getInt("version")==VERSION&&value.getString("id")==id&&
                        value.getString("query")==query&&value.getInt("mode")==mode){"Public search session identity changed"}
                    return action(dir)
                }
            }
        }finally{local.unlock()}
    }
    internal class Engine(private val dir:File){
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
    private fun records(dir:File,query:String,mode:Int):List<Page>{
        val files=dir.listFiles()?:error("Public search journal unavailable")
        return files.mapNotNull{f->
            val name=f.name.removeSuffix(".bak")
            Regex("page-([0-9]+)\\.json").matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()
        }.distinct().map{n->
            require(n in 0..1000)
            decode(checkNotNull(read(pageFile(dir,n))),query,mode,n)
        }.sortedBy{it.order}
    }
    fun restore(c:Context,id:String,query:String,mode:Int):List<Page> =
        locked(c,id,query,mode){records(it,query,mode)}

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
     * earlier optimistic status. Exact selected URL is never synthesized. */
    internal fun mergeResponse(previous:JSONObject?,next:JSONObject):JSONObject {
        if(previous==null)return JSONObject(next.toString())
        check(previous.getString("query")==next.getString("query")&&
            previous.getInt("mode")==next.getInt("mode")&&previous.getInt("page")==next.getInt("page"))
        val items=linkedMapOf<String,JSONObject>()
        for(row in array(previous,"items")+array(next,"items")){
            val key=SearchRanking.canonicalKey(row.getString("url"))
            val prior=items[key]
            if(prior==null)items[key]=JSONObject(row.toString())
            else{
                for(field in listOf("thumbnail","filename","detail","referer"))
                    if(prior.optString(field).isBlank()&&row.optString(field).isNotBlank())prior.put(field,row.getString(field))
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
            val history=records(dir,query,mode)
            val old=history.singleOrNull{it.number==page}
            require(old!=null||page==0||history.any{it.number==page-1&&it.response!=null}){
                "Earlier public search page has not been retained"
            }
            val order=Math.addExact(history.maxOfOrNull{it.order}?:0L,1L)
            val file=pageFile(dir,page)
            write(file,record(page,order,old?.responseOrder?:0L,"PENDING",old?.response,"Request interrupted before a complete response"))
            try{
                active()
                val next=action(Engine(dir))
                active();check(responseMatches(next,query,mode,page))
                val combined=mergeResponse(old?.response,next)
                write(file,record(page,order,order,"RECEIVED",combined,""))
                combined
            }catch(e:Exception){
                if(!Thread.currentThread().isInterrupted&&e !is InterruptedException&&e !is InterruptedIOException)
                    write(file,record(page,order,old?.responseOrder?:0L,"FAILED",old?.response,(e.message?:e.javaClass.simpleName).take(300)))
                throw e
            }
        }
}
