package com.azrael.pixivdumpsync

import android.app.Activity
import android.widget.Toast
import com.asterion.nexus.showFilesystemConnection

object NduSettingsDialog {
    fun open(activity:Activity,ready:Runnable)=showFilesystemConnection(activity){ready.run()}
    fun show(activity:Activity)=showFilesystemConnection(activity)
    fun start(activity:Activity,allExisting:Boolean=false){
        if(!NduSettings.configured(activity)){
            if(NduSettings.enabled(activity)||NduSettings.currentAccountScope(activity).isBlank())
                showFilesystemConnection(activity){start(activity,allExisting)}
            else Toast.makeText(activity,"Uploads paused",Toast.LENGTH_SHORT).show()
            return
        }
        runCatching{NduUploadService.launch(activity,allExisting)}
            .onFailure{Toast.makeText(activity,"Upload could not start",Toast.LENGTH_LONG).show()}
    }
}
