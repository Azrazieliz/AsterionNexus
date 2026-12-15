package com.asterion.nexus

import android.content.Context
import com.azrael.pixivdumpsync.ChapterPublication
import com.azrael.pixivdumpsync.ChapterQueue
import com.azrael.pixivdumpsync.ChapterTask
import java.io.File

/** Bridge to the package-private original store. The binding comes from
 * the live queue lease and sealed edition, never an external path or URI. */
internal object NexusComicIntake {
    fun candidate(app:Context,selected:ChapterPublication.Edition):File =
        NexusOriginalStore.comicCandidate(app.noBackupFilesDir,selected.key)

    fun adopt(app:Context,db:ChapterQueue,task:ChapterTask,selected:ChapterPublication.Edition,
              stop:()->Boolean):NexusRegistry.Item?{
        check(ChapterPublication.target(db,task)==selected)
        return NexusRegistry(app).adoptComic(selected.key,selected.scope,selected.name,selected.bytes,selected.sha){
            stop()||ChapterPublication.target(db,task)!=selected
        }
    }
}
