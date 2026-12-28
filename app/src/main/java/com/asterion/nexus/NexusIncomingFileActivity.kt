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
import kotlinx.coroutines.flow.first
import androidx.lifecycle.Lifecycle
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
        val controls=android.widget.LinearLayout(this).apply{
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
        }
        NexusViewRoles.install(this,android.widget.ScrollView(this).apply{
            setBackgroundColor(NexusViewRoles.CANVAS)
            isFillViewport=true
            addView(controls)
        })
        if(intent.type.equals("application/x-bittorrent",true)){
            // ACTION_VIEW has an explicit per-document read grant. Import
            // descriptor metadata only; no payload file is selected here.
            lifecycleScope.launch{
                try{
                    runInterruptible(Dispatchers.IO){
                        NexusDownloadV11Runtime.importTorrent(this@NexusIncomingFileActivity,uri)
                    }
                    if(!cancelled&&!isFinishing){
                        NexusDownloadV11Ingress.openModule(this@NexusIncomingFileActivity,"Torrents")
                        finish()
                    }
                }catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
                catch(_:Exception){if(!cancelled){
                    Toast.makeText(this@NexusIncomingFileActivity,
                        "The selected torrent descriptor could not be opened.",Toast.LENGTH_LONG).show()
                    finish()
                }}
            }
            return
        }
        openSelected(this,uri,intent.type,{message->
            if(!cancelled)Toast.makeText(this,message,Toast.LENGTH_LONG).show()
        },{finish()},nativeOnly=true,fallbackTitle=intent.getStringExtra("nexus_fallback_title"),signal=signal)
    }
    companion object{
        internal fun openSelected(owner:ComponentActivity,uri:Uri,declaredMime:String?,
                                  onFailure:(String)->Unit,onFinished:()->Unit={},nativeOnly:Boolean=false,fallbackTitle:String?=null,
                                  signal:android.os.CancellationSignal=android.os.CancellationSignal(),
                                  stillCurrent:()->Boolean={true}):kotlinx.coroutines.Job{
            return owner.lifecycleScope.launch{
                fun current()=!owner.isFinishing&&!owner.isDestroyed&&!owner.isChangingConfigurations&&
                    !signal.isCanceled&&stillCurrent()
                try{
                    val (name,mime,detached)=runInterruptible(Dispatchers.IO){
                        signal.throwIfCanceled()
                        require(uri.scheme=="content"){"Invalid document location"}
                        val resolver=owner.contentResolver
                        // Only the explicit Android picker grants a possible
                        // durable read. ACTION_VIEW remains a one-time grant.
                        if(!nativeOnly)try{resolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)}
                        catch(_:SecurityException){/* Some providers grant temporary reads only. */}
                        catch(_:IllegalArgumentException){/* Not a persistable document. */}
                        signal.throwIfCanceled()
                        // Some legitimate providers omit display names or
                        // MIME metadata. Unsupported metadata queries do not
                        // revoke an actual granted original; security errors
                        // are never hidden by a filename fallback.
                        val display=try{
                            resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null,signal)?.use{cursor->
                                val column=cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                if(column>=0&&cursor.moveToFirst()&&!cursor.isNull(column))cursor.getString(column) else null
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
                    // A cloud document provider can return after Home has
                    // been paused, replaced by a notification, or recreated.
                    if(!current())return@launch
                    owner.lifecycle.currentStateFlow.first{it.isAtLeast(Lifecycle.State.RESUMED)}
                    if(current()){
                        if(detached!=null)owner.startActivity(detached)
                        else if(nativeOnly){
                            if(!NexusFileOpen.openNative(owner,uri,mime,name,-1L))
                                onFailure("No native reader for this file")
                        }else NexusFileOpen.open(owner,uri,mime,name)
                    }
                }catch(cancelled:CancellationException){throw cancelled}
                catch(failure:Exception){
                    if(current())onFailure(when(failure){
                        is SecurityException->"File access expired. Select it again to allow reading."
                        is java.io.FileNotFoundException->"File unavailable. Reconnect the source or choose another copy."
                        else->"Could not open this file. Check the source and available storage, then try again."
                    })
                }
                finally{if(current())onFinished()}
            }
        }
    }
}
