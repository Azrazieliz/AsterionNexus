package com.asterion.nexus

import androidx.lifecycle.ViewModel
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The Activity's retained store owns a single already-confirmed preparation.
 * No URI, approval, Activity, callback or queue handle lives here. Only the
 * original worker can publish events for its in-memory ticket. */
internal class NexusUploadPreparation:ViewModel(){
    enum class End { COMPLETE, STOPPED, ACCESS_CHANGED, INTERRUPTED, RESTARTED }
    class Ticket{
        private val stopped=AtomicBoolean(false)
        fun stopped()=stopped.get()
        fun cancel(){stopped.set(true)}
    }
    data class Report(val end:End,val detail:String,val rows:List<String> = emptyList(),
                      val requests:Map<Int,NexusUploadRequestLink> = emptyMap()){
        init{require(requests.keys.all{it in rows.indices})}
        // Owned by the main-thread dialog only. Returning from one request
        // should not throw a long batch back to the first result.
        var lastViewed=0
    }
    data class Frame(val ticket:Ticket,val progress:String="",val report:Report?=null)
    private val frames=MutableStateFlow<Frame?>(null)
    val state:StateFlow<Frame?> get()=frames
    var attached=false
        private set

    /** A saved bit can restore only an interruption message. A retained
     * instance on rotation already owns the exact worker and its result. */
    @Synchronized fun attach(previous:Boolean){
        if(attached)return
        attached=true
        if(previous)frames.value=Frame(Ticket(),report=Report(End.RESTARTED,
            "Nexus restarted. Check Upload history before choosing any missing files again. No selection was replayed."))
    }
    @Synchronized fun begin():Ticket?{
        if(!attached||frames.value!=null)return null
        val ticket=Ticket()
        frames.value=Frame(ticket,"Checking the reviewed files and destination…")
        return ticket
    }
    @Synchronized fun progress(ticket:Ticket,text:String){
        val current=frames.value?:return
        if(current.ticket===ticket&&current.report==null&&!ticket.stopped())
            frames.value=current.copy(progress=text)
    }
    @Synchronized fun stop(ticket:Ticket){
        val current=frames.value?:return
        if(current.ticket!==ticket||current.report!=null)return
        ticket.cancel()
        frames.value=current.copy(progress="Stopping preparation. Requests already queued remain in Upload history.")
    }
    @Synchronized fun finish(ticket:Ticket,report:Report){
        val current=frames.value?:return
        if(current.ticket===ticket&&current.report==null)
            frames.value=Frame(ticket,report=report)
    }
    @Synchronized fun acknowledge(frame:Frame){
        if(frame===frames.value&&frame.report!=null)frames.value=null
    }
    @Synchronized override fun onCleared(){
        attached=false
        frames.value?.ticket?.cancel()
        frames.value=null
    }
}
