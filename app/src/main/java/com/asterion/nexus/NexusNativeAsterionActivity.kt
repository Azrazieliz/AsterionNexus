package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** External file opening and the integrated Astra workspace share one native surface. */
class NexusNativeAsterionActivity:Activity(){
    companion object{const val EXTRA_PRODUCTION_JOB="nexus.production.job"}
    private var surface:NexusNativeSurface?=null
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        val jobId=intent.getStringExtra(EXTRA_PRODUCTION_JOB)
        val record=if(jobId!=null)runCatching{NexusNativeAcquisitionJobs.read(this,jobId)}.getOrNull() else null
        if(jobId!=null&&(record==null||record.optString("kind")!="production"||
            record.optString("state") in setOf("queued","running","waiting"))){finish();return}
        val opening=if(record!=null)Intent(intent).setData(android.net.Uri.parse(record.getString("receiverUri"))) else intent
        val project=if(record==null)intent.getStringExtra("project")?.takeIf{it.isNotBlank()}
            else if(record.isNull("productionProject"))null else record.getString("productionProject")
        val retained=if(record!=null)Bundle(state?:Bundle()).apply{putString("nexus.inspectedRevision",record.getString("revision"))} else state
        val next=NexusNativeSurface(this,opening,{selection,request->startActivityForResult(selection,request)},{finish()},
            expectedProfile=record?.getString("targetDerivative"),productionProject=project)
        surface=next;next.create(retained)
        if(!isFinishing)setContentView(next.content)
    }
    override fun onSaveInstanceState(outState:Bundle){surface?.saveState(outState);super.onSaveInstanceState(outState)}
    @Deprecated("Android document picker")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data);surface?.onActivityResult(requestCode,resultCode,data)
    }
    override fun onDestroy(){surface?.close();surface=null;super.onDestroy()}
}
