package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Same-process authored observations, not a document-provider capability.
 * Saving consumes no optimizer and creates no learning grant. */
internal object NexusPrivateRecognitionObservations {
    private val p=NexusCorpusProtocol
    private fun authority(c:Context)=c.packageName+".recognition-observations"
    fun owns(c:Context,uri:Uri)=uri.scheme=="content"&&uri.encodedAuthority==authority(c)
    private fun uri(c:Context,source:String,sha:String)=Uri.Builder().scheme("content").authority(authority(c))
        .appendPath("E08").appendPath(source).appendPath(sha).build()
    private fun file(c:Context,source:String,sha:String):File{
        require(p.sha.matches(source)&&p.sha.matches(sha))
        return File(c.noBackupFilesDir.canonicalFile,"e08-authored-observations/$source/$sha.json").also{require(it.absoluteFile==it&&it.canonicalFile==it)}
    }
    fun read(c:Context,uri:Uri,signal:CancellationSignal):ByteArray{
        require(owns(c,uri)&&uri.pathSegments.size==3&&uri.query==null&&uri.fragment==null)
        val source=uri.pathSegments[1];val sha=uri.pathSegments[2]
        require(this.uri(c,source,sha)==uri)
        val f=file(c,source,sha)
        val before=Files.readAttributes(f.toPath(),java.nio.file.attribute.BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
        require(before.isRegularFile&&before.size() in 1L..NexusRecognitionIntake.LABEL_LIMIT.toLong())
        signal.throwIfCanceled()
        val raw=f.inputStream().use{it.readNBytes(NexusRecognitionIntake.LABEL_LIMIT+1)}
        val after=Files.readAttributes(f.toPath(),java.nio.file.attribute.BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
        require(after.isRegularFile&&raw.size.toLong()==before.size()&&after.size()==before.size()&&after.fileKey()==before.fileKey()&&after.lastModifiedTime()==before.lastModifiedTime())
        require(p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))==sha)
        NexusRecognitionIntake.observations(source,raw)
        signal.throwIfCanceled();return raw
    }
    fun save(c:Context,source:String,text:String,signal:CancellationSignal):Pair<Uri,String>{
        val raw=p.utf8(text);NexusRecognitionIntake.observations(source,raw)
        val sha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw));val f=file(c,source,sha)
        val dir=checkNotNull(f.parentFile);require(dir.mkdirs()||dir.isDirectory)
        require(dir.canonicalFile==dir)
        signal.throwIfCanceled()
        if(!Files.exists(f.toPath(),LinkOption.NOFOLLOW_LINKS)){
            require(NexusPhoneBudget.spendable(dir)>=raw.size+8192L)
            val temp=File.createTempFile("observation-",".pending",dir)
            try{
                temp.outputStream().use{it.write(raw);it.fd.sync()}
                require(temp.setReadOnly());signal.throwIfCanceled()
                try{Os.link(temp.absolutePath,f.absolutePath)}
                catch(e:ErrnoException){if(e.errno!=OsConstants.EEXIST)throw e}
                val fd=Os.open(dir.absolutePath,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC,0)
                try{require(OsConstants.S_ISDIR(Os.fstat(fd).st_mode));Os.fsync(fd)}finally{Os.close(fd)}
            }finally{temp.delete()}
        }
        val ref=uri(c,source,sha)
        require(read(c,ref,signal).contentEquals(raw))
        return ref to sha
    }
}
