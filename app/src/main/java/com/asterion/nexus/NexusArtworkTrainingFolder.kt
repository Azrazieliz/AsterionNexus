package com.asterion.nexus

import android.app.Activity
import android.content.Context
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONObject

/** Editable training preferences, not content categories or generation limits.
 * Defaults resolve from actual retained Library parent folder names; explicit
 * selection uses the existing provider-confirmed folder picker. */
internal object NexusArtworkTrainingFolder {
    private fun prefs(c:Context)=c.getSharedPreferences("nexus-artwork-training-folders",Context.MODE_PRIVATE)
    private fun key(profile:String):String{require(profile in setOf("E01","E02"));return profile}
    fun selection(c:Context,profile:String,account:String):JSONObject{
        val stored=prefs(c).getString(key(profile),null)?.let(::JSONObject)
        if(stored!=null&&stored.optString("account")==account)return stored
        return JSONObject().put("kind","category").put("name",if(profile=="E01")"Artwork" else "Cosplay").put("account",account)
    }
    fun revalidate(c:Context,selection:JSONObject){
        if(selection.getString("kind")!="folder")return
        val account=selection.getString("account")
        val client=FgTeraboxClient.forScope(c,account)
        check(client.directoryIdentity(account,selection.getString("path"))==selection.getLong("folderId")){"The selected Library folder changed; choose its current location."}
        client.requireScope(account)
    }
    fun title(c:Context,profile:String):String{
        val account=FgTeraboxClient.accounts(c).map{it.scope}.distinct().singleOrNull().orEmpty()
        val chosen=selection(c,profile,account)
        return if(chosen.getString("kind")=="folder")chosen.getString("path") else chosen.getString("name")+" (default)"
    }
    fun choose(activity:Activity,profile:String,changed:()->Unit){
        val account=FgTeraboxClient.accounts(activity).map{it.scope}.distinct().singleOrNull()
        if(account==null){android.app.AlertDialog.Builder(activity).setMessage("Connect your Library first.").setPositiveButton("OK",null).show();return}
        NexusOrganizationFolders.choose(activity,account,"Choose training folder"){folder->
            require(folder.account==account&&folder.path.startsWith("/")&&folder.id>0L)
            prefs(activity).edit().putString(key(profile),JSONObject().put("kind","folder").put("account",account)
                .put("path",folder.path).put("folderId",folder.id).toString()).apply()
            changed()
        }
    }
    fun reset(c:Context,profile:String){prefs(c).edit().remove(key(profile)).apply()}
}
