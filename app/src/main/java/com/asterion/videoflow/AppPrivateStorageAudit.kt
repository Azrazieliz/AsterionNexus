package com.asterion.videoflow

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.ArrayDeque
import java.util.Locale

/**
 * Read-only bounded sizing of app-private files. This never removes a file,
 * walks outside canonical app roots, follows a symbolic-link target or
 * exports an actual user filename. Counts can be partial when the time budget
 * is reached; never imply the sum is exact in that case.
 */
internal object AppPrivateStorageAudit {
    data class Bucket(val bytes:Long,val files:Int)
    data class Scan(val buckets:Map<String,Bucket>,
                    val inspectedFiles:Int,val complete:Boolean)

    private val rootKinds=setOf("internal","external-files","external-cache")
    private val internalDirs=setOf("files","cache","code_cache","databases","shared_prefs","no_backup")
    private val knownOwnedAreas=setOf(
        "videoflow-transfer-stages-v2","crash-diagnostics-v2","asterion-retained","asterion_runtime",
        "asterion","nexus","videoflow","downloads")
    internal fun label(kind:String,relative:Path):String {
        val first=relative.getName(0).toString()
        if(kind!="internal")return if(relative.nameCount>1&&first in knownOwnedAreas)first else "other"
        if(relative.nameCount<=1||first !in internalDirs)return "other"
        if(relative.nameCount>2&&first in setOf("files","cache","no_backup")){
            val second=relative.getName(1).toString()
            if(second in knownOwnedAreas)return "$first/$second"
        }
        return first
    }

    private class Level(val directory:DirectoryStream<Path>){
        val entries=directory.iterator()
    }

    fun scan(root:File,kind:String,maxFiles:Int=40000,maxMillis:Long=1800L):Scan {
        require(maxFiles>0&&maxMillis>0)
        val suppliedRoot=root.toPath().toAbsolutePath().normalize()
        val rootState=try{
            Files.readAttributes(suppliedRoot,BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
        }catch(_:NoSuchFileException){return Scan(emptyMap(),0,true)}
        catch(_:Exception){return Scan(emptyMap(),0,false)}
        if(!rootState.isDirectory)return Scan(emptyMap(),0,rootState.isRegularFile)
        val rootPath=try{suppliedRoot.toRealPath()}catch(_:Exception){return Scan(emptyMap(),0,false)}
        val levels=ArrayDeque<Level>()
        val counts=LinkedHashMap<String,Bucket>()
        val started=SystemClock.elapsedRealtime()
        val labelKind=kind.takeIf{it in rootKinds}?:"other"
        var partial=false
        var inspected=0
        var visited=0L
        val entryLimit=maxFiles.toLong()*4+64
        fun descend(path:Path):Boolean{
            if(levels.size>=32)return false
            return try{
                // Never descend through a renamed/redirected parent path.
                if(path.toRealPath()!=path)return false
                val stream=Files.newDirectoryStream(path)
                try{levels.addLast(Level(stream));true}
                catch(problem:Exception){runCatching{stream.close()};throw problem}
            }catch(_:Exception){false}
        }
        if(!descend(rootPath))return Scan(emptyMap(),0,false)
        try{
            while(levels.isNotEmpty()){
                if(Thread.currentThread().isInterrupted||inspected>=maxFiles||visited>=entryLimit||
                    SystemClock.elapsedRealtime()-started>=maxMillis){partial=true;break}
                val level=levels.peekLast()?:break
                val item=try{
                    if(level.entries.hasNext())level.entries.next() else null
                }catch(_:Exception){partial=true;null}
                if(item==null){runCatching{levels.removeLast().directory.close()};continue}
                visited++
                val metadata=try{
                    Files.readAttributes(item,BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
                }catch(_:Exception){partial=true;continue}
                if(metadata.isSymbolicLink)continue
                if(metadata.isDirectory){if(!descend(item))partial=true;continue}
                if(!metadata.isRegularFile)continue
                if(runCatching{item.toRealPath()!=item}.getOrDefault(true)){partial=true;continue}
                val group=labelKind+"/"+label(labelKind,rootPath.relativize(item))
                val prev=counts[group]?:Bucket(0L,0)
                val size=metadata.size().coerceAtLeast(0L)
                if(size>Long.MAX_VALUE-prev.bytes){partial=true;continue}
                counts[group]=Bucket(prev.bytes+size,prev.files+1)
                inspected++
            }
        }finally{while(levels.isNotEmpty())runCatching{levels.removeLast().directory.close()}}
        return Scan(counts,inspected,!partial)
    }

    fun report(context:Context):String {
        val roots=listOfNotNull(
            "internal" to File(context.applicationInfo.dataDir),
            context.getExternalFilesDir(null)?.let{"external-files" to it},
            context.externalCacheDir?.let{"external-cache" to it})
        val collected=LinkedHashMap<String,Bucket>()
        var partial=false
        var examined=0
        for((label,path) in roots){
            val scanned=scan(path,label)
            collected.putAll(scanned.buckets)
            examined+=scanned.inspectedFiles
            if(!scanned.complete)partial=true
        }
        var sum=0L
        for(amount in collected.values){
            if(amount.bytes>Long.MAX_VALUE-sum){partial=true;sum=Long.MAX_VALUE;break}
            sum+=amount.bytes
        }
        return buildString{
            append("APP-PRIVATE STORAGE (READ-ONLY")
            if(partial)append(", PARTIAL") else append(", SCANNED")
            append(")\n")
            append("Counted bytes: ").append(sum).append("\n")
            append("Counted files: ").append(examined).append("\n")
            for((name,amount) in collected.entries
                .sortedByDescending{it.value.bytes}.take(18)){
                append(name).append(": ")
                    .append(String.format(Locale.US,"%.1f MiB",
                        amount.bytes.toDouble()/(1024*1024)))
                    .append(" / ").append(amount.files).append(" files\n")
            }
            append("Public MediaStore originals are excluded. ")
            append("No files were deleted.\n")
        }
    }
}
