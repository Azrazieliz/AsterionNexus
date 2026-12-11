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
import org.json.JSONObject
import java.util.concurrent.Executors

/** Independent native review is a distinct owner opening, not a mode that
 * can be granted by the research producer or an incoming Intent. */
class NexusNativeReferenceActivity:ComponentActivity(){
    private val worker=Executors.newSingleThreadExecutor()
    private var grant:NexusNativeReference.Grant?=null
    private var material:JSONObject?=null
    private var key:Uri?=null
    private var dependencies=emptyList<Uri>()
    private var operation:CancellationSignal?=null
    private var session:NexusNativeResearch.Session?=null
    private var view:PackageView?=null
    private val grantPicker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)work("Read independent reviewer authority",{s->
            val g=NexusNativeReference.parse(NexusNativeResearch.readSelected(this,uri))
            g to matchingMaterial(g,s)
        }){(g,matched)->grant=g;material=matched;key=null;dependencies=emptyList();form(
            if(matched==null)"Independent grant selected; no matching local pair" else "Exact retained score-free pair bound")}
    }
    private val materialPicker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        val g=grant
        if(uri!=null&&g!=null)work("Verify score-free source pair",{
            JSONObject(NexusNativeResearch.readSelected(this,uri,16*1024*1024)).also{NexusNativeReference.matchMaterial(g,it)}
        }){material=it;form("Exact score-free pair bound")}
    }
    private val packagePicker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        val g=grant
        if(uri!=null&&g!=null)work("Verify independent working package",{s->
            NexusNativeReference.adopt(this,uri,g,s)
        }){form("Independent signed package adopted")}
    }
    private val keyPicker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null){key=uri;form("Reviewer signing key selected")}}
    private val depsPicker=registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->dependencies=uris.distinct();form("Exact native source dependencies selected")}
    override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);form()}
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
    private fun form(message:String=""){
        if(isFinishing||isDestroyed)return
        val root=column()
        text(root,"Independent portrait reference").textSize=22f
        text(root,"Review exact original pairs and grounded regions without prediction scores. A separately signed reviewer grant and actual source dependencies are required.")
        button(root,"Select independent reviewer opening"){grantPicker.launch(arrayOf("application/json","text/*","application/octet-stream"))}
        grant?.let{g->
            text(root,"Reviewer: "+g.namespace+"\nRevision: "+g.revision+"\nAssigned pair: "+g.planId+
                "\nPartition: "+g.plan.getString("partition"))
            button(root,"Select score-free review material"){materialPicker.launch(arrayOf("application/json","text/*","application/octet-stream"))}
            button(root,"Choose matching retained score-free pair"){
                work("Find exact retained score-free pair",{s->
                    matchingMaterial(g,s)?:throw java.io.IOException("No matching score-free pair retained")
                }){material=it;form("Retained score-free pair bound")}
            }
            text(root,if(material==null)"No score-free presentation bound" else "Exact score-free original pair bound")
            val exists=NexusNativeReference.workingPackage(this,g).isFile
            button(root,"Adopt independent reviewer package",!exists){packagePicker.launch(arrayOf("*/*"))}
            text(root,if(exists)"Independent working package retained; exact signature checked on opening" else "No independent working package")
            button(root,if(key==null)"Select reviewer signing key" else "Change reviewer signing key"){keyPicker.launch(arrayOf("*/*"))}
            button(root,"Select actual signed source and producer identity dependencies ("+dependencies.size+")"){
                depsPicker.launch(arrayOf("*/*"))
            }
            button(root,"Open independent reference review",exists&&material!=null&&key!=null&&dependencies.isNotEmpty()){
                val scoreFree=checkNotNull(material);val seed=checkNotNull(key);val deps=dependencies.toList()
                AlertDialog.Builder(this).setTitle("Open independent reviewer?")
                    .setMessage("Native code verifies exact original bytes, independent reviewer ownership, rights, pair and region masks. Nothing is labeled until the human reviewer explicitly signs an adjudication.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Open"){_,_->
                        work("Open independent native reviewer",{s->NexusNativeReference.open(this,g,scoreFree,seed,deps,s)}){opened->showNative(opened)}
                    }.show()
            }
        }
        text(root,message)
        button(root,"Done"){finish()}
        showContent(ScrollView(this).apply{addView(root)})
    }
    private fun matchingMaterial(g:NexusNativeReference.Grant,s:CancellationSignal):JSONObject?{
        for(file in NexusNativeReference.retainedMaterial(this)){
            s.throwIfCanceled()
            try{
                val actual=JSONObject(file.inputStream().use{input->
                    val out=java.io.ByteArrayOutputStream();val block=ByteArray(8192)
                    while(true){s.throwIfCanceled();val n=input.read(block);if(n<0)break
                        require(n>0&&n<=16*1024*1024-out.size());out.write(block,0,n)}
                    out.toByteArray().toString(Charsets.UTF_8)
                })
                NexusNativeReference.matchMaterial(g,actual)
                s.throwIfCanceled()
                return actual
            }catch(e:android.os.OperationCanceledException){throw e}
            catch(e:Exception){s.throwIfCanceled() /* unrelated or unavailable retained material */}
        }
        return null
    }
    private fun <T> work(label:String,action:(CancellationSignal)->T,done:(T)->Unit){
        if(operation!=null)return
        val s=CancellationSignal();operation=s
        val root=column();text(root,label)
        button(root,"Cancel"){s.cancel()};showContent(root)
        worker.execute{
            try{
                val value=action(s)
                runOnUiThread{
                    operation=null
                    if(isDestroyed||isFinishing||s.isCanceled){
                        if(value is NexusNativeResearch.Session)runCatching{value.close()}
                        if(!isDestroyed&&!isFinishing)form("Operation cancelled")
                    }else done(value)
                }
            }catch(e:Exception){runOnUiThread{operation=null;if(!isDestroyed&&!isFinishing)form(
                if(s.isCanceled)"Operation cancelled" else e.message?:"Independent review opening failed")}}
        }
    }
    private fun showNative(opened:NexusNativeResearch.Session){
        session=opened
        val root=column();val pane=PackageView(this,opened.runtime);view=pane
        button(root,"Inspect and adjudicate assigned pair"){pane.openPortraitReference()}
        button(root,"Close reviewer"){closeNative();form("Independent signed reference receipts remain retained")}
        root.addView(pane,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1f))
        showContent(root);pane.refresh()
    }
    private fun closeNative(){
        val pane=view;view=null;val opened=session;session=null
        if(pane!=null)pane.closeWithRelease{runCatching{opened?.close()}.onFailure{
            android.util.Log.w("NexusNativeReference","Native reviewer resources could not all close",it)
        }}else opened?.close()
    }
    override fun onStop(){operation?.cancel();session?.runtime?.cancel();super.onStop()}
    override fun onDestroy(){operation?.cancel();closeNative();worker.shutdown();super.onDestroy()}
}
