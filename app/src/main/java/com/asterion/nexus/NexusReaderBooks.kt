package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.text.format.Formatter
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicInteger

/** Allow the book currently in Reader to reach the existing translation panel.
 * Opening a device file is NOT consent to import it, or to start a language job. */
internal object NexusReaderBooks {
    private const val READING=0
    private const val STOPPED=1
    private const val COMMITTING=2

    private fun active(a:Activity)=!a.isFinishing && !a.isDestroyed

    internal fun editionNotice(comic:Boolean)=if(comic)
        "Verified speech-only lettering is published automatically as an ordered English ZIP. Private drafts are never reading editions."
    else "Verified English reading editions are published automatically; private drafts stay hidden."

    @JvmStatic fun open(a:Activity,uri:Uri,title:String,mime:String,device:NexusDeviceRevision?,
                        cloud:String?,gate:NexusReaderRevisionGate,worker:ExecutorService){
        if(!active(a) || !NexusBookIndex.supported(mime))return
        if(NexusArchiveOperation.available(a,uri)){
            NexusTranslationPanel(a,uri).show()
            return
        }
        val notice="Nexus indexes and automatically prepares verified English from Japanese, Korean or Chinese. "+
            editionNotice(NexusComicEdition.supports(mime))
        if(cloud!=null){
            // Carry the actual reader binding into the verification action.
            // A bound URI may include an observed checksum. Never strip
            // that evidence by rebuilding an ID-only path, or reopen an
            // old unversioned path as its latest occupant.
            val selected=runCatching{
                NexusPlaybackHistory.boundCloudUri(uri,NexusPlaybackHistory.Binding("cloud",cloud))
            }.getOrNull()
            if(selected==null){unavailable(a,"Reopen this book from its current TeraBox folder.");return}
            AlertDialog.Builder(a).setTitle("Verify this TeraBox book?")
                .setMessage(title+"\n\nVerification can read the entire selected file. "+notice)
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Verify and index"){_,_->
                    if(active(a))NexusCloudActions.withVerifiedOriginal(a,selected,title,mime){item->
                        NexusTranslationPanel(a,NexusLibraryProvider.uriForItem(a,item)).show()
                    }
                }.show()
            return
        }
        addDevice(a,uri,title,mime,device,gate,worker,notice,false)
    }

    /** A large unregistered TXT needs a retained original, not just
     * a live metadata observation. Entry is always an explicit action.
     * Reuse the exact cloud verification or device import and private book index. */
    @JvmStatic fun prepareText(a:Activity,uri:Uri,title:String,device:NexusDeviceRevision?,
                               cloud:String?,gate:NexusReaderRevisionGate,worker:ExecutorService){
        if(!active(a))return
        if(cloud!=null){
            val selected=runCatching{
                NexusPlaybackHistory.boundCloudUri(uri,NexusPlaybackHistory.Binding("cloud",cloud))
            }.getOrNull()
            if(selected==null){unavailable(a,"Reopen this book from its current TeraBox folder.");return}
            AlertDialog.Builder(a).setTitle("Prepare reading pages?")
                .setMessage(title+"\n\nNexus may read all of the selected TeraBox file to verify it. "+
                    "Reading pages are prepared privately without pinning a full copy.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Prepare pages"){_,_->
                    if(active(a)&&!gate.replaced())NexusCloudActions.withVerifiedOriginal(a,selected,title,"text/plain"){item->
                        if(active(a)&&!gate.replaced()&&NexusFileOpen.openNative(a,NexusLibraryProvider.uriForItem(a,item),
                                item.mime,item.displayName,-1L))a.finish()
                    }
                }.show()
            return
        }
        addDevice(a,uri,title,"text/plain",device,gate,worker,
            "The private index prepares reading pages and automatically prepares English from Japanese, Korean or Chinese. "+editionNotice(false),true)
    }

    private fun addDevice(a:Activity,uri:Uri,title:String,mime:String,device:NexusDeviceRevision?,
                          gate:NexusReaderRevisionGate,worker:ExecutorService,notice:String,reading:Boolean){
        if(device==null || gate.replaced()){
            unavailable(a,"Reopen the original from a connected folder or import a copy into Library first.")
            return
        }
        AlertDialog.Builder(a).setTitle("Add this book to Library?")
            .setMessage(title+" · "+Formatter.formatFileSize(a,device.size())+
                "\n\nKeep a verified copy on this phone without changing the file in its folder. "+notice)
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Add and index"){_,_->
                if(active(a))retain(a,uri,title,mime,device,gate,worker,reading)
            }.show()
    }

    private fun unavailable(a:Activity,text:String){
        if(active(a))AlertDialog.Builder(a).setTitle("Book tools unavailable")
            .setMessage(text).setPositiveButton("Close",null).show()
    }

    private class Storage:Exception()
    private class InvalidBook:Exception()

    private fun retain(a:Activity,uri:Uri,title:String,mime:String,device:NexusDeviceRevision,
                       gate:NexusReaderRevisionGate,worker:ExecutorService,reading:Boolean){
        val app=a.applicationContext
        val state=AtomicInteger(READING)
        val progress=AlertDialog.Builder(a).setTitle("Adding to Library")
            .setMessage("Checking the selected document…").setCancelable(false)
            .setNegativeButton("Stop",null).show()
        val stop=progress.getButton(AlertDialog.BUTTON_NEGATIVE)
        val future=worker.submit{
            fun checkOpen(){
                if(!active(a)||state.get()!=READING||Thread.currentThread().isInterrupted)
                    throw InterruptedIOException()
            }
            fun verify(){
                checkOpen()
                val observed=NexusDeviceRevision.read(app,uri)
                gate.verify{observed?.identity()}
                // If this invocation isn't bound to the displayed reader
                // revision, no retained grant or title can substitute for it.
                check(observed==device)
                checkOpen()
            }
            fun showBytes(bytes:Long){
                a.runOnUiThread{
                    if(active(a)&&progress.isShowing&&state.get()==READING)
                        progress.setMessage(Formatter.formatFileSize(a,bytes)+" of "+
                            Formatter.formatFileSize(a,device.size()))
                }
            }
            fun commit(){
                verify()
                if(!state.compareAndSet(READING,COMMITTING))throw InterruptedIOException()
                a.runOnUiThread{
                    if(active(a)&&progress.isShowing){
                        stop.isEnabled=false
                        progress.setMessage("Verifying saved bytes and registering this copy…")
                    }
                }
            }
            fun openOriginal()=checkNotNull(app.contentResolver.openInputStream(uri)).buffered()
            val result=runCatching{
                verify()
                val registry=NexusRegistry(app)
                val old=registry.findSourceIdentity("document","device",uri.toString())
                var digest:String?=null
                if(old!=null && old.length==device.size() && old.mime==mime && registry.localPresent(old)){
                    // A matching URI, name and extent do not establish that
                    // the earlier import is still this book. Verify both.
                    digest=openOriginal().use{original->
                        if(NexusAsterionPackage.supports(title,mime) || NexusAsterionPackage.wire(original)!=null)
                            throw InvalidBook()
                        val checked=Bounded(original,device.size(),::checkOpen,::showBytes,::verify)
                        NexusTranslationCheckpoint.sha(checked){state.get()!=READING}
                    }
                    if(digest==old.sha256){
                        check(NexusOriginalStore.matches(registry.original(old),old.length,old.sha256){checkOpen()})
                        val exact=checkNotNull(registry.findLocation(old.locationId,old.sha256))
                        check(exact.sourceKind=="document" && exact.accountKey=="device" && exact.mime==mime)
                        commit()
                        NexusBookIndex(app).enqueue(exact)
                        return@runCatching exact
                    }
                }
                verify()
                if(device.size()>NexusPhoneBudget.spendable(app.filesDir))throw Storage()
                openOriginal().use{original->
                    if(NexusAsterionPackage.supports(title,mime) || NexusAsterionPackage.wire(original)!=null)
                        throw InvalidBook()
                    val exact=Bounded(original,device.size(),::checkOpen,{bytes->
                        if(device.size()-bytes>NexusPhoneBudget.spendable(app.filesDir))throw Storage()
                        showBytes(bytes)
                    },::commit)
                    // Same content-addressed intake and private indexing as
                    // Library > Import. No separate cache or permanent second copy.
                    registry.ingest(exact,title,mime,"document","device",uri.toString(),device.size(),digest)
                }
            }
            a.runOnUiThread{
                if(!active(a)||state.get()==STOPPED)return@runOnUiThread
                progress.dismiss()
                result.onSuccess{item->
                    if(reading){
                        val opened=runCatching{
                            item.mime.equals("text/plain",true)&&NexusFileOpen.openNative(a,
                                NexusLibraryProvider.uriForItem(a,item),item.mime,item.displayName,-1L)
                        }.getOrDefault(false)
                        if(opened)a.finish() else unavailable(a,"The verified copy was saved. Open it from Library.")
                    }else if(NexusBookIndex.supported(item.mime))
                        NexusTranslationPanel(a,NexusLibraryProvider.uriForItem(a,item)).show()
                    else unavailable(a,"The saved Library copy has no supported book reader.")
                }.onFailure{
                    unavailable(a,when(it){
                        is Storage->"Free space for a verified book copy, then try again."
                        is InvalidBook->"Import Asterion files from Library, not as books."
                        else->"The copy couldn’t be verified. Check folder access and free space, then reopen the original."
                    })
                }
            }
        }
        stop.setOnClickListener{
            if(state.compareAndSet(READING,STOPPED)){future.cancel(true);progress.dismiss()}
        }
    }

    /** The Registry reads to EOF, then syncs, hashes, promotes and reopens
     * those same bytes. Withhold EOF until permission and revision rejoin. */
    internal class Bounded(source:InputStream,private val size:Long,private val validate:()->Unit,
                           private val progress:(Long)->Unit,private val seal:()->Unit):FilterInputStream(source){
        private var done=0L
        private var displayed=0L
        private var complete=false
        private val single=ByteArray(1)
        override fun read():Int=if(read(single,0,1)<0)-1 else single[0].toInt() and 255
        override fun read(buffer:ByteArray):Int=read(buffer,0,buffer.size)
        override fun read(buffer:ByteArray,offset:Int,length:Int):Int{
            if(length==0)return 0
            if(complete)return -1
            validate()
            val n=super.read(buffer,offset,length)
            validate()
            if(n<0){
                check(done==size && size>0)
                seal()
                complete=true
            }else{
                check(n>0 && n<=size-done)
                done+=n
                if(done-displayed>=4L*1024*1024){displayed=done;progress(done)}
            }
            return n
        }
    }
}
