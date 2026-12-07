package com.asterion.nexus

import android.app.Instrumentation
import android.net.Uri
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Exercises the actual private queue store, not a second serialization implementation. */
internal object NexusPlaybackQueueSimulation {
    fun run(instrumentation:Instrumentation,status:(String)->Unit){
        val context=instrumentation.targetContext
        val items=(0 until 121).map{index->
            NexusFileOpen.PlaybackItem(Uri.parse("content://nexus.queue.fixture/$index"),
                "video/mp4","Episode $index","fixture:$index")
        }
        val index=76
        val result=AtomicReference<String?>()
        val latch=CountDownLatch(1)
        NexusPlaybackQueueStore.persist(context,items,index){token->result.set(token);latch.countDown()}
        check(latch.await(10,TimeUnit.SECONDS)){"Queue snapshot callback timed out"}
        val token=checkNotNull(result.get()){"Queue snapshot was not persisted"}
        try{
            val restored=checkNotNull(NexusPlaybackQueueStore.read(context,token,items[index]))
            check(restored.index()==index&&restored.items()==items){"Playback queue or selection truncated"}
            check(NexusPlaybackQueueStore.read(context,token,items[index+1])==null){"Wrong selected URI accepted"}
            val wrongIdentity=NexusFileOpen.PlaybackItem(items[index].uri(),"video/mp4","Episode $index","wrong")
            check(NexusPlaybackQueueStore.read(context,token,wrongIdentity)==null){"Wrong selected identity accepted"}
            check(NexusPlaybackQueueStore.read(context,"../invalid",items[index])==null){"Invalid snapshot token accepted"}
            status("Playback queue: 121 items restored with URI and identity binding")
        }finally{
            File(context.cacheDir,"nexus-playback-queues/$token.json").delete()
        }
    }
}
