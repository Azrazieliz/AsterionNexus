package com.asterion.nexus

import android.view.View
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** Main-thread owner of at most one detail tile and one open original for
 * this Pages selection. The bitmap held by ImageView remains the overview. */
internal class NexusPageDetailSession(
    private val page:Int,
    val overviewWidth:Int,val overviewHeight:Int,
    private val open:NexusContinuousReader.ComicDetail,
    private val retry:View,
    private val redraw:()->Unit
){
    var tile:NexusComicPageDetail.Tile?=null
        private set
    private var viewport:MutableStateFlow<NexusPageWindow>?=null
    private var worker:Job?=null

    fun stop(){
        viewport=null
        worker?.cancel()
        worker=null
        retry.visibility=View.GONE
        if(tile!=null){tile=null;redraw()}
    }

    fun move(visible:NexusPageWindow?){
        if(visible==null){stop();return}
        val active=viewport
        if(active!=null){
            if(active.value!=visible){retry.visibility=View.GONE;active.value=visible}
            return
        }
        val positions=MutableStateFlow(visible)
        viewport=positions
        worker=CoroutineScope(Dispatchers.Main.immediate).launch{
            var source:NexusComicPageDetail?=null
            try{
                positions.collectLatest{position->
                    delay(180L)
                    // Set ownership inside the interruptible section, so a
                    // cancellation racing the IO-to-main dispatch cannot
                    // strand a lease or a never-displayed region.
                    var pending:NexusComicPageDetail.Tile?=null
                    var failed=false
                    try{
                        try{
                            runInterruptible(Dispatchers.IO){
                                val exact=source?:open.open(page,position.overviewCross,position.horizontal)
                                    .also{source=it}
                                if(exact!=null){
                                    pending=exact.read(position)
                                    failed=pending==null
                                }
                            }
                        }catch(cancelled:CancellationException){throw cancelled}
                        catch(_:Exception){failed=true}
                        catch(_:LinkageError){failed=true}
                        catch(_:OutOfMemoryError){failed=true}
                        currentCoroutineContext().ensureActive()
                        if(viewport!==positions||position!=positions.value)return@collectLatest
                        tile=if(failed)null else pending
                        if(!failed)pending=null
                        retry.visibility=if(failed)View.VISIBLE else View.GONE
                        redraw()
                    }finally{pending?.discardUnpublished()}
                }
            }finally{
                withContext(NonCancellable+Dispatchers.IO){
                    try{source?.close()}
                    catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception){android.util.Log.w("NexusReader","Page detail cleanup unavailable")}
                }
            }
        }
    }
}
