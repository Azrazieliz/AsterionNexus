package com.azrael.pixivdumpsync

import android.content.Context
import com.azrael.galleryflow.GalleryDb
import com.azrael.galleryflow.GalleryRequestLedger
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Restore original acquisition services without blocking the first library frame. */
internal object AcquisitionBootstrap {
    private val started = AtomicBoolean()

    fun start(context: Context) {
        val applicationContext = context.applicationContext
        if (!started.compareAndSet(false,true)) return
        thread(name = "asterion-background-bootstrap") {
            android.os.Process.setThreadPriority(
                android.os.Process.THREAD_PRIORITY_BACKGROUND)
            runCatching{com.asterion.nexus.NexusDownloadV11Migration.restore(applicationContext)}
                .onFailure{started.set(false)}
            if(AppPower.enabled(applicationContext)){
                runCatching{RounderDispatch.ensure(applicationContext)}
                runCatching{AsterionDownloadWorker.ensure(applicationContext)}
                runCatching{RounderDispatch.scanAsync(applicationContext)}
                if(RounderTreeScanner.tree(applicationContext)!=null)
                    runCatching{RounderTreeScanner.scanAsync(applicationContext)}
            }
        }
    }
}
