package com.azrael.pixivdumpsync

import android.content.Context
import android.util.AtomicFile
import java.io.DataInputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** A chooser proposal is not an active transfer. Only the isolated service
 * may promote it to the durable live selection after checking the receipt. */
internal data class TorrentSelectionReceipt(
    val id:String,val folder:String,val count:Int,val indices:String,
    val cancellation:String,val nonce:String=UUID.randomUUID().toString()
){
    val chosen:List<Int>
    init {
        require(JOB.matches(id) && folder in setOf("Games","Books","Videos","Assets"))
        require(count in 1..20_000 && indices.length in 1..130_000)
        require(cancellation in setOf("none","cancelled") || uuid(cancellation))
        require(uuid(nonce))
        var last=-1
        chosen=indices.split(',').map{raw->
            val index=raw.toIntOrNull()?:error("Missing file selection")
            require(raw==index.toString() && index>last && index<count){"Invalid selected file order"}
            last=index
            index
        }
    }
    fun encode()=listOf("nexus-choice/1",id,folder,count.toString(),indices,cancellation,nonce).joinToString("\n")
    fun token():String=MessageDigest.getInstance("SHA-256").digest(encode().toByteArray(Charsets.UTF_8))
        .joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
    fun matches(job:String?,receipt:String?)=job==id && receipt==token()
    fun requireAdmission(job:String,receipt:String?,stamp:String,occupied:Boolean){
        check(matches(job,receipt)){"This file choice has changed. Review it again."}
        check(cancellation==stamp){"Cancellation changed. Check Transfers before retrying."}
        check(!occupied){"A prior selection is still active. Check Transfers before changing its files."}
    }
    companion object {
        private val JOB=Regex("[0-9a-f]{24}")
        private fun uuid(s:String)=s.length==36 && runCatching{UUID.fromString(s).toString()==s}.getOrDefault(false)
        fun decode(text:String):TorrentSelectionReceipt {
            require(text.length in 1..131072)
            val rows=text.split('\n',limit=8)
            require(rows.size==7 && rows[0]=="nexus-choice/1")
            return TorrentSelectionReceipt(rows[1],rows[2],rows[3].toInt(),rows[4],rows[5],rows[6])
                .also{require(it.encode()==text)}
        }
    }
}

/** This file only restores an earlier choice on request. Never scan it
 * for deferred jobs, mutate a live selection or start work on read. */
internal object TorrentPendingChoice {
    private fun file(context:Context,id:String):AtomicFile {
        require(id.matches(Regex("[0-9a-f]{24}")))
        val dir=File(context.filesDir,"torrent-jobs")
        check(dir.isDirectory)
        return AtomicFile(File(dir,"$id.choice"))
    }
    @Synchronized fun save(context:Context,choice:TorrentSelectionReceipt){
        val target=file(context,choice.id)
        val stream=target.startWrite()
        try{
            stream.write(choice.encode().toByteArray(Charsets.UTF_8))
            target.finishWrite(stream)
        }catch(e:Exception){target.failWrite(stream);throw e}
        check(read(context,choice.id)==choice){"Selection could not be retained"}
    }
    @Synchronized fun read(context:Context,id:String):TorrentSelectionReceipt =
        file(context,id).openRead().use{stream->
            val length=stream.channel.size()
            require(length in 1L..131072L)
            val bytes=ByteArray(length.toInt())
            DataInputStream(stream).readFully(bytes)
            check(stream.read()==-1)
            TorrentSelectionReceipt.decode(String(bytes,Charsets.UTF_8)).also{check(it.id==id)}
        }
}
