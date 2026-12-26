package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Exact per-phrase evidence is a retained, indexed journal, not one
 * enormous JSON receipt. The existing canonical chain commits its order;
 * the signed publication additionally pins the streaming digest index. */
internal object NexusVoiceTimeline {
    private val p=NexusCorpusProtocol
    const val SCHEMA="nexus.voice-timeline/1"
    private const val INDEX="timeline.sha256"
    private fun directory(c:Context,work:String):File{
        require(p.sha.matches(work))
        return File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/$work").also{
            require(it.canonicalFile==it&&it.isDirectory)
        }
    }
    private fun page(dir:File,i:Int)=AtomicFile(File(dir,"$i.json").also{
        require(i>=0&&it.canonicalFile==it)
    })
    fun read(dir:File,i:Int):JSONObject=page(dir,i).openRead().use{
        require(NexusJournalWire.admitLocal(it.channel.size()))
        JSONObject(it.readBytes().toString(Charsets.UTF_8))
    }
    fun write(dir:File,i:Int,row:JSONObject,check:()->Unit):Long{
        val target=page(dir,i)
        val raw=p.utf8(row.toString())
        require(NexusJournalWire.admitLocal(raw.size.toLong()))
        check()
        if(target.baseFile.exists()||File(target.baseFile.path+".bak").exists()){
            require(p.same(read(dir,i),row)){"Retained Voice phrase evidence differs"}
            return 0L
        }
        require(NexusPhoneBudget.spendable(dir)>=raw.size.toLong()){"Free space to retain this phrase"}
        val out=target.startWrite()
        try{out.write(raw);out.fd.sync();check();target.finishWrite(out)}
        catch(e:Throwable){target.failWrite(out);throw e}
        return raw.size.toLong()
    }
    fun existingPageBytes(dir:File,count:Int,check:()->Unit):Long{
        var bytes=0L
        for(i in 0 until count){
            check();val file=page(dir,i).baseFile
            if(file.isFile)bytes=Math.addExact(bytes,file.length())
        }
        return bytes
    }
    /** Sealing streams one phrase at a time; it never duplicates the whole
     * timeline in RAM. The final index is immutable once published. */
    fun seal(dir:File,work:String,count:Int,chain:String,check:()->Unit):JSONObject{
        require(dir.canonicalFile==dir&&dir.name==work&&p.sha.matches(work)&&p.sha.matches(chain)&&count>0)
        val index=AtomicFile(File(dir,INDEX).also{require(it.canonicalFile==it)})
        val extent=Math.multiplyExact(count.toLong(),32L)
        require(NexusPhoneBudget.spendable(dir)>=extent){"Free space for the actual phrase index"}
        val out=index.startWrite()
        val hash=MessageDigest.getInstance("SHA-256")
        var previous=work
        var recordsBytes=0L
        try{
            for(i in 0 until count){
                check();val row=read(dir,i)
                recordsBytes=Math.addExact(recordsBytes,page(dir,i).baseFile.length())
                require(row.getString("previous")==previous)
                val digest=p.digest(row)
                val bytes=digest.chunked(2).map{it.toInt(16).toByte()}.toByteArray()
                out.write(bytes);hash.update(bytes);previous=digest
            }
            require(previous==chain)
            out.fd.sync();check();index.finishWrite(out)
        }catch(e:Throwable){index.failWrite(out);throw e}
        return JSONObject().put("schema",SCHEMA).put("work",work).put("count",count)
            .put("chain",chain).put("indexSha256",p.hex(hash.digest())).put("indexBytes",extent)
            .put("recordsBytes",recordsBytes)
    }
    fun count(record:JSONObject):Int{
        val timeline=record.optJSONObject("phraseTimeline")
        if(timeline==null)return record.getJSONArray("phrases").length().also{require(it>0)}
        require(!record.has("phrases")&&timeline.keys().asSequence().toSet()==setOf("schema","work","count","chain","indexSha256","indexBytes","recordsBytes")&&
            timeline.getString("schema")==SCHEMA&&
            timeline.getString("work")==record.getString("audioWork")&&timeline.getString("chain")==record.getString("chain")&&
            p.sha.matches(timeline.getString("indexSha256")))
        val count=p.integer(timeline,"count",1L,Int.MAX_VALUE.toLong()).toInt()
        require(count>0&&timeline.getLong("indexBytes")==Math.multiplyExact(count.toLong(),32L)&&timeline.getLong("recordsBytes")>=count.toLong())
        return count
    }
    fun retainedBytes(record:JSONObject):Long=record.optJSONObject("phraseTimeline")?.let{
        count(record);Math.addExact(it.getLong("recordsBytes"),it.getLong("indexBytes"))
    }?:p.utf8(record.getJSONArray("phrases").toString()).size.toLong()

    internal class Reader(private val legacy:org.json.JSONArray?,private val dir:File?,val size:Int,
                          private val modified:Long=0L){
        fun row(i:Int):JSONObject{
            require(i in 0 until size)
            if(legacy!=null)return legacy.getJSONObject(i)
            val root=checkNotNull(dir)
            val entry=ByteArray(32)
            val file=File(root,INDEX)
            require(file.canonicalFile==file&&file.lastModified()==modified&&file.length()==32L*size)
            RandomAccessFile(file,"r").use{index->
                index.seek(Math.multiplyExact(i.toLong(),32L));index.readFully(entry)
            }
            val row=read(root,i)
            require(p.digest(row)==p.hex(entry)){"The retained Voice phrase changed"}
            return row
        }
    }
    fun open(c:Context,record:JSONObject,check:()->Unit={}):Reader{
        val count=count(record)
        val timeline=record.optJSONObject("phraseTimeline")?:return Reader(record.getJSONArray("phrases"),null,count)
        return openDirectory(directory(c,timeline.getString("work")),record,check)
    }
    internal fun openDirectory(dir:File,record:JSONObject,check:()->Unit={}):Reader{
        val count=count(record);val timeline=record.getJSONObject("phraseTimeline")
        require(dir.canonicalFile==dir&&dir.isDirectory&&dir.name==timeline.getString("work"))
        val index=File(dir,INDEX)
        val modified=index.lastModified()
        require(index.canonicalFile==index&&NexusOriginalStore.matches(index,timeline.getLong("indexBytes"),timeline.getString("indexSha256")){check()})
        check();require(index.lastModified()==modified)
        return Reader(null,dir,count,modified)
    }
}
