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
    private val digest=MessageDigest.getInstance("SHA-256")
    private val data=RandomAccessFile(file,"rw")
    private val ledger=try{RandomAccessFile(proofs,"rw")}catch(e:Throwable){data.close();throw e}
    private var chain=p.digest("nexus-writing-spine/2:"+source+":"+extent+":"+chapters)
    var next=0;private set
    var bytes=0L;private set
    var proseOnly=true;private set
    private var proofBytes=0L
    private var validated=false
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
                // A crash after append, before the signed frontier, leaves
                // an uncommitted tail. It never changes a completed prefix.
                data.setLength(bytes);ledger.setLength(proofBytes)
            }else{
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
        validated=true
    }
    fun append(index:Int,entry:ZipEntry,name:String,collector:NexusLatinLanguageLearning.Collector?,
               project:(NexusHtmlTextStream.TextSink)->String){
        check(validated&&index==next);active()
        require(entry.name==name&&entry.size>=0&&entry.crc in 0..0xffffffffL)
        val start=bytes;var count=0L;var separator=0
        val literal=MessageDigest.getInstance("SHA-256")
        var carry=""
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
        val memberHash=project(NexusHtmlTextStream.TextSink { text->emit(text) })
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
    }
    fun complete():JSONObject{
        check(validated&&next==chapters&&bytes>1&&data.length()==bytes&&ledger.length()==proofBytes)
        return JSONObject().put("schema","nexus.writing-spine/2").put("chapters",chapters)
            .put("proofBytes",proofBytes).put("orderedProofSha256",chain).put("bytes",bytes).put("sha256",p.hex(digest.digest())).put("proseOnly",proseOnly)
    }
    override fun close(){try{ledger.close()}finally{data.close()}}
}
