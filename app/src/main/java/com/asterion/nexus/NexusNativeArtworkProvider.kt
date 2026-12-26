package com.asterion.nexus

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Activity-scoped actual artwork capture, never a new library or recognition
 * authority. The native input slot consumes the original stream and creates
 * its own byte-bound evidence. No preview, copied original, inferred tag or
 * temporary cloud account substitution is supplied by this provider. */
class NexusNativeArtworkProvider:ContentProvider(){
    private data class Metadata(val name:String,val mime:String,val bytes:Long,val modified:Long?)
    private data class Pin(val uri:Uri,val metadata:Metadata,val expectedSha:String?,val expectedMd5:String?,
                           val check:()->Unit,val live:()->Unit,val expires:Long,val location:NexusNativeReviewEvidence.Location,val sourceRevision:String?,val legacyKey:String,
                           val active:AtomicBoolean=AtomicBoolean(true),val claimed:AtomicBoolean=AtomicBoolean(false))
    companion object{
        private val pins=ConcurrentHashMap<String,Pin>()
        private val workers=ThreadPoolExecutor(2,2,30,TimeUnit.SECONDS,ArrayBlockingQueue<Runnable>(2)).apply{
            allowCoreThreadTimeOut(true)
        }
        private val permits=Semaphore(2,true)
        private const val LIFETIME=30L*60*1000
        internal fun accepts(types:Array<String>,mime:String):Boolean=
            mime.startsWith("image/")&&types.any{it=="image/*"||it==mime}
        private fun metadata(c:Context,uri:Uri,fallbackName:String):Metadata{
            val resolver=c.contentResolver
            val mime=resolver.getType(uri)?:throw IOException("Selected original has no media type")
            require(mime.startsWith("image/"))
            var name=fallbackName;var size=-1L;var modified:Long?=null
            // Last-modified is optional for general content providers.
            // A projection rejection can fall back to standard OpenableColumns;
            // security errors and unavailable originals are not hidden.
            val basic=arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
            val rows=try{resolver.query(uri,basic+DocumentsContract.Document.COLUMN_LAST_MODIFIED,null,null,null)}
                catch(_:IllegalArgumentException){resolver.query(uri,basic,null,null,null)}
            rows?.use{rows->
                if(rows.moveToFirst()){
                    fun column(key:String)=rows.getColumnIndex(key).takeIf{it>=0&&!rows.isNull(it)}
                    column(OpenableColumns.DISPLAY_NAME)?.let{name=rows.getString(it)}
                    column(OpenableColumns.SIZE)?.let{size=rows.getLong(it)}
                    column(DocumentsContract.Document.COLUMN_LAST_MODIFIED)?.let{modified=rows.getLong(it).takeIf{n->n>0}}
                }
            }
            require(size!=0L)
            return Metadata(name,mime,size,modified)
        }
        /** Capture only a current, selected content URI. Native recognition
         * retains the actual byte receipt, not a purported canonical tag. */
        @Synchronized internal fun pin(c:Context,uri:Uri,name:String):Uri{
            require(uri.scheme=="content"&&uri.authority!=c.packageName+".native-artwork")
            val app=c.applicationContext
            val initial=metadata(app,uri,name)
            val remote=if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)
                NexusCloudIdentity.selected(app,uri,requireChecksum=false)else null
            val registered=if(uri.authority==app.packageName+".library")
                NexusLibraryProvider.selectedOriginal(app,uri)else null
            val bytes=remote?.bytes?:registered?.length?:initial.bytes
            require(bytes!=0L)
            if(initial.bytes>0&&bytes>0)require(initial.bytes==bytes)
            val fixed=initial.copy(bytes=bytes)
            val cloud=remote?.let{FgTeraboxClient.forScope(app,it.account)}
            fun live(){if(remote!=null)checkNotNull(cloud).requireScope(remote.account)}
            fun check(){
                live()
                if(remote!=null){
                    require(remote==NexusCloudOperations.inspect(app,remote.account,remote.path)){
                        "Selected cloud original changed during native input capture"
                    }
                }else if(registered!=null){
                    val current=NexusLibraryProvider.selectedOriginal(app,uri)
                    require(current.sha256==registered.sha256&&current.locationId==registered.locationId&&current.length==registered.length)
                }else{
                    val current=metadata(app,uri,name)
                    require(current.mime==initial.mime&&current.bytes==initial.bytes&&current.modified==initial.modified){
                        "Selected document changed during native input capture"
                    }
                }
            }
            check()
            val now=SystemClock.elapsedRealtime()
            for((id,pin) in pins)if(!pin.active.get()||pin.expires<now){pin.active.set(false);pins.remove(id,pin)}
            require(pins.size<32){"Too many active original input selections"}
            val id=UUID.randomUUID().toString()
            // Distinguish the exact selected location as well as the content.
            // Retain a digest rather than a provider URI or account credential.
            val location=org.json.JSONObject().put("uri",uri.toString())
                .put("registeredLocation",registered?.locationId?:org.json.JSONObject.NULL)
                .put("cloudAccount",remote?.account?:org.json.JSONObject.NULL)
                .put("cloudFileId",remote?.fsId?:org.json.JSONObject.NULL)
                .put("cloudPath",remote?.path?:org.json.JSONObject.NULL)
            val legacyKey=NexusNativeRecognitionReview.digest(location)
            val exactLocation=NexusNativeReviewEvidence.selected(app,uri,registered,remote)
            val device=if(exactLocation.kind=="device-tree")NexusCorpusDevice.stat(app,exactLocation.scope,exactLocation.identity)else null
            if(device!=null)require(device.bytes==fixed.bytes&&device.mime==fixed.mime&&
                device.modified== (fixed.modified?:-1L)){"Selected device document revision changed"}
            val sourceRevision=exactLocation.revision(bytes,fixed.mime,fixed.modified,remote?.md5,remote?.path)
            fun exactCheck(){
                check()
                if(device!=null)require(NexusCorpusDevice.stat(app,exactLocation.scope,exactLocation.identity)==device){
                    "Selected device source revision changed during capture"
                }
            }
            exactCheck()
            pins[id]=Pin(uri,fixed,registered?.sha256,remote?.md5?.takeIf{it.isNotEmpty()},::exactCheck,::live,now+LIFETIME,exactLocation,sourceRevision,legacyKey)
            return Uri.parse("content://"+app.packageName+".native-artwork/"+id)
        }
        /** Explicit owner review only: hash the same scoped original stream
         * using its provider revision/permission checks. Ordinary Library
         * reading never enters this verification path. */
        internal fun reviewOriginal(c:Context,uri:Uri,name:String,maximum:Long,signal:CancellationSignal):NexusNativeRecognitionReview.Original{
            require(maximum>0)
            signal.throwIfCanceled()
            val capture=pin(c,uri,name)
            try{
                val admitted=checkNotNull(pins[checkNotNull(capture.lastPathSegment)])
                require(admitted.metadata.bytes<=maximum){"Original exceeds authorized review read budget"}
                val fd=c.contentResolver.openFileDescriptor(capture,"r",signal)?:throw IOException("Original review capture unavailable")
                val hash=MessageDigest.getInstance("SHA-256")
                var total=0L
                ParcelFileDescriptor.AutoCloseInputStream(fd).use{input->
                    val block=ByteArray(64*1024)
                    while(true){
                        signal.throwIfCanceled()
                        val n=input.read(block)
                        if(n<0)break
                        require(n>0&&n.toLong()<=maximum-total){"Original exceeds authorized review read budget"}
                        hash.update(block,0,n);total+=n
                    }
                    fd.checkError()
                }
                signal.throwIfCanceled();admitted.check()
                require(total>0&&(admitted.metadata.bytes<0||admitted.metadata.bytes==total)){"Original extent changed"}
                val sha=hash.digest().joinToString(""){ "%02x".format(it.toInt() and 255) }
                require(admitted.expectedSha==null||admitted.expectedSha==sha){"Registered original hash changed"}
                return NexusNativeRecognitionReview.Original(admitted.location.key,sha,total,admitted.location,admitted.sourceRevision,admitted.legacyKey)
            }finally{revoke(capture)}
        }
        /** Initial Review already streamed and verified the exact original.
         * For the same live cloud object, checksum, bytes and source
         * revision, reuse that byte receipt; ordinary document timestamps
         * and unverified checksums are not enough to skip the byte check. */
        internal fun revalidateReviewOriginal(c:Context,uri:Uri,name:String,maximum:Long,
                prior:NexusNativeRecognitionReview.Original,signal:CancellationSignal):NexusNativeRecognitionReview.Original{
            signal.throwIfCanceled()
            if(prior.location?.kind=="terabox"&&prior.sourceRevision!=null){
                val capture=pin(c,uri,name)
                try{
                    val current=checkNotNull(pins[capture.lastPathSegment])
                    current.check();signal.throwIfCanceled()
                    require(current.location==prior.location&&current.location.key==prior.sourceKey&&
                        current.sourceRevision==prior.sourceRevision&&current.metadata.bytes==prior.bytes&&prior.bytes<=maximum){
                        "Selected cloud original changed; reopen review"
                    }
                    if(current.expectedMd5?.matches(Regex("[a-f0-9]{32}"))==true&&current.legacyKey==prior.legacyKey)return prior
                }finally{revoke(capture)}
            }
            return reviewOriginal(c,uri,name,maximum,signal)
        }
        internal fun isActive(uri:Uri):Boolean{
            val pin=pins[uri.lastPathSegment]?:return false
            return pin.active.get()&&SystemClock.elapsedRealtime()<=pin.expires
        }
        internal fun revoke(uri:Uri){
            val id=uri.lastPathSegment?:return
            pins.remove(id)?.active?.set(false)
        }
        private fun current(pin:Pin){
            if(!pin.active.get()||SystemClock.elapsedRealtime()>pin.expires)throw IOException("Artwork input selection expired or was closed")
            pin.live()
        }
    }
    override fun onCreate()=context!=null
    private fun resolve(uri:Uri):Pin{
        require(Binder.getCallingUid()==Process.myUid()&&uri.authority==checkNotNull(context).packageName+".native-artwork"&&
            uri.pathSegments.size==1&&uri.encodedQuery==null&&uri.fragment==null)
        val pin=pins[uri.lastPathSegment]?:throw FileNotFoundException("Artwork input selection unavailable")
        current(pin);return pin
    }
    override fun getType(uri:Uri)=resolve(uri).metadata.mime
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor{
        val value=resolve(uri).metadata
        val columns=projection?.map{it}?.toTypedArray()?:arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(columns,1).apply{
            addRow(columns.map{when(it){OpenableColumns.DISPLAY_NAME->value.name;OpenableColumns.SIZE->value.bytes.takeIf{n->n>=0};else->null}}.toTypedArray())
        }
    }
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor=openFile(uri,mode,null)
    override fun openFile(uri:Uri,mode:String,signal:CancellationSignal?):ParcelFileDescriptor{
        if(mode!="r")throw FileNotFoundException("Artwork capture is read-only")
        val pin=resolve(uri)
        if(!pin.claimed.compareAndSet(false,true))throw FileNotFoundException("Choose the original again for another capture")
        if(!permits.tryAcquire()){
            pin.claimed.set(false);throw FileNotFoundException("Native original capture capacity is busy")
        }
        var original:ParcelFileDescriptor?=null
        try{
            signal?.throwIfCanceled();current(pin);pin.check()
            original=checkNotNull(context).contentResolver.openFileDescriptor(pin.uri,"r",signal)
                ?:throw IOException("Selected original unavailable")
            val source=checkNotNull(original)
            if(pin.metadata.bytes>=0&&source.statSize>=0)require(source.statSize==pin.metadata.bytes)
            return NexusSequentialSource.openVerified(workers,source,pin.metadata.bytes,pin.expectedSha,pin.expectedMd5,signal,
                {current(pin)},pin.check,{
                    revoke(uri);permits.release()
                }).also{original=null}
        }catch(e:Exception){
            try{original?.close()}finally{revoke(uri);permits.release()}
            throw FileNotFoundException("Exact artwork capture unavailable").also{it.initCause(e)}
        }
    }
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException("Read-only artwork")
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException("Read-only artwork")
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException("Read-only artwork")
}
