package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Role-bound sections from a real E07 document. These are owner-chosen
 * literary material, not remote instructions or signed factual knowledge. */
internal data class E04Writing(
    val result:String,val file:String,val bytes:Long,val sha:String,val namespace:String,val revision:String,
    val producer:String,val plan:String,val count:Int,val section:Int,val passages:List<Passage>
){
    data class Passage(val section:Int,val offset:Long,val bytes:Long,val sha:String,val complete:Boolean){
        init{require(section>0&&offset>=0&&bytes>0&&NexusCorpusProtocol.sha.matches(sha))}
        fun json()=JSONObject().put("section",section).put("offset",offset).put("bytes",bytes)
            .put("sha256",sha).put("complete",complete)
        companion object{
            fun read(row:JSONObject)=Passage(row.getInt("section"),row.getLong("offset"),row.getLong("bytes"),
                row.getString("sha256"),row.getBoolean("complete"))
        }
    }
    init{
        val p=NexusCorpusProtocol
        require(p.uuid.matches(result)&&p.uuid.matches(namespace)&&file.matches(Regex("output-[0-9]+[.]txt")))
        require(bytes>0&&listOf(sha,producer,revision,plan).all{p.sha.matches(it)})
        require(section in 1..count&&passages.map{it.section}==ordinals(section))
        require(passages.first().offset==0L)
        var previous:Passage?=null
        for(item in passages){
            val end=Math.addExact(item.offset,item.bytes)
            require(end<=bytes&&(item.section!=count||end==bytes))
            previous?.let{before->
                val next=Math.addExact(Math.addExact(before.offset,before.bytes),2L)
                require(if(item.section==before.section+1)item.offset==next else item.offset>next)
            }
            previous=item
        }
    }
    fun json(publicView:Boolean=false)=JSONObject().put("schema","nexus.e04-writing/1").put("profile","E07")
        .put("sha256",sha).put("bytes",bytes).put("namespace",namespace).put("revision",revision).put("producer",producer)
        .put("plan",plan).put("count",count).put("section",section).put("passages",JSONArray(passages.map{it.json()}))
        .apply{if(!publicView){put("result",result);put("file",file)}}
    companion object{
        private fun ordinals(n:Int)=listOf(1,n-1,n).filter{it>=1}.distinct()
        fun read(row:JSONObject):E04Writing{
            require(row.get("schema")=="nexus.e04-writing/1"&&row.get("profile")=="E07")
            val passages=row.getJSONArray("passages")
            return E04Writing(row.getString("result"),row.getString("file"),row.getLong("bytes"),row.getString("sha256"),
                row.getString("namespace"),row.getString("revision"),row.getString("producer"),row.getString("plan"),
                row.getInt("count"),row.getInt("section"),List(passages.length()){Passage.read(passages.getJSONObject(it))})
        }
        fun select(item:NexusIntegratedResults.Saved,index:JSONObject,section:Int):E04Writing{
            require(item.profile=="E07"&&item.mime=="text/plain"&&index.get("source")==item.sha)
            val list=index.getJSONArray("sections")
            require(section in 1..list.length())
            return E04Writing(item.id,item.file,item.bytes,item.sha,item.namespace,item.revision,item.producer,
                index.getString("plan"),list.length(),section,ordinals(section).map{Passage.read(list.getJSONObject(it-1))})
        }
    }
}

