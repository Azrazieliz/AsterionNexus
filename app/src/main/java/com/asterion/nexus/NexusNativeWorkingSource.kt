package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.Os
import android.util.AtomicFile
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest

/** URI-backed copy-on-write admission. A portable original never grants a
 * writable descriptor. The installed SDK accepts a File for prepared writes:
 * use only the independently admitted private branch, never a provider path.
 * Commit point = no-replace link of the synced, reopened signed branch. The
 * original and a source locator survive interruption and native rollback. */
internal object NexusNativeWorkingSource {
    private val p=NexusCorpusProtocol
    private const val MAX_PIN=64*1024
    private fun root(c:Context)=File(c.noBackupFilesDir,"nexus-working-sources").also{
        check(it.isDirectory||it.mkdirs()||it.isDirectory)
    }
    private fun ledger(c:Context,f:File)=AtomicFile(File(root(c),p.digest(f.name)+".json"))
    @Synchronized private fun read(record:AtomicFile):JSONObject?=try{
        record.openRead().use{input->
            require(input.channel.size() in 1..MAX_PIN.toLong())
            val value=JSONObject(input.readBytes().toString(Charsets.UTF_8))
            val pin=value.getJSONObject("pin")
            require(value.getString("digest")==p.digest(pin)){"Working source receipt changed"}
            pin
        }
    }catch(e:FileNotFoundException){if(record.baseFile.exists())throw e else null}

    internal fun requireSame(previous:JSONObject?,selected:JSONObject){
        require(previous==null||p.same(previous,selected)){
            "A different URI or byte revision is already bound to this working package; no replacement was made"
        }
    }
    @Synchronized private fun remember(record:AtomicFile,pin:JSONObject){
        val previous=read(record)
        requireSame(previous,pin)
        if(previous!=null)return
        val bytes=p.utf8(JSONObject().put("pin",pin).put("digest",p.digest(pin)).toString())
        require(bytes.size<=MAX_PIN)
        val output=record.startWrite()
        try{output.write(bytes);record.finishWrite(output)}
        catch(t:Throwable){record.failWrite(output);throw t}
        requireSame(checkNotNull(read(record)),pin)
    }

    // SAF listings can still supply a tb:/, tb2: or size-only tb3: locator.
    // Keep the selected grant verbatim. Never manufacture a new URI or treat
    // today's metadata as evidence of an older, unobserved object identity.
    internal fun cloudRecord(bound:NexusViewerOriginalPin.Bound)=JSONObject()
        .put("account",bound.account).put("path",bound.revision.path)
        .put("fsId",bound.revision.objectId).put("modified",bound.revision.modified)
        .put("bytes",bound.revision.size).put("md5",bound.md5)

    internal fun requireCloud(pin:JSONObject,observed:JSONObject?){
        if(observed==null&&!pin.has("cloudRevision"))return
        val recorded=pin.optJSONObject("cloudRevision")
        require(recorded!=null&&observed!=null&&observed.getLong("bytes")==pin.getLong("bytes")&&
            p.same(recorded,observed)){"Original cloud revision changed or was never captured"}
    }

    private fun cloud(c:Context,uri:Uri,signal:CancellationSignal):JSONObject?{
        if(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY||
            FgTeraboxDocumentsProvider.revisionForUri(uri)!=null)return null
        signal.throwIfCanceled()
        val hint=FgTeraboxDocumentsProvider.sizeHint(uri)
        require(hint>=0||android.provider.DocumentsContract.getDocumentId(uri).startsWith("tb:/"))
        val client=FgTeraboxDocumentsProvider.clientForUri(c,uri)
        val scope=client.metadataScope()
        val path=FgTeraboxDocumentsProvider.cloudPath(uri)
        client.requireScope(scope)
        val row=client.fileDetails(path)
        signal.throwIfCanceled()
        client.requireScope(scope)
        return cloudRecord(NexusViewerOriginalPin().bind(scope,path,hint,null,row))
    }

