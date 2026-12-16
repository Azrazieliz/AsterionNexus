package com.asterion.nexus

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.runInterruptible

/** A native file entry, not a second application or a library-import flow. */
class NexusIncomingFileActivity:ComponentActivity(){
    private val picker by lazy{ViewModelProvider(this)[NexusPickedDocument::class.java]}
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val uri=intent?.data
        if(intent?.action!=Intent.ACTION_VIEW||uri==null||uri.scheme!="content"){
            finish();return
        }
        if(picker.pending?.uri!=uri){
            picker.choose(uri)
            // A failed external open stays failed across recreation; the
            // original ACTION_VIEW still owns its temporary read grant.
            val saved=savedInstanceState?.getString(ISSUE)
            NexusDocumentIssue.values().firstOrNull{it.name==saved}?.let{
                picker.failed(checkNotNull(picker.pending),it)
            }
        }
        setContent{
            NexusSkin{
                NexusPickedDocumentProgress(this@NexusIncomingFileActivity,picker,nativeOnly=true){finish()}
            }
        }
    }
    override fun onSaveInstanceState(outState:Bundle){
        picker.pending?.issue?.let{outState.putString(ISSUE,it.name)}
        super.onSaveInstanceState(outState)
    }
    companion object{
        private const val ISSUE="nexus.document.open.issue"
        internal fun openSelected(owner:ComponentActivity,uri:Uri,declaredMime:String?,
                                  onFailure:(NexusDocumentIssue)->Unit,onFinished:()->Unit={},nativeOnly:Boolean=false,fallbackTitle:String?=null,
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
                        if(!nativeOnly)try{
                            // Re-taking an existing document grant on Retry
                            // or rotation can change its persisted clock.
                            if(resolver.persistedUriPermissions.none{it.isReadPermission&&it.uri==uri})
                                resolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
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
                                onFailure(NexusDocumentIssue.UNSUPPORTED)
                        }else NexusFileOpen.open(owner,uri,mime,name)
                    }
                }catch(cancelled:CancellationException){throw cancelled}
                catch(failure:Exception){
                    if(current())onFailure(NexusDocumentIssue.from(failure))
                }
                finally{if(current())onFinished()}
            }
        }
    }
}
