package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONArray
import java.io.*
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** Temporary, exact selected archive access. Direct SAF originals are not
 * imported to the permanent media registry simply to extract them. */
internal object NexusArchiveSource {
    data class Selection(val uri:Uri,val title:String,val mime:String,val sha:String,val bytes:Long,
                         val binding:String,val registered:NexusRegistry.Item?)
    class Lease(val selection:Selection,val file:File,private val live:()->Unit,
                private val boundary:()->Unit,private val release:()->Unit):Closeable{
        fun verifyCurrent(stop:AtomicBoolean){
            checkpoint(stop);live();boundary()
            check(NexusOriginalStore.matches(file,selection.bytes,selection.sha,
                java.util.function.LongConsumer{checkpoint(stop)})){"Selected original changed"}
            checkpoint(stop);live();boundary()
        }
        fun authority(stop:AtomicBoolean){checkpoint(stop);live()}
        override fun close(){release()}
    }
    fun checkpoint(stop:AtomicBoolean){
        if(stop.get()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Extraction cancelled")
    }
    @JvmStatic fun deviceGrant(c:Context,uri:Uri):Boolean{
        if(uri.scheme!="content"||uri.authority==FgTeraboxDocumentsProvider.AUTHORITY||
            uri.authority==c.packageName+".library"||!DocumentsContract.isDocumentUri(c,uri))return false
        return runCatching{c.contentResolver.persistedUriPermissions.any{p->
            p.isReadPermission&&(p.uri==uri||
                p.uri.authority==uri.authority&&DocumentsContract.isTreeUri(p.uri)&&
                DocumentsContract.isTreeUri(uri)&&DocumentsContract.getTreeDocumentId(p.uri)==DocumentsContract.getTreeDocumentId(uri))
        }}.getOrDefault(false)
    }
    private fun temp(c:Context,bytes:Long):File{
        check(bytes>0&&bytes<=maxOf(0L,c.cacheDir.usableSpace-64L*1024*1024)){"Insufficient working space for the original archive"}
        return File.createTempFile("nexus-archive-source-",".part",c.cacheDir)
    }
    private fun hex(bytes:ByteArray)=NexusCorpusProtocol.hex(bytes)
    @JvmStatic fun open(c:Context,uri:Uri,title:String,mime:String,stop:AtomicBoolean):Lease{
        checkpoint(stop)
        if(NexusArchiveOperation.available(c,uri)){
            val item=NexusLibraryProvider.selectedOriginal(c,uri)
            val processing=NexusCloudRetention.processingFile(c,item,stop::get)
            val selection=Selection(uri,title,mime,item.sha256,item.length,
                JSONArray(listOf("registry",item.locationId,item.sourceKind,item.accountKey,item.sha256)).toString(),item)
            return Lease(selection,processing.file,{
                val actual=NexusLibraryProvider.selectedOriginal(c,uri)
                check(actual.locationId==item.locationId&&actual.sha256==item.sha256&&actual.length==item.length){"Selected archive location changed"}
                if(item.sourceKind=="cloud-verified")FgTeraboxClient.forScope(c,item.accountKey).requireScope(item.accountKey)
            },{NexusCloudRetention.requireProcessingSource(c,item)},processing::close)
        }
        if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
            val expected=NexusCloudIdentity.selected(c,uri)
            val file=temp(c,expected.bytes)
            try{
                val item=FileOutputStream(file).use{out->
                    NexusCloudIdentity.verifySelectedTo(c,uri,title,mime,expected,out,stop::get){_,_->}
                        .also{out.fd.sync()}
                }
                check(NexusOriginalStore.matches(file,item.length,item.sha256)){"Temporary archive readback failed"}
                val selection=Selection(uri,title,mime,item.sha256,item.length,
                    JSONArray(listOf("terabox",expected.account,expected.fsId,expected.path,expected.md5)).toString(),item)
                return Lease(selection,file,{
                    FgTeraboxClient.forScope(c,expected.account).requireScope(expected.account)
                },{check(NexusCloudIdentity.selected(c,uri)==expected){"Selected cloud archive changed"}},{file.delete()})
            }catch(e:Throwable){file.delete();throw e}
        }
        check(deviceGrant(c,uri)){"Reopen the original through its retained device-folder or document permission"}
        val revision=NexusDeviceRevision.read(c,uri)?:error("The selected device archive revision cannot be established")
        val file=temp(c,revision.size())
        try{
            val hash=MessageDigest.getInstance("SHA-256")
            var count=0L
            val buffer=ByteArray(256*1024)
            (c.contentResolver.openInputStream(uri)?:throw IOException("Selected device archive unavailable")).use{input->
                FileOutputStream(file).use{out->
                    while(true){
                        checkpoint(stop)
                        val n=input.read(buffer);if(n<0)break
                        check(n>0&&n<=revision.size()-count){"Device archive extent changed"}
                        out.write(buffer,0,n);hash.update(buffer,0,n);count+=n
                    }
                    out.fd.sync()
                }
            }
            val sha=hex(hash.digest())
            check(count==revision.size()&&NexusDeviceRevision.read(c,uri)==revision&&
                NexusOriginalStore.matches(file,count,sha)){"Selected device archive changed"}
            val selection=Selection(uri,title,mime,sha,count,revision.identity(),null)
            return Lease(selection,file,{
                check(deviceGrant(c,uri)&&NexusDeviceRevision.read(c,uri)==revision){"Selected device archive permission or revision changed"}
            },{check(NexusDeviceRevision.read(c,uri)==revision){"Selected device archive changed"}},{file.delete()})
        }catch(e:Throwable){file.delete();throw e}
    }
    fun same(expected:Selection,actual:Selection):Boolean=expected.uri==actual.uri&&
        expected.binding==actual.binding&&expected.sha==actual.sha&&expected.bytes==actual.bytes
}
