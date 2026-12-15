package com.azrael.pixivdumpsync

import android.content.Intent
import org.json.JSONObject

/** Intent and deferred ticket must mean the same thing even after restart.
 * The watch's current grants are a further restriction, never a reason to
 * widen a Live refresh, one-photo retry or older-photo request. */
data class XPhotoRun(val modes:Int=3,val transfersOnly:Boolean=false,val photo:Long?=null){
    init{
        require(modes in 1..3)
        require(photo==null||photo>0&&transfersOnly)
    }
    val live get()=modes and 1!=0
    val history get()=modes and 2!=0
    val captured get()=modes==3
    internal fun write(intent:Intent){
        intent.putExtra("x_modes",modes).putExtra("x_transfers",transfersOnly)
        photo?.let{intent.putExtra("x_exact_photo",it)}
    }
    internal fun write(row:JSONObject){
        row.put("modes",modes).put("transfers",transfersOnly)
        photo?.let{row.put("photo",it)}
    }
    companion object {
        val ALL=XPhotoRun()
        val LIVE=XPhotoRun(1)
        val HISTORY=XPhotoRun(2)
        val TRANSFERS=XPhotoRun(transfersOnly=true)
        fun retry(id:Long)=XPhotoRun(transfersOnly=true,photo=id)
        internal fun read(intent:Intent?)=if(intent==null)ALL else XPhotoRun(
            intent.getIntExtra("x_modes",3),intent.getBooleanExtra("x_transfers",false),
            if(intent.hasExtra("x_exact_photo"))intent.getLongExtra("x_exact_photo",0L)else null)
        internal fun read(row:JSONObject)=XPhotoRun(
            if(row.has("modes"))row.getInt("modes")else 3,
            if(row.has("transfers"))row.getBoolean("transfers")else false,
            if(row.has("photo"))row.getLong("photo")else null)
    }
}
