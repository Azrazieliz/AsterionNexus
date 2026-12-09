package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.azrael.pixivdumpsync.NocturneDesign
import org.asterion.runtime.PackageView
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Current neutral package surface. The shared PackageView handles the actual
 * representations, native actions and rendering. Nexus supplies only the
 * installed Library port, owner trust and Android input selection. */
class NexusNativeAsterionActivity:Activity(){
    private val io=Executors.newSingleThreadExecutor()
    private val disposed=AtomicBoolean(false)
    private var active:NexusNativeDocumentSession?=null // worker-owned
    private var signal:CancellationSignal?=null
    private var view:PackageView?=null
    private var inputSelection:PackageView.InputSelection?=null
    private data class OutputChoice(val surface:PackageView,val selection:PackageView.OutputSelection)
    private var outputChoice:OutputChoice?=null
    private lateinit var source:Uri
    private lateinit var panel:LinearLayout
    private lateinit var status:TextView
    private lateinit var action:Button
    private lateinit var dependencyAction:Button
    private lateinit var recognitionAction:Button
    private var recognitionReview:NexusNativeRecognitionReviewDialog?=null
    private var dependencyUris:List<Uri> = emptyList()
    private val sessionInputs=linkedSetOf<Uri>()
    private val artworkPins=linkedSetOf<Uri>()
    private var selectedArtwork:Uri?=null
    private var selectedArtworkMime:String?=null
    private var selectedArtworkName:String="Selected artwork"
    private var displayedRevision:String?=null
    private var privateReview:NexusPrivateReviewSource.Binding?=null
    private var privateTrust:JSONObject?=null
    private var busy=false
    private var compute=false
    private val trustRequest=821
    private val mediaRequest=822
    private val dependencyRequest=823
    private val outputRequest=824

    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        val selected=intent?.data
        if(selected==null||selected.scheme!="content"){finish();return}
        source=selected
        if(selected.authority==packageName+".native-review"){
            try{
                privateReview=NexusPrivateReviewSource.parse(this,selected)
                privateTrust=NexusNativeDocumentSession.validatedTrust(intent.getStringExtra("reviewPublicTrust")
                    ?:throw IOException("Exact public trust is required for private review"))
            }catch(e:Exception){finish();return}
        }
        selectedArtwork=intent.getStringExtra("selectedArtwork")?.let(Uri::parse)?.takeIf{it.scheme=="content"&&it!=source}
        selectedArtworkMime=intent.getStringExtra("selectedArtworkMime")?.takeIf{it.startsWith("image/")}
        selectedArtworkName=intent.getStringExtra("selectedArtworkName")?.takeIf{it.isNotBlank()}?:"Selected artwork"
        if(selectedArtwork!=null&&selectedArtworkMime==null){finish();return}
        val root=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(NocturneDesign.background)
        }
        val header=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        val back=Button(this).apply{ text="Back";isAllCaps=false;setOnClickListener{finish()} }
        val title=TextView(this).apply{
            text=intent.getStringExtra("title")?.takeIf{it.isNotBlank()}?:"Asterion"
            textSize=17f;setTextColor(NocturneDesign.white);maxLines=1
            ellipsize=android.text.TextUtils.TruncateAt.END
        }
        action=Button(this).apply{
            text="Enable computation";isAllCaps=false
            setOnClickListener{
                if(compute)open(null,displayedRevision)
                else if(displayedRevision!=null)startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .setType("application/json").addCategory(Intent.CATEGORY_OPENABLE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),trustRequest)
                else open(null,null)
            }
        }
        dependencyAction=Button(this).apply{
            text="Files";isAllCaps=false
            contentDescription="Select cooperating Knowledge and Executable files"
            setOnClickListener{
                if(!busy&&!compute)startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),dependencyRequest)
            }
            setOnLongClickListener{
                if(!busy&&!compute){dependencyUris=emptyList();text="Files";true}else false
            }
        }
        header.addView(back);header.addView(title,LinearLayout.LayoutParams(0,-2,1f));header.addView(dependencyAction);header.addView(action)
        if(privateReview!=null){dependencyAction.visibility=android.view.View.GONE;action.visibility=android.view.View.GONE}
        status=TextView(this).apply{
            setTextColor(NocturneDesign.white)
            setPadding(12,4,12,4)
        }
        panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        recognitionAction=Button(this).apply{text="Review retained recognition";isAllCaps=false;visibility=android.view.View.GONE}
        root.addView(header,LinearLayout.LayoutParams(-1,-2))
        root.addView(status,LinearLayout.LayoutParams(-1,-2))
        root.addView(recognitionAction,LinearLayout.LayoutParams(-1,-2))
        root.addView(panel,LinearLayout.LayoutParams(-1,0,1f))
        WindowCompat.setDecorFitsSystemWindows(window,false)
        ViewCompat.setOnApplyWindowInsetsListener(root){v,insets->
            val safe=insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(safe.left,safe.top,safe.right,safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(root);ViewCompat.requestApplyInsets(root)
        // A recreated Activity recovers the exact previously displayed
        // revision, not whatever newer revision happens to be available.
        // Never restore trust, signing, task or compute grants from a Bundle.
        val retainedRevision=state?.getString("nexus.inspectedRevision")
            ?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}
        open(null,privateReview?.revision?:retainedRevision)
    }

    override fun onSaveInstanceState(outState:Bundle){
        displayedRevision?.let{outState.putString("nexus.inspectedRevision",it)}
        super.onSaveInstanceState(outState)
    }

    private fun releaseView():CountDownLatch{
        recognitionReview?.dismiss();recognitionReview=null
        if(::recognitionAction.isInitialized)recognitionAction.visibility=android.view.View.GONE
        inputSelection=null;outputChoice=null;sessionInputs.clear()
        artworkPins.forEach(NexusNativeArtworkProvider::revoke);artworkPins.clear()
        // PackageView owns a second serialized native worker. Cancelling
        // its actions does not establish that it has returned all descriptors,
        // media and native request handles. Never release the receiver session
        // until its explicit worker-drained callback has fired.
        val drained=CountDownLatch(1)
        val old=view;view=null
        if(old==null)drained.countDown() else old.closeWithRelease{drained.countDown()}
        panel.removeAllViews()
        return drained
    }

    private fun open(grant:NexusNativeTaskOptions.Admission?,expected:String?,durable:Boolean=false){
        if(busy||disposed.get()||inputSelection!=null||outputChoice!=null||recognitionReview!=null)return
        if(privateReview!=null&&(grant!=null||durable))return
        val dependencies=if(grant!=null)dependencyUris.toList()else emptyList()
        busy=true;action.isEnabled=false;dependencyAction.isEnabled=false
        val drained=releaseView()
        status.text="Opening exact package revision…"
        val cancellation=CancellationSignal()
        signal=cancellation
        io.execute{
            var failure:Throwable?=null
            try{
                // A failed reopen must never leave the old compute grant
                // active after the owner has requested revocation. Release
                // the prior exact session before admitting a new one.
                drained.await()
                val previous=active;active=null
                previous?.close()
                cancellation.throwIfCanceled()
                val next=NexusNativeDocumentSession.open(applicationContext,source,grant,expected,cancellation,durable,dependencies,privateTrust)
                val binding=privateReview
                if(binding!=null&&(next.inspection.optString("namespace")!=binding.namespace||
                    next.inspection.optString("profile")!=binding.profile||next.revision!=binding.revision)){
                    next.close();throw IOException("Private artifact native identity changed")
                }
                if(selectedArtwork!=null&&next.inspection.optString("profile")!="E08"){
                    next.close();throw IOException("Select the actual native E08 Identification file for this artwork")
                }
                if(disposed.get()||cancellation.isCanceled){next.close();return@execute}
                active=next
            }catch(e:Exception){failure=e}
            val session=active
            runOnUiThread{
                if(disposed.get())return@runOnUiThread
                signal=null;busy=false;action.isEnabled=true
                displayedRevision=session?.revision
                compute=session?.compute==true
                dependencyAction.isEnabled=!compute
                action.text=if(compute)"Disable computation" else if(session==null)"Retry" else "Enable computation"
                status.text=failure?.message?:when{
                    privateReview?.kind=="candidate"->"Private signed candidate · independent acceptance pending"
                    privateReview?.kind=="published"->"Independently reviewed published revision · inspection only"
                    session?.durableTasks==true->"Trusted local tasks · inherited Library read"
                    compute->"Trusted computation · inherited Library read"
                    else->"Inspection · computation disabled"
                }
                if(session!=null){
                    if(selectedArtwork!=null)status.append(" · selected artwork available in native image input")
                    attach(session)
                }
            }
        }
    }

    private fun attach(session:NexusNativeDocumentSession){
        val surface=PackageView(this,session.runtime)
        if(privateReview!=null){
            view=surface
            panel.addView(surface,LinearLayout.LayoutParams(-1,-1))
            return
        }
        surface.setInputPicker{types,multiple,selection->
            if(!disposed.get()&&!busy&&view===surface&&outputChoice==null&&inputSelection==null){
                fun browse(){
                    inputSelection=selection
                    val picker=Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .setType(if(types.size==1)types[0] else "*/*")
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,multiple)
                    if(types.size>1)picker.putExtra(Intent.EXTRA_MIME_TYPES,types)
                    try{startActivityForResult(picker,mediaRequest)}
                    catch(e:Exception){inputSelection=null;status.text=e.message?:"No authorized original input picker"}
                }
                val original=selectedArtwork
                val mime=selectedArtworkMime
                if(original!=null&&mime!=null&&NexusNativeArtworkProvider.accepts(types,mime)){
                    AlertDialog.Builder(this).setTitle("Native image input")
                        .setItems(arrayOf("Capture "+selectedArtworkName,"Choose another original")){_,which->
                            if(which==1)browse()
                            else if(!disposed.get()&&view===surface&&!busy){
                                busy=true;action.isEnabled=false;dependencyAction.isEnabled=false
                                io.execute{
                                    val captured=runCatching{NexusNativeArtworkProvider.pin(applicationContext,original,selectedArtworkName)}
                                    runOnUiThread{
                                        busy=false;action.isEnabled=true;dependencyAction.isEnabled=!compute
                                        captured.fold(onSuccess={uri->
                                            if(disposed.get()||view!==surface)NexusNativeArtworkProvider.revoke(uri)
                                            else{
                                                artworkPins.removeAll{!NexusNativeArtworkProvider.isActive(it)}
                                                artworkPins.add(uri);sessionInputs.add(original);selection.selected(listOf(uri))
                                            }
                                        },onFailure={status.text=it.message?:"Selected artwork unavailable"})
                                    }
                                }
                            }
                        }.setNegativeButton("Cancel",null).show()
                }else browse()
            }
        }
        // The shared WP09 retained-result pane supplies the actual admitted
        // MIME and filename, streams native export ranges and verifies the
        // destination. Nexus only acquires the explicit Android write grant.
        surface.setOutputPicker{mime,name,selection->
            if(!disposed.get()&&!busy&&view===surface&&outputChoice==null&&inputSelection==null){
                outputChoice=OutputChoice(surface,selection)
                try{
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .setType(mime).addCategory(Intent.CATEGORY_OPENABLE)
                        .putExtra(Intent.EXTRA_TITLE,name)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION),outputRequest)
                }catch(e:Exception){
                    outputChoice=null
                    status.text=e.message?:"No authorized export destination picker"
                }
            }
        }
        view=surface
        panel.addView(surface,LinearLayout.LayoutParams(-1,-1))
        val original=selectedArtwork
        if(original!=null&&session.durableTasks&&session.compute&&session.inspection.optString("profile")=="E08"){
            recognitionAction.visibility=android.view.View.VISIBLE
            recognitionAction.setOnClickListener{
                if(!disposed.get()&&!busy&&view===surface&&inputSelection==null&&outputChoice==null&&recognitionReview==null){
                    action.isEnabled=false;dependencyAction.isEnabled=false;recognitionAction.isEnabled=false
                    panel.visibility=android.view.View.INVISIBLE
                    val review=NexusNativeRecognitionReviewDialog(this,io,session,original,selectedArtworkName){
                        recognitionReview=null
                        if(!disposed.get()&&view===surface){
                            panel.visibility=android.view.View.VISIBLE
                            action.isEnabled=true;dependencyAction.isEnabled=!compute;recognitionAction.isEnabled=true
                        }
                    }
                    recognitionReview=review;review.show()
                }
            }
        }
    }

    @Deprecated("Android document picker")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==outputRequest){
            val choice=outputChoice;outputChoice=null
            if(resultCode!=RESULT_OK||choice==null||choice.surface!==view||busy||disposed.get())return
            val uri=data?.data
            val flags=data?.flags?:0
            val required=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            // Native export reopens the destination to verify the bytes.
            // A write-only grant cannot complete that operation. Keep every
            // source, cooperating file and selected original protected.
            val protected=listOf(source)+dependencyUris+sessionInputs+listOfNotNull(selectedArtwork)
            if(uri==null||uri.scheme!="content"||
                !NexusNativeOutputGrant.admitted(flags,required,NexusNativeOutputGrant.identity(this,uri),
                    protected.map{NexusNativeOutputGrant.identity(this,it)})){
                status.text="Export rejected: select a new readable and writable document, not an original or dependency."
                return
            }
            // Never provide a path or write authorization to an original.
            // The upstream export must verify its actual destination bytes.
            choice.selection.selected(uri)
            return
        }
        if(requestCode==dependencyRequest){
            if(resultCode!=RESULT_OK||data==null||busy||compute||disposed.get())return
            val selected=linkedSetOf<Uri>()
            data.clipData?.let{clip->for(i in 0 until clip.itemCount){
                clip.getItemAt(i).uri?.takeIf{it.scheme=="content"}?.let(selected::add)
            }}
            data.data?.takeIf{it.scheme=="content"}?.let(selected::add)
            if(selected.size>256){status.text="Select at most 256 exact cooperating files per session";return}
            if(selected.contains(source)){status.text="The open file is already the native receiver";return}
            dependencyUris=selected.toList()
            dependencyAction.text=if(selected.isEmpty())"Files" else "Files ("+selected.size+")"
            return
        }
        if(requestCode==mediaRequest){
            val selection=inputSelection;inputSelection=null
            if(resultCode!=RESULT_OK||selection==null||data==null||disposed.get())return
            val uris=ArrayList<Uri>()
            data.clipData?.let{for(i in 0 until it.itemCount){
                val uri=it.getItemAt(i).uri
                if(uri?.scheme=="content")uris.add(uri)
            }}
            if(uris.isEmpty())data.data?.takeIf{it.scheme=="content"}?.let{uris.add(it)}
            if(uris.isNotEmpty()){
                sessionInputs.addAll(uris)
                selection.selected(uris)
            }
            return
        }
        if(requestCode!=trustRequest||resultCode!=RESULT_OK||data?.data==null||busy)return
        val trustUri=data.data?:return
        val expected=displayedRevision?:return
        busy=true;action.isEnabled=false
        io.execute{
            val parsed=runCatching{
                val bytes=ByteArrayOutputStream()
                val input=contentResolver.openInputStream(trustUri)?:throw IOException("Trust roots unavailable")
                input.use{
                    val block=ByteArray(8192)
                    while(true){
                        val n=it.read(block);if(n<0)break
                        if(disposed.get())throw java.io.InterruptedIOException()
                        if(n==0||bytes.size()+n>256*1024)throw IOException("Invalid trust-root extent")
                        bytes.write(block,0,n)
                    }
                }
                NexusNativeTaskOptions.parse(bytes.toString("UTF-8"))
            }
            runOnUiThread{
                if(disposed.get())return@runOnUiThread
                busy=false;action.isEnabled=true
                parsed.fold(onSuccess={grant->
                    AlertDialog.Builder(this).setTitle("Authorize exact native computation?")
                        .setMessage("Verify the selected public trust roots. Native computation uses the exact inspected revision and "+dependencyUris.size+
                            " selected cooperating file(s). Local tasks additionally retain a bounded native journal. "+
                            (if(grant.accelerationQualifications!=null)"The selected independent acceleration evidence is subject to native signature and scope verification. " else "")+
                            "Neither option grants canonical writes, construction signing authority or learning.")
                        .setNegativeButton("Cancel",null)
                        .setNeutralButton("Compute only"){_,_->open(grant,expected)}
                        .setPositiveButton("Local tasks"){_,_->open(grant,expected,true)}.show()
                },onFailure={status.text=it.message?:"Trust roots rejected"})
            }
        }
    }

    override fun onDestroy(){
        disposed.set(true);signal?.cancel()
        val drained=if(::panel.isInitialized)releaseView() else CountDownLatch(0)
        io.execute{
            try{drained.await();active?.close()}
            catch(failure:Exception){android.util.Log.w("NexusNativeAsterion","Native session release incomplete",failure)}
            finally{active=null}
        }
        io.shutdown()
        super.onDestroy()
    }
}
