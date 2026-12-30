package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Searchable presentation index derived only from a signed, read-only K07.
 * Retained rows are not another taxonomy or a classifier. Each exact revision
 * has its own cache, and a successor can never inherit a predecessor's IDs. */
internal object NexusGalleryTaxonomy {
    data class Option(val id:String,val title:String)
    data class OptionPage(val rows:List<Option>,val previous:Boolean,val next:Boolean)
    private val p=NexusCorpusProtocol
    private val locks=ConcurrentHashMap<String,Any>()
    private fun fold(text:String)=Normalizer.normalize(text,Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    private fun pin(c:Context,s:CancellationSignal):NexusPrivateReviewSource.Binding{
        val transferred=NexusK07Transfer.catalogs(c,s).map(NexusFirstFiles::binding)
        val installed=NexusKnowledgeFiles.entries(c,s).filter{it.optString("profile")=="K07"}.map(NexusKnowledgeFiles::binding)
        return (installed.filter{a->transferred.none{it.namespace==a.namespace}}+transferred).distinct().singleOrNull()
            ?:error("A single current signed Identification Taxonomy is required.")
    }
    private fun stop(s:CancellationSignal){
        if(Thread.currentThread().isInterrupted)s.cancel()
        s.throwIfCanceled()
    }
    private fun file(c:Context,pin:NexusPrivateReviewSource.Binding,kind:String):File{
        val parent=File(c.cacheDir.canonicalFile,"gallery-k07").also{require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()))}
        return File(parent,kind+"-"+p.digest(pin.namespace+":"+pin.revision+":"+pin.sha)+".sqlite")
    }
    fun options(c:Context,kind:String,query:String,anchor:Option?,backwards:Boolean):OptionPage {
        require(kind in setOf("series","character","tag")&&(!backwards||anchor!=null))
        val signal=CancellationSignal()
        val selected=pin(c,signal)
        val file=file(c,selected,kind)
        return synchronized(locks.computeIfAbsent(kind){Any()}){
            SQLiteDatabase.openOrCreateDatabase(file,null).use{db->
                db.execSQL("CREATE TABLE IF NOT EXISTS options(id TEXT PRIMARY KEY,title TEXT NOT NULL,folded TEXT NOT NULL,aliases TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS gallery_k07_order ON options(folded,id)")
                db.execSQL("CREATE TABLE IF NOT EXISTS complete(slot INTEGER PRIMARY KEY CHECK(slot=1),sha TEXT NOT NULL)")
                if(!db.rawQuery("SELECT 1 FROM complete WHERE slot=1 AND sha=?",arrayOf(selected.sha)).use{it.moveToFirst()}){
                    // Partial pages are committed transactionally, and an
                    // interrupted native lease restarts the family safely;
                    // no partial catalogue is exposed as a complete picker.
                    NexusKnowledgeQuestions.galleryTaxonomy(c,selected,signal){native->
                        fun call(op:String,mode:String,configure:JSONObject.()->Unit={}):JSONObject {
                            stop(signal)
                            val q=JSONObject().put("method","nativeQuery").put("operation",op)
                                .put("namespace",selected.namespace).put("revision",selected.revision).put("mode",mode).apply(configure)
                            return JSONObject(native.request(q.toString())).also{
                                stop(signal);require(it.getString("namespace")==selected.namespace&&it.getString("revision")==selected.revision&&
                                    it.getString("canonicalAuthority")=="pinned-signed-K07"&&!it.getBoolean("ownerWrite"))
                            }
                        }
                        val families=when(kind){
                            "series"->listOf("SE")
                            "character"->listOf("CH")
                            else->call("canonicalCatalog","creator-study-families").getJSONArray("entries").let{a->
                                (0 until a.length()).map(a::getJSONObject).filter{it.optString("state")=="active"&&
                                    it.optJSONObject("definition")?.optString("kind")=="tag"}.map{it.getString("canonicalNamespace")}
                            }
                        }
                        for(family in families){
                            var cursor:JSONObject?=null
                            var limit=64
                            while(true){
                                stop(signal)
                                val result=try{call(if(family=="SE")"canonicalSeries" else "canonicalCatalog",
                                    if(kind=="tag")"creator-study-page" else "page"){
                                    if(family!="SE")put("canonicalNamespace",family)
                                    put("limit",limit);cursor?.let{put("cursor",it)}
                                }}catch(e:Exception){stop(signal);if(limit>1){limit=maxOf(1,limit/2);continue};throw e}
                                val entries=result.getJSONArray("entries")
                                val next=result.optJSONObject("next")
                                require(next!=null||result.optBoolean("complete"))
                                require(next==null||cursor==null||!p.same(next,cursor!!))
                                db.beginTransactionNonExclusive()
                                try{
                                    for(i in 0 until entries.length()){
                                        stop(signal);val row=entries.getJSONObject(i)
                                        if(row.optString("lifecycle")!="active")continue
                                        val id=row.getString("canonicalId")
                                        require(id.startsWith(family)&&p.sha.matches(row.getString("entryDigest")))
                                        if(kind=="tag"&&row.optString("taxonomyScope") !in setOf("subject","image"))continue
                                        val title=row.optString("canonicalName",row.optString("canonical_name")).takeIf(String::isNotBlank)?:continue
                                        val aliases=row.optJSONArray("aliases")?:JSONArray()
                                        val labels=buildList{
                                            for(j in 0 until aliases.length()){
                                                val value=aliases.opt(j)
                                                if(value is String)add(value)
                                                else (value as? JSONObject)?.optString("text")?.takeIf(String::isNotBlank)?.let(::add)
                                            }
                                        }.joinToString("\u001f"){fold(it)}
                                        db.execSQL("INSERT OR REPLACE INTO options(id,title,folded,aliases) VALUES(?,?,?,?)",
                                            arrayOf(id,title,fold(title),labels))
                                    }
                                    db.setTransactionSuccessful()
                                }finally{db.endTransaction()}
                                cursor=next
                                if(cursor==null)break
                            }
                        }
                    }
                    require(pin(c,signal)==selected){"Identification knowledge changed while preparing choices. Retry."}
                    db.execSQL("INSERT OR REPLACE INTO complete(slot,sha) VALUES(1,?)",arrayOf(selected.sha))
                    // Only superseded presentation indexes, never signed
                    // Knowledge or original files, are disposable.
                    file.parentFile?.listFiles()?.filter{it!=file&&it.name.startsWith("$kind-")&&it.name.endsWith(".sqlite")}
                        ?.forEach{old->SQLiteDatabase.deleteDatabase(old)}
                }
                check(pin(c,signal)==selected){"Identification knowledge changed. Retry."}
                val term=fold(query.trim())
                val args=mutableListOf(term,term,term)
                val match="(instr(folded,?)>0 OR instr(lower(id),?)>0 OR instr(aliases,?)>0)"
                val cmp=if(backwards)"<" else ">"
                val order=if(backwards)"DESC" else "ASC"
                val resume=if(anchor==null)"" else{
                    args+=listOf(fold(anchor.title),fold(anchor.title),anchor.id)
                    " AND (folded $cmp ? OR (folded=? AND id $cmp ?))"
                }
                val entries=db.rawQuery("SELECT id,title FROM options WHERE $match$resume ORDER BY folded $order,id $order LIMIT 51",
                    args.toTypedArray()).use{rows->buildList{while(rows.moveToNext())add(Option(rows.getString(0),rows.getString(1)))}}
                val page=entries.take(50)
                if(backwards)OptionPage(page.reversed(),entries.size>50,anchor!=null)
                else OptionPage(page,anchor!=null,entries.size>50)
            }
        }
    }
}
