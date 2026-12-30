package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Owner-selected embedded GLB. This is original custody, not an E03
 * generated result or a K01 authority. Native rig admission is separate. */
internal data class E04OriginalModel(val sha:String,val bytes:Long){
    init{require(NexusCorpusProtocol.sha.matches(sha)&&bytes in 64..0xffff_ffffL)}
    val id:String get()=UUID.nameUUIDFromBytes(NexusCorpusProtocol.utf8("e04-original-model/$sha")).toString()
    fun json()=JSONObject().put("schema","nexus.e04-original-model/1").put("sha256",sha).put("bytes",bytes)
    fun open(c:Context,signal:CancellationSignal):File=NexusRasterSurvey.original(c,sha,signal).also{
        NexusGeometryRetained.checkGlb(it,bytes,signal::throwIfCanceled)
    }
    companion object{
        val custody get()=NexusCorpusProtocol.digest("nexus.e04-original-model/1")
        fun read(row:JSONObject):E04OriginalModel{
            require(row.keys().asSequence().toSet()==setOf("schema","sha256","bytes")&&row.getString("schema")=="nexus.e04-original-model/1")
            return E04OriginalModel(row.getString("sha256"),row.getLong("bytes"))
        }
        fun capture(c:Context,uri:Uri,signal:CancellationSignal):E04OriginalModel{
            val limit=minOf(NexusPhoneBudget.spendable(c.noBackupFilesDir),0xffff_ffffL)
            require(limit>0){"Free space for the selected original model"}
            val file=NexusRasterSurvey.capture(c,uri,signal,limit,beforeRetain={
                NexusGeometryRetained.checkGlb(it,it.length(),signal::throwIfCanceled)
            })
            return E04OriginalModel(file.name.removeSuffix(".source"),file.length())
        }
    }
}

internal sealed interface E04ModelSource:java.io.Closeable{
    override fun close()=Unit
    val sha:String
    val bytes:Long
    val id:String
    data class Retained(val item:NexusIntegratedResults.Saved):E04ModelSource{
        override val sha get()=item.sha
        override val bytes get()=item.bytes
        override val id get()=item.id
        // One exact read-only source for the entire native rig preparation,
        // including opening, direct motion, responsive inference and build.
        // A process death closes the descriptor; no original is retained.
        private var lease:NexusGeneratedResultLease?=null
        @Synchronized fun <T> inspect(c:Context,signal:CancellationSignal,action:(File,()->Unit)->T):T{
            val uri=NexusIntegratedResults.uri(c,item)
            val held=lease?:NexusGeneratedResultLease.acquire(c,uri,item,signal).also{lease=it}
            return held.inspect(c,uri,signal,action)
        }
        @Synchronized override fun close(){val held=lease;lease=null;held?.close()}
    }
    data class Original(val item:E04OriginalModel):E04ModelSource{
        override val sha get()=item.sha
        override val bytes get()=item.bytes
        override val id get()=item.id
    }
}
