package com.asterion.nexus

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import org.json.JSONObject

/** Same-APK review source only; never an arbitrary file path or a write grant. */
internal object NexusPrivateReviewSource {
    private val P=NexusCorpusProtocol
    data class Binding(val kind:String,val key:String,val namespace:String,val profile:String,
                       val revision:String,val sha:String,val bytes:Long)
    fun uri(c:Context,b:Binding):Uri{
        validate(b)
        return Uri.Builder().scheme("content").authority(c.packageName+".native-review")
            .appendPath(b.kind).appendPath(b.key).appendPath(b.revision).appendPath(b.sha)
            .appendPath(b.bytes.toString()).appendQueryParameter("namespace",b.namespace)
            .appendQueryParameter("profile",b.profile).build()
    }
    fun parse(c:Context,uri:Uri):Binding{
        require(uri.scheme=="content"&&uri.authority==c.packageName+".native-review"&&uri.pathSegments.size==5)
        val p=uri.pathSegments
        return Binding(p[0],p[1],uri.getQueryParameter("namespace")?:error("Missing namespace"),
            uri.getQueryParameter("profile")?:error("Missing profile"),p[2],p[3],p[4].toLong()).also(::validate)
    }
    fun validate(b:Binding){
        require(b.kind in setOf("candidate","published","first","pack","integrated","knowledge")&&P.sha.matches(b.key)&&P.sha.matches(b.sha)&&P.sha.matches(b.revision)&&
            b.namespace.isNotBlank()&&b.namespace.length<=256&&b.profile.matches(Regex("[KE][0-9]{2}"))&&(b.kind in setOf("first","knowledge")||b.profile!="K07")&&b.bytes>0)
        if(b.kind=="first")require(b.profile in NexusFirstPlan.profiles&&b.key==P.digest(b.namespace))
        if(b.kind=="pack")require(b.profile in NexusExecutableStream.roles&&P.uuid.matches(b.namespace)&&b.bytes>=200)
        if(b.kind=="integrated")require(b.profile in NexusExecutableStream.roles&&b.key==b.sha&&P.uuid.matches(b.namespace))
        if(b.kind=="knowledge")require(b.profile.matches(Regex("K0[1-7]"))&&b.key==b.sha&&P.uuid.matches(b.namespace))
        if(b.kind=="published")require(b.key==P.digest(b.namespace))
    }
    fun file(c:Context,b:Binding):File{
        validate(b)
        if(b.kind=="integrated")return NexusIntegratedExecutables.file(c,b)
        if(b.kind=="knowledge")return NexusKnowledgeFiles.file(c,b)
        if(b.kind=="pack")return NexusExecutablePack.file(c,b)
        if(b.kind=="first")return checkNotNull(NexusFirstFiles.baseline(c,b.profile,b.namespace,b.revision,b.sha,b.bytes))
        if(b.kind=="published")return NexusPublishedRevisionStore.readback(
            File(c.noBackupFilesDir.canonicalFile,"nexus-native-creator"),b.key,b.sha,b.bytes)
        val dir=File(c.noBackupFilesDir,"nexus-e09-private-candidates").absoluteFile
        val file=File(dir,b.key+".asterion")
        require(dir.canonicalFile==dir&&file.canonicalFile==file&&file.isFile){"Private review file is unavailable"}
        return file
    }
    fun intent(c:Context,b:Binding,trust:JSONObject):Intent{
        val publicTrust=NexusNativeDocumentSession.validatedTrust(trust.toString())
        require(publicTrust.getJSONObject("trustedKeys").has(b.namespace))
        require(publicTrust.toString().toByteArray(Charsets.UTF_8).size<=256*1024)
        return Intent(c,NexusNativeAsterionActivity::class.java).setData(uri(c,b))
            .putExtra("reviewPublicTrust",publicTrust.toString())
            .putExtra("title",when(b.kind){"pack"->"Executable · "; "first"->"First edition · "; "candidate"->"Candidate · "; else->"Published file · "}+b.profile)
    }
    fun launch(c:Context,b:Binding,trust:JSONObject){
        val intent=intent(c,b,trust)
        if(c !is android.app.Activity)intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        c.startActivity(intent)
    }
}
/** Hash a single pinned descriptor, rewind it, and pass that same descriptor
 * to DocumentPackage.openEmbedded. No spooling or mutable URI is used. */
class NexusPrivateReviewProvider:ContentProvider(){
    override fun onCreate()=true
    private fun admitted(uri:Uri):Pair<Context,NexusPrivateReviewSource.Binding>{
        require(Binder.getCallingUid()==Process.myUid()){"Private native review is same-APK only"}
        val c=checkNotNull(context)
        return c to NexusPrivateReviewSource.parse(c,uri)
    }
    override fun getType(uri:Uri):String{admitted(uri);return "application/octet-stream"}
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor{
        val (_,b)=admitted(uri)
        val columns=projection?.map{it}?.toTypedArray()?:arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(columns).apply{addRow(columns.map{when(it){
            OpenableColumns.DISPLAY_NAME->b.profile+".asterion"
            OpenableColumns.SIZE->b.bytes
            else->null
        }})}
    }
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor=openFile(uri,mode,null)
    override fun openFile(uri:Uri,mode:String,signal:CancellationSignal?):ParcelFileDescriptor{
        val (c,b)=admitted(uri)
        if(mode!="r")throw FileNotFoundException("Private artifact is read-only")
        val fd=ParcelFileDescriptor.open(NexusPrivateReviewSource.file(c,b),ParcelFileDescriptor.MODE_READ_ONLY)
        try{
            val stat=android.system.Os.fstat(fd.fileDescriptor)
            require(android.system.OsConstants.S_ISREG(stat.st_mode)&&stat.st_size==b.bytes){"Private artifact extent changed"}
            val digest=MessageDigest.getInstance("SHA-256")
            ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd.fileDescriptor)).use{input->
                var total=0L;val buffer=ByteArray(128*1024)
                while(true){
                    signal?.throwIfCanceled()
                    if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Review cancelled")
                    val n=input.read(buffer);if(n<0)break
                    require(n>0&&n<=b.bytes-total){"Private artifact extent changed"}
                    digest.update(buffer,0,n);total+=n
                }
                require(total==b.bytes&&NexusCorpusProtocol.hex(digest.digest())==b.sha){"Private artifact hash changed"}
            }
            val after=android.system.Os.fstat(fd.fileDescriptor)
            require(after.st_size==stat.st_size&&after.st_ino==stat.st_ino&&after.st_dev==stat.st_dev&&
                after.st_mtime==stat.st_mtime){"Private artifact changed during readback"}
            android.system.Os.lseek(fd.fileDescriptor,0L,android.system.OsConstants.SEEK_SET)
            signal?.throwIfCanceled();return fd
        }catch(e:Throwable){fd.close();throw e}
    }
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
}
