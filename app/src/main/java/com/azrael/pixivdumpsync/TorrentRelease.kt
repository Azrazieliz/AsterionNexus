package com.azrael.pixivdumpsync

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID

/** A torrent ID identifies the descriptor, not the owner's current selection.
 * Freeze the exact selection *after* native piece verification, including
 * each selected file's bytes, before allowing a public export. A replacement
 * verification (even for the same indices) invalidates an open dialog. */
internal data class TorrentRelease(
    val revision:String,
    val descriptor:String,
    val report:String,
    val folder:String,
    val indices:String,
    val hashes:List<String>
){
    val chosen:List<Int>
    init {
        require(revision.length==36 && UUID.fromString(revision).toString()==revision)
        require(sha.matches(descriptor)&&sha.matches(report))
        val selection=TorrentSelectionReceipt(descriptor.take(24),folder,20_000,indices,"none",revision)
        chosen=selection.chosen
        require(hashes.size==chosen.size&&hashes.all{sha.matches(it)})
    }
    fun encode()=(listOf(VERSION,revision,descriptor,report,folder,indices)+hashes).joinToString("\n")
    fun confirmation()=digest(encode().toByteArray(Charsets.UTF_8))

    data class Selection(val proof:TorrentRelease,val files:List<BencodedTorrentManifest.Entry>)
    companion object {
        private const val VERSION="nexus-torrent-release/1"
        private val sha=Regex("[a-f0-9]{64}")
        private val hex="0123456789abcdef"
        private fun encodeHash(bytes:ByteArray)=buildString(bytes.size*2){
            for(b in bytes){
                append(hex[(b.toInt() ushr 4) and 15]);append(hex[b.toInt() and 15])
            }
        }
        fun digest(bytes:ByteArray)=encodeHash(MessageDigest.getInstance("SHA-256").digest(bytes))
        fun digest(file:File,active:()->Unit):String{
            val md=MessageDigest.getInstance("SHA-256")
            val bytes=ByteArray(131072)
            file.inputStream().use{input->
                while(true){
                    active()
                    val n=input.read(bytes)
                    if(n<0)break
                    if(n==0)throw IOException("Torrent file could not be read")
                    md.update(bytes,0,n)
                }
            }
            return encodeHash(md.digest())
        }

        fun decode(data:String):TorrentRelease{
            require(data.length in 1..1_500_000)
            val parts=data.split('\n',limit=20_007)
            require(parts.size in 7..20_006&&parts.first()==VERSION)
            return TorrentRelease(parts[1],parts[2],parts[3],parts[4],parts[5],parts.drop(6))
                .also{check(it.encode()==data)}
        }
        private fun root(c:Context)=File(c.filesDir,"torrent-jobs")
        private fun file(c:Context,id:String):File{
            require(id.matches(Regex("[a-f0-9]{24}")))
            return File(root(c),"$id.release")
        }
        fun exists(c:Context,id:String)=file(c,id).isFile
        fun retain(c:Context,id:String,release:TorrentRelease){
            check(release.descriptor.startsWith(id))
            val target=AtomicFile(file(c,id))
            val stream=target.startWrite()
            try{
                stream.write(release.encode().toByteArray(Charsets.UTF_8))
                stream.fd.sync()
                target.finishWrite(stream)
            }catch(t:Throwable){target.failWrite(stream);throw t}
            check(read(c,id)==release){"Cannot retain the private verification receipt"}
        }
        /** Readers never call AtomicFile.openRead while another process
         * might be finishing its write. A torn/missing receipt is a stop. */
        private fun read(c:Context,id:String):TorrentRelease{
            val proof=file(c,id)
            check(proof.isFile&&proof.length() in 1L..1_500_000L)
            return decode(proof.readText()).also{check(it.descriptor.startsWith(id))}
        }
        fun selected(c:Context,id:String,confirmed:String?=null):Selection{
            val proof=read(c,id)
            if(confirmed!=null)check(proof.confirmation()==confirmed){"File choice changed. Review it again."}
            val descriptor=File(root(c),"$id.torrent")
            check(descriptor.length()>=33L&&TorrentDescriptorBudget.allows(descriptor.length()))
            val bytes=descriptor.readBytes()
            check(proof.descriptor==digest(bytes)){"Original torrent descriptor changed"}
            val manifest=BencodedTorrentManifest.parse(bytes)
            val files=proof.chosen.map{manifest.files[it]}
            val report=File(root(c),"$id.security-review.txt")
            check(report.isFile&&report.bufferedReader().use{it.readLine()?.startsWith(
                "UNTRUSTED - NOT CLEARED FOR RELEASE")==true}&&proof.report==digest(report){
                if(Thread.currentThread().isInterrupted)throw IOException("Verification interrupted")
            }){"Private quarantine review changed"}
            check(!TorrentTransfers.isMarkedCancelled(c,id))
            return Selection(proof,files)
        }
    }
}

/** A cross-process lease, released by the kernel on process death. A stale
 * 'Exporting' string by itself must never make an export impossible to retry. */
internal object TorrentWorkLease {
    private fun path(c:Context,id:String):File{
        require(id.matches(Regex("[a-f0-9]{24}")))
        return File(File(c.filesDir,"torrent-jobs"),"$id.worker")
    }
    fun <T> run(c:Context,id:String,action:()->T):T =
        RandomAccessFile(path(c,id),"rw").use{file->
            val lock=checkNotNull(file.channel.tryLock()){"This torrent is already active"}
            try{action()}finally{lock.release()}
        }
    fun busy(c:Context,id:String):Boolean{
        if(!path(c,id).isFile)return false
        return runCatching{run(c,id){false}}.getOrDefault(true)
    }
}
