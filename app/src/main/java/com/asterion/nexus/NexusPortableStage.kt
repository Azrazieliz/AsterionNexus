package com.asterion.nexus

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

/** Attest ownership of plaintext in-flight copies across processes. Only
 * this version's disposable staging can be reclaimed. Vaults, approved
 * selection, legacy stages and adopted aliases are never enumerated as work. */
internal object NexusPortableStage {
    private val name=Regex("private-stage-v2-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val guard=Any()
    private val active=HashSet<Path>()
    private const val MAX_FILES_PER_PASS=4096
    private const val MAX_INSPECTED_NAMES=512
    private const val PASS_NS=180_000_000L

    class Lease internal constructor(val directory:File,private val path:Path,private val marker:Path,
        private val channel:FileChannel,private val lock:FileLock):Closeable{
        private var open=true
        override fun close(){
            if(!open)return
            open=false
            try{
                runCatching{
                    if(discard(path,System.nanoTime()+PASS_NS))Files.deleteIfExists(marker)
                }
            }finally{
                try{lock.release()}finally{
                    try{channel.close()}finally{release(marker)}
                }
            }
        }
    }

    private fun claim(marker:Path):Boolean=synchronized(guard){active.add(marker)}
    private fun release(marker:Path){synchronized(guard){active.remove(marker)}}

    fun open(base:File,check:()->Unit,admit:()->Unit={}):Lease{
        val root=base.toPath().toRealPath()
        require(Files.isDirectory(root,NOFOLLOW_LINKS)&&base.canonicalFile==base)
        sweep(root,check)
        check();admit();check()
        val label="private-stage-v2-"+UUID.randomUUID()
        val stage=root.resolve(label)
        val marker=root.resolve(label+".hold")
        require(claim(marker))
        var channel:FileChannel?=null
        var lock:FileLock?=null
        try{
            val opened=FileChannel.open(marker,CREATE_NEW,WRITE,NOFOLLOW_LINKS)
            channel=opened
            val acquired=opened.tryLock()?:throw IOException("Could not lease private learning staging")
            lock=acquired
            // Only now is the directory visible to a cleanup scan. A scanner
            // never opens an orphan marker that could be getting enrolled.
            Files.createDirectory(stage)
            return Lease(stage.toFile(),stage,marker,opened,acquired)
        }catch(error:Throwable){
            try{lock?.release()}finally{
                try{channel?.close()}finally{release(marker)}
            }
            throw error
        }
    }

    /** Called before new staging, not periodically on owner's files. A
     * killed operation releases its lock; a resumed authenticated import
     * creates a different stage and still verifies the entire ciphertext. */
    internal fun sweep(root:Path,check:()->Unit){
        val deadline=System.nanoTime()+PASS_NS
        var inspected=0
        Files.newDirectoryStream(root,"private-stage-v2-*").use{rows->
            for(path in rows){
                check()
                if(++inspected>MAX_INSPECTED_NAMES||System.nanoTime()>=deadline)break
                val label=path.fileName.toString()
                if(!name.matches(label)||!Files.isDirectory(path,NOFOLLOW_LINKS))continue
                val marker=root.resolve(label+".hold")
                if(!Files.isRegularFile(marker,NOFOLLOW_LINKS)||!claim(marker))continue
                try{
                    runCatching{
                        FileChannel.open(marker,WRITE,NOFOLLOW_LINKS).use{channel->
                            channel.tryLock()?.use{
                                if(discard(path,deadline))Files.deleteIfExists(marker)
                            }
                        }
                    }
                }finally{release(marker)}
            }
        }
    }

    private fun discard(path:Path,deadline:Long):Boolean{
        if(!Files.exists(path,NOFOLLOW_LINKS))return true
        if(!Files.isDirectory(path,NOFOLLOW_LINKS))return false
        var count=0
        fun exhausted()=++count>MAX_FILES_PER_PASS||System.nanoTime()>=deadline
        Files.walkFileTree(path,object:SimpleFileVisitor<Path>(){
            override fun preVisitDirectory(dir:Path,attrs:BasicFileAttributes):FileVisitResult{
                check(dir.normalize().startsWith(path))
                return if(exhausted())FileVisitResult.TERMINATE else FileVisitResult.CONTINUE
            }
            override fun visitFile(file:Path,attrs:BasicFileAttributes):FileVisitResult{
                check(file.normalize().startsWith(path))
                if(exhausted())return FileVisitResult.TERMINATE
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir:Path,error:IOException?):FileVisitResult{
                if(error!=null)throw error
                if(exhausted())return FileVisitResult.TERMINATE
                Files.deleteIfExists(dir)
                return FileVisitResult.CONTINUE
            }
        })
        return !Files.exists(path,NOFOLLOW_LINKS)
    }
}
