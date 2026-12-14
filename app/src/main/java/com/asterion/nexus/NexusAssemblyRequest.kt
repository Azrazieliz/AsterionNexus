package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Ordered user selection, not a claim about completed bytes. Only its
 * digest enters WorkManager Data; a 100-episode cloud queue can exceed 10 KiB. */
internal data class NexusAssemblyRequest(val title:String,val ids:List<String>,
                                         val cloud:List<Remote> = emptyList(),val respectDraft:Boolean=true) {
    data class Remote(val uri:String,val name:String,val mime:String,val identity:String)
    val count get()=ids.size+cloud.size
    init {
        require(title==title.trim() && title.length in 1..150 && title.none{it=='/'||it=='\\'||it.isISOControl()}) {
            "Choose a valid output title"
        }
        require(count in 2..100 && (ids.isEmpty() != cloud.isEmpty())){"Choose 2–100 episodes from one selection"}
        require(ids.distinct().size==ids.size && ids.all{HEX.matches(it)}){"Choose distinct verified episodes"}
        require(cloud.distinctBy{it.uri}.size==cloud.size && cloud.all {
            it.uri.length in 1..12288 && it.name.length in 1..2048 && it.mime.startsWith("video/") &&
                it.mime.length<=256 && it.identity.length in 1..12288
        }){"Missing or ambiguous cloud episode"}
    }

    fun bytes():ByteArray {
        val buffer=ByteArrayOutputStream()
        DataOutputStream(buffer).use{out->
            out.writeUTF("nexus-episode-order/1")
            out.writeUTF(title);out.writeBoolean(respectDraft);out.writeBoolean(cloud.isNotEmpty());out.writeInt(count)
            ids.forEach(out::writeUTF)
            cloud.forEach{clip->
                out.writeUTF(clip.uri);out.writeUTF(clip.name);out.writeUTF(clip.mime);out.writeUTF(clip.identity)
                require(buffer.size()<=LIMIT){"Episode selection exceeds the private manifest limit"}
            }
        }
        return buffer.toByteArray()
    }

    companion object {
        const val LIMIT=2*1024*1024
        val HEX=Regex("[a-f0-9]{64}")
        fun digest(raw:ByteArray)=MessageDigest.getInstance("SHA-256").digest(raw)
            .joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
        fun decode(raw:ByteArray,pin:String):NexusAssemblyRequest {
            require(raw.size in 1..LIMIT && HEX.matches(pin) && digest(raw)==pin){"Episode selection changed"}
            return DataInputStream(ByteArrayInputStream(raw)).use{input->
                require(input.readUTF()=="nexus-episode-order/1")
                val title=input.readUTF();val draft=input.readBoolean();val remote=input.readBoolean()
                val count=input.readInt();require(count in 2..100)
                val ids=if(remote)emptyList() else List(count){input.readUTF()}
                val cloud=if(!remote)emptyList() else List(count){
                    Remote(input.readUTF(),input.readUTF(),input.readUTF(),input.readUTF())
                }
                require(input.read()==-1){"Unexpected data after the last episode"}
                NexusAssemblyRequest(title,ids,cloud,draft)
            }
        }
    }
}

/** Editor and worker share exact ordered input identity. The v1 manifest
 * flag is retained for receipt compatibility; it cannot opt out of review. */
internal object NexusTimelineDrafts {
    fun key(ids:List<String>,automatic:Boolean)=NexusOriginalStore.sourceKey(ids.joinToString(":")+":"+automatic)
    fun modes(ids:List<String>,exists:(String)->Boolean)=
        listOf(true,false).filter{automatic->exists(key(ids,automatic))}
    fun saved(context:Context,ids:List<String>):List<Boolean>{
        val preferences=context.getSharedPreferences("nexus-video-drafts",Context.MODE_PRIVATE)
        return modes(ids,preferences::contains)
    }
}

/** An enqueue Operation succeeds even if KEEP discarded its request.
 * Never borrow another selection or a past terminal run as admission. */
internal object NexusAssemblyAdmission {
    fun output(succeeded:Boolean,pin:String?,receipt:String?,sha:String?):String? =
        sha?.takeIf { succeeded && pin==receipt && NexusAssemblyRequest.HEX.matches(it) &&
            (pin==null || NexusAssemblyRequest.HEX.matches(pin)) }

    data class Seen(val id:UUID,val pin:String?,val finished:Boolean)
    // Unlike concurrent KEEP admission, a notification must never attach
    // to a later run, even one with exactly the same selection.
    fun matchesNotice(id:UUID,pin:String,seen:Seen?):Boolean =
        seen != null && seen.id==id && seen.pin==pin && NexusAssemblyRequest.HEX.matches(pin)

    fun accepted(proposed:UUID,pin:String,seen:List<Seen>):UUID {
        require(NexusAssemblyRequest.HEX.matches(pin))
        seen.singleOrNull{it.id==proposed}?.let{
            check(it.pin==pin){"The episode order changed during admission"}
            return it.id
        }
        return seen.singleOrNull{!it.finished && it.pin==pin}?.id
            ?:error("This selection was not queued. Check the current assembly before retrying.")
    }
}

internal object NexusAssemblyRequests {
    private fun file(context:Context,pin:String):AtomicFile {
        require(NexusAssemblyRequest.HEX.matches(pin))
        val directory=File(context.noBackupFilesDir,"episode-orders")
        check(directory.isDirectory||directory.mkdirs()||directory.isDirectory){"Assembly selection storage unavailable"}
        return AtomicFile(File(directory,"$pin.order"))
    }
    @Synchronized fun save(context:Context,request:NexusAssemblyRequest):String {
        val bytes=request.bytes()
        val pin=NexusAssemblyRequest.digest(bytes)
        val target=file(context,pin)
        val out=target.startWrite()
        try{out.write(bytes);target.finishWrite(out)}
        catch(e:Exception){target.failWrite(out);throw e}
        check(read(context,pin)==request){"Episode order could not be retained"}
        return pin
    }
    @Synchronized fun read(context:Context,pin:String):NexusAssemblyRequest =
        file(context,pin).openRead().use{source->
            val length=source.channel.size()
            require(length in 1L..NexusAssemblyRequest.LIMIT.toLong())
            val raw=ByteArray(length.toInt())
            DataInputStream(source).readFully(raw)
            check(source.read()==-1)
            NexusAssemblyRequest.decode(raw,pin)
        }
}
