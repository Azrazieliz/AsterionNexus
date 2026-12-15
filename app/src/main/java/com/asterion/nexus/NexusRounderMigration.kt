package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import org.json.*
import java.io.*
import java.security.MessageDigest

/** Actual Rounder WebView localStorage export. Legacy names are not canonical
 * content identities; binding requires an explicit selected Nexus original.
 * No cloud credential, old SAF permission or foreign URI is activated. */
class NexusRounderMigration(context:Context){
    private val app=context.applicationContext
    private val root get()=File(app.noBackupFilesDir,"rounder-migrations").apply{check(isDirectory||mkdirs()||isDirectory)}
    data class Staged(val sha:String,val file:File,val records:Int,val bookmarks:Int,val recent:Int)
    data class Bookmark(val exportSha:String,val key:String,val name:String,val chapter:Int,val fraction:Double,val boundSha:String?,val selection:String?=null)
    internal data class Window<T>(val rows:List<T>,val previous:String?,val next:String?)
    internal data class Receipt(val sha:String,val accepted:Long,val records:Int?,val bookmarks:Int?,val recent:Int?)
    internal data class Snapshot(val retained:Staged,val bound:Boolean,val recent:List<String>,val bookmarks:Window<Bookmark>)
    companion object{
        private val decisions=Any()
        const val SCHEMA="asterion.rounder.reader-export.v1"
        const val PREFIX="fg.book.preferences.v2."
        private const val MAX=4*1024*1024
        private val controlKeys=setOf("fg.controls.bg","fg.controls.ink","fg.controls.size","fg.controls.font",
            "fg.controls.mode:epub","fg.controls.mode:pdf","fg.controls.mode:comic","fg.controls.mode:text")
        /** Keep at most one page of keys even for the oldest installations.
         * The cursor uses a strict edge, never a row offset or mutable binding state. */
        internal fun keys(values:Sequence<String>,cursor:String,limit:Int):Window<String>{
            require(limit in 1..48)
            val previous=cursor.startsWith("-")
            require(cursor.isEmpty()||((previous||cursor.startsWith("+"))&&cursor.length>1))
            val boundary=cursor.drop(1)
            val selected=java.util.TreeSet<String>()
            var earlier=false;var later=false
            for(value in values){
                if(cursor.isNotEmpty()){
                    if(previous&&value>=boundary){later=true;continue}
                    if(!previous&&value<=boundary){earlier=true;continue}
                }
                selected.add(value)
                if(selected.size>limit){
                    if(previous){selected.pollFirst();earlier=true}
                    else{selected.pollLast();later=true}
                }
            }
            val rows=selected.toList()
            return Window(rows,if(earlier&&rows.isNotEmpty())"-"+rows.first()else null,
                if(later&&rows.isNotEmpty())"+"+rows.last()else null)
        }
        internal fun validate(raw:String):JSONObject{
            val doc=JSONObject(raw)
            require(doc.getString("schema")==SCHEMA){"Not a Rounder reader export"}
            val records=doc.getJSONObject("records")
            require(records.length()<=10000){"Too many reader records"}
            val names=records.keys()
            while(names.hasNext()){
                val key=names.next()
                require(key.length in 1..1024&&!key.any{it.isISOControl()}){"Invalid reader key"}
                require(key.startsWith(PREFIX)||key in controlKeys||key=="asterion-rounder-recent-v1"){"Unexpected export record"}
                val value=records.getString(key)
                require(value.length<=128*1024){"Reader record exceeds budget"}
                when{
                    key.startsWith(PREFIX)&&key.endsWith(".position")->{
                        val pos=JSONObject(value)
                        val chapter=pos.getInt("chapter");val percent=pos.getDouble("percent")
                        require(key.length>PREFIX.length+".position".length && pos.getDouble("chapter")==chapter.toDouble())
                        require(chapter in 0..1000000&&percent.isFinite()&&percent in 0.0..1.0){"Invalid legacy bookmark"}
                    }
                    key.startsWith(PREFIX)->JSONObject(value) // appearance record, retained without applying unchecked values
                    key=="asterion-rounder-recent-v1"->{
                        val rows=JSONArray(value);require(rows.length()<=24)
                        for(i in 0 until rows.length()){
                            val row=rows.getJSONObject(i)
                            require(row.getString("name").length in 1..1024)
                            // URI or path is inert historical data, not an authorization.
                            require(row.optString("path").length<=4096&&row.optString("uri").length<=4096)
                        }
                    }
                }
            }
            return doc
        }
    }
    private fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun bounded(uri:Uri):ByteArray{
        require(uri.scheme=="content")
        return (app.contentResolver.openInputStream(uri)?:error("Selected export unavailable")).use{input->
            val out=ByteArrayOutputStream();val buffer=ByteArray(32768)
            while(true){val n=input.read(buffer);if(n<0)break;if(n==0)continue;require(n<=MAX-out.size()){"Rounder export exceeds 4 MiB"};out.write(buffer,0,n)}
            out.toByteArray()
        }
    }
    private fun decode(bytes:ByteArray)=Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    private fun atomic(file:File,data:ByteArray){
        val f=AtomicFile(file);val out=f.startWrite()
        try{out.write(data);f.finishWrite(out)}catch(e:Exception){f.failWrite(out);throw e}
    }
    private fun read(sha:String):JSONObject{
        require(sha.matches(Regex("[0-9a-f]{64}")))
        val file=File(root,sha+".json")
        require(file.isFile&&file.length() in 1..MAX.toLong()){"Rounder export unavailable"}
        val bytes=file.readBytes()
        require(digest(bytes)==sha){"Rounder export hash mismatch"}
        return validate(decode(bytes))
    }
    private fun report(sha:String,doc:JSONObject):Staged{
        val records=doc.getJSONObject("records")
        val n=records.keys().asSequence().count{it.startsWith(PREFIX)&&it.endsWith(".position")}
        val recent=records.optString("asterion-rounder-recent-v1","[]").let{JSONArray(it).length()}
        return Staged(sha,File(root,sha+".json"),records.length(),n,recent)
    }
    fun stage(uri:Uri):Staged{
        val bytes=bounded(uri)
        val doc=validate(decode(bytes))
        val sha=digest(bytes)
        val selected=report(sha,doc)
        return synchronized(decisions){
            if(!selected.file.exists()){
                require(NexusPhoneBudget.spendable(root)>=bytes.size.toLong())
                atomic(selected.file,bytes)
            }
            // Read the actual retained file even on first selection.
            check(report(sha,read(sha))==selected)
            selected
        }
    }

