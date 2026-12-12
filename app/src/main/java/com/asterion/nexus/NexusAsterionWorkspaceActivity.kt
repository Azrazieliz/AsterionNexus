package com.asterion.nexus

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.azrael.pixivdumpsync.NocturneDesign

/** Host the existing shared document runtime in the same Nexus surface.
 * No document operations, package formats, execution grants or storage
 * semantics are replaced here. */
class NexusAsterionWorkspaceActivity : org.asterion.runtime.DocumentWorkspaceActivity() {
    private var heading:TextView?=null

    // Implement the actual upstream workspace hooks. All legacy workspace
    // opens, copies, local creates and reopens use the shared Library client.
    // The historical authoring surface is not a neutral package interpreter.
    override fun embeddedWorkspaceLibrary():org.asterion.runtime.NexusCorpusClient =
        NexusNativeHost.workspaceLibrary(applicationContext)

    override fun embeddedWorkspaceOwnerOptions(localFile:java.io.File?,selectedUri:android.net.Uri?,
                                               componentAllowed:Boolean):org.json.JSONObject {
        if(localFile!=null){
            val root=java.io.File(filesDir,"asterion-documents").canonicalFile
            require(localFile.canonicalFile.parentFile==root){"Workspace edit is outside the authorized document directory"}
        }
        // Only the upstream workspace's explicit local authoring grant.
        // Never translate historical wasm permission into neutral compute.
        return org.json.JSONObject().put("edit",localFile!=null).put("wasm",componentAllowed)
    }

    // The shared runtime calls home() both for the landing page and just
    // before appending working-file actions, object links or a failure.
    // Supply a browser only on the landing page. Never discard those native
    // actions, infer their targets from labels or install a second editor.
    private var documentScroll:android.widget.ScrollView?=null
    private var browser:NexusAsterionShelf?=null
    override fun home(){
        browser?.close()
        browser=null
        val panel=documentScroll?.getChildAt(0) as? LinearLayout
        if(panel==null){
            super.home()
            action("File Creator"){
                startActivity(android.content.Intent(this,NexusCreatorActivity::class.java))
            }
            action("Executable packs"){
                startActivity(android.content.Intent(this,NexusExecutablePackActivity::class.java))
            }
            action("Embedded data and migration source"){
                startActivity(android.content.Intent(this,NexusEmbeddedDataActivity::class.java))
            }
            return
        }
        panel.removeAllViews()
        title="Asterion files"
        documentScroll?.scrollTo(0,0)
        val back=NocturneDesign.action(this,"Back to files"){home()}
        panel.addView(back)
        panel.post{
            if(isFinishing||isDestroyed||panel.childCount!=1||back.parent!==panel)return@post
            val next=NexusAsterionShelf(this,{pickDocument()},{newDocument()},{workingDocuments()})
            browser=next
            panel.removeView(back)
            panel.addView(next)
            next.refresh()
        }
    }
    override fun onResume(){
        super.onResume()
        browser?.refresh()
    }
    override fun onDestroy(){
        browser?.close()
        super.onDestroy()
    }
    // The upstream workspace still uses the historical v2 reader/editor
    // presentation protocol. Route selected neutral files to the genuine
    // neutral PackageView, while indexed files use the now-bound workspace.
    @Deprecated("Historical shared workspace callback")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:android.content.Intent?){
        if(requestCode==1&&resultCode==RESULT_OK&&data?.data!=null){
            startActivity(android.content.Intent(this,NexusAsterionPackageActivity::class.java)
                .setData(data.data).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))
            return
        }
        super.onActivityResult(requestCode,resultCode,data)
    }
    override fun setTitle(title:CharSequence?){
        super.setTitle(title)
        heading?.text=title
    }

    override fun setContentView(view:View){
        WindowCompat.setDecorFitsSystemWindows(window,false)
        val ui=NocturneDesign
        val root=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(ui.background)
        }
        heading=TextView(this).apply{
            text=title
            textSize=17f
            setTextColor(ui.white)
            setTypeface(typeface,android.graphics.Typeface.BOLD)
            gravity=Gravity.CENTER_VERTICAL
            maxLines=2
            ellipsize=android.text.TextUtils.TruncateAt.END
            minHeight=ui.px(this@NexusAsterionWorkspaceActivity,48)
            setPadding(ui.px(this@NexusAsterionWorkspaceActivity,16),0,
                ui.px(this@NexusAsterionWorkspaceActivity,16),0)
            setBackgroundColor(ui.surface)
        }
        root.addView(heading,LinearLayout.LayoutParams(-1,-2))
        // showSurface reuses its original ScrollView on Back, Library,
        // working documents and failed opens. Detach it from our old host.
        if(view is android.widget.ScrollView&&documentScroll==null)documentScroll=view
        if(view!==documentScroll){browser?.close();browser=null}
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        root.addView(view,LinearLayout.LayoutParams(-1,0,1f))
        // The shared runtime also respects insets. Consume the ones applied
        // here so its own content does not receive duplicate bar padding.
        ViewCompat.setOnApplyWindowInsetsListener(root){v,insets->
            val safe=insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(safe.left,safe.top,safe.right,safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
        super.setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }
}
