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
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val uri=intent?.data
        if(intent?.action!=Intent.ACTION_VIEW||uri==null||uri.scheme!="content"){
            finish();return
        }
        val progress=android.widget.ProgressBar(this)
        setContentView(android.widget.FrameLayout(this).apply{
            addView(progress,android.widget.FrameLayout.LayoutParams(-2,-2,android.view.Gravity.CENTER))
        })
        openSelected(this,uri,intent.type,{message->
            Toast.makeText(this,message,Toast.LENGTH_LONG).show()
        },{finish()},nativeOnly=true)
    }
    companion object{
        internal fun openSelected(owner:ComponentActivity,uri:Uri,declaredMime:String?,
                                  onFailure:(String)->Unit,onFinished:()->Unit={},nativeOnly:Boolean=false){
            owner.lifecycleScope.launch{
                try{
                    val (name,mime)=runInterruptible(Dispatchers.IO){
                        require(uri.scheme=="content"){"Invalid document location"}
                        val resolver=owner.contentResolver
                        val display=resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{cursor->
                            if(cursor.moveToFirst()&&!cursor.isNull(0))cursor.getString(0) else null
                        }
                        val name=display?:uri.lastPathSegment?.substringAfterLast('/')?:"Document"
                        val actual=resolver.getType(uri)
                        name to (actual?.takeUnless{it=="application/octet-stream"}?:declaredMime?:actual)
                    }
                    if(!owner.isFinishing&&!owner.isDestroyed){
                        if(nativeOnly){
                            if(!NexusFileOpen.openNative(owner,uri,mime,name,0L))
                                onFailure("No native reader for this file")
                        }else NexusFileOpen.open(owner,uri,mime,name)
                    }
                }catch(cancelled:CancellationException){throw cancelled}
                catch(failure:Exception){if(!owner.isDestroyed)onFailure("Cannot open file: "+(failure.message?:failure.javaClass.simpleName))}
                finally{if(!owner.isDestroyed)onFinished()}
            }
        }
    }
}
