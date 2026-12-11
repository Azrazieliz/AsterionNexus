package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** External file opening and the integrated Astra workspace share one native surface. */
class NexusNativeAsterionActivity:Activity(){
    private var surface:NexusNativeSurface?=null
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        val next=NexusNativeSurface(this,intent,{selection,request->startActivityForResult(selection,request)},{finish()})
        surface=next;next.create(state)
        if(!isFinishing)setContentView(next.content)
    }
    override fun onSaveInstanceState(outState:Bundle){surface?.saveState(outState);super.onSaveInstanceState(outState)}
    @Deprecated("Android document picker")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data);surface?.onActivityResult(requestCode,resultCode,data)
    }
    override fun onDestroy(){surface?.close();surface=null;super.onDestroy()}
}
