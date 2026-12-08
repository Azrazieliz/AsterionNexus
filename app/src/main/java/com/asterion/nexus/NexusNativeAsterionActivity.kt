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
    private lateinit var source:Uri
    private lateinit var panel:LinearLayout
    private lateinit var status:TextView
    private lateinit var action:Button
    private var displayedRevision:String?=null
    private var busy=false
    private var compute=false
    private val trustRequest=821
    private val mediaRequest=822

    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        val selected=intent?.data
        if(selected==null||selected.scheme!="content"){finish();return}
        source=selected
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
        header.addView(back);header.addView(title,LinearLayout.LayoutParams(0,-2,1f));header.addView(action)
        status=TextView(this).apply{
            setTextColor(NocturneDesign.white)
            setPadding(12,4,12,4)
        }
        panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        root.addView(header,LinearLayout.LayoutParams(-1,-2))
        root.addView(status,LinearLayout.LayoutParams(-1,-2))
        root.addView(panel,LinearLayout.LayoutParams(-1,0,1f))
        WindowCompat.setDecorFitsSystemWindows(window,false)
        ViewCompat.setOnApplyWindowInsetsListener(root){v,insets->
            val safe=insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(safe.left,safe.top,safe.right,safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(root);ViewCompat.requestApplyInsets(root)
        open(null,null)
    }

    private fun releaseView(){
        inputSelection=null
        view?.close();view=null
        panel.removeAllViews()
    }

    private fun open(trust:JSONObject?,expected:String?){
        if(busy||disposed.get())return
        busy=true;action.isEnabled=false;releaseView()
        status.text="Opening exact package revision…"
        val cancellation=CancellationSignal()
        signal=cancellation
        io.execute{
            var failure:Throwable?=null
            try{
                // A failed reopen must never leave the old compute grant
                // active after the owner has requested revocation. Release
                // the prior exact session before admitting a new one.
                val previous=active;active=null
                previous?.close()
                cancellation.throwIfCanceled()
                val next=NexusNativeDocumentSession.open(applicationContext,source,trust,expected,cancellation)
                if(disposed.get()||cancellation.isCanceled){next.close();return@execute}
                active=next
            }catch(e:Exception){failure=e}
            val session=active
            runOnUiThread{
                if(disposed.get())return@runOnUiThread
                signal=null;busy=false;action.isEnabled=true
                displayedRevision=session?.revision
                compute=session?.compute==true
                action.text=if(compute)"Disable computation" else if(session==null)"Retry" else "Enable computation"
                status.text=failure?.message?:if(compute)"Trusted computation · inherited Library read"
                    else "Inspection · computation disabled"
                if(session!=null)attach(session)
            }
        }
    }

    private fun attach(session:NexusNativeDocumentSession){
        val surface=PackageView(this,session.runtime)
        surface.setInputPicker{types,multiple,selection->
            if(!disposed.get()&&!busy){
                inputSelection=selection
                val picker=Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .setType(if(types.size==1)types[0] else "*/*")
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,multiple)
                if(types.size>1)picker.putExtra(Intent.EXTRA_MIME_TYPES,types)
                startActivityForResult(picker,mediaRequest)
            }
        }
        view=surface
        panel.addView(surface,LinearLayout.LayoutParams(-1,-1))
    }

    @Deprecated("Android document picker")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==mediaRequest){
            val selection=inputSelection;inputSelection=null
            if(resultCode!=RESULT_OK||selection==null||data==null||disposed.get())return
            val uris=ArrayList<Uri>()
            data.clipData?.let{for(i in 0 until it.itemCount){
                val uri=it.getItemAt(i).uri
                if(uri?.scheme=="content")uris.add(uri)
            }}
            if(uris.isEmpty())data.data?.takeIf{it.scheme=="content"}?.let{uris.add(it)}
            if(uris.isNotEmpty())selection.selected(uris)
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
                NexusNativeDocumentSession.validatedTrust(bytes.toString("UTF-8"))
            }
            runOnUiThread{
                if(disposed.get())return@runOnUiThread
                busy=false;action.isEnabled=true
                parsed.fold(onSuccess={roots->
                    AlertDialog.Builder(this).setTitle("Trust selected public keys for this session?")
                        .setMessage("Authorize native computation only if you recognize the selected public trust roots. The runtime verifies the exact signed package. Ordinary Library reads use the existing Nexus permissions; no canonical write or learning grant is implied.")
                        .setNegativeButton("Cancel",null)
                        .setPositiveButton("Enable"){_,_->open(roots,expected)}.show()
                },onFailure={status.text=it.message?:"Trust roots rejected"})
            }
        }
    }

    override fun onDestroy(){
        disposed.set(true);signal?.cancel()
        if(::panel.isInitialized)releaseView()
        io.execute{try{active?.close()}finally{active=null}}
        io.shutdown()
        super.onDestroy()
    }
}
