package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.UUID

/** Private exact installed-source evidence. This does not normalize data into
 * replacement JSON or grant a native authority. Each capture has its own
 * immutable full-record stream and per-table receipts; revalidation compares
 * a newly read source to that exact historical capture. */
internal object NexusInstalledEvidenceAudit{
    private val P=NexusCorpusProtocol
    private fun root(c:Context)=File(c.noBackupFilesDir,"nexus-installed-migration-evidence").canonicalFile
    private fun request(g:NexusNativeMigration.Grant)=P.digest(JSONObject()
        .put("namespace",g.namespace).put("baseline",g.baseline).put("source",g.source).put("header",g.header))
    private fun check(signal:CancellationSignal){
        signal.throwIfCanceled()
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Installed evidence capture interrupted")
    }
    private fun hash(file:File,signal:CancellationSignal):String{
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(128*1024).use{input->
            val block=ByteArray(128*1024)
            while(true){check(signal);val n=input.read(block);if(n<0)break;require(n>0);digest.update(block,0,n)}
        }
        return P.hex(digest.digest())
    }
    private data class Table(val source:String,val name:String,val expected:Long,
                             val digest:MessageDigest=MessageDigest.getInstance("SHA-256"),
                             var rows:Long=0,var chunks:Long=0)
    /** Reused for both streaming capture and current source verification.
     * The table digest covers the exact schema, ordered typed row data and
     * every emitted byte chunk, not merely the row count or identity set. */
    internal class Ledger(private val write:(ByteArray)->Unit={}){
        private val digest=MessageDigest.getInstance("SHA-256")
        private val tables=JSONArray()
        private val sources=JSONArray()
        private val keys=HashSet<String>()
        private var current:Table?=null
        private var source:String?=null
        private var missing=0
        private var totalRows=0L
        private var totalRecords=0L
        private var bytes=0L
        private var manifest=false
        private val expectedSources=LinkedHashSet<String>()
        private val remainingSources=LinkedHashSet<String>()
        private val expectedTables=LinkedHashSet<String>()
        private var sourceMissingCount=0
        private data class Span(val type:String,val offset:Long,val length:Long)
        private fun distinctStrings(rows:JSONArray):Set<String>{
            val result=LinkedHashSet<String>()
            for(i in 0 until rows.length())require(result.add(rows.getString(i))) {"Repeated declared source or table"}
            return result
        }
        private var finished=false
        private var lastKey:JSONArray?=null
        private var pendingChunks=linkedMapOf<String,Span>()
        private fun finishChunks(){
            require(pendingChunks.values.all{it.offset==it.length}){"Incomplete typed SQLite cell chunks"}
            pendingChunks.clear()
        }
        fun accept(record:JSONObject){
            require(!finished)
            val kind=record.getString("kind")
            val raw=P.utf8(P.canonical(record)+"\n")
            when(kind){
                "owner-manifest"->{
                    require(!manifest&&totalRecords==0L&&record.getString("schema")=="nexus-owner-installed-source/1")
                    require(!record.getBoolean("crossDatabaseAtomic")&&!record.getBoolean("canonicalAuthorityTransferred"))
                    expectedSources.addAll(distinctStrings(record.getJSONArray("sourceDatabases")));require(expectedSources.isNotEmpty())
                    remainingSources.addAll(expectedSources);manifest=true
                }
                "source-missing"->{
                    require(manifest&&source==null&&current==null)
                    val name=record.getString("source");require(remainingSources.remove(name)&&keys.add("source:"+name))
                    missing=Math.addExact(missing,1)
                    sources.put(JSONObject(record.toString()))
                }
                "source-schema"->{
                    require(manifest&&source==null&&current==null)
                    val name=record.getString("source");require(remainingSources.remove(name)&&keys.add("source:"+name));source=name
                    expectedTables.clear();expectedTables.addAll(distinctStrings(record.getJSONArray("selectedTables")))
                    val missingTables=distinctStrings(record.getJSONArray("missingRequiredTables"));require(missingTables.intersect(expectedTables).isEmpty())
                    sourceMissingCount=missingTables.size;missing=Math.addExact(missing,sourceMissingCount)
                    sources.put(JSONObject(record.toString()))
                }
                "schema-object","sqlite-allocation-counter"->require(source==record.getString("source")&&current==null)
                "table"->{
                    require(source==record.getString("source")&&current==null)
                    val name=record.getString("table");require(expectedTables.remove(name)&&keys.add("table:"+source+"/"+name))
                    val expected=record.getLong("rowCount");require(expected>=0)
                    current=Table(checkNotNull(source),name,expected)
                    current!!.digest.update(raw);lastKey=null
                }
                "row"->{
                    val table=checkNotNull(current)
                    finishChunks()
                    require(table.source==record.getString("source")&&table.name==record.getString("table")&&
                        table.rows==record.getLong("tableOrdinal")&&table.rows<table.expected)
                    lastKey=record.getJSONArray("key")
                    val values=record.getJSONObject("values")
                    for(column in values.keys()){
                        val cell=values.getJSONObject(column)
                        if(cell.optBoolean("chunked")){
                            val size=cell.getLong("byteLength");require(size>0)
                            val type=cell.getString("type");require(type=="text"||type=="blob")
                            pendingChunks[column]=Span(type,0L,size)
                        }
                    }
                    table.rows++;totalRows++;table.digest.update(raw)
                }
                "cell-chunk"->{
                    val table=checkNotNull(current)
                    require(table.source==record.getString("source")&&table.name==record.getString("table")&&
                        table.rows>0&&record.getLong("tableOrdinal")==table.rows-1&&
                        P.canonical(lastKey)==P.canonical(record.getJSONArray("key")))
                    val column=record.getString("column");val span=checkNotNull(pendingChunks[column])
                    val offset=record.getLong("byteOffset");val extent=record.getLong("byteLength")
                    val value=record.getString("value")
                    require(record.getString("encoding")=="hex"&&record.getString("type")==span.type&&offset==span.offset&&extent in 1..32768&&
                        record.getLong("totalBytes")==span.length&&extent<=span.length-offset&&value.length.toLong()==extent*2&&
                        value.all{it in '0'..'9'||it in 'A'..'F'||it in 'a'..'f'}){"Invalid exact SQLite cell chunk"}
                    pendingChunks[column]=span.copy(offset=offset+extent)
                    table.chunks++;table.digest.update(raw)
                }
                "table-end"->{
                    val table=checkNotNull(current);finishChunks()
                    require(table.source==record.getString("source")&&table.name==record.getString("table")&&
                        table.rows==table.expected&&table.rows==record.getLong("rowCount")){"Incomplete installed table"}
                    table.digest.update(raw)
                    tables.put(JSONObject().put("source",table.source).put("table",table.name).put("rows",table.rows)
                        .put("cellChunks",table.chunks).put("sha256",P.hex(table.digest.digest())))
                    current=null;lastKey=null
                }
                "source-end"->{
                    require(source==record.getString("source")&&current==null&&expectedTables.isEmpty()){"Installed table inventory is incomplete"}
                    val declared=sources.getJSONObject(sources.length()-1).getJSONArray("selectedTables").length()
                    require(record.getInt("tableCount")==declared&&record.getInt("missingRequiredCount")==sourceMissingCount)
                    source=null
                }
                else->error("Unsupported installed evidence record: "+kind)
            }
            write(raw);digest.update(raw)
            totalRecords=Math.addExact(totalRecords,1L);bytes=Math.addExact(bytes,raw.size.toLong())
        }
        fun finish():JSONObject{
            require(!finished&&manifest&&current==null&&source==null&&remainingSources.isEmpty()){"Installed source inventory is incomplete"};finished=true
            return JSONObject().put("sha256",P.hex(digest.digest())).put("bytes",bytes)
                .put("records",totalRecords).put("rows",totalRows).put("tables",tables).put("sources",sources)
                .put("missingSourceOrRequiredTableCount",missing).put("declaredInstalledScopeCaptured",missing==0)
                .put("crossDatabaseAtomic",false).put("semanticReconciliationComplete",false)
        }
    }
    internal fun compare(captured:JSONObject,current:JSONObject):JSONObject{
        fun indexed(value:JSONObject):Map<Pair<String,String>,JSONObject>{
            val rows=value.getJSONArray("tables")
            return (0 until rows.length()).map{rows.getJSONObject(it)}.associateBy{it.getString("source") to it.getString("table")}
        }
        val a=indexed(captured);val b=indexed(current);val changed=JSONArray()
        for(key in (a.keys+b.keys).sortedWith(compareBy<Pair<String,String>>{it.first}.thenBy{it.second})){
            val before=a[key];val after=b[key]
            if(before==null||after==null||!P.same(before,after))changed.put(JSONObject()
                .put("source",key.first).put("table",key.second)
                .put("before",before?:JSONObject.NULL).put("after",after?:JSONObject.NULL))
        }
        val exact=captured.getString("sha256")==current.getString("sha256")&&captured.getLong("bytes")==current.getLong("bytes")
        return JSONObject().put("capturedSha256",captured.getString("sha256")).put("currentSha256",current.getString("sha256"))
            .put("changedTables",changed).put("exactEvidenceMatches",exact)
            .put("sourceManifestMatches",P.canonical(captured.getJSONArray("sources"))==P.canonical(current.getJSONArray("sources")))
            .put("completeSourceEvidence",captured.getBoolean("declaredInstalledScopeCaptured")&&current.getBoolean("declaredInstalledScopeCaptured"))
            .put("semanticReconciliationComplete",false).put("canonicalActivationAuthorized",false)
    }
    private fun directory(c:Context,id:String):File{
        require(P.uuid.matches(id));val root=root(c)
        return File(root,id).canonicalFile.also{require(it.parentFile==root)}
    }
    private fun checked(c:Context,g:NexusNativeMigration.Grant,receipt:JSONObject,signal:CancellationSignal):File{
        require(receipt.getString("schema")=="nexus-installed-evidence-capture/1"&&receipt.getString("requestDigest")==request(g))
        val dir=directory(c,receipt.getString("captureId"));val file=File(dir,"installed-exact.jsonl")
        val evidence=receipt.getJSONObject("evidence")
        require(file.canonicalFile.parentFile==dir&&file.isFile&&file.length()==evidence.getLong("bytes")&&
            hash(file,signal)==evidence.getString("sha256")){"Retained installed evidence changed or is incomplete"}
        receipt.optJSONObject("fieldComparison")?.let{proof->
            val comparison=File(dir,"installed-comparison.jsonl")
            require(proof.getString("sourceSha256")==evidence.getString("sha256")&&comparison.canonicalFile.parentFile==dir&&
                comparison.isFile&&comparison.length()==proof.getLong("bytes")&&hash(comparison,signal)==proof.getString("sha256"))
                {"Retained installed field comparison changed"}
        }
        return dir
    }
    @Synchronized fun capture(c:Context,g:NexusNativeMigration.Grant,signal:CancellationSignal):JSONObject{
        val root=root(c);check(root.isDirectory||root.mkdirs()||root.isDirectory)
        val budget=root.usableSpace/3
        require(budget>=8L*1024*1024){"Insufficient private storage for the exact installed evidence stream"}
        val id=UUID.randomUUID().toString();val tmp=File(root,"."+id+".part")
        check(tmp.mkdir())
        try{
            val receipt=NexusMigrationJoin(tmp,budget,{check(signal)}).use{join->
                var written=0L
                val comparison=NexusInstalledFieldComparison(join)
                val evidence=FileOutputStream(File(tmp,"installed-exact.jsonl")).use{stream->
                    val output=BufferedOutputStream(stream,128*1024)
                    val ledger=Ledger{raw->
                        check(signal)
                        require(raw.size.toLong()<=budget-written){"Exact installed evidence exceeds available private storage"}
                        output.write(raw);written+=raw.size
                    }
                    NexusLegacyKnowledgeSource.forEachOwnerAuditRecord(c,{check(signal)}){record->ledger.accept(record);comparison.accept(record)}
                    output.flush();stream.fd.sync()
                    ledger.finish()
                }
                val fieldComparison=FileOutputStream(File(tmp,"installed-comparison.jsonl")).use{stream->
                    val output=BufferedOutputStream(stream,128*1024)
                    val digest=MessageDigest.getInstance("SHA-256");var extent=0L
                    val counts=comparison.finish{record->
                        check(signal);val raw=P.utf8(P.canonical(record)+"\n")
                        require(raw.size.toLong()<=budget-written-extent){"Insufficient private storage for retained conflict evidence"}
                        output.write(raw);digest.update(raw);extent+=raw.size
                    }
                    output.flush();stream.fd.sync()
                    counts.put("sourceSha256",evidence.getString("sha256")).put("sha256",P.hex(digest.digest())).put("bytes",extent)
                }
                JSONObject().put("schema","nexus-installed-evidence-capture/1").put("captureId",id)
                    .put("requestDigest",request(g)).put("namespace",g.namespace).put("baseline",g.baseline)
                    .put("capturedAt",System.currentTimeMillis()).put("evidence",evidence).put("fieldComparison",fieldComparison)
                    .put("sourceWrites",false).put("nativeInstalledEvidenceAdmitted",false).put("authorityTransferred",false)
            }
            FileOutputStream(File(tmp,"receipt.json")).use{out->out.write(P.utf8(P.canonical(receipt)));out.fd.sync()}
            check(signal);java.nio.file.Files.move(tmp.toPath(),directory(c,id).toPath())
            return receipt
        }finally{if(tmp.exists())tmp.deleteRecursively()}
    }
    fun latest(c:Context,g:NexusNativeMigration.Grant,signal:CancellationSignal):JSONObject?{
        for(dir in root(c).listFiles().orEmpty().filter{it.isDirectory&&P.uuid.matches(it.name)}.sortedByDescending{it.lastModified()}){
            check(signal)
            val file=File(dir,"receipt.json")
            val receipt=runCatching{require(file.length() in 1..4*1024*1024);JSONObject(file.readText())}.getOrNull()?:continue
            if(receipt.optString("captureId")!=dir.name||receipt.optString("requestDigest")!=request(g))continue
            checked(c,g,receipt,signal)
            return receipt
        }
        return null
    }
    /** Read actual retained discrepancy evidence, without deriving a winner.
     * Each page remains bound to the exact capture and comparison hashes. */
    fun fieldPage(c:Context,g:NexusNativeMigration.Grant,receipt:JSONObject,offset:Long,signal:CancellationSignal):JSONObject{
        val dir=checked(c,g,receipt,signal);val proof=receipt.getJSONObject("fieldComparison")
        val total=proof.getLong("discrepancies");require(offset in 0..total)
        val rows=JSONArray();var ordinal=0L
        File(dir,"installed-comparison.jsonl").bufferedReader(Charsets.UTF_8).use{reader->
            while(rows.length()<32){
                check(signal);val line=reader.readLine()?:break
                if(ordinal++<offset)continue
                require(line.length<=256*1024);rows.put(JSONObject(line))
            }
        }
        require(rows.length().toLong()==minOf(32L,total-offset)){"Retained comparison page incomplete"}
        return JSONObject().put("captureId",receipt.getString("captureId")).put("offset",offset).put("total",total).put("rows",rows)
    }
    /** Fresh exact source proof; no copy of current records and no source
     * mutation. A matching result is not a cross-database writer freeze. */
    @Synchronized fun revalidate(c:Context,g:NexusNativeMigration.Grant,receipt:JSONObject,signal:CancellationSignal):JSONObject{
        val dir=checked(c,g,receipt,signal)
        val ledger=Ledger()
        NexusLegacyKnowledgeSource.forEachOwnerAuditRecord(c,{check(signal)},ledger::accept)
        val current=ledger.finish()
        val result=compare(receipt.getJSONObject("evidence"),current)
            .put("schema","nexus-installed-evidence-revalidation/1").put("captureId",receipt.getString("captureId"))
            .put("requestDigest",request(g)).put("checkedAt",System.currentTimeMillis())
            .put("crossDatabaseAtomic",false).put("legacyWriterFrozen",false)
        val name="verification-"+UUID.randomUUID().toString()+".json"
        val target=File(dir,name);val temporary=File(dir,"."+name+".part")
        try{
            FileOutputStream(temporary).use{out->out.write(P.utf8(P.canonical(result)));out.fd.sync()}
            check(signal);java.nio.file.Files.move(temporary.toPath(),target.toPath())
        }finally{if(temporary.exists())temporary.delete()}
        return result
    }
}
