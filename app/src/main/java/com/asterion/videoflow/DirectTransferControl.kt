package com.asterion.videoflow

import android.content.Context
import android.util.AtomicFile
import androidx.work.WorkInfo
import java.io.File
import java.util.UUID

/** WorkManager owns scheduling, attempts, progress and results. A cancelled
 * WorkInfo does not contain its inputs, so keep its *already sealed* locator
 * separately for an explicit Pause/Resume. Nothing in this store runs jobs. */
internal object DirectTransferControl {
    private fun prefs(c:Context)=c.getSharedPreferences("nexus-direct-controls",Context.MODE_PRIVATE)
    private fun file(c:Context,id:UUID)=File(c.noBackupFilesDir,"direct-controls/$id.request")
    private fun source(id:UUID)="source-wait:$id"
    fun waitingForSource(c:Context,id:UUID)=prefs(c).getBoolean(source(id),false)
    fun markSourceWait(c:Context,id:UUID,waiting:Boolean){
        if(waiting==waitingForSource(c,id))return
        val edit=prefs(c).edit()
        if(waiting)edit.putBoolean(source(id),true)else edit.remove(source(id))
        edit.apply()
    }
    private fun paused(id:UUID)="pause:$id"
    private fun hidden(root:UUID)="hidden:$root"
    fun stopped(c:Context,id:UUID)=prefs(c).getBoolean(paused(id),false)
    fun hidden(c:Context,root:UUID)=prefs(c).getBoolean(hidden(root),false)

    @Synchronized fun retain(c:Context,id:UUID,root:UUID,sealed:String){
        check(!hidden(c,root)&&!file(c,id).exists())
        require(sealed.length in 1..8192&&'\n' !in sealed)
        val target=AtomicFile(file(c,id))
        val output=target.startWrite()
        try{
            output.write("$id\n$root\n$sealed".toByteArray(Charsets.US_ASCII))
            output.fd.sync()
            target.finishWrite(output)
        }catch(t:Throwable){target.failWrite(output);throw t}
        check(read(c,id,root)==sealed){"Could not retain the exact download choice"}
    }

    @Synchronized fun read(c:Context,id:UUID,root:UUID):String{
        val receipt=file(c,id)
        require(receipt.isFile&&receipt.length() in 75L..8300L)
        val fields=receipt.readText(Charsets.US_ASCII).split('\n',limit=4)
        require(fields.size==3&&fields[0]==id.toString()&&fields[1]==root.toString()&&fields[2].isNotBlank())
        return fields[2]
    }

    @Synchronized fun keepRetry(c:Context,id:UUID,root:UUID,sealed:String){
        if(hidden(c,root))return
        if(!file(c,id).exists())retain(c,id,root,sealed)
        else check(read(c,id,root)==sealed){"Selected retry receipt changed"}
    }
    fun supportsPause(c:Context,id:UUID)=file(c,id).isFile
    fun supportsPause(c:Context,job:WorkInfo)=supportsPause(c,job.id)
    fun held(c:Context,job:WorkInfo)=resumable(job.state,stopped(c,job.id),supportsPause(c,job))
    internal fun resumable(state:WorkInfo.State,ownerPaused:Boolean,receipt:Boolean)=
        ownerPaused&&receipt&&(state==WorkInfo.State.CANCELLED||state==WorkInfo.State.FAILED)
    fun pause(c:Context,id:UUID){check(prefs(c).edit().putBoolean(paused(id),true).commit())}
    fun release(c:Context,id:UUID){
        AtomicFile(file(c,id)).delete()
        if(stopped(c,id)||waitingForSource(c,id))prefs(c).edit().remove(paused(id)).remove(source(id)).apply()
    }
    fun dismiss(c:Context,root:UUID,jobs:List<UUID>){
        check(prefs(c).edit().putBoolean(hidden(root),true).commit())
        jobs.forEach{release(c,it)}
    }
}