    /** Pre-link crash: a pin alone is not an admitted file. Retry rechecks
     * the selected URI, independent SHA and actual native baseline. A linked
     * file is never silently retargeted or reset to an earlier revision. */
    fun adopt(c:Context,uri:Uri,dest:File,profile:String,namespace:String,baseline:String,
              signal:CancellationSignal,inspect:(File)->Unit):File{
        val dir=File(c.filesDir,"asterion-documents").canonicalFile
        require(uri.scheme=="content"&&!uri.authority.isNullOrBlank()&&
            dest==File(dir,NexusNativeMigration.exactWorkingName(profile,baseline))&&dest.canonicalFile==dest)
        val lock=File(root(c),p.digest(dest.name)+".lock")
        RandomAccessFile(lock,"rw").use{owner->
            val held=owner.channel.tryLock()?:throw IOException("Working package admission is busy")
            held.use{
                val existing=dest.exists()
                if(existing)inspect(dest)
                val max=if(existing)dest.length() else dir.usableSpace/2
                require(max>0){"Insufficient working-package space or invalid working file"}
                // A new URI selection is always read, even when the expected
                // filename exists. An existing signed file is not URI proof.
                val tmp=if(existing)null else File.createTempFile("native-source-", ".part",dir)
                try{
                    val record=ledger(c,dest)
                    val previous=read(record)
                    val observed=cloud(c,uri,signal)
                    if(previous!=null&&observed!=null)requireCloud(previous,observed)
                    val md5=observed?.getString("md5")?.takeIf{it.isNotEmpty()}?.let{MessageDigest.getInstance("MD5")}
                    val digest=MessageDigest.getInstance("SHA-256")
                    var total=0L
                    val fd=c.contentResolver.openFileDescriptor(uri,"r",signal)
                        ?:throw IOException("Selected original unavailable")
                    ParcelFileDescriptor.AutoCloseInputStream(fd).use{input->
                        signal.setOnCancelListener{runCatching{input.close()}}
                        try{
                            tmp?.let{FileOutputStream(it)}.use{output->
                                val block=ByteArray(128*1024)
                                while(true){
                                    signal.throwIfCanceled()
                                    val n=input.read(block)
                                    if(n<0)break
                                    require(n>0&&n<=max-total){"Working package exceeds admitted extent"}
                                    digest.update(block,0,n);md5?.update(block,0,n)
                                    output?.write(block,0,n);total+=n
                                }
                                fd.checkError()
                                output?.fd?.sync()
                            }
                        }finally{signal.setOnCancelListener(null)}
                    }
                    if(md5!=null)require(p.hex(md5.digest())==checkNotNull(observed).getString("md5")){
                        "Cloud original checksum changed"
                    }
                    val sha=p.hex(digest.digest())
                    val branch=tmp?:dest
                    branch.inputStream().use{NexusVerifiedNativeExport.transfer(it,null,total,sha,signal::throwIfCanceled)}
                    if(!existing)inspect(branch)
                    val pin=JSONObject().put("version",1).put("profile",profile).put("namespace",namespace)
                        .put("baseline",baseline).put("uri",uri.toString()).put("bytes",total).put("sha256",sha)
                    if(observed!=null){
                        pin.put("cloudRevision",observed)
                        requireCloud(pin,cloud(c,uri,signal))
                    }
                    signal.throwIfCanceled()
                    val previouslyBound=previous!=null
                    try{
                        remember(record,pin)
                        if(tmp!=null){
                            signal.throwIfCanceled()
                            Os.link(tmp.path,dest.path)
                        }
                    }catch(error:Throwable){
                        // Do not remove a prior pin, an admitted document or
                        // an independently published target on EEXIST.
                        if(!previouslyBound&&!dest.exists())record.delete()
                        throw error
                    }
                    return dest
                }finally{tmp?.delete()}
            }
        }
    }

    // Old detached local work has no URI receipt. Preserve it, without
    // representing it as a bound original or assuming a replacement URI.
    fun source(c:Context,f:File,namespace:String,revision:String):Uri?{
        val pin=read(ledger(c,f))?:return null
        val profile=pin.getString("profile")
        val expected=File(File(c.filesDir,"asterion-documents").canonicalFile,
            NexusNativeMigration.exactWorkingName(profile,revision))
        require(f==expected&&f.canonicalFile==f&&f.isFile&&pin.getInt("version")==1&&
            pin.getString("namespace")==namespace&&pin.getString("baseline")==revision&&
            pin.getLong("bytes")>0&&p.sha.matches(pin.getString("sha256"))){"Working source binding unavailable"}
        return Uri.parse(pin.getString("uri")).also{require(it.scheme=="content"&&!it.authority.isNullOrBlank())}
    }

    /** Owner-requested recheck, not an implicit refresh of a historical
     * branch. An unversioned grant also needs its original cloud receipt. */
    fun verify(c:Context,f:File,namespace:String,revision:String,selected:Uri,signal:CancellationSignal):String{
        require(source(c,f,namespace,revision)==selected){"Select the exact originally linked document"}
        val receipt=checkNotNull(read(ledger(c,f)))
        val observed=cloud(c,selected,signal)
        requireCloud(receipt,observed)
        val hash=receipt.getString("sha256")
        val fd=c.contentResolver.openFileDescriptor(selected,"r",signal)
            ?:throw IOException("Original document unavailable")
        ParcelFileDescriptor.AutoCloseInputStream(fd).use{input->
            signal.setOnCancelListener{runCatching{input.close()}}
            try{
                NexusVerifiedNativeExport.transfer(input,null,receipt.getLong("bytes"),hash,signal::throwIfCanceled)
                fd.checkError()
            }finally{signal.setOnCancelListener(null)}
        }
        if(observed!=null)requireCloud(receipt,cloud(c,selected,signal))
        return hash
    }

    fun pin(c:Context,f:File,namespace:String,revision:String):String?{
        source(c,f,namespace,revision)?:return null
        return p.digest(checkNotNull(read(ledger(c,f))))
    }
}
