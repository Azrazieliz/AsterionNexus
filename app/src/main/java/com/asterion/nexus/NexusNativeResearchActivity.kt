package com.asterion.nexus

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import org.asterion.runtime.PackageView
import org.json.JSONArray
import java.io.File
import java.util.concurrent.Executors

/** Owner entry to the upstream native research pane, with a bounded opening
 * and distinct source authorization. No background research is started. */
class NexusNativeResearchActivity:ComponentActivity(){
    private val worker=Executors.newSingleThreadExecutor()
    private var grant:NexusNativeResearch.Grant?=null
    private var target:File?=null
    private var packageKey:Uri?=null
    private var hostKey:Uri?=null
    private var dependencies=emptyList<Uri>()
    private var calibration:JSONArray?=null
    private var operation:CancellationSignal?=null
    private var session:NexusNativeResearch.Session?=null
    private var nativeView:PackageView?=null
    private var status:TextView?=null
    private val grantPicker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)runOwner("Read owner research opening",{
            NexusNativeResearch.parse(NexusNativeResearch.readSelected(this,uri))
        }){g->grant=g;target=null;packageKey=null;hostKey=null;dependencies=emptyList();calibration=null;showForm("Opening grant selected; no source access authorized yet")}
    }
    private val packagePicker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        val g=grant
        if(uri!=null&&g!=null)runOwner("Verify and adopt selected E09",{s->NexusNativeResearch.importWorking(this,uri,g,s)}){
            target=it;showForm("Exact signed E09 adopted as a local working package")
        }
    }
    private val packageKeyPicker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null){packageKey=uri;showForm("Package signing key selected")}}
    private val hostKeyPicker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null){hostKey=uri;showForm("Research host key selected")}}
    private val dependencyPicker=registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        dependencies=uris.distinct();showForm("Cooperating native dependencies selected")
    }
    private val calibrationPicker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)runOwner("Read separately signed calibration rights",{
            JSONArray(NexusNativeResearch.readSelected(this,uri))
        }){calibration=it;showForm("Calibration rights selected; native verification still required")}
    }
    override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);showForm()}
    private fun showContent(root:android.view.View){
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window,false)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root){view,insets->
            val bars=insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout() or androidx.core.view.WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left,bars.top,bars.right,bars.bottom)
            insets
        }
        setContentView(root)
        androidx.core.view.ViewCompat.requestApplyInsets(root)
    }
    private fun column()=LinearLayout(this).apply{
        orientation=LinearLayout.VERTICAL
        val pad=(16*resources.displayMetrics.density).toInt();setPadding(pad,pad,pad,pad)
    }
    private fun text(root:LinearLayout,value:String)=TextView(this).also{it.text=value;it.setTextIsSelectable(true);root.addView(it)}
    private fun button(root:LinearLayout,label:String,enabled:Boolean=true,action:()->Unit){
        root.addView(Button(this).apply{text=label;isEnabled=enabled;isAllCaps=false;setOnClickListener{action()}})
    }
    private fun showForm(message:String=""){
        if(isFinishing||isDestroyed)return
        val root=column()
        text(root,"Series and character research").textSize=22f
        text(root,"Open the genuine E09 workspace. Library browsing alone does not grant research, construction, or canonical writes.")
        button(root,"Select owner research opening"){grantPicker.launch(arrayOf("application/json","text/*","application/octet-stream"))}
        val g=grant
        if(g!=null){
            text(root,"E09 namespace: "+g.namespace+"\nSigned revision: "+g.revision)
            text(root,"Sources: "+g.sources.size+" · construction authorized: "+g.sources.count{it.constructionReceipt!=null})
            for(source in g.sources){
                text(root,"Collection "+source.query.getString("collectionId")+"\n"+source.purposes.toString()+
                    "\nExpires "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(source.expires)))
            }
            text(root,"Canonical admission separately requested: "+g.research.optBoolean("canonicalAdmissionGrant")+
                " · native verification required")
            button(root,"Authorize and prepare exact research sources"){
                AlertDialog.Builder(this).setTitle("Authorize these exact original uses?")
                    .setMessage("Prepare the selected immutable research snapshots. Only the displayed source grants and their separate construction rights are admitted. No research or learning is executed.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Authorize"){_,_->
                        runOwner("Prepare or recover exact research sources",{s->NexusNativeResearch.prepare(this,g,s)}){
                            showForm(it.length().toString()+" exact research snapshots retained")
                        }
                    }.show()
            }
            button(root,"Revoke these research source grants"){
                AlertDialog.Builder(this).setTitle("Revoke selected original-use authority?")
                    .setMessage("Retained research history is not deleted. Further use of these exact grants will be denied.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Revoke"){_,_->
                        runOwner("Revoke selected research grants",{
                            g.sources.forEach{NexusResearchSourceAuthority.revoke(this,it.id)}
                        }){showForm("Research authorization revoked")}
                    }.show()
            }
            button(root,"Adopt E09 working package"){packagePicker.launch(arrayOf("*/*"))}
            button(root,"Select existing working package"){
                val files=NexusNativeMigration.workingPackages(this).filter{it.name.startsWith("E09-")}
                if(files.isEmpty()){status?.text="No E09 working package; adopt the authorized portable file first";return@button}
                AlertDialog.Builder(this).setTitle("Existing E09 working package").setItems(files.map{it.name}.toTypedArray()){_,i->
                    target=files[i];showForm("Selected package will be checked against the exact signed revision")
                }.show()
            }
            text(root,target?.name?:"No working E09 selected")
            button(root,if(packageKey==null)"Select package signing key" else "Change selected package signing key"){packageKeyPicker.launch(arrayOf("*/*"))}
            button(root,if(hostKey==null)"Select separate research host signing key" else "Change research host signing key"){hostKeyPicker.launch(arrayOf("*/*"))}
            button(root,"Select cooperating native files ("+dependencies.size+")"){dependencyPicker.launch(arrayOf("*/*"))}
            if(g.research.optJSONObject("portraitCalibrationCapture")?.optBoolean("enabled")==true)
                button(root,"Select separately signed calibration rights ("+(calibration?.length()?:0)+")"){
                    calibrationPicker.launch(arrayOf("application/json","text/*","application/octet-stream"))
                }
            button(root,"Open authorized native research workspace",target!=null&&packageKey!=null&&hostKey!=null){
                val file=checkNotNull(target);val pk=checkNotNull(packageKey);val hk=checkNotNull(hostKey)
                val deps=dependencies.toList();val rights=calibration?.let{JSONArray(it.toString())}
                AlertDialog.Builder(this).setTitle("Open exact E09 revision?")
                    .setMessage("This authorizes the selected native research opening. Native actions remain owner-controlled in the research pane.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Open"){_,_->
                        runOwner("Open signed native research workspace",{s->
                            NexusNativeResearch.open(this,file,g,pk,hk,deps,rights,s)
                        }){opened->showNative(opened)}
                    }.show()
            }
        }
        status=text(root,message)
        button(root,"Done"){finish()}
        showContent(ScrollView(this).apply{addView(root)})
    }
    private fun <T> runOwner(label:String,work:(CancellationSignal)->T,done:(T)->Unit){
        if(operation!=null)return
        val signal=CancellationSignal();operation=signal
        val root=column()
        text(root,label)
        status=text(root,"Working on the selected operation")
        button(root,"Cancel"){signal.cancel();status?.text="Cancelling at a safe boundary"}
        showContent(root)
        worker.execute{
            try{
                val result=work(signal)
                runOnUiThread{
                    operation=null
                    if(isDestroyed||isFinishing||signal.isCanceled){
                        if(result is NexusNativeResearch.Session)runCatching{result.close()}
                        if(!isDestroyed&&!isFinishing)showForm("Operation cancelled")
                    }else done(result)
                }
            }catch(e:Exception){
                runOnUiThread{operation=null;if(!isDestroyed&&!isFinishing)showForm(
                    if(signal.isCanceled)"Operation cancelled" else e.message?:"Native research opening failed")}
            }
        }
    }
    private fun showNative(opened:NexusNativeResearch.Session){
        session=opened
        val root=column()
        val view=PackageView(this,opened.runtime);nativeView=view
        button(root,"Open series and character research"){view.openResearch()}
        button(root,"Close native workspace"){
            closeNative();showForm("Workspace closed. Native research journal retained.")
        }
        root.addView(view,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1f))
        showContent(root);view.refresh()
    }
    private fun closeNative(){
        val view=nativeView;nativeView=null
        val opened=session;session=null
        if(view!=null)view.closeWithRelease{runCatching{opened?.close()}.onFailure{
            android.util.Log.w("NexusNativeResearch","Native research resources could not all close",it)
        }}
        else opened?.close()
    }
    override fun onStop(){operation?.cancel();session?.runtime?.cancel();super.onStop()}
    override fun onDestroy(){operation?.cancel();closeNative();worker.shutdown();super.onDestroy()}
}