internal object NexusAnimationWriting{
    private val p=NexusCorpusProtocol
    private val files=NexusIntegratedResults
    /** Calculate byte positions using the actual E07 serializer, including
     * the corrected section rather than the superseded initial text. */
    internal fun index(native:JSONObject,saved:NexusIntegratedResults.Saved):JSONObject{
        require(saved.profile=="E07"&&saved.mime=="text/plain"&&native.get("schema")==NexusWritingSequence.SCHEMA)
        require(native.get("revision")==saved.revision&&native.get("executable")==saved.producer&&
            native.get("literalSha256")==saved.sha&&native.getString("project")==saved.project.orEmpty()&&
            native.get("qualityAccepted")==false&&native.get("canonicalWrite")==false)
        val plan=native.getString("plan").also{require(p.sha.matches(it))}
        val rows=native.getJSONArray("sections")
        val correction=if(native.has("revisedSection"))native.getInt("revisedSection")else null
        require(rows.length()>0&&(correction==null||correction in 1..rows.length()))
        require((correction!=null)==native.has("revisionResult"))
        val index=JSONArray()
        var offset=0L
        for(i in 0 until rows.length()){
            val row=if(i+1==correction)native.getJSONObject("revisionResult")else rows.getJSONObject(i)
            require(row.get("schema")=="asterion.writing-section/1"&&row.get("revision")==saved.revision&&
                row.get("namespace")==saved.namespace&&row.get("owner")==saved.producer&&
                row.get("qualityAccepted")==false&&row.get("canonicalWrite")==false)
            if(i>0)offset=Math.addExact(offset,2L)
            val section=E04Writing.Passage(i+1,offset,row.getLong("bytes"),row.getString("literalSha256"),row.getBoolean("complete"))
            index.put(section.json())
            offset=Math.addExact(offset,section.bytes)
        }
        require(offset==saved.bytes)
        return JSONObject().put("plan",plan).put("source",saved.sha).put("sections",index)
    }
    class Book(val saved:NexusIntegratedResults.Saved,private val file:File,private val index:JSONObject){
        private val stamp=file.lastModified()
        val count=index.getJSONArray("sections").length()
        fun select(section:Int)=E04Writing.select(saved,index,section)
        fun check(){require(file.canonicalFile==file&&file.isFile&&file.length()==saved.bytes&&file.lastModified()==stamp)}
        fun read(beat:E04Writing,signal:CancellationSignal):JSONObject{
            require(beat==select(beat.section)){"The Writing revision or selected section changed"}
            signal.throwIfCanceled();check()
            val runtime=Runtime.getRuntime()
            val free=runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())
            val total=beat.passages.fold(0L){n,part->Math.addExact(n,part.bytes)}
            require(total in 1..minOf(free/64,Int.MAX_VALUE.toLong()/16)){
                "These passages exceed current working memory. Select a shorter Writing section."
            }
            val request=beat.json(publicView=true)
            val parts=request.getJSONArray("passages")
            RandomAccessFile(file,"r").use{source->
                for((i,part) in beat.passages.withIndex()){
                    source.seek(part.offset)
                    val bytes=ByteArray(Math.toIntExact(part.bytes))
                    var offset=0
                    while(offset<bytes.size){
                        signal.throwIfCanceled()
                        val n=minOf(bytes.size-offset,65536)
                        source.readFully(bytes,offset,n)
                        offset+=n
                    }
                    val value=String(bytes,Charsets.UTF_8)
                    require(value.isNotBlank()&&p.utf8(value).contentEquals(bytes)&&p.digest(value)==part.sha){
                        "Writing passage differs from the approved document"
                    }
                    parts.getJSONObject(i).put("text",value)
                }
            }
            check()
            return request
        }
    }
    fun book(c:Context,item:NexusIntegratedResults.Saved,project:String,signal:CancellationSignal):Book{
        val (saved,file)=files.resolve(c,files.uri(c,item))
        require(saved.profile=="E07"&&saved.mime=="text/plain"&&saved.project==project&&item.bytes==saved.bytes&&item.sha==saved.sha)
        val receipt=File(file.parentFile,"receipt.json")
        require(receipt.isFile&&receipt.canonicalFile==receipt&&receipt.length() in 1..minOf(8L shl 20,Runtime.getRuntime().maxMemory()/48))
        val native=JSONObject(receipt.readText()).getJSONObject("nativeResult")
        val opened=Book(saved,file,index(native,saved))
        files.verify(file,saved,signal)
        opened.check()
        return opened
    }
    /** Only one open book and at most three section literals per scene.
     * Reusing the same script does not re-hash a whole novel per cut. */
    class Selection(val c:Context,val project:String,val signal:CancellationSignal){
        private var cached:Book?=null
        fun resolve(beat:E04Writing):JSONObject{
            val pin=NexusIntegratedResults.Saved(beat.result,"E07","","text/plain",beat.file,beat.bytes,beat.sha,0L)
            val active=cached?.takeIf{it.saved.id==pin.id&&it.saved.file==pin.file}
                ?:book(c,pin,project,signal).also{cached=it}
            return active.read(beat,signal)
        }
    }

    /** Reconstruct the exported subset positively. A receipt need not and
     * must not carry the local document name or private text. */
    fun publish(beat:E04Writing,row:JSONObject):JSONObject{
        val public=beat.json(publicView=true)
        val digest=row.getString("contextDigest")
        val count=row.getInt("windows")
        val spans=row.getLong("textWindows")
        require(p.sha.matches(digest)&&count>0&&spans>=count.toLong()*(beat.passages.size+1))
        public.put("contextDigest",digest).put("windows",count).put("textWindows",spans).put("qualityAccepted",false)
        require(p.same(public,row))
        return public
    }
    /** The only retained extra evidence is an ordered commitment to the
     * observed native projection, never a copy of the literal or tensors. */
    class Evidence(private val beat:E04Writing){
        private val digest=MessageDigest.getInstance("SHA-256")
        private var windows=0
        private var textWindows=0L
        fun observe(row:JSONObject){
            require(row.get("schema")=="asterion.e04-writing-projection/1"&&row.get("source")==beat.sha&&
                row.getInt("section")==beat.section&&row.getInt("sectionsUsed")==beat.passages.size&&row.get("qualityAccepted")==false)
            val bands=row.getJSONArray("orderedBands")
            require(bands.length()==beat.passages.size+1&&(0 until bands.length()).all{bands.getInt(it)>0})
            val n=row.getLong("textWindows");require(n>=bands.length().toLong())
            val key=row.getString("contextSha256");require(p.sha.matches(key))
            digest.update(p.utf8(key));windows=Math.addExact(windows,1);textWindows=Math.addExact(textWindows,n)
        }
        fun result():JSONObject{
            require(windows>0)
            return beat.json(publicView=true).put("contextDigest",p.hex(digest.digest()))
                .put("windows",windows).put("textWindows",textWindows).put("qualityAccepted",false)
        }
    }
}
