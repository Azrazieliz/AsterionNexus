package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import androidx.lifecycle.ViewModel
import java.io.BufferedInputStream
import java.io.InterruptedIOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

internal enum class NexusCopyChoice { OPEN, ACTIONS }

/** One Android picker result, not a watched folder or a permanent grant.
 * The owner sees a measurement before approving anything. Registration
 * rereads that same local selection through the normal atomic Library intake. */
internal class NexusLocalFile:ViewModel(){
    sealed interface Step
    class Picker:Step
    class Progress(val signal:CancellationSignal,val copying:Boolean,val done:Long=0L,
                   val total:Long=-1L,val committing:Boolean=false):Step
    class Review(val uri:Uri,val source:NexusPhoneUpload.Document,val stat:Long,
                 val bytes:Long,val sha:String,val mime:String):Step
    class Package(val uri:Uri,val source:NexusPhoneUpload.Document):Step
    class Saved(val item:NexusRegistry.Item):Step
    class Problem(val detail:String):Step

    private val io=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val current=MutableStateFlow<Step?>(null)
    val state:StateFlow<Step?> get()=current
    private var attached=false

    @Synchronized fun attach(interrupted:Boolean){
        if(attached)return
        attached=true
        if(interrupted)current.value=Problem("Nexus restarted. Check On this phone before adding the file again. No selection was replayed.")
    }

    @Synchronized fun pick():Boolean{
        if(!attached||current.value!=null)return false
        current.value=Picker()
        return true
    }
    @Synchronized fun chosen(context:Context,uri:Uri?){
        if(current.value !is Picker)return
        if(uri==null)current.value=null else launch(context.applicationContext,uri,null)
    }
    @Synchronized fun approve(context:Context,review:Review){
        if(current.value===review)launch(context.applicationContext,review.uri,review)
    }
    @Synchronized fun dismiss(step:Step):Boolean{
        val now=current.value
        if(now is Progress){
            if(now.committing||step !is Progress||now.signal!==step.signal)return false
            current.value=null
            now.signal.cancel()
        }else{
            if(now!==step)return false
            current.value=null
        }
        return true
    }
    @Synchronized fun supersede(){
        val now=current.value?:return
        // An approved copy owns its result even if a notification takes
        // over the screen. An unapproved selection never follows that route.
        if(now !is Saved && !(now is Progress && now.copying))dismiss(now)
    }
    @Synchronized override fun onCleared(){
        attached=false
        current.value?.let{dismiss(it)}
        io.cancel()
    }

    @Synchronized private fun progress(signal:CancellationSignal,done:Long,total:Long,commit:Boolean=false){
        val now=current.value as? Progress
        if(now==null||now.signal!==signal||now.committing)throw InterruptedIOException()
        current.value=Progress(signal,now.copying,done,total,commit)
    }
    @Synchronized private fun finish(signal:CancellationSignal,result:Step){
        if((current.value as? Progress)?.signal===signal)current.value=result
    }

    private fun launch(app:Context,uri:Uri,approved:Review?){
        val signal=CancellationSignal()
        current.value=Progress(signal,approved!=null,total=approved?.bytes?:-1L)
        io.launch{
            val result=try{read(app,uri,signal,approved)}
            catch(_:SecurityException){Problem("File access expired. Choose the local file again.")}
            catch(_:Space){Problem("Free space on the phone for a private copy, then choose the file again.")}
            catch(_:NexusPhoneUpload.Refused){Problem("Choose a complete, nonempty file from Internal storage, Downloads or an SD card.")}
            catch(_:Exception){
                Problem(if(approved!=null)"Couldn’t confirm the saved copy. Check On this phone, access and free space before trying again."
                    else "Couldn’t verify this local file. Check its name, size and access, then choose it again.")
            }
            finish(signal,result)
        }
    }

    private fun read(app:Context,uri:Uri,signal:CancellationSignal,approved:Review?):Step{
        fun checkOpen(){
            if(signal.isCanceled||Thread.currentThread().isInterrupted)throw InterruptedIOException()
        }
        fun room(bytes:Long){
            if(bytes>NexusPhoneBudget.spendable(app.filesDir))throw Space()
        }
        checkOpen()
        val doc=NexusPhoneUpload.document(app,uri,signal)
        check(safeName(doc.name))
        if(approved!=null)check(approved.uri==uri&&approved.source==doc)
        val mime=NexusFileOpen.resolveMime(doc.mime,doc.name)
        val fd=checkNotNull(app.contentResolver.openFileDescriptor(uri,"r",signal))
        return ParcelFileDescriptor.AutoCloseInputStream(fd).buffered().use{input->
            val stat=fd.statSize
            val expected=extent(doc,stat)
            fun validate(){
                checkOpen()
                check(fd.statSize==stat&&NexusPhoneUpload.document(app,uri,signal)==doc)
                checkOpen()
            }
            if(packageOnly(doc.name,mime,input)){
                check(approved==null)
                validate()
                return@use Package(uri,doc)
            }
            if(approved==null){
                val limit=NexusPhoneBudget.spendable(app.filesDir)
                if(limit<=0L||expected!=null&&expected>limit)throw Space()
                val (bytes,sha)=NexusPhoneUpload.measureDocument(input,expected,limit,{signal.isCanceled}){done,total->
                    room(done)
                    progress(signal,done,total)
                }
                validate()
                return@use Review(uri,doc,stat,bytes,sha,mime)
            }
            check(stat==approved.stat&&mime==approved.mime&&(expected==null||approved.bytes==expected))
            room(approved.bytes)
            // The Reader already has a strict, EOF-gated stream. The final
            // progress transition and Stop compete for the same ticket. After
            // that point only the Registry can report success or failure.
            val source=NexusReaderBooks.Bounded(input,approved.bytes,::checkOpen,{done->
                room(approved.bytes-done)
                progress(signal,done,approved.bytes)
            }){
                validate()
                progress(signal,approved.bytes,approved.bytes,commit=true)
            }
            Saved(NexusRegistry(app).ingest(source,doc.name,mime,"document","device",
                uri.toString(),approved.bytes,approved.sha))
        }
    }

    private class Space:Exception()
    companion object{
        // Registry labels must not silently clip or rename a picked original.
        internal fun safeName(name:String)=name.length<=256&&name.trim()==name&&NexusNavigationFrame.validQuery(name)&&
            NexusPhoneUpload.displayable(name)&&'/' !in name&&'\\' !in name&&name!="."&&name!=".."
        internal fun extent(doc:NexusPhoneUpload.Document,stat:Long):Long?{
            check(stat>=-1L&&doc.bytes>=-1L&&stat!=0L&&doc.bytes!=0L)
            check(stat>=0L||doc.origin!=NexusPhoneUpload.Origin.DOWNLOAD_ROW)
            check(stat<0L||doc.bytes<0L||stat==doc.bytes)
            return stat.takeIf{it>0}?:doc.bytes.takeIf{it>0}
        }
        internal fun packageOnly(name:String,mime:String,input:BufferedInputStream):Boolean{
            if(NexusAsterionPackage.supports(name,mime)||NexusAsterionPackage.wire(input)!=null)return true
            // Do not downgrade an unknown or truncated Asterion wire version
            // to a shareable document merely because its suffix was changed.
            input.mark(9)
            return try{
                "ASTERION".all{input.read()==it.code}&&input.read().let{it in 0..31&&it!=9&&it!=10&&it!=13}
            }finally{input.reset()}
        }
    }
}
