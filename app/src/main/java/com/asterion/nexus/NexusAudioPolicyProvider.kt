package com.asterion.nexus

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process

/** One durable preference for all Nexus processes. No system audio-volume API. */
class NexusAudioPolicyProvider:ContentProvider(){
    override fun onCreate()=true
    override fun call(method:String,arg:String?,extras:Bundle?):Bundle{
        check(Binder.getCallingUid()==Process.myUid()){"Private Nexus audio policy"}
        val c=checkNotNull(context)
        val prefs=c.getSharedPreferences("nexus_application_audio",0)
        when(method){
            "get"->require(arg==null&&extras==null)
            "set"->{
                require(arg==null&&extras?.keySet()==setOf("muted"))
                val muted=extras!!.getBoolean("muted")
                check(prefs.edit().putBoolean("muted",muted).commit()){"Audio preference could not be saved"}
                c.contentResolver.notifyChange(Uri.parse("content://"+c.packageName+".audio-policy/state"),null)
            }
            else->throw UnsupportedOperationException("Unknown audio policy operation")
        }
        return Bundle().apply{putBoolean("muted",prefs.getBoolean("muted",false))}
    }
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor?=throw UnsupportedOperationException()
    override fun getType(uri:Uri):String?=null
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
}
