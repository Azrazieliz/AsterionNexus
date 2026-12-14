package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.system.Os
import android.system.StructStat
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.math.BigDecimal
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

/** Read-only evidence capture of two independent migration inputs. The
 * native runtime still controls every semantic reconciliation and cutover.
 * A completed capture is retained as a private immutable report directory;
 * interrupted captures never publish a success receipt. */
internal object NexusMigrationSourceAudit {
    private val P=NexusCorpusProtocol
    private const val MEMBER_LIMIT=16*1024*1024
    private const val EXPANDED_LIMIT=512L*1024*1024
    private fun root(c:Context)=File(c.filesDir,"asterion-migration-evidence")
    private fun request(g:NexusNativeMigration.Grant)=P.digest(JSONObject()
        .put("namespace",g.namespace).put("baseline",g.baseline).put("source",g.source).put("header",g.header))
    private fun check(signal:CancellationSignal){
        signal.throwIfCanceled()
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Migration evidence capture interrupted")
    }
    private fun stable(a:StructStat,b:StructStat):Boolean=
        a.st_dev==b.st_dev&&a.st_ino==b.st_ino&&a.st_size==b.st_size&&a.st_mode==b.st_mode&&a.st_mtime==b.st_mtime&&a.st_ctime==b.st_ctime&&
            (Build.VERSION.SDK_INT<27||a.st_mtim.tv_nsec==b.st_mtim.tv_nsec&&a.st_ctim.tv_nsec==b.st_ctim.tv_nsec)
    private fun fileDigest(file:File,signal:CancellationSignal):String{
        val md=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->
            val block=ByteArray(128*1024)
            while(true){check(signal);val n=input.read(block);if(n<0)break;require(n>0);md.update(block,0,n)}
        }
        return P.hex(md.digest())
    }
    private class Lines(file:File,private val signal:CancellationSignal,private val limit:Long):Closeable{
        private val stream=FileOutputStream(file)
        private val output=BufferedOutputStream(stream,128*1024)
        private val digest=MessageDigest.getInstance("SHA-256")
        var count=0L;private set
        var bytes=0L;private set
        private var closed=false
        fun append(value:JSONObject){
            check(signal)
            val raw=P.utf8(P.canonical(value)+"\n")
            require(raw.size<=limit-bytes){"Evidence output exceeds admitted local storage budget"}
            output.write(raw);digest.update(raw);bytes+=raw.size;count++
        }
        fun finish():JSONObject{
            output.flush();stream.fd.sync()
            return JSONObject().put("rows",count).put("bytes",bytes).put("sha256",P.hex(digest.digest()))
        }
        override fun close(){if(!closed){closed=true;output.close()}}
    }
    // A strict JSON tree only for the bounded owner-declared raw member.
    // Preserve duplicate-key rejection instead of org.json's overwrite.
    private fun parse(raw:ByteArray):Any{
        val decoder=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        val text=decoder.decode(java.nio.ByteBuffer.wrap(raw)).toString()
        var nodes=0
        return JsonReader(StringReader(text)).use{r->
            r.isLenient=false
            fun read(depth:Int):Any{
                require(depth<=128&&++nodes<=2_000_000){"Raw source JSON working extent exceeded"}
                return when(r.peek()){
                    JsonToken.BEGIN_OBJECT->JSONObject().apply{
                        r.beginObject()
                        while(r.hasNext()){val name=r.nextName();require(!has(name)){"Duplicate original JSON field"};put(name,read(depth+1))}
                        r.endObject()
                    }
                    JsonToken.BEGIN_ARRAY->JSONArray().apply{r.beginArray();while(r.hasNext())put(read(depth+1));r.endArray()}
                    JsonToken.STRING->r.nextString()
                    JsonToken.NUMBER->BigDecimal(r.nextString())
                    JsonToken.BOOLEAN->r.nextBoolean()
                    JsonToken.NULL->{r.nextNull();JSONObject.NULL}
                    else->error("Invalid original JSON token")
                }
            }
            val value=read(0);require(r.peek()==JsonToken.END_DOCUMENT){"Trailing original JSON content"};value
        }
    }
    private fun safe(name:String)=name.length in 1..1024&&!name.contains('\\')&&!name.contains('\u0000')&&
        name.split('/').none{it.isEmpty()||it=="."||it==".."}
    private fun archive(file:File,g:NexusNativeMigration.Grant,signal:CancellationSignal,comparison:NexusMigrationPopulationComparison,lines:Lines):JSONObject{
        val before=Os.stat(file.path)
        require(fileDigest(file,signal)==g.source.getString("archiveSha256")){"Selected archive SHA-256 differs from owner pin"}
        require(stable(before,Os.stat(file.path))){"Original archive changed while hashing"}
        val members=g.header.getJSONObject("legacyMembers")
        val expected=members.keys().asSequence().filter{members.getJSONObject(it).optString("container","original-zip")=="original-zip"}.toSet()
        require(expected.isNotEmpty())
        val seen=HashSet<String>();val retained=HashSet<String>()
        var expanded=0L;var population=0L;var count=0
        ZipInputStream(BufferedInputStream(file.inputStream(),128*1024)).use{zip->
            while(true){
                check(signal);val entry=zip.nextEntry?:break
                require(++count<=100_000){"Archive entry budget exceeded"}
                val name=entry.name.trimEnd('/')
                require(safe(name)&&seen.add(name)){"Ambiguous or unsafe archive entry"}
                val pin=if(!entry.isDirectory&&name in expected)members.getJSONObject(name)else null
                if(!entry.isDirectory&&name.endsWith(".json",true))require(pin!=null){"Original JSON member is not declared: "+name}
                val output=if(pin!=null)ByteArrayOutputStream()else null
                val expectedBytes=pin?.getLong("bytes")
                if(expectedBytes!=null)require(expectedBytes in 1..MEMBER_LIMIT.toLong()){"Raw member exceeds bounded comparison workspace"}
                val md=if(pin!=null)MessageDigest.getInstance("SHA-256")else null
                var extent=0L;val block=ByteArray(64*1024)
                while(true){
                    check(signal);val n=zip.read(block);if(n<0)break
                    require(n>0&&n<=EXPANDED_LIMIT-expanded){"Expanded ZIP exceeds bounded comparison workspace"}
                    expanded+=n;extent+=n
                    if(output!=null){
                        require(extent<=checkNotNull(expectedBytes)){"Original member extent changed"}
                        md!!.update(block,0,n);output.write(block,0,n)
                    }
                }
                if(pin!=null){
                    require(extent==expectedBytes&&P.hex(md!!.digest())==pin.getString("sha256")){"Original member differs from exact pin: "+name}
                    retained.add(name)
                    val records=if(pin.getString("role")=="supporting-evidence"){
                        require(!pin.has("populations"));0L
                    }else NexusMigrationPopulationComparison.enumerate(name,pin,parse(output!!.toByteArray())){id,pointer,role->
                        check(signal);comparison.archive(id,name,pointer,role)
                        lines.append(JSONObject().put("kind","identity").put("id",id).put("member",name).put("pointer",pointer).put("role",role))
                    }
                    population=Math.addExact(population,records)
                    lines.append(JSONObject().put("kind","member").put("name",name).put("bytes",extent).put("sha256",pin.getString("sha256")).put("populationRows",records))
                }
                zip.closeEntry()
            }
        }
        require(retained==expected){"Owner-pinned ZIP member missing"}
        require(stable(before,Os.stat(file.path))){"Original ZIP changed during comparison"}
        return JSONObject().put("archiveSha256",g.source.getString("archiveSha256")).put("zipEntries",count)
            .put("retainedMembers",retained.size).put("populationRows",population)
            .put("uninspectedCorrectionFiles",JSONArray(members.keys().asSequence().filter{it !in expected}.sorted().toList()))
            .put("nativeArchiveAdmission",false)
    }
    internal fun correctionNames(g:NexusNativeMigration.Grant):List<String>{
        val members=g.header.getJSONObject("legacyMembers")
        return members.keys().asSequence().filter{members.getJSONObject(it).optString("container")=="correction-file"}.sorted().toList()
    }
    /** Capture separate corrections exactly as supplied. A local file name
     * is generated from the declared identity, never from a provider path. */
    private fun corrections(c:Context,g:NexusNativeMigration.Grant,inputs:Map<String,Uri>,previous:JSONObject?,tmp:File,
                            signal:CancellationSignal,comparison:NexusMigrationPopulationComparison,lines:Lines,
                            budget:Long):JSONObject{
        val names=correctionNames(g)
        require(inputs.keys.all{it in names}){"Undeclared independent correction selection"}
        val members=g.header.getJSONObject("legacyMembers")
        val receipts=JSONArray();val missing=JSONArray()
        val prior=previous?.optJSONObject("corrections")?.optJSONArray("members")
        var total=0L;var population=0L
        for(name in names){
            check(signal)
            val pin=members.getJSONObject(name)
            val expected=pin.getLong("bytes")
            val digest=pin.getString("sha256")
            val old=prior?.let{a->(0 until a.length()).map{a.getJSONObject(it)}.singleOrNull{it.getString("member")==name}}
            val uri=inputs[name]
            if(uri==null&&old==null){missing.put(name);continue}
            require(expected in 1..MEMBER_LIMIT.toLong()&&expected<=budget-total){"Independent corrections exceed local comparison budget"}
            val localName="correction-"+P.digest(JSONObject().put("member",name))+".json"
            val output=File(tmp,localName)
            fun retain(source:File){
                val before=Os.stat(source.path)
                require(before.st_size==expected){"Correction extent differs from owner pin: "+name}
                val md=MessageDigest.getInstance("SHA-256")
                var copied=0L
                source.inputStream().use{input->
                    FileOutputStream(output).use{out->
                        val block=ByteArray(64*1024)
                        while(true){
                            check(signal);val n=input.read(block);if(n<0)break
                            require(n>0&&n<=expected-copied){"Correction extent changed: "+name}
                            md.update(block,0,n);out.write(block,0,n);copied+=n
                        }
                        out.fd.sync()
                    }
                }
                require(copied==expected&&P.hex(md.digest())==digest&&stable(before,Os.stat(source.path))){"Correction differs from exact pin: "+name}
            }
            if(uri!=null)NexusNativeMigration.pinned(c,uri,signal,expected){retain(it)}
            else{
                val captureId=checkNotNull(previous).getString("captureId")
                require(UUID.fromString(captureId).toString()==captureId&&old!!.getString("localName")==localName)
                retain(File(File(root(c),captureId),localName))
            }
            val records=if(pin.getString("role")=="supporting-evidence"){
                require(!pin.has("populations"));0L
            }else NexusMigrationPopulationComparison.enumerate(name,pin,parse(output.readBytes())){id,pointer,role->
                check(signal);comparison.archive(id,name,pointer,role,"correction-file")
                lines.append(JSONObject().put("kind","identity").put("id",id).put("member",name)
                    .put("pointer",pointer).put("role",role).put("container","correction-file"))
            }
            total=Math.addExact(total,expected);population=Math.addExact(population,records)
            val receipt=JSONObject().put("kind","member").put("member",name).put("container","correction-file")
                .put("role",pin.getString("role")).put("localName",localName).put("bytes",expected)
                .put("sha256",digest).put("populationRows",records)
            lines.append(receipt);receipts.put(receipt)
        }
        return JSONObject().put("members",receipts).put("missing",missing).put("bytes",total)
            .put("populationRows",population).put("complete",missing.length()==0)
    }
    private fun installed(c:Context,signal:CancellationSignal,comparison:NexusMigrationPopulationComparison,lines:Lines):JSONObject{
        val file=c.getDatabasePath("ailm_android.sqlite")
        require(file.isFile){"Installed Fusion database is absent"}
        val flags=(if(Build.VERSION.SDK_INT>=35)SQLiteDatabase.OPEN_READONLY else SQLiteDatabase.OPEN_READWRITE) or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        val tables=JSONArray()
        SQLiteDatabase.openDatabase(file.path,null,flags).use{fusion->
            if(Build.VERSION.SDK_INT>=35)fusion.beginTransactionReadOnly()else fusion.beginTransactionNonExclusive()
            try{
                NexusLegacyKnowledgeSource.forEachRecord(c,fusion,{check(signal)}){record->
                    check(signal);lines.append(record);comparison.installed(record)
                    if(record.optString("kind")=="table")tables.put(JSONObject().put("source",record.getString("source"))
                        .put("table",record.getString("table")).put("rowCount",record.getLong("rowCount")))
                }
                fusion.setTransactionSuccessful()
            }finally{fusion.endTransaction()}
        }
        return JSONObject().put("tables",tables).put("crossDatabaseAtomic",false).put("sourceWrites",false)
    }
    @Synchronized fun capture(c:Context,g:NexusNativeMigration.Grant,uri:Uri,signal:CancellationSignal,
                              correctionInputs:Map<String,Uri> = emptyMap()):JSONObject{
        val dir=root(c);check(dir.isDirectory||dir.mkdirs())
        val budget=dir.usableSpace/3
        require(budget>=8L*1024*1024){"Insufficient private storage for independent source evidence"}
        val id=UUID.randomUUID().toString()
        val tmp=File(dir,"."+id+".part");check(tmp.mkdir())
        val dest=File(dir,id)
        try{
            val receipt=NexusMigrationJoin(tmp,budget,{check(signal)}).use{join->
                val comparison=NexusMigrationPopulationComparison(join)
                val archiveFile=File(tmp,"archive-population.jsonl")
                val previous=latest(c,g,signal)
                val (archiveReceipt,correctionReceipt)=Lines(archiveFile,signal,budget/4).use{lines->
                    val result=NexusNativeMigration.pinned(c,uri,signal,g.maximumArchiveBytes){archive(it,g,signal,comparison,lines)}
                    val corrections=corrections(c,g,correctionInputs,previous,tmp,signal,comparison,lines,budget/8)
                    result.put("file",lines.finish()) to corrections
                }
                val installedReceipt=Lines(File(tmp,"installed-records.jsonl"),signal,budget/2).use{lines->
                    installed(c,signal,comparison,lines).put("file",lines.finish())
                }
                val identities=Lines(File(tmp,"identity-comparison.jsonl"),signal,budget/8).use{lines->
                    comparison.compare(lines::append).put("file",lines.finish())
                }
                check(signal)
                JSONObject().put("schema","nexus-independent-migration-evidence/2").put("captureId",id)
                    .put("requestDigest",request(g)).put("source",g.source).put("namespace",g.namespace).put("baseline",g.baseline)
                    .put("capturedAt",System.currentTimeMillis()).put("archive",archiveReceipt).put("installed",installedReceipt)
                    .put("archivePopulationRows",archiveReceipt.getLong("populationRows"))
                    .put("installedRecords",installedReceipt.getJSONObject("file").getLong("rows"))
                    .put("corrections",correctionReceipt).put("correctionPopulationRows",correctionReceipt.getLong("populationRows"))
                    .put("identityComparison",identities).put("uninspectedCorrectionFiles",correctionReceipt.getJSONArray("missing"))
                    .put("declaredCanonicalSourceCaptureComplete",correctionReceipt.getBoolean("complete"))
                    .put("completeSourceCapture",false).put("semanticReconciliationComplete",false)
                    .put("activationAuthorized",false).put("authorityTransferred",false)
                    .put("scope","exact selected ZIP populations, admitted correction files and installed canonical-table rows; image-scoped ratings/observations and native semantic reconciliation remain separate")
            }
            FileOutputStream(File(tmp,"receipt.json")).use{out->out.write(P.utf8(P.canonical(receipt)));out.fd.sync()}
            check(signal)
            java.nio.file.Files.move(tmp.toPath(),dest.toPath())
            return receipt
        }finally{if(tmp.exists())tmp.deleteRecursively()}
    }
    /** Reopen a retained receipt only as historical evidence. Verify all
     * files' exact size and hash before displaying; never infer currentness. */
    fun latest(c:Context,g:NexusNativeMigration.Grant,signal:CancellationSignal=CancellationSignal()):JSONObject?{
        val dir=root(c);val digest=request(g)
        for(candidate in dir.listFiles().orEmpty().filter{it.isDirectory&&runCatching{UUID.fromString(it.name)}.isSuccess}.sortedByDescending{it.lastModified()}){
            val receipt=runCatching{val f=File(candidate,"receipt.json");require(f.length() in 1..4*1024*1024);JSONObject(f.readText())}.getOrNull()?:continue
            if(receipt.optString("requestDigest")!=digest||receipt.optString("captureId")!=candidate.name)continue
            val files=listOf("archive-population.jsonl" to receipt.getJSONObject("archive").getJSONObject("file"),
                "installed-records.jsonl" to receipt.getJSONObject("installed").getJSONObject("file"),
                "identity-comparison.jsonl" to receipt.getJSONObject("identityComparison").getJSONObject("file"))
            if(!files.all{(name,expected)->val f=File(candidate,name);f.isFile&&f.length()==expected.getLong("bytes")&&fileDigest(f,signal)==expected.getString("sha256")})continue
            val corrections=receipt.optJSONObject("corrections")
            if(corrections!=null){
                val selected=corrections.getJSONArray("members")
                val declared=g.header.getJSONObject("legacyMembers")
                val names=correctionNames(g).toSet();val seen=HashSet<String>()
                var valid=true
                for(i in 0 until selected.length()){
                    check(signal)
                    val record=selected.getJSONObject(i);val member=record.getString("member")
                    if(member !in names||!seen.add(member)){valid=false;break}
                    val expected=declared.getJSONObject(member)
                    val localName="correction-"+P.digest(JSONObject().put("member",member))+".json"
                    val f=File(candidate,localName)
                    if(record.getString("localName")!=localName||record.getLong("bytes")!=expected.getLong("bytes")||
                        record.getString("sha256")!=expected.getString("sha256")||!f.isFile||
                        f.length()!=expected.getLong("bytes")||fileDigest(f,signal)!=expected.getString("sha256")){valid=false;break}
                }
                if(!valid)continue
                val missing=corrections.getJSONArray("missing")
                if((0 until missing.length()).map{missing.getString(it)}.toSet()!=names-seen)continue
            }else{
                // Version 1 receipts did not capture corrections or image
                // observations. Preserve them as historical partial evidence.
                receipt.put("completeSourceCapture",false).put("declaredCanonicalSourceCaptureComplete",false)
            }
            return receipt
        }
        return null
    }
}
