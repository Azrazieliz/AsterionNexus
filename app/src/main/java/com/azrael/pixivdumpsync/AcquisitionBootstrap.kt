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
        if (!AppPower.enabled(applicationContext) || !started.compareAndSet(false, true)) return
        thread(name = "asterion-background-bootstrap") {
            if (!AppPower.enabled(applicationContext)) {
                started.set(false)
                return@thread
            }
            android.os.Process.setThreadPriority(
                android.os.Process.THREAD_PRIORITY_BACKGROUND)
            runCatching{
                GalleryDb(applicationContext).use{it.seedCatalogOnce(applicationContext)}
            }
            runCatching{GalleryRequestLedger.recoverOnAppOpen(applicationContext)}
            runCatching{AlohaDefaults.ensure(applicationContext)}
            runCatching{SourceIndex.ensure(applicationContext)}
            runCatching{KoikatsuFollowing.ensure(applicationContext)}
            runCatching{RounderDispatch.ensure(applicationContext)}
            runCatching{Mp4SeriesSync.ensure(applicationContext)}
            runCatching{TorrentSourceBackfill.ensure(applicationContext)}
            runCatching{DirectDownloadRetry.ensure(applicationContext)}
            runCatching{AsterionDownloadWorker.ensure(applicationContext)}
            if(AppPower.enabled(applicationContext)){
                runCatching{RounderDispatch.scanAsync(applicationContext)}
                if(RounderTreeScanner.tree(applicationContext)!=null)
                    runCatching{RounderTreeScanner.scanAsync(applicationContext)}
            }
            runCatching{CreatorNames.seed(applicationContext)}
            runCatching{ChapterRecovery.ensure(applicationContext)}
            runCatching{CreatorArchiveScheduler.ensure(applicationContext)}
            runCatching{XPhotoScheduler.ensure(applicationContext)}
            // Android can discard a periodic job after force-stop/update or
            // scheduler failure. Restore the already configured wake on an
            // ordinary reopen; each scanner still checks its exact grants.
            // ensure() never enables a paused source or changes autoSync.
            runCatching{Scheduler.ensure(applicationContext)}
            runCatching{com.azrael.galleryflow.Scheduler.ensure(applicationContext)}
            runCatching{com.asterion.videoflow.Scheduling.ensure(applicationContext)}
        }
    }
}
