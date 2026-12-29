package com.asterion.nexus

import android.util.AtomicFile
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/** Immutable input authority, separate from the small mutable worker
 * receipt. Read/write one original at a time; the roster is not repeatedly
 * serialized every time progress advances. The previous inline job format
 * remains readable, and migration commits the new input file before its
 * digest-bearing receipt. No arbitrary total byte or source-count ceiling. */
internal object NexusCreatorInputs {
    private const val MAGIC=0x4e584931
    private val p=NexusCorpusProtocol
    internal class Roster(items:List<NexusCreatorTask.Original>):AbstractList<NexusCreatorTask.Original>(){
        private val rows=items.toList()
        init{require(rows.map{it.uri}.toHashSet().size==rows.size)}
        override val size:Int get()=rows.size
        override fun get(index:Int)=rows[index]
    }
    /** Exact canonical binding used by earlier inline requests, with an
     * incremental roster hash rather than a giant JSON array/string. */
    fun binding(id:String,profile:String,objective:String,setup:String?,refs:Iterable<String>,acquire:Boolean):String{
        val digest=MessageDigest.getInstance("SHA-256")
        fun add(text:String){digest.update(p.utf8(text))}
        add("{")
        if(acquire)add("\"acquire\":true,")
        add("\"objective\":");add(p.canonical(objective));add(",\"originals\":[")
        var first=true
        for(reference in refs){if(!first)add(",");first=false;add(p.canonical(p.digest(reference)))}
        add("],\"profile\":");add(p.canonical(profile));add(",\"request\":");add(p.canonical(id))
        add(",\"setup\":");add(p.canonical(setup));add("}")
        return p.hex(digest.digest())
    }
    private fun headroom():Long{
        val vm=Runtime.getRuntime()
        return (vm.maxMemory()-vm.totalMemory()+vm.freeMemory()).coerceAtLeast(0)
    }
    private fun DataOutputStream.text(value:String){
        val bytes=p.utf8(value)
        require(String(bytes,Charsets.UTF_8)==value){"Creator input contains an invalid Unicode scalar"}
        writeInt(bytes.size);write(bytes)
    }
    private fun DataInputStream.text(max:Long):String{
        val count=readInt()
        require(count>=0&&count.toLong()<=max&&count.toLong()*4<=headroom()){"Insufficient working memory for this exact input field"}
        val bytes=ByteArray(count);readFully(bytes)
        return String(bytes,Charsets.UTF_8).also{require(p.utf8(it).contentEquals(bytes))}
    }
    data class Read(val digest:String,val objective:String,val originals:List<NexusCreatorTask.Original>)
    fun read(file:AtomicFile,id:String):Read{
        val sha=MessageDigest.getInstance("SHA-256")
        return file.openRead().use{raw->
            val extent=raw.channel.size()
            require(extent>0)
            val input=DataInputStream(DigestInputStream(BufferedInputStream(raw),sha))
            require(input.readInt()==MAGIC&&input.text(extent)==id)
            val objective=input.text(extent)
            val total=input.readInt()
            // Every original contains two length prefixes; prevent malformed
            // totals from allocating a large roster before any corresponding
            // bytes exist. Actual memory checks continue during field reads.
            require(total>=0&&total.toLong()<=extent/8&&total.toLong()*32<=headroom())
            val items=ArrayList<NexusCreatorTask.Original>()
            for(i in 0 until total){
                items.add(NexusCreatorTask.Original(input.text(extent),input.text(extent)))
            }
            require(input.read()==-1)
            Read(p.hex(sha.digest()),objective,Roster(items))
        }
    }

    /** The same job can only install its exact original immutable manifest.
     * A crash after this commit but before the work receipt is harmless. */
    fun install(file:AtomicFile,task:NexusCreatorTask):Read {
        if(file.baseFile.exists()||File(file.baseFile.path+".bak").exists()){
            return read(file,task.id).also{require(it.objective==task.objective&&it.originals==task.originals)}
        }
        val parent=checkNotNull(file.baseFile.parentFile)
        require(parent.isDirectory&&file.baseFile.canonicalFile==file.baseFile)
        val sha=MessageDigest.getInstance("SHA-256")
        val raw=file.startWrite()
        val out=DataOutputStream(BufferedOutputStream(DigestOutputStream(raw,sha)))
        val digest=try{
            out.writeInt(MAGIC);out.text(task.id);out.text(task.objective);out.writeInt(task.originals.size)
            for(row in task.originals){
                require(NexusPhoneBudget.spendable(parent)>0){"Not enough free storage for the exact Creator input manifest"}
                out.text(row.uri);out.text(row.label)
            }
            out.flush()
            val pin=p.hex(sha.digest())
            file.finishWrite(raw)
            pin
        }catch(error:Throwable){file.failWrite(raw);throw error}
        return read(file,task.id).also{require(it.digest==digest&&it.objective==task.objective&&it.originals==task.originals)}
    }
}