    private fun receipt(sha:String):Receipt{
        require(sha.matches(Regex("[0-9a-f]{64}")))
        val marker=File(root,sha+".accepted")
        require(marker.isFile&&marker.length() in 1L..2048L)
        val row=JSONObject(decode(marker.readBytes()))
        require(row.getString("schema")==SCHEMA&&row.getString("sha256")==sha)
        val count=row.getInt("records")
        val bookmarks=row.getInt("bookmarks")
        val recent=row.getInt("recent")
        require(count in 0..10000&&bookmarks in 0..count&&recent in 0..24)
        return Receipt(sha,marker.lastModified(),count,bookmarks,recent)
    }

    private fun accepted(sha:String):JSONObject{
        val marker=receipt(sha)
        val doc=read(sha)
        val actual=report(sha,doc)
        require(marker.records==actual.records&&marker.bookmarks==actual.bookmarks&&marker.recent==actual.recent)
        return doc
    }

    internal fun staged(sha:String)=report(sha,read(sha))

    fun apply(staged:Staged):Staged=synchronized(decisions){
        val actual=report(staged.sha,read(staged.sha))
        require(actual==staged)
        val marker=File(root,staged.sha+".accepted")
        if(!marker.exists())atomic(marker,JSONObject().put("schema",SCHEMA).put("sha256",staged.sha)
            .put("records",actual.records).put("bookmarks",actual.bookmarks).put("recent",actual.recent).toString().toByteArray(Charsets.UTF_8))
        accepted(staged.sha)
        actual
    }

    /** A damaged snapshot has its own unavailable row. Opening this list
     * never parses every imported book, nor hides other readable snapshots. */
    internal fun receipts(cursor:String):Window<Receipt>{
        val window=java.nio.file.Files.newDirectoryStream(root.toPath(),"*.accepted").use{directory->
            val names=directory.asSequence().mapNotNull{path->
                val file=path.toFile()
                val sha=file.nameWithoutExtension
                if(!sha.matches(Regex("[0-9a-f]{64}")))null
                else (Long.MAX_VALUE-file.lastModified().coerceAtLeast(0L)).toString().padStart(19,'0')+":"+sha
            }
            keys(names,cursor,16)
        }
        val rows=window.rows.map{key->
            val sha=key.substringAfter(':')
            try{receipt(sha)}
            catch(_:Exception){Receipt(sha,Long.MAX_VALUE-key.substringBefore(':').toLong(),null,null,null)}
        }
        return Window(rows,window.previous,window.next)
    }

