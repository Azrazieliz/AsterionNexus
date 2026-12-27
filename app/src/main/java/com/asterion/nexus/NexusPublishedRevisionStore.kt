package com.asterion.nexus

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

/** Private readback for already independently reviewed native publications.
 * No signing, new publication or activation. Native publication replaces
 * the working target's directory entry; its authenticated old inode stays. */
internal object NexusPublishedRevisionStore {
    private val P=NexusCorpusProtocol
    private fun exists(file:File)=Files.exists(file.toPath(),LinkOption.NOFOLLOW_LINKS)
    private fun normal(file:File):File=file.also{
        require(it.canonicalFile==it){"The private published revision location changed"}
    }
    private fun shelf(root:File,namespaceKey:String):File{
        require(P.sha.matches(namespaceKey))
        return normal(File(normal(File(normal(root.absoluteFile),"publications")),namespaceKey))
    }
    private fun archived(root:File,namespaceKey:String,sha:String):File{
        require(P.sha.matches(sha))
        return normal(File(shelf(root,namespaceKey),sha+".asterion"))
    }
    private fun working(root:File,namespaceKey:String):File=
        normal(File(normal(File(normal(root.absoluteFile),"targets")),namespaceKey+".asterion"))

    /** Legacy review handles may read only their exact current working path
     * via the existing expected SHA. No sibling or corrupt archive fallback. */
    fun readback(root:File,namespaceKey:String,sha:String,bytes:Long):File{
        require(bytes>0)
        val retained=archived(root,namespaceKey,sha)
        val exact=if(exists(retained))retained else working(root,namespaceKey)
        require(exact.isFile&&exact.length()==bytes){"The exact published revision is not available"}
        return exact
    }

    /** Only the private, content-addressed publication archive can share its
     * inode with an integrated edition. The replaceable working target and
     * arbitrary imported files are never admitted by this route. Existing
     * archives are sealed by the caller after independent native readback. */
    internal fun archiveSource(root:File,namespaceKey:String,sha:String,source:File,bytes:Long):Boolean =
        source==archived(root,namespaceKey,sha)&&source.canonicalFile==source&&
            Files.isRegularFile(source.toPath(),LinkOption.NOFOLLOW_LINKS)&&source.length()==bytes

    /** No additional full package allocation. The archive is never edited in
     * place: native publication replaces its separate working directory entry.
     * This path returns false on filesystems without hardlink support; the
     * ordinary independent-copy route remains available. */
    internal fun linkArchive(source:File,target:File):Boolean{
        require(source.canonicalFile==source&&target.canonicalFile==target&&
            Files.isRegularFile(source.toPath(),LinkOption.NOFOLLOW_LINKS)&&!exists(target))
        return try{
            Files.createLink(target.toPath(),source.toPath())
            require(Files.isSameFile(source.toPath(),target.toPath())&&source.length()==target.length())
            true
        }catch(_:java.nio.file.FileSystemException){false}
        catch(_:UnsupportedOperationException){false}
    }
    /** Both paths have already passed complete digest verification under
     * the host identity lease. Replace only the redundant directory entry,
     * never rewrite either inode; running read-only handles remain valid. */
    internal fun coalesceVerified(source:File,target:File,sync:(File)->Unit):Boolean{
        require(Files.isRegularFile(source.toPath(),LinkOption.NOFOLLOW_LINKS)&&
            Files.isRegularFile(target.toPath(),LinkOption.NOFOLLOW_LINKS)&&source.length()==target.length())
        if(Files.isSameFile(source.toPath(),target.toPath()))return true
        val directory=checkNotNull(target.parentFile)
        val stage=normal(File(directory,"."+target.name+".immutable-alias"))
        if(exists(stage)){
            // An interrupted attempt only leaves an alias of its exact
            // archive; unrelated data is never removed by this operation.
            if(!Files.isRegularFile(stage.toPath(),LinkOption.NOFOLLOW_LINKS)||!Files.isSameFile(stage.toPath(),source.toPath()))return false
        }else if(!linkArchive(source,stage))return false
        try{
            Files.move(stage.toPath(),target.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            sync(directory)
            return Files.isSameFile(source.toPath(),target.toPath())
        }catch(_:java.nio.file.AtomicMoveNotSupportedException){return false}
        finally{if(exists(stage)&&Files.isSameFile(stage.toPath(),source.toPath()))Files.deleteIfExists(stage.toPath())}
    }
    private fun ensureDirectory(dir:File,sync:(File)->Unit){
        val parent=checkNotNull(dir.parentFile)
        require(parent.isDirectory){"Private Creator directory is unavailable"}
        if(!dir.isDirectory){
            check(dir.mkdir()||dir.isDirectory){"Could not retain the published revision"}
        }
        // Persist even a directory created by a killed or competing task.
        sync(parent)
        normal(dir)
    }

    private fun matches(candidate:File,sha:String,maximum:Long,check:()->Unit):Boolean{
        check()
        if(!candidate.isFile)return false
        val extent=candidate.length()
        if(extent !in 1..maximum)return false
        val digest=MessageDigest.getInstance("SHA-256")
        candidate.inputStream().buffered().use{input->
            val block=ByteArray(128*1024);var total=0L
            while(true){
                check()
                val count=input.read(block)
                if(count<0)break
                if(count<=0||count>extent-total)return false
                digest.update(block,0,count)
                total+=count
            }
            return total==extent&&candidate.length()==extent&&P.hex(digest.digest())==sha
        }
    }

    /** The caller already checked the signed native publication receipt.
     * Stage privately by inode, validate exact bytes and native read-only
     * revision, then retain create-only. Interrupted work keeps at most one
     * unpublished stage per digest. */
    fun retainReadback(root:File,namespaceKey:String,sha:String,maximum:Long,check:()->Unit,
                       sync:(File)->Unit,inspect:(File)->Unit):File{
        require(maximum>0)
        val retained=archived(root,namespaceKey,sha)
        val directory=checkNotNull(retained.parentFile)
        check()
        ensureDirectory(checkNotNull(directory.parentFile),sync)
        ensureDirectory(directory,sync)
        val lockFile=normal(File(directory,sha+".lock"))
        val stage=normal(File(directory,sha+".pending"))
        return RandomAccessFile(lockFile,"rw").use{handle->
            val lock=handle.channel.tryLock()?:throw IOException("Published revision readback is already active")
            lock.use locked@{
                check()
                if(exists(retained)){
                    require(matches(retained,sha,maximum,check)){"Retained published bytes changed"}
                    inspect(retained)
                    check()
                    Files.deleteIfExists(stage.toPath())
                    sync(directory)
                    return@locked retained
                }
                // Restore an interrupted stage by its verified digest,
                // even if the working target already advanced.
                if(exists(stage)&&!matches(stage,sha,maximum,check))Files.delete(stage.toPath())
                if(!exists(stage)){
                    val live=working(root,namespaceKey)
                    require(live.isFile){"The exact signed publication is no longer available"}
                    // Linking before hashing prevents a replaced target path
                    // from swapping the verified file between check and save.
                    Files.createLink(stage.toPath(),live.toPath())
                    sync(directory)
                }
                if(!matches(stage,sha,maximum,check)){
                    Files.delete(stage.toPath());sync(directory)
                    throw IOException("The current target is not the independently reviewed publication")
                }
                inspect(stage)
                check()
                Files.createLink(retained.toPath(),stage.toPath())
                sync(directory)
                Files.delete(stage.toPath());sync(directory)
                check()
                retained
            }
        }
    }
}
