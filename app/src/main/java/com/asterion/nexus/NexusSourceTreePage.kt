package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** Reuse the device browser's offset-aware cursor. The app's own optional
 * TeraBox SAF tree has a different, explicit 100-item asynchronous protocol. */
internal data class NexusSourceTreePage(val tree:Uri,val epoch:String,val id:String,val offset:Int=0){
    val cloud=tree.authority==FgTeraboxDocumentsProvider.AUTHORITY
    private val width=devicePageSize(tree)
    val number get()=offset/width+1
    val canAdvance get()=offset<=Int.MAX_VALUE-width&&(!cloud||number<100000)
    init{require(id.isNotBlank()&&epoch.isNotEmpty()&&offset>=0&&offset%width==0&&(!cloud||number<=100000))}
    fun previous():NexusSourceTreePage{check(offset>0);return copy(offset=offset-width)}
    fun next():NexusSourceTreePage{check(canAdvance);return copy(offset=offset+width)}

    private fun access(c:Context,signal:CancellationSignal){
        signal.throwIfCanceled()
        check(NexusSourceRegistry.sameConnection(epoch,NexusSourceRegistry(c).connections()[tree])){
            "The folder connection changed. Choose it again in Sources."
        }
    }

    suspend fun read(c:Context,signal:CancellationSignal):DevicePage=runInterruptible(Dispatchers.IO){
        access(c,signal)
        val page=deviceChildren(c,tree,id,offset,signal)
        access(c,signal)
        check(page.rows.map{it.id}.toSet().size==page.rows.size&&page.rows.size<=width){
            "The folder changed while loading. Reload this page."
        }
        page
    }

    /** Recheck this exact listing and connection, not just a child URI
     * that a mounted volume or replacement grant could have reused. */
    suspend fun current(c:Context,row:DeviceChild,signal:CancellationSignal):Boolean {
        val live=read(c,signal).rows.singleOrNull{it.id==row.id}?:return false
        return sameChild(row,live)
    }
    companion object {
        fun sameChild(row:DeviceChild,live:DeviceChild)=live.id==row.id&&live.uri==row.uri&&live.name==row.name&&
            live.mime==row.mime&&live.size==row.size&&live.modified==row.modified
    }
}