    internal fun snapshot(sha:String,cursor:String,query:String):Snapshot{
        require(query.length<=180)
        val doc=accepted(sha)
        val records=doc.getJSONObject("records")
        val window=keys(records.keys().asSequence().filter{key->
            key.startsWith(PREFIX)&&key.endsWith(".position")&&
                key.removePrefix(PREFIX).removeSuffix(".position").contains(query,ignoreCase=true)
        },cursor,32)
        val registry=NexusRegistry(app)
        val bindings=registry.rounderBindings(sha,window.rows)
        val rows=window.rows.map{key->
            val pos=JSONObject(records.getString(key))
            val binding=bindings[key]
            Bookmark(sha,key,key.removePrefix(PREFIX).removeSuffix(".position"),
                pos.getInt("chapter"),pos.getDouble("percent"),binding?.sha,binding?.selection)
        }
        val recent=JSONArray(records.optString("asterion-rounder-recent-v1","[]"))
        return Snapshot(report(sha,doc),registry.hasRounderBindings(sha),
            (0 until recent.length()).map{recent.getJSONObject(it).getString("name")},
            Window(rows,window.previous,window.next))
    }

    private fun requireCurrent(bookmark:Bookmark){
        val records=accepted(bookmark.exportSha).getJSONObject("records")
        require(bookmark.key.startsWith(PREFIX)&&bookmark.key.endsWith(".position"))
        val actual=JSONObject(records.getString(bookmark.key))
        require(bookmark.name==bookmark.key.removePrefix(PREFIX).removeSuffix(".position")&&
            bookmark.chapter==actual.getInt("chapter")&&bookmark.fraction==actual.getDouble("percent"))
        val current=NexusRegistry(app).rounderBindings(bookmark.exportSha,listOf(bookmark.key))[bookmark.key]
        check(current?.sha==bookmark.boundSha&&current?.selection==bookmark.selection)
    }

    internal fun bind(bookmark:Bookmark,book:NexusBookChoice):NexusRegistry.Item {
        requireCurrent(bookmark)
        require(bookmark.boundSha==null||bookmark.boundSha==book.sha)
        val registry=NexusRegistry(app)
        val uri=book.requireCurrent(app,"EPUB")
        com.openlocal.office.core.BookArchive(app,uri,true).use{archive->
            require(bookmark.chapter in 0 until archive.chapterCount()){ "Bookmark chapter is outside the selected EPUB" }
        }
        check(book.requireCurrent(app,"EPUB")==uri){"Selected book changed"}
        val item=registry.findLocation(book.location,book.sha)?.takeIf(book::matches)?:error("Selected EPUB changed")
        synchronized(decisions){
            requireCurrent(bookmark)
            registry.bindRounderBookmark(bookmark.exportSha,bookmark.key,book.sha,bookmark.chapter,bookmark.fraction,
                book.location,NexusBookChoice.encode(book),bookmark.boundSha!=null,bookmark.selection)
        }
        return item
    }

    /** Do not fall back to a different alias or cloud account after recovery. */
    internal fun reopen(bookmark:Bookmark):NexusRegistry.Item{
        requireCurrent(bookmark)
        val book=NexusBookChoice.decode(checkNotNull(bookmark.selection))
        check(book.sha==bookmark.boundSha)
        book.requireCurrent(app,"EPUB")
        requireCurrent(bookmark)
        return NexusRegistry(app).findLocation(book.location,book.sha)?.takeIf(book::matches)?:error("Linked edition changed")
    }

    fun rollback(sha:String)=synchronized(decisions){
        accepted(sha)
        // Reading progress remains authoritative even if a location has since disappeared.
        require(!NexusRegistry(app).hasRounderBindings(sha)){"This snapshot has bound reading positions"}
        check(File(root,sha+".accepted").delete()){"Migration receipt could not be revoked"}
    }
}
