package com.asterion.nexus

import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

/** Only a foreground action can acquire this lease. No background replay on
 * startup. A process death releases the OS lock, not the selected assignment.
 * The directory rename is the checkpoint: partial private chunks can never
 * be confused with a complete plan. All signatures and spans are rechecked
 * by the native receiver on every read, including the final creation. */
internal class NexusGenesisJournal(private val base:File) {
    private val ready=child(base,"ready")
    private val pending=child(base,"writing")
    private val manifest=mapOf("plan" to NexusJournalWire.plan,"lineage" to 256*1024,"plan.sig" to 128,"lineage.sig" to 128)
    private val allowed=manifest.keys+"chunks"
    private fun child(parent:File,name:String)=File(parent,name).also{
        require(it.canonicalFile==it&&!Files.isSymbolicLink(it.toPath()))
    }
    private fun present(file:File)=Files.exists(file.toPath(),LinkOption.NOFOLLOW_LINKS)
    private fun checkFolder(file:File){
        require(file.canonicalFile==file&&!Files.isSymbolicLink(file.toPath())&&file.isDirectory)
    }
    private fun bytes(file:File,cap:Int):ByteArray {
        require(file.isFile)
        return file.inputStream().use{stream->
            val size=stream.channel.size()
            require(size in 1..cap.toLong())
            NexusJournalWire.admit(size.toInt(),cap)
            val data=ByteArray(size.toInt())
            DataInputStream(stream).readFully(data)
            require(stream.read()==-1)
            data
        }
    }
    private fun write(file:File,data:ByteArray){
        check(file.createNewFile())
        FileOutputStream(file).use{it.write(data);it.fd.sync()}
        check(file.setReadOnly()&&bytes(file,data.size).contentEquals(data))
    }
    private fun cleanPartial(){
        if(!present(pending))return
        checkFolder(pending)
        val names=checkNotNull(pending.list()).toSet()
        require(allowed.containsAll(names))
        for(name in names){
            val file=child(pending,name)
            require(file.isFile&&file.delete())
        }
        check(pending.delete())
    }
    class Material(val plan:ByteArray,val signature:ByteArray,val lineage:ByteArray,val lineageSignature:ByteArray)
    class Ready(val pack:File,val material:Material,val resumed:Boolean)

    internal class Bounded(private val out:OutputStream,private val ceiling:Long,private val check:()->Unit):OutputStream(){
        private var size=0L
        override fun write(b:Int){write(byteArrayOf(b.toByte()),0,1)}
        override fun write(b:ByteArray,off:Int,len:Int){
            check()
            require(len>=0&&len.toLong()<=ceiling-size){"Lowered chunks exceed the owner grant"}
            out.write(b,off,len);size+=len
        }
        override fun flush(){out.flush()}
    }
    private fun stage(maximum:Long,check:()->Unit,lower:(OutputStream)->Material){
        cleanPartial()
        check(pending.mkdir())
        val pack=child(pending,"chunks")
        check(pack.createNewFile())
        val material=FileOutputStream(pack).use{out->
            val result=lower(Bounded(out,maximum,check))
            check()
            out.fd.sync()
            result
        }
        require(pack.length() in 1..maximum&&pack.setReadOnly())
        val rows=mapOf("plan" to material.plan,"plan.sig" to material.signature,"lineage" to material.lineage,
            "lineage.sig" to material.lineageSignature)
        for((name,data)in rows){
            require(data.size in 1..manifest.getValue(name))
            write(child(pending,name),data)
        }
    }
    private fun reopen(folder:File,maximum:Long,resumed:Boolean):Ready{
        checkFolder(folder)
        require(checkNotNull(folder.list()).toSet()==allowed)
        fun data(name:String)=bytes(child(folder,name),manifest.getValue(name))
        val pack=child(folder,"chunks")
        require(pack.isFile&&pack.length() in 1..maximum)
        return Ready(pack,Material(data("plan"),data("plan.sig"),data("lineage"),data("lineage.sig")),resumed)
    }
    /** The caller also holds the exact Creator source lock. Creation must
     * only reopen an existing approved lowering; it may never invoke lower. */
    fun <T> use(assignment:String,maximum:Long,check:()->Unit,lower:((OutputStream)->Material)?,
                verify:(Ready)->T):T = transaction(assignment,maximum,check,lower,false,verify)

    /** A retained pair is created once. Reopening must supply no producer. */
    fun <T> prepareOnce(assignment:String,maximum:Long,check:()->Unit,lower:((OutputStream)->Material)?,
                        verify:(Ready)->T):T = transaction(assignment,maximum,check,lower,true,verify)

    private fun <T> transaction(assignment:String,maximum:Long,check:()->Unit,lower:((OutputStream)->Material)?,
                                once:Boolean,verify:(Ready)->T):T {
        require(assignment.matches(Regex("[a-f0-9]{64}"))&&maximum>0)
        check()
        if(!present(base)){require(lower!=null);check(base.mkdir()||base.isDirectory)}
        checkFolder(base)
        return RandomAccessFile(child(base,"worker.lock"),"rw").use{handle->
            val lease=try{handle.channel.tryLock()}catch(_:OverlappingFileLockException){null}
            checkNotNull(lease){"This Genesis job is already running."}.use locked@{
                check()
                val pin=child(base,"assignment")
                val expected=assignment.toByteArray(Charsets.US_ASCII)
                if(!present(pin)){
                    require(lower!=null&&!present(ready)&&!present(pending))
                    val tmp=child(base,"assignment.new")
                    if(present(tmp))require(tmp.isFile&&tmp.delete())
                    write(tmp,expected)
                    check(tmp.renameTo(pin))
                }
                require(MessageDigest.isEqual(bytes(pin,64),expected)){"Original grant, job or predecessor changed."}
                if(present(ready)){
                    require(!once||lower==null){"Already prepared. Reopen the exact signed preparation."}
                    return@locked verify(reopen(ready,maximum,true)).also{check()}
                }
                requireNotNull(lower){"Recheck the private lowering before creating a first edition."}
                val resumed=present(pending)
                try {
                    stage(maximum,check,lower)
                    // Never promote unverified bytes, even after an interrupted run.
                    val verified=verify(reopen(pending,maximum,resumed))
                    check()
                    check(!present(ready)&&pending.renameTo(ready))
                    verified
                } catch(failure:Throwable) {
                    if(once)try{cleanPartial()}catch(cleanup:Throwable){failure.addSuppressed(cleanup)}
                    throw failure
                }
            }
        }
    }
}
