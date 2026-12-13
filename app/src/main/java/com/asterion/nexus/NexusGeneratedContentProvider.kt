package com.asterion.nexus

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.OpenableColumns

/** Read-only originals for the application's existing media and document viewers. */
class NexusGeneratedContentProvider:ContentProvider(){
    override fun onCreate()=true
    private fun selected(uri:Uri):Pair<NexusIntegratedResults.Saved,java.io.File>{
        require(Binder.getCallingUid()==Process.myUid())
        return NexusIntegratedResults.resolve(checkNotNull(context),uri)
    }
    override fun getType(uri:Uri)=selected(uri).first.mime
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor{
        val saved=selected(uri).first
        val columns=projection?.map{it}?.toTypedArray()?:arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(columns).apply{addRow(columns.map{when(it){
            OpenableColumns.DISPLAY_NAME->saved.name+"."+saved.file.substringAfterLast('.')
            OpenableColumns.SIZE->saved.bytes
            else->null
        }})}
    }
    override fun openFile(uri:Uri,mode:String)=openFile(uri,mode,null)
    override fun openFile(uri:Uri,mode:String,signal:CancellationSignal?):ParcelFileDescriptor{
        require(mode=="r")
        val (saved,file)=selected(uri)
        NexusIntegratedResults.verify(file,saved,signal)
        return ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
}
