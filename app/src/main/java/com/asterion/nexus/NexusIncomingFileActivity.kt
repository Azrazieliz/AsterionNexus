package com.asterion.nexus

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/** A native file entry, not a second application or a library-import flow. */
class NexusIncomingFileActivity:ComponentActivity(){
    private val signal=android.os.CancellationSignal()
    private var cancelled=false
    private fun cancelOpen(){
        cancelled=true
        signal.cancel()
        finish()
    }
    override fun onDestroy(){
        cancelled=true
        signal.cancel()
        super.onDestroy()
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val uri=intent?.data
        if(intent?.action!=Intent.ACTION_VIEW||uri==null||uri.scheme!="content"){
            finish();return
        }
        onBackPressedDispatcher.addCallback(this,object:androidx.activity.OnBackPressedCallback(true){
            override fun handleOnBackPressed()=cancelOpen()
        })
        NexusViewRoles.install(this,android.widget.LinearLayout(this).apply{
            orientation=android.widget.LinearLayout.VERTICAL
            gravity=android.view.Gravity.CENTER
            setBackgroundColor(NexusViewRoles.CANVAS)
            val space=NexusViewRoles.dp(this,16)
            setPadding(space,space,space,space)
            addView(android.widget.ProgressBar(context).apply{
                indeterminateTintList=android.content.res.ColorStateList.valueOf(NexusViewRoles.ACCENT)
                importantForAccessibility=android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            addView(android.widget.TextView(context).apply{
                text="Opening the selected file…"
                textSize=17f
                setTextColor(NexusViewRoles.TEXT)
                setPadding(0,space,0,space)
                accessibilityLiveRegion=android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
            addView(android.widget.Button(context).apply{
                text="Cancel"
                isAllCaps=false
                setTextColor(NexusViewRoles.ACCENT)
                setBackgroundColor(NexusViewRoles.PANEL)
                setPadding(space,0,space,0)
                NexusViewRoles.action(this)
                setOnClickListener{cancelOpen()}
            })
        })
        openSelected(this,uri,intent.type,{message->
            if(!cancelled)Toast.makeText(this,message,Toast.LENGTH_LONG).show()
        },{finish()},nativeOnly=true,fallbackTitle=intent.getStringExtra("nexus_fallback_title"),signal=signal)
    }
    companion object{
        internal fun openSelected(owner:ComponentActivity,uri:Uri,declaredMime:String?,
                                  onFailure:(String)->Unit,onFinished:()->Unit={},nativeOnly:Boolean=false,fallbackTitle:String?=null,
                                  signal:android.os.CancellationSignal=android.os.CancellationSignal()){
            owner.lifecycleScope.launch{
                try{
                    val (name,mime,detached)=runInterruptible(Dispatchers.IO){
                        signal.throwIfCanceled()
                        require(uri.scheme=="content"){"Invalid document location"}
                        val resolver=owner.contentResolver
                        // Some legitimate providers omit display names or
                        // MIME metadata. Unsupported metadata queries do not
                        // revoke an actual granted original; security errors
                        // are never hidden by a filename fallback.
                        val display=try{
                            resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null,signal)?.use{cursor->
                                if(cursor.moveToFirst()&&!cursor.isNull(0))cursor.getString(0) else null
                            }
                        }catch(e:UnsupportedOperationException){null}
                        catch(e:IllegalArgumentException){null}
                        val name=display?.takeIf{it.isNotBlank()}?:fallbackTitle?.takeIf{it.isNotBlank()}
                            ?:uri.lastPathSegment?.substringAfterLast('/')?:"Document"
                        signal.throwIfCanceled()
                        val actual=try{NexusFileOpen.normalizedMime(resolver.getType(uri))}
                            catch(e:UnsupportedOperationException){null}
                            catch(e:IllegalArgumentException){null}
                        val declared=NexusFileOpen.normalizedMime(declaredMime)
                        val selected=actual?.takeUnless{it=="application/octet-stream"||it.contains('*')}
                            ?:declared?:actual
                        signal.throwIfCanceled()
                        val resolved=NexusFileOpen.resolveMime(selected,name)
                        Triple(name,resolved,NexusFileOpen.prepareDetachedSelection(owner,uri,resolved,name))
                    }
                    if(!owner.isFinishing&&!owner.isDestroyed&&!signal.isCanceled){
                        if(detached!=null)owner.startActivity(detached)
                        else if(nativeOnly){
                            if(!NexusFileOpen.openNative(owner,uri,mime,name,-1L))
                                onFailure("No native reader for this file")
                        }else NexusFileOpen.open(owner,uri,mime,name)
                    }
                }catch(cancelled:CancellationException){throw cancelled}
                catch(failure:Exception){
                    if(!owner.isDestroyed&&!signal.isCanceled)onFailure(when(failure){
                        is SecurityException->"File access expired. Select it again to allow reading."
                        is java.io.FileNotFoundException->"File unavailable. Reconnect the source or choose another copy."
                        else->"Could not open this file. Check the source and available storage, then try again."
                    })
                }
                finally{if(!owner.isDestroyed)onFinished()}
            }
        }
    }
}
