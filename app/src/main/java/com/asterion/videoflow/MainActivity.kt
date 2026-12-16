package com.asterion.videoflow

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import com.asterion.nexus.NexusDownloadNotice
import com.asterion.nexus.NexusLinkDraft
import com.asterion.nexus.NexusPremiumHomeActivity
import com.asterion.nexus.NexusSharedLink
import com.asterion.nexus.NexusSkin
import com.asterion.nexus.NexusVideoHistory
import com.asterion.nexus.NexusViewRoles
import com.azrael.pixivdumpsync.NocturneDesign
import com.azrael.pixivdumpsync.UnifiedVideoFlowFeatures
import java.io.File

/** Unexported compatibility destinations. The same paged ledger and exact
 * watch commands serve the shell; no stale, independently mutable queue. */
class MainActivity:ComponentActivity() {
    companion object{
        private const val SAVING_HISTORY="com.asterion.nexus.SAVING_HISTORY"
        private const val DIRECT_HISTORY="com.asterion.nexus.DIRECT_HISTORY"
        private const val HISTORY="com.asterion.nexus.VIDEO_HISTORY"
        private const val SETTINGS="com.asterion.nexus.VIDEO_SETTINGS"
        private const val MONITORED="com.asterion.nexus.MONITORED_VIDEO_PAGES"
        private const val OPEN_SAVES="nexus_open_saves"
        private const val EXACT_SAVE="nexus_exact_save"
        internal fun savingHistory(context:Context,openOnly:Boolean=false)=
            Intent(context,MainActivity::class.java).setAction(SAVING_HISTORY).putExtra(OPEN_SAVES,openOnly)
        internal fun savingRequest(context:Context,marker:String)=savingHistory(context).putExtra(EXACT_SAVE,marker)
        internal fun directHistory(context:Context)=Intent(context,MainActivity::class.java).setAction(DIRECT_HISTORY)
        internal fun history(context:Context)=Intent(context,MainActivity::class.java).setAction(HISTORY)
        internal fun settings(context:Context)=Intent(context,MainActivity::class.java).setAction(SETTINGS)
        internal fun monitored(context:Context)=Intent(context,MainActivity::class.java).setAction(MONITORED)
    }
    private enum class Page(val title:String){
        ADD("Video links"),SOURCES("Monitored pages"),SETTINGS("Video settings")
    }
    private val ui=NocturneDesign
    private val draft by lazy{ViewModelProvider(this)[NexusLinkDraft::class.java]}
    private val offsets=IntArray(Page.entries.size)
    private lateinit var viewport:ScrollView
    private lateinit var content:LinearLayout
    private lateinit var page:Page
    private val first get()=when(intent?.action){
        MONITORED->Page.SOURCES
        SETTINGS->Page.SETTINGS
        else->Page.ADD
    }
    private var revision=0L
    private fun toast(value:String)=Toast.makeText(this,value,Toast.LENGTH_LONG).show()

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor=ui.background
        window.navigationBarColor=ui.background
        when(intent?.action){
            SAVING_HISTORY->{
                com.asterion.nexus.NexusPhoneUploadActions.attach(this,history=true)
                val openOnly=intent.getBooleanExtra(OPEN_SAVES,false)
                val exact=if(intent.hasExtra(EXACT_SAVE))intent.getStringExtra(EXACT_SAVE).orEmpty() else null
                setContent{NexusSkin{com.asterion.nexus.NexusPublicationHistory(this@MainActivity,openOnly,exact)}}
                return
            }
            DIRECT_HISTORY->{setContent{NexusSkin{com.asterion.nexus.NexusDirectHistory(this@MainActivity)}};return}
            HISTORY->{setContent{NexusSkin{NexusVideoHistory(this@MainActivity)}};return}
            Intent.ACTION_SEND->{startActivity(NexusSharedLink.forward(this,intent));finish();return}
        }
        Scheduling.ensure(this)
        viewport=ScrollView(this).apply{isFillViewport=true;setBackgroundColor(ui.background)}
        val side=ui.px(this,18)
        content=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            setPadding(side,ui.px(context,12),side,ui.px(context,24))
        }
        viewport.addView(content)
        NexusViewRoles.install(this,viewport)
        page=Page.entries.firstOrNull{it.name==savedInstanceState?.getString("page")}?:first
        savedInstanceState?.getIntArray("offsets")?.takeIf{it.size==offsets.size}?.copyInto(offsets)
        render()
    }

    override fun onSaveInstanceState(outState:Bundle){
        if(::page.isInitialized){
            offsets[page.ordinal]=viewport.scrollY
            outState.putIntArray("offsets",offsets)
            outState.putString("page",page.name)
        }
        super.onSaveInstanceState(outState)
    }

    private fun go(next:Page){
        offsets[page.ordinal]=viewport.scrollY
        page=next;render()
    }

    private fun render(){
        val generation=++revision
        content.removeAllViews()
        val header=ui.row(this)
        val label=ui.text(this,page.title,22f,ui.white,true)
        label.isAccessibilityHeading=true
        header.addView(label,LinearLayout.LayoutParams(0,-2,1f))
        val menu=ui.action(this,"Menu",false){}
        menu.contentDescription="Video destinations"
        menu.setOnClickListener{
            val popup=PopupMenu(this,menu)
            for(next in Page.entries)if(page!=next)
                popup.menu.add(next.title).setOnMenuItemClickListener{go(next);true}
            popup.menu.add("Video history").setOnMenuItemClickListener{startActivity(history(this));true}
            popup.menu.add("All downloads").setOnMenuItemClickListener{
                startActivity(Intent(this,NexusPremiumHomeActivity::class.java).setAction(NexusDownloadNotice.ACTION_OPEN)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                true
            }
            popup.show()
        }
        header.addView(menu)
        content.addView(header,ui.lp(this,0,10))
        when(page){
            Page.ADD->UnifiedVideoFlowFeatures.urlEntry(this,content,draft.address,{draft.address=it}){
                if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=
                    android.content.pm.PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),107)
                startActivity(history(this))
            }
            Page.SOURCES->UnifiedVideoFlowFeatures.sources(this,content){go(Page.SOURCES)}
            Page.SETTINGS->UnifiedVideoFlowFeatures.settingsBody(this,content)
        }
        viewport.post{
            if(generation==revision&&!isDestroyed&&!isFinishing)viewport.scrollTo(0,offsets[page.ordinal])
        }
    }

    @Deprecated("Android back navigation")
    override fun onBackPressed(){
        if(::page.isInitialized&&page!=first)go(first)else super.onBackPressed()
    }

    @Deprecated("Legacy Android picker")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==551&&resultCode==RESULT_OK){
            val fileUri=data?.data?:return
            runCatching{
                val target=File(filesDir,"videoflow/cookies.txt")
                target.parentFile?.mkdirs()
                contentResolver.openInputStream(fileUri)!!.use{source->
                    target.outputStream().use{source.copyTo(it)}
                }
                require(target.length()>0){"Cookie file empty"}
            }.onSuccess{toast("Cookies imported")}.onFailure{toast("Cookie import failed")}
        }
    }
}
