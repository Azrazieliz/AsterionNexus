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
                                         val cloud:List<Remote> = emptyList(),val respectDraft:Boolean=true,
                                         val locations:List<Long> = emptyList()) {
    data class Remote(val uri:String,val name:String,val mime:String,val identity:String)
    val count get()=ids.size+cloud.size
    init {
        require(title==title.trim() && title.length in 1..150 && title.none{it=='/'||it=='\\'||it.isISOControl()}) {
            "Choose a valid output title"
        }
        require(count in 2..100 && (ids.isEmpty() != cloud.isEmpty())){"Choose 2–100 episodes from one selection"}
        require(ids.distinct().size==ids.size && ids.all{HEX.matches(it)}){"Choose distinct verified episodes"}
        require(locations.isEmpty() || (ids.size==locations.size && locations.all{it>0} &&
            locations.distinct().size==locations.size)){"Choose one location for each registered original"}
        require(cloud.distinctBy{it.uri}.size==cloud.size && cloud.all {
            it.uri.length in 1..12288 && it.name.length in 1..2048 && it.mime.startsWith("video/") &&
                it.mime.length<=256 && it.identity.length in 1..12288
        }){"Missing or ambiguous cloud episode"}
    }

    fun bytes():ByteArray {
        val buffer=ByteArrayOutputStream()
        DataOutputStream(buffer).use{out->
            out.writeUTF(if(locations.isEmpty())"nexus-episode-order/1" else "nexus-episode-order/2")
            out.writeUTF(title);out.writeBoolean(respectDraft);out.writeBoolean(cloud.isNotEmpty());out.writeInt(count)
            ids.forEach(out::writeUTF)
            locations.forEach(out::writeLong)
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
                val version=input.readUTF()
                require(version=="nexus-episode-order/1"||version=="nexus-episode-order/2")
                val title=input.readUTF();val draft=input.readBoolean();val remote=input.readBoolean()
                val count=input.readInt();require(count in 2..100)
                val ids=if(remote)emptyList() else List(count){input.readUTF()}
                val locations=if(version=="nexus-episode-order/1")emptyList() else {
                    require(!remote)
                    List(count){input.readLong()}
                }
                val cloud=if(!remote)emptyList() else List(count){
                    Remote(input.readUTF(),input.readUTF(),input.readUTF(),input.readUTF())
                }
                require(input.read()==-1){"Unexpected data after the last episode"}
                NexusAssemblyRequest(title,ids,cloud,draft,locations)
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
    // When the requested editor has no draft, expose the existing one
    // before creating a separate project. Never silently overwrite either.
    fun choices(requested:Boolean,saved:List<Boolean>):List<Boolean> =
        if(!requested in saved)listOf(requested,!requested).sortedByDescending{it in saved}
        else listOf(requested)
    fun saved(context:Context,ids:List<String>):List<Boolean>{
        val preferences=context.getSharedPreferences("nexus-video-drafts",Context.MODE_PRIVATE)
        return modes(ids,preferences::contains)
    }
}

/** An enqueue Operation succeeds even if KEEP discarded its request.
 * Never borrow another selection or a past terminal run as admission. */
internal object NexusAssemblyAdmission {
    /** Old content-only manifests are still readable history. They cannot
     * choose a replacement Library copy when background work is resumed. */
    fun sourceSelection(chosen:NexusAssemblyRequest):Boolean =
        chosen.cloud.isNotEmpty() || chosen.locations.size==chosen.ids.size

    fun requireSourceSelection(chosen:NexusAssemblyRequest) {
        check(sourceSelection(chosen)) {
            "This saved order has no original-location receipt. Choose the exact originals again in Episode assembly; the saved order is retained."
        }
    }

    fun output(succeeded:Boolean,pin:String?,receipt:String?,sha:String?):String? =
        sha?.takeIf { succeeded && pin==receipt && NexusAssemblyRequest.HEX.matches(it) &&
            (pin==null || NexusAssemblyRequest.HEX.matches(pin)) }

    fun requireReview(chosen:NexusAssemblyRequest,resolved:NexusAssemblyRequest) {
        require(chosen.title==resolved.title && chosen.count==resolved.count && resolved.cloud.isEmpty())
        if(chosen.cloud.isNotEmpty())require(resolved.locations.isNotEmpty())
        else require(chosen.ids==resolved.ids && (chosen.locations.isEmpty() || chosen.locations==resolved.locations))
    }

    /** In a cloud request the SHA values are learned at verified intake,
     * after the selection pin was issued. Bind the ordered source rows and
     * exact renderer journal back to that pin for subsequent join review. */
    fun joinBinding(pin:String,ids:List<String>,locations:List<Long>,output:String,journal:String,encoded:Boolean):String{
        require(listOf(pin,output,journal).all{NexusAssemblyRequest.HEX.matches(it)})
        require(ids.size in 2..100 && ids.distinct().size==ids.size && ids.all{NexusAssemblyRequest.HEX.matches(it)})
        require(locations.size==ids.size && locations.all{it>0} && locations.distinct().size==locations.size)
        val sequence=ids.indices.joinToString(","){ids[it]+":"+locations[it]}
        return NexusOriginalStore.sourceKey("nexus-episode-joins/1:$pin:$sequence:$output:$journal:$encoded")
    }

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
