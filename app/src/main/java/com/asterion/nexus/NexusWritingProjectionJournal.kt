package com.asterion.nexus

import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest
import java.util.zip.ZipEntry

/** Temporary *derived text* only. A signed constant-size frontier commits
 * every complete spine member to a contiguous byte range and ordered proof
 * chain. A stopped or killed parser cannot publish its incomplete chapter.
 * Existing completed Writing projections are handled by their old receipt. */
internal class NexusWritingProjectionJournal(
    private val folder:File,private val source:String,private val extent:Long,
    private val chapters:Int,private val signal:CancellationSignal
):Closeable{
    private val p=NexusCorpusProtocol
    val file=File(folder,"ordered.txt")
    private val proofs=File(folder,"spine-proofs.part")
    private val checkpoint=AtomicFile(File(folder,"spine-progress.json"))
    private val openChapter=AtomicFile(File(folder,"open-chapter-progress.json"))
    private val digest=MessageDigest.getInstance("SHA-256")
    private val data=RandomAccessFile(file,"rw")
    private val ledger=try{RandomAccessFile(proofs,"rw")}catch(e:Throwable){data.close();throw e}
    private var chain=p.digest("nexus-writing-spine/2:"+source+":"+extent+":"+chapters)
    var next=0;private set
    var bytes=0L;private set
    var proseOnly=true;private set
    private var proofBytes=0L
    private var validated=false
    private data class Partial(val row:JSONObject,val state:NexusHtmlTextStream.State,val count:Long,val separator:Int,val carry:String)
    private var partial:Partial?=null
    private var partialDigest:MessageDigest?=null
    private fun state(value:JSONObject)=NexusHtmlTextStream.State(value.getLong("position"),
        value.getBoolean("hasText"),value.getBoolean("space"),value.getBoolean("head"),
        value.getInt("breaks"),value.getInt("pre"),value.getInt("templates"),value.getInt("svg"))
    private fun state(value:NexusHtmlTextStream.State)=JSONObject().put("position",value.position)
        .put("hasText",value.hasText).put("space",value.space).put("head",value.head)
        .put("breaks",value.breaks).put("pre",value.pre).put("templates",value.templates).put("svg",value.svg)
    private fun active()=signal.throwIfCanceled()
    init{
        try{
            val old=NexusPhoneReview.load(checkpoint)
            if(old!=null){
                require(old.getString("schema")=="nexus.writing-spine-progress/2"&&old.getString("source")==source&&
                    old.getLong("extent")==extent&&old.getInt("chapters")==chapters)
                next=old.getInt("next");bytes=old.getLong("bytes");proofBytes=old.getLong("proofBytes")
                // Historical interrupted projections keep their exact parser
                // semantics. Never mix two observation policies in one source.
                proseOnly=old.optBoolean("proseOnly",false)
                require(next in 0..chapters&&bytes>=0&&proofBytes>=0&&data.length()>=bytes&&ledger.length()>=proofBytes)
                // Only a signed safe parser boundary may extend the
                // completed chapter frontier. A later incomplete tail is
                // never exposed, and an old chapter checkpoint cannot
                // override a newly committed chapter.
                val opened=NexusPhoneReview.load(openChapter)
                if(opened!=null){
                    require(opened.getString("schema")=="nexus.writing-open-chapter/1"&&opened.getString("source")==source&&
                        opened.getLong("extent")==extent&&opened.getInt("chapters")==chapters&&opened.getInt("chapter")<=next)
                    if(opened.getInt("chapter")==next){
                        require(next<chapters&&opened.getLong("start")==bytes&&opened.getString("priorChain")==old.getString("chain")&&
                            opened.getBoolean("proseOnly")==proseOnly)
                        val count=opened.getLong("textBytes");val gap=opened.getInt("separator")
                        require(count>=0&&gap==(if(bytes>0&&count>0)2 else 0)&&p.sha.matches(opened.getString("literalSha256")))
                        val carry=opened.getInt("carry")
                        require(carry==-1||carry in 0xd800..0xdbff)
                        val end=Math.addExact(bytes,Math.addExact(gap.toLong(),count))
                        require(data.length()>=end)
                        partial=Partial(opened,state(opened.getJSONObject("parser")),count,gap,if(carry<0)"" else carry.toChar().toString())
                        data.setLength(end)
                    }else{openChapter.delete();data.setLength(bytes)}
                }else data.setLength(bytes)
                ledger.setLength(proofBytes)
            }else{
                require(NexusPhoneReview.load(openChapter)==null){"Open Writing chapter has no completed frontier."}
                data.setLength(0);ledger.setLength(0);data.fd.sync();ledger.fd.sync()
                retain()
            }
        }catch(e:Throwable){try{ledger.close()}finally{data.close()};throw e}
    }
    private fun retain(){
        NexusPhoneReview.save(checkpoint,JSONObject().put("schema","nexus.writing-spine-progress/2")
            .put("source",source).put("extent",extent).put("chapters",chapters)
            .put("next",next).put("bytes",bytes).put("proofBytes",proofBytes).put("chain",chain).put("proseOnly",proseOnly))
    }
    private fun hash(value:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(value))
    private fun link(row:ByteArray){chain=p.digest(chain+":"+hash(row))}
    private fun exact(entry:ZipEntry,name:String,row:JSONObject){
        require(entry.name==name&&row.getString("member")==name&&row.getLong("rawBytes")==entry.size&&
            row.getLong("rawCrc")==entry.crc&&p.sha.matches(row.getString("memberSha256")))
    }
    /** Verify the prior signed chain once, on reopening. No repeated decode
     * of completed source chapters. Only local derived bytes are rehashed. */
    fun verify(member:(Int)->Pair<String,ZipEntry>){
        check(!validated);active()
        var cursor=0L
        ledger.seek(0);data.seek(0)
        val block=ByteArray(65536)
        for(index in 0 until next){
            active();require(ledger.filePointer<=proofBytes-4)
            val n=ledger.readInt()
            val rt=Runtime.getRuntime();val room=(rt.maxMemory()-(rt.totalMemory()-rt.freeMemory()))/8
            require(n>0&&n.toLong()<=proofBytes-ledger.filePointer&&n.toLong()<=room)
            val raw=ByteArray(n);ledger.readFully(raw);link(raw)
            val row=JSONObject(String(raw,Charsets.UTF_8));require(row.getInt("chapter")==index)
            val (name,entry)=member(index);exact(entry,name,row)
            val count=row.getLong("textBytes");val start=row.getLong("start")
            val separator=row.getInt("separator")
            require(count>=0&&start==cursor&&separator==(if(cursor>0L&&count>0L)2 else 0))
            require(count<=bytes-cursor-separator)
            if(separator>0){val a=data.readByte();val b=data.readByte();require(a==10.toByte()&&b==10.toByte());digest.update(a);digest.update(b);cursor+=2}
            val literal=MessageDigest.getInstance("SHA-256");var remaining=count
            while(remaining>0){active();val step=minOf(block.size.toLong(),remaining).toInt();data.readFully(block,0,step)
                literal.update(block,0,step);digest.update(block,0,step);remaining-=step;cursor+=step}
            require(p.hex(literal.digest())==row.getString("literalSha256"))
        }
        val authorized=NexusPhoneReview.load(checkpoint)?:error("Writing spine progress unavailable")
        require(cursor==bytes&&data.filePointer==bytes&&ledger.filePointer==proofBytes&&authorized.getString("chain")==chain){
            "Previously retained Writing chapter proof differs"
        }
        partial?.let{saved->
            val (name,entry)=member(next)
            val row=saved.row
            require(row.getString("member")==name&&entry.name==name&&row.getLong("rawBytes")==entry.size&&
                row.getLong("rawCrc")==entry.crc)
            if(saved.separator>0){
                val a=data.readByte();val b=data.readByte();require(a==10.toByte()&&b==10.toByte())
                digest.update(a);digest.update(b)
            }
            val literal=MessageDigest.getInstance("SHA-256")
            var remaining=saved.count
            while(remaining>0){
                active();val step=minOf(block.size.toLong(),remaining).toInt();data.readFully(block,0,step)
                literal.update(block,0,step);digest.update(block,0,step);remaining-=step
            }
            require(literalSnapshot(literal,bytes+saved.separator,saved.count)==row.getString("literalSha256")&&
                data.filePointer==data.length()){"The retained partial Writing chapter text differs."}
            partialDigest=literal
        }
        validated=true
    }
    private fun literalSnapshot(literal:MessageDigest,start:Long,count:Long):String{
        // Android's usual SHA-256 provider supports a constant-space
        // snapshot. If a provider does not, authenticate the bounded local
        // derived range without destroying the live digest or source state.
        val clone=runCatching{literal.clone() as MessageDigest}.getOrNull()
        if(clone!=null)return p.hex(clone.digest())
        val hash=MessageDigest.getInstance("SHA-256");val block=ByteArray(65536)
        RandomAccessFile(file,"r").use{source->
            source.seek(start);var remaining=count
            while(remaining>0){active();val n=minOf(block.size.toLong(),remaining).toInt();source.readFully(block,0,n);hash.update(block,0,n);remaining-=n}
        }
        return p.hex(hash.digest())
    }
    fun append(index:Int,entry:ZipEntry,name:String,collector:NexusLatinLanguageLearning.Collector?,
               project:(NexusHtmlTextStream.TextSink,NexusHtmlTextStream.State?,NexusHtmlTextStream.BoundarySink)->String){
        check(validated&&index==next);active()
        require(entry.name==name&&entry.size>=0&&entry.crc in 0..0xffffffffL)
        val start=bytes;val saved=partial
        var count=saved?.count?:0L;var separator=saved?.separator?:0
        val literal=partialDigest?:MessageDigest.getInstance("SHA-256")
        var carry=saved?.carry.orEmpty()
        fun emit(text:String){
            active();if(text.isEmpty())return
            val complete=carry+text;val cut=if(complete.lastOrNull()?.isHighSurrogate()==true)complete.length-1 else complete.length
            val actual=complete.substring(0,cut);carry=complete.substring(cut)
            if(actual.isEmpty())return
            val raw=p.utf8(actual);require(raw.toString(Charsets.UTF_8)==actual){"Incomplete Unicode scalar in Writing chapter"}
            require(raw.size.toLong()+2<=NexusPhoneBudget.spendable(folder)){"Free temporary storage for the Writing projection"}
            if(count==0L&&start>0){separator=2;val gap=p.utf8("\n\n");data.write(gap);digest.update(gap);collector?.consume("\n\n",::active)}
            data.write(raw);digest.update(raw);literal.update(raw);count=Math.addExact(count,raw.size.toLong())
            collector?.consume(actual,::active)
        }
        fun retainOpen(parser:NexusHtmlTextStream.State){
            active()
            require(data.filePointer==Math.addExact(start,Math.addExact(separator.toLong(),count)))
            require(carry.isEmpty()||carry.length==1&&carry[0].isHighSurrogate())
            data.fd.sync()
            val row=JSONObject().put("schema","nexus.writing-open-chapter/1").put("source",source).put("extent",extent)
                .put("chapters",chapters).put("chapter",index).put("member",name).put("rawBytes",entry.size).put("rawCrc",entry.crc)
                .put("start",start).put("priorChain",chain).put("textBytes",count).put("separator",separator)
                .put("literalSha256",literalSnapshot(literal,start+separator,count))
                .put("carry",if(carry.isEmpty())-1 else carry[0].code).put("parser",state(parser)).put("proseOnly",proseOnly)
            active();NexusPhoneReview.save(openChapter,row)
        }
        val memberHash=project(NexusHtmlTextStream.TextSink { text->emit(text) },saved?.state,
            NexusHtmlTextStream.BoundarySink { parser->retainOpen(parser) })
        require(carry.isEmpty()&&p.sha.matches(memberHash));active()
        val row=JSONObject().put("chapter",index).put("member",name).put("rawBytes",entry.size).put("rawCrc",entry.crc)
            .put("memberSha256",memberHash).put("start",start).put("separator",separator).put("textBytes",count)
            .put("literalSha256",p.hex(literal.digest()))
        val encoded=p.utf8(row.toString())
        require(encoded.size.toLong()+4<=NexusPhoneBudget.spendable(folder)){"Free temporary storage for chapter proofs"}
        bytes=Math.addExact(start,Math.addExact(separator.toLong(),count))
        require(data.filePointer==bytes);data.fd.sync()
        ledger.writeInt(encoded.size);ledger.write(encoded);ledger.fd.sync();proofBytes=ledger.filePointer
        link(encoded);next++;retain()
        partial=null;partialDigest=null;openChapter.delete()
    }
    fun complete():JSONObject{
        check(validated&&next==chapters&&bytes>1&&data.length()==bytes&&ledger.length()==proofBytes)
        return JSONObject().put("schema","nexus.writing-spine/2").put("chapters",chapters)
            .put("proofBytes",proofBytes).put("orderedProofSha256",chain).put("bytes",bytes).put("sha256",p.hex(digest.digest())).put("proseOnly",proseOnly)
    }
    override fun close(){try{ledger.close()}finally{data.close()}}
}
